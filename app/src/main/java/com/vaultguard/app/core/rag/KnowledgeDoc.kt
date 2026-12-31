package com.vaultguard.app.core.rag

import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.model.FieldKind
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.VaultItem

/** 本地 RAG 语料类型（用于检索排序、来源卡片与回答提示词中的标签） */
enum class KnowledgeKind(val label: String) {
    NOTE("笔记"),
    FILE("文件"),
    ACCOUNT("账号"),
    MEDIA("媒体")
}

/**
 * 一条可检索的资料片段（纯数据，不含任何路径 / 密钥 / 敏感字段）：
 * - [id] 是语料内唯一键（同一篇长笔记会拆成多块 `note:<id>:<chunkIndex>`）；
 * - [refId] 指向原对象（笔记 / 文件 / 账号条目 / 媒体条目 ID），用于来源卡片跳转与去重；
 * - [text] 是真正参与检索与提供给本地模型回答的文本。
 */
data class KnowledgeDoc(
    val id: String,
    val kind: KnowledgeKind,
    val refId: String,
    val title: String,
    val text: String,
    val tags: List<String> = emptyList(),
    val updatedAt: Long = 0L,
    /** 文件所在虚拟文件夹（其他类型为空串） */
    val folder: String = "",
    val chunkIndex: Int = 0
)

/**
 * 本地 RAG 语料构建（纯 Kotlin，无 Android 依赖）：
 * - 笔记：标题 + 标签 + 正文按约 240 字一块切分（块间重叠 40 字，每篇最多 8 块，超出部分不索引）；
 *   生成过 AI 摘要 / 自动标签（v1.16）时，摘要加在正文最前、自动标签并入 tags；
 * - 文件：文件名 + 虚拟文件夹 + 类型标签 + AI 摘要与自动标签（v1.16，若有）；若已解密提取到正文
 *   （txt / md / html / docx / xlsx / pptx，v1.15 起），则按与笔记相同的口径切块
 *   （每篇最多 [MAX_CHUNKS_PER_FILE] 块、最多 [MAX_FILE_CHARS] 字）后入语料，文件名保留在 title 中参与标题加权；
 *   二进制 / 无法提取的文件只保留元数据；
 * - 账号：只取标题、类型、标签与**非敏感字段**（用户名 / 网址 / 备注 / 银行 / 持卡人 / 姓名 /
 *   归属 / 动态口令发行方与账户 / 非 SECRET 自定义字段 / 卡号后四位）；
 *   **密码、完整卡号、证件号、动态口令密钥、SECRET 自定义字段一律不进入语料**；安全笔记不入语料；
 * - 媒体：名称 + 相册 + AI 描述 / 类别 / 标签 + 视频片段文本（每 60 秒一帧的 desc 与 tags）；
 * - 回收站里的笔记 / 文件 / 媒体一律不入语料。
 */
object KnowledgeCorpus {
    const val CHUNK_CHARS = 240
    const val CHUNK_OVERLAP = 40
    const val MAX_CHUNKS_PER_NOTE = 8
    const val MAX_NOTE_CHARS = 2_000
    const val MAX_FILE_CHARS = 4_000
    const val MAX_CHUNKS_PER_FILE = 16
    const val MAX_ACCOUNT_NOTE = 400
    const val MAX_MEDIA_TEXT = 1_200
    const val MAX_SEGMENTS = 20
    const val UNTITLED_MEDIA = "未命名媒体"
    /** AI 摘要进入语料时的长度上限（仓储保存时已截断，这里再兜底） */
    const val MAX_AI_SUMMARY = 120

    /**
     * @param fileTexts 文件 ID → 已提取的纯文本正文（来自仓储的 FilePreview 提取；没有正文的文件传空或省略）
     */
    fun build(
        items: List<VaultItem>,
        notes: List<Note>,
        files: List<FileMeta>,
        media: List<MediaEntry>,
        videoIndexes: Map<String, VideoSegmentIndex> = emptyMap(),
        fileTexts: Map<String, String> = emptyMap()
    ): List<KnowledgeDoc> {
        val out = ArrayList<KnowledgeDoc>()
        for (note in notes) {
            if (note.isTrashed) continue
            out.addAll(noteDocs(note))
        }
        for (file in files) {
            if (file.isTrashed) continue
            out.addAll(fileDocs(file, fileTexts[file.id].orEmpty()))
        }
        for (item in items) {
            accountDoc(item)?.let { out.add(it) }
        }
        for (entry in media) {
            if (entry.isTrashed || entry.isNoteImage) continue
            mediaDoc(entry, if (entry.isVideo) videoIndexes[entry.id] else null)?.let { out.add(it) }
        }
        return out
    }

