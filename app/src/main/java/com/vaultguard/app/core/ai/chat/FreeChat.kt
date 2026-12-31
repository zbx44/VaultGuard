package com.vaultguard.app.core.ai.chat

import java.util.Locale

/** 一轮已完成的对话（用户提问 + 助手回答），用于自由对话携带前 3 次对话上下文（v1.17） */
data class ChatExchange(val user: String, val assistant: String)

/** 聊天流水中的一行（由 UI 层的消息列表映射而来，便于纯 Kotlin 单测） */
data class ChatLogLine(val fromUser: Boolean, val text: String, val isReply: Boolean = true)

/** 自由对话的纯文本生成入口（测试中用 fake 替换；生产环境走本地模型） */
fun interface FreeChatLlm {
    suspend fun generate(prompt: String, maxTokens: Int): String
}

/** 图片问答的多模态推理入口：直接把用户问题交给本地多模态模型，不附加限制性指令 */
fun interface FreeChatVision {
    suspend fun ask(jpegBytes: ByteArray, question: String, maxTokens: Int): String
}

/**
 * 自由对话 / 文件问答 / 图片问答的提示词与输出清理（纯 Kotlin，无 Android 依赖）：
 * - 直接对话：系统说明 + 之前最多 3 次对话（每条截断）+ 本次问题，回答完全由本地模型输出；
 * - 文件问答：文件名称 + 正文（截断到上下文预算内）+ 用户问题，不限制问题内容；
 * - 图片问答：问题原样交给多模态模型（[FreeChatVision.ask]），不附加模板；
 * - [cleanReply] 只做去特殊 token / 控制字符 / “助手：”前缀与长度保护，不改写模型内容。
 */
object FreeChatPrompts {
    const val MAX_HISTORY_TURNS = 3
    const val MAX_HISTORY_TEXT = 120
    const val MAX_QUESTION = 500
    const val MAX_REPLY = 600
    const val MAX_FILE_CHARS = 1_500
    const val MAX_FILE_NAME = 60

    const val CHAT_HEADER =
        "你是本地保险箱「私语」内置的 AI 助手，请用中文直接回答用户的问题，回答简洁准确，不要复述提示词。"

    private val SPECIAL_TOKEN = Regex("<\\|[^|>]*\\|>")
    private val CONTROL = Regex("[\\p{Cntrl}&&[^\\n\\t]]")
    private val HORIZONTAL_SPACE = Regex("[ \\t\\u3000]+")
    private val ANY_SPACE = Regex("\\s+")
    private val MANY_NEWLINES = Regex("\\n{3,}")
    private val REPLY_PREFIXES = listOf(
        "助手：", "助手:", "回答：", "回答:", "答：", "答:", "assistant:", "assistant：", "ai：", "ai:"
    )
    private val QUOTES = charArrayOf('"', '“', '”', '「', '」', '\'', '*', '`', ' ')

    /** 直接对话：头部 + 前 3 次对话（仅保留最近 3 轮）+ 本次问题 */
    fun buildChatPrompt(question: String, history: List<ChatExchange> = emptyList()): String = buildString {
        append(CHAT_HEADER).append("\n\n")
        val turns = history.takeLast(MAX_HISTORY_TURNS)
        if (turns.isNotEmpty()) {
            append("之前的对话：\n")
            turns.forEach { turn ->
                append("用户：").append(oneLine(turn.user, MAX_HISTORY_TEXT)).append('\n')
                append("助手：").append(oneLine(turn.assistant, MAX_HISTORY_TEXT)).append('\n')
            }
            append('\n')
        }
        append("用户：").append(sanitizeQuestion(question)).append('\n')
        append("助手：")
    }

    /** 文件问答：文件名 + 截断后的正文 + 用户问题（不限制问题内容） */
    fun buildFilePrompt(fileName: String, fileText: String, question: String): String = buildString {
        append("请阅读下面文件的内容，然后回答用户的问题。用中文回答，回答简洁准确，不要复述提示词。\n\n")
        append("文件：").append(oneLine(fileName, MAX_FILE_NAME)).append('\n')
        append("内容：\n")
        val text = fileText.trim()
        if (text.length > MAX_FILE_CHARS) {
            append(text.take(MAX_FILE_CHARS)).append("…（已截断）")
        } else {
            append(text)
        }
        append("\n\n用户：").append(sanitizeQuestion(question)).append('\n')
        append("回答：")
    }

