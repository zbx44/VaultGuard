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
import com.vaultguard.app.core.ai.AiBudgetState
import com.vaultguard.app.core.ai.AiDocDigest
import com.vaultguard.app.core.ai.AiPromptTemplates
import com.vaultguard.app.core.ai.AiResultParser
import com.vaultguard.app.core.ai.AiRecognition
import com.vaultguard.app.core.ai.AiSelfCheckProfile
import com.vaultguard.app.core.ai.ItemExtraction
import com.vaultguard.app.core.ai.LlmModelStatus
import com.vaultguard.app.core.ai.LocalLlm
import com.vaultguard.app.core.ai.aiUnavailableReason
import com.vaultguard.app.core.ai.tools.AuditEntry
import com.vaultguard.app.core.ai.tools.FileSummary
import com.vaultguard.app.core.ai.tools.NoteSummary
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.file.FileView
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.media.NoteImageProcessor
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.uc.UcBatchText
import com.vaultguard.app.core.uc.UcImportBatchResult
import com.vaultguard.app.core.uc.UcImportFailure
import com.vaultguard.app.core.uc.UcImportRequest
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.NoteMeta
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.storage.DuplicateGroup
import com.vaultguard.app.core.storage.GallerySaveResult
import com.vaultguard.app.core.storage.ImportResult
import com.vaultguard.app.core.storage.MediaAlbumService
import com.vaultguard.app.core.storage.UnlockResult
import com.vaultguard.app.core.storage.VaultRepository
import com.vaultguard.app.core.crypto.UnlockPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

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
    /** 主密码连续输错次数（用于登录页提示剩余机会） */
    val failedAttempts: Int = 0,
    /** 保险箱加密文件所在私有目录绝对路径（设置 → 安全状态展示） */
    val storagePath: String = "",
    val autoLockSeconds: Int = 60,
    val clipboardClearSeconds: Int = 30,
    /** 本地 AI 模型安装状态（模型文件位于应用私有目录） */
    val llmStatus: LlmModelStatus = LlmModelStatus(),
    /** 非 null 时展示「AI 识别结果」确认框 */
    val aiResult: AiRecognition? = null,
    /** 查重结果；null 表示尚未扫描 */
    val duplicateGroups: List<DuplicateGroup>? = null,
    /** 回收站条目（移入回收站、可恢复） */
    val trashEntries: List<MediaEntry> = emptyList(),
    /** 加密笔记（有效，按更新时间倒序） */
    val notes: List<NoteMeta> = emptyList(),
    /** 回收站里的笔记 */
    val noteTrash: List<NoteMeta> = emptyList(),
    /** 加密文件（有效，按更新时间倒序） */
    val files: List<FileMeta> = emptyList(),
    /** 回收站里的文件 */
    val fileTrash: List<FileMeta> = emptyList(),
    /** 文件页当前所在虚拟文件夹（"" 为根目录） */
    val fileFolder: String = "",
    /** 应用内文件预览（v1.15）：null 表示尚未加载完成或未打开；不可查看 / 过大时以 message 提示 */
    val filePreview: FileView? = null,
    /** 正在解密提取文件内容用于预览 */
    val filePreviewLoading: Boolean = false,
    /** 当前预览的文件名（加载中与不可查看时用于展示标题） */
    val filePreviewName: String = "",
    /** UC 视频导入进度文字；null 表示当前没有导入任务 */
    val ucProgress: String? = null,
    /** UC 导入可读错误（格式不支持 / 空间不足 / 密钥问题等），由导入页弹窗展示 */
    val ucError: String? = null,
    /** 设置 → 最近操作：内存中展示的审计记录（最新在前） */
    val auditEntries: List<AuditEntry> = emptyList(),
    /** 本地 AI 性能自检档案（仅当前设备 + 当前模型版本有效；null 表示未检测或已失效） */
    val aiProfile: AiSelfCheckProfile? = null,
    /** 正在执行本地 AI 性能自检 */
    val aiChecking: Boolean = false,
    val aiCheckProgress: String? = null,
    /** 视频 AI 索引状态（videoId → 加密索引的内存视图，锁定时清空） */
    val videoIndexes: Map<String, VideoSegmentIndex> = emptyMap(),
    /** 设置开关：导入视频后自动排队建立视频 AI 索引 */
    val videoAutoIndex: Boolean = true,
    /** 设置开关：AI 低风险写操作（打标签/加相册/文件改名）是否免确认直接执行（默认关闭） */
    val aiLowRiskAutoConfirm: Boolean = false,
    /** 相册设置：查看照片时上下滑动切换上一张/下一张（关闭后为左右滑动） */
    val photoVerticalSwipe: Boolean = true
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val container: com.vaultguard.app.AppContainer
        get() = (getApplication() as VaultApplication).container
    private val repository: VaultRepository
        get() = container.repository
    private val localLlm: LocalLlm
        get() = container.localLlm
    private val aiRuntime: AiBudgetState
        get() = container.aiRuntime
    private val videoIndexManager get() = container.videoIndexManager

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private companion object {
        /** 外部选择器返回豁免自动锁定的最长时限，超过后按正常规则重新锁定 */
        const val EXTERNAL_FLOW_GRACE_MS = 15 * 60 * 1000L
        /** 摘要 + 自动标签需要比一行指令更长的输出：在规划预算上多给 64 token，并限制在 112~160 */
        const val DIGEST_TOKEN_EXTRA = 64
        const val DIGEST_TOKEN_MIN = 112
        const val DIGEST_TOKEN_MAX = 160
    }

    private var toastJob: Job? = null
    private var clipboardJob: Job? = null
    private var aiCheckJob: Job? = null
    /** 文件预览请求序号：快速切换文件时丢弃过期结果 */
    private var filePreviewToken = 0
    /** 已为哪个「设备 + 模型版本」自动触发过自检，避免刷新时重复自动检测 */
    private var lastAutoCheckKey: String? = null
    private var backgroundElapsedRealtime: Long = 0L
    /** 最近一次启动系统选择器/相机等外部界面的时间（用于豁免该次返回时的自动锁定） */
    private var externalLaunchElapsedRealtime: Long = 0L
    private val thumbnailCache = mutableMapOf<String, ImageBitmap>()
    /** 本次进程是否已处理过解锁后的索引续跑（避免每次 refresh 重复触发） */
    private var wasUnlockedInProcess = false

    init {
        refresh()
        viewModelScope.launch {
            container.videoIndexManager.indexes.collect { map ->
                _uiState.update { it.copy(videoIndexes = map) }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val unlocked = repository.isUnlocked
            val llmStatus = localLlm.status()
            val stored = if (unlocked) runCatching { repository.readAiProfile() }.getOrNull() else null
            val validProfile = if (unlocked && llmStatus.installed && stored != null) {
                val stillValid = withContext(Dispatchers.IO) {
                    stored.matches(localLlm.deviceKey(), localLlm.modelKey())
                }
                stored.takeIf { stillValid }
            } else {
                null
            }
            val checking = _uiState.value.aiChecking
            if (!checking) aiRuntime.applyProfile(validProfile)
            _uiState.update {
                it.copy(
                    initialized = repository.isInitialized,
                    unlocked = unlocked,
                    storagePath = repository.storageRootPath,
                    items = repository.items(),
                    mediaEntries = runCatching { repository.mediaEntries() }.getOrDefault(emptyList()),
                    videoEntries = runCatching { repository.videoEntries() }.getOrDefault(emptyList()),
                    noteEntries = runCatching { repository.allNoteEntries() }.getOrDefault(emptyMap()),
                    trashEntries = runCatching { repository.trashEntries() }.getOrDefault(emptyList()),
                    notes = runCatching { repository.noteMetas() }.getOrDefault(emptyList()),
                    noteTrash = runCatching { repository.noteTrashMetas() }.getOrDefault(emptyList()),
                    files = runCatching { repository.fileMetas() }.getOrDefault(emptyList()),
                    fileTrash = runCatching { repository.fileTrashMetas() }.getOrDefault(emptyList()),
                    autoLockSeconds = repository.autoLockSeconds,
                    clipboardClearSeconds = repository.clipboardClearSeconds,
                    llmStatus = llmStatus,
                    videoAutoIndex = repository.settings.videoAutoIndex,
                    aiLowRiskAutoConfirm = repository.settings.aiLowRiskAutoConfirm,
                    photoVerticalSwipe = repository.settings.photoVerticalSwipe,
                    aiProfile = if (checking) it.aiProfile else validProfile
                )
            }
            if (unlocked && !wasUnlockedInProcess) {
                wasUnlockedInProcess = true
                // 解锁后恢复未完成的视频索引任务（从断点继续，不重复已完成帧）
                container.videoIndexManager.onUnlocked()
            }
            maybeAutoCheckAi(unlocked, validProfile)
        }
    }

    /** 模型已安装但没有当前设备 + 模型版本的有效自检档案时，自动检测一次 */
    private fun maybeAutoCheckAi(unlocked: Boolean, validProfile: AiSelfCheckProfile?) {
        if (!unlocked) return
        if (!_uiState.value.llmStatus.installed) return
        if (_uiState.value.aiChecking) return
        if (validProfile != null) return
        val key = localLlm.deviceKey() + "#" + localLlm.modelKey()
        if (lastAutoCheckKey == key) return
        lastAutoCheckKey = key
        runAiSelfCheck()
    }

    /** 本地 AI 性能自检：测加载耗时、首 token 延迟、生成速度、内存余量，映射为 4 档预算并加密保存 */
    fun runAiSelfCheck() {
        if (_uiState.value.aiChecking) return
        _uiState.update { it.copy(aiChecking = true, aiCheckProgress = "正在加载本地模型并测试推理…") }
        aiCheckJob = viewModelScope.launch {
            val profile = try {
                localLlm.measurePerformance()
            } catch (c: CancellationException) {
                _uiState.update { it.copy(aiChecking = false, aiCheckProgress = null) }
                throw c
            } catch (t: Throwable) {
                localLlm.unavailableProfile(t.message ?: "本地模型自检失败")
            }
            if (!repository.isUnlocked) {
                _uiState.update { it.copy(aiChecking = false, aiCheckProgress = null) }
                return@launch
            }
            val saved = runCatching { repository.writeAiProfile(profile) }.isSuccess
            aiRuntime.update(profile)
            _uiState.update {
                it.copy(
                    aiChecking = false,
                    aiCheckProgress = null,
                    aiProfile = profile,
                    llmStatus = localLlm.status()
                )
            }
            val message = when {
                !saved -> "自检完成但保存失败（当前档位：${profile.tier.label}）"
                profile.budget.available -> "本地 AI 自检完成：${profile.tier.label}档" +
                    String.format(Locale.US, "（%.1f token/s，首 token %d ms）", profile.tokensPerSecond, profile.firstTokenMs)
                else -> "本地 AI 自检结果：不可用（${profile.error.ifBlank { "性能不足" }}）"
            }
            showToast(message)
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

    private suspend fun handleUnlockResult(result: UnlockResult, onDone: (Boolean) -> Unit) {
        when (result) {
            is UnlockResult.Success -> {
                _uiState.update { it.copy(lockedOutUntil = 0L, failedAttempts = 0) }
                refresh()
                onDone(true)
            }
            is UnlockResult.WrongPassword -> {
                _uiState.update { it.copy(failedAttempts = result.failedAttempts, lockedOutUntil = 0L) }
                showToast(
                    "主密码错误，还可再试 ${result.remainingAttempts} 次；" +
                        "连续输错 ${UnlockPolicy.MAX_FAILED_ATTEMPTS} 次将清空全部数据"
                )
                onDone(false)
            }
            is UnlockResult.LockedOut -> {
                _uiState.update {
                    it.copy(
                        lockedOutUntil = System.currentTimeMillis() + result.remainingMillis,
                        failedAttempts = result.failedAttempts
                    )
                }
                val seconds = (result.remainingMillis + 999) / 1000
                val remaining = UnlockPolicy.remainingAttempts(result.failedAttempts)
                showToast(
                    if (remaining > 0) {
                        "连续输错 ${result.failedAttempts} 次，已锁定 $seconds 秒（还可再试 $remaining 次）"
                    } else {
                        "连续输错 ${result.failedAttempts} 次，已锁定 $seconds 秒"
                    }
                )
                onDone(false)
            }
            is UnlockResult.Wiped -> {
                // 连续输错 5 次：保险箱数据已在仓储层清空；这里清理模型文件、内存状态与缓存，回到首次安装状态
                aiCheckJob?.cancel()
                aiCheckJob = null
                runCatching { localLlm.deleteModels() }
                aiRuntime.reset()
                lastAutoCheckKey = null
                clearImageCache()
                runCatching {
                    getApplication<Application>().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                }
                _uiState.update {
                    it.copy(
                        lockedOutUntil = 0L,
                        failedAttempts = 0,
                        aiChecking = false,
                        aiCheckProgress = null,
                        aiProfile = null
                    )
                }
                refresh()
                showToast("连续输错 ${UnlockPolicy.MAX_FAILED_ATTEMPTS} 次，已清空全部数据并重置应用，请重新设置主密码")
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
                    aiRuntime.reset()
                    lastAutoCheckKey = null
                    videoIndexManager.clearMemory()
                    videoIndexManager.refreshFromStore()
                    _uiState.update { it.copy(aiProfile = null, videoIndexes = emptyMap()) }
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
            _uiState.update { it.copy(busy = false, duplicateGroups = null) }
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
            runCatching { repository.trashMedia(listOf(id)) }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            thumbnailCache.remove(id)
            _uiState.update { it.copy(duplicateGroups = null) }
            showToast("已移入回收站（可在回收站恢复）")
            refresh()
            onDone()
        }
    }

    /** 批量移入回收站（聊天确认卡确认后 / 播放页删除） */
    fun trashMediaEntries(ids: List<String>, onDone: () -> Unit = {}) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.trashMedia(ids) }
                .onSuccess { showToast("已把 ${it} 个媒体移入回收站（可恢复）") }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            clearImageCache()
            refresh()
            onDone()
        }
    }

    /** 加入相册（空串表示移出相册；播放页等人工入口使用） */
    fun setMediaAlbum(ids: List<String>, album: String) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.setMediaAlbum(ids, album) }
                .onSuccess {
                    showToast(
                        if (album.isBlank()) "已从相册移出 $it 个媒体"
                        else "已把 $it 个媒体加入相册「${album.trim().take(20)}」"
                    )
                }
                .onFailure { showToast("操作失败：${it.message ?: "未知错误"}") }
            refresh()
        }
    }

    /** 回收站：恢复 */
    fun restoreTrashEntry(entry: MediaEntry) {
        viewModelScope.launch {
            runCatching { repository.restoreTrash(listOf(entry.id)) }
                .onSuccess { showToast("已恢复「${entry.name.take(20)}」") }
                .onFailure { showToast("恢复失败：${it.message ?: "未知错误"}") }
            clearImageCache()
            refresh()
        }
    }

    /** 回收站：清空（永久删除密文） */
    fun emptyTrash() {
        viewModelScope.launch {
            runCatching { repository.emptyTrash() }
                .onSuccess { showToast("已清空回收站（永久删除 $it 项）") }
                .onFailure { showToast("清空失败：${it.message ?: "未知错误"}") }
            clearImageCache()
            videoIndexManager.refreshFromStore()
            refresh()
        }
    }

    // ---------------- 加密笔记（与聊天工具共用同一套加密存储） ----------------

    /** 读取单条有效笔记（详情 / 编辑页）；不存在或在回收站返回 null */
    suspend fun loadNoteForEdit(id: String): Note? =
        runCatching { repository.readNoteById(id) }.getOrNull()

    /** 笔记列表页搜索（走加密全文倒排索引）；空查询返回空列表 */
    suspend fun searchNotesForUi(query: String): List<NoteSummary> {
        if (query.isBlank()) return emptyList()
        return runCatching { repository.searchNotes(query, null, 30) }.getOrDefault(emptyList())
    }

    /** 新建或修改笔记；成功后回调笔记 ID */
    fun saveNote(
        id: String?,
        title: String,
        content: String,
        tags: List<String>,
        onSaved: (String) -> Unit
    ) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val saved = runCatching {
                if (id == null) {
                    repository.createNote(title, content, tags).id
                } else {
                    repository.updateNote(id, title, content, tags)?.id
                }
            }
            _uiState.update { it.copy(busy = false) }
            saved.onSuccess { newId ->
                if (newId == null) {
                    showToast("没有找到这条笔记（可能已移入回收站）")
                } else {
                    showToast(if (id == null) "已保存笔记（已加密）" else "已更新笔记（已加密）")
                    refresh()
                    onSaved(newId)
                }
            }.onFailure { showToast("保存失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 摘要 + 自动标签的生成上限（token）：按当前本地 AI 档位预算上浮并限幅 */
    private fun digestMaxTokens(): Int =
        (aiRuntime.budget.maxTokens + DIGEST_TOKEN_EXTRA).coerceIn(DIGEST_TOKEN_MIN, DIGEST_TOKEN_MAX)

    /**
     * 为一条已保存的笔记生成 AI 摘要和自动标签（v1.16）：
     * 只读取已保存的加密正文（编辑中未保存的内容不参与），结果写回笔记并刷新列表与搜索索引。
     */
    fun generateNoteDigest(noteId: String) {
        if (_uiState.value.busy) return
        aiUnavailableMessage()?.let { showToast(it); return }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在生成笔记摘要与标签（首次需加载模型）…") }
            val outcome = runCatching {
                val note = repository.readNoteById(noteId) ?: error("没有找到这条笔记（可能已移入回收站）")
                if (note.content.isBlank()) error("笔记正文为空，无法生成摘要")
                val prompt = AiDocDigest.buildPrompt(AiDocDigest.DocKind.NOTE, note.title, note.content)
                val raw = localLlm.generateText(prompt, digestMaxTokens())
                val digest = AiDocDigest.parse(raw)
                if (digest.isEmpty) error("模型没有给出有效结果，请重试")
                repository.saveNoteAiDigest(noteId, digest.summary, digest.tags, LocalLlm.MODEL_LABEL)
                    ?: error("没有找到这条笔记（可能已移入回收站）")
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            outcome.onSuccess { note ->
                val extra = if (note.aiTags.isEmpty()) "" else "和 ${note.aiTags.size} 个标签"
                showToast("已生成 AI 摘要$extra")
                refresh()
            }.onFailure { showToast("生成失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 笔记移入回收站（可恢复） */
    fun deleteNote(id: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            runCatching { repository.trashNotes(listOf(id)) }
                .onSuccess { showToast("已把笔记移入回收站（可恢复）") }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            refresh()
            onDone()
        }
    }

    /** 回收站：恢复笔记 */
    fun restoreNote(meta: NoteMeta) {
        viewModelScope.launch {
            runCatching { repository.restoreNotes(listOf(meta.id)) }
                .onSuccess { showToast("已恢复笔记「${meta.title.take(20)}」") }
                .onFailure { showToast("恢复失败：${it.message ?: "未知错误"}") }
            refresh()
        }
    }

    // ---------------- 加密文件（v1.12 文件域，与聊天工具共用同一套加密存储） ----------------

    /** 切换文件页当前文件夹（"" 表示根目录） */
    fun setFileFolder(folder: String) {
        _uiState.update { it.copy(fileFolder = FileSearch.normalizeFolder(folder)) }
    }

    /** 通过系统文件选择器导入已有文件（可多选）到当前文件夹：只复制加密密文，不删原文件 */
    fun importFiles(context: Context, uris: List<Uri>, onDone: () -> Unit = {}) {
        if (uris.isEmpty() || _uiState.value.busy) return
        viewModelScope.launch {
            val folder = _uiState.value.fileFolder
            _uiState.update { it.copy(busy = true, progressText = "正在准备加密文件…") }
            val outcome = runCatching {
                repository.importFilesFromUris(context, uris, folder) { index, total, name ->
                    _uiState.update {
                        it.copy(progressText = "正在加密 ${index + 1}/$total：${name.take(24)}")
                    }
                }
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            refresh()
            outcome.onSuccess { result ->
                if (result.added == 0) {
                    val reason = when {
                        result.insufficientSpace > 0 -> "手机剩余空间不足"
                        result.failed > 0 -> "文件过大或无法读取"
                        else -> "请重试"
                    }
                    showToast("没有文件被加密，$reason")
                } else {
                    val extra = buildString {
                        if (result.failed > 0) append("，${result.failed} 个失败")
                        if (result.insufficientSpace > 0) append("（${result.insufficientSpace} 个空间不足）")
                    }
                    showToast("已加密 ${result.added} 个文件$extra")
                }
            }.onFailure { showToast("文件加密失败：${it.message ?: "未知错误"}") }
            onDone()
        }
    }

    /** 文件改名（只改加密清单，不动密文） */
    fun renameFileEntry(id: String, newName: String) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            runCatching { repository.renameFile(id, newName) }
                .onSuccess { updated ->
                    showToast(
                        if (updated == null) "没有找到这个文件（可能已移入回收站）"
                        else "已改名为「${updated.name.take(24)}」"
                    )
                }
                .onFailure { showToast("改名失败：${it.message ?: "未知错误"}") }
            refresh()
        }
    }

    /** 把文件移动到指定虚拟文件夹（folder 为空表示根目录） */
    fun moveFileEntry(id: String, folder: String) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            runCatching { repository.moveFile(id, folder) }
                .onSuccess { updated ->
                    showToast(
                        if (updated == null) "没有找到这个文件（可能已移入回收站）"
                        else "已移动到「${FileSearch.folderLabel(updated.folder)}」"
                    )
                }
                .onFailure { showToast("移动失败：${it.message ?: "未知错误"}") }
            refresh()
        }
    }

    /** 文件移入回收站（可恢复） */
    fun deleteFileEntry(id: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            runCatching { repository.trashFiles(listOf(id)) }
                .onSuccess { showToast("已把文件移入回收站（可恢复）") }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            refresh()
            onDone()
        }
    }

    /** 回收站：恢复文件 */
    fun restoreFile(meta: FileMeta) {
        viewModelScope.launch {
            runCatching { repository.restoreFiles(listOf(meta.id)) }
                .onSuccess { showToast("已恢复文件「${meta.name.take(24)}」") }
                .onFailure { showToast("恢复失败：${it.message ?: "未知错误"}") }
            refresh()
        }
    }

    /** 文件列表页搜索（走加密全文倒排索引）；空查询返回空列表 */
    suspend fun searchFilesForUi(query: String): List<FileSummary> {
        if (query.isBlank()) return emptyList()
        return runCatching { repository.searchFiles(query, null, 30) }.getOrDefault(emptyList())
    }

    /** 打开应用内文件预览：解密并提取文本（txt / md / html / docx / xlsx / pptx），其余类型提示下载查看 */
    fun loadFilePreview(id: String) {
        val token = ++filePreviewToken
        _uiState.update {
            it.copy(
                filePreview = null,
                filePreviewLoading = true,
                filePreviewName = it.files.firstOrNull { meta -> meta.id == id }?.name.orEmpty()
            )
        }
        viewModelScope.launch {
            val name = _uiState.value.filePreviewName.ifEmpty {
                runCatching { repository.fileMetas().firstOrNull { it.id == id }?.name }.getOrNull().orEmpty()
            }
            val preview = runCatching { repository.previewFile(id) }.getOrNull()
            if (token != filePreviewToken) return@launch
            _uiState.update {
                it.copy(
                    filePreview = preview,
                    filePreviewLoading = false,
                    filePreviewName = name.ifEmpty { it.filePreviewName }
                )
            }
        }
    }

    /**
     * 为可读文件（txt / md / html / docx / xlsx / pptx 等）生成 AI 摘要和自动标签（v1.16）：
     * 复用内存中的解密提取文本（不落临时明文）交给本地模型，结果写入加密文件清单并刷新列表与搜索索引；
     * 无法提取文字的文件（PDF、旧版 Office、压缩包等）直接提示不支持。
     */
    fun generateFileDigest(id: String) {
        if (_uiState.value.busy) return
        aiUnavailableMessage()?.let { showToast(it); return }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在生成文件摘要与标签（首次需加载模型）…") }
            val outcome = runCatching {
                val meta = repository.fileMetas().firstOrNull { it.id == id }
                    ?: error("没有找到这个文件（可能已移入回收站）")
                val preview = repository.previewFile(id) ?: error("没有找到这个文件（可能已移入回收站）")
                if (!preview.viewable || preview.text.isBlank()) {
                    error("这类文件无法提取文字，暂不支持生成 AI 摘要（可下载后用其他应用打开）")
                }
                val prompt = AiDocDigest.buildPrompt(AiDocDigest.DocKind.FILE, meta.name, preview.text)
                val raw = localLlm.generateText(prompt, digestMaxTokens())
                val digest = AiDocDigest.parse(raw)
                if (digest.isEmpty) error("模型没有给出有效结果，请重试")
                repository.saveFileAiDigest(id, digest.summary, digest.tags, LocalLlm.MODEL_LABEL)
                    ?: error("没有找到这个文件（可能已移入回收站）")
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            outcome.onSuccess { meta ->
                val extra = if (meta.aiTags.isEmpty()) "" else "和 ${meta.aiTags.size} 个标签"
                showToast("已生成 AI 摘要$extra")
                refresh()
            }.onFailure { showToast("生成失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 把加密文件解密下载到用户通过系统文件选择器指定的位置（SAF 输出流，不落临时明文） */
    fun downloadFile(context: Context, meta: FileMeta, uri: Uri) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在下载：${meta.name.take(24)}") }
            val result = runCatching { repository.exportFileToUri(context, meta.id, uri) }
            _uiState.update { it.copy(busy = false, progressText = null) }
            result.onSuccess { ok ->
                if (ok) showToast("已下载「${meta.name.take(24)}」") else showToast("找不到这个文件（可能已移入回收站）")
            }.onFailure { showToast("下载失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 把加密视频解密并保存到系统媒体库 Movies/私语（流式解密，不落临时明文文件） */
    fun downloadVideo(context: Context, entry: MediaEntry) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在下载视频：${entry.name.take(24)}") }
            val result = try {
                repository.downloadVideoToGallery(context, entry)
            } catch (t: Throwable) {
                GallerySaveResult.Failure(t.message ?: "读取视频失败")
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            when (result) {
                is GallerySaveResult.Success -> showToast("已保存到相册：Movies/私语/${result.name}")
                GallerySaveResult.PermissionRequired -> showToast("未授予存储权限，无法保存到相册")
                is GallerySaveResult.Failure -> showToast("下载失败：${result.message}")
            }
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

    // ---------------- 本地 AI 模型与识别 ----------------

    fun importLlmModels(uris: List<Uri>) {
        if (_uiState.value.busy) return
        // 更换模型文件时先停掉进行中的自检（旧模型结果不再适用）
        aiCheckJob?.cancel()
        aiCheckJob = null
        _uiState.update { it.copy(aiChecking = false, aiCheckProgress = null) }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在导入本地模型…") }
            val outcome = runCatching {
                localLlm.importModels(uris) { message ->
                    _uiState.update { it.copy(progressText = message) }
                }
            }
            _uiState.update {
                it.copy(busy = false, progressText = null, llmStatus = localLlm.status())
            }
            outcome.onSuccess { message ->
                // 模型文件已更换：旧自检档案失效，清空后由 refresh 自动重新检测
                runCatching { repository.clearAiProfile() }
                aiRuntime.reset()
                lastAutoCheckKey = null
                _uiState.update { it.copy(aiProfile = null) }
                showToast(message)
            }.onFailure { showToast("导入失败：${it.message ?: "未知错误"}") }
            refresh()
        }
    }

    fun deleteLlmModels() {
        viewModelScope.launch {
            aiCheckJob?.cancel()
            aiCheckJob = null
            runCatching { localLlm.deleteModels() }
            runCatching { repository.clearAiProfile() }
            aiRuntime.reset()
            lastAutoCheckKey = null
            _uiState.update {
                it.copy(
                    llmStatus = localLlm.status(),
                    aiProfile = null,
                    aiChecking = false,
                    aiCheckProgress = null
                )
            }
            showToast("已删除本地模型文件")
        }
    }

    fun releaseLlmMemory() {
        viewModelScope.launch {
            runCatching { localLlm.releaseMemory() }
            showToast("已释放本地模型占用的内存")
        }
    }

    fun dismissAiResult() = _uiState.update { it.copy(aiResult = null) }

    /** 本地 AI 不可用时的统一提示（预算为不可用档位或尚未完成自检） */
    private fun aiUnavailableMessage(): String? {
        if (aiRuntime.budget.available) return null
        val reason = aiUnavailableReason(aiRuntime.profile, localLlm.status().installed, false) ?: "性能自检未通过"
        return "本地 AI 当前不可用：$reason。请到「设置 → 本地 AI 性能自检」重新检测"
    }

    /** 对某条目的备注图片执行本地 AI 识别；结果写入加密索引并弹出确认框 */
    fun describeNoteImage(itemId: String, imageId: String) {
        if (_uiState.value.busy) return
        aiUnavailableMessage()?.let { showToast(it); return }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在识别图片（首次需加载模型）…") }
            val outcome = runCatching {
                val bytes = repository.readNoteImageBytes(itemId, imageId) ?: error("找不到这张备注图片")
                val raw = try {
                    localLlm.describeImage(bytes, AiPromptTemplates.NOTE_INSTRUCTION)
                } finally {
                    bytes.wipe()
                }
                val parsed = AiResultParser.parse(raw)
                if (parsed.caption.isBlank() && parsed.tags.isEmpty()) error("模型没有给出有效结果，请重试")
                repository.saveMediaAiResult(imageId, parsed.caption, parsed.tags, parsed.category, LocalLlm.MODEL_LABEL)
                AiRecognition(imageId, itemId, parsed.caption, parsed.tags, parsed.category)
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            outcome.onSuccess { result ->
                _uiState.update { it.copy(aiResult = result) }
                refresh()
            }.onFailure { showToast("识别失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 把 AI 描述追加到条目文字备注（只追加 note 字段，不改任何敏感字段） */
    fun appendAiResultToNote(result: AiRecognition) {
        val itemId = result.itemId ?: return
        viewModelScope.launch {
            runCatching { repository.appendItemNote(itemId, "AI识别：${result.caption}") }
                .onSuccess { showToast("已写入条目备注") }
                .onFailure { showToast("写入失败：${it.message ?: "未知错误"}") }
            _uiState.update { it.copy(aiResult = null) }
            refresh()
        }
    }

    /** 加密相册查重：完全相同（SHA-256）+ 近似重复（dHash 汉明距离） */
    fun scanDuplicates() {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在检查重复图片…") }
            val outcome = runCatching {
                repository.findDuplicateGroups { done, total ->
                    _uiState.update {
                        it.copy(
                            progressText = if (total > 0) "正在比对图片指纹 $done/$total…" else "正在检查重复图片…"
                        )
                    }
                }
            }
            outcome.onSuccess { groups ->
                _uiState.update { it.copy(busy = false, progressText = null, duplicateGroups = groups) }
                showToast(if (groups.isEmpty()) "未发现重复或相似图片" else "发现 ${groups.size} 组重复/相似图片")
            }.onFailure {
                _uiState.update { it.copy(busy = false, progressText = null) }
                showToast("查重失败：${it.message ?: "未知错误"}")
            }
        }
    }

    /** 删除查重界面勾选的重复图片，随后自动重新扫描 */
    fun deleteDuplicateImages(ids: List<String>) {
        if (ids.isEmpty() || _uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, progressText = "正在删除所选重复图片…") }
            val outcome = runCatching { repository.deleteGalleryImages(ids) }
            if (outcome.isFailure) {
                _uiState.update { it.copy(busy = false, progressText = null) }
                showToast("删除失败：${outcome.exceptionOrNull()?.message ?: "未知错误"}")
                return@launch
            }
            clearImageCache()
            _uiState.update { it.copy(progressText = "正在重新检查重复图片…") }
            val groups = runCatching { repository.findDuplicateGroups() }.getOrNull()
            _uiState.update {
                it.copy(
                    busy = false,
                    progressText = null,
                    duplicateGroups = groups ?: it.duplicateGroups
                )
            }
            refresh()
            showToast("已删除 ${ids.size} 张重复图片")
        }
    }

    /** 相册设置：照片查看器的滑动方向（默认上下滑动；关闭后左右滑动） */
    fun setPhotoVerticalSwipe(enabled: Boolean) {
        repository.settings.photoVerticalSwipe = enabled
        _uiState.update { it.copy(photoVerticalSwipe = enabled) }
        showToast(if (enabled) "照片查看已改为上下滑动" else "照片查看已改为左右滑动")
    }

    /** 对单张相册图片执行本地 AI 分析（已有结果会覆盖更新，图片字节用完立即清零） */
    fun analyzeGalleryImage(entry: MediaEntry) {
        if (_uiState.value.busy) return
        aiUnavailableMessage()?.let { showToast(it); return }
        viewModelScope.launch {
            if (!localLlm.status().installed) {
                showToast("请先在「设置 → 本地 AI 模型」导入模型文件")
                return@launch
            }
            _uiState.update { it.copy(busy = true, progressText = "正在 AI 分析这张图片（首次需加载模型）…") }
            val outcome = runCatching { analyzeGalleryEntry(entry) }
            _uiState.update { it.copy(busy = false, progressText = null) }
            outcome.onSuccess {
                refresh()
                showToast("AI 分析完成，已更新这张图片的描述与标签")
            }.onFailure {
                showToast("AI 分析失败：${it.message ?: "未知错误"}")
            }
        }
    }

    /** 单张相册图片识别并写入加密索引（调用方负责 busy 状态） */
    private suspend fun analyzeGalleryEntry(entry: MediaEntry) {
        val bytes = repository.readMediaBytes(entry.id) ?: error("找不到这张图片或读取失败")
        val raw = try {
            localLlm.describeImage(bytes, AiPromptTemplates.GALLERY_INSTRUCTION)
        } finally {
            bytes.wipe()
        }
        val parsed = AiResultParser.parse(raw)
        if (parsed.caption.isBlank() && parsed.tags.isEmpty()) error("模型没有给出有效结果，请重试")
        repository.saveMediaAiResult(entry.id, parsed.caption, parsed.tags, parsed.category, LocalLlm.MODEL_LABEL)
    }

    /**
     * 批量分析加密相册图片（逐张串行，失败继续下一张）：
     * - forceReanalyze = false：只分析还没有 AI 描述/标签的图片；
     * - forceReanalyze = true：对全部图片重新识别并覆盖已有 AI 描述、标签与分类（用户确认后调用）。
     */
    fun analyzeGalleryImages(forceReanalyze: Boolean = false) {
        if (_uiState.value.busy) return
        aiUnavailableMessage()?.let { showToast(it); return }
        viewModelScope.launch {
            val all = repository.mediaEntries()
            val targets = if (forceReanalyze) all else all.filter { it.aiCaption.isBlank() }
            if (targets.isEmpty()) {
                showToast(
                    if (forceReanalyze) "加密相册里还没有图片"
                    else "相册图片都已完成 AI 分析，可确认后重新分析全部图片"
                )
                return@launch
            }
            if (!localLlm.status().installed) {
                showToast("请先在「设置 → 本地 AI 模型」导入模型文件")
                return@launch
            }
            _uiState.update {
                it.copy(
                    busy = true,
                    progressText = if (forceReanalyze) "正在重新分析相册图片…" else "正在加载本地模型…"
                )
            }
            var done = 0
            var failed = 0
            for ((index, entry) in targets.withIndex()) {
                _uiState.update {
                    it.copy(
                        progressText = (if (forceReanalyze) "正在重新分析图片 " else "正在分析图片 ") +
                            "${index + 1}/${targets.size}…"
                    )
                }
                val ok = runCatching { analyzeGalleryEntry(entry) }.isSuccess
                if (ok) done++ else failed++
            }
            _uiState.update { it.copy(busy = false, progressText = null) }
            refresh()
            val prefix = if (forceReanalyze) "重新 AI 分析完成" else "AI 分析完成"
            showToast("$prefix：成功 $done 张" + if (failed > 0) "，失败 $failed 张" else "")
        }
    }

    // ---------------- 视频 AI 索引 ----------------

    /** 设置：导入视频后是否自动排队建视频索引（低端/不可用档位不自动索引，仍可手动建索引） */
    fun setVideoAutoIndex(enabled: Boolean) {
        repository.settings.videoAutoIndex = enabled
        refresh()
    }

    /**
     * 设置：AI 低风险写操作是否免确认直接执行（默认关闭）。
     * 仅对打标签 / 加相册 / 文件改名生效，执行后审计记为 auto_approve；删除、新建、移动等仍弹确认卡。
     */
    fun setAiLowRiskAutoConfirm(enabled: Boolean) {
        repository.settings.aiLowRiskAutoConfirm = enabled
        refresh()
    }

    /** 手动建索引 / 继续未完成索引（低端档位也允许） */
    fun startVideoIndex(entry: MediaEntry) {
        if (!_uiState.value.unlocked) return
        if (!localLlm.status().installed) {
            showToast("请先在「设置 → 本地 AI 模型」导入模型文件")
            return
        }
        videoIndexManager.start(entry.id, entry.durationMs)
        showToast("已开始建立视频索引，可继续播放或返回首页")
    }

    fun pauseVideoIndex(videoId: String) {
        videoIndexManager.pause(videoId)
        showToast("已暂停视频索引，进度已保存")
    }

    /** 重新索引：丢弃旧片段从 0s 重建 */
    fun reindexVideo(entry: MediaEntry) {
        if (!_uiState.value.unlocked) return
        if (!localLlm.status().installed) {
            showToast("请先在「设置 → 本地 AI 模型」导入模型文件")
            return
        }
        videoIndexManager.reindex(entry.id, entry.durationMs)
        showToast("已开始重新建立视频索引")
    }

    /** 删除视频索引（可重新建索引） */
    fun deleteVideoIndex(videoId: String) {
        videoIndexManager.deleteIndex(videoId)
        showToast("已删除视频索引，可随时重新建立")
    }

    /** 手动修改视频标签（播放页设置 → 查看标签）：按差异写入加密媒体索引，可为空列表清空标签 */
    fun updateVideoTags(entry: MediaEntry, tags: List<String>) {
        val old = entry.tags
        val new = tags.map { it.trim() }.filter { it.isNotEmpty() }.map { it.take(20) }.distinct().take(20)
        val add = new.filter { it !in old }
        val remove = old.filter { it !in new }
        if (add.isEmpty() && remove.isEmpty()) {
            showToast("标签没有变化")
            return
        }
        viewModelScope.launch {
            runCatching { repository.updateMediaTags(listOf(entry.id), add, remove) }
                .onSuccess {
                    showToast(if (new.isEmpty()) "已清空视频标签" else "已更新视频标签")
                    refresh()
                }
                .onFailure { showToast("更新标签失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 导入视频后对新增视频自动排队索引（开关与 AI 档位由管理器判断） */
    private suspend fun enqueueNewVideos(beforeIds: Set<String>) {
        val added = runCatching { repository.videoEntries() }.getOrDefault(emptyList())
            .filter { it.id !in beforeIds }
        added.forEach { entry -> videoIndexManager.enqueueAfterImport(entry.id, entry.durationMs) }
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
            val beforeIds = runCatching { repository.videoEntries().map { it.id }.toSet() }
                .getOrDefault(emptySet())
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
            runCatching { enqueueNewVideos(beforeIds) }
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
            // 移入回收站时暂停仍在进行的视频索引（索引文件保留，恢复后仍可检索或重建）
            runCatching { videoIndexManager.pause(id) }
            runCatching { repository.trashMedia(listOf(id)) }
                .onFailure { showToast("删除失败：${it.message ?: "未知错误"}") }
            thumbnailCache.remove(id)
            showToast("已移入回收站（可在回收站恢复）")
            refresh()
            onDone()
        }
    }

    // ---------------- UC 视频导入 ----------------

    private var ucJob: Job? = null

    /**
     * 批量导入 UC 视频（可多选）：按清单顺序逐个导入，单个失败不中断后续；
     * 全部完成后统一刷新列表并把结果交回导入页（用于从待导入清单移除成功项、决定是否跳转）。
     * 取消只回滚当前正在导入的视频，之前已完成的保留；回调仍会返回已成功的下标。
     */
    fun importUcVideos(
        context: Context,
        requests: List<UcImportRequest>,
        keyBytes: ByteArray?,
        onFinished: (UcImportBatchResult) -> Unit
    ) {
        if (requests.isEmpty() || ucJob?.isActive == true) return
        ucJob = viewModelScope.launch {
            val total = requests.size
            val successIds = ArrayList<String>()
            val succeededIndexes = LinkedHashSet<Int>()
            val failures = ArrayList<UcImportFailure>()
            var cancelled = false
            val keyCopy = keyBytes?.copyOf()
            val beforeIds = runCatching { repository.videoEntries().map { it.id }.toSet() }
                .getOrDefault(emptySet())
            try {
                _uiState.update { it.copy(ucProgress = "准备导入…", ucError = null) }
                for ((index, request) in requests.withIndex()) {
                    val name = request.displayName
                    _uiState.update {
                        it.copy(ucProgress = UcBatchText.progress(index, total, name))
                    }
                    try {
                        val entry = repository.importUcVideo(context, request, keyCopy) { message ->
                            _uiState.update {
                                it.copy(ucProgress = UcBatchText.progress(index, total, name, message))
                            }
                        }
                        successIds.add(entry.id)
                        succeededIndexes.add(index)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        failures.add(UcImportFailure(index, name, t.message ?: "导入失败"))
                    }
                }
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                keyCopy?.fill(0)
                _uiState.update { it.copy(ucProgress = null) }
                clearImageCache()
                refresh()
            }

            val result = UcImportBatchResult(total, successIds, succeededIndexes, failures, cancelled)
            if (!cancelled && successIds.isNotEmpty()) {
                // 导入完成后按设置与 AI 档位自动排队视频索引（低端档位不自动，可手动建索引）
                runCatching { enqueueNewVideos(beforeIds) }
            }
            if (cancelled) {
                _uiState.update { it.copy(ucError = null) }
                showToast(UcBatchText.cancelToast(successIds.size))
            } else {
                val summary = UcBatchText.errorSummary(result)
                _uiState.update { it.copy(ucError = summary) }
                if (summary == null && successIds.isNotEmpty()) {
                    showToast(UcBatchText.completeToast(successIds.size, requests.first().displayName))
                }
                // 同步更新视频列表，保证跳转播放页时新条目已在 state.videoEntries 中
                runCatching { repository.videoEntries() }.getOrNull()?.let { latest ->
                    _uiState.update { it.copy(videoEntries = latest) }
                }
            }
            onFinished(result)
        }
    }

    fun cancelUcImport() {
        ucJob?.cancel()
    }

    fun dismissUcError() = _uiState.update { it.copy(ucError = null) }

    /** 读取最近操作审计（设置 → 最近操作） */
    fun loadAuditLog(limit: Int = 100) {
        viewModelScope.launch {
            val entries = runCatching { repository.readAudit(limit) }.getOrDefault(emptyList())
            _uiState.update { it.copy(auditEntries = entries) }
        }
    }

    fun clearAuditLog() {
        viewModelScope.launch {
            runCatching { repository.clearAudit() }
                .onSuccess {
                    _uiState.update { it.copy(auditEntries = emptyList()) }
                    showToast("已清空操作记录")
                }
                .onFailure { showToast("清空失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 给相册图片添加标签（加密相册 → 整理相册） */
    fun addMediaTags(ids: List<String>, tags: List<String>) {
        if (ids.isEmpty() || tags.isEmpty()) return
        viewModelScope.launch {
            runCatching { repository.updateMediaTags(ids, tags, emptyList()) }
                .onSuccess {
                    showToast("已添加标签：${tags.joinToString("、")}")
                    refresh()
                }
                .onFailure { showToast("添加标签失败：${it.message ?: "未知错误"}") }
        }
    }

    /** 用本地 LLM 识别备注图片并提取条目字段（只返回结果，不直接写库；由编辑页核对后保存） */
    suspend fun recognizeNoteForItem(
        context: Context,
        stagedUri: Uri?,
        itemId: String?,
        imageId: String?
    ): ItemExtraction {
        aiUnavailableMessage()?.let { error(it) }
        return withContext(Dispatchers.IO) {
            val bytes = when {
                stagedUri != null -> NoteImageProcessor.prepare(context, stagedUri)?.bytes ?: error("无法读取所选图片")
                itemId != null && imageId != null -> repository.readNoteImageBytes(itemId, imageId) ?: error("找不到这张备注图片")
                else -> error("请先选择或添加一张图片备注")
            }
            try {
                // 与聊天图片新增共用分步识别：先判类型 → 按类型提取 → 账号可疑时补读标题与账号
                val parsed = container.itemExtractor.extract(bytes)
                if (!parsed.hasUsefulInfo && parsed.note.isBlank()) {
                    error("没能从图片中识别出可填写的信息，请换一张更清晰的图片")
                }
                parsed
            } finally {
                bytes.wipe()
            }
        }
    }

    /** 播放器用的解密数据源工厂：按需分块解密，不落明文文件 */
    fun videoDataSourceFactory(id: String): DataSource.Factory =
        DataSource.Factory { repository.newVideoDataSource(id) }

    /** 系统选择器 / 相机 / 文件夹选择即将打开：标记本次外部流程，返回时豁免一次自动锁定 */
    fun onExternalLauncherStarted() {
        externalLaunchElapsedRealtime = SystemClock.elapsedRealtime()
    }

    fun onAppBackground() {
        if (_uiState.value.unlocked) {
            backgroundElapsedRealtime = SystemClock.elapsedRealtime()
        }
    }

    fun onAppForeground() {
        if (backgroundElapsedRealtime == 0L) return
        val now = SystemClock.elapsedRealtime()
        val elapsedSeconds = (now - backgroundElapsedRealtime) / 1000L
        backgroundElapsedRealtime = 0L
        val launchedAt = externalLaunchElapsedRealtime
        externalLaunchElapsedRealtime = 0L
        // 从系统选择器/相机返回：本次不自动锁定（否则「立即锁定」下选完照片/文件夹回来会直接进密码页）
        if (launchedAt != 0L && now - launchedAt <= EXTERNAL_FLOW_GRACE_MS) {
            return
        }
        val limit = _uiState.value.autoLockSeconds
        if (limit == 0 || elapsedSeconds >= limit) {
            lock()
            showToast("已自动锁定")
        }
    }

    fun lock() {
        externalLaunchElapsedRealtime = 0L
        wasUnlockedInProcess = false
        // 先暂停视频索引并保存进度，再锁定仓储清空内存索引
        runCatching { videoIndexManager.onLocked() }
        aiCheckJob?.cancel()
        aiCheckJob = null
        lastAutoCheckKey = null
        aiRuntime.reset()
        repository.lock()
        clearImageCache()
        ucJob?.cancel()
        _uiState.update {
            it.copy(
                aiResult = null,
                duplicateGroups = null,
                ucProgress = null,
                ucError = null,
                auditEntries = emptyList(),
                aiProfile = null,
                aiChecking = false,
                aiCheckProgress = null,
                videoIndexes = emptyMap(),
                notes = emptyList(),
                noteTrash = emptyList(),
                files = emptyList(),
                fileTrash = emptyList(),
                fileFolder = "",
                filePreview = null,
                filePreviewLoading = false,
                filePreviewName = ""
            )
        }
        filePreviewToken++
        // 锁定时释放 :llm 进程中的模型内存（隐私 + 省内存），下次识别时按需重新加载
        viewModelScope.launch { runCatching { localLlm.releaseMemory() } }
        clipboardJob?.cancel()
        runCatching {
            (getApplication() as Context).getSystemService(Context.CLIPBOARD_SERVICE)
                .let { it as ClipboardManager }
                .setPrimaryClip(ClipData.newPlainText("", ""))
        }
        refresh()
    }
}
