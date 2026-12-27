package com.vaultguard.app

import android.content.Context
import com.vaultguard.app.core.ai.LocalLlm
import com.vaultguard.app.core.crypto.LegacyKeyCleanup
import com.vaultguard.app.core.crypto.VaultCryptoService
import com.vaultguard.app.core.storage.EncryptedMediaStore
import com.vaultguard.app.core.storage.ExportImportService
import com.vaultguard.app.core.storage.SettingsStore
import com.vaultguard.app.core.storage.VaultRepository
import com.vaultguard.app.core.storage.VaultStore

/** 手动依赖注入容器：后续新增功能模块或同步适配器时，只需在此注册 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    init {
        // 已取消指纹解锁：清理旧版本可能留在 Keystore 里的包装密钥
        LegacyKeyCleanup.deleteLegacyBiometricKey()
    }

    val crypto = VaultCryptoService()
    val store = VaultStore(appContext)
    val mediaStore = EncryptedMediaStore(appContext)
    val settings = SettingsStore(appContext)
    val exportImport = ExportImportService()
    val repository = VaultRepository(crypto, store, mediaStore, exportImport, settings)
    /** 本地多模态 AI（模型管理 + :llm 进程推理客户端） */
    val localLlm = LocalLlm(appContext)
}
