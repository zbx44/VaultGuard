package com.vaultguard.app.core.storage

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.vaultguard.app.core.crypto.CryptoConstants
import com.vaultguard.app.core.crypto.MediaCrypto
import com.vaultguard.app.core.crypto.VaultCryptoService
import com.vaultguard.app.core.crypto.VaultFile
import com.vaultguard.app.core.crypto.VaultSession
import com.vaultguard.app.core.crypto.VideoCrypto
import com.vaultguard.app.core.crypto.fromBase64
import com.vaultguard.app.core.crypto.toBase64
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.media.DuplicateFinder
import com.vaultguard.app.core.media.DuplicateGroupIds
import com.vaultguard.app.core.media.ImageDigest
import com.vaultguard.app.core.media.ImageFingerprint
import com.vaultguard.app.core.media.NoteImageProcessor
import com.vaultguard.app.core.media.VideoDataSource
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaIndex
import com.vaultguard.app.core.model.MediaKind
import com.vaultguard.app.core.model.SealedMediaArchive
import com.vaultguard.app.core.model.VaultItem
import androidx.media3.datasource.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

sealed interface UnlockResult {
    data object Success : UnlockResult
    data object WrongPassword : UnlockResult
    data class LockedOut(val remainingMillis: Long) : UnlockResult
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

    val isInitialized: Boolean get() = store.exists()
    val isUnlocked: Boolean get() = session?.isLocked == false
    val autoLockSeconds: Int get() = settings.autoLockSeconds
    val clipboardClearSeconds: Int get() = settings.clipboardClearSeconds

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
            return UnlockResult.LockedOut(file.lockedUntil - now)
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
        val attempts = (file.failedAttempts + 1).coerceAtMost(CryptoConstants.MAX_FAILED_ATTEMPTS)
        val step = attempts.coerceAtMost(CryptoConstants.LOCKOUT_STEPS_MS.lastIndex)
        val lockout = CryptoConstants.LOCKOUT_STEPS_MS[step]
        val until = if (lockout > 0L) now + lockout else 0L
        cachedFile = file.copy(failedAttempts = attempts, lockedUntil = until)
        runCatching { store.write(cachedFile!!) }
        return if (lockout > 0L) UnlockResult.LockedOut(lockout) else UnlockResult.WrongPassword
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
            .entries.sortedByDescending { it.addedAt }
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
            !it.isVideo && !it.isNoteImage && (it.sha256.isBlank() || it.perceptualHash.isBlank())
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
        val entries = ensureGalleryFingerprints(onProgress).filter { !it.isVideo && !it.isNoteImage }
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
        val targets = entries.filter { it.id in idSet && !it.isNoteImage }
        if (targets.isEmpty()) return
        val remaining = entries.filterNot { it.id in idSet && !it.isNoteImage }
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
                            perceptualHash = fingerprint.perceptualHash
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
                    height = info.height
                )
            )
            saveMediaIndex(entries)
            if (MediaAlbumService.isMediaStoreUri(uri)) storeUris.add(uri) else otherUris.add(uri)
        }
        VideoAddOutcome(storeUris.size + otherUris.size, failed, storeUris, otherUris, lowSpace)
    }

    private fun sealVideoThumb(context: Context, uri: Uri, id: String, vmk: ByteArray): ByteArray? {
        val bitmap = MediaAlbumService.extractVideoFrame(context, uri, 360) ?: return null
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

    /** 解密视频缩略图（JPEG 字节）；没有缩略图返回 null */
    suspend fun readMediaThumb(id: String): ByteArray? = withContext(Dispatchers.IO) {
        val vmk = requireSession().masterKey
        val sealed = mediaStore.read(id, ".thumb") ?: return@withContext null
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
        if (entries.removeAll { it.id == id }) {
            mediaStore.delete(id)
            saveMediaIndex(entries)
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
        val entries = readMediaIndex(file, vmk).entries
        val mediaBytes = entries.sumOf { it.size }
        if (entries.none { it.isVideo } && mediaBytes <= BACKUP_JSON_MEDIA_LIMIT) {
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
            BackupPayload(VaultFile.toJson(file.copy(mediaArchives = null)), files, asZip = true)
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
            // 旧版本的指纹包装字段会被序列化器忽略，导入时不再保留
            val clean = imported.copy(
                mediaArchives = null,
                failedAttempts = 0,
                lockedUntil = 0L,
                updatedAt = System.currentTimeMillis()
            )
            cachedFile = clean
            indexCache = null
            store.write(clean)
            mediaStore.purgeAll()
            when (content) {
                is BackupContent.LegacyJson -> {
                    for (archive in imported.mediaArchives.orEmpty()) {
                        runCatching { mediaStore.write(archive.id, archive.payload.fromBase64()) }
                    }
                }
                is BackupContent.Archive -> {
                    tmpDir.listFiles()?.forEach { file ->
                        runCatching { mediaStore.restoreFile(file) }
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

    private fun requireSession(): VaultSession =
        session?.takeUnless { it.isLocked } ?: error("保险箱已锁定")

    private suspend fun persist() = persistAll(null)

    fun lock() {
        session?.lock()
        session = null
        cachedFile = null
        indexCache = null
    }

    companion object {
        /** 空间检查的安全余量：至少留出 32 MiB */
        private const val SPACE_SAFETY_MARGIN = 32L * 1024 * 1024

        /** 无视频但图片（含备注图）总量超过 8 MiB 时也改用 ZIP 容器，避免旧单 JSON 的 base64 过大 */
        private const val BACKUP_JSON_MEDIA_LIMIT = 8L * 1024 * 1024
    }
}
