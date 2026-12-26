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
import androidx.biometric.BiometricManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaultguard.app.VaultApplication
import com.vaultguard.app.core.crypto.BiometricEncryptSetup
import com.vaultguard.app.core.crypto.BiometricWrapMode
import com.vaultguard.app.core.crypto.VaultCryptoService
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.VaultItem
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
import java.util.concurrent.Executor

enum class BiometricTier { NONE, WEAK, STRONG }

data class VaultUiState(
    val initialized: Boolean = true,
    val unlocked: Boolean = false,
    val items: List<VaultItem> = emptyList(),
    val mediaEntries: List<MediaEntry> = emptyList(),
    val biometricEnabled: Boolean = false,
    val biometricHardwareBacked: Boolean = false,
    val biometricSupported: Boolean = false,
    val biometricTier: BiometricTier = BiometricTier.NONE,
    val biometricCompatMode: Boolean = false,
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
            val tier = detectBiometricTier()
            _uiState.update {
                it.copy(
                    initialized = repository.isInitialized,
                    unlocked = repository.isUnlocked,
                    items = repository.items(),
                    mediaEntries = runCatching { repository.mediaEntries() }.getOrDefault(emptyList()),
                    biometricEnabled = runCatching { repository.isBiometricEnabled() }.getOrDefault(false),
                    biometricHardwareBacked = repository.biometricsHardwareBacked,
                    biometricSupported = tier != BiometricTier.NONE,
                    biometricTier = tier,
                    biometricCompatMode = runCatching { repository.isBiometricCompatMode() }.getOrDefault(false),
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

    private var biometricFlowActive = false

    fun unlockWithBiometric(activity: FragmentActivity) {
        if (biometricFlowActive) return
        viewModelScope.launch {
            when (val plan = repository.prepareBiometricUnlock()) {
                VaultCryptoService.BiometricUnlockPlan.Unavailable -> {
                    showToast("指纹快捷解锁不可用，请使用主密码解锁后重新开启指纹")
                    refresh()
                }

                is VaultCryptoService.BiometricUnlockPlan.Compat -> {
                    // 兼容模式：指纹只作应用层验证，随后由硬件密钥直接解密 VMK 副本
                    biometricFlowActive = true
                    authenticate(
                        activity = activity,
                        title = "指纹解锁",
                        subtitle = "验证任一已录入指纹以打开保险箱",
                        tier = _uiState.value.biometricTier,
                        cipher = null,
                        onSuccess = {
                            viewModelScope.launch {
                                val result = repository.finishBiometricUnlock(null)
                                biometricFlowActive = false
                                handleBiometricUnlockResult(result)
                            }
                        },
                        onDismiss = { biometricFlowActive = false }
                    )
                }

                is VaultCryptoService.BiometricUnlockPlan.AuthBound -> {
                    val originalCipher = plan.cipher
                    biometricFlowActive = true
                    authenticate(
                        activity = activity,
                        title = "指纹解锁",
                        subtitle = "验证任一已录入指纹以打开保险箱",
                        tier = _uiState.value.biometricTier,
                        cipher = originalCipher,
                        onSuccess = { authCipher ->
                            viewModelScope.launch {
                                val result = repository.finishBiometricUnlock(authCipher ?: originalCipher)
                                biometricFlowActive = false
                                handleBiometricUnlockResult(result)
                            }
                        },
                        onDismiss = { biometricFlowActive = false }
                    )
                }
            }
        }
    }

    private fun handleBiometricUnlockResult(result: UnlockResult) {
        when (result) {
            is UnlockResult.Success -> {
                _uiState.update { it.copy(lockedOutUntil = 0L) }
                refresh()
            }
            else -> showToast("指纹校验未通过，请使用主密码")
        }
    }

    fun enableBiometric(activity: FragmentActivity) {
        if (biometricFlowActive) return
        viewModelScope.launch {
            val tier = detectBiometricTier()
            if (tier == BiometricTier.NONE) {
                showToast("当前设备没有可用的指纹，请使用主密码")
                refresh()
                return@launch
            }
            startBiometricEnable(
                activity = activity,
                tier = tier,
                mode = BiometricWrapMode.AUTH_BOUND,
                allowFallback = true
            )
        }
    }

    /**
     * 开启指纹：严格模式先用 CryptoObject 绑定认证；若系统在认证后拒绝使用密钥
     * （部分华为/鸿蒙机型会抛 Key user not authenticated），自动降级为兼容模式再试一次。
     */
    private suspend fun startBiometricEnable(
        activity: FragmentActivity,
        tier: BiometricTier,
        mode: BiometricWrapMode,
        allowFallback: Boolean
    ) {
        val setup: BiometricEncryptSetup? = runCatching {
            repository.prepareBiometricEnable(tier == BiometricTier.STRONG, mode)
        }.getOrNull()
        if (setup == null) {
            if (mode == BiometricWrapMode.AUTH_BOUND && allowFallback) {
                startBiometricEnable(activity, tier, BiometricWrapMode.COMPAT, false)
            } else {
                showToast("无法创建指纹加密密钥，请检查系统指纹设置")
                refresh()
            }
            return
        }
        val usesCryptoObject = mode == BiometricWrapMode.AUTH_BOUND
        biometricFlowActive = true
        authenticate(
            activity = activity,
            title = if (usesCryptoObject) "开启指纹快捷解锁" else "开启指纹快捷解锁（兼容模式）",
            subtitle = "验证任一已录入指纹，即可用于快捷解锁",
            tier = tier,
            cipher = if (usesCryptoObject) setup.cipher else null,
            onSuccess = { authCipher ->
                viewModelScope.launch {
                    val outcome = repository.finishBiometricEnable(setup, authCipher)
                    biometricFlowActive = false
                    if (outcome.ok) {
                        showToast(
                            if (mode == BiometricWrapMode.AUTH_BOUND) {
                                "已开启指纹快捷解锁，可用任一已录入指纹"
                            } else {
                                "已开启指纹快捷解锁（兼容模式），每次打开仍需验证指纹"
                            }
                        )
                        refresh()
                    } else if (mode == BiometricWrapMode.AUTH_BOUND && allowFallback) {
                        showToast(
                            "硬件绑定指纹密钥不可用（${outcome.detail}），已切换兼容模式，请再验证一次指纹"
                        )
                        startBiometricEnable(activity, tier, BiometricWrapMode.COMPAT, false)
                    } else {
                        showToast("开启失败：${outcome.detail ?: "未知错误"}")
                        refresh()
                    }
                }
            },
            onDismiss = {
                biometricFlowActive = false
                refresh()
            }
        )
    }

    private fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        tier: BiometricTier,
        cipher: javax.crypto.Cipher?,
        onSuccess: (javax.crypto.Cipher?) -> Unit,
        onDismiss: () -> Unit
    ) {
        val executor: Executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                // 严格模式优先使用系统返回的已授权 Cipher，缺失时退回原始 Cipher
                onSuccess(result.cryptoObject?.cipher ?: cipher)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                ) {
                    onDismiss()
                    return
                }
                showToast(describeBiometricError(errorCode, errString))
                onDismiss()
            }
        }
        val authenticators = if (tier == BiometricTier.STRONG) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        }
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("使用主密码")
            .setAllowedAuthenticators(authenticators)
            .build()
        val prompt = BiometricPrompt(activity, executor, callback)
        if (cipher != null) {
            prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
        } else {
            prompt.authenticate(promptInfo)
        }
    }

    private fun describeBiometricError(code: Int, errString: CharSequence): String = when (code) {
        BiometricPrompt.ERROR_LOCKOUT -> "指纹尝试次数过多，请稍后再试"
        BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> "指纹已被系统停用，请在系统设置中解锁或使用主密码"
        BiometricPrompt.ERROR_HW_NOT_PRESENT, BiometricPrompt.ERROR_NO_BIOMETRICS ->
            "当前设备没有可用的指纹传感器，请先在系统设置中录入指纹"
        BiometricPrompt.ERROR_HW_UNAVAILABLE -> "指纹传感器暂不可用，请稍后重试"
        BiometricPrompt.ERROR_UNABLE_TO_PROCESS -> "无法识别指纹，请擦拭传感器后重试"
        BiometricPrompt.ERROR_TIMEOUT -> "指纹验证超时，请重试"
        BiometricPrompt.ERROR_CANCELED -> "指纹验证被系统中断，请重试"
        else -> errString.toString()
    }

    private fun detectBiometricTier(): BiometricTier {
        val manager = BiometricManager.from(getApplication())
        if (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
        ) return BiometricTier.STRONG
        if (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
        ) return BiometricTier.WEAK
        return BiometricTier.NONE
    }

    fun disableBiometric() {
        viewModelScope.launch {
            repository.disableBiometrics()
            showToast("已关闭指纹快捷解锁")
            refresh()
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
        activity: FragmentActivity,
        uris: List<Uri>,
        onDeleteRequest: (PendingIntent) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            val outcome = repository.addMediaFromUris(activity, uris)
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
            requestAlbumDeletion(activity, outcome.uris, onDeleteRequest)
        }
    }

    private fun requestAlbumDeletion(
        activity: FragmentActivity,
        uris: List<Uri>,
        onDeleteRequest: (PendingIntent) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pending = MediaAlbumService.createDeleteRequest(activity, uris)
            if (pending != null) {
                onDeleteRequest(pending)
            } else {
                showToast("图片已加密，但系统未允许自动删除相册原图，请手动删除")
            }
        } else {
            val deleted = MediaAlbumService.deleteLegacy(activity, uris)
            showToast(
                if (deleted > 0) "已从相册删除 $deleted 张原图"
                else "图片已加密，但相册原图需手动删除"
            )
        }
    }

    fun onAlbumDeleteResult(success: Boolean) {
        showToast(if (success) "已从相册删除原图" else "图片已加密，相册原图未删除（可手动删除）")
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
