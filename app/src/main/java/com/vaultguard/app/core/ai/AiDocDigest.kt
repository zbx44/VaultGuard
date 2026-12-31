package com.vaultguard.app.core.ai

import java.util.Locale

/**
 * 笔记 / 可读文件的 AI 摘要与自动标签（v1.16，纯 Kotlin，无 Android 依赖，可在 JVM 单测中验证）：
 * - 只把截断后的正文片段（[MAX_INPUT_CHARS]）交给本地模型，提示词固定要求两行输出（摘要 / 标签）；
 * - 0.8B 本地模型输出不稳定：[parse] 宽松识别中英文冒号、编号、加粗与多余解释，
 *   找不到「摘要」行时退化为第一句有内容的文本，标签缺失时从 `#标签` 里提取；
 * - [cleanSummary] / [cleanTags] 统一长度、去重与字符清洗；仓储落盘前会再次调用，避免脏数据写进加密索引。
 */
object AiDocDigest {
    /** 送给模型的正文上限（字）；0.8B 上下文有限，长文只取开头片段 */
    const val MAX_INPUT_CHARS = 600
    const val MAX_TITLE_CHARS = 60
    /** 摘要上限（字），与提示词「不超过60字」相比留出冗余，避免把合格输出截断 */
    const val MAX_SUMMARY = 120
    const val MAX_TAGS = 5
    const val MAX_TAG = 12

    enum class DocKind(val label: String) {
        NOTE("笔记"),
        FILE("文件")
    }

    /** 一次摘要与自动标签的结果；两者都为空时视为模型没有给出有效结果 */
    data class Digest(val summary: String = "", val tags: List<String> = emptyList()) {
        val isEmpty: Boolean get() = summary.isEmpty() && tags.isEmpty()
    }

    private val WHITESPACE = Regex("[\\s\\u3000]+")
    private val SPECIAL_TOKEN = Regex("<\\|[^|>]*\\|>")
    private val BULLET_PREFIX = Regex("^([-*•·]|\\d{1,2}[.、)）])\\s*")
    private val HEADING_PREFIX = Regex("^#{1,6}\\s+")
    private val HASH_TAG = Regex("#([^\\s#，,、;；]+)")
    private val TAG_SPLIT = Regex("[，,、;；\\s]+")
    private val TAG_TRIM = charArrayOf('#', '*', '。', '.', '·', '-', ':', '：', '“', '”', '"', '\'')
    private val SUMMARY_TRIM = charArrayOf('"', '“', '”', '「', '」', '\'', '*', ' ')

    private val SUMMARY_KEYS = listOf("摘要", "总结", "概括", "简介", "概述", "要点", "summary")
    private val TAGS_KEYS = listOf("标签", "关键词", "关键字", "tags", "tag", "keywords")
    private val ECHO_LABELS = setOf("输出", "答案", "结果", "回答", "output", "answer")

    /**
     * 摘要 + 标签提示词：先给规则再给截断后的正文，末尾留「输出：」引导模型直接按两行作答。
     * 标题为空时不输出标题行；正文压缩空白后截断到 [MAX_INPUT_CHARS]。
     */
    fun buildPrompt(kind: DocKind, title: String, content: String): String {
        val cleanTitle = title.replace(WHITESPACE, " ").trim().take(MAX_TITLE_CHARS)
        val cleanContent = content.replace(WHITESPACE, " ").trim().take(MAX_INPUT_CHARS)
        return buildString {
            append("你是本地保险箱「私语」的文档助手。请为下面的").append(kind.label)
                .append("生成中文摘要和自动标签，严格按以下两行输出，不要输出其他内容：\n")
            append("摘要：一两句话概括主要内容，不超过60字\n")
            append("标签：3到5个关键词，用中文逗号分隔\n\n")
            if (cleanTitle.isNotEmpty()) append("标题：").append(cleanTitle).append('\n')
            append(kind.label).append("内容：\n").append(cleanContent).append("\n\n输出：")
        }
    }

    /** 宽松解析模型输出；摘要与标签都解析不到时返回空 [Digest]（调用方据此提示重试） */
    fun parse(raw: String): Digest {
        val text = SPECIAL_TOKEN.replace(raw, "").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return Digest()
        var summary = ""
        val tagParts = ArrayList<String>()
        for (rawLine in text.lines()) {
            val line = cleanLine(rawLine)
            if (line.isEmpty()) continue
            val lower = line.lowercase(Locale.ROOT)
            val summaryValue = valueAfterKey(line, lower, SUMMARY_KEYS)
            val tagsValue = if (summaryValue == null) valueAfterKey(line, lower, TAGS_KEYS) else null
            when {
                summaryValue != null -> if (summary.isEmpty()) summary = cleanSummary(summaryValue)
                tagsValue != null -> if (tagParts.isEmpty()) tagParts.addAll(splitTags(tagsValue))
                summary.isEmpty() && !line.startsWith("#") && !isEchoLabel(line) ->
                    summary = cleanSummary(stripHashTags(line))
            }
        }
        var tags = cleanTags(tagParts)
        if (tags.isEmpty()) {
            tags = cleanTags(HASH_TAG.findAll(text).map { it.groupValues[1] }.toList())
        }
        return Digest(summary = summary, tags = tags)
    }

    /** 摘要清洗：去特殊 token、压空白、去首尾引号与星号，超长截断并加省略号 */
    fun cleanSummary(raw: String): String {
        var text = SPECIAL_TOKEN.replace(raw, " ")
            .replace(WHITESPACE, " ")
            .trim()
            .trim(*SUMMARY_TRIM)
            .trim()
        if (text.length > MAX_SUMMARY) {
            text = text.take(MAX_SUMMARY - 1).trimEnd() + "…"
        }
        return text
    }

    /** 标签清洗：去空白与标点、截断到 [MAX_TAG]、忽略大小写去重、最多 [MAX_TAGS] 个 */
    fun cleanTags(tags: List<String>): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in tags) {
            val cleaned = raw.replace(WHITESPACE, " ").trim().trim(*TAG_TRIM).trim()
            if (cleaned.isEmpty()) continue
            if (cleaned.none { it.isLetterOrDigit() }) continue
            val tag = cleaned.take(MAX_TAG)
            if (!seen.add(tag.lowercase(Locale.ROOT))) continue
            out.add(tag)
            if (out.size >= MAX_TAGS) break
        }
        return out
    }

    private fun cleanLine(rawLine: String): String {
        var line = rawLine.trim().replace(BULLET_PREFIX, "").trim()
        line = line.replace(HEADING_PREFIX, "").trim()
        line = line.trim('*').trim()
        return line
    }

    /** 行首匹配任一字段名时，返回去掉字段名与冒号后的内容；不匹配返回 null */
    private fun valueAfterKey(line: String, lower: String, keys: List<String>): String? {
        for (key in keys) {
            if (lower.startsWith(key)) {
                val rest = line.substring(key.length).trimStart(' ', ':', '：', '-', '—', '*', ' ', '。', '．')
                return rest.trim()
            }
        }
        return null
    }

    private fun splitTags(raw: String): List<String> =
        raw.split(TAG_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }

    /** 模型把提示词末尾的「输出：」也回显出来时，不把它当成摘要 */
    private fun isEchoLabel(line: String): Boolean =
        line.trimEnd(':', '：', ' ', '.', '。').lowercase(Locale.ROOT) in ECHO_LABELS

    private fun stripHashTags(line: String): String =
        HASH_TAG.replace(line, " ").replace(WHITESPACE, " ").trim()
}
