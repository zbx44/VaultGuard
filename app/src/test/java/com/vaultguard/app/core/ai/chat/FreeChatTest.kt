package com.vaultguard.app.core.ai.chat

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeChatTest {

    private class RecordingLlm(var reply: String = "好的，这是回答。") : FreeChatLlm {
        val prompts = mutableListOf<String>()
        val maxTokens = mutableListOf<Int>()
        override suspend fun generate(prompt: String, maxTokens: Int): String {
            prompts.add(prompt)
            this.maxTokens.add(maxTokens)
            return reply
        }
    }

    private class RecordingVision(var reply: String = "图片里是一只橘猫。") : FreeChatVision {
        val questions = mutableListOf<String>()
        val receivedBytes = mutableListOf<ByteArray>()
        override suspend fun ask(jpegBytes: ByteArray, question: String, maxTokens: Int): String {
            questions.add(question)
            receivedBytes.add(jpegBytes)
            return reply
        }
    }

    @Test
    fun chatPromptCarriesLastThreeExchangesInOrder() = runTest {
        val llm = RecordingLlm()
        val engine = FreeChatEngine(llm)
        val history = listOf(
            ChatExchange("第一问", "第一答"),
            ChatExchange("第二问", "第二答"),
            ChatExchange("第三问", "第三答"),
            ChatExchange("第四问", "第四答")
        )
        engine.reply("第五问", history)
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains(FreeChatPrompts.CHAT_HEADER))
        assertTrue(prompt.contains("之前的对话："))
        // 只保留最近 3 次对话
        assertFalse(prompt.contains("第一问"))
        assertFalse(prompt.contains("第一答"))
        assertTrue(prompt.contains("第二问"))
        assertTrue(prompt.contains("第四答"))
        val idx2 = prompt.indexOf("第二问")
        val idx3 = prompt.indexOf("第三问")
        val idx4 = prompt.indexOf("第四问")
        assertTrue(idx2 in 0 until idx3 && idx3 < idx4)
        assertTrue(prompt.endsWith("用户：第五问\n助手："))
    }

    @Test
    fun chatPromptWithoutHistoryHasNoHistoryBlock() = runTest {
        val llm = RecordingLlm()
        FreeChatEngine(llm).reply("你好", emptyList())
        val prompt = llm.prompts.single()
        assertFalse(prompt.contains("之前的对话："))
        assertTrue(prompt.contains("用户：你好"))
        assertEquals(256, llm.maxTokens.single())
    }

    @Test
    fun historyItemsAndQuestionAreTruncated() = runTest {
        val llm = RecordingLlm()
        val longUser = "问".repeat(300)
        val longAssistant = "答".repeat(300)
        val engine = FreeChatEngine(llm)
        engine.reply("问".repeat(900), listOf(ChatExchange(longUser, longAssistant)))
        val prompt = llm.prompts.single()
        // 历史每条截断到上限（含省略号），问题截断到 500 字
        val userLine = prompt.lines().first { it.startsWith("用户：问") && it.length > 20 }
        assertTrue(userLine.length <= "用户：".length + FreeChatPrompts.MAX_HISTORY_TEXT)
        val questionLine = prompt.lines().last { it.startsWith("用户：问") }
        assertEquals("用户：" + "问".repeat(FreeChatPrompts.MAX_QUESTION), questionLine)
    }

    @Test
    fun cleanReplyStripsPrefixesAndSpecialTokensWithoutRewritingContent() {
        val cleaned = FreeChatPrompts.cleanReply("<|im_start|>助手：春天来了，\n\n\n\n柳树发芽了。<|im_end|>")
        assertEquals("春天来了，\n\n柳树发芽了。", cleaned)
        val long = FreeChatPrompts.cleanReply("字".repeat(FreeChatPrompts.MAX_REPLY + 50))
        assertTrue(long.endsWith("…"))
        assertEquals(FreeChatPrompts.MAX_REPLY, long.length)
    }

    @Test
    fun filePromptIncludesNameQuestionAndTruncatedText() = runTest {
        val llm = RecordingLlm()
        val engine = FreeChatEngine(llm)
        val text = "正文".repeat(1_500)
        engine.answerFile("预算表.xlsx", text, "这个文件里有多少个部门？")
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains("文件：预算表.xlsx"))
        assertTrue(prompt.contains("（已截断）"))
        assertTrue(prompt.contains("正文正文"))
        assertTrue(prompt.endsWith("用户：这个文件里有多少个部门？\n回答："))
        // 正文截断到 MAX_FILE_CHARS
        val bodyStart = prompt.indexOf("内容：\n") + "内容：\n".length
        val bodyEnd = prompt.indexOf("\n\n用户：")
        assertTrue(bodyEnd - bodyStart <= FreeChatPrompts.MAX_FILE_CHARS + "…（已截断）".length)
    }

    @Test
    fun imageQuestionIsPassedToVisionModelUnchanged() = runTest {
        val vision = RecordingVision()
        val engine = FreeChatEngine(RecordingLlm(), vision)
        val bytes = byteArrayOf(1, 2, 3, 4)
        val reply = engine.answerImage(bytes, "  这张图片里有什么动物？ ")
        assertEquals("图片里是一只橘猫。", reply)
        assertEquals(listOf("这张图片里有什么动物？"), vision.questions)
        assertEquals(4, vision.receivedBytes.single().size)
    }

    @Test
    fun engineCleansModelReplyAndRejectsMissingVision() = runTest {
        val engine = FreeChatEngine(RecordingLlm(reply = "助手：回答内容"))
        assertEquals("回答内容", engine.reply("问题"))
        val noVision = FreeChatEngine(RecordingLlm())
        val failed = runCatching { noVision.answerImage(byteArrayOf(1), "问题") }
        assertTrue(failed.isFailure)
    }

    @Test
    fun recentExchangesPairsUserWithFollowingAssistantReply() {
        val lines = listOf(
            ChatLogLine(fromUser = true, text = "第一问"),
            ChatLogLine(fromUser = false, text = "第一答", isReply = true),
            ChatLogLine(fromUser = true, text = "第二问"),
            ChatLogLine(fromUser = false, text = "确认卡？", isReply = false),
            ChatLogLine(fromUser = true, text = "第三问"),
            ChatLogLine(fromUser = false, text = "第三答", isReply = true),
            ChatLogLine(fromUser = true, text = "第四问"),
            ChatLogLine(fromUser = false, text = "第四答", isReply = true),
            ChatLogLine(fromUser = true, text = "当前问题（尚无回复）")
        )
        val recent = ChatHistoryWindow.recentExchanges(lines)
        // 非 REPLY 的助手消息（确认卡/提示）不进入对话上下文；没有回复的提问也不计入
        assertEquals(
            listOf(
                ChatExchange("第一问", "第一答"),
                ChatExchange("第三问", "第三答"),
                ChatExchange("第四问", "第四答")
            ),
            recent
        )
        // 超过 3 轮时只保留最近 3 轮
        val many = (1..5).flatMap { i ->
            listOf(
                ChatLogLine(fromUser = true, text = "问$i"),
                ChatLogLine(fromUser = false, text = "答$i", isReply = true)
            )
        }
        val lastThree = ChatHistoryWindow.recentExchanges(many)
        assertEquals(listOf("问3", "问4", "问5"), lastThree.map { it.user })
    }
}
