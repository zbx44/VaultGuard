package com.vaultguard.app.core.crypto

object CryptoConstants {
    /** PBKDF2-HMAC-SHA256 迭代次数；600k 次在Mate50上约 0.3~0.8 秒，兼顾安全与体验 */
    const val KDF_ITERATIONS = 600_000
    const val SALT_BYTES = 16
    const val MASTER_KEY_BYTES = 32
    const val IV_BYTES = 12
    const val GCM_TAG_BITS = 128

    const val VAULT_FORMAT = "vaultguard.encrypted.v1"
    const val VAULT_VERSION = 1

    /** 每个密文都绑定用途 AAD，防止密文被挪用到其他位置或跨条目重放 */
    const val AAD_MASTER_KEY = "vaultguard:master-key:v1"
    const val AAD_EXPORT = "vaultguard:export:v1"
    const val AAD_MEDIA_INDEX = "vaultguard:media-index:v1"
    /** 审计日志独立加密文件（vault/audit.enc.json），不改动保险箱主文件格式 */
    const val AAD_AUDIT = "vaultguard:audit:v1"
    /** 聊天记录独立加密文件（vault/chat.enc.json），只存对话文本 */
    const val AAD_CHAT = "vaultguard:chat:v1"
    /** 本地 AI 性能自检档案独立加密文件（vault/ai-profile.enc.json） */
    const val AAD_AI_PROFILE = "vaultguard:ai-profile:v1"
    /** 视频片段索引缓存（vault/index/video_segments/<videoId>.enc.json），AAD 绑定 videoId */
    const val AAD_VIDEO_INDEX = "vaultguard:video-index:v1"
    /** 笔记正文密文（vault/notes/<id>.enc.json），AAD 绑定 noteId */
    const val AAD_NOTE_DOC = "vaultguard:note-doc:v1"
    /** 笔记元数据索引（vault/notes/notes-index.enc.json） */
    const val AAD_NOTE_INDEX = "vaultguard:note-index:v1"
    /** 笔记全文倒排索引（vault/index/notes-fulltext.enc.json，可重建） */
    const val AAD_NOTE_FULLTEXT = "vaultguard:note-fulltext:v1"
    /** 文件元数据清单（vault/files/files-index.enc.json，文件名唯一来源） */
    const val AAD_FILE_INDEX = "vaultguard:file-index:v1"
    /** 文件全文倒排索引（vault/index/files-fulltext.enc.json，可重建） */
    const val AAD_FILE_FULLTEXT = "vaultguard:file-fulltext:v1"
    fun itemAad(id: String): ByteArray = "vaultguard:item:v1:$id".toByteArray(Charsets.UTF_8)
    fun mediaAad(id: String): ByteArray = "vaultguard:media:v1:$id".toByteArray(Charsets.UTF_8)
    fun videoIndexAad(videoId: String): ByteArray =
        "$AAD_VIDEO_INDEX:$videoId".toByteArray(Charsets.UTF_8)
    /** 笔记正文 AAD 绑定 noteId，防止密文被挪到其他笔记 */
    fun noteDocAad(noteId: String): ByteArray =
        "$AAD_NOTE_DOC:$noteId".toByteArray(Charsets.UTF_8)
    /** 条目图片备注：AAD 同时绑定条目 ID 与图片 ID，防止密文被挪到其他条目 */
    fun noteAad(itemId: String, imageId: String): ByteArray =
        "vaultguard:note:v1:$itemId:$imageId".toByteArray(Charsets.UTF_8)

    /** 连续失败后的退避阶梯（毫秒）：第 1 次不锁 → 30s → 1min → 2min，第 5 次清空数据（v1.18.0） */
    val LOCKOUT_STEPS_MS: LongArray = UnlockPolicy.LOCKOUT_STEPS_MS
    const val MAX_FAILED_ATTEMPTS: Int = UnlockPolicy.MAX_FAILED_ATTEMPTS
}
