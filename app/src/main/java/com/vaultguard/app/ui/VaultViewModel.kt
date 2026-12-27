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
import java.io.File
import androidx.media3.datasource.DataSource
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
    val videoEntries: List<MediaEntry> = emptyList(),
    /** 条目 ID → 绑定的图片备注，供详情页与备注查看器使用 */
    val noteEntries: Map<String, List<MediaEntry>> = emptyMap(),
    val busy: Boolean = false,
    /** 视频流式加密时的进度文字；非 null 表示正在执行耗时导入 */
    val progressText: String? = null,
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
                    videoEntries = runCatching { repository.videoEntries() }.getOrDefault(emptyList()),
                    noteEntries = runCatching { repository.allNoteEntries() }.getOrDefault(emptyMap()),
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

    fun saveItem(
        context: Context,
        item: VaultItem,
        newUris: List<Uri>,
        removedIds: List<String>,
        tempFiles: List<File>,
        onDone: () -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    busy = true,
                    progressText = if (newUris.isNotEmpty()) "正在加密图片备注…" else null
                )
            }
            val outcome = runCatching {
                repository.saveItemWithNoteImages(context, item, newUris, removedIds) { index, total ->
                    _uiState.update {
                        it.copy(progressText = "正在加密图片备注 ${index + 1}/$total…")
                    }
                }
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            clearImageCache()
            outcome.fold(
                onSuccess = { result ->
                    tempFiles.forEach { file -> runCatching { file.delete() } }
                    refresh()
                    when {
                        result.failed > 0 -> showToast("已保存条目，${result.failed} 张图片处理失败")
                        result.added > 0 -> showToast("已保存，新增 ${result.added} 张图片备注")
                        result.removed > 0 -> showToast("已保存，删除 ${result.removed} 张图片备注")
                        else -> Unit
                    }
                    onDone()
                },
                onFailure = { error ->
                    refresh()
                    showToast("保存失败：${error.message ?: "未知错误"}")
                }
            )
        }
    }

    fun deleteItem(id: String, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repository.deleteItem(id) }
                .onSuccess { showToast("已删除条目及其图片备注") }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            clearImageCache()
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
        if (thumbnail) thumbnailCache[id]?.let { return@withContext it }
        val bytes = runCatching { repository.readMediaBytes(id) }.getOrNull() ?: return@withContext null
        decodeImage(bytes, thumbnail)?.also { if (thumbnail) thumbnailCache[id] = it }
    }

    /** 解密条目图片备注；AAD 绑定条目 ID，缩略图与全尺寸共用缓存（锁定后清空） */
    suspend fun loadNoteImage(itemId: String, imageId: String, thumbnail: Boolean): ImageBitmap? =
        withContext(Dispatchers.IO) {
            val key = "note:$imageId"
            if (thumbnail) thumbnailCache[key]?.let { return@withContext it }
            val bytes = runCatching { repository.readNoteImageBytes(itemId, imageId) }.getOrNull()
                ?: return@withContext null
            decodeImage(bytes, thumbnail)?.also { if (thumbnail) thumbnailCache[key] = it }
        }

    private fun decodeImage(bytes: ByteArray, thumbnail: Boolean): ImageBitmap? {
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
        return bitmap?.asImageBitmap()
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

    fun onAlbumDeleteResult(success: Boolean, video: Boolean = false) {
        val what = if (video) "原视频" else "原图"
        showToast(if (success) "已从手机删除$what" else "已加密，${what}未删除（可手动删除）")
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

    fun downloadNoteImage(context: Context, itemId: String, entry: MediaEntry) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val result = try {
                val bytes = repository.readNoteImageBytes(itemId, entry.id) ?: error("找不到这张备注图片")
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

    fun deleteNoteImage(itemId: String, imageId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repository.deleteNoteImage(itemId, imageId) }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            thumbnailCache.remove("note:$imageId")
            refresh()
            onDone()
        }
    }

    // ---------------- 加密视频 ----------------

    /** 解密视频缩略图；按 ID 缓存，锁定后清空 */
    suspend fun loadVideoThumbnail(id: String): ImageBitmap? = withContext(Dispatchers.IO) {
        thumbnailCache[id]?.let { return@withContext it }
        val bytes = runCatching { repository.readMediaThumb(id) }.getOrNull() ?: return@withContext null
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            bytes.wipe()
        }
        val image = bitmap?.asImageBitmap()
        if (image != null) thumbnailCache[id] = image
        image
    }

    fun pickAndEncryptVideos(
        context: Context,
        uris: List<Uri>,
        onDeleteRequest: (PendingIntent) -> Unit
    ) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在准备加密视频…") }
            val outcome = runCatching {
                repository.addVideosFromUris(context, uris) { index, total, name ->
                    _uiState.update {
                        it.copy(progressText = "正在加密 ${index + 1}/$total：${name.take(24)}")
                    }
                }
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            clearImageCache()
            refresh()
            val result = outcome.getOrElse {
                showToast("视频加密失败：${it.message ?: "未知错误"}")
                return@launch
            }
            if (result.added == 0) {
                val reason = if (result.insufficientSpace > 0) "手机剩余空间不足" else "请检查视频读取权限或重试"
                showToast("没有视频被加密，$reason")
                return@launch
            }
            // 系统文件选择器（SAF）选的视频没有 MediaStore 记录，加密后直接尝试删除原文件
            var safDeleted = 0
            val remainingOther = mutableListOf<Uri>()
            for (uri in result.otherUris) {
                if (runCatching { MediaAlbumService.deleteSafDocument(context, uri) }.getOrDefault(false)) {
                    safDeleted++
                } else {
                    remainingOther.add(uri)
                }
            }
            val failedText = buildString {
                if (result.failed > 0) {
                    append("，${result.failed} 个失败")
                    if (result.insufficientSpace > 0) append("（${result.insufficientSpace} 个空间不足）")
                }
                if (safDeleted > 0) append("，已删除 $safDeleted 个原文件")
            }
            showToast("已加密 ${result.added} 个视频$failedText")
            if (result.mediaStoreUris.isNotEmpty()) {
                requestVideoDeletion(context, result.mediaStoreUris, onDeleteRequest)
            } else if (remainingOther.isNotEmpty()) {
                showToast("视频已加密，但原文件需在文件管理中手动删除")
            }
        }
    }

    private fun requestVideoDeletion(
        context: Context,
        uris: List<Uri>,
        onDeleteRequest: (PendingIntent) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pending = MediaAlbumService.createDeleteRequest(context, uris, video = true)
            if (pending != null) {
                onDeleteRequest(pending)
            } else {
                showToast("视频已加密，但系统未允许自动删除原视频，请手动删除")
            }
        } else {
            val deleted = MediaAlbumService.deleteLegacy(context, uris, video = true)
            showToast(
                if (deleted > 0) "已从手机删除 $deleted 个原视频"
                else "视频已加密，但原视频需手动删除"
            )
        }
    }

    fun deleteVideo(id: String, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repository.deleteMedia(id) }
            thumbnailCache.remove(id)
            showToast("已删除加密视频")
            refresh()
            onDone()
        }
    }

    /** 播放器用的解密数据源工厂：按需分块解密，不落明文文件 */
    fun videoDataSourceFactory(id: String): DataSource.Factory =
        DataSource.Factory { repository.newVideoDataSource(id) }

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
