package com.vaultguard.app.core.storage

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import com.vaultguard.app.core.ai.AiDocDigest
import com.vaultguard.app.core.ai.AiSelfCheckProfile
import com.vaultguard.app.core.ai.chat.ChatHistoryFile
import com.vaultguard.app.core.ai.chat.StoredChatMessage
import com.vaultguard.app.core.ai.tools.AuditEntry
import com.vaultguard.app.core.ai.tools.AuditFile
import com.vaultguard.app.core.ai.tools.FileSummary
import com.vaultguard.app.core.ai.tools.NoteSummary
import com.vaultguard.app.core.ai.tools.VideoFrame
import com.vaultguard.app.core.ai.video.VideoIndexCipher
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.crypto.AesGcmCipher
import com.vaultguard.app.core.crypto.CryptoConstants
import com.vaultguard.app.core.crypto.MediaCrypto
import com.vaultguard.app.core.crypto.SealedBlob
import com.vaultguard.app.core.crypto.UnlockPolicy
import com.vaultguard.app.core.crypto.VaultCryptoService
import com.vaultguard.app.core.crypto.VaultFile
import com.vaultguard.app.core.crypto.VaultSession
import com.vaultguard.app.core.crypto.VideoCrypto
import com.vaultguard.app.core.crypto.fromBase64
import com.vaultguard.app.core.crypto.toBase64
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.file.FileCipher
import com.vaultguard.app.core.file.FileCrypto
import com.vaultguard.app.core.file.FilePreview
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.file.FileSpace
import com.vaultguard.app.core.file.FileView
import com.vaultguard.app.core.file.FileViewKind
import com.vaultguard.app.core.media.DuplicateFinder
import com.vaultguard.app.core.media.DuplicateGroupIds
import com.vaultguard.app.core.media.ImageDigest
import com.vaultguard.app.core.media.ImageFingerprint
import com.vaultguard.app.core.media.NoteImageProcessor
import com.vaultguard.app.core.media.VideoDataSource
import com.vaultguard.app.core.model.FileEntry
import com.vaultguard.app.core.model.FileFulltextIndex
import com.vaultguard.app.core.model.FileIndex
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaIndex
import com.vaultguard.app.core.model.MediaKind
import com.vaultguard.app.core.model.MediaSource
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.NoteFulltextIndex
import com.vaultguard.app.core.model.NoteIndex
import com.vaultguard.app.core.model.NoteMeta
import com.vaultguard.app.core.model.SealedMediaArchive
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.note.NoteCipher
import com.vaultguard.app.core.note.NoteFulltext
import com.vaultguard.app.core.uc.Aes128Key
import com.vaultguard.app.core.uc.HlsPlaylistParser
import com.vaultguard.app.core.uc.SafDocuments
import com.vaultguard.app.core.uc.UcFolderResolver
import com.vaultguard.app.core.uc.UcFormatDetector
import com.vaultguard.app.core.uc.UcImportRequest
import com.vaultguard.app.core.uc.UcImporter
import com.vaultguard.app.core.uc.UcInputKind
import com.vaultguard.app.core.uc.UcUnsupportedException
import androidx.media3.datasource.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface UnlockResult {
    data object Success : UnlockResult
    /** 密码错误但未触发锁定（第 1 次错误）；failedAttempts 为累计连续错误次数 */
    data class WrongPassword(
        val failedAttempts: Int = 1,
        val remainingAttempts: Int = UnlockPolicy.remainingAttempts(failedAttempts)
    ) : UnlockResult
    data class LockedOut(
        val remainingMillis: Long,
        val failedAttempts: Int = 0
    ) : UnlockResult
    /** 连续输错 5 次：已清空保险箱全部数据并初始化应用（需要重新设置主密码） */
    data object Wiped : UnlockResult
    data class Error(val message: String) : UnlockResult
}

sealed interface ImportResult {
    data object Success : ImportResult
    data object WrongPassword : ImportResult
    data object InvalidFormat : ImportResult
    data class Error(val message: String) : ImportResult
}

/** 批量加密相册图片的结果；仅成功加密的 URI 才交给系统删除 */
data class MediaAddOutcome(
    val added: Int,
    val failed: Int,
    val uris: List<Uri>
)

/** 重复图片分组（entries 已按 ID 映射回媒体条目） */
data class DuplicateGroup(
    val entries: List<MediaEntry>,
    val exact: Boolean,
    val minDistance: Int
)

/** 保存条目及其图片备注的结果 */
data class NoteSaveOutcome(
    val item: VaultItem,
    val added: Int,
    val failed: Int,
    val removed: Int
)

/** 批量加密文件的结果：added 成功数量；insufficientSpace 因剩余空间不足跳过；failed 读取/写入失败 */
data class FileImportOutcome(
    val added: Int,
    val failed: Int,
    val insufficientSpace: Int = 0
)

/** 批量加密视频的结果；区分 MediaStore 与文件选择器来源，便于各自走对应的删除流程 */
data class VideoAddOutcome(
    val added: Int,
    val failed: Int,
    val mediaStoreUris: List<Uri>,
    val otherUris: List<Uri>,
    val insufficientSpace: Int = 0
)

