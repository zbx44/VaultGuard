package com.vaultguard.app.core.crypto

import java.security.Key
import java.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** AES-256-GCM 认证加密：同时提供机密性、完整性与防篡改 */
object AesGcmCipher {
    private val secureRandom = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray): SealedBlob {
        require(key.size == CryptoConstants.MASTER_KEY_BYTES) { "Invalid AES-256 key length" }
        val iv = randomBytes(CryptoConstants.IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return SealedBlob(iv.toBase64(), cipher.doFinal(plaintext).toBase64())
    }

    /** 解密失败（密码错/密文被改/AAD 不匹配）会抛 AEADBadTagException */
    fun decrypt(key: ByteArray, blob: SealedBlob, aad: ByteArray): ByteArray {
        require(key.size == CryptoConstants.MASTER_KEY_BYTES) { "Invalid AES-256 key length" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, blob.iv.fromBase64())
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(blob.ciphertext.fromBase64())
    }

    /** 初始化一个等待 BiometricPrompt 授权的 Cipher（可传入 Android Keystore 密钥） */
    fun initDecryptCipher(key: Key, iv: ByteArray, aad: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return cipher
    }

    fun initEncryptCipher(key: Key, aad: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad)
        return cipher
    }

    fun finishDecrypt(cipher: Cipher, blob: SealedBlob): ByteArray =
        cipher.doFinal(blob.ciphertext.fromBase64())

    /**
     * 完成加密。IV 由调用方在 init 时捕获传入，不再依赖认证回调后的 cipher.iv
     * （部分华为/鸿蒙系统在 BiometricPrompt 返回的 Cipher 上取不到 IV）。
     */
    fun finishEncrypt(cipher: Cipher, plaintext: ByteArray, iv: ByteArray): SealedBlob {
        val ciphertext = cipher.doFinal(plaintext)
        return SealedBlob(iv.toBase64(), ciphertext.toBase64())
    }

    /** 使用指定密钥与 IV 直接解密（兼容模式下由 Keystore 密钥直接解开 VMK 副本） */
    fun decryptRaw(key: Key, iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

}

fun ByteArray.toBase64(): String = Base64.getEncoder().encodeToString(this)

fun String.fromBase64(): ByteArray = Base64.getDecoder().decode(this)

/** 覆盖清零字节数组，减少密钥在内存中的残留时间 */
fun ByteArray.wipe() {
    for (i in indices) this[i] = 0
}
