package com.vaultguard.app.core.rag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RagPromptsTest {

    private fun hit(
        id: String = "n-1",
        kind: KnowledgeKind = KnowledgeKind.NOTE,
        title: String = "周三复盘",
        text: String = "下周三前完成排期调整，周五前同步给团队。",
        snippet: String = text
    ) = RagHit(
        doc = KnowledgeDoc(id = id, kind = kind, refId = id, title = title, text = text),
        score = 0.9,
        snippet = snippet
    )

    @Test
    fun buildAnswerPromptContainsRuleQuestionAndAtMostFiveMaterials() {
        val hits = (1..8).map { i ->
            hit(id = "n-$i", title = "资料标题$i", text = "第${i}条资料的正文内容")
        }
        val prompt = RagPrompts.buildAnswerPrompt("报销流程是什么？", hits)
        assertTrue(prompt.contains("只根据下面资料用中文回答"))
        assertTrue(prompt.contains("资料里没有就回答“资料里没有提到”"))
        assertTrue(prompt.contains("问题：报销流程是什么？"))
        assertTrue(prompt.contains("回答："))
        assertTrue(prompt.contains("资料1（笔记·资料标题1）：第1条资料的正文内容"))
        assertTrue(prompt.contains("资料5（笔记·资料标题5）："))
        assertFalse(prompt.contains("资料6（"))
        assertTrue(prompt.length <= RagPrompts.MAX_PROMPT_CHARS + 200)
    }

    @Test
    fun materialLineTruncatesSnippetAndTitleAndFallsBackToText() {
        val long = hit(
            title = "很长的标题".repeat(20),
            text = "完整正文",
            snippet = "很长的片段".repeat(60)
        )
        val line = RagPrompts.materialLine(1, long)
        assertTrue(line.startsWith("资料1（笔记·"))
        assertTrue(line.length <= 12 + 24 + RagPrompts.MAX_SOURCE_CHARS)

        val noSnippet = hit(title = "文件A", text = "类型：表格；所在文件夹：根目录", snippet = "")
        assertEquals("资料2（笔记·文件A）：类型：表格；所在文件夹：根目录", RagPrompts.materialLine(2, noSnippet))

        val fileHit = hit(kind = KnowledgeKind.FILE, title = "预算表.xlsx", text = "类型：表格；所在文件夹：工作/财务")
        assertTrue(RagPrompts.materialLine(1, fileHit).contains("（文件·预算表.xlsx）"))
    }

    @Test
    fun fallbackAnswerUsesFirstHitAndMentionsOthers() {
        val first = hit(title = "周三复盘", text = "下周三前完成排期调整。")
        val second = hit(id = "n-2", title = "预算", text = "预算待确认。")
        val single = RagPrompts.fallbackAnswer(listOf(first))
        assertEquals("根据资料：笔记「周三复盘」：下周三前完成排期调整。", single)
        val multi = RagPrompts.fallbackAnswer(listOf(first, second))
        assertTrue(multi.startsWith("根据资料：笔记「周三复盘」：下周三前完成排期调整。"))
        assertTrue(multi.contains("另有 1 条相关资料，见下方来源"))
        assertEquals("没有找到相关资料。", RagPrompts.fallbackAnswer(emptyList()))
    }

    @Test
    fun cleanAnswerStripsFencesPrefixesControlCharsAndCapsLength() {
        assertEquals(
            "下周三前完成排期调整。",
            RagPrompts.cleanAnswer("```\n回答： 下周三前完成排期调整。\n```")
        )
        assertEquals("资料里没有提到。", RagPrompts.cleanAnswer("答: 资料里没有提到。"))
        assertEquals("OK", RagPrompts.cleanAnswer("Output： \"OK\" "))
        assertEquals("第一行 第二行", RagPrompts.cleanAnswer("第一行\n\t第二行\u0007"))
        val long = RagPrompts.cleanAnswer("字".repeat(500))
        assertEquals(RagPrompts.MAX_ANSWER + 1, long.length)
        assertTrue(long.endsWith("…"))
        assertEquals("", RagPrompts.cleanAnswer("   \n  "))
    }

    @Test
    fun sanitizeQuestionRemovesControlCharactersAndCapsLength() {
        assertEquals("报销流程 是什么", RagPrompts.sanitizeQuestion(" 报销流程\n\t是什么\u0001 "))
        assertEquals(RagPrompts.MAX_QUESTION, RagPrompts.sanitizeQuestion("问".repeat(300)).length)
    }
}
