package com.vaultguard.app.core.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiDocDigestTest {

    @Test
    fun buildPromptIncludesRulesTitleAndTruncatedContent() {
        val longContent = "第一段内容。\n\n" + "长".repeat(900)
        val prompt = AiDocDigest.buildPrompt(AiDocDigest.DocKind.NOTE, "  周报\t复盘 ", longContent)
        assertTrue(prompt.contains("笔记"))
        assertTrue(prompt.contains("摘要："))
        assertTrue(prompt.contains("标签："))
        assertTrue(prompt.contains("标题：周报 复盘"))
        assertTrue(prompt.contains("笔记内容："))
        assertTrue(prompt.endsWith("输出："))

        // 空白压缩后按 MAX_INPUT_CHARS 截断，超出部分不进入提示词
        val expectedBody = ("第一段内容。 " + "长".repeat(900)).take(AiDocDigest.MAX_INPUT_CHARS)
        assertTrue(prompt.contains(expectedBody))
        assertFalse(prompt.contains(expectedBody + "长"))

        // 文件且没有标题时不输出标题行
        val filePrompt = AiDocDigest.buildPrompt(AiDocDigest.DocKind.FILE, "   ", "报销制度：住宿标准每晚不超过五百元。")
        assertTrue(filePrompt.contains("文件内容："))
        assertFalse(filePrompt.contains("标题："))
        assertEquals(AiDocDigest.MAX_INPUT_CHARS, AiDocDigest.MAX_INPUT_CHARS)
    }

    @Test
    fun promptLengthStaysWithinSmallModelBudget() {
        val prompt = AiDocDigest.buildPrompt(AiDocDigest.DocKind.FILE, "报销制度.docx", "字".repeat(5_000))
        assertTrue("提示词不应超过小模型上下文预算", prompt.length < 900)
        assertTrue(AiDocDigest.MAX_INPUT_CHARS in 200..800)
        assertTrue(AiDocDigest.MAX_SUMMARY in 60..160)
        assertTrue(AiDocDigest.MAX_TAGS in 3..8)
        assertTrue(AiDocDigest.MAX_TAG in 4..20)
    }

    @Test
    fun parseExtractsSummaryAndTagsFromStructuredLines() {
        val raw = "摘要：本周完成了排期调整，下周三前同步给团队，周五复盘。\n标签：工作，排期，复盘"
        val digest = AiDocDigest.parse(raw)
        assertEquals("本周完成了排期调整，下周三前同步给团队，周五复盘。", digest.summary)
        assertEquals(listOf("工作", "排期", "复盘"), digest.tags)
        assertFalse(digest.isEmpty)

        // 0.8B 模型常见的不规范输出：加粗、编号、英文冒号、# 前缀与重复标签
        val messy = "**摘要**：整理了差旅报销标准与审批流程。\n3. 标签: #财务, #报销制度, 差旅、财务"
        val messyDigest = AiDocDigest.parse(messy)
        assertEquals("整理了差旅报销标准与审批流程。", messyDigest.summary)
        assertEquals(listOf("财务", "报销制度", "差旅"), messyDigest.tags)
    }

    @Test
    fun parseFallsBackToFirstLineAndHashTagsWhenUnstructured() {
        val raw = "本周完成了合同评审，下周一提交归档。\n#工作 #合同 #归档"
        val digest = AiDocDigest.parse(raw)
        assertEquals("本周完成了合同评审，下周一提交归档。", digest.summary)
        assertEquals(listOf("工作", "合同", "归档"), digest.tags)

        // 回显提示词末尾的「输出：」不应当成摘要；空摘要行之后的第一句正文作为摘要
        val echo = "输出：\n摘要：\n本周完成了排期调整。\n标签：工作"
        val echoDigest = AiDocDigest.parse(echo)
        assertEquals("本周完成了排期调整。", echoDigest.summary)
        assertEquals(listOf("工作"), echoDigest.tags)

        // 只有标签行时摘要为空但标签可用
        val tagsOnly = "标签：财务，票据"
        val tagsOnlyDigest = AiDocDigest.parse(tagsOnly)
        assertEquals("", tagsOnlyDigest.summary)
        assertEquals(listOf("财务", "票据"), tagsOnlyDigest.tags)
        assertFalse(tagsOnlyDigest.isEmpty)
    }

    @Test
    fun parseReturnsEmptyForBlankOrTokenOnlyOutput() {
        assertTrue(AiDocDigest.parse("").isEmpty)
        assertTrue(AiDocDigest.parse("  \n\t  ").isEmpty)
        assertTrue(AiDocDigest.parse("<|im_end|>\n<|im_start|>").isEmpty)
        assertEquals("", AiDocDigest.parse("   ").summary)
        assertTrue(AiDocDigest.parse("   ").tags.isEmpty())
    }

    @Test
    fun cleanSummaryAndTagsEnforceLimitsAndDedup() {
        val long = AiDocDigest.cleanSummary("字".repeat(300))
        assertEquals(AiDocDigest.MAX_SUMMARY, long.length)
        assertTrue(long.endsWith("…"))
        assertEquals("带引号的摘要。", AiDocDigest.cleanSummary("“带引号的摘要。”"))
        assertEquals("多行 摘要", AiDocDigest.cleanSummary("多行\n\t摘要"))

        // 去重（忽略大小写）、最多 MAX_TAGS 个、单个标签截断到 MAX_TAG
        val many = AiDocDigest.cleanTags(
            List(12) { "标签$it" } + listOf("标签0", "  ", "---", "。", "#财务", "A", "a", "超长标签超长标签超长标签超长")
        )
        assertEquals(AiDocDigest.MAX_TAGS, many.size)
        assertEquals(listOf("标签0", "标签1", "标签2", "标签3", "标签4"), many)
        assertEquals(listOf("A"), AiDocDigest.cleanTags(listOf("A", "a", "A")))
        assertEquals(AiDocDigest.MAX_TAG, AiDocDigest.cleanTags(listOf("超".repeat(40))).single().length)
        assertEquals(listOf("财务"), AiDocDigest.cleanTags(listOf("#财务", " 财务 ", "“财务”")))
        assertTrue(AiDocDigest.cleanTags(emptyList()).isEmpty())
    }
}