/** 领域层：管理内存会话、条目 CRUD、加密图片、失败退避、导入导出与设置 */
class VaultRepository(
    private val crypto: VaultCryptoService,
    private val store: VaultStore,
    private val mediaStore: EncryptedMediaStore,
    private val exportImport: ExportImportService,
    val settings: SettingsStore
) {
    private var session: VaultSession? = null
    private var cachedFile: VaultFile? = null
    /** 串行化视频缩略图回填，避免列表/回收站同时为同一条目重复解密 */
    private val thumbMutex = Mutex()
    /** 已确认无法提取首帧的视频 ID，避免每次刷新列表都反复尝试 */
    private val thumbBackfillFailed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** 各资产域内存缓存的统一清理入口（锁定 / 导入备份时一次性清理，见 init 块登记） */
    val domainMemory = DomainMemory()

    val isInitialized: Boolean get() = store.exists()
    val isUnlocked: Boolean get() = session?.isLocked == false
    val autoLockSeconds: Int get() = settings.autoLockSeconds
    val clipboardClearSeconds: Int get() = settings.clipboardClearSeconds
    /** 保险箱加密文件的绝对存储目录（仅本应用私有目录，供设置页安全状态展示） */
    val storageRootPath: String get() = store.rootDir.absolutePath

    fun items(): List<VaultItem> = session?.items?.toList() ?: emptyList()

    fun findItem(id: String): VaultItem? = session?.find(id)

    private suspend fun currentFile(): VaultFile =
        cachedFile ?: store.read()?.also { cachedFile = it } ?: error("保险箱尚未初始化")

    suspend fun createVault(password: CharArray): UnlockResult {
        if (store.exists()) return UnlockResult.Error("保险箱已存在")
        val fresh = crypto.createVault(password)
        store.write(fresh)
        cachedFile = fresh
        return unlockWithPassword(password)
    }

    suspend fun unlockWithPassword(password: CharArray): UnlockResult {
        val file = store.read() ?: return UnlockResult.Error("未找到保险箱文件")
        val now = System.currentTimeMillis()
        if (file.lockedUntil > now) {
            cachedFile = file
            return UnlockResult.LockedOut(file.lockedUntil - now, file.failedAttempts)
        }
        return try {
            val result = crypto.unlockWithPassword(password, file)
            result.fold(
                onSuccess = { unlocked ->
                    session?.lock()
                    session = unlocked
                    cachedFile = file.copy(failedAttempts = 0, lockedUntil = 0L)
                    store.write(cachedFile!!)
                    UnlockResult.Success
                },
                onFailure = { recordFailedAttempt(file, now) }
            )
        } catch (t: Exception) {
            UnlockResult.Error(t.message ?: "解锁失败")
        }
    }

    private suspend fun recordFailedAttempt(file: VaultFile, now: Long): UnlockResult {
        val attempts = file.failedAttempts + 1
        // 连续输错第 5 次：清空全部数据并初始化应用
        if (UnlockPolicy.shouldWipe(attempts)) {
            wipeAllData()
            return UnlockResult.Wiped
        }
        val lockout = UnlockPolicy.lockoutMillisAfter(attempts)
        val until = if (lockout > 0L) now + lockout else 0L
        cachedFile = file.copy(failedAttempts = attempts, lockedUntil = until)
        runCatching { store.write(cachedFile!!) }
        return if (lockout > 0L) {
            UnlockResult.LockedOut(lockout, attempts)
        } else {
            UnlockResult.WrongPassword(attempts)
        }
    }

    /**
     * 连续输错 5 次后的彻底清理：锁定并清空会话/内存缓存，删除保险箱目录下全部密文
     * （主文件/备份、媒体、笔记、文件、索引、审计、聊天记录、AI 自检档案）并重置本地偏好。
     * 模型文件与缓存由 ViewModel 在收到 Wiped 后一并清理，使应用回到首次安装状态。
     */
    suspend fun wipeAllData() {
        session?.lock()
        session = null
        cachedFile = null
        domainMemory.clearAll()
        runCatching { mediaStore.purgeAll() }
        runCatching { store.rootDir.listFiles()?.forEach { it.deleteRecursively() } }
        // 清空后重建媒体密文目录，保证重置后首次导入图片/视频/文件仍可正常写入
        runCatching { File(store.rootDir, "media").mkdirs() }
        runCatching { settings.clear() }
    }

    suspend fun addItem(item: VaultItem): VaultItem {
        val active = requireSession()
        val saved = item.copy(createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis())
        active.upsert(saved)
        persist()
        return saved
    }

    suspend fun updateItem(item: VaultItem): VaultItem {
        val active = requireSession()
        val saved = item.copy(updatedAt = System.currentTimeMillis())
        active.upsert(saved)
        persist()
        return saved
    }

    suspend fun deleteItem(id: String) {
        val active = requireSession()
        val item = active.find(id)
        val entries = readMediaIndex(currentFile(), active.masterKey).entries
        val removedIds = (entries.filter { it.ownerItemId == id }.map { it.id } + item?.noteImageIds.orEmpty()).distinct()
        active.remove(id)
        persistAll(entries.filterNot { it.ownerItemId == id })
        removedIds.forEach { mediaStore.delete(it) }
    }

    /**
     * 保存条目并同步处理图片备注：
     * 新选图片重新编码（剥离 EXIF、长边压缩）→ 用 VMK 逐张加密 → 写入媒体目录；
     * 被移除的备注图片与条目字段在同一次密文落盘中一起更新，最后再删密文文件。
     */
    suspend fun saveItemWithNoteImages(
        context: Context,
        item: VaultItem,
        newUris: List<Uri>,
        removedIds: List<String>,
        onProgress: (index: Int, total: Int) -> Unit = { _, _ -> }
    ): NoteSaveOutcome = withContext(Dispatchers.IO) {
        val active = requireSession()
        val existingItem = active.find(item.id)
        val oldEntries = readMediaIndex(currentFile(), active.masterKey).entries
        val oldIds = existingItem?.noteImageIds.orEmpty()
        val removeSet = removedIds.toSet()
        val added = mutableListOf<MediaEntry>()
        var failed = 0

        newUris.forEachIndexed { index, uri ->
            onProgress(index, newUris.size)
            val fallbackName = if (MediaAlbumService.isMediaStoreUri(uri)) {
                MediaAlbumService.displayName(context, uri)
            } else null
            val prepared = NoteImageProcessor.prepare(context, uri, fallbackName)
            if (prepared == null) {
                failed++
                return@forEachIndexed
            }
            val imageId = UUID.randomUUID().toString()
            val fingerprint = ImageFingerprint.compute(prepared.bytes)
            val sealed = try {
                MediaCrypto.sealNote(active.masterKey, item.id, imageId, prepared.bytes)
            } finally {
                prepared.bytes.wipe()
            }
            runCatching { mediaStore.write(imageId, sealed) }
                .onSuccess {
                    added.add(
                        MediaEntry(
                            id = imageId,
                            name = prepared.name,
                            mime = prepared.mime,
                            size = sealed.size.toLong(),
                            addedAt = System.currentTimeMillis(),
                            kind = MediaKind.IMAGE,
                            ownerItemId = item.id,
                            sha256 = fingerprint.sha256,
                            perceptualHash = fingerprint.perceptualHash
                        )
                    )
                }
                .onFailure { failed++ }
        }

        val keepIds = oldIds.filterNot { it in removeSet }
        val now = System.currentTimeMillis()
        val saved = item.copy(
            noteImageIds = keepIds + added.map { it.id },
            createdAt = existingItem?.createdAt ?: item.createdAt,
            updatedAt = now
        )
        active.upsert(saved)

        val removedEntryIds = oldEntries
            .filter { it.ownerItemId == item.id && (it.id in removeSet || it.id !in keepIds) }
            .map { it.id }
        val remainingEntries = oldEntries.filterNot {
            it.ownerItemId == item.id && (it.id in removeSet || it.id !in keepIds)
        } + added
        persistAll(remainingEntries)
        removedEntryIds.forEach { mediaStore.delete(it) }
        NoteSaveOutcome(saved, added.size, failed, removedEntryIds.size)
    }

    suspend fun changeMasterPassword(oldPassword: CharArray, newPassword: CharArray): Boolean {
        val file = currentFile()
        return crypto.changeMasterPassword(oldPassword, newPassword, file).fold(
            onSuccess = { updated ->
                cachedFile = updated
                store.write(updated)
                true
            },
            onFailure = { false }
        )
    }

    // ---------------- 加密图片 ----------------

    private suspend fun allEntries(): List<MediaEntry> {
        val active = requireSession()
        return readMediaIndex(currentFile(), active.masterKey)
            .entries.filter { !it.isTrashed }
            .sortedByDescending { it.addedAt }
    }

    /** 可被 AI 搜索/操作的媒体（相册图片 + 视频，不含备注图与回收站） */
    suspend fun searchableMedia(): List<MediaEntry> = allEntries().filter { !it.isNoteImage }

    suspend fun mediaByIds(ids: List<String>): List<MediaEntry> {
        if (ids.isEmpty()) return emptyList()
        val byId = allEntries().associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    /** 回收站条目（最新移入的在前，不含备注图） */
    suspend fun trashEntries(): List<MediaEntry> {
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries
        return entries.filter { it.isTrashed && !it.isNoteImage }.sortedByDescending { it.deletedAt }
    }

    /** 批量改标签（先移除后添加）；返回实际发生变化的媒体数量 */
    suspend fun updateMediaTags(ids: List<String>, add: List<String>, remove: List<String>): Int {
        if (ids.isEmpty()) return 0
        val active = requireSession()
        val entries = readMediaIndex(currentFile(), active.masterKey).entries.toMutableList()
        val idSet = ids.toSet()
        val addClean = add.map { it.trim() }.filter { it.isNotEmpty() }.map { it.take(MAX_TAG_LENGTH) }.distinct()
        val removeClean = remove.map { it.trim() }.filter { it.isNotEmpty() }.map { it.take(MAX_TAG_LENGTH) }.toSet()
        var changed = 0
        for (i in entries.indices) {
            val e = entries[i]
            if (e.id !in idSet || e.isNoteImage || e.isTrashed) continue
            val tags = (e.tags.filterNot { it in removeClean || it in addClean } + addClean).distinct().take(MAX_TAGS)
            if (tags != e.tags) {
                entries[i] = e.copy(tags = tags)
                changed++
            }
        }
        if (changed > 0) saveMediaIndex(entries)
        return changed
    }

    /** 把媒体加入相册（空串表示移出相册）；返回实际发生变化的数量 */
    suspend fun setMediaAlbum(ids: List<String>, album: String): Int {
        if (ids.isEmpty()) return 0
        val clean = album.trim().take(MAX_ALBUM_LENGTH)
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries.toMutableList()
        val idSet = ids.toSet()
        var changed = 0
        for (i in entries.indices) {
            val e = entries[i]
            if (e.id !in idSet || e.isNoteImage || e.isTrashed) continue
            if (e.album != clean) {
                entries[i] = e.copy(album = clean)
                changed++
            }
        }
        if (changed > 0) saveMediaIndex(entries)
        return changed
    }

    /** 移入回收站（可恢复）；返回受影响数量 */
    suspend fun trashMedia(ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries.toMutableList()
        val idSet = ids.toSet()
        var changed = 0
        for (i in entries.indices) {
            val e = entries[i]
            if (e.id !in idSet || e.isNoteImage || e.isTrashed) continue
            entries[i] = e.copy(deletedAt = now)
            changed++
        }
        if (changed > 0) saveMediaIndex(entries)
        return changed
    }

    /** 从回收站恢复 */
    suspend fun restoreTrash(ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries.toMutableList()
        val idSet = ids.toSet()
        var changed = 0
        for (i in entries.indices) {
            val e = entries[i]
            if (e.id !in idSet || !e.isTrashed) continue
            entries[i] = e.copy(deletedAt = 0L)
            changed++
        }
        if (changed > 0) saveMediaIndex(entries)
        return changed
    }

    /** 清空回收站（媒体与笔记）：先落盘索引，再删除对应密文与缩略图 / 视频索引 */
    suspend fun emptyTrash(): Int {
        val active = requireSession()
        val vmk = active.masterKey
        val entries = readMediaIndex(currentFile(), vmk).entries
        val targets = entries.filter { it.isTrashed && !it.isNoteImage }
        if (targets.isNotEmpty()) {
            saveMediaIndex(entries.filterNot { it.isTrashed && !it.isNoteImage })
            targets.forEach { mediaStore.delete(it.id) }
            targets.filter { it.isVideo }.forEach { deleteVideoIndexFile(it.id) }
        }
        val noteTrashIds = runCatching { loadNoteIndex(vmk).notes.filter { it.isTrashed }.map { it.id } }
            .getOrDefault(emptyList())
        val removedNotes = purgeTrashedNotes(vmk, noteTrashIds)
        val fileTrashIds = runCatching { loadFileIndex(vmk).files.filter { it.isTrashed }.map { it.id } }
            .getOrDefault(emptyList())
        val removedFiles = purgeTrashedFiles(vmk, fileTrashIds)
        return targets.size + removedNotes + removedFiles
    }

    /** 加密相册里的图片（不含视频，也不含条目图片备注） */
    suspend fun mediaEntries(): List<MediaEntry> = allEntries().filter { !it.isVideo && !it.isNoteImage }

    /** 加密视频 */
    suspend fun videoEntries(): List<MediaEntry> = allEntries().filter { it.isVideo }

    /** 某条目绑定的图片备注，按 noteImageIds 顺序返回 */
    suspend fun noteEntries(itemId: String): List<MediaEntry> {
        val byId = readMediaIndex(currentFile(), requireSession().masterKey).entries
            .filter { it.ownerItemId == itemId }
            .associateBy { it.id }
        val ordered = findItem(itemId)?.noteImageIds.orEmpty().mapNotNull { byId[it] }
        return (ordered + byId.values.filter { it.id !in ordered.map { e -> e.id } }).distinctBy { it.id }
    }

    /** 所有条目的图片备注映射（仅非空条目），供详情页与图片备注浏览使用 */
    suspend fun allNoteEntries(): Map<String, List<MediaEntry>> {
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries
            .filter { it.isNoteImage }
            .groupBy { it.ownerItemId!! }
        return items().associate { item ->
            val byId = entries[item.id].orEmpty().associateBy { it.id }
            val ordered = item.noteImageIds.mapNotNull { byId[it] }
            val extra = entries[item.id].orEmpty().filter { it.id !in ordered.map { e -> e.id } }
            item.id to (ordered + extra).distinctBy { it.id }
        }.filterValues { it.isNotEmpty() }
    }

    suspend fun readNoteImageBytes(itemId: String, imageId: String): ByteArray? = withContext(Dispatchers.IO) {
        val active = requireSession()
        val owned = readMediaIndex(currentFile(), active.masterKey).entries
            .any { it.id == imageId && it.ownerItemId == itemId }
        if (!owned) return@withContext null
        val sealed = mediaStore.read(imageId) ?: return@withContext null
        MediaCrypto.openNote(active.masterKey, itemId, imageId, sealed)
    }

    suspend fun deleteNoteImage(itemId: String, imageId: String) {
        val active = requireSession()
        val item = active.find(itemId) ?: return
        val entries = readMediaIndex(currentFile(), active.masterKey).entries
        if (entries.none { it.id == imageId && it.ownerItemId == itemId } && imageId !in item.noteImageIds) return
        active.upsert(
            item.copy(
                noteImageIds = item.noteImageIds.filterNot { it == imageId },
                updatedAt = System.currentTimeMillis()
            )
        )
        persistAll(entries.filterNot { it.id == imageId && it.ownerItemId == itemId })
        mediaStore.delete(imageId)
    }

    // ---------------- 图库查重与本地 AI 结果 ----------------

    /** 为历史图片补算 SHA-256 / 感知哈希（新导入的图片已在入库时计算） */
    private suspend fun ensureGalleryFingerprints(
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<MediaEntry> {
        val active = requireSession()
        val entries = readMediaIndex(currentFile(), active.masterKey).entries.toMutableList()
        val pending = entries.filter {
            !it.isVideo && !it.isNoteImage && !it.isTrashed && (it.sha256.isBlank() || it.perceptualHash.isBlank())
        }
        if (pending.isEmpty()) return entries
        pending.forEachIndexed { index, entry ->
            onProgress(index, pending.size)
            val bytes = runCatching {
                mediaStore.read(entry.id)?.let { MediaCrypto.open(active.masterKey, entry.id, it) }
            }.getOrNull()
            if (bytes != null) {
                val fp = try {
                    ImageFingerprint.compute(bytes)
                } finally {
                    bytes.wipe()
                }
                val at = entries.indexOfFirst { it.id == entry.id }
                if (at >= 0) {
                    entries[at] = entries[at].copy(
                        sha256 = fp.sha256,
                        perceptualHash = fp.perceptualHash
                    )
                }
            }
        }
        onProgress(pending.size, pending.size)
        saveMediaIndex(entries)
        return entries
    }

    /** 对加密相册图片做完全相同 + 近似重复检查，返回 ≥2 张的分组 */
    suspend fun findDuplicateGroups(
        threshold: Int = DuplicateFinder.DEFAULT_THRESHOLD,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val entries = ensureGalleryFingerprints(onProgress).filter { !it.isVideo && !it.isNoteImage && !it.isTrashed }
        val byId = entries.associateBy { it.id }
        val ids = DuplicateFinder.group(
            entries.map { ImageDigest(it.id, it.sha256, it.perceptualHash) },
            threshold
        )
        ids.map { g: DuplicateGroupIds ->
            DuplicateGroup(g.ids.mapNotNull { byId[it] }, g.exact, g.minDistance)
        }
    }

    /** 批量删除相册图片密文（用于「保留一张、删除其余」）；一次落盘索引 */
    suspend fun deleteGalleryImages(ids: List<String>) {
        if (ids.isEmpty()) return
        val active = requireSession()
        val idSet = ids.toSet()
        val entries = readMediaIndex(currentFile(), active.masterKey).entries
        val targets = entries.filter { it.id in idSet && !it.isNoteImage && !it.isTrashed }
        if (targets.isEmpty()) return
        val remaining = entries.filterNot { it.id in idSet && !it.isNoteImage && !it.isTrashed }
        saveMediaIndex(remaining)
        targets.forEach { mediaStore.delete(it.id) }
    }

    /** 把本地模型的图片分析结果写回加密媒体索引 */
    suspend fun saveMediaAiResult(
        id: String,
        caption: String,
        tags: List<String>,
        category: String,
        model: String
    ) {
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries.toMutableList()
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return
        entries[index] = entries[index].copy(
            aiCaption = caption.take(300),
            aiTags = tags.map { it.take(20) }.filter { it.isNotBlank() }.distinct().take(8),
            aiCategory = category.take(20),
            aiAnalyzedAt = System.currentTimeMillis(),
            aiModel = model.take(40)
        )
        saveMediaIndex(entries)
    }

    /** 把 AI 描述追加/写入条目文字备注（只追加到 note 字段，不改任何敏感字段） */
    suspend fun appendItemNote(itemId: String, text: String) {
        val active = requireSession()
        val item = active.find(itemId) ?: return
        val clean = text.trim().take(300)
        if (clean.isBlank()) return
        val note = if (item.note.isBlank()) clean else item.note.trimEnd() + "\n" + clean
        active.upsert(item.copy(note = note.take(2000), updatedAt = System.currentTimeMillis()))
        persist()
    }

    private var indexCache: MediaIndex? = null

    private fun readMediaIndex(file: VaultFile, vmk: ByteArray): MediaIndex {
        indexCache?.let { return it }
        val blob = file.sealedMediaIndex ?: return MediaIndex()
        return MediaCrypto.openIndex(vmk, blob).also { indexCache = it }
    }

    private suspend fun saveMediaIndex(entries: List<MediaEntry>) = persistAll(entries)

    /** 一次性落盘条目密文与（可选的）媒体索引密文，避免两者分两次写导致不一致 */
    private suspend fun persistAll(entries: List<MediaEntry>?) = withContext(Dispatchers.IO) {
        val active = requireSession()
        val base = currentFile()
        val index = entries?.let { MediaIndex(it) }
        val sealedIndex = index?.let { MediaCrypto.sealIndex(active.masterKey, it) } ?: base.sealedMediaIndex
        val updated = base.copy(
            items = crypto.sealAll(active.items, active.masterKey),
            sealedMediaIndex = sealedIndex,
            updatedAt = System.currentTimeMillis()
        )
        cachedFile = updated
        if (index != null) indexCache = index
        store.write(updated)
    }

    /** 逐张加密相册图片，不限制张数；全部加密成功写入私有目录后才更新索引 */
    suspend fun addMediaFromUris(context: Context, uris: List<Uri>): MediaAddOutcome = withContext(Dispatchers.IO) {
        val active = requireSession()
        val entries = readMediaIndex(currentFile(), active.masterKey).entries.toMutableList()
        val succeededUris = mutableListOf<Uri>()
        var failed = 0
        for (uri in uris) {
            val raw = MediaAlbumService.readBytes(context, uri)
            if (raw == null) {
                failed++
                continue
            }
            val id = UUID.randomUUID().toString()
            val fingerprint = ImageFingerprint.compute(raw)
            val sealed = try {
                MediaCrypto.seal(active.masterKey, id, raw)
            } finally {
                raw.wipe()
            }
            val name = MediaAlbumService.displayName(context, uri) ?: "图片-${entries.size + 1}"
            val mime = MediaAlbumService.mimeType(context, uri) ?: "image/jpeg"
            runCatching { mediaStore.write(id, sealed) }
                .onSuccess {
                    entries.add(
                        MediaEntry(
                            id = id,
                            name = name,
                            mime = mime,
                            size = sealed.size.toLong(),
                            sha256 = fingerprint.sha256,
                            perceptualHash = fingerprint.perceptualHash,
                            source = MediaSource.ALBUM
                        )
                    )
                    succeededUris.add(uri)
                }
                .onFailure { failed++ }
        }
        if (succeededUris.isNotEmpty()) saveMediaIndex(entries)
        MediaAddOutcome(succeededUris.size, failed, succeededUris)
    }

    /**
     * 逐个流式加密视频：分块 AES-256-GCM 直接写私有目录（不把整个视频读进内存），
     * 同时提取时长/尺寸与首帧缩略图（缩略图同样加密保存）。
     * 每成功一个立即落盘索引，单个失败不影响其他视频。
     */
    suspend fun addVideosFromUris(
        context: Context,
        uris: List<Uri>,
        onProgress: (index: Int, total: Int, name: String) -> Unit = { _, _, _ -> }
    ): VideoAddOutcome = withContext(Dispatchers.IO) {
        val active = requireSession()
        val entries = readMediaIndex(currentFile(), active.masterKey).entries.toMutableList()
        val storeUris = mutableListOf<Uri>()
        val otherUris = mutableListOf<Uri>()
        var failed = 0
        var lowSpace = 0
        val total = uris.size
        for ((index, uri) in uris.withIndex()) {
            val name = MediaAlbumService.displayName(context, uri) ?: "视频-${entries.size + 1}"
            onProgress(index, total, name)
            // 每个视频开始前重新确认会话：中途被锁定则立即中止，避免用已清零的密钥加密
            val vmk = requireSession().masterKey
            val id = UUID.randomUUID().toString()
            val info = runCatching { MediaAlbumService.readVideoInfo(context, uri) }
                .getOrDefault(VideoInfo())
            val estimated = (if (info.sizeBytes > 0) info.sizeBytes else 0L) +
                VideoCrypto.HEADER_BYTES + SPACE_SAFETY_MARGIN
            if (info.sizeBytes > 0 && mediaStore.usableSpace() < estimated) {
                failed++
                lowSpace++
                continue
            }
            val target = mediaStore.fileFor(id)
            val temp = File(target.parentFile, "${target.name}.tmp")
            val meta = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    VideoCrypto.encryptToFile(vmk, id, input, temp)
                } ?: error("无法读取视频文件")
            }.getOrNull()
            if (meta == null || !temp.renameTo(target)) {
                runCatching { temp.delete() }
                runCatching { target.delete() }
                failed++
                continue
            }
            // 缩略图失败不影响视频入库（列表页会显示占位图标）
            runCatching {
                val sealedThumb = sealVideoThumb(context, uri, id, vmk)
                if (sealedThumb != null) mediaStore.write(id, sealedThumb, ".thumb")
            }
            val mime = MediaAlbumService.mimeType(context, uri)
                ?.takeIf { it.startsWith("video/") } ?: guessVideoMime(name)
            entries.add(
                MediaEntry(
                    id = id,
                    name = name,
                    mime = mime,
                    size = target.length(),
                    kind = MediaKind.VIDEO,
                    durationMs = info.durationMs,
                    width = info.width,
                    height = info.height,
                    source = if (MediaAlbumService.isQuarkSource(name)) MediaSource.QUARK else MediaSource.LOCAL
                )
            )
            saveMediaIndex(entries)
            if (MediaAlbumService.isMediaStoreUri(uri)) storeUris.add(uri) else otherUris.add(uri)
        }
        VideoAddOutcome(storeUris.size + otherUris.size, failed, storeUris, otherUris, lowSpace)
    }

    private fun sealVideoThumb(context: Context, uri: Uri, id: String, vmk: ByteArray): ByteArray? {
        val bitmap = MediaAlbumService.extractVideoFrame(context, uri, 360) ?: return null
        return sealBitmapThumb(bitmap, id, vmk)
    }

    /** 从已加密入库的视频密文提取第一帧并封装为加密缩略图（不产生明文临时文件） */
    private fun sealVideoThumbFromEncrypted(file: File, id: String, vmk: ByteArray): ByteArray? {
        val bitmap = MediaAlbumService.extractEncryptedVideoFrame(file, vmk, id, 360) ?: return null
        return sealBitmapThumb(bitmap, id, vmk)
    }

    private fun sealBitmapThumb(bitmap: Bitmap, id: String, vmk: ByteArray): ByteArray? {
        return try {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 72, out)) return null
            MediaCrypto.sealThumb(vmk, id, out.toByteArray())
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    private fun guessVideoMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "ts" -> "video/mp2t"
        "flv" -> "video/x-flv"
        else -> "video/mp4"
    }

    /**
     * 解密视频缩略图（JPEG 字节）。
     * 若该视频还没有缩略图（旧版导入的 m3u8 合并视频、或导入时提取失败），
     * 则从加密视频回填第一帧并加密保存，保证视频列表默认都有缩略图。
     */
    suspend fun readMediaThumb(id: String): ByteArray? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        mediaStore.read(id, ".thumb")?.let { return@withContext MediaCrypto.openThumb(vmk, id, it) }
        val sealed = thumbMutex.withLock {
            mediaStore.read(id, ".thumb") ?: run {
                if (id in thumbBackfillFailed) return@withLock null
                if (!mediaStore.fileFor(id).exists()) return@withLock null
                val generated = runCatching {
                    sealVideoThumbFromEncrypted(mediaStore.fileFor(id), id, vmk)
                }.getOrNull()
                if (generated == null) {
                    // 锁定/切换会话导致的失败不记入永久失败表，重新解锁后仍可回填
                    if (isUnlocked) thumbBackfillFailed.add(id)
                    null
                } else {
                    runCatching { mediaStore.write(id, generated, ".thumb") }
                    generated
                }
            }
        } ?: return@withContext null
        MediaCrypto.openThumb(vmk, id, sealed)
    }

    /** 生成可被 Media3 直接读取的解密数据源（按需分块解密，不落明文临时文件） */
    fun newVideoDataSource(id: String): DataSource =
        VideoDataSource(mediaStore.fileFor(id), id) { requireSession().masterKey }

    suspend fun readMediaBytes(id: String): ByteArray? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val sealed = mediaStore.read(id) ?: return@withContext null
        MediaCrypto.open(vmk, id, sealed)
    }

    suspend fun deleteMedia(id: String) {
        val entries = readMediaIndex(currentFile(), requireSession().masterKey).entries.toMutableList()
        val removed = entries.filter { it.id == id }
        if (entries.removeAll { it.id == id }) {
            mediaStore.delete(id)
            // 永久删除视频时一并清理片段索引缓存文件（回收站期间保留，恢复后仍可搜索）
            removed.filter { it.isVideo }.forEach { deleteVideoIndexFile(it.id) }
            saveMediaIndex(entries)
        }
    }

    // ---------------- 视频 AI 片段索引（加密缓存 vault/index/video_segments/<videoId>.enc.json） ----------------

    private val videoIndexCache = ConcurrentHashMap<String, VideoSegmentIndex>()

    /** 索引文件的读改写串行锁：避免并发保存互相覆盖或争用同一个临时文件（v1.17） */
    private val videoIndexIoLock = Any()

    private val videoIndexDir: File get() = File(store.rootDir, "index/video_segments")

    private fun videoIndexFile(videoId: String): File {
        val safe = videoId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "_" }
        return File(videoIndexDir, "$safe.enc.json")
    }

    private fun videoIndexBackupFile(target: File): File = File(target.parentFile, "${target.name}.bak")
    private fun videoIndexTempFile(target: File): File = File(target.parentFile, "${target.name}.tmp")

    private fun readIndexFile(vmk: ByteArray, videoId: String, file: File): VideoSegmentIndex? {
        if (!file.isFile) return null
        return runCatching { VideoIndexCipher.open(vmk, videoId, file.readText(Charsets.UTF_8)) }
            .getOrNull()
            ?.takeIf { it.videoId == videoId }
    }

    /**
     * 读取视频索引（v1.17）：优先主文件；主文件缺失或损坏时依次尝试上次写入的临时文件与备份文件，
     * 恢复成功后立即回写主文件，避免写盘瞬间被杀/文件损坏导致已完成索引丢失。
     */
    private fun readVideoIndexFile(vmk: ByteArray, videoId: String): VideoSegmentIndex? {
        val target = videoIndexFile(videoId)
        readIndexFile(vmk, videoId, target)?.let { return it }
        val candidates = listOf(videoIndexTempFile(target), videoIndexBackupFile(target))
        for (candidate in candidates) {
            val recovered = readIndexFile(vmk, videoId, candidate) ?: continue
            runCatching {
                synchronized(videoIndexIoLock) {
                    if (!target.exists()) {
                        if (!moveReplace(candidate, target)) candidate.copyTo(target, overwrite = true)
                    } else {
                        // 主文件存在但无法解密：用独立中转文件原子替换，失败也不留下半截主文件
                        val tmp = File(target.parentFile, "${target.name}.recover")
                        candidate.copyTo(tmp, overwrite = true)
                        if (!moveReplace(tmp, target)) {
                            tmp.delete()
                            candidate.copyTo(target, overwrite = true)
                        }
                    }
                }
            }
            return recovered
        }
        return null
    }

    /** 同目录原子移动替换：优先 ATOMIC_MOVE，其次普通 move，最后 renameTo */
    private fun moveReplace(source: File, target: File): Boolean {
        runCatching {
            Files.move(
                source.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        }.onSuccess { return true }
        runCatching {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onSuccess { return true }
        return runCatching { source.renameTo(target) }.getOrDefault(false)
    }

    /**
     * 原子写入加密索引（v1.17 修复偶发丢失）：
     * - 不再先删目标文件再改名（旧实现删除与改名之间被杀会丢失索引，并发保存还会争用同一个 .tmp）；
     * - 写临时文件并 fsync 后用原子 move 替换目标（同目录 rename 在 Android 上原子覆盖）；
     * - 成功后再原子更新一份 .bak 备份，主文件异常时可在 [readVideoIndexFile] 中自动恢复；
     * - 读改写都在 [videoIndexIoLock] 内串行执行。
     */
    private fun writeVideoIndexFile(vmk: ByteArray, index: VideoSegmentIndex) {
        val text = VideoIndexCipher.seal(vmk, index)
        val target = videoIndexFile(index.videoId)
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = videoIndexTempFile(target)
        synchronized(videoIndexIoLock) {
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                    out.flush()
                    runCatching { out.fd.sync() }
                }
                if (!moveReplace(tmp, target)) {
                    // 极少数文件系统不支持同目录 move：写到独立 .new 再整体替换，避免直接覆盖留下半截文件
                    val fresh = File(target.parentFile, "${target.name}.new")
                    tmp.copyTo(fresh, overwrite = true)
                    if (!moveReplace(fresh, target)) fresh.copyTo(target, overwrite = true)
                    runCatching { fresh.delete() }
                }
                // 备份只在主文件写成功后更新，并经 .bak.tmp 中转，避免写一半的备份覆盖旧备份
                runCatching {
                    val bak = videoIndexBackupFile(target)
                    val bakTmp = File(target.parentFile, "${bak.name}.tmp")
                    target.copyTo(bakTmp, overwrite = true)
                    if (!moveReplace(bakTmp, bak)) bakTmp.delete()
                }
            } finally {
                runCatching { if (tmp.exists()) tmp.delete() }
            }
        }
    }

    private fun deleteVideoIndexFile(videoId: String) {
        videoIndexCache.remove(videoId)
        synchronized(videoIndexIoLock) {
            val target = videoIndexFile(videoId)
            runCatching { target.delete() }
            runCatching { videoIndexTempFile(target).delete() }
            runCatching { videoIndexBackupFile(target).delete() }
            runCatching { File(target.parentFile, "${target.name}.new").delete() }
            runCatching { File(target.parentFile, "${target.name}.recover").delete() }
        }
    }

    /** 读取视频片段索引（内存缓存仅本次解锁期间有效，锁定后清空） */
    suspend fun readVideoSegmentIndex(videoId: String): VideoSegmentIndex? = withContext(Dispatchers.IO) {
        videoIndexCache[videoId]?.let { return@withContext it }
        val vmk = runCatching { requireSession().masterKey }.getOrNull() ?: return@withContext null
        val loaded = readVideoIndexFile(vmk, videoId)
        if (loaded != null && loaded.videoId == videoId) {
            videoIndexCache[videoId] = loaded
            loaded
        } else null
    }

    suspend fun saveVideoSegmentIndex(index: VideoSegmentIndex) = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        writeVideoIndexFile(vmk, index)
        videoIndexCache[index.videoId] = index
    }

    suspend fun deleteVideoSegmentIndex(videoId: String) = withContext(Dispatchers.IO) {
        deleteVideoIndexFile(videoId)
    }

    /**
     * 列出当前保险箱内全部视频片段索引（文件名即 videoId，AAD 与内容中的 videoId 绑定校验）。
     * v1.17：同时扫描遗留的 .tmp / .bak 文件，主文件丢失时由 [readVideoIndexFile] 自动恢复。
     */
    suspend fun listVideoIndexes(): List<VideoSegmentIndex> = withContext(Dispatchers.IO) {
        val vmk = runCatching { requireSession().masterKey }.getOrNull() ?: return@withContext emptyList()
        val files = videoIndexDir.listFiles()?.filter { it.isFile }.orEmpty()
        val ids = LinkedHashSet<String>()
        for (file in files) {
            val name = file.name
            when {
                name.endsWith(".enc.json") -> ids.add(name.removeSuffix(".enc.json"))
                name.endsWith(".enc.json.tmp") -> ids.add(name.removeSuffix(".enc.json.tmp"))
                name.endsWith(".enc.json.bak") -> ids.add(name.removeSuffix(".enc.json.bak"))
            }
        }
        ids.mapNotNull { id ->
            videoIndexCache[id] ?: readVideoIndexFile(vmk, id)
                ?.takeIf { it.videoId == id }
                ?.also { videoIndexCache[id] = it }
        }
    }

    /**
     * 安全取帧（供 VaultService.getVideoFrame 调用）：
     * 只对非回收站视频、时间点在时长范围内的请求取帧；从 SYV1 密文内存解密并解码，压缩为 JPEG；
     * 不写明文临时文件，任何失败返回 null（不抛异常）。
     */
    suspend fun readVideoFrame(videoId: String, tMs: Long, maxEdge: Int = 768): VideoFrame? =
        withContext(Dispatchers.IO) {
            if (tMs < 0L) return@withContext null
            val active = runCatching { requireSession() }.getOrNull() ?: return@withContext null
            val entry = runCatching {
                readMediaIndex(currentFile(), active.masterKey).entries.firstOrNull { it.id == videoId }
            }.getOrNull() ?: return@withContext null
            if (!entry.isVideo || entry.isTrashed) return@withContext null
            if (entry.durationMs > 0L && tMs >= entry.durationMs) return@withContext null
            val file = mediaStore.fileFor(videoId)
            if (!file.exists()) return@withContext null
            val bitmap = runCatching {
                MediaAlbumService.extractEncryptedVideoFrameAt(file, active.masterKey, videoId, tMs, maxEdge)
            }.getOrNull() ?: return@withContext null
            try {
                val jpeg = runCatching { MediaAlbumService.encodeJpeg(bitmap, 82) }.getOrNull()
                    ?: return@withContext null
                VideoFrame(
                    videoId = videoId,
                    tMs = tMs,
                    jpegBytes = jpeg,
                    width = bitmap.width,
                    height = bitmap.height
                )
            } finally {
                runCatching { bitmap.recycle() }
            }
        }

    // ---------------- 加密笔记（vault/notes/<id>.enc.json + notes-index + index/notes-fulltext.enc.json） ----------------
    // 笔记是 v1.11 新增的资产域：每条笔记一个独立密文文件（AAD 绑定 noteId），
    // 元数据索引与全文倒排索引都是可重建的加密缓存；内存缓存通过 DomainMemory 在锁定/导入时统一清空。

    private var noteIndexCache: NoteIndex? = null
    private val noteCache = ConcurrentHashMap<String, Note>()
    private var noteFulltextCache: NoteFulltextIndex? = null

    private val notesDir: File get() = File(store.rootDir, "notes")
    private val notesIndexFile: File get() = File(notesDir, NOTES_INDEX_FILE_NAME)
    private val noteFulltextFile: File get() = File(store.rootDir, "index/notes-fulltext.enc.json")

    private fun noteFile(id: String): File {
        val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "_" }
        return File(notesDir, "$safe.enc.json")
    }

    /** 原子写入文本密文：先写同目录 .tmp、fsync，再替换目标文件 */
    private fun writeAtomicText(target: File, text: String) {
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun readNoteFile(vmk: ByteArray, id: String): Note? {
        val file = noteFile(id)
        if (!file.exists()) return null
        return runCatching { NoteCipher.openNote(vmk, id, file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun readNoteIndexFile(vmk: ByteArray): NoteIndex? {
        val file = notesIndexFile
        if (!file.exists()) return null
        return runCatching { NoteCipher.openIndex(vmk, file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun writeNoteIndexFile(vmk: ByteArray, index: NoteIndex) {
        writeAtomicText(notesIndexFile, NoteCipher.sealIndex(vmk, index))
    }

    /** 从 vault/notes/ 下的逐条密文重建元数据索引（索引文件缺失/损坏时自动触发） */
    private fun rebuildNoteIndex(vmk: ByteArray): NoteIndex {
        val files = notesDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".enc.json") && it.name != NOTES_INDEX_FILE_NAME }
            .orEmpty()
        val metas = files.mapNotNull { file ->
            val id = file.name.removeSuffix(".enc.json")
            val note = readNoteFile(vmk, id) ?: return@mapNotNull null
            note.toMeta()
        }.sortedByDescending { it.updatedAt }
        return NoteIndex(metas)
    }

    private fun loadNoteIndex(vmk: ByteArray): NoteIndex {
        noteIndexCache?.let { return it }
        val fromDisk = readNoteIndexFile(vmk)
        if (fromDisk != null) {
            noteIndexCache = fromDisk
            return fromDisk
        }
        val rebuilt = rebuildNoteIndex(vmk)
        noteIndexCache = rebuilt
        runCatching { writeNoteIndexFile(vmk, rebuilt) }
        return rebuilt
    }

    private fun withMeta(index: NoteIndex, meta: NoteMeta): NoteIndex =
        NoteIndex(
            (index.notes.filterNot { it.id == meta.id } + meta).sortedByDescending { it.updatedAt }
        )

    private fun loadNoteFulltext(vmk: ByteArray, index: NoteIndex): NoteFulltextIndex {
        noteFulltextCache?.let { if (it.version == NoteFulltext.INDEX_VERSION) return it }
        val fromDisk = runCatching {
            val file = noteFulltextFile
            if (!file.exists()) null else NoteCipher.openFulltext(vmk, file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (fromDisk != null && fromDisk.version == NoteFulltext.INDEX_VERSION) {
            noteFulltextCache = fromDisk
            return fromDisk
        }
        val active = index.notes.filterNot { it.isTrashed }.mapNotNull { meta -> readNoteInternal(vmk, meta.id) }
        val rebuilt = NoteFulltext.build(active)
        noteFulltextCache = rebuilt
        runCatching { writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, rebuilt)) }
        return rebuilt
    }

    /** 仅由已处于 IO 调度器内的调用方使用（create/update/trash/restore/search/索引重建） */
    private fun readNoteInternal(vmk: ByteArray, id: String): Note? {
        noteCache[id]?.let { return it }
        val loaded = readNoteFile(vmk, id)
        if (loaded != null) noteCache[id] = loaded
        return loaded
    }

    /** 新建一条加密笔记：写正文密文 → 更新元数据索引与全文倒排索引（均立即落盘） */
    suspend fun createNote(title: String, content: String, tags: List<String>): Note = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val now = System.currentTimeMillis()
        val cleanContent = NoteFulltext.normalizeContent(content)
        val note = Note(
            id = UUID.randomUUID().toString(),
            title = NoteFulltext.normalizeTitle(title, cleanContent),
            content = cleanContent,
            tags = NoteFulltext.sanitizeTags(tags),
            createdAt = now,
            updatedAt = now,
            deletedAt = 0L
        )
        writeAtomicText(noteFile(note.id), NoteCipher.sealNote(vmk, note))
        noteCache[note.id] = note
        val nextIndex = withMeta(loadNoteIndex(vmk), note.toMeta())
        writeNoteIndexFile(vmk, nextIndex)
        noteIndexCache = nextIndex
        val fulltext = NoteFulltext.upsert(loadNoteFulltext(vmk, nextIndex), note, now)
        writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, fulltext))
        noteFulltextCache = fulltext
        note
    }

    /** 修改笔记（回收站里的笔记不可修改）；返回更新后的笔记，找不到返回 null。正文变化时清空过期的 AI 摘要与自动标签 */
    suspend fun updateNote(
        id: String,
        title: String? = null,
        content: String? = null,
        tags: List<String>? = null
    ): Note? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val index = loadNoteIndex(vmk)
        val meta = index.notes.firstOrNull { it.id == id } ?: return@withContext null
        if (meta.isTrashed) return@withContext null
        val existing = readNoteInternal(vmk, id) ?: return@withContext null
        if (existing.isTrashed) return@withContext null
        val now = System.currentTimeMillis()
        val nextContent = content?.let { NoteFulltext.normalizeContent(it) } ?: existing.content
        val nextTitle = title?.trim()?.take(NoteFulltext.MAX_TITLE)?.takeIf { it.isNotEmpty() } ?: existing.title
        val nextTags = tags?.let { NoteFulltext.sanitizeTags(it) } ?: existing.tags
        // 正文真的变了：旧的 AI 摘要 / 自动标签不再对应当前内容，一并清空（只改标题或标签时保留）
        val contentChanged = nextContent != existing.content
        val updated = existing.copy(
            title = nextTitle,
            content = nextContent,
            tags = nextTags,
            updatedAt = now,
            aiSummary = if (contentChanged) "" else existing.aiSummary,
            aiTags = if (contentChanged) emptyList() else existing.aiTags,
            aiSummaryAt = if (contentChanged) 0L else existing.aiSummaryAt,
            aiModel = if (contentChanged) "" else existing.aiModel
        )
        writeAtomicText(noteFile(id), NoteCipher.sealNote(vmk, updated))
        noteCache[id] = updated
        val nextIndex = withMeta(index, updated.toMeta())
        writeNoteIndexFile(vmk, nextIndex)
        noteIndexCache = nextIndex
        val fulltext = NoteFulltext.upsert(loadNoteFulltext(vmk, nextIndex), updated, now)
        writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, fulltext))
        noteFulltextCache = fulltext
        updated
    }

    /**
     * 保存一条笔记的 AI 摘要与自动标签（v1.16）：
     * - 只改 ai* 字段，不改正文、用户标签与 updatedAt（列表排序不变）；
     * - 同步更新加密元数据索引与全文倒排索引（摘要 / 自动标签可搜）；找不到或已回收站返回 null。
     */
    suspend fun saveNoteAiDigest(id: String, summary: String, tags: List<String>, model: String): Note? =
        withContext(Dispatchers.IO) {
            val cleanSummary = AiDocDigest.cleanSummary(summary)
            val cleanTags = AiDocDigest.cleanTags(tags)
            if (cleanSummary.isEmpty() && cleanTags.isEmpty()) return@withContext null
            val vmk = requireSession().masterKey
            val index = loadNoteIndex(vmk)
            val meta = index.notes.firstOrNull { it.id == id } ?: return@withContext null
            if (meta.isTrashed) return@withContext null
            val existing = readNoteInternal(vmk, id) ?: return@withContext null
            if (existing.isTrashed) return@withContext null
            val now = System.currentTimeMillis()
            val updated = existing.copy(
                aiSummary = cleanSummary,
                aiTags = cleanTags,
                aiSummaryAt = now,
                aiModel = model.take(40)
            )
            writeAtomicText(noteFile(id), NoteCipher.sealNote(vmk, updated))
            noteCache[id] = updated
            val nextIndex = withMeta(index, updated.toMeta())
            writeNoteIndexFile(vmk, nextIndex)
            noteIndexCache = nextIndex
            val fulltext = NoteFulltext.upsert(loadNoteFulltext(vmk, nextIndex), updated, now)
            writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, fulltext))
            noteFulltextCache = fulltext
            updated
        }

    /** 笔记移入回收站（可恢复）；返回受影响数量 */
    suspend fun trashNotes(ids: List<String>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        val vmk = requireSession().masterKey
        val index = loadNoteIndex(vmk)
        val idSet = ids.toSet()
        val now = System.currentTimeMillis()
        var workingIndex = index
        var fulltext = loadNoteFulltext(vmk, index)
        var changed = 0
        for (meta in index.notes) {
            if (meta.id !in idSet || meta.isTrashed) continue
            val note = readNoteInternal(vmk, meta.id) ?: continue
            if (note.isTrashed) continue
            val trashed = note.copy(deletedAt = now)
            writeAtomicText(noteFile(note.id), NoteCipher.sealNote(vmk, trashed))
            noteCache[note.id] = trashed
            workingIndex = withMeta(workingIndex, trashed.toMeta())
            fulltext = NoteFulltext.remove(fulltext, note.id, now)
            changed++
        }
        if (changed > 0) {
            writeNoteIndexFile(vmk, workingIndex)
            noteIndexCache = workingIndex
            writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, fulltext))
            noteFulltextCache = fulltext
        }
        changed
    }

    /** 从回收站恢复笔记（重新加入全文索引）；返回受影响数量 */
    suspend fun restoreNotes(ids: List<String>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        val vmk = requireSession().masterKey
        val index = loadNoteIndex(vmk)
        val idSet = ids.toSet()
        val now = System.currentTimeMillis()
        var workingIndex = index
        var fulltext = loadNoteFulltext(vmk, index)
        var changed = 0
        for (meta in index.notes) {
            if (meta.id !in idSet || !meta.isTrashed) continue
            val note = readNoteInternal(vmk, meta.id) ?: continue
            if (!note.isTrashed) continue
            val restored = note.copy(deletedAt = 0L)
            writeAtomicText(noteFile(note.id), NoteCipher.sealNote(vmk, restored))
            noteCache[note.id] = restored
            workingIndex = withMeta(workingIndex, restored.toMeta())
            fulltext = NoteFulltext.upsert(fulltext, restored, now)
            changed++
        }
        if (changed > 0) {
            writeNoteIndexFile(vmk, workingIndex)
            noteIndexCache = workingIndex
            writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, fulltext))
            noteFulltextCache = fulltext
        }
        changed
    }

    /** 永久删除回收站中的笔记密文并清理索引；返回删除数量 */
    private suspend fun purgeTrashedNotes(vmk: ByteArray, ids: List<String>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        val index = loadNoteIndex(vmk)
        val idSet = ids.toSet()
        val targets = index.notes.filter { it.id in idSet && it.isTrashed }
        if (targets.isEmpty()) return@withContext 0
        var workingIndex = index
        var fulltext = loadNoteFulltext(vmk, index)
        for (meta in targets) {
            runCatching { noteFile(meta.id).delete() }
            noteCache.remove(meta.id)
            workingIndex = NoteIndex(workingIndex.notes.filterNot { it.id == meta.id })
            fulltext = NoteFulltext.remove(fulltext, meta.id)
        }
        writeNoteIndexFile(vmk, workingIndex)
        noteIndexCache = workingIndex
        writeAtomicText(noteFulltextFile, NoteCipher.sealFulltext(vmk, fulltext))
        noteFulltextCache = fulltext
        targets.size
    }

    /** 当前有效笔记元数据（按更新时间倒序） */
    suspend fun noteMetas(): List<NoteMeta> = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        loadNoteIndex(vmk).notes.filterNot { it.isTrashed }.sortedByDescending { it.updatedAt }
    }

    /** 回收站里的笔记元数据（按移入时间倒序） */
    suspend fun noteTrashMetas(): List<NoteMeta> = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        loadNoteIndex(vmk).notes.filter { it.isTrashed }.sortedByDescending { it.deletedAt }
    }

    /** 按 ID 读取有效笔记（保持传入顺序，跳过回收站 / 不存在的） */
    suspend fun noteByIds(ids: List<String>): List<Note> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        val vmk = requireSession().masterKey
        val index = loadNoteIndex(vmk)
        val active = index.notes.filterNot { it.isTrashed }.map { it.id }.toSet()
        ids.mapNotNull { id ->
            if (id !in active) null else readNoteInternal(vmk, id)?.takeIf { !it.isTrashed }
        }
    }

    /** 读取单条笔记（供详情 / 编辑页使用）；不存在或在回收站返回 null */
    suspend fun readNoteById(id: String): Note? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val index = loadNoteIndex(vmk)
        val meta = index.notes.firstOrNull { it.id == id } ?: return@withContext null
        if (meta.isTrashed) return@withContext null
        readNoteInternal(vmk, id)?.takeIf { !it.isTrashed }
    }

    /**
     * 笔记检索（search_notes 工具与后续 RAG 共用）：
     * - query 为空时按更新时间倒序列出（可配合 tag 过滤）；query 非空时走加密全文倒排索引，
     *   按命中权重降序、同分按更新时间降序返回；
     * - 只返回有效笔记；snippet 只截取命中附近的一小段，不把整篇正文交给模型。
     */
    suspend fun searchNotes(query: String?, tag: String?, limit: Int): List<NoteSummary> = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val index = loadNoteIndex(vmk)
        val active = index.notes.filterNot { it.isTrashed }
        if (active.isEmpty()) return@withContext emptyList()
        val cleanTag = tag?.trim()?.takeIf { it.isNotEmpty() }
        val filtered = if (cleanTag == null) {
            active
        } else {
            active.filter { meta -> meta.allTags.any { it.equals(cleanTag, ignoreCase = true) } }
        }
        if (filtered.isEmpty()) return@withContext emptyList()
        val take = limit.coerceIn(1, 50)
        val cleanQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanQuery == null) {
            return@withContext filtered.sortedByDescending { it.updatedAt }.take(take).mapNotNull { meta ->
                val note = readNoteInternal(vmk, meta.id) ?: return@mapNotNull null
                NoteSummary(
                    id = meta.id,
                    title = meta.title,
                    snippet = NoteFulltext.snippet(note.content, null),
                    tags = meta.tags,
                    updatedAt = meta.updatedAt,
                    charCount = meta.charCount,
                    aiSummary = meta.aiSummary,
                    aiTags = meta.aiTags
                )
            }
        }
        val byId = filtered.associateBy { it.id }
        val hits = NoteFulltext.search(loadNoteFulltext(vmk, index), cleanQuery)
        hits.asSequence()
            .filter { it.noteId in byId }
            .sortedWith(
                compareByDescending<NoteFulltext.Hit> { it.score }
                    .thenByDescending { byId[it.noteId]?.updatedAt ?: 0L }
                    .thenBy { it.noteId }
            )
            .take(take)
            .mapNotNull { hit ->
                val meta = byId[hit.noteId] ?: return@mapNotNull null
                val note = readNoteInternal(vmk, meta.id) ?: return@mapNotNull null
                NoteSummary(
                    id = meta.id,
                    title = meta.title,
                    snippet = NoteFulltext.snippet(note.content, cleanQuery),
                    tags = meta.tags,
                    updatedAt = meta.updatedAt,
                    charCount = meta.charCount,
                    aiSummary = meta.aiSummary,
                    aiTags = meta.aiTags
                )
            }
            .toList()
    }

    /** 备份打包用：只收集有效（非回收站）笔记的密文文件，元数据/全文索引由导入后自动重建 */
    private fun collectBackupNoteFiles(vmk: ByteArray): List<File> {
        val index = runCatching { loadNoteIndex(vmk) }.getOrNull() ?: return emptyList()
        return index.notes.filterNot { it.isTrashed }.map { noteFile(it.id) }.filter { it.exists() }
    }

    /** 导入备份时把解出的笔记密文放回 vault/notes/（文件名白名单校验防路径穿越） */
    private suspend fun restoreNoteFile(source: File): Boolean = withContext(Dispatchers.IO) {
        val name = source.name
        if (!NOTE_FILE_NAME.matches(name) || !name.endsWith(".enc.json")) return@withContext false
        val dir = notesDir.apply { mkdirs() }
        val target = File(dir, name)
        runCatching {
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }.isSuccess
    }

    // ---------------- 加密文件（vault/files/<id>.enc + files-index + index/files-fulltext.enc.json） ----------------
    // 文件是 v1.12 新增的资产域：内容按 SYV1 分块密文存放（AAD 用 "file:" 命名空间隔离），
    // 文件名 / 文件夹 / 类型 / 大小只保存在加密清单里；全文倒排索引可重建；内存缓存通过 DomainMemory 统一清空。

    private var fileIndexCache: FileIndex? = null
    private var fileFulltextCache: FileFulltextIndex? = null
    /** 文件明文预览 / RAG 文本的内存缓存（文件内容不可变，按文件 ID 缓存；锁库时清空） */
    private val filePreviewCache = ConcurrentHashMap<String, FileView>()

    private val filesDir: File get() = File(store.rootDir, "files")
    private val filesIndexFile: File get() = File(filesDir, FILES_INDEX_FILE_NAME)
    private val fileFulltextFile: File get() = File(store.rootDir, "index/files-fulltext.enc.json")

    private fun fileCipherFile(id: String): File {
        val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "_" }
        return File(filesDir, "$safe.enc")
    }

    private fun readFileIndexFile(vmk: ByteArray): FileIndex? {
        val file = filesIndexFile
        if (!file.exists()) return null
        return runCatching { FileCipher.openIndex(vmk, file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun writeFileIndexFile(vmk: ByteArray, index: FileIndex) {
        writeAtomicText(filesIndexFile, FileCipher.sealIndex(vmk, index))
    }

    private fun loadFileIndex(vmk: ByteArray): FileIndex {
        fileIndexCache?.let { return it }
        val fromDisk = readFileIndexFile(vmk)
        if (fromDisk != null) {
            fileIndexCache = fromDisk
            return fromDisk
        }
        // 清单是文件名的唯一来源且随备份导出；缺失或损坏时无法从密文反推名称，按空清单处理（不覆盖磁盘，便于重新导入备份）
        val empty = FileIndex()
        fileIndexCache = empty
        return empty
    }

    private fun withFileMeta(index: FileIndex, meta: FileMeta): FileIndex =
        FileIndex((index.files.filterNot { it.id == meta.id } + meta).sortedByDescending { it.updatedAt })

    private fun loadFileFulltext(vmk: ByteArray, index: FileIndex): FileFulltextIndex {
        fileFulltextCache?.let { if (it.version == FileSearch.INDEX_VERSION) return it }
        val fromDisk = runCatching {
            val file = fileFulltextFile
            if (!file.exists()) null else FileCipher.openFulltext(vmk, file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (fromDisk != null && fromDisk.version == FileSearch.INDEX_VERSION) {
            fileFulltextCache = fromDisk
            return fromDisk
        }
        val rebuilt = FileSearch.build(index.files.filterNot { it.isTrashed })
        fileFulltextCache = rebuilt
        runCatching { writeAtomicText(fileFulltextFile, FileCipher.sealFulltext(vmk, rebuilt)) }
        return rebuilt
    }

    private fun persistFileMeta(vmk: ByteArray, index: FileIndex, fulltext: FileFulltextIndex) {
        writeFileIndexFile(vmk, index)
        fileIndexCache = index
        writeAtomicText(fileFulltextFile, FileCipher.sealFulltext(vmk, fulltext))
        fileFulltextCache = fulltext
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? =
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()

    private fun querySize(resolver: ContentResolver, uri: Uri): Long? =
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()

    /**
     * 通过系统文件选择器导入已有文件：逐个流式加密到 vault/files/<id>.enc（先写 .tmp 再 rename），
     * 只读取并复制为密文，不删除也不修改原文件；单个失败不中断批量，空间不足 / 过大单独计数。
     */
    suspend fun importFilesFromUris(
        context: Context,
        uris: List<Uri>,
        folder: String = "",
        onProgress: (index: Int, total: Int, name: String) -> Unit = { _, _, _ -> }
    ): FileImportOutcome = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext FileImportOutcome(0, 0)
        val vmk = requireSession().masterKey
        val cleanFolder = FileSearch.normalizeFolder(folder)
        val resolver = context.contentResolver
        var added = 0
        var failed = 0
        var insufficientSpace = 0
        var dirty = false
        var workingIndex = loadFileIndex(vmk)
        var fulltext = loadFileFulltext(vmk, workingIndex)
        uris.forEachIndexed { index, uri ->
            ensureActive()
            val display = queryDisplayName(resolver, uri)
            val name = FileSearch.sanitizeName(display.orEmpty()).ifEmpty { FileSearch.UNTITLED }
            onProgress(index, uris.size, name)
            val declaredSize = querySize(resolver, uri) ?: 0L
            if (declaredSize > MAX_FILE_BYTES) {
                failed++
                return@forEachIndexed
            }
            // vault/files 首次导入前还不存在，File.usableSpace 对不存在的目录会返回 0，
            // 必须交给 FileSpace 先建目录再测（测不到时跳过预检，由实际写入兜底）
            if (!FileSpace.hasEnoughSpace(filesDir, declaredSize, FILE_SPACE_MARGIN)) {
                insufficientSpace++
                return@forEachIndexed
            }
            val id = UUID.randomUUID().toString()
            val dir = FileSpace.ensureDir(filesDir)
            val target = fileCipherFile(id)
            val tmp = File(dir, "${target.name}.tmp")
            val mime = runCatching { resolver.getType(uri) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            try {
                val meta = resolver.openInputStream(uri)?.use { input ->
                    FileCrypto.encryptToFile(vmk, id, input, tmp)
                } ?: error("无法读取所选文件")
                if (meta.plaintextSize > MAX_FILE_BYTES) {
                    runCatching { tmp.delete() }
                    failed++
                    return@forEachIndexed
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                val now = System.currentTimeMillis()
                val entry = FileEntry(
                    id = id,
                    name = name,
                    folder = cleanFolder,
                    mime = mime,
                    size = meta.plaintextSize,
                    addedAt = now,
                    updatedAt = now
                )
                workingIndex = withFileMeta(workingIndex, entry.toMeta())
                fulltext = FileSearch.upsert(fulltext, entry.toMeta(), now)
                added++
                dirty = true
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                runCatching { tmp.delete() }
                runCatching { target.delete() }
                if (FileSpace.isNoSpaceError(t)) insufficientSpace++ else failed++
            }
        }
        if (dirty) persistFileMeta(vmk, workingIndex, fulltext)
        FileImportOutcome(added, failed, insufficientSpace)
    }

    /** 当前有效文件元数据（按更新时间倒序） */
    suspend fun fileMetas(): List<FileMeta> = withContext(Dispatchers.IO) {
        loadFileIndex(requireSession().masterKey).files.filterNot { it.isTrashed }
            .sortedByDescending { it.updatedAt }
    }

    /** 回收站里的文件元数据（按移入时间倒序） */
    suspend fun fileTrashMetas(): List<FileMeta> = withContext(Dispatchers.IO) {
        loadFileIndex(requireSession().masterKey).files.filter { it.isTrashed }
            .sortedByDescending { it.deletedAt }
    }

    /** 按 ID 读取有效文件元数据（保持传入顺序，跳过回收站 / 不存在的） */
    suspend fun fileMetaByIds(ids: List<String>): List<FileMeta> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        val active = loadFileIndex(requireSession().masterKey).files
            .filterNot { it.isTrashed }.associateBy { it.id }
        ids.mapNotNull { active[it] }
    }

    /**
     * 文件检索（search_files 工具与界面共用）：
     * - query 为空时按更新时间倒序列出（可配合 folder 过滤）；query 非空时走加密全文倒排索引，
     *   按命中权重降序、同分按更新时间降序返回；
     * - folder 非空时只返回该文件夹及其子文件夹内的文件；只返回有效文件，不泄露任何路径 / 密文信息。
     */
    suspend fun searchFiles(query: String?, folder: String?, limit: Int): List<FileSummary> = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val index = loadFileIndex(vmk)
        val active = index.files.filterNot { it.isTrashed }
        if (active.isEmpty()) return@withContext emptyList()
        val cleanFolder = folder?.let { FileSearch.normalizeFolder(it) }.orEmpty()
        val filtered = if (cleanFolder.isEmpty()) active else active.filter { FileSearch.inFolder(it.folder, cleanFolder) }
        if (filtered.isEmpty()) return@withContext emptyList()
        val take = limit.coerceIn(1, 50)
        val cleanQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        val metas = if (cleanQuery == null) {
            filtered.sortedByDescending { it.updatedAt }.take(take)
        } else {
            val byId = filtered.associateBy { it.id }
            FileSearch.search(loadFileFulltext(vmk, index), cleanQuery).asSequence()
                .filter { it.fileId in byId }
                .sortedWith(
                    compareByDescending<FileSearch.Hit> { it.score }
                        .thenByDescending { byId[it.fileId]?.updatedAt ?: 0L }
                        .thenBy { it.fileId }
                )
                .take(take)
                .mapNotNull { byId[it.fileId] }
                .toList()
        }
        metas.map {
            FileSummary(
                id = it.id,
                name = it.name,
                folder = it.folder,
                mime = it.mime,
                size = it.size,
                updatedAt = it.updatedAt,
                tags = it.aiTags,
                aiSummary = it.aiSummary
            )
        }
    }

    /** 文件改名（写操作；找不到或在回收站返回 null）；只改加密清单与倒排索引，不动文件密文 */
    suspend fun renameFile(id: String, name: String): FileMeta? = withContext(Dispatchers.IO) {
        val clean = FileSearch.sanitizeName(name)
        if (clean.isEmpty()) return@withContext null
        val vmk = requireSession().masterKey
        val index = loadFileIndex(vmk)
        val meta = index.files.firstOrNull { it.id == id && !it.isTrashed } ?: return@withContext null
        val now = System.currentTimeMillis()
        val updated = meta.copy(name = clean, updatedAt = now)
        val nextIndex = withFileMeta(index, updated)
        val fulltext = FileSearch.upsert(loadFileFulltext(vmk, index), updated, now)
        persistFileMeta(vmk, nextIndex, fulltext)
        updated
    }

    /** 文件移动（写操作；folder 为空表示根目录；找不到或在回收站返回 null） */
    suspend fun moveFile(id: String, folder: String): FileMeta? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val index = loadFileIndex(vmk)
        val meta = index.files.firstOrNull { it.id == id && !it.isTrashed } ?: return@withContext null
        val now = System.currentTimeMillis()
        val updated = meta.copy(folder = FileSearch.normalizeFolder(folder), updatedAt = now)
        val nextIndex = withFileMeta(index, updated)
        val fulltext = FileSearch.upsert(loadFileFulltext(vmk, index), updated, now)
        persistFileMeta(vmk, nextIndex, fulltext)
        updated
    }

    /**
     * 保存一个可读文件的 AI 摘要与自动标签（v1.16）：
     * - 只改加密清单里的 ai* 字段，不动文件密文与 updatedAt；同步更新倒排索引（摘要 / 自动标签可搜）；
     * - 找不到或已移入回收站返回 null。
     */
    suspend fun saveFileAiDigest(id: String, summary: String, tags: List<String>, model: String): FileMeta? =
        withContext(Dispatchers.IO) {
            val cleanSummary = AiDocDigest.cleanSummary(summary)
            val cleanTags = AiDocDigest.cleanTags(tags)
            if (cleanSummary.isEmpty() && cleanTags.isEmpty()) return@withContext null
            val vmk = requireSession().masterKey
            val index = loadFileIndex(vmk)
            val meta = index.files.firstOrNull { it.id == id && !it.isTrashed } ?: return@withContext null
            val now = System.currentTimeMillis()
            val updated = meta.copy(
                aiSummary = cleanSummary,
                aiTags = cleanTags,
                aiSummaryAt = now,
                aiModel = model.take(40)
            )
            val nextIndex = withFileMeta(index, updated)
            val fulltext = FileSearch.upsert(loadFileFulltext(vmk, index), updated, now)
            persistFileMeta(vmk, nextIndex, fulltext)
            updated
        }

    /** 文件移入回收站（可恢复）；返回受影响数量 */
    suspend fun trashFiles(ids: List<String>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        val vmk = requireSession().masterKey
        val index = loadFileIndex(vmk)
        val idSet = ids.toSet()
        val now = System.currentTimeMillis()
        var workingIndex = index
        var fulltext = loadFileFulltext(vmk, index)
        var changed = 0
        for (meta in index.files) {
            if (meta.id !in idSet || meta.isTrashed) continue
            val trashed = meta.copy(deletedAt = now)
            workingIndex = withFileMeta(workingIndex, trashed)
            fulltext = FileSearch.remove(fulltext, meta.id, now)
            changed++
        }
        if (changed > 0) persistFileMeta(vmk, workingIndex, fulltext)
        changed
    }

    /** 从回收站恢复文件（重新加入全文索引）；返回受影响数量 */
    suspend fun restoreFiles(ids: List<String>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        val vmk = requireSession().masterKey
        val index = loadFileIndex(vmk)
        val idSet = ids.toSet()
        val now = System.currentTimeMillis()
        var workingIndex = index
        var fulltext = loadFileFulltext(vmk, index)
        var changed = 0
        for (meta in index.files) {
            if (meta.id !in idSet || !meta.isTrashed) continue
            val restored = meta.copy(deletedAt = 0L)
            workingIndex = withFileMeta(workingIndex, restored)
            fulltext = FileSearch.upsert(fulltext, restored, now)
            changed++
        }
        if (changed > 0) persistFileMeta(vmk, workingIndex, fulltext)
        changed
    }

    /** 永久删除回收站中的文件密文并清理清单 / 索引；返回删除数量 */
    private suspend fun purgeTrashedFiles(vmk: ByteArray, ids: List<String>): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        val index = loadFileIndex(vmk)
        val idSet = ids.toSet()
        val targets = index.files.filter { it.id in idSet && it.isTrashed }
        if (targets.isEmpty()) return@withContext 0
        var workingIndex = index
        var fulltext = loadFileFulltext(vmk, index)
        for (meta in targets) {
            runCatching { fileCipherFile(meta.id).delete() }
            workingIndex = FileIndex(workingIndex.files.filterNot { it.id == meta.id })
            fulltext = FileSearch.remove(fulltext, meta.id)
        }
        persistFileMeta(vmk, workingIndex, fulltext)
        targets.size
    }

    /**
     * 解密并提取文件内容用于应用内查看（v1.15）：txt / md / 日志 / 代码类文本、HTML、docx / xlsx / pptx；
     * 文件不存在或已移入回收站返回 null；不可查看 / 过大 / 解析失败时返回带 message 的预览对象。
     * 提取结果按文件 ID 缓存在内存（文件内容不可变），锁库时统一清空。
     */
    suspend fun previewFile(id: String): FileView? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val meta = loadFileIndex(vmk).files.firstOrNull { it.id == id && !it.isTrashed } ?: return@withContext null
        previewFileLocked(vmk, meta)
    }

    private fun previewFileLocked(vmk: ByteArray, meta: FileMeta): FileView {
        filePreviewCache[meta.id]?.let { return it }
        val kind = FilePreview.viewKind(meta.name, meta.mime)
        val result = if (kind == FileViewKind.NONE) {
            // 不可直接查看的类型不缓存，避免占内存（判断本身是纯字符串计算）
            return FileView(
                kind = kind,
                message = "${FileSearch.typeLabel(meta.name, meta.mime)}类型暂不支持直接查看，请下载后用其他应用打开"
            )
        } else {
            val limit = if (kind == FileViewKind.TEXT || kind == FileViewKind.MARKDOWN || kind == FileViewKind.HTML) {
                FilePreview.MAX_TEXT_BYTES.toLong()
            } else {
                FilePreview.MAX_OFFICE_BYTES.toLong()
            }
            if (meta.size > limit) {
                FileView(kind = kind, message = "文件较大（${humanSize(meta.size)}），请下载后用其他应用查看")
            } else {
                runCatching {
                    val source = fileCipherFile(meta.id)
                    if (!source.exists()) error("找不到文件密文")
                    val out = ByteArrayOutputStream(meta.size.coerceIn(0L, 1L shl 24).toInt())
                    FileCrypto.decryptToStream(source, vmk, meta.id, out)
                    val extracted = FilePreview.extract(kind, out.toByteArray())
                    when {
                        extracted == null -> FileView(kind = kind, message = "无法解析这个文件的内容，请下载后用其他应用打开")
                        extracted.text.isBlank() -> FileView(kind = kind, message = "文件里没有可显示的文本内容")
                        else -> FileView(kind = kind, text = extracted.text, truncated = extracted.truncated)
                    }
                }.getOrElse { t ->
                    FileView(kind = kind, message = "读取失败：${t.message ?: "未知错误"}")
                }
            }
        }
        if (result.viewable) filePreviewCache[meta.id] = result
        return result
    }

    /**
     * 有效且可提取文本的文件 → 明文文本（供本地 RAG 语料使用，v1.15）：
     * 只处理 FilePreview 支持的类型（txt / md / html / docx / xlsx / pptx 等），复用预览缓存避免重复解密；
     * 文本只存在内存，锁库时随 filePreviewCache 一起清空。
     */
    suspend fun fileTextsForRag(): Map<String, String> = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val active = loadFileIndex(vmk).files.filterNot { it.isTrashed }
        val out = LinkedHashMap<String, String>()
        for (meta in active) {
            if (FilePreview.viewKind(meta.name, meta.mime) == FileViewKind.NONE) continue
            if (meta.size > FilePreview.MAX_OFFICE_BYTES) continue
            val preview = previewFileLocked(vmk, meta)
            if (preview.viewable && preview.text.isNotBlank()) {
                out[meta.id] = preview.text.take(FilePreview.MAX_RAG_CHARS)
            }
        }
        out
    }

    /** 把文件解密后写入用户通过系统文件选择器指定的位置（SAF 输出流）；流式解密，不落临时明文文件 */
    suspend fun exportFileToUri(context: Context, id: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val meta = loadFileIndex(vmk).files.firstOrNull { it.id == id && !it.isTrashed } ?: return@withContext false
        val source = fileCipherFile(meta.id)
        if (!source.exists()) error("找不到文件密文")
        val out = context.contentResolver.openOutputStream(uri) ?: error("无法打开所选保存位置")
        out.use { FileCrypto.decryptToStream(source, vmk, meta.id, it) }
        true
    }

    /**
     * 把加密视频解密并保存到系统媒体库 Movies/私语（v1.15「视频可下载」）：
     * 流式解密直接写入 MediaStore 输出流（Android 10+）或公共目录 + 媒体扫描（Android 9），不生成临时明文文件。
     */
    suspend fun downloadVideoToGallery(context: Context, entry: MediaEntry): GallerySaveResult =
        MediaAlbumService.saveVideoToGallery(context, entry.name, entry.mime) { out ->
            val vmk = requireSession().masterKey
            val file = mediaStore.fileFor(entry.id)
            if (!file.exists()) error("找不到这段视频的密文")
            VideoCrypto.decryptToStream(file, vmk, entry.id, out)
            out.flush()
        }

    private fun humanSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** 备份用：收集有效文件的密文与只含有效项的清单密文（清单是文件名的唯一来源，必须随备份导出） */
    private fun collectBackupFileData(vmk: ByteArray): Pair<List<File>, String?> {
        val index = runCatching { loadFileIndex(vmk) }.getOrNull() ?: return emptyList<File>() to null
        val present = index.files.filterNot { it.isTrashed }.filter { fileCipherFile(it.id).exists() }
        if (present.isEmpty()) return emptyList<File>() to null
        val manifest = runCatching { FileCipher.sealIndex(vmk, FileIndex(present)) }.getOrNull()
            ?: return emptyList<File>() to null
        return present.map { fileCipherFile(it.id) } to manifest
    }

    /** 导入备份时把解出的文件密文 / 清单放回 vault/files/（文件名白名单校验防路径穿越） */
    private suspend fun restoreFileFile(source: File): Boolean = withContext(Dispatchers.IO) {
        val name = source.name
        if (!NOTE_FILE_NAME.matches(name)) return@withContext false
        val allowed = name == FILES_INDEX_FILE_NAME || FILE_CIPHER_NAME.matches(name)
        if (!allowed) return@withContext false
        val dir = filesDir.apply { mkdirs() }
        val target = File(dir, name)
        runCatching {
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }.isSuccess
    }

    // ---------------- 审计（VMK 加密的独立文件 vault/audit.enc.json） ----------------

    private val auditFile: File get() = File(store.rootDir, "audit.enc.json")

    private fun readAuditFile(vmk: ByteArray): AuditFile {
        val file = auditFile
        if (!file.exists()) return AuditFile()
        return runCatching {
            val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(file.readText(Charsets.UTF_8))
            val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_AUDIT.toByteArray(Charsets.UTF_8))
            VaultFile.JsonCodec.decodeFromString<AuditFile>(plain.decodeToString())
        }.getOrDefault(AuditFile())
    }

    private fun writeAuditFile(vmk: ByteArray, data: AuditFile) {
        val plain = VaultFile.JsonCodec.encodeToString(data).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_AUDIT.toByteArray(Charsets.UTF_8))
        val text = VaultFile.JsonCodec.encodeToString(blob)
        val target = auditFile
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(target.parentFile, "audit.enc.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /** 追加一条审计（最多保留 MAX_AUDIT_ENTRIES 条；记录不含任何密码/密钥值） */
    suspend fun appendAudit(entry: AuditEntry) = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val file = readAuditFile(vmk)
        val entries = (file.entries + entry).takeLast(MAX_AUDIT_ENTRIES)
        writeAuditFile(vmk, AuditFile(entries))
        if (auditFile.length() > MAX_AUDIT_BYTES) {
            writeAuditFile(vmk, AuditFile(entries.takeLast(MAX_AUDIT_ENTRIES / 2)))
        }
    }

    /** 读取最近审计，最新在前；没有审计文件返回空 */
    suspend fun readAudit(limit: Int = 100): List<AuditEntry> = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        readAuditFile(vmk).entries.takeLast(limit.coerceAtLeast(0)).reversed()
    }

    suspend fun clearAudit() = withContext(Dispatchers.IO) {
        writeAuditFile(requireSession().masterKey, AuditFile())
    }

    // ---------------- 聊天记录（VMK 加密的独立文件 vault/chat.enc.json，只存对话文本） ----------------

    private val chatFile: File get() = File(store.rootDir, "chat.enc.json")

    private fun readChatFile(vmk: ByteArray): ChatHistoryFile {
        val file = chatFile
        if (!file.exists()) return ChatHistoryFile()
        return runCatching {
            val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(file.readText(Charsets.UTF_8))
            val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_CHAT.toByteArray(Charsets.UTF_8))
            VaultFile.JsonCodec.decodeFromString<ChatHistoryFile>(plain.decodeToString())
        }.getOrDefault(ChatHistoryFile())
    }

    private fun writeChatFile(vmk: ByteArray, data: ChatHistoryFile) {
        val plain = VaultFile.JsonCodec.encodeToString(data).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_CHAT.toByteArray(Charsets.UTF_8))
        val text = VaultFile.JsonCodec.encodeToString(blob)
        val target = chatFile
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(target.parentFile, "chat.enc.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /** 读取聊天记录（按时间正序）；没有记录返回空 */
    suspend fun readChatHistory(): List<StoredChatMessage> = withContext(Dispatchers.IO) {
        readChatFile(requireSession().masterKey).messages
    }

    /** 追加一条聊天消息（只保留最近 MAX_CHAT_MESSAGES 条） */
    suspend fun appendChatHistory(message: StoredChatMessage) = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val current = readChatFile(vmk).messages
        writeChatFile(vmk, ChatHistoryFile((current + message).takeLast(MAX_CHAT_MESSAGES)))
    }

    suspend fun clearChatHistory() = withContext(Dispatchers.IO) {
        writeChatFile(requireSession().masterKey, ChatHistoryFile())
    }

    // ---------------- 本地 AI 自检档案（VMK 加密的独立文件 vault/ai-profile.enc.json） ----------------

    private val aiProfileFile: File get() = File(store.rootDir, "ai-profile.enc.json")

    private fun readAiProfileFile(vmk: ByteArray): AiSelfCheckProfile? {
        val file = aiProfileFile
        if (!file.exists()) return null
        return runCatching {
            val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(file.readText(Charsets.UTF_8))
            val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_AI_PROFILE.toByteArray(Charsets.UTF_8))
            VaultFile.JsonCodec.decodeFromString<AiSelfCheckProfile>(plain.decodeToString())
        }.getOrNull()
    }

    private fun writeAiProfileFile(vmk: ByteArray, profile: AiSelfCheckProfile) {
        val plain = VaultFile.JsonCodec.encodeToString(profile).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_AI_PROFILE.toByteArray(Charsets.UTF_8))
        val text = VaultFile.JsonCodec.encodeToString(blob)
        val target = aiProfileFile
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(target.parentFile, "ai-profile.enc.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /** 读取已保存的本地 AI 自检档案；没有或无法解密返回 null（调用方按设备/模型版本校验是否失效） */
    suspend fun readAiProfile(): AiSelfCheckProfile? = withContext(Dispatchers.IO) {
        readAiProfileFile(requireSession().masterKey)
    }

    suspend fun writeAiProfile(profile: AiSelfCheckProfile) = withContext(Dispatchers.IO) {
        writeAiProfileFile(requireSession().masterKey, profile)
    }

    /** 清除自检档案（更换/删除模型或导入备份时调用） */
    suspend fun clearAiProfile() = withContext(Dispatchers.IO) {
        runCatching { aiProfileFile.delete() }
        Unit
    }

    // ---------------- UC 视频导入 ----------------

    /**
     * 导入 UC 视频：
     * - 单文件：内容嗅探为可识别视频流（mp4/ts/mkv 等）时流式加密；
     * - 分片集：SAF 文件夹内的 m3u8 + ts，按顺序合并，标准 HLS AES-128 流式解密；
     * 解密/合并后的字节流直接写入 SYV1 密文（1 MiB 分块），不产生明文临时文件；
     * 取消或失败会清理密文与 .tmp，不写入索引。
     */
    suspend fun importUcVideo(
        context: Context,
        request: UcImportRequest,
        userKeyBytes: ByteArray? = null,
        onProgress: (String) -> Unit = {}
    ): MediaEntry = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val importContext = coroutineContext
        val userKey = userKeyBytes?.let {
            Aes128Key.parse(it) ?: throw UcUnsupportedException(
                "所选密钥不是标准 AES-128 密钥（需 16 字节原始密钥或 32 位十六进制文本）。"
            )
        }
        val id = UUID.randomUUID().toString()
        val target = mediaStore.fileFor(id)
        val temp = File(target.parentFile, target.name + ".tmp")
        var indexed = false
        try {
            onProgress("准备导入…")
            val name: String
            val mime: String
            var durationMs = 0L
            var width = 0
            var height = 0
            when (request) {
                is UcImportRequest.SingleFile -> {
                    val sniff = BufferedInputStream(
                        SafDocuments.openInput(context, request.uri)
                            ?: throw UcUnsupportedException("无法读取所选文件。")
                    ).use { input ->
                        input.mark(UcFormatDetector.SNIFF_BYTES + 1)
                        val head = ByteArray(UcFormatDetector.SNIFF_BYTES)
                        var read = 0
                        while (read < head.size) {
                            val n = input.read(head, read, head.size - read)
                            if (n < 0) break
                            read += n
                        }
                        input.reset()
                        UcFormatDetector.sniff(head.copyOf(read), request.displayName)
                    }
                    when (sniff) {
                        UcInputKind.HLS_PLAYLIST -> throw UcUnsupportedException(
                            "这是 m3u8 索引文件，请返回并改用「选择文件夹（m3u8 分片）」导入分片集。"
                        )
                        UcInputKind.UNSUPPORTED -> throw UcUnsupportedException(UcFormatDetector.guidance())
                        UcInputKind.SINGLE_VIDEO -> Unit
                    }
                    val info = runCatching { MediaAlbumService.readVideoInfo(context, request.uri) }.getOrDefault(VideoInfo())
                    if (info.sizeBytes > 0 &&
                        mediaStore.usableSpace() < info.sizeBytes + VideoCrypto.HEADER_BYTES + MIN_UC_FREE_SPACE
                    ) {
                        throw UcUnsupportedException("存储空间不足，无法导入该视频。")
                    }
                    name = request.displayName
                    mime = MediaAlbumService.mimeType(context, request.uri)?.takeIf { it.startsWith("video/") }
                        ?: guessVideoMime(name)
                    val raw = SafDocuments.openInput(context, request.uri)
                        ?: throw UcUnsupportedException("无法读取所选文件。")
                    val input = if (raw is BufferedInputStream) raw else BufferedInputStream(raw)
                    input.use { stream ->
                        UcImporter.importSingle(
                            vmk = vmk,
                            id = id,
                            input = stream,
                            target = target,
                            onProgress = { done -> onProgress("已处理 ${done / (1024 * 1024)} MiB") },
                            checkCancel = { importContext.ensureActive() }
                        )
                    }
                    durationMs = info.durationMs
                    width = info.width
                    height = info.height
                }
                is UcImportRequest.Playlist -> {
                    val docs = SafDocuments.listChildren(context, request.treeUri)
                    if (docs.isEmpty()) {
                        throw UcUnsupportedException("所选文件夹为空或无法读取，请重新选择包含 m3u8 与 ts 分片的文件夹。")
                    }
                    val resolver = UcFolderResolver(context, request.treeUri, request.playlistUri, docs)
                    val text = SafDocuments.readText(context, request.playlistUri, MAX_M3U8_BYTES)
                        ?: throw UcUnsupportedException("无法读取 m3u8 文件。")
                    val playlist = HlsPlaylistParser.parse(text)
                    val estimated = docs.filter { it.name.endsWith(".ts", ignoreCase = true) }.sumOf { it.size }
                    if (estimated > 0 &&
                        mediaStore.usableSpace() < estimated + VideoCrypto.HEADER_BYTES + MIN_UC_FREE_SPACE
                    ) {
                        throw UcUnsupportedException("存储空间不足，无法导入该视频。")
                    }
                    name = request.displayName.replace(Regex("\\.m3u8$", RegexOption.IGNORE_CASE), ".ts")
                        .ifBlank { "UC视频.ts" }
                    mime = "video/mp2t"
                    onProgress("合并分片并加密…")
                    val result = UcImporter.importHls(
                        vmk = vmk,
                        id = id,
                        playlist = playlist,
                        openSegment = { uri -> resolver.openSegment(uri) },
                        provideKey = { key -> resolver.provideKey(key, userKey) },
                        target = target,
                        onProgress = { done -> onProgress("已处理 ${done / (1024 * 1024)} MiB") },
                        checkCancel = { importContext.ensureActive() }
                    )
                    durationMs = result.durationMs
                }
            }
            onProgress("生成视频缩略图…")
            // 统一从已写入的 SYV1 密文提取第一帧（m3u8 合并流与单文件都适用，不落明文临时文件）；
            // 单文件若密文提取失败，再回退到原 URI。缩略图失败不影响视频入库（列表回填逻辑会再尝试）。
            runCatching {
                val sealedThumb = sealVideoThumbFromEncrypted(target, id, vmk)
                    ?: (request as? UcImportRequest.SingleFile)?.let { sealVideoThumb(context, it.uri, id, vmk) }
                if (sealedThumb != null) mediaStore.write(id, sealedThumb, ".thumb")
            }
            onProgress("写入索引…")
            val active = requireSession()
            val entries = readMediaIndex(currentFile(), active.masterKey).entries.toMutableList()
            val entry = MediaEntry(
                id = id,
                name = name,
                mime = mime,
                size = target.length(),
                addedAt = System.currentTimeMillis(),
                kind = MediaKind.VIDEO,
                durationMs = durationMs,
                width = width,
                height = height,
                source = MediaSource.UC,
                tags = listOf("UC")
            )
            entries.add(entry)
            saveMediaIndex(entries)
            indexed = true
            entry
        } catch (t: Throwable) {
            if (!indexed) {
                runCatching { if (target.exists()) target.delete() }
                runCatching { if (temp.exists()) temp.delete() }
                runCatching { mediaStore.delete(id) }
            }
            throw t
        }
    }

    // ---------------- 导入导出 ----------------

    /**
     * 组装导出内容：没有视频时沿用旧版单 JSON（图片密文以 base64 写入 mediaArchives）；
     * 含视频时改为 ZIP 容器（vault.json + 原始密文文件流式写出），避免大视频撑爆内存。
     */
    private suspend fun buildBackupPayload(): BackupPayload = withContext(Dispatchers.IO) {
        val file = store.read() ?: error("保险箱文件不存在")
        val vmk = requireSession().masterKey
        val entries = readMediaIndex(file, vmk).entries.filter { !it.isTrashed }
        val mediaBytes = entries.sumOf { it.size }
        val noteFiles = collectBackupNoteFiles(vmk)
        val (fileFiles, fileManifest) = collectBackupFileData(vmk)
        if (entries.none { it.isVideo } && mediaBytes <= BACKUP_JSON_MEDIA_LIMIT &&
            noteFiles.isEmpty() && fileFiles.isEmpty()
        ) {
            val archives = entries.mapNotNull { entry ->
                mediaStore.read(entry.id)?.let { SealedMediaArchive(entry.id, it.toBase64()) }
            }
            BackupPayload(VaultFile.toJson(file.copy(mediaArchives = archives)), emptyList(), asZip = false)
        } else {
            val files = entries.flatMap { entry ->
                listOfNotNull(
                    mediaStore.fileFor(entry.id).takeIf { it.exists() },
                    mediaStore.fileFor(entry.id, ".thumb").takeIf { it.exists() }
                )
            }
            BackupPayload(
                vaultJson = VaultFile.toJson(file.copy(mediaArchives = null)),
                mediaFiles = files,
                noteFiles = noteFiles,
                fileFiles = fileFiles,
                fileManifest = fileManifest,
                asZip = true
            )
        }
    }

    suspend fun exportToUri(context: Context, uri: Uri) {
        val payload = buildBackupPayload()
        exportImport.exportToUri(context, uri, payload)
    }

    suspend fun createShareFile(context: Context): File {
        val payload = buildBackupPayload()
        return exportImport.createShareFile(context, payload)
    }

    suspend fun importFromUri(context: Context, uri: Uri, password: CharArray): ImportResult {
        val tmpDir = File(context.cacheDir, "import-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val content = try {
                exportImport.readBackup(context, uri, tmpDir)
            } catch (t: Exception) {
                return if (t is SerializationException || t is IllegalArgumentException) {
                    ImportResult.InvalidFormat
                } else {
                    ImportResult.Error(t.message ?: "读取文件失败")
                }
            }
            val imported = when (content) {
                is BackupContent.LegacyJson -> content.vault
                is BackupContent.Archive -> content.vault
            }
            if (!crypto.validateImport(imported)) return ImportResult.InvalidFormat
            val verified = crypto.unlockWithPassword(password, imported.copy(lockedUntil = 0L))
            if (verified.isFailure) return ImportResult.WrongPassword
            val verifiedSession = verified.getOrThrow()
            verifiedSession.lock()

            session?.lock()
            session = null
            // 导入前统一清空所有域的内存缓存（缓存文件、媒体索引、视频片段索引等）
            domainMemory.clearAll()
            // 旧版本的指纹包装字段会被序列化器忽略，导入时不再保留
            val clean = imported.copy(
                mediaArchives = null,
                failedAttempts = 0,
                lockedUntil = 0L,
                updatedAt = System.currentTimeMillis()
            )
            cachedFile = clean
            store.write(clean)
            mediaStore.purgeAll()
            runCatching { auditFile.delete() }
            runCatching { chatFile.delete() }
            runCatching { aiProfileFile.delete() }
            // 导入备份后旧视频索引不再对应新媒体，统一清理（可按需重建）
            runCatching { File(store.rootDir, "index").deleteRecursively() }
            // 笔记目录（含元数据索引）整体替换：旧笔记密文不能与新主密钥混用
            runCatching { notesDir.deleteRecursively() }
            // 文件目录（含加密清单）整体替换：旧文件密文不能与新主密钥混用
            runCatching { filesDir.deleteRecursively() }
            when (content) {
                is BackupContent.LegacyJson -> {
                    for (archive in imported.mediaArchives.orEmpty()) {
                        runCatching { mediaStore.write(archive.id, archive.payload.fromBase64()) }
                    }
                }
                is BackupContent.Archive -> {
                    // 新格式：media/ 与 notes/ 分别解到子目录；旧格式备份的 media/ 条目同样解到 media/ 子目录
                    File(tmpDir, ExportImportService.MEDIA_SUBDIR).listFiles()?.forEach { file ->
                        runCatching { mediaStore.restoreFile(file) }
                    }
                    File(tmpDir, ExportImportService.NOTES_SUBDIR).listFiles()?.forEach { file ->
                        runCatching { restoreNoteFile(file) }
                    }
                    File(tmpDir, ExportImportService.FILES_SUBDIR).listFiles()?.forEach { file ->
                        runCatching { restoreFileFile(file) }
                    }
                }
            }
            return when (val unlocked = unlockWithPassword(password)) {
                UnlockResult.Success -> ImportResult.Success
                ImportResult.WrongPassword -> ImportResult.WrongPassword
                else -> ImportResult.Error("导入后解锁失败")
            }
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    init {
        // 新增资产域（笔记索引、RAG 向量等）时必须在这里登记内存清理动作
        domainMemory.register("vault") {
            cachedFile = null
            indexCache = null
            thumbBackfillFailed.clear()
        }
        domainMemory.register("video-index") {
            videoIndexCache.clear()
        }
        domainMemory.register("notes") {
            noteIndexCache = null
            noteCache.clear()
            noteFulltextCache = null
        }
        domainMemory.register("files") {
            fileIndexCache = null
            fileFulltextCache = null
            filePreviewCache.clear()
        }
    }

    private fun requireSession(): VaultSession =
        session?.takeUnless { it.isLocked } ?: error("保险箱已锁定")

    private suspend fun persist() = persistAll(null)

    fun lock() {
        session?.lock()
        session = null
        // 一次性清空所有域的内存缓存（磁盘密文保留，下次解锁重新解密）
        domainMemory.clearAll()
    }

    companion object {
        /** 空间检查的安全余量：至少留出 32 MiB */
        private const val SPACE_SAFETY_MARGIN = 32L * 1024 * 1024

        /** 无视频但图片（含备注图）总量超过 8 MiB 时也改用 ZIP 容器，避免旧单 JSON 的 base64 过大 */
        private const val BACKUP_JSON_MEDIA_LIMIT = 8L * 1024 * 1024

        /** 单个媒体最多标签数与标签/相册名长度 */
        const val MAX_TAGS = 20
        private const val MAX_TAG_LENGTH = 20
        private const val MAX_ALBUM_LENGTH = 40

        /** 审计最多保留条数与文件大小上限（超出时裁剪一半） */
        const val MAX_AUDIT_ENTRIES = 300
        private const val MAX_AUDIT_BYTES = 4L * 1024 * 1024

        /** 聊天记录最多保留的消息条数 */
        const val MAX_CHAT_MESSAGES = 400

        /** 笔记元数据索引文件名（位于 vault/notes/ 下，与逐条笔记密文同目录） */
        private const val NOTES_INDEX_FILE_NAME = "notes-index.enc.json"

        /** 备份导入时笔记密文的文件名白名单（UUID.enc.json / notes-index.enc.json） */
        private val NOTE_FILE_NAME = Regex("[A-Za-z0-9._-]{1,96}")

        /** 文件加密清单文件名（与文件密文同目录：vault/files/files-index.enc.json） */
        private const val FILES_INDEX_FILE_NAME = "files-index.enc.json"

        /** 文件密文的文件名格式（UUID.enc） */
        private val FILE_CIPHER_NAME = Regex("[A-Za-z0-9_-]{1,64}\\.enc")

        /** 单个文件最大允许导入 2 GiB（防止一次导入耗尽手机存储） */
        private const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024

        /** 导入文件时的空间安全余量（加密头部与临时文件开销） */
        private const val FILE_SPACE_MARGIN = 32L * 1024 * 1024

        /** m3u8 播放列表最大读取字节 */
        private const val MAX_M3U8_BYTES = 2 * 1024 * 1024

        /** UC 导入的空间安全余量 */
        private const val MIN_UC_FREE_SPACE = 32L * 1024 * 1024
    }
}
