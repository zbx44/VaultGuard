package com.vaultguard.app.ui

import android.app.Application
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaultguard.app.VaultApplication
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.storage.GallerySaveResult
import com.vaultguard.app.core.storage.ImportResult
import com.vaultguard.app.core.storage.MediaAlbumService
import com.vaultguard.app.core.storage.UnlockResult
import com.vaultguard.app.core.storage.VaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class VaultUiState(
    val initialized: Boolean = true,
    val unlocked: Boolean = false,
    val items: List<VaultItem> = emptyList(),
    val mediaEntries: List<MediaEntry> = emptyList(),
    val busy: Boolean = false,
    val toast: String? = null,
    val lockedOutUntil: Long = 0L,
    val autoLockSeconds: Int = 60,
    val clipboardClearSeconds: Int = 30
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: VaultRepository =
        (application as VaultApplication).container.repository

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var toastJob: Job? = null
    private var clipboardJob: Job? = null
    private var backgroundElapsedRealtime: Long = 0L
    private val thumbnailCache = mutableMapOf<String, ImageBitmap>()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    initialized = repository.isInitialized,
                    unlocked = repository.isUnlocked,
                    items = repository.items(),
                    mediaEntries = runCatching { repository.mediaEntries() }.getOrDefault(emptyList()),
                    autoLockSeconds = repository.autoLockSeconds,
                    clipboardClearSeconds = repository.clipboardClearSeconds
                )
            }
        }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toast = message) }
        toastJob = viewModelScope.launch {
            delay(3200L)
            _uiState.update { it.copy(toast = null) }
        }
    }

    fun dismissToast() = _uiState.update { it.copy(toast = null) }

    fun createVault(password: CharArray, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val result = repository.createVault(password)
            _uiState.update { it.copy(busy = false) }
            handleUnlockResult(result, onDone)
        }
    }

    fun unlockWithPassword(password: CharArray, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val result = repository.unlockWithPassword(password)
            _uiState.update { it.copy(busy = false) }
            handleUnlockResult(result, onDone)
        }
    }

    private fun handleUnlockResult(result: UnlockResult, onDone: (Boolean) -> Unit) {
        when (result) {
            is UnlockResult.Success -> {
                _uiState.update { it.copy(lockedOutUntil = 0L) }
                refresh()
                onDone(true)
            }
            is UnlockResult.WrongPassword -> {
                showToast("主密码错误，请重试")
                onDone(false)
            }
            is UnlockResult.LockedOut -> {
                _uiState.update { it.copy(lockedOutUntil = System.currentTimeMillis() + result.remainingMillis) }
                showToast("连续输错，已临时锁定 ${(result.remainingMillis + 999) / 1000} 秒")
                onDone(false)
            }
            is UnlockResult.Error -> {
                showToast(result.message)
                onDone(false)
            }
        }
    }

    fun saveItem(item: VaultItem, onDone: () -> Unit) {
        viewModelScope.launch {
            if (repository.findItem(item.id) == null) repository.addItem(item)
            else repository.updateItem(item)
            refresh()
            onDone()
        }
    }

    fun deleteItem(id: String, onDone: () -> Unit) {
        viewModelScope.launch {
            repository.deleteItem(id)
            showToast("已删除")
            refresh()
            onDone()
        }
    }

    fun changeMasterPassword(old: CharArray, new: CharArray, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val ok = runCatching { repository.changeMasterPassword(old, new) }.getOrDefault(false)
            _uiState.update { it.copy(busy = false) }
            showToast(if (ok) "主密码已修改，条目无需重新加密" else "旧主密码不正确")
            onDone(ok)
        }
    }

    fun setAutoLock(seconds: Int) {
        repository.settings.autoLockSeconds = seconds
        refresh()
    }

    fun setClipboardClear(seconds: Int) {
        repository.settings.clipboardClearSeconds = seconds
        refresh()
    }

    fun copyToClipboard(context: Context, text: String, label: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        val seconds = _uiState.value.clipboardClearSeconds
        showToast("已复制$label${if (seconds > 0) "，$seconds 秒后自动清空" else ""}")
        clipboardJob?.cancel()
        if (seconds > 0) {
            clipboardJob = viewModelScope.launch {
                delay(seconds * 1000L)
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }

    fun shareExport(context: Context) {
        viewModelScope.launch {
            runCatching {
                val file = repository.createShareFile(context)
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "导出加密保险箱文件"))
            }.onFailure { showToast("导出失败：${it.message}") }
        }
    }

    fun exportToUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            runCatching { repository.exportToUri(context, uri) }
                .onSuccess { showToast("已导出加密文件（仅密文）") }
                .onFailure { showToast("导出失败：${it.message}") }
        }
    }

    fun importFromUri(context: Context, uri: Uri, password: CharArray, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val result = repository.importFromUri(context, uri, password)
            _uiState.update { it.copy(busy = false) }
            when (result) {
                ImportResult.Success -> {
                    showToast("导入成功，已用主密码验证")
                    refresh()
                    onDone(true)
                }
                ImportResult.WrongPassword -> {
                    showToast("导入文件的主密码不正确")
                    onDone(false)
                }
                ImportResult.InvalidFormat -> {
                    showToast("文件格式不正确或已损坏")
                    onDone(false)
                }
                is ImportResult.Error -> {
                    showToast(result.message)
                    onDone(false)
                }
            }
        }
    }

    // ---------------- 加密图片 ----------------

    fun clearImageCache() {
        thumbnailCache.clear()
    }

    /** 解密单张图片为 Bitmap；缩略图做采样并按 ID 缓存，锁定后清空 */
    suspend fun loadImage(id: String, thumbnail: Boolean): ImageBitmap? = withContext(Dispatchers.IO) {
        if (thumbnail) {
            thumbnailCache[id]?.let { return@withContext it }
        }
        val bytes = runCatching { repository.readMediaBytes(id) }.getOrNull() ?: return@withContext null
        val bitmap = try {
            if (thumbnail) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val maxEdge = 320
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
                BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } else {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } finally {
            bytes.wipe()
        }
        val image = bitmap?.asImageBitmap()
        if (thumbnail && image != null) thumbnailCache[id] = image
        image
    }

    fun pickAndEncryptImages(
        context: Context,
        uris: List<Uri>,
        onDeleteRequest: (PendingIntent) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val outcome = repository.addMediaFromUris(context, uris)
            _uiState.update { it.copy(busy = false) }
            clearImageCache()
            refresh()
            if (outcome.added == 0) {
                showToast("没有图片被加密，请检查相册读取权限或重试")
                return@launch
            }
            showToast(
                "已加密 ${outcome.added} 张图片" +
                    (if (outcome.failed > 0) "，${outcome.failed} 张读取失败" else "")
            )
            requestAlbumDeletion(context, outcome.uris, onDeleteRequest)
        }
    }

    private fun requestAlbumDeletion(
        context: Context,
        uris: List<Uri>,
        onDeleteRequest: (PendingIntent) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pending = MediaAlbumService.createDeleteRequest(context, uris)
            if (pending != null) {
                onDeleteRequest(pending)
            } else {
                showToast("图片已加密，但系统未允许自动删除相册原图，请手动删除")
            }
        } else {
            val deleted = MediaAlbumService.deleteLegacy(context, uris)
            showToast(
                if (deleted > 0) "已从相册删除 $deleted 张原图"
                else "图片已加密，但相册原图需手动删除"
            )
        }
    }

    fun onAlbumDeleteResult(success: Boolean) {
        showToast(if (success) "已从相册删除原图" else "图片已加密，相册原图未删除（可手动删除）")
    }

    fun downloadMediaImage(context: Context, entry: MediaEntry) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val result = try {
                val bytes = repository.readMediaBytes(entry.id) ?: error("找不到这张加密图片")
                try {
                    MediaAlbumService.saveImageToGallery(context, entry.name, entry.mime, bytes)
                } finally {
                    bytes.wipe()
                }
            } catch (t: Throwable) {
                GallerySaveResult.Failure(t.message ?: "读取图片失败")
            }
            _uiState.update { it.copy(busy = false) }
            when (result) {
                is GallerySaveResult.Success ->
                    showToast("已保存到系统相册：Pictures/私语/${result.name}")
                GallerySaveResult.PermissionRequired ->
                    showToast("未授予存储权限，无法保存到系统相册")
                is GallerySaveResult.Failure ->
                    showToast("保存失败：${result.message}")
            }
        }
    }

    fun deleteMediaImage(id: String, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repository.deleteMedia(id) }
            thumbnailCache.remove(id)
            showToast("已删除加密图片")
            refresh()
            onDone()
        }
    }

    fun onAppBackground() {
        if (_uiState.value.unlocked) {
            backgroundElapsedRealtime = SystemClock.elapsedRealtime()
        }
    }

    fun onAppForeground() {
        if (backgroundElapsedRealtime == 0L) return
        val elapsedSeconds = (SystemClock.elapsedRealtime() - backgroundElapsedRealtime) / 1000L
        backgroundElapsedRealtime = 0L
        val limit = _uiState.value.autoLockSeconds
        if (limit == 0 || elapsedSeconds >= limit) {
            lock()
            showToast("已自动锁定")
        }
    }

    fun lock() {
        repository.lock()
        clearImageCache()
        clipboardJob?.cancel()
        runCatching {
            (getApplication() as Context).getSystemService(Context.CLIPBOARD_SERVICE)
                .let { it as ClipboardManager }
                .setPrimaryClip(ClipData.newPlainText("", ""))
        }
        refresh()
    }
}