    /** 笔记切块：超长笔记按窗口切分并在换行 / 句号 / 分号 / 逗号处尽量断开，块间保留重叠避免切断语义 */
    fun noteDocs(note: Note): List<KnowledgeDoc> {
        val title = note.title.ifBlank { "未命名笔记" }
        val summary = note.aiSummary.trim()
        val body = buildString {
            if (summary.isNotEmpty()) append("摘要：").append(summary.take(MAX_AI_SUMMARY)).append('\n')
            append(note.content.trim().take(MAX_NOTE_CHARS))
        }
        val chunks = chunkText(body)
        val tags = note.allTags
        return chunks.mapIndexed { index, chunk ->
            KnowledgeDoc(
                id = "note:${note.id}:$index",
                kind = KnowledgeKind.NOTE,
                refId = note.id,
                title = title,
                text = chunk,
                tags = tags,
                updatedAt = note.updatedAt,
                chunkIndex = index
            )
        }
    }

    internal fun chunkText(text: String, maxChunks: Int = MAX_CHUNKS_PER_NOTE): List<String> {
        if (text.isEmpty()) return listOf("")
        val chunks = ArrayList<String>()
        var start = 0
        while (start < text.length && chunks.size < maxChunks) {
            var end = minOf(start + CHUNK_CHARS, text.length)
            if (end < text.length) {
                val window = text.substring(start, end)
                val cut = maxOf(
                    window.lastIndexOf('\n'),
                    window.lastIndexOf('。'),
                    window.lastIndexOf('；'),
                    window.lastIndexOf('，')
                )
                if (cut >= CHUNK_CHARS * 3 / 5) end = start + cut + 1
            }
            val piece = text.substring(start, end).trim()
            if (piece.isNotEmpty()) chunks.add(piece)
            if (end >= text.length) break
            start = (end - CHUNK_OVERLAP).coerceAtLeast(start + 1)
        }
        return if (chunks.isEmpty()) listOf("") else chunks
    }

    /**
     * 文件的语料片段：
     * - 没有可读正文（二进制、旧版 Office、PDF、过大等）时退化为单条元数据文档（[fileDoc]）；
     * - 有正文时按正文切块（每块 id 为 `file:<id>:<块序号>`，title 保持文件名以便标题加权与来源展示）。
     */
    fun fileDocs(meta: FileMeta, content: String = ""): List<KnowledgeDoc> {
        val clean = content.trim().take(MAX_FILE_CHARS)
        if (clean.isEmpty()) return listOf(fileDoc(meta))
        val title = meta.name.ifBlank { FileSearch.UNTITLED }
        val summary = meta.aiSummary.trim()
        val body = buildString {
            if (summary.isNotEmpty()) append("摘要：").append(summary.take(MAX_AI_SUMMARY)).append('\n')
            append(clean)
        }
        val tags = meta.aiTags.filter { it.isNotBlank() }.distinct()
        return chunkText(body, MAX_CHUNKS_PER_FILE).mapIndexed { index, chunk ->
            KnowledgeDoc(
                id = "file:${meta.id}:$index",
                kind = KnowledgeKind.FILE,
                refId = meta.id,
                title = title,
                text = chunk,
                tags = tags,
                updatedAt = meta.updatedAt,
                folder = meta.folder,
                chunkIndex = index
            )
        }
    }

    /** 文件元数据文档（无正文可提取时使用）：只含类型标签、所在文件夹与可选的 AI 摘要 / 标签，不含任何路径 / 密文 */
    fun fileDoc(meta: FileMeta): KnowledgeDoc {
        val typeLabel = FileSearch.typeLabel(meta.name, meta.mime)
        val folder = FileSearch.folderLabel(meta.folder)
        val summary = meta.aiSummary.trim()
        val tags = meta.aiTags.filter { it.isNotBlank() }.distinct()
        val text = buildString {
            append("类型：").append(typeLabel).append("；所在文件夹：").append(folder)
            if (summary.isNotEmpty()) append("；摘要：").append(summary.take(MAX_AI_SUMMARY))
            if (tags.isNotEmpty()) append("；标签：").append(tags.joinToString("、"))
        }
        return KnowledgeDoc(
            id = "file:${meta.id}",
            kind = KnowledgeKind.FILE,
            refId = meta.id,
            title = meta.name.ifBlank { FileSearch.UNTITLED },
            text = text,
            tags = tags,
            folder = meta.folder,
            updatedAt = meta.updatedAt
        )
    }

    /** 账号条目：安全笔记返回 null；其余条目只拼非敏感字段，密码 / 卡号 / 证件号 / OTP 密钥绝不出现 */
    fun accountDoc(item: VaultItem): KnowledgeDoc? {
        if (item.type == ItemType.SECURE_NOTE) return null
        val title = accountTitle(item)
        val text = accountText(item)
        if (title.isEmpty() && text.isEmpty()) return null
        return KnowledgeDoc(
            id = "account:${item.id}",
            kind = KnowledgeKind.ACCOUNT,
            refId = item.id,
            title = title.ifEmpty { item.type.displayName },
            text = text,
            tags = item.tags,
            updatedAt = item.updatedAt
        )
    }

