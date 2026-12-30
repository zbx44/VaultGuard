package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.ArgValue
import com.vaultguard.app.core.model.FileMeta
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolExecutorTest {

    private val password = "S3cret!Pass#2026"

    private fun setup(autoApproveLowRisk: () -> Boolean = { false }): Triple<ToolExecutor, FakeVaultService, InMemoryAuditLog> {
        val service = FakeVaultService().apply {
            accounts.add(
                AccountCard(
                    id = "item-1",
                    typeLabel = "账号密码",
                    title = "GitHub",
                    subtitle = "octocat",
                    fields = listOf(
                        AccountField("用户名", "octocat"),
                        AccountField("密码", password, secret = true),
                        AccountField("网址", "https://github.com")
                    ),
                    note = "工作账号",
                    tags = listOf("工作")
                )
            )
            media.add(
                MediaSummary(
                    id = "m-1",
                    name = "身份证正面.jpg",
                    isVideo = false,
                    size = 1024,
                    addedAt = 1000L,
                    tags = listOf("证件")
                )
            )
            media.add(MediaSummary(id = "m-2", name = "旅行.mp4", isVideo = true, durationMs = 5000, tags = listOf("旅行")))
            files.add(FileMeta(id = "f-1", name = "预算表.xlsx", folder = "工作", updatedAt = 1000L))
        }
        val audit = InMemoryAuditLog()
        var now = 1_000_000L
        var seq = 0
        val executor = ToolExecutor(
            registry = ToolRegistry.createDefault(),
            service = service,
            audit = audit,
            clock = { now },
            newId = { "confirm-${++seq}" },
            autoApproveLowRisk = autoApproveLowRisk
        )
        // 供测试推进时间
        return Triple(executor, service, audit)
    }

    @Test
    fun readOnlyToolReturnsCardDirectlyWithoutPendingAndWritesAudit() = runTest {
        val (executor, service, audit) = setup()
        val out = executor.invoke("search_accounts", ActionArgs(query = "git"), AuditActor.AI)
        assertTrue(out.ok)
        assertNull(out.pending)
        val card = out.uiView as ResultCardData.Accounts
        assertEquals(1, card.accounts.size)
        assertEquals(password, card.accounts.first().fields.first { it.label == "密码" }.value)
        // modelView 不含密码
        assertFalse(out.modelView.contains(password))
        assertTrue(out.modelView.contains("GitHub"))
        // 文本也不含密码
        assertFalse(out.text.contains(password))
        assertEquals(1, service.accountQueries.size)

        val entries = audit.recent(10)
        assertEquals(1, entries.size)
        val entry = entries.first()
        assertEquals(AuditActor.AI, entry.actor)
        assertEquals("search_accounts", entry.tool)
        assertEquals("execute", entry.action)
        assertEquals("ok", entry.result)
        assertFalse(entry.argsSummary.contains(password))
    }

    @Test
    fun searchMediaReturnsMediaCardAndAudit() = runTest {
        val (executor, _, audit) = setup()
        val out = executor.invoke("search_media", ActionArgs(mediaType = "video"), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Media
        assertEquals(listOf("m-2"), card.items.map { it.id })
        assertTrue(out.modelView.contains("旅行.mp4"))
        val entry = audit.recent(1).first()
        assertEquals("search_media", entry.tool)
        assertEquals("execute", entry.action)
    }

    @Test
    fun writeToolOnlyPreparesPendingActionAndDoesNotExecute() = runTest {
        val (executor, service, audit) = setup()
        val out = executor.invoke(
            "update_tags",
            ActionArgs(mediaIds = listOf("m-1"), add = listOf("旅行"), remove = listOf("证件")),
            AuditActor.AI
        )
        assertTrue(out.ok)
        assertNotNull(out.pending)
        assertNull(out.uiView)
        assertTrue(service.updateTagsCalls.isEmpty())
        assertEquals(listOf("证件"), service.media.first().tags)
        val pending = out.pending!!
        assertEquals("update_tags", pending.tool)
        assertTrue(pending.reversible)
        assertTrue(pending.summary.contains("添加标签"))
        assertTrue(pending.affectedLabels.contains("身份证正面.jpg"))

        val entry = audit.recent(1).first()
        assertEquals("prepare", entry.action)
        assertEquals("pending_confirm", entry.result)
        assertEquals(pending.confirmationId, entry.confirmationId)
    }

    @Test
    fun confirmExecutesWriteOnceAndWritesAudit() = runTest {
        val (executor, service, audit) = setup()
        val prepared = executor.invoke(
            "update_tags",
            ActionArgs(mediaIds = listOf("m-1"), add = listOf("旅行"), remove = listOf("证件")),
            AuditActor.AI
        ).pending!!
        val out = executor.confirm(prepared.confirmationId, AuditActor.MANUAL)
        assertTrue(out.ok)
        val done = out.uiView as ResultCardData.WriteDone
        assertEquals(1, done.changed)
        assertEquals(1, service.updateTagsCalls.size)
        assertEquals(listOf("旅行"), service.media.first { it.id == "m-1" }.tags)

        val entries = audit.recent(10)
        assertEquals(2, entries.size)
        val confirmEntry = entries.first()
        assertEquals(AuditActor.MANUAL, confirmEntry.actor)
        assertEquals("confirm", confirmEntry.action)
        assertEquals("ok", confirmEntry.result)
        assertEquals(prepared.confirmationId, confirmEntry.confirmationId)

        // 确认一次性：再次 confirm 失效，不会重复执行
        val again = executor.confirm(prepared.confirmationId)
        assertFalse(again.ok)
        assertTrue(again.error!!.contains("失效"))
        assertEquals(1, service.updateTagsCalls.size)
    }

    @Test
    fun cancelDoesNotExecuteAndConfirmAfterCancelFails() = runTest {
        val (executor, service, audit) = setup()
        val prepared = executor.invoke(
            "trash_media",
            ActionArgs(mediaIds = listOf("m-1")),
            AuditActor.MANUAL
        ).pending!!
        assertTrue(executor.cancel(prepared.confirmationId, AuditActor.MANUAL))
        assertTrue(service.trashCalls.isEmpty())
        assertEquals(2, service.media.size)
        val entry = audit.recent(1).first()
        assertEquals("cancel", entry.action)
        assertEquals("cancelled", entry.result)
        val confirm = executor.confirm(prepared.confirmationId)
        assertFalse(confirm.ok)
        assertTrue(service.trashCalls.isEmpty())
    }

    @Test
    fun expiredPendingActionIsRejectedWithoutExecution() = runTest {
        val service = FakeVaultService()
        service.media.add(MediaSummary(id = "m-1", name = "a.jpg", isVideo = false))
        val audit = InMemoryAuditLog()
        var now = 1_000L
        val executor = ToolExecutor(
            registry = ToolRegistry.createDefault(),
            service = service,
            audit = audit,
            clock = { now },
            newId = { "c-1" },
            pendingTtlMs = 100L
        )
        val pending = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("x")), AuditActor.AI).pending!!
        now = 2_000L
        val out = executor.confirm(pending.confirmationId)
        assertFalse(out.ok)
        assertTrue(out.error!!.contains("过期"))
        assertTrue(service.updateTagsCalls.isEmpty())
        assertEquals("expired", audit.recent(1).first().result)
    }

    @Test
    fun invalidArgumentsAreRejectedBeforeExecutionAndAudited() = runTest {
        val (executor, service, audit) = setup()
        val out = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1")), AuditActor.AI)
        assertFalse(out.ok)
        assertTrue(out.error!!.contains("参数不合法"))
        assertTrue(service.updateTagsCalls.isEmpty())
        val entry = audit.recent(1).first()
        assertEquals("invoke", entry.action)
        assertTrue(entry.result.startsWith("invalid:"))

        val unknown = executor.invoke("delete_vault", ActionArgs(), AuditActor.AI)
        assertFalse(unknown.ok)
        assertTrue(unknown.error!!.contains("未知工具"))
    }

    @Test
    fun trashAndAlbumToolsRequireConfirmationThenExecute() = runTest {
        val (executor, service, _) = setup()
        val albumOut = executor.invoke("add_to_album", ActionArgs(mediaIds = listOf("m-1"), album = "证件"), AuditActor.MANUAL)
        assertNotNull(albumOut.pending)
        assertTrue(albumOut.pending!!.summary.contains("加入相册「证件」"))
        assertTrue(service.albumCalls.isEmpty())
        val albumDone = executor.confirm(albumOut.pending!!.confirmationId)
        assertTrue(albumDone.ok)
        assertEquals("证件", service.media.first { it.id == "m-1" }.album)

        val trashOut = executor.invoke("trash_media", ActionArgs(mediaIds = listOf("m-2")), AuditActor.MANUAL)
        assertNotNull(trashOut.pending)
        assertTrue(service.trashCalls.isEmpty())
        val trashDone = executor.confirm(trashOut.pending!!.confirmationId)
        assertTrue(trashDone.ok)
        assertEquals(listOf("m-2"), service.removedIds)
    }

    @Test
    fun accountModelViewAndAuditNeverContainPassword() = runTest {
        val (executor, _, audit) = setup()
        val out = executor.invoke("search_accounts", ActionArgs(query = "GitHub"), AuditActor.AI)
        assertFalse(out.modelView.contains(password))
        assertFalse(out.text.contains(password))
        val allAudit = audit.recent(50).joinToString("\n") { "${it.argsSummary}|${it.result}" }
        assertFalse(allAudit.contains(password))
    }

    @Test
    fun createAccountNeedsConfirmationAndNeverLeaksSecrets() = runTest {
        val (executor, service, audit) = setup()
        val args = ActionArgs(
            itemType = "password",
            title = "微信",
            username = "wx_user",
            password = password,
            url = "https://weixin.qq.com"
        )
        val prepared = executor.invoke("create_account", args, AuditActor.AI)
        assertTrue(prepared.ok)
        val pending = prepared.pending!!
        assertTrue(service.createCalls.isEmpty())
        // 确认卡摘要也不显示密码
        assertFalse(pending.summary.contains(password))
        assertTrue(pending.summary.contains("微信"))
        assertTrue(pending.summary.contains("已识别"))

        val done = executor.confirm(pending.confirmationId, AuditActor.MANUAL)
        assertTrue(done.ok)
        assertEquals(1, service.createCalls.size)
        assertEquals(password, service.createCalls.first().password)
        assertNotNull(done.createdId)
        val card = done.uiView as ResultCardData.Accounts
        assertEquals("微信", card.accounts.first().title)
        assertTrue(card.accounts.first().fields.any { it.label == "密码" && it.value == password && it.secret })
        assertFalse(done.modelView.contains(password))
        assertFalse(done.text.contains(password))
        assertFalse(done.text.contains("wx_user"))
        val allAudit = audit.recent(50).joinToString("\n") { "${it.argsSummary}|${it.result}|${it.objectIds}" }
        assertFalse(allAudit.contains(password))
        assertFalse(allAudit.contains("wx_user"))
        assertTrue(audit.recent(1).first().objectIds.contains(done.createdId!!))
    }

    /** 仅用于验证 spec 驱动能力的假写工具：非媒体参数（noteId/title/content），无内置专用逻辑 */
    private fun registryWithArchiveNote(): ToolRegistry {
        val spec = ToolSpec(
            name = "archive_note",
            description = "归档一条笔记（写操作，必须用户确认后执行）",
            domain = ToolDomain.NOTE,
            keywords = listOf("归档", "笔记"),
            argSchema = mapOf(
                "noteId" to ArgType.STRING,
                "title" to ArgType.STRING,
                "content" to ArgType.STRING
            ),
            readOnly = false,
            needConfirm = true,
            plannerVisible = false,
            stage = ToolStage.EXECUTE,
            argMaxLengths = mapOf("title" to 80, "content" to 5000),
            allowPathLikeArgs = setOf("content"),
            requiredArgs = listOf("noteId"),
            auditExcludedArgs = setOf("content"),
            resolveTargets = { args, _ ->
                listOf(ToolTarget(args.text("noteId").orEmpty(), args.text("title").orEmpty()))
            },
            confirmSummary = { _, targets -> "归档笔记「${targets.first().label}」" },
            execute = { args, _ ->
                val noteId = args.text("noteId").orEmpty()
                ToolExecution(
                    modelView = "{\"tool\":\"archive_note\",\"noteId\":\"$noteId\"}",
                    card = ResultCardData.WriteDone("已归档 1 条笔记", listOf(noteId), 1),
                    text = "已归档"
                )
            }
        )
        return ToolRegistry(ToolRegistry.createDefault().all() + spec)
    }

    @Test
    fun genericWriteToolUsesSpecTargetsSummaryAndAuditExclusions() = runTest {
        val service = FakeVaultService()
        val audit = InMemoryAuditLog()
        val executor = ToolExecutor(
            registry = registryWithArchiveNote(),
            service = service,
            audit = audit,
            clock = { 5_000L },
            newId = { "c-note-1" }
        )
        val content = "下周三复盘会议记录。".repeat(30) + " 详见 content://demo/notes"
        val args = ActionArgs(
            extra = mapOf(
                "noteId" to ArgValue.Text("n-1"),
                "title" to ArgValue.Text("会议记录"),
                "content" to ArgValue.Text(content)
            )
        )
        val out = executor.invoke("archive_note", args, AuditActor.AI)
        assertTrue(out.ok)
        val pending = out.pending!!
        assertEquals(listOf("n-1"), pending.affectedIds)
        assertEquals(listOf("会议记录"), pending.affectedLabels)
        assertEquals("归档笔记「会议记录」", pending.summary)
        assertFalse(pending.summary.contains(content))

        val done = executor.confirm(pending.confirmationId, AuditActor.MANUAL)
        assertTrue(done.ok)
        val card = done.uiView as ResultCardData.WriteDone
        assertEquals(listOf("n-1"), card.affectedIds)
        assertEquals(1, card.changed)
        assertEquals("{\"tool\":\"archive_note\",\"noteId\":\"n-1\"}", done.modelView)

        val dump = audit.recent(10).joinToString("\n") { "${it.tool}|${it.action}|${it.argsSummary}|${it.objectIds}|${it.result}" }
        assertTrue(dump.contains("noteId=n-1"))
        assertTrue(dump.contains("title=会议记录"))
        assertFalse("正文不应进入审计摘要", dump.contains("下周三复盘会议记录"))
        assertTrue(audit.recent(1).first().objectIds.contains("n-1"))
    }

    @Test
    fun genericWriteToolRejectsUnregisteredArgsAndMissingRequired() = runTest {
        val service = FakeVaultService()
        val audit = InMemoryAuditLog()
        val executor = ToolExecutor(registryWithArchiveNote(), service, audit)

        val badArg = executor.invoke(
            "archive_note",
            ActionArgs(extra = mapOf("noteId" to ArgValue.Text("n-1"), "path" to ArgValue.Text("/data/x"))),
            AuditActor.AI
        )
        assertFalse(badArg.ok)
        assertTrue(badArg.error!!.contains("不支持参数"))

        val missing = executor.invoke(
            "archive_note",
            ActionArgs(extra = mapOf("title" to ArgValue.Text("会议记录"))),
            AuditActor.AI
        )
        assertFalse(missing.ok)
        assertTrue(missing.error!!.contains("noteId"))
        assertEquals("工具应只在确认后执行，校验失败不应出现 pending", 0, audit.recent(50).count { it.action == "confirm" })
    }

    // ---------------- v1.14.0 低风险免确认 ----------------

    @Test
    fun lowRiskAutoApproveOffByDefaultKeepsConfirmCard() = runTest {
        val (executor, service, audit) = setup()
        val out = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("旅行")), AuditActor.AI)
        assertNotNull(out.pending)
        assertTrue(service.updateTagsCalls.isEmpty())
        assertEquals("prepare", audit.recent(1).first().action)
    }

    @Test
    fun lowRiskAutoApproveExecutesUpdateTagsAlbumAndRenameDirectlyWithAudit() = runTest {
        val (executor, service, audit) = setup { true }

        val tags = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("旅行")), AuditActor.AI)
        assertTrue(tags.ok)
        assertNull(tags.pending)
        val done = tags.uiView as ResultCardData.WriteDone
        assertEquals(1, done.changed)
        assertEquals(listOf("证件", "旅行"), service.media.first { it.id == "m-1" }.tags)
        assertTrue(tags.text.contains("免确认"))
        assertTrue(tags.text.contains("低风险"))

        val album = executor.invoke("add_to_album", ActionArgs(mediaIds = listOf("m-1"), album = "旅行相册"), AuditActor.AI)
        assertTrue(album.ok)
        assertNull(album.pending)
        assertEquals("旅行相册", service.media.first { it.id == "m-1" }.album)

        val renamed = executor.invoke(
            "rename_file",
            ActionArgs(extra = mapOf("fileId" to ArgValue.Text("f-1"), "newName" to ArgValue.Text("年度预算.xlsx"))),
            AuditActor.AI
        )
        assertTrue(renamed.ok)
        assertNull(renamed.pending)
        assertEquals(listOf("f-1" to "年度预算.xlsx"), service.renameFileCalls)
        assertEquals("年度预算.xlsx", service.files.first().name)

        val entries = audit.recent(10).reversed()
        assertEquals(3, entries.size)
        assertTrue(
            entries.all {
                it.action == ToolExecutor.ACTION_AUTO_APPROVE && it.result == "ok" &&
                    it.actor == AuditActor.AI && it.confirmationId == null
            }
        )
        assertEquals("f-1", entries[2].objectIds.first())
        assertEquals("rename_file", entries[2].tool)
    }

    @Test
    fun mediumAndHighRiskWritesStillRequireConfirmationWhenAutoApproveEnabled() = runTest {
        val (executor, service, _) = setup { true }

        val createNote = executor.invoke(
            "create_note",
            ActionArgs(title = "会议记录", extra = mapOf("content" to ArgValue.Text("下周三复盘"))),
            AuditActor.AI
        )
        assertNotNull("create_note 为中风险，仍须确认", createNote.pending)
        assertTrue(service.createNoteCalls.isEmpty())

        val updateNote = executor.invoke(
            "update_note",
            ActionArgs(extra = mapOf("noteId" to ArgValue.Text("n-1"), "content" to ArgValue.Text("新正文"))),
            AuditActor.AI
        )
        assertNotNull("update_note 为中风险，仍须确认", updateNote.pending)
        assertTrue(service.updateNoteCalls.isEmpty())

        val moveFile = executor.invoke(
            "move_file",
            ActionArgs(extra = mapOf("fileId" to ArgValue.Text("f-1"), "folder" to ArgValue.Text("工作"))),
            AuditActor.AI
        )
        assertNotNull("move_file 为中风险，仍须确认", moveFile.pending)
        assertTrue(service.moveFileCalls.isEmpty())

        val deleteNote = executor.invoke(
            "delete_note",
            ActionArgs(extra = mapOf("noteIds" to ArgValue.Items(listOf("n-1")))),
            AuditActor.AI
        )
        assertNotNull("delete_note 为高风险，仍须确认", deleteNote.pending)
        assertTrue(service.trashNoteCalls.isEmpty())

        val deleteFile = executor.invoke(
            "delete_file",
            ActionArgs(extra = mapOf("fileIds" to ArgValue.Items(listOf("f-1")))),
            AuditActor.AI
        )
        assertNotNull("delete_file 为高风险，仍须确认", deleteFile.pending)
        assertTrue(service.trashFileCalls.isEmpty())

        val trash = executor.invoke("trash_media", ActionArgs(mediaIds = listOf("m-2")), AuditActor.AI)
        assertNotNull("trash_media 为高风险，仍须确认", trash.pending)
        assertTrue(service.trashCalls.isEmpty())

        val createAccount = executor.invoke(
            "create_account",
            ActionArgs(itemType = "password", title = "微信", username = "wx_user", password = password),
            AuditActor.AI
        )
        assertNotNull("create_account 为高风险，仍须确认", createAccount.pending)
        assertTrue(service.createCalls.isEmpty())
    }

    @Test
    fun autoApproveFlagIsReadOnEveryInvoke() = runTest {
        var enabled = false
        val (executor, service, _) = setup { enabled }

        val first = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("旅行")), AuditActor.AI)
        assertNotNull(first.pending)
        assertTrue(service.updateTagsCalls.isEmpty())

        enabled = true
        val second = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("旅行")), AuditActor.AI)
        assertTrue(second.ok)
        assertNull(second.pending)
        assertEquals(1, service.updateTagsCalls.size)

        enabled = false
        val third = executor.invoke("update_tags", ActionArgs(mediaIds = listOf("m-1"), remove = listOf("旅行")), AuditActor.AI)
        assertNotNull(third.pending)
        assertEquals(1, service.updateTagsCalls.size)
    }

    @Test
    fun autoApproveFailureReturnsErrorAndAuditsError() = runTest {
        val spec = ToolSpec(
            name = "archive_note",
            description = "归档一条笔记（写操作，必须用户确认后执行）",
            domain = ToolDomain.NOTE,
            keywords = listOf("归档", "笔记"),
            argSchema = mapOf("noteId" to ArgType.STRING),
            readOnly = false,
            needConfirm = true,
            risk = ToolRisk.LOW,
            plannerVisible = false,
            stage = ToolStage.EXECUTE,
            requiredArgs = listOf("noteId"),
            execute = { _, _ -> error("磁盘写入失败") }
        )
        val registry = ToolRegistry(ToolRegistry.createDefault().all() + spec)
        val audit = InMemoryAuditLog()
        val executor = ToolExecutor(registry, FakeVaultService(), audit, autoApproveLowRisk = { true })
        val out = executor.invoke("archive_note", ActionArgs(extra = mapOf("noteId" to ArgValue.Text("n-1"))), AuditActor.AI)
        assertFalse(out.ok)
        assertTrue(out.error!!.contains("执行失败"))
        assertTrue(out.error!!.contains("磁盘写入失败"))
        val entry = audit.recent(1).first()
        assertEquals("archive_note", entry.tool)
        assertEquals(ToolExecutor.ACTION_AUTO_APPROVE, entry.action)
        assertTrue(entry.result.startsWith("error:"))
    }
}