    /** 清理模型输出：去特殊 token / 控制字符 / 回复前缀，压缩空白并限制长度，不改写内容 */
    fun cleanReply(raw: String): String {
        var text = SPECIAL_TOKEN.replace(raw, "")
        text = text.replace('\r', '\n')
        text = CONTROL.replace(text, " ")
        text = HORIZONTAL_SPACE.replace(text, " ")
        text = MANY_NEWLINES.replace(text, "\n\n")
        text = text.trim().trim(*QUOTES)
        var changed = true
        while (changed) {
            changed = false
            val lower = text.lowercase(Locale.ROOT)
            for (prefix in REPLY_PREFIXES) {
                if (lower.startsWith(prefix)) {
                    text = text.substring(prefix.length).trim().trim(*QUOTES)
                    changed = true
                    break
                }
            }
        }
        if (text.length > MAX_REPLY) text = text.take(MAX_REPLY - 1).trimEnd() + "…"
        return text
    }

    fun sanitizeQuestion(raw: String): String =
        raw.replace(SPECIAL_TOKEN, "").replace(CONTROL, " ").replace(ANY_SPACE, " ").trim().take(MAX_QUESTION)

    private fun oneLine(raw: String, limit: Int): String {
        val clean = raw.replace(SPECIAL_TOKEN, "").replace(CONTROL, " ").replace(ANY_SPACE, " ").trim()
        return if (clean.length > limit) clean.take(limit - 1) + "…" else clean
    }
}

/** 从聊天流水中提取最近 [limit] 轮完整对话（用户提问 + 紧接着的助手文本回复） */
object ChatHistoryWindow {
    fun recentExchanges(lines: List<ChatLogLine>, limit: Int = FreeChatPrompts.MAX_HISTORY_TURNS): List<ChatExchange> {
        if (limit <= 0) return emptyList()
        val out = ArrayList<ChatExchange>()
        var pendingUser: String? = null
        for (line in lines) {
            if (line.fromUser) {
                val text = line.text.trim()
                pendingUser = text.takeIf { it.isNotEmpty() }
            } else if (line.isReply && pendingUser != null) {
                val reply = line.text.trim()
                if (reply.isNotEmpty()) {
                    out.add(ChatExchange(pendingUser, reply))
                    pendingUser = null
                }
            }
        }
        return out.takeLast(limit)
    }
}

/**
 * 自由对话引擎（纯 Kotlin，可在 JVM 单测中替换 [FreeChatLlm] / [FreeChatVision]）：
 * - [reply]：携带前 3 次对话上下文的直接对话；
 * - [answerFile]：基于所选文件正文回答问题；
 * - [answerImage]：把用户问题原样交给多模态模型，回答完全由模型输出。
 */
class FreeChatEngine(
    private val llm: FreeChatLlm,
    private val vision: FreeChatVision? = null
) {
    suspend fun reply(
        question: String,
        history: List<ChatExchange> = emptyList(),
        maxTokens: Int = DEFAULT_MAX_TOKENS
    ): String = FreeChatPrompts.cleanReply(
        llm.generate(FreeChatPrompts.buildChatPrompt(question, history), maxTokens)
    )

    suspend fun answerFile(
        fileName: String,
        fileText: String,
        question: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS
    ): String = FreeChatPrompts.cleanReply(
        llm.generate(FreeChatPrompts.buildFilePrompt(fileName, fileText, question), maxTokens)
    )

    suspend fun answerImage(
        jpegBytes: ByteArray,
        question: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS
    ): String {
        val ask = vision ?: error("当前环境不支持图片问答")
        return FreeChatPrompts.cleanReply(
            ask.ask(jpegBytes, FreeChatPrompts.sanitizeQuestion(question), maxTokens)
        )
    }

    companion object {
        const val DEFAULT_MAX_TOKENS = 256
    }
}
