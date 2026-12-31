package com.vaultguard.app.core.note

import com.vaultguard.app.core.model.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteFulltextTest {

    private fun note(
        id: String,
        title: String,
        content: String,
        tags: List<String> = emptyList(),
        updatedAt: Long = 100L,
        deletedAt: Long = 0L
    ) = Note(
        id = id,
        title = title,
        content = content,
        tags = tags,
        createdAt = 100L,
        updatedAt = updatedAt,
        deletedAt = deletedAt
    )

    @Test
    fun tokenizesChineseAsUnigramAndBigramAndLatinAsLowercaseWords() {
        val tokens = NoteFulltext.weightedTokens("周三复盘 WiFi-2026，OK")
        // 中文单字权重 1、相邻双字权重 2
        assertEquals(1, tokens["周"])
        assertEquals(2, tokens["周三"])
        assertEquals(2, tokens["三复"])
        assertEquals(2, tokens["复盘"])
        // 英文/数字按单词切、转小写；2 个字符以上权重 2
        assertEquals(2, tokens["wifi"])
        assertEquals(2, tokens["2026"])
        assertEquals(2, tokens["ok"])
        // 单个字母权重 1
        assertEquals(1, NoteFulltext.weightedTokens("A").getValue("a"))
        // 标点与空白不入索引
        assertFalse(tokens.containsKey("，"))
        assertFalse(tokens.containsKey(" "))
    }

    @Test
    fun buildAndSearchRankByMatchedTokenWeight() {
        val a = note("n-a", "周三复盘", "讨论排期与上线时间", updatedAt = 100L)
        val b = note("n-b", "购物清单", "周末采购：牛奶、面包", updatedAt = 200L)
        val c = note("n-c", "项目排期", "排期表草稿", updatedAt = 50L)
        val index = NoteFulltext.build(listOf(a, b, c), now = 1L)

        val hits = NoteFulltext.search(index, "周三 排期")
        assertEquals("命中两个词元的笔记应排第一", "n-a", hits.first().noteId)
        assertTrue("只命中一个词元的笔记也应返回", hits.any { it.noteId == "n-c" })
        assertFalse("无关笔记不应命中", hits.any { it.noteId == "n-b" })
        assertTrue(hits.first().score > hits.first { it.noteId == "n-c" }.score)
        assertTrue(hits.first().matchedTokens.contains("周三"))
        assertTrue(hits.first().matchedTokens.contains("排期"))

        // 单词查询：按分数降序、同分按 noteId 升序
        val single = NoteFulltext.search(index, "排期")
        assertEquals(listOf("n-a", "n-c"), single.map { it.noteId })
        assertTrue(single.all { it.score == 2 })
    }

    @Test
    fun indexIncludesTitleAndTags() {
        val n = note("n-1", "年度预算", "正文里没有关键词", tags = listOf("财务", "2027"))
        val index = NoteFulltext.build(listOf(n), now = 1L)
        assertTrue(NoteFulltext.search(index, "年度").any { it.noteId == "n-1" })
        assertTrue(NoteFulltext.search(index, "财务").any { it.noteId == "n-1" })
        assertTrue(NoteFulltext.search(index, "2027").any { it.noteId == "n-1" })
        assertTrue(NoteFulltext.search(index, "不存在的词").isEmpty())
    }

    @Test
    fun aiSummaryAndAutoTagsAreIndexedAndClearedOnUpsert() {
        val base = note("n-1", "会议", "正文里没有关键词", tags = listOf("工作"))
        val withAi = base.copy(
            aiSummary = "讨论了差旅报销与住宿标准",
            aiTags = listOf("财务", "报销"),
            aiSummaryAt = 200L,
            aiModel = "Qwen3.5-0.8B-Q4_K_M"
        )
        var index = NoteFulltext.build(listOf(withAi), now = 1L)
        assertEquals(listOf("n-1"), NoteFulltext.search(index, "报销").map { it.noteId })
        assertEquals(listOf("n-1"), NoteFulltext.search(index, "住宿标准").map { it.noteId })
        assertEquals(listOf("n-1"), NoteFulltext.search(index, "财务").map { it.noteId })
        assertEquals(listOf("n-1"), NoteFulltext.search(index, "正文").map { it.noteId })

        // 清空 AI 摘要与标签（例如正文被修改后）并增量 upsert：旧词元不再命中，词元表保持一致
        index = NoteFulltext.upsert(index, base, now = 3L)
        assertTrue(NoteFulltext.search(index, "报销").isEmpty())
        assertTrue(NoteFulltext.search(index, "财务").isEmpty())
        assertEquals(listOf("n-1"), NoteFulltext.search(index, "正文").map { it.noteId })
        assertEquals(index.postings.filterValues { "n-1" in it }.keys.toSet(), index.tokensByNote["n-1"]?.toSet())
    }

    @Test
    fun upsertReplacesOldTokensAndRemoveClearsPostings() {
        val original = note("n-1", "会议", "旧内容 排期")
        val index1 = NoteFulltext.build(listOf(original), now = 1L)
        assertTrue(NoteFulltext.search(index1, "排期").isNotEmpty())

        val updated = original.copy(content = "新内容 预算", updatedAt = 200L)
        val index2 = NoteFulltext.upsert(index1, updated, now = 2L)
        assertTrue("更新后旧内容不应再命中", NoteFulltext.search(index2, "排期").isEmpty())
        assertTrue("更新后新内容应命中", NoteFulltext.search(index2, "预算").any { it.noteId == "n-1" })
        assertTrue("更新后应记录新词元", index2.tokensByNote["n-1"].orEmpty().contains("预算"))
        assertFalse("更新后应移除旧词元", index2.tokensByNote["n-1"].orEmpty().contains("排期"))

        val index3 = NoteFulltext.remove(index2, "n-1", now = 3L)
        assertTrue(NoteFulltext.search(index3, "预算").isEmpty())
        assertTrue(index3.postings.isEmpty())
        assertTrue(index3.tokensByNote.isEmpty())
        assertEquals(3L, index3.updatedAt)
    }

    @Test
    fun trashedNotesAreRemovedFromIndexAndBuildSkipsThem() {
        val active = note("n-1", "排期", "排期讨论")
        val trashed = note("n-2", "排期", "已删除的排期", deletedAt = 999L)
        val index = NoteFulltext.build(listOf(active, trashed), now = 1L)
        assertFalse(NoteFulltext.search(index, "排期").any { it.noteId == "n-2" })
        assertTrue(NoteFulltext.search(index, "排期").any { it.noteId == "n-1" })

        val afterTrash = NoteFulltext.upsert(index, active.copy(deletedAt = 500L), now = 2L)
        assertTrue(NoteFulltext.search(afterTrash, "排期").isEmpty())
        assertFalse(afterTrash.tokensByNote.containsKey("n-1"))
    }

    @Test
    fun veryLongContentIsCappedForIndexing() {
        val n = note("n-1", "超长笔记", "开头词" + "啊".repeat(5000) + "结尾词")
        val index = NoteFulltext.build(listOf(n), now = 1L)
        assertTrue("上限内的开头词可检索", NoteFulltext.search(index, "开头词").any { it.noteId == "n-1" })
        assertTrue("超过上限的结尾词不入索引", NoteFulltext.search(index, "结尾词").isEmpty())
    }

    @Test
    fun snippetCentersOnQueryAndAddsEllipsis() {
        val content = "前言".repeat(100) + "重要排期结论" + "后记".repeat(100)
        val snippet = NoteFulltext.snippet(content, "排期", maxLen = 40)
        assertTrue(snippet.contains("排期"))
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertTrue(snippet.length <= 42)
        assertEquals("短内容", NoteFulltext.snippet("短内容", "不存在", 90))
        assertEquals("", NoteFulltext.snippet("   ", "排期"))
        // 空白与换行会被压缩成单个空格
        assertEquals("第一行 第二行", NoteFulltext.snippet("第一行\n\n第二行", null))
    }

    @Test
    fun deriveTitleAndNormalizeTitle() {
        assertEquals("第一行标题", NoteFulltext.deriveTitle("\n  \n  第一行标题\n第二行"))
        assertEquals(20, NoteFulltext.deriveTitle("长".repeat(30)).length)
        assertEquals("", NoteFulltext.deriveTitle("   "))
        assertEquals("内容首行", NoteFulltext.normalizeTitle("   ", "内容首行\n其余"))
        assertEquals("未命名笔记", NoteFulltext.normalizeTitle("", ""))
        assertEquals("周会记录", NoteFulltext.normalizeTitle(" 周会记录 ", "正文"))
        assertEquals(NoteFulltext.MAX_TITLE, NoteFulltext.normalizeTitle("标".repeat(100), "").length)
    }

    @Test
    fun sanitizeTagsTrimsDedupesAndLimits() {
        val tags = NoteFulltext.sanitizeTags(
            listOf(" 工作 ", "工作", "", "   ", "长标签".repeat(10)) + (1..30).map { "t$it" }
        )
        assertEquals(NoteFulltext.MAX_TAGS, tags.size)
        assertEquals("工作", tags.first())
        assertEquals("长标签".repeat(10).take(NoteFulltext.MAX_TAG), tags[1])
        assertEquals(tags.size, tags.distinct().size)
    }

    @Test
    fun normalizeContentTrimsAndCaps() {
        assertEquals("正文", NoteFulltext.normalizeContent("  正文  "))
        assertEquals(NoteFulltext.MAX_CONTENT, NoteFulltext.normalizeContent("字".repeat(NoteFulltext.MAX_CONTENT + 50)).length)
    }
}
