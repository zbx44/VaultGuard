package com.vaultguard.app.core.crypto

import com.vaultguard.app.core.model.MediaIndex
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 加密图片数据与图片索引的加解密。
 * 每张图片使用 VMK + 独立随机 IV + AAD(绑定图片 ID) 做 AES-256-GCM 认证加密，
 * 密文二进制布局：[12 字节 IV][密文 + 16 字节 GCM 认证标签]。
 */
object MediaCrypto {
    fun seal(vmk: ByteArray, id: String, plaintext: ByteArray): ByteArray =
        sealWithAad(vmk, CryptoConstants.mediaAad(id), plaintext)

    fun open(vmk: ByteArray, id: String, sealed: ByteArray): ByteArray =
        openWithAad(vmk, CryptoConstants.mediaAad(id), sealed)

    /** 条目图片备注：AAD 绑定条目 ID 与图片 ID */
    fun sealNote(vmk: ByteArray, itemId: String, imageId: String, plaintext: ByteArray): ByteArray =
        sealWithAad(vmk, CryptoConstants.noteAad(itemId, imageId), plaintext)

    fun openNote(vmk: ByteArray, itemId: String, imageId: String, sealed: ByteArray): ByteArray =
        openWithAad(vmk, CryptoConstants.noteAad(itemId, imageId), sealed)

    private fun sealWithAad(vmk: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        require(vmk.size == CryptoConstants.MASTER_KEY_BYTES) { "Invalid AES-256 key length" }
        val iv = AesGcmCipher.randomBytes(CryptoConstants.IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(vmk, "AES"),
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return iv + cipher.doFinal(plaintext)
    }

    private fun openWithAad(vmk: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray {
        require(vmk.size == CryptoConstants.MASTER_KEY_BYTES) { "Invalid AES-256 key length" }
        require(sealed.size > CryptoConstants.IV_BYTES + 16) { "Invalid encrypted media payload" }
        val iv = sealed.copyOfRange(0, CryptoConstants.IV_BYTES)
        val body = sealed.copyOfRange(CryptoConstants.IV_BYTES, sealed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(vmk, "AES"),
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(body)
    }

    /** 视频缩略图使用独立的 AAD 命名空间（"thumb:<id>"），避免与主文件密文互换 */
    fun thumbAadId(id: String): String = "thumb:$id"

    fun sealThumb(vmk: ByteArray, id: String, plaintext: ByteArray): ByteArray =
        seal(vmk, thumbAadId(id), plaintext)

    fun openThumb(vmk: ByteArray, id: String, sealed: ByteArray): ByteArray =
        open(vmk, thumbAadId(id), sealed)

    fun sealIndex(vmk: ByteArray, index: MediaIndex): SealedBlob {
        val plain = VaultFile.JsonCodec.encodeToString(index).toByteArray(Charsets.UTF_8)
        return try {
            AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_MEDIA_INDEX.toByteArray(Charsets.UTF_8))
        } finally {
            plain.wipe()
        }
    }

    fun openIndex(vmk: ByteArray, blob: SealedBlob): MediaIndex {
        val plain = AesGcmCipher.decrypt(
            vmk, blob, CryptoConstants.AAD_MEDIA_INDEX.toByteArray(Charsets.UTF_8)
        )
        return try {
            VaultFile.JsonCodec.decodeFromString<MediaIndex>(plain.decodeToString())
        } finally {
            plain.wipe()
        }
    }
}
