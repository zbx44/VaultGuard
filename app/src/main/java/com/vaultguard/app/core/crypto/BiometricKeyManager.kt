package com.vaultguard.app.core.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** 指纹包装 VMK 的两种模式 */
enum class BiometricWrapMode(val storageValue: String) {
    /**
     * 严格模式：Keystore 密钥要求每次使用都必须经过生物识别授权，
     * 通过 BiometricPrompt.CryptoObject 绑定认证。安全性最高。
     */
    AUTH_BOUND("auth_bound"),

    /**
     * 兼容模式：部分华为/鸿蒙机型在 CryptoObject 认证成功后仍拒绝使用密钥
     * （doFinal 抛 Key user not authenticated）。此模式下指纹作为应用层验证，
     * VMK 副本仍由不可导出、TEE 保护的 Keystore 硬件密钥加密保存，主密码仍是根信任。
     */
    COMPAT("compat");

    companion object {
        fun fromStorage(value: String?): BiometricWrapMode =
            if (value == COMPAT.storageValue) COMPAT else AUTH_BOUND
    }
}

/** 开启指纹时的加密上下文：预先初始化好的加密 Cipher 以及它生成的 IV */
class BiometricEncryptSetup(
    val mode: BiometricWrapMode,
    val cipher: Cipher,
    val iv: ByteArray
)

/**
 * Android Keystore 密钥管理，仅用于「包装 VMK 的副本」，不存储主密码。
 *
 * - 不绑定任何单一指纹 ID，手机中已录入的任意一枚指纹都可以通过 BiometricPrompt；
 * - 每次开启都会重建密钥，自愈此前失败留下的不匹配密钥；
 * - 删除/新增指纹后严格模式密钥失效，需用主密码重新开启（或降级兼容模式）。
 */
class BiometricKeyManager(context: Context) {
    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    companion object {
        const val KEY_ALIAS = "vaultguard_biometric_wrap_v1"
        private const val AAD = "vaultguard:keystore-biometric:v1"
        private val AAD_BYTES = AAD.toByteArray(Charsets.UTF_8)
    }

    fun hasKey(): Boolean = keyStore.containsAlias(KEY_ALIAS)

    /**
     * 重建包装密钥并预先初始化加密 Cipher。
     * IV 在 init 之后立刻取出，避免依赖认证回调后的 Cipher 状态。
     */
    fun prepareEnable(strong: Boolean, mode: BiometricWrapMode): BiometricEncryptSetup {
        val key = when (mode) {
            BiometricWrapMode.AUTH_BOUND -> createAuthBoundKey(strong)
            BiometricWrapMode.COMPAT -> createCompatKey()
        }
        val cipher = AesGcmCipher.initEncryptCipher(key, AAD_BYTES)
        val iv = cipher.iv ?: error("无法获取加密 IV")
        return BiometricEncryptSetup(mode, cipher, iv)
    }

    private fun createAuthBoundKey(strong: Boolean): SecretKey {
        deleteKey()
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && strong) {
                    // 0 秒有效期 = 每次使用都必须重新做强生物识别认证
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                } else {
                    // -1 秒 = 每次使用都要认证（兼容旧系统与多指纹机型）
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(-1)
                }
                // 新增或删除指纹时使密钥永久失效，防止他人在录入自己的指纹后解锁
                setInvalidatedByBiometricEnrollment(true)
            }
            .build()
        return generate(spec)
    }

    private fun createCompatKey(): SecretKey {
        deleteKey()
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        return generate(spec)
    }

    private fun generate(spec: KeyGenParameterSpec): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(spec)
        return generator.generateKey()
    }

    /** 严格模式：初始化等待 BiometricPrompt 授权的解密 Cipher */
    fun prepareDecryptCipher(iv: ByteArray): Cipher {
        val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: error("指纹密钥不存在，请使用主密码解锁后重新开启指纹")
        return AesGcmCipher.initDecryptCipher(key, iv, AAD_BYTES)
    }

    /** 兼容模式：无需 CryptoObject，直接由硬件密钥解密 VMK 副本 */
    fun decryptCompat(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: error("指纹密钥不存在，请使用主密码解锁后重新开启指纹")
        return AesGcmCipher.decryptRaw(key, iv, ciphertext, AAD_BYTES)
    }

    fun deleteKey() {
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    /** 是否位于 TEE / StrongBox 硬件安全区（仅供设置页展示） */
    fun isHardwareBacked(): Boolean = try {
        val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return false
        val factory = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
        val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            info.getSecurityLevel() == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                info.getSecurityLevel() == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            @Suppress("DEPRECATION")
            info.isInsideSecureHardware
        }
    } catch (_: Exception) {
        false
    }
}
