package com.vaultguard.app.core.ai

/** 本地模型对一张图片的结构化分析结果（全部写入加密媒体索引，不出设备） */
data class AiAnalysis(
    val caption: String,
    val tags: List<String>,
    val category: String
)

/**
 * 把本地小模型输出的中文「描述/标签/类别」三段文本解析成结构化结果。
 * 0.8B 模型输出不稳定：可能带特殊 token、编号、中英文冒号或多余解释，
 * 因此解析尽量宽松，解析不到结构化字段时退化为「整段/首行作为描述」。
 */
object AiResultParser {

    private val SPECIAL_TOKEN = Regex("<\\|[^|>]*\\|>")
    private val BULLET_PREFIX = Regex("^([-*•·]|\\d{1,2}[.、)）])\\s*")

    fun parse(raw: String): AiAnalysis {
        val text = SPECIAL_TOKEN.replace(raw, "").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return AiAnalysis("", emptyList(), "")

        var caption = ""
        var tags = emptyList<String>()
        var category = ""

        for (rawLine in text.lines()) {
            val line = rawLine.trim().replace(BULLET_PREFIX, "").trim()
            if (line.isEmpty()) continue
            val lower = line.lowercase()
            when {
                lower.startsWith("描述") || lower.startsWith("内容") || lower.startsWith("caption") ->
                    fieldValue(line)?.let { if (it.isNotBlank()) caption = it }
                lower.startsWith("标签") || lower.startsWith("关键词") || lower.startsWith("tags") ->
                    fieldValue(line)?.let { tags = splitTags(it) }
                lower.startsWith("类别") || lower.startsWith("分类") || lower.startsWith("category") ->
                    fieldValue(line)?.let { category = it.take(20) }
            }
        }

        if (caption.isBlank()) {
            caption = text.lines().map { it.trim().replace(BULLET_PREFIX, "").trim() }
                .firstOrNull { it.isNotBlank() }.orEmpty()
        }
        if (caption.length > 160) caption = caption.take(160)
        // 去掉模型爱加的前后缀引号
        caption = caption.trim().trim('"', '“', '”', '「', '」', '\'', '。', ' ')
        return AiAnalysis(caption = caption, tags = tags, category = category.trim())
    }

    /** 取第一个冒号（中英文）之后的内容；没有冒号返回 null */
    private fun fieldValue(line: String): String? {
        val idxCn = line.indexOf('：')
        val idxEn = line.indexOf(':')
        val idx = when {
            idxCn >= 0 && idxEn >= 0 -> minOf(idxCn, idxEn)
            idxCn >= 0 -> idxCn
            idxEn >= 0 -> idxEn
            else -> -1
        }
        if (idx < 0) return null
        return line.substring(idx + 1).trim()
    }

    private fun splitTags(raw: String): List<String> =
        raw.split(Regex("[，,、;；\\s]+"))
            .map { it.trim().trim('#', '。', '.') }
            .filter { it.isNotBlank() }
            .map { it.take(20) }
            .distinct()
            .take(8)
}
