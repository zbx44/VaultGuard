package com.vaultguard.app.core.ai.video

import com.vaultguard.app.core.crypto.AesGcmCipher
import com.vaultguard.app.core.crypto.CryptoConstants
import com.vaultguard.app.core.crypto.SealedBlob
import com.vaultguard.app.core.crypto.VaultFile
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * 视频片段索引的加密信封（纯 Kotlin，可在 JVM 单测中验证）：
 * 明文索引 JSON → AES-256-GCM（VMK，AAD 绑定 videoId）→ SealedBlob JSON 文本。
 * 磁盘文件只保存密文；videoId 不匹配或密文被篡改时解密/校验失败返回 null。
 */
object VideoIndexCipher {
    fun seal(vmk: ByteArray, index: VideoSegmentIndex): String {
        val plain = VaultFile.JsonCodec.encodeToString(index).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.videoIndexAad(index.videoId))
        return VaultFile.JsonCodec.encodeToString(blob)
    }

    fun open(vmk: ByteArray, videoId: String, text: String): VideoSegmentIndex? = runCatching {
        val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(text)
        val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.videoIndexAad(videoId))
        val index = VaultFile.JsonCodec.decodeFromString<VideoSegmentIndex>(plain.decodeToString())
        index.takeIf { it.videoId == videoId }
    }.getOrNull()
}
