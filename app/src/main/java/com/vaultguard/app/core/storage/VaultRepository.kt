package com.vaultguard.app.core.storage

import android.content.Context
import android.net.Uri
import android.os.Build
import com.vaultguard.app.core.crypto.BiometricEncryptSetup
import com.vaultguard.app.core.crypto.BiometricWrapMode
import com.vaultguard.app.core.crypto.CryptoConstants
import com.vaultguard.app.core.crypto.MediaCrypto
import com.vaultguard.app.core.crypto.VaultCryptoService
import com.vaultguard.app.core.crypto.VaultFile
import com.vaultguard.app.core.crypto.VaultSession
import com.vaultguard.app.core.crypto.fromBase64
import com.vaultguard.app.core.crypto.toBase64
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaIndex
import com.vaultguard.app.core.model.SealedMediaArchive
import com.vaultguard.app.core.model.VaultItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.crypto.Cipher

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

/** 开启指纹的结果；detail 携带真实异常摘要，便于定位机型兼容问题 */
data class BiometricEnableOutcome(val ok: Boolean, val detail: String? = null)

/** 批量加密相册图片的结果；仅成功加密的 URI 才交给系统删除 */
data class MediaAddOutcome(
    val added: Int,
    val failed: Int,
    val uris: List<Uri>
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
    val biometricsHardwareBacked: Boolean get() = crypto.isBiometricHardwareBacked()

    fun items(): List<VaultItem> = session?.items?.toList() ?: emptyList()

    fun findItem(id: String): VaultItem? = session?.find(id)

    suspend fun isBiometricEnabled(): Boolean =
        currentFile().biometricWrappedMasterKey != null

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

    suspend fun prepareBiometricUnlock(): VaultCryptoService.BiometricUnlockPlan {
        val file = currentFile()
        cachedFile = file
        return crypto.prepareBiometricUnlock(file)
    }

    suspend fun finishBiometricUnlock(cipher: Cipher?): UnlockResult {
        val file = currentFile()
        return try {
            crypto.completeBiometricUnlock(cipher, file).fold(
                onSuccess = { unlocked ->
                    session?.lock()
                    session = unlocked
                    cachedFile = file.copy(failedAttempts = 0, lockedUntil = 0L)
                    store.write(cachedFile!!)
                    UnlockResult.Success
                },
                onFailure = { UnlockResult.Error("指纹数据校验失败，请使用主密码解锁") }
            )
        } catch (t: Exception) {
            UnlockResult.Error(t.message ?: "指纹解锁失败")
        }
    }

    fun prepareBiometricEnable(strong: Boolean, mode: BiometricWrapMode): BiometricEncryptSetup =
        crypto.prepareBiometricEnable(strong, mode)

    suspend fun finishBiometricEnable(
        setup: BiometricEncryptSetup,
        authCipher: Cipher?
    ): BiometricEnableOutcome {
        val active = session ?: return BiometricEnableOutcome(false, "保险箱已锁定，请重新解锁后再开启")
        return try {
            val wrapped = crypto.completeBiometricEnable(setup, authCipher, active)
            val updated = currentFile().copy(
                biometricWrappedMasterKey = wrapped,
                biometricMode = setup.mode.storageValue,
                updatedAt = System.currentTimeMillis()
            )
            cachedFile = updated
            store.write(updated)
            BiometricEnableOutcome(true)
        } catch (t: Throwable) {
            BiometricEnableOutcome(false, describeError(t))
        }
    }

    private fun describeError(t: Throwable): String {
        var cur: Throwable? = t
        var guard = 0
        while (cur?.cause != null && cur.cause !== cur && guard < 8) {
            cur = cur.cause
            guard++
        }
        val name = cur?.javaClass?.simpleName.orEmpty()
        val msg = cur?.message?.take(100).orEmpty()
        return listOf(name, msg).filter { it.isNotBlank() }.joinToString(": ").ifBlank { "未知错误" }
    }

    /** 当前指纹是否运行在兼容模式（设置页展示用） */
    suspend fun isBiometricCompatMode(): Boolean {
        val file = currentFile()
        return file.biometricWrappedMasterKey != null &&
            BiometricWrapMode.fromStorage(file.biometricMode) == BiometricWrapMode.COMPAT
    }

    suspend fun disableBiometrics() {
        crypto.deleteBiometricKey()
        val updated = currentFile().copy(
            biometricWrappedMasterKey = null,
            biometricMode = null,
            updatedAt = System.currentTimeMillis()
        )
        cachedFile = updated
        store.write(updated)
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
        active.remove(id)
        persist()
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

    suspend fun mediaEntries(): List<MediaEntry> {
        val active = requireSession()
        return readMediaIndex(currentFile(), active.masterKey)
            .entries.sortedByDescending { it.addedAt }
    }

    private var indexCache: MediaIndex? = null

    private fun readMediaIndex(file: VaultFile, vmk: ByteArray): MediaIndex {
        indexCache?.let { return it }
        val blob = file.sealedMediaIndex ?: return MediaIndex()
        return MediaCrypto.openIndex(vmk, blob).also { indexCache = it }
    }

    private suspend fun saveMediaIndex(entries: List<MediaEntry>) = withContext(Dispatchers.IO) {
        val active = requireSession()
        val index = MediaIndex(entries)
        val sealed = MediaCrypto.sealIndex(active.masterKey, index)
        val updated = currentFile().copy(sealedMediaIndex = sealed, updatedAt = System.currentTimeMillis())
        cachedFile = updated
        indexCache = index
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
            val sealed = try {
                MediaCrypto.seal(active.masterKey, id, raw)
            } finally {
                raw.wipe()
            }
            val name = MediaAlbumService.displayName(context, uri) ?: "图片-${entries.size + 1}"
            val mime = MediaAlbumService.mimeType(context, uri) ?: "image/jpeg"
            runCatching { mediaStore.write(id, sealed) }
                .onSuccess {
                    entries.add(MediaEntry(id, name, mime, sealed.size))
                    succeededUris.add(uri)
                }
                .onFailure { failed++ }
        }
        if (succeededUris.isNotEmpty()) saveMediaIndex(entries)
        MediaAddOutcome(succeededUris.size, failed, succeededUris)
    }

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

    suspend fun exportRaw(): String = withContext(Dispatchers.IO) {
        val file = store.read() ?: error("保险箱文件不存在")
        val vmk = requireSession().masterKey
        val index = readMediaIndex(file, vmk)
        val archives = index.entries.mapNotNull { entry ->
            mediaStore.read(entry.id)?.let { SealedMediaArchive(entry.id, it.toBase64()) }
        }
        VaultFile.toJson(file.copy(mediaArchives = archives))
    }

    suspend fun exportToUri(context: Context, uri: Uri) {
        exportImport.exportToUri(context, uri, exportRaw())
    }

    suspend fun createShareFile(context: Context) =
        exportImport.createShareFile(context, exportRaw())

    suspend fun importFromUri(context: Context, uri: Uri, password: CharArray): ImportResult {
        val raw = try {
            exportImport.readFromUri(context, uri)
        } catch (t: Exception) {
            return ImportResult.Error(t.message ?: "读取文件失败")
        }
        val imported = try {
            val parsed = exportImport.parse(raw)
            if (!crypto.validateImport(parsed)) return ImportResult.InvalidFormat
            parsed
        } catch (_: Exception) {
            return ImportResult.InvalidFormat
        }
        val verified = crypto.unlockWithPassword(password, imported.copy(lockedUntil = 0L))
        if (verified.isFailure) return ImportResult.WrongPassword
        val verifiedSession = verified.getOrThrow()
        verifiedSession.lock()

        session?.lock()
        session = null
        // 旧设备的生物识别包装密钥在新设备上不可用，必须清除
        crypto.deleteBiometricKey()
        val clean = imported.copy(
            biometricWrappedMasterKey = null,
            biometricMode = null,
            mediaArchives = null,
            failedAttempts = 0,
            lockedUntil = 0L,
            updatedAt = System.currentTimeMillis()
        )
        cachedFile = clean
        indexCache = null
        store.write(clean)
        mediaStore.purgeAll()
        for (archive in imported.mediaArchives.orEmpty()) {
            runCatching { mediaStore.write(archive.id, archive.payload.fromBase64()) }
        }
        return when (val unlocked = unlockWithPassword(password)) {
            UnlockResult.Success -> ImportResult.Success
            ImportResult.WrongPassword -> ImportResult.WrongPassword
            else -> ImportResult.Error("导入后解锁失败")
        }
    }

    private fun requireSession(): VaultSession =
        session?.takeUnless { it.isLocked } ?: error("保险箱已锁定")

    private suspend fun persist() {
        val active = requireSession()
        val updated = currentFile().copy(
            items = crypto.sealAll(active.items, active.masterKey),
            updatedAt = System.currentTimeMillis()
        )
        cachedFile = updated
        store.write(updated)
    }

    fun lock() {
        session?.lock()
        session = null
        cachedFile = null
        indexCache = null
    }
}
