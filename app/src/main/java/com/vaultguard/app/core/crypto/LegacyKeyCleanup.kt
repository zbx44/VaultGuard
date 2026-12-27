package com.vaultguard.app.core.crypto

import java.security.KeyStore

/**
 * 旧版本曾支持指纹快捷解锁，并在 Android Keystore 中保留过一把包装密钥。
 * 取消指纹功能后，启动时把遗留密钥一并清除，确保本机不再存在任何指纹解锁凭据。
 */
object LegacyKeyCleanup {
    private const val LEGACY_BIOMETRIC_KEY_ALIAS = "vaultguard_biometric_wrap_v1"

    fun deleteLegacyBiometricKey() {
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(LEGACY_BIOMETRIC_KEY_ALIAS)) {
                keyStore.deleteEntry(LEGACY_BIOMETRIC_KEY_ALIAS)
            }
        }
    }
}