    fun accountTitle(item: VaultItem): String = item.title.trim().ifBlank {
        when (item.type) {
            ItemType.PASSWORD -> item.username.ifBlank { item.url.ifBlank { item.type.displayName } }
            ItemType.CARD -> item.bankName.ifBlank { item.type.displayName }
            ItemType.IDENTITY -> item.realName.ifBlank { item.type.displayName }
            ItemType.OTP -> item.otpIssuer.ifBlank { item.otpAccount.ifBlank { item.type.displayName } }
            else -> item.type.displayName
        }
    }

    /** 只包含可安全用于检索与回答的字段；值会做长度截断，避免单条超长备注撑大提示词 */
    fun accountText(item: VaultItem): String = buildList {
        add(item.type.displayName)
        if (item.username.isNotBlank()) add("用户名：${item.username.take(80)}")
        if (item.url.isNotBlank()) add("网址：${item.url.take(120)}")
        if (item.note.isNotBlank()) add("备注：${item.note.take(MAX_ACCOUNT_NOTE)}")
        if (item.bankName.isNotBlank()) add("开户行：${item.bankName.take(60)}")
        if (item.branchName.isNotBlank()) add("支行：${item.branchName.take(60)}")
        if (item.cardHolder.isNotBlank()) add("持卡人：${item.cardHolder.take(40)}")
        if (item.identityOwner.isNotBlank() && item.type == ItemType.IDENTITY) add("归属：${item.identityOwner.take(20)}")
        if (item.realName.isNotBlank()) add("姓名：${item.realName.take(40)}")
        if (item.otpIssuer.isNotBlank()) add("发行方：${item.otpIssuer.take(40)}")
        if (item.otpAccount.isNotBlank()) add("账户：${item.otpAccount.take(60)}")
        // 卡号只允许后四位参与检索（与 search_accounts 的非敏感字段规则一致）
        val tail = item.cardNumber.takeLast(4)
        if (item.cardNumber.isNotBlank() && tail.length == 4) add("卡号尾号：$tail")
        item.customFields.forEach { field ->
            if (field.kind != FieldKind.SECRET && field.value.isNotBlank()) {
                add("${field.label.ifBlank { "自定义" }}：${field.value.take(120)}")
            }
        }
    }.joinToString("；")

    /** 媒体条目：名称 / 相册 / AI 描述 / 标签 / 视频片段文本；回收站与备注图返回 null */
    fun mediaDoc(entry: MediaEntry, index: VideoSegmentIndex? = null): KnowledgeDoc? {
        if (entry.isTrashed || entry.isNoteImage) return null
        val isVideo = entry.isVideo
        val title = entry.name.trim().ifBlank {
            entry.aiCaption.trim().take(16).ifBlank { if (isVideo) "视频" else "照片" }
        }
        val text = mediaText(entry, index)
        val updatedAt = maxOf(entry.addedAt, entry.aiAnalyzedAt)
        return KnowledgeDoc(
            id = "media:${entry.id}",
            kind = KnowledgeKind.MEDIA,
            refId = entry.id,
            title = title,
            text = text,
            tags = (entry.tags + entry.aiTags).filter { it.isNotBlank() }.distinct(),
            updatedAt = updatedAt
        )
    }

    fun mediaText(entry: MediaEntry, index: VideoSegmentIndex? = null): String {
        val text = buildString {
            append(if (entry.isVideo) "视频" else "照片")
            if (entry.album.isNotBlank()) append("；相册：${entry.album.take(40)}")
            if (entry.aiCaption.isNotBlank()) append("；描述：${entry.aiCaption.take(120)}")
            if (entry.aiCategory.isNotBlank()) append("；类别：${entry.aiCategory.take(20)}")
            val tags = (entry.tags + entry.aiTags).filter { it.isNotBlank() }.distinct()
            if (tags.isNotEmpty()) append("；标签：${tags.joinToString("、")}")
            if (index != null && index.segments.isNotEmpty()) {
                val segments = index.segments
                    .filter { it.desc.isNotBlank() || it.tags.isNotEmpty() }
                    .take(MAX_SEGMENTS)
                    .joinToString("；") { seg ->
                        val stamp = clock(seg.tMs)
                        val desc = seg.desc.take(60)
                        val segTags = seg.tags.filter { it.isNotBlank() }.joinToString("、")
                        if (segTags.isEmpty()) "$stamp $desc" else "$stamp $desc（$segTags）"
                    }
                if (segments.isNotEmpty()) append("；片段：$segments")
            }
        }
        return if (text.length > MAX_MEDIA_TEXT) text.take(MAX_MEDIA_TEXT) else text
    }

    private fun clock(tMs: Long): String {
        val totalSeconds = (tMs.coerceAtLeast(0L) / 1000L).toInt()
        return "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }
}
