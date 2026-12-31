package com.vaultguard.app.core.rag

import com.vaultguard.app.core.ai.video.VideoSegment
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.model.CustomField
import com.vaultguard.app.core.model.FieldKind
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaKind
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.VaultItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeCorpusTest {

    private fun note(
        id: String = "n-1",
        title: String = "周三复盘",
        content: String = "下周三前完成排期调整，周五前同步给团队。",
        tags: List<String> = listOf("工作"),
        updatedAt: Long = 200L,
        deletedAt: Long = 0L
    ) = Note(id = id, title = title, content = content, tags = tags, updatedAt = updatedAt, deletedAt = deletedAt)

    private fun file(
        id: String = "f-1",
        name: String = "预算表.xlsx",
        folder: String = "工作/财务",
        mime: String = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        updatedAt: Long = 300L,
        deletedAt: Long = 0L
    ) = FileMeta(id = id, name = name, folder = folder, mime = mime, size = 1_024L, addedAt = 100L, updatedAt = updatedAt, deletedAt = deletedAt)

    @Test
    fun noteDocsSplitLongContentWithOverlapAndCap() {
        val content = "第一段内容。".repeat(300) // 1800 字
        val docs = KnowledgeCorpus.noteDocs(note(content = content))
        assertTrue(docs.size in 2..KnowledgeCorpus.MAX_CHUNKS_PER_NOTE)
        assertEquals(listOf(0, 1), docs.take(2).map { it.chunkIndex })
        assertTrue(docs.all { it.kind == KnowledgeKind.NOTE && it.refId == "n-1" && it.title == "周三复盘" })
        assertTrue(docs.all { it.text.length <= KnowledgeCorpus.CHUNK_CHARS })
        assertTrue(docs.all { it.tags == listOf("工作") && it.updatedAt == 200L })
        // 块间有重叠：上一块的尾部 40 字出现在下一块开头
        assertEquals(docs[0].text.takeLast(KnowledgeCorpus.CHUNK_OVERLAP), docs[1].text.take(KnowledgeCorpus.CHUNK_OVERLAP))
        // 每块内容都能在原文里找到
        assertTrue(docs.all { content.contains(it.text) })
        // 片段 id 带块序号
        assertEquals("note:n-1:0", docs[0].id)
        assertEquals("note:n-1:1", docs[1].id)
    }

    @Test
    fun noteChunksBreakAtSentenceBoundaryWhenPossible() {
        // 前 100 字一句，随后长句：第一块应在窗口 60% 之后的句号 / 逗号处断开，而不是硬切
        val content = "甲".repeat(150) + "。" + "乙".repeat(200) + "。"
        val docs = KnowledgeCorpus.noteDocs(note(content = content))
        assertTrue(docs.first().text.endsWith("。"))
        assertTrue(docs.first().text.length <= KnowledgeCorpus.CHUNK_CHARS)
    }

    @Test
    fun noteDocsHandleEmptyContentAndUntitledNotes() {
        val docs = KnowledgeCorpus.noteDocs(note(title = "", content = ""))
        assertEquals(1, docs.size)
        assertEquals("未命名笔记", docs[0].title)
        assertEquals("", docs[0].text)
        assertEquals("note:n-1:0", docs[0].id)
    }

    @Test
    fun fileDocIndexesNameTypeAndFolder() {
        val doc = KnowledgeCorpus.fileDoc(file())
        assertEquals(KnowledgeKind.FILE, doc.kind)
        assertEquals("f-1", doc.refId)
        assertEquals("预算表.xlsx", doc.title)
        assertEquals("工作/财务", doc.folder)
        assertEquals("类型：表格；所在文件夹：工作/财务", doc.text)
        assertEquals(300L, doc.updatedAt)

        val rootDoc = KnowledgeCorpus.fileDoc(file(name = "清单.md", folder = "", mime = "text/markdown"))
        assertEquals("类型：文本；所在文件夹：根目录", rootDoc.text)
        assertEquals("", rootDoc.folder)
        // 无文件名时用占位标题，不生成空标题
        assertEquals("未命名文件", KnowledgeCorpus.fileDoc(file(name = "")).title)
    }

    @Test
    fun accountTextExcludesSecretsPasswordsCardNumbersIdNumbersAndOtpSecrets() {
        val item = VaultItem(
            id = "a-1",
            type = ItemType.PASSWORD,
            title = "GitHub",
            username = "demo_user",
            password = "SuperSecret123!",
            url = "https://www.example.net",
            note = "工作用账号，恢复码备注",
            cardNumber = "6222021234567890123",
            idNumber = "110101199001011234",
            otpSecret = "JBSWY3DPEHPK3PXP",
            tags = listOf("开发"),
            customFields = listOf(
                CustomField("恢复码", "K-123456", FieldKind.TEXT),
                CustomField("PIN", "654321", FieldKind.SECRET)
            )
        )
        val text = KnowledgeCorpus.accountText(item)
        assertTrue(text.contains("demo_user"))
        assertTrue(text.contains("https://www.example.net"))
        assertTrue(text.contains("工作用账号"))
        assertTrue(text.contains("恢复码：K-123456"))
        assertTrue(text.contains("卡号尾号：0123"))
        assertTrue(text.contains("账号密码"))
        // 敏感值一律不得进入语料
        assertFalse(text.contains("SuperSecret123!"))
        assertFalse(text.contains("654321"))
        assertFalse(text.contains("110101199001011234"))
        assertFalse(text.contains("6222021234567890123"))
        assertFalse(text.contains("JBSWY3DPEHPK3PXP"))

        val doc = KnowledgeCorpus.accountDoc(item)
        assertNotNull(doc)
        doc!!
        assertEquals(KnowledgeKind.ACCOUNT, doc.kind)
        assertEquals("GitHub", doc.title)
        assertEquals("a-1", doc.refId)
        assertEquals(listOf("开发"), doc.tags)
        assertEquals(text, doc.text)
    }

    @Test
    fun accountTitlesFallBackByItemTypeAndSecureNotesAreSkipped() {
        assertEquals(
            "招商银行",
            KnowledgeCorpus.accountDoc(
                VaultItem(type = ItemType.CARD, bankName = "招商银行", cardNumber = "6222021234567890123")
            )!!.title
        )
        assertEquals(
            "张三",
            KnowledgeCorpus.accountDoc(
                VaultItem(type = ItemType.IDENTITY, realName = "张三", identityOwner = "本人", idNumber = "110101199001011234")
            )!!.title
        )
        val otp = VaultItem(type = ItemType.OTP, otpIssuer = "示例银行", otpAccount = "demo@example.com", otpSecret = "JBSWY3DPEHPK3PXP")
        val otpDoc = KnowledgeCorpus.accountDoc(otp)!!
        assertEquals("示例银行", otpDoc.title)
        assertTrue(otpDoc.text.contains("demo@example.com"))
        assertFalse(otpDoc.text.contains("JBSWY3DPEHPK3PXP"))

        val custom = KnowledgeCorpus.accountDoc(VaultItem(type = ItemType.CUSTOM, title = "", note = "随手记的备注"))!!
        assertEquals("自定义", custom.title)
        assertTrue(custom.text.contains("随手记的备注"))

        // 安全笔记与敏感字段覆盖的 OTP 旧条目规则：安全笔记不入语料
        assertNull(KnowledgeCorpus.accountDoc(VaultItem(type = ItemType.SECURE_NOTE, title = "隐藏笔记", note = "秘密")))
    }

    @Test
    fun mediaDocIncludesCaptionTagsAlbumAndVideoSegments() {
        val photo = MediaEntry(
            id = "m-1",
            name = "IMG_0001.jpg",
            mime = "image/jpeg",
            size = 2_048L,
            addedAt = 100L,
            aiCaption = "海边日落下的两个人影",
            aiTags = listOf("日落", "海边"),
            aiCategory = "风景",
            aiAnalyzedAt = 250L,
            tags = listOf("旅行", "日落"),
            album = "假期"
        )
        val doc = KnowledgeCorpus.mediaDoc(photo)!!
        assertEquals(KnowledgeKind.MEDIA, doc.kind)
        assertEquals("m-1", doc.refId)
        assertEquals("IMG_0001.jpg", doc.title)
        assertEquals(250L, doc.updatedAt)
        assertEquals(listOf("旅行", "日落", "海边"), doc.tags)
        assertTrue(doc.text.startsWith("照片"))
        assertTrue(doc.text.contains("相册：假期"))
        assertTrue(doc.text.contains("描述：海边日落下的两个人影"))
        assertTrue(doc.text.contains("类别：风景"))
        assertTrue(doc.text.contains("标签：旅行、日落、海边"))

        val video = MediaEntry(
            id = "v-1",
            name = "",
            mime = "video/mp4",
            kind = MediaKind.VIDEO,
            durationMs = 120_000L,
            addedAt = 50L
        )
        val index = VideoSegmentIndex(
            videoId = "v-1",
            durationMs = 120_000L,
            segments = listOf(
                VideoSegment(tMs = 0L, desc = "厨房做饭", tags = listOf("做饭")),
                VideoSegment(tMs = 60_000L, desc = "客厅休息", tags = emptyList())
            )
        )
        val videoDoc = KnowledgeCorpus.mediaDoc(video, index)!!
        assertEquals("视频", videoDoc.title)
        assertTrue(videoDoc.text.startsWith("视频"))
        assertTrue(videoDoc.text.contains("片段：00:00 厨房做饭（做饭）；01:00 客厅休息"))
    }

    @Test
    fun mediaDocAndBuildSkipTrashedNoteImagesAndOverlongText() {
        val trashed = MediaEntry(id = "m-trash", name = "旧照片.jpg", mime = "image/jpeg", deletedAt = 5L)
        assertNull(KnowledgeCorpus.mediaDoc(trashed))
        val noteImage = MediaEntry(id = "m-note", name = "备注图.jpg", mime = "image/jpeg", ownerItemId = "a-1")
        assertNull(KnowledgeCorpus.mediaDoc(noteImage))

        val longCaption = MediaEntry(
            id = "m-long",
            name = "长描述.jpg",
            mime = "image/jpeg",
            aiCaption = "很长的描述".repeat(200),
            aiTags = List(30) { "标签$it" }
        )
        val longDoc = KnowledgeCorpus.mediaDoc(longCaption)!!
        assertTrue(longDoc.text.length <= KnowledgeCorpus.MAX_MEDIA_TEXT)

        val docs = KnowledgeCorpus.build(
            items = listOf(
                VaultItem(id = "a-1", type = ItemType.PASSWORD, title = "GitHub", username = "demo_user"),
                VaultItem(id = "a-hidden", type = ItemType.SECURE_NOTE, title = "隐藏", note = "秘密")
            ),
            notes = listOf(note(id = "n-1"), note(id = "n-trash", deletedAt = 9L)),
            files = listOf(file(id = "f-1"), file(id = "f-trash", deletedAt = 9L)),
            media = listOf(
                MediaEntry(id = "m-1", name = "照片.jpg", mime = "image/jpeg", aiCaption = "日落"),
                trashed,
                noteImage
            ),
            videoIndexes = emptyMap()
        )
        assertEquals(
            listOf("note:n-1:0", "file:f-1", "account:a-1", "media:m-1"),
            docs.map { it.id }
        )
        assertEquals(
            listOf(KnowledgeKind.NOTE, KnowledgeKind.FILE, KnowledgeKind.ACCOUNT, KnowledgeKind.MEDIA),
            docs.map { it.kind }
        )
        assertTrue(docs.none { it.refId.contains("trash") || it.refId == "a-hidden" || it.id == "media:m-note" })
    }

    @Test
    fun fileDocsChunkExtractedTextAndFallBackToMetadataWhenEmpty() {
        val meta = file(id = "f-1", name = "报销制度.docx", folder = "财务")
        val content = "出差住宿标准：一线城市每晚不超过五百元。".repeat(60)
        val docs = KnowledgeCorpus.fileDocs(meta, content)
        assertTrue(docs.size in 2..KnowledgeCorpus.MAX_CHUNKS_PER_FILE)
        assertEquals("file:f-1:0", docs.first().id)
        assertTrue(docs.all { it.kind == KnowledgeKind.FILE && it.refId == "f-1" && it.title == "报销制度.docx" && it.folder == "财务" })
        assertTrue(docs.all { it.text.length <= KnowledgeCorpus.CHUNK_CHARS })
        assertTrue(docs.first().text.contains("出差住宿标准"))
        assertEquals(listOf(0, 1), docs.take(2).map { it.chunkIndex })

        // 没有正文时退回单条元数据文档（保持 id 与既有语料兼容）
        val plain = KnowledgeCorpus.fileDocs(meta, "   ")
        assertEquals(1, plain.size)
        assertEquals("file:f-1", plain.single().id)
        assertTrue(plain.single().text.contains("类型："))
    }

    @Test
    fun noteAndFileDocsIncludeAiSummaryAndAutoTags() {
        val noteWithAi = note(id = "n-ai", title = "差旅说明", content = "正文从略。", tags = listOf("工作"))
            .copy(aiSummary = "说明差旅住宿标准与审批要求", aiTags = listOf("报销", "工作"))
        val noteDocs = KnowledgeCorpus.noteDocs(noteWithAi)
        assertEquals(1, noteDocs.size)
        assertTrue(noteDocs.first().text.startsWith("摘要：说明差旅住宿标准与审批要求\n"))
        assertTrue(noteDocs.first().text.contains("正文从略。"))
        assertEquals(listOf("工作", "报销"), noteDocs.first().tags)

        val fileWithAi = file(id = "f-ai", name = "报销制度.docx", folder = "财务").copy(
            aiSummary = "一线城市每晚住宿不超过五百元",
            aiTags = listOf("差旅", "报销")
        )
        val fileDocs = KnowledgeCorpus.fileDocs(fileWithAi, "详细条款：住宿标准见附表。")
        assertTrue(fileDocs.first().text.startsWith("摘要：一线城市每晚住宿不超过五百元\n"))
        assertTrue(fileDocs.first().text.contains("详细条款"))
        assertEquals(listOf("差旅", "报销"), fileDocs.first().tags)

        // 仅有元数据时也带上摘要 / 标签；没有摘要标签时文本保持旧格式（兼容既有断言）
        val metaDoc = KnowledgeCorpus.fileDoc(fileWithAi)
        assertEquals(
            "类型：文档；所在文件夹：财务；摘要：一线城市每晚住宿不超过五百元；标签：差旅、报销",
            metaDoc.text
        )
        assertEquals(listOf("差旅", "报销"), metaDoc.tags)
        assertEquals(
            "类型：文档；所在文件夹：财务",
            KnowledgeCorpus.fileDoc(fileWithAi.copy(aiSummary = "", aiTags = emptyList())).text
        )
    }

    @Test
    fun buildIncludesExtractedFileTextAndSkipsTrashedFiles() {
        val active = file(id = "f-1", name = "README.md", folder = "工作")
        val trashed = file(id = "f-trash", name = "旧.md", deletedAt = 9L)
        val docs = KnowledgeCorpus.build(
            items = emptyList(),
            notes = emptyList(),
            files = listOf(active, trashed),
            media = emptyList(),
            fileTexts = mapOf(
                "f-1" to "部署说明：先导入模型，再打开设置页自检。",
                "f-trash" to "回收站里的文件内容不应进入语料"
            )
        )
        assertEquals(listOf("file:f-1:0"), docs.map { it.id })
        assertEquals(KnowledgeKind.FILE, docs.single().kind)
        assertTrue(docs.single().text.contains("部署说明"))
        assertTrue(docs.none { it.text.contains("回收站里的文件内容") })
    }
}
