package com.vaultguard.app.core.rag

import java.util.Locale

/** 本地 RAG 回答生成入口（测试用 fake 替换；返回 null 表示模型不可用或失败，由调用方降级为摘录） */
fun interface RagAnswerer {
    suspend fun answer(prompt: String): String?
}

/**
 * 本地 RAG 提示词与结果清理（纯 Kotlin，无 Android 依赖）：
 * - 回答提示词只含问题与检索到的片段（每条截断），限制总长度以适配 0.8B 模型的上下文预算；
 * - 提示词明确要求「只根据资料回答、资料没有就说没有、不要编造」；
 * - 模型不可用 / 输出为空时退化为摘录式回答（[fallbackAnswer]），保证检索结果仍可见；
 * - [cleanAnswer] 去掉模型常见的“回答：”前缀、代码块与换行噪声并限制长度。
 */
object RagPrompts {
    const val MAX_QUESTION = 120
    const val MAX_ANSWER = 200
    const val MAX_SOURCES = 5
    const val MAX_SOURCE_CHARS = 110
    const val MAX_PROMPT_CHARS = 1_400

    private const val HEADER =
        "你是本地保险箱「私语」的资料助手。只根据下面资料用中文回答，不超过60字；资料里没有就回答“资料里没有提到”。不要编造，不要输出资料编号。"

    private val ANSWER_PREFIXES = listOf("回答：", "回答:", "答：", "答:", "答案：", "答案:", "output:", "output：")
    private val QUOTES = charArrayOf('"', '“', '”', '\'', '`', ' ')
    private val WHITESPACE = Regex("\\s+")
    private val FENCE = Regex("```[a-zA-Z]*")

    fun buildAnswerPrompt(question: String, hits: List<RagHit>): String {
        val q = sanitizeQuestion(question)
        val material = buildString {
            hits.take(MAX_SOURCES).forEachIndexed { i, hit ->
                val line = materialLine(i + 1, hit)
                if (length + line.length > MAX_PROMPT_CHARS) return@forEachIndexed
                append(line).append('\n')
            }
        }.trimEnd()
        return "$HEADER\n\n$material\n问题：$q\n回答："
    }

    /** 单条资料行：`资料1（笔记·周三复盘）：片段…`；片段取摘录，没有片段时退回正文开头 */
    fun materialLine(number: Int, hit: RagHit): String {
        val doc = hit.doc
        val text = hit.snippet.ifBlank { doc.text }.let { it.replace(WHITESPACE, " ").trim().take(MAX_SOURCE_CHARS) }
        val title = doc.title.replace(WHITESPACE, " ").trim().take(24)
        return "资料$number（${doc.kind.label}·$title）：$text"
    }

    /** 模型不可用时的摘录式回答：首条资料 + 额外条数提示 */
    fun fallbackAnswer(hits: List<RagHit>): String {
        val first = hits.firstOrNull() ?: return "没有找到相关资料。"
        val text = first.snippet.ifBlank { first.doc.text }.replace(WHITESPACE, " ").trim().take(MAX_SOURCE_CHARS)
        val head = "${first.doc.kind.label}「${first.doc.title}」：$text"
        return if (hits.size > 1) "根据资料：$head（另有 ${hits.size - 1} 条相关资料，见下方来源）" else "根据资料：$head"
    }

    /** 清理模型输出：去代码围栏 / “回答：”前缀 / 控制字符，压缩空白并限制长度 */
    fun cleanAnswer(raw: String): String {
        var text = raw.replace(FENCE, " ")
        text = text.replace(Regex("[\\p{Cntrl}&&[^\\n\\t]]"), " ")
        text = text.replace(WHITESPACE, " ").trim()
        text = text.trim(*QUOTES)
        var changed = true
        while (changed) {
            changed = false
            for (prefix in ANSWER_PREFIXES) {
                if (text.lowercase(Locale.ROOT).startsWith(prefix)) {
                    text = text.substring(prefix.length).trim().trim(*QUOTES)
                    changed = true
                }
            }
        }
        if (text.length > MAX_ANSWER) text = text.take(MAX_ANSWER) + "…"
        return text
    }

    fun sanitizeQuestion(raw: String): String =
        raw.replace(Regex("[\\p{Cntrl}]"), " ").replace(WHITESPACE, " ").trim().take(MAX_QUESTION)
}
