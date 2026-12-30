package com.vaultguard.app.core.file

import com.vaultguard.app.core.crypto.AesGcmCipher
import com.vaultguard.app.core.crypto.CryptoConstants
import com.vaultguard.app.core.crypto.SealedBlob
import com.vaultguard.app.core.crypto.VaultFile
import com.vaultguard.app.core.model.FileFulltextIndex
import com.vaultguard.app.core.model.FileIndex
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * 文件元数据清单与全文倒排索引的密文信封（纯 Kotlin，可在 JVM 单测中验证）：
 * - 清单 vault/files/files-index.enc.json 使用 AAD_FILE_INDEX；
 * - 全文索引 vault/index/files-fulltext.enc.json 使用 AAD_FILE_FULLTEXT；
 * - 两种密文不能互换，密钥不对或密文被篡改时统一返回 null。
 */
object FileCipher {
    fun sealIndex(vmk: ByteArray, index: FileIndex): String {
        val plain = VaultFile.JsonCodec.encodeToString(index).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_FILE_INDEX.toByteArray(Charsets.UTF_8))
        return VaultFile.JsonCodec.encodeToString(blob)
    }

    fun openIndex(vmk: ByteArray, text: String): FileIndex? = runCatching {
        val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(text)
        val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_FILE_INDEX.toByteArray(Charsets.UTF_8))
        VaultFile.JsonCodec.decodeFromString<FileIndex>(plain.decodeToString())
    }.getOrNull()

    fun sealFulltext(vmk: ByteArray, index: FileFulltextIndex): String {
        val plain = VaultFile.JsonCodec.encodeToString(index).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_FILE_FULLTEXT.toByteArray(Charsets.UTF_8))
        return VaultFile.JsonCodec.encodeToString(blob)
    }

    fun openFulltext(vmk: ByteArray, text: String): FileFulltextIndex? = runCatching {
        val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(text)
        val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_FILE_FULLTEXT.toByteArray(Charsets.UTF_8))
        VaultFile.JsonCodec.decodeFromString<FileFulltextIndex>(plain.decodeToString())
    }.getOrNull()
}
