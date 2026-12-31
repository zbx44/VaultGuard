package com.vaultguard.app.core.file

import com.vaultguard.app.core.model.FileMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSearchTest {

    private fun meta(
        id: String,
        name: String,
        folder: String = "",
        mime: String = "application/octet-stream",
        updatedAt: Long = 100L,
        deletedAt: Long = 0L
    ) = FileMeta(id = id, name = name, folder = folder, mime = mime, size = 1024L, addedAt = 10L, updatedAt = updatedAt, deletedAt = deletedAt)

    // ---------------- 命名与文件夹规范化 ----------------

    @Test
    fun validatesFileNames() {
        assertTrue(FileSearch.isValidName("2026预算表.xlsx"))
        assertTrue(FileSearch.isValidName("  a b.txt  "))
        assertFalse(FileSearch.isValidName(""))
        assertFalse(FileSearch.isValidName("   "))
        assertFalse(FileSearch.isValidName("."))
        assertFalse(FileSearch.isValidName(".."))
        assertFalse(FileSearch.isValidName("a/b.txt"))
        assertFalse(FileSearch.isValidName("a\\b.txt"))
        for (ch in listOf(':', '*', '?', '"', '<', '>', '|')) {
            assertFalse("非法字符 $ch 应被拒绝", FileSearch.isValidName("a${ch}b.txt"))
        }
        assertFalse("控制字符应被拒绝", FileSearch.isValidName("a\u0001b.txt"))
        assertFalse("超过 120 字应被拒绝", FileSearch.isValidName("长".repeat(121)))
        assertTrue(FileSearch.isValidName("长".repeat(120)))
    }

    @Test
    fun sanitizesImportedFileNames() {
        assertEquals("my_file_.txt", FileSearch.sanitizeName("  my:file?.txt  "))
        assertEquals("a_b_c", FileSearch.sanitizeName("a/b\\c"))
        assertEquals("a b c", FileSearch.sanitizeName("a\t\n  b   c"))
        assertEquals("hidden", FileSearch.sanitizeName(".hidden"))
        assertEquals("", FileSearch.sanitizeName(".."))
        assertEquals("", FileSearch.sanitizeName("***"))
        assertEquals("", FileSearch.sanitizeName("   "))

        // 超长名称截断但保留扩展名
        val long = FileSearch.sanitizeName("长".repeat(130) + ".pdf")
        assertEquals(FileSearch.MAX_NAME, long.length)
        assertTrue(long.endsWith(".pdf"))
        assertTrue(FileSearch.isValidName(long))
        // 超长且没有短扩展名时直接截断
        val longPlain = FileSearch.sanitizeName("字".repeat(200))
        assertEquals(FileSearch.MAX_NAME, longPlain.length)
    }

    @Test
    fun normalizesFolderPaths() {
        assertEquals("", FileSearch.normalizeFolder(""))
        assertEquals("", FileSearch.normalizeFolder("   "))
        assertEquals("", FileSearch.normalizeFolder("根目录"))
        assertEquals("", FileSearch.normalizeFolder("根"))
        assertEquals("", FileSearch.normalizeFolder("ROOT"))
        assertEquals("", FileSearch.normalizeFolder("/"))

        assertEquals("工作", FileSearch.normalizeFolder(" 工作 "))
        assertEquals("工作/财务", FileSearch.normalizeFolder("/工作//财务/"))
        assertEquals("工作/财务", FileSearch.normalizeFolder("工作\\财务"))
        assertEquals("工作/财务", FileSearch.normalizeFolder("工作/./财务/../"))
        assertEquals("工_作/合_同", FileSearch.normalizeFolder("工:作/合?同"))

        // 每段最多 30 字
        val longSeg = FileSearch.normalizeFolder("字".repeat(40))
        assertEquals(FileSearch.MAX_FOLDER_SEGMENT, longSeg.length)
        // 最多 5 级
        assertEquals("a/b/c/d/e", FileSearch.normalizeFolder("a/b/c/d/e/f/g"))
        // 总长不超过 100 字（每段 30 字时只能放下 3 段：30+1+30+1+30 = 92）
        val deep = FileSearch.normalizeFolder(List(4) { "段".repeat(30) }.joinToString("/"))
        assertEquals(92, deep.length)
        assertTrue(deep.length <= FileSearch.MAX_FOLDER)
    }

    @Test
    fun folderNavigationHelpers() {
        assertEquals("根目录", FileSearch.folderLabel(""))
        assertEquals("工作/合同", FileSearch.folderLabel("工作/合同"))

        assertEquals("", FileSearch.parentFolder(""))
        assertEquals("", FileSearch.parentFolder("工作"))
        assertEquals("工作", FileSearch.parentFolder("工作/合同"))
        assertEquals("工作/合同", FileSearch.parentFolder("工作/合同/2026"))

        assertEquals("", FileSearch.childName("", ""))
        assertEquals("工作", FileSearch.childName("工作", ""))
        assertEquals("合同", FileSearch.childName("工作/合同", "工作"))
        assertEquals("合同", FileSearch.childName("工作/合同/2026", "工作"))
        assertEquals("", FileSearch.childName("工作", "工作"))
        assertEquals("", FileSearch.childName("个人/照片", "工作"))

        // base 为空表示不限文件夹（根目录视图下的「全部」范围）
        assertTrue(FileSearch.inFolder("", ""))
        assertTrue(FileSearch.inFolder("工作/合同", ""))
        assertTrue(FileSearch.inFolder("工作", "工作"))
        assertTrue(FileSearch.inFolder("工作/合同", "工作"))
        assertFalse(FileSearch.inFolder("工作区", "工作"))
        assertFalse(FileSearch.inFolder("", "工作"))
    }

    @Test
    fun infersTypeLabelsFromExtensionAndMime() {
        assertEquals("PDF", FileSearch.typeLabel("report.PDF", "application/pdf"))
        assertEquals("文档", FileSearch.typeLabel("方案.docx", ""))
        assertEquals("表格", FileSearch.typeLabel("预算.xlsx", ""))
        assertEquals("表格", FileSearch.typeLabel("名单.csv", "text/csv"))
        assertEquals("演示文稿", FileSearch.typeLabel("汇报.pptx", ""))
        assertEquals("文本", FileSearch.typeLabel("说明.md", ""))
        assertEquals("图片", FileSearch.typeLabel("a.heic", "image/heic"))
        assertEquals("图片", FileSearch.typeLabel("无名", "image/png"))
        assertEquals("视频", FileSearch.typeLabel("clip.mp4", ""))
        assertEquals("音频", FileSearch.typeLabel("song.flac", ""))
        assertEquals("压缩包", FileSearch.typeLabel("备份.zip", ""))
        assertEquals("安装包", FileSearch.typeLabel("app.apk", ""))
        assertEquals("代码", FileSearch.typeLabel("Main.kt", ""))
        assertEquals("文件", FileSearch.typeLabel("data.bin", "application/octet-stream"))
        assertEquals("文件", FileSearch.typeLabel("无扩展名", ""))
    }

    // ---------------- 倒排索引与检索 ----------------

    @Test
    fun indexesNameFolderAndTypeAndSearchesAllThree() {
        val index = FileSearch.build(
            listOf(
                meta("f-1", "2026预算表.xlsx", folder = "工作/财务"),
                meta("f-2", "旅行清单.md", folder = "个人"),
                meta("f-3", "合同扫描件.pdf", folder = "工作"),
                meta("f-4", "annual-report.pdf", folder = "工作/财务")
            ),
            now = 10L
        )
        assertEquals(FileSearch.INDEX_VERSION, index.version)
        assertEquals(10L, index.updatedAt)

        // 文件名关键词
        assertEquals(listOf("f-1"), FileSearch.search(index, "预算").map { it.fileId })
        // 文件夹关键词
        assertEquals(setOf("f-1", "f-4"), FileSearch.search(index, "财务").map { it.fileId }.toSet())
        // 类型标签
        assertEquals(setOf("f-3", "f-4"), FileSearch.search(index, "PDF").map { it.fileId }.toSet())
        assertEquals(listOf("f-2"), FileSearch.search(index, "文本").map { it.fileId })
        // 英文大小写不敏感
        assertEquals(listOf("f-4"), FileSearch.search(index, "REPORT").map { it.fileId })
        // 没有命中 / 空查询
        assertTrue(FileSearch.search(index, "不存在的词").isEmpty())
        assertTrue(FileSearch.search(index, "   ").isEmpty())
    }

    @Test
    fun ranksByScoreThenFileId() {
        val index = FileSearch.build(
            listOf(
                meta("f-b", "预算.xlsx", updatedAt = 500L),
                meta("f-a", "预算.pdf", updatedAt = 100L),
                meta("f-c", "预算表.xlsx", updatedAt = 50L),
                meta("f-d", "报销单.docx", updatedAt = 600L)
            ),
            now = 10L
        )
        // 「预算表」全文命中（预算 + 算表 两个双字词元）得分高于只含「预算」的文件
        val hits = FileSearch.search(index, "预算表")
        assertEquals(listOf("f-c", "f-a", "f-b"), hits.map { it.fileId })
        assertEquals(4, hits.first().score)
        assertEquals(2, hits[1].score)
        assertTrue(hits.first().matchedTokens.containsAll(listOf("预算", "算表")))

        // 同分按 fileId 升序
        val tie = FileSearch.search(index, "预算")
        assertEquals(listOf("f-a", "f-b", "f-c"), tie.map { it.fileId })
        // 仅权重 2 词元生效：单字「算」只在没有双字词元时匹配
        assertTrue(FileSearch.search(index, "算").map { it.fileId }.containsAll(listOf("f-a", "f-b", "f-c")))
        assertFalse(FileSearch.search(index, "算表").any { it.fileId == "f-d" })
    }

    @Test
    fun renameAndMoveClearStaleTokens() {
        val original = meta("f-1", "预算表.xlsx", folder = "工作/财务")
        var index = FileSearch.build(listOf(original), now = 10L)
        assertEquals(listOf("f-1"), FileSearch.search(index, "预算").map { it.fileId })

        // 改名：旧文件名不再命中
        index = FileSearch.upsert(index, original.copy(name = "报销单.docx", updatedAt = 200L), now = 20L)
        assertTrue(FileSearch.search(index, "预算").isEmpty())
        assertEquals(listOf("f-1"), FileSearch.search(index, "报销").map { it.fileId })
        // 旧词元已从 postings 清除（tokensByFile 与 postings 一致）
        assertFalse(index.postings.containsKey("预算"))
        assertEquals(index.postings.filterValues { "f-1" in it }.keys.toSet(), index.tokensByFile["f-1"]?.toSet())

        // 移动文件夹：旧文件夹不再命中
        index = FileSearch.upsert(index, original.copy(name = "报销单.docx", folder = "个人/票据", updatedAt = 300L), now = 30L)
        assertTrue(FileSearch.search(index, "财务").isEmpty())
        assertEquals(listOf("f-1"), FileSearch.search(index, "票据").map { it.fileId })
        assertEquals(30L, index.updatedAt)

        // 相同内容重复 upsert 不会重复累积
        val again = FileSearch.upsert(index, original.copy(name = "报销单.docx", folder = "个人/票据"), now = 40L)
        assertEquals(index.postings, again.postings)
        assertEquals(index.tokensByFile, again.tokensByFile)
    }

    @Test
    fun trashedFilesLeaveIndexAndRestoringReAdds() {
        val active = meta("f-1", "合同扫描件.pdf", folder = "工作")
        val other = meta("f-2", "报销单.docx", folder = "工作")
        var index = FileSearch.build(listOf(active, other), now = 10L)

        // 移入回收站：搜索不再命中
        index = FileSearch.upsert(index, active.copy(deletedAt = 9_000L), now = 20L)
        assertTrue(FileSearch.search(index, "合同").isEmpty())
        assertFalse(index.tokensByFile.containsKey("f-1"))
        assertEquals(listOf("f-2"), FileSearch.search(index, "工作").map { it.fileId })

        // build 也跳过回收站文件
        val rebuilt = FileSearch.build(listOf(active.copy(deletedAt = 9_000L), other), now = 30L)
        assertEquals(index.postings.keys, rebuilt.postings.keys)
        assertTrue(FileSearch.search(rebuilt, "合同").isEmpty())

        // 从回收站恢复：重新进入索引
        index = FileSearch.upsert(index, active, now = 40L)
        assertEquals(listOf("f-1"), FileSearch.search(index, "合同").map { it.fileId })

        // 永久删除
        index = FileSearch.remove(index, "f-1", now = 50L)
        assertTrue(FileSearch.search(index, "合同").isEmpty())
        assertNull(index.tokensByFile["f-1"])
        assertEquals(50L, index.updatedAt)
    }

    @Test
    fun aiSummaryAndAutoTagsAreIndexedAndClearedOnUpsert() {
        val base = meta("f-1", "报销制度.docx", folder = "财务").copy(
            aiSummary = "差旅住宿标准与报销审批流程",
            aiTags = listOf("报销", "差旅"),
            aiSummaryAt = 500L,
            aiModel = "Qwen3.5-0.8B-Q4_K_M"
        )
        var index = FileSearch.build(listOf(base), now = 10L)
        assertEquals(listOf("f-1"), FileSearch.search(index, "住宿标准").map { it.fileId })
        assertEquals(listOf("f-1"), FileSearch.search(index, "审批流程").map { it.fileId })
        assertEquals(listOf("f-1"), FileSearch.search(index, "差旅").map { it.fileId })
        assertEquals(listOf("f-1"), FileSearch.search(index, "报销").map { it.fileId })

        // 改名不影响 AI 摘要 / 标签的检索能力
        index = FileSearch.upsert(index, base.copy(name = "制度.docx"), now = 20L)
        assertEquals(listOf("f-1"), FileSearch.search(index, "住宿").map { it.fileId })

        // 清空 AI 字段后旧词元被清除
        index = FileSearch.upsert(index, base.copy(name = "制度.docx", aiSummary = "", aiTags = emptyList()), now = 30L)
        assertTrue(FileSearch.search(index, "住宿").isEmpty())
        assertTrue(FileSearch.search(index, "差旅").isEmpty())
        assertTrue(index.postings.keys.none { it == "住宿" || it == "差旅" })
    }

    @Test
    fun queryIsCappedAndBlankResultsAreEmpty() {
        val index = FileSearch.build(listOf(meta("f-1", "预算表.xlsx")), now = 10L)
        assertTrue(index.postings.isNotEmpty())
        assertTrue(FileSearch.search(index, "").isEmpty())
        assertTrue(FileSearch.search(index, "    ").isEmpty())
        // 超长查询被截断到 60 字内（保留开头的「预算」），不会抛异常
        assertTrue(FileSearch.search(index, "预算" + "的".repeat(200)).isNotEmpty())
        val empty = FileSearch.build(emptyList(), now = 5L)
        assertTrue(empty.postings.isEmpty())
        assertTrue(FileSearch.search(empty, "预算").isEmpty())
    }
}
