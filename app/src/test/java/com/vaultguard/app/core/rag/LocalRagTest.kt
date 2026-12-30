package com.vaultguard.app.core.rag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalRagTest {

    private fun doc(
        id: String,
        refId: String = id,
        kind: KnowledgeKind = KnowledgeKind.NOTE,
        title: String = "笔记",
        text: String = "",
        tags: List<String> = emptyList(),
        updatedAt: Long = 100L
    ) = KnowledgeDoc(id = id, kind = kind, refId = refId, title = title, text = text, tags = tags, updatedAt = updatedAt)

    @Test
    fun tokenizeHandlesMixedChineseEnglishAndDigits() {
        val tokens = LocalRag.tokenizeWithFreq("AI 排期排期 budget-2026")
        assertTrue(tokens.containsKey("ai"))
        assertTrue(tokens.containsKey("排"))
        assertTrue(tokens.containsKey("期"))
        assertEquals(2, tokens["排期"])
        assertEquals(1, tokens["期排"])
        assertTrue(tokens.containsKey("budget"))
        assertTrue(tokens.containsKey("2026"))
        // 标点与空白不产生词元
        assertTrue(LocalRag.tokenizeWithFreq("，。！？ ").isEmpty())
    }

    @Test
    fun charBigramsDropPunctuationAndWhitespace() {
        assertEquals(setOf("报销", "销流", "流程"), LocalRag.charBigrams("报销，流程！"))
        assertTrue(LocalRag.charBigrams("单").isEmpty())
        assertEquals(setOf("bu", "ud"), LocalRag.charBigrams(" B-u d "))
    }

    @Test
    fun chineseKeywordQueryReturnsSnippetAndBoundedScore() {
        val docs = listOf(
            doc(id = "a", title = "报销流程说明", text = "报销流程：先整理发票，再提交审批。", updatedAt = 100L),
            doc(id = "b", title = "旅行计划", text = "上周去海边看日落，顺便问了报销的事。", updatedAt = 200L),
            doc(id = "c", title = "购物清单", text = "牛奶、鸡蛋、面包。", updatedAt = 300L)
        )
        val hits = LocalRag.search(LocalRag.build(docs), "报销流程", limit = 5)
        assertEquals("a", hits.first().doc.id)
        assertTrue(hits.first().score in 0.0..1.0)
        assertTrue(hits.first().snippet.contains("报销"))
        assertTrue(hits.first().matchedTokens.contains("报销"))
        assertTrue(hits.none { it.doc.id == "c" })
        assertTrue(hits.all { it.score in 0.0..1.0 })
    }

    @Test
    fun titleMatchOutranksBodyOnlyMatch() {
        val docs = listOf(
            doc(id = "title", title = "报销流程", text = "一些普通说明文字", updatedAt = 100L),
            doc(id = "body", title = "其他", text = "报销流程", updatedAt = 100L)
        )
        val hits = LocalRag.search(LocalRag.build(docs), "报销流程", limit = 5)
        assertEquals(listOf("title", "body"), hits.map { it.doc.id })
        assertTrue(hits.first().score > hits.last().score)
    }

    @Test
    fun tagMatchRecallsDocumentWithoutTitleOrBodyMatch() {
        val docs = listOf(
            doc(id = "tagged", title = "随手记", text = "周末去买菜", tags = listOf("旅行"), updatedAt = 100L),
            doc(id = "other", title = "菜谱", text = "番茄炒蛋的做法", updatedAt = 100L)
        )
        val hits = LocalRag.search(LocalRag.build(docs), "旅行", limit = 5)
        assertEquals(listOf("tagged"), hits.map { it.doc.id })
        assertTrue(hits.first().matchedTokens.contains("旅行"))
    }

    @Test
    fun englishQueryIsCaseInsensitiveAndMatchesWholeWords() {
        val docs = listOf(
            doc(id = "en", title = "Notes", text = "Monthly BUDGET report for the team", updatedAt = 100L),
            doc(id = "zh", title = "预算", text = "年度预算会议纪要", updatedAt = 200L)
        )
        val hits = LocalRag.search(LocalRag.build(docs), "budget", limit = 5)
        assertEquals("en", hits.first().doc.id)
        // 英文半词不命中（未按前缀 / 子串匹配）
        val partial = LocalRag.search(LocalRag.build(docs), "budg", limit = 5)
        assertTrue(partial.none { it.doc.id == "en" })
    }

    @Test
    fun charBigramChannelRecallsTypoWhenBm25Misses() {
        val docs = listOf(
            doc(id = "en", title = "budget", text = "report", updatedAt = 100L),
            doc(id = "other", title = "排期", text = "下周三前完成排期调整", updatedAt = 100L)
        )
        // 换位拼写错误：词元 "budgte" 不在任何文档词元里（BM25 无命中），只能靠字符 bigram 通道召回
        val hits = LocalRag.search(LocalRag.build(docs), "budgte", limit = 5)
        assertTrue(hits.any { it.doc.id == "en" })
        val hit = hits.first { it.doc.id == "en" }
        assertTrue(hit.score > 0.0)
        assertTrue(hit.matchedTokens.isEmpty())
    }

    @Test
    fun irrelevantQueryReturnsNoHits() {
        val docs = listOf(
            doc(id = "a", title = "报销流程说明", text = "先整理发票，再提交审批。", updatedAt = 100L),
            doc(id = "b", title = "旅行计划", text = "上周去海边看日落。", updatedAt = 100L)
        )
        assertTrue(LocalRag.search(LocalRag.build(docs), "今天天气怎么样", limit = 5).isEmpty())
    }

    @Test
    fun singleCharacterQueryFallsBackToUnigramMatching() {
        val docs = listOf(
            doc(id = "a", title = "报销流程", text = "先整理发票", updatedAt = 100L),
            doc(id = "b", title = "购物", text = "牛奶面包", updatedAt = 100L)
        )
        val hits = LocalRag.search(LocalRag.build(docs), "票", limit = 5)
        assertEquals(listOf("a"), hits.map { it.doc.id })
    }

    @Test
    fun perReferenceLimitAndResultLimitAreRespected() {
        val docs = ArrayList<KnowledgeDoc>()
        for (ref in listOf("r1", "r2", "r3")) {
            for (chunk in 0..2) {
                docs.add(
                    doc(
                        id = "$ref:$chunk",
                        refId = ref,
                        title = "排期",
                        text = "周三前完成排期调整",
                        updatedAt = 100L
                    )
                )
            }
        }
        val index = LocalRag.build(docs)
        val limited = LocalRag.search(index, "排期调整", limit = 4)
        assertEquals(4, limited.size)
        assertTrue(limited.groupBy { it.doc.refId }.values.all { it.size <= LocalRag.MAX_CHUNKS_PER_REF })
        val all = LocalRag.search(index, "排期调整", limit = 10)
        assertTrue(all.size <= 3 * LocalRag.MAX_CHUNKS_PER_REF)
        assertTrue(all.groupBy { it.doc.refId }.values.all { it.size <= LocalRag.MAX_CHUNKS_PER_REF })
        // 0 会被夹到 1，超过上限被夹到 MAX_LIMIT 内
        assertEquals(1, LocalRag.search(index, "排期调整", limit = 0).size)
    }

    @Test
    fun tiesSortByUpdatedAtDescThenDocIdAsc() {
        val docs = listOf(
            doc(id = "a", title = "排期", text = "周三前完成排期调整", updatedAt = 100L),
            doc(id = "b", title = "排期", text = "周三前完成排期调整", updatedAt = 200L),
            doc(id = "c", title = "排期", text = "周三前完成排期调整", updatedAt = 100L)
        )
        val hits = LocalRag.search(LocalRag.build(docs), "排期调整", limit = 5)
        assertEquals(listOf("b", "a", "c"), hits.map { it.doc.id })
    }

    @Test
    fun emptyInputsAndLongQueryAreHandledSafely() {
        assertTrue(LocalRag.search(LocalRag.build(emptyList()), "排期", 5).isEmpty())
        val index = LocalRag.build(listOf(doc(id = "a", title = "排期", text = "排期调整")))
        assertTrue(LocalRag.search(index, "   ", 5).isEmpty())
        assertTrue(LocalRag.search(index, "，。！", 5).isEmpty())
        // 超长查询被截断，不抛异常
        val hits = LocalRag.search(index, "排期".repeat(200), 5)
        assertFalse(hits.size > LocalRag.MAX_LIMIT)
    }

    @Test
    fun emptyTextDocumentCanStillBeRecalledByTitle() {
        val docs = listOf(doc(id = "untitled", title = "空白笔记本", text = ""))
        val hits = LocalRag.search(LocalRag.build(docs), "空白笔记本", limit = 5)
        assertEquals(listOf("untitled"), hits.map { it.doc.id })
        assertEquals("", hits.first().snippet)
    }
}
