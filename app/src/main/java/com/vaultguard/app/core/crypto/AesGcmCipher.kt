package com.vaultguard.app.core.crypto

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
}

fun ByteArray.toBase64(): String = Base64.getEncoder().encodeToString(this)

fun String.fromBase64(): ByteArray = Base64.getDecoder().decode(this)

/** 覆盖清零字节数组，减少密钥在内存中的残留时间 */
fun ByteArray.wipe() {
    for (i in indices) this[i] = 0
}
