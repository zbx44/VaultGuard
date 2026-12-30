package com.vaultguard.app.core.note

import com.vaultguard.app.core.crypto.AesGcmCipher
import com.vaultguard.app.core.crypto.CryptoConstants
import com.vaultguard.app.core.crypto.SealedBlob
import com.vaultguard.app.core.crypto.VaultFile
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.NoteFulltextIndex
import com.vaultguard.app.core.model.NoteIndex
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * 笔记域密文信封（纯 Kotlin，可在 JVM 单测中验证）：
 * 明文 JSON → AES-256-GCM（VMK）→ SealedBlob JSON 文本。
 * - 每条笔记的 AAD 绑定 noteId（vault/notes/<id>.enc.json），防止密文被挪到其他笔记；
 * - 元数据索引与全文倒排索引各有独立用途 AAD（vault/notes/notes-index.enc.json、vault/index/notes-fulltext.enc.json）；
 * - 密钥不匹配、AAD 不匹配或密文被篡改时解密/校验失败，统一返回 null。
 */
object NoteCipher {
    fun sealNote(vmk: ByteArray, note: Note): String {
        val plain = VaultFile.JsonCodec.encodeToString(note).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.noteDocAad(note.id))
        return VaultFile.JsonCodec.encodeToString(blob)
    }

    fun openNote(vmk: ByteArray, id: String, text: String): Note? = runCatching {
        val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(text)
        val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.noteDocAad(id))
        val note = VaultFile.JsonCodec.decodeFromString<Note>(plain.decodeToString())
        note.takeIf { it.id == id }
    }.getOrNull()

    fun sealIndex(vmk: ByteArray, index: NoteIndex): String {
        val plain = VaultFile.JsonCodec.encodeToString(index).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_NOTE_INDEX.toByteArray(Charsets.UTF_8))
        return VaultFile.JsonCodec.encodeToString(blob)
    }

    fun openIndex(vmk: ByteArray, text: String): NoteIndex? = runCatching {
        val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(text)
        val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_NOTE_INDEX.toByteArray(Charsets.UTF_8))
        VaultFile.JsonCodec.decodeFromString<NoteIndex>(plain.decodeToString())
    }.getOrNull()

    fun sealFulltext(vmk: ByteArray, index: NoteFulltextIndex): String {
        val plain = VaultFile.JsonCodec.encodeToString(index).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(vmk, plain, CryptoConstants.AAD_NOTE_FULLTEXT.toByteArray(Charsets.UTF_8))
        return VaultFile.JsonCodec.encodeToString(blob)
    }

    fun openFulltext(vmk: ByteArray, text: String): NoteFulltextIndex? = runCatching {
        val blob = VaultFile.JsonCodec.decodeFromString<SealedBlob>(text)
        val plain = AesGcmCipher.decrypt(vmk, blob, CryptoConstants.AAD_NOTE_FULLTEXT.toByteArray(Charsets.UTF_8))
        VaultFile.JsonCodec.decodeFromString<NoteFulltextIndex>(plain.decodeToString())
    }.getOrNull()
}
