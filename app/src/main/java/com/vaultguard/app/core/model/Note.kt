package com.vaultguard.app.core.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * 加密笔记（v1.11 笔记域，独立密文文件 vault/notes/<id>.enc.json）：
 * 整个对象序列化后用 VMK + AAD（绑定 noteId）做 AES-256-GCM，磁盘上看不到标题与正文。
 */
@Serializable
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val content: String = "",
    val tags: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** 非 0 表示已移入回收站（可恢复）；不参与列表、搜索与 AI 检索 */
    val deletedAt: Long = 0L
) {
    val isTrashed: Boolean get() = deletedAt > 0L
    val charCount: Int get() = content.length

    fun toMeta(): NoteMeta = NoteMeta(
        id = id,
        title = title,
        tags = tags,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        charCount = content.length,
        preview = preview()
    )

    /** 列表 / 卡片展示用的正文摘要：压缩空白后取前 80 字 */
    fun preview(maxChars: Int = PREVIEW_CHARS): String {
        val clean = content.replace(WHITESPACE, " ").trim()
        return if (clean.length <= maxChars) clean else clean.take(maxChars) + "…"
    }

    companion object {
        const val PREVIEW_CHARS = 80
        private val WHITESPACE = Regex("\\s+")
    }
}

/**
 * 笔记元数据（存于加密的 vault/notes/notes-index.enc.json，供列表、回收站与确认卡目标展示；
 * 索引缺失或损坏时可从 vault/notes/ 下的逐条密文重建）。
 */
@Serializable
data class NoteMeta(
    val id: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deletedAt: Long = 0L,
    val charCount: Int = 0,
    val preview: String = ""
) {
    val isTrashed: Boolean get() = deletedAt > 0L
}

/** 笔记元数据索引（整体加密） */
@Serializable
data class NoteIndex(val notes: List<NoteMeta> = emptyList())

/**
 * 加密全文倒排索引（vault/index/notes-fulltext.enc.json，可随时由笔记密文重建）：
 * postings 为 词元 → 笔记 ID 列表；tokensByNote 记录每条笔记的词元，用于增量更新 / 删除。
 */
@Serializable
data class NoteFulltextIndex(
    val version: Int = NOTE_FULLTEXT_VERSION,
    val updatedAt: Long = 0L,
    val postings: Map<String, List<String>> = emptyMap(),
    val tokensByNote: Map<String, List<String>> = emptyMap()
) {
    companion object {
        const val NOTE_FULLTEXT_VERSION = 1
    }
}
