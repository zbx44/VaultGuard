package com.vaultguard.app.core.crypto

import com.vaultguard.app.core.model.SealedMediaArchive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 磁盘上的密文封装格式：除格式版本与随机 ID 外，不包含任何明文信息 */
@Serializable
data class KdfParams(
    val algorithm: String = "PBKDF2WithHmacSHA256",
    val iterations: Int = CryptoConstants.KDF_ITERATIONS,
    val salt: String
)

@Serializable
data class SealedBlob(
    val iv: String,
    val ciphertext: String
)

@Serializable
data class SealedItem(
    val id: String,
    val blob: SealedBlob
)

@Serializable
data class VaultFile(
    val format: String = CryptoConstants.VAULT_FORMAT,
    val version: Int = CryptoConstants.VAULT_VERSION,
    val kdf: KdfParams,
    val wrappedMasterKey: SealedBlob,
    val biometricWrappedMasterKey: SealedBlob? = null,
    /** 指纹包装模式："auth_bound"（严格，CryptoObject 绑定）或 "compat"（兼容）；null 视为严格模式 */
    val biometricMode: String? = null,
    val items: List<SealedItem> = emptyList(),
    /** VMK 加密后的图片索引；为 null 表示尚未使用过加密图片功能 */
    val sealedMediaIndex: SealedBlob? = null,
    /** 仅导出备份时携带的图片密文附件，本地主文件始终为 null */
    val mediaArchives: List<SealedMediaArchive>? = null,
    val failedAttempts: Int = 0,
    val lockedUntil: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
) {
    init {
        require(format == CryptoConstants.VAULT_FORMAT) { "Unsupported vault format: $format" }
        require(version == CryptoConstants.VAULT_VERSION) { "Unsupported vault version: $version" }
    }

    companion object {
        val JsonCodec: Json = Json {
            prettyPrint = false
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun fromJson(raw: String): VaultFile = JsonCodec.decodeFromString<VaultFile>(raw)
        fun toJson(file: VaultFile): String = JsonCodec.encodeToString(file)
    }
}
