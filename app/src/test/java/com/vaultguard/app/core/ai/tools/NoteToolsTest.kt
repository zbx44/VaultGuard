package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.ActionDecision
import com.vaultguard.app.core.ai.action.ActionLlm
import com.vaultguard.app.core.ai.action.ActionPlanParser
import com.vaultguard.app.core.ai.action.ActionPlanner
import com.vaultguard.app.core.ai.action.ArgValue
import com.vaultguard.app.core.ai.action.PlanParseResult
import com.vaultguard.app.core.model.Note
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteToolsTest {

    private fun executor(service: FakeVaultService, audit: InMemoryAuditLog = InMemoryAuditLog()): ToolExecutor =
        ToolExecutor(
            registry = ToolRegistry.createDefault(),
            service = service,
            audit = audit,
            clock = { 1_000L },
            newId = { "confirm-1" }
        )

    private fun sampleNote(
        id: String = "note-1",
        title: String = "会议纪要",
        content: String = "周五讨论旅行计划：先订机票，再确认酒店。" +
            "补充说明与待办事项。".repeat(20) + "结尾标记XYZ",
        tags: List<String> = listOf("工作"),
        deletedAt: Long = 0L
    ) = Note(
        id = id,
        title = title,
        content = content,
        tags = tags,
        createdAt = 100L,
        updatedAt = 200L,
        deletedAt = deletedAt
    )

    @Test
    fun searchNotesIncludesAiSummaryAndAutoTagsInModelView() = runTest {
        val service = FakeVaultService().apply {
            notes.add(
                sampleNote().copy(
                    aiSummary = "会议形成了出差报销标准与流程",
                    aiTags = listOf("财务", "报销"),
                    aiSummaryAt = 500L,
                    aiModel = "Qwen3.5-0.8B-Q4_K_M"
                )
            )
        }
        val out = executor(service).invoke("search_notes", ActionArgs(query = "报销"), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Notes
        assertEquals(listOf("note-1"), card.notes.map { it.id })
        assertEquals("会议形成了出差报销标准与流程", card.notes.first().aiSummary)
        assertEquals(listOf("财务", "报销"), card.notes.first().aiTags)
        assertTrue(out.modelView.contains("\"summary\":\"会议形成了出差报销标准与流程\""))
        assertTrue(out.modelView.contains("\"tags\":[\"工作\",\"财务\",\"报销\"]"))
    }

    @Test
    fun createNoteRequiresConfirmThenSavesWithoutLeakingContent() = runTest {
        val service = FakeVaultService()
        val audit = InMemoryAuditLog()
        val executor = executor(service, audit)
        val body = "下周三前完成排期调整，预算 A/B 方案待定 {待补充}"
        val args = ActionArgs(title = "周三复盘", tags = listOf("工作", "排期"))
            .withValue("content", ArgValue.Text(body))

        val out = executor.invoke("create_note", args, AuditActor.AI)
        assertTrue(out.ok)
        assertNull(out.uiView)
        val pending = out.pending
        assertNotNull(pending)
        assertTrue(service.createNoteCalls.isEmpty())
        assertTrue(service.notes.isEmpty())
        assertTrue(pending!!.reversible)
        assertEquals("create_note", pending.tool)
        // 确认卡只显示标题、字数与标签，不显示正文
        assertTrue(pending.summary.startsWith("在「笔记」新建笔记「周三复盘」"))
        assertTrue(pending.summary.contains("约 ${body.length} 字"))
        assertTrue(pending.summary.contains("标签：工作、排期"))
        assertFalse(pending.summary.contains("排期调整"))
        assertFalse(pending.summary.contains("预算"))

        val prepared = audit.recent(1).first()
        assertEquals("prepare", prepared.action)
        assertEquals("pending_confirm", prepared.result)
        assertTrue(prepared.argsSummary.contains("title=周三复盘"))
        // 正文既不进审计摘要，也不进确认卡
        assertFalse(prepared.argsSummary.contains("排期调整"))
        assertFalse(prepared.argsSummary.contains("content="))

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(1, service.createNoteCalls.size)
        assertEquals("周三复盘", service.createNoteCalls.first().title)
        assertEquals(body, service.createNoteCalls.first().content)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已保存到「笔记」：周三复盘（已加密）", card.summary)
        assertEquals(listOf("note-1"), card.affectedIds)
        assertEquals(1, card.changed)
        assertEquals("note-1", confirmed.createdId)
        // modelView 只回传 ID / 标题 / 字数，不回传正文
        assertTrue(confirmed.modelView.contains("\"createdId\":\"note-1\""))
        assertFalse(confirmed.modelView.contains("排期调整"))
        assertFalse(confirmed.modelView.contains("预算"))
        assertFalse(confirmed.text.contains("排期调整"))

        val executed = audit.recent(1).first()
        assertEquals("confirm", executed.action)
        assertEquals("ok", executed.result)
        assertFalse(executed.argsSummary.contains("排期调整"))
        assertEquals(listOf("note-1"), executed.objectIds)
    }

    @Test
    fun cancelCreateNoteLeavesNothingWritten() = runTest {
        val service = FakeVaultService()
        val audit = InMemoryAuditLog()
        val executor = executor(service, audit)
        val out = executor.invoke(
            "create_note",
            ActionArgs(title = "不要保存").withValue("content", ArgValue.Text("这条不应写入")),
            AuditActor.AI
        )
        val pending = out.pending!!
        assertTrue(executor.cancel(pending.confirmationId))
        assertTrue(service.createNoteCalls.isEmpty())
        assertTrue(service.notes.isEmpty())
        val cancelled = audit.recent(1).first()
        assertEquals("cancel", cancelled.action)
        assertEquals("cancelled", cancelled.result)
        val late = executor.confirm(pending.confirmationId)
        assertFalse(late.ok)
        assertTrue(service.createNoteCalls.isEmpty())
    }

    @Test
    fun searchNotesReturnsCardWithSnippetAndNoFullContent() = runTest {
        val service = FakeVaultService().apply { notes.add(sampleNote()) }
        val executor = executor(service)
        val out = executor.invoke("search_notes", ActionArgs(query = "旅行", limit = 5), AuditActor.AI)
        assertTrue(out.ok)
        assertNull(out.pending)
        val card = out.uiView as ResultCardData.Notes
        assertEquals(1, card.notes.size)
        assertEquals("note-1", card.notes.first().id)
        assertEquals("旅行", card.query.query)
        assertEquals(5, card.query.limit)
        assertEquals("旅行", service.noteQueries.last().query)
        assertEquals(5, service.noteQueries.last().limit)
        // 模型视图只给摘要片段（≤80 字），不含全文
        assertTrue(out.modelView.contains("\"tool\":\"search_notes\""))
        assertTrue(out.modelView.contains("会议纪要"))
        assertFalse(out.modelView.contains("结尾标记XYZ"))
        assertTrue(out.text.contains("找到 1 条相关笔记"))
    }

    @Test
    fun searchNotesEmptyResultGivesManualHint() = runTest {
        val service = FakeVaultService()
        val executor = executor(service)
        val out = executor.invoke("search_notes", ActionArgs(query = "不存在的关键词"), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Notes
        assertTrue(card.notes.isEmpty())
        assertTrue(out.text.contains("没有找到匹配的笔记"))
    }

    @Test
    fun updateNotePreparesConfirmWithTargetTitleAndAppliesAfterConfirm() = runTest {
        val service = FakeVaultService().apply { notes.add(sampleNote()) }
        val audit = InMemoryAuditLog()
        val executor = executor(service, audit)
        val args = ActionArgs()
            .withValue("noteId", ArgValue.Text("note-1"))
            .withValue("content", ArgValue.Text("新的旅行安排：周末出发"))
        val out = executor.invoke("update_note", args, AuditActor.AI)
        assertTrue(out.ok)
        val pending = out.pending
        assertNotNull(pending)
        assertTrue(service.updateNoteCalls.isEmpty())
        assertEquals(listOf("note-1"), pending!!.affectedIds)
        assertEquals(listOf("会议纪要"), pending.affectedLabels)
        assertEquals("修改笔记「会议纪要」的正文（约 11 字）", pending.summary)
        assertFalse(pending.summary.contains("新的旅行安排"))
        // 尚未确认，存储未变
        assertTrue(service.notes.first().content.contains("结尾标记XYZ"))
        assertFalse(audit.recent(1).first().argsSummary.contains("新的旅行安排"))

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(1, service.updateNoteCalls.size)
        assertEquals("note-1", service.updateNoteCalls.first().id)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已修改笔记「会议纪要」（已加密）", card.summary)
        assertTrue(confirmed.modelView.contains("\"updated\":1"))
        assertFalse(confirmed.modelView.contains("新的旅行安排"))
    }

    @Test
    fun updateNoteMissingNoteReportsNotUpdated() = runTest {
        val service = FakeVaultService()
        val executor = executor(service)
        val args = ActionArgs()
            .withValue("noteId", ArgValue.Text("note-missing"))
            .withValue("title", ArgValue.Text("新标题"))
        val out = executor.invoke("update_note", args, AuditActor.AI)
        val pending = out.pending!!
        assertEquals(listOf("note-missing"), pending.affectedIds)
        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertTrue(card.summary.contains("没有找到要修改的笔记"))
        assertEquals(0, card.changed)
        assertTrue(confirmed.modelView.contains("\"updated\":0"))
    }

    @Test
    fun deleteNoteMovesToTrashOnlyAfterConfirm() = runTest {
        val service = FakeVaultService().apply { notes.add(sampleNote()) }
        val executor = executor(service)
        val args = ActionArgs().withValue("noteIds", ArgValue.Items(listOf("note-1")))
        val out = executor.invoke("delete_note", args, AuditActor.AI)
        assertTrue(out.ok)
        val pending = out.pending
        assertNotNull(pending)
        assertTrue(service.trashNoteCalls.isEmpty())
        assertFalse(service.notes.first().isTrashed)
        assertTrue(pending!!.summary.contains("把 1 条笔记移入回收站（可恢复）"))
        assertTrue(pending.summary.contains("会议纪要"))

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(listOf(listOf("note-1")), service.trashNoteCalls)
        assertTrue(service.notes.first().isTrashed)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已把 1 条笔记移入回收站（可恢复）", card.summary)
        assertEquals(1, card.changed)
        assertTrue(confirmed.modelView.contains("\"trashed\":1"))
        assertFalse(confirmed.text.contains("未找到"))
    }

    @Test
    fun deleteNoteMissingIdsAreReportedInText() = runTest {
        val service = FakeVaultService().apply { notes.add(sampleNote()) }
        val executor = executor(service)
        val args = ActionArgs().withValue("noteIds", ArgValue.Items(listOf("note-1", "note-404")))
        val pending = executor.invoke("delete_note", args, AuditActor.AI).pending!!
        assertEquals(2, pending.affectedIds.size)
        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals(1, card.changed)
        assertTrue(confirmed.text.contains("1 条未找到或已删除"))
        assertTrue(confirmed.modelView.contains("note-404"))
    }

    @Test
    fun noteToolsRejectInvalidArgs() = runTest {
        val service = FakeVaultService()
        val executor = executor(service)

        val emptyCreate = executor.invoke("create_note", ActionArgs(), AuditActor.AI)
        assertFalse(emptyCreate.ok)
        assertTrue(emptyCreate.error.orEmpty().contains("title 或 content"))

        val blankCreate = executor.invoke("create_note", ActionArgs(title = "   "), AuditActor.AI)
        assertFalse(blankCreate.ok)

        val missingId = executor.invoke("update_note", ActionArgs(title = "新标题"), AuditActor.AI)
        assertFalse(missingId.ok)
        assertTrue(missingId.error.orEmpty().contains("noteId"))

        val blankTitle = executor.invoke(
            "update_note",
            ActionArgs(title = "  ").withValue("noteId", ArgValue.Text("note-1")),
            AuditActor.AI
        )
        assertFalse(blankTitle.ok)
        assertTrue(blankTitle.error.orEmpty().contains("title 不能为空"))

        val noChanges = executor.invoke(
            "update_note",
            ActionArgs().withValue("noteId", ArgValue.Text("note-1")),
            AuditActor.AI
        )
        assertFalse(noChanges.ok)
        assertTrue(noChanges.error.orEmpty().contains("至少需要"))

        val emptyDelete = executor.invoke(
            "delete_note",
            ActionArgs().withValue("noteIds", ArgValue.Items(emptyList())),
            AuditActor.AI
        )
        assertFalse(emptyDelete.ok)
        assertTrue(emptyDelete.error.orEmpty().contains("noteIds"))

        val tooLongQuery = executor.invoke("search_notes", ActionArgs(query = "长".repeat(61)), AuditActor.AI)
        assertFalse(tooLongQuery.ok)
        assertTrue(tooLongQuery.error.orEmpty().contains("query 不能超过 60 字"))

        val badLimit = executor.invoke("search_notes", ActionArgs(limit = 99), AuditActor.AI)
        assertFalse(badLimit.ok)
        assertTrue(badLimit.error.orEmpty().contains("limit"))

        val badTitleLength = executor.invoke(
            "create_note",
            ActionArgs(title = "标".repeat(81)).withValue("content", ArgValue.Text("正文")),
            AuditActor.AI
        )
        assertFalse(badTitleLength.ok)
        assertTrue(badTitleLength.error.orEmpty().contains("title 不能超过 80 字"))

        assertTrue(service.noteQueries.isEmpty())
        assertTrue(service.createNoteCalls.isEmpty())
        assertTrue(service.updateNoteCalls.isEmpty())
        assertTrue(service.trashNoteCalls.isEmpty())
    }

    @Test
    fun compactPlanForCreateNoteKeepsBracesAndTags() = runTest {
        val registry = ToolRegistry.createDefault()
        val raw = "create_note|title=周三复盘|content=下周三前完成排期调整{A}|tags=工作,排期"
        val parsed = ActionPlanParser.parse(raw, registry)
        assertTrue(parsed is PlanParseResult.Success)
        val plan = (parsed as PlanParseResult.Success).plan
        assertEquals("create_note", plan.tool)
        assertEquals("周三复盘", plan.args.title)
        assertEquals("下周三前完成排期调整{A}", plan.args.text("content"))
        assertEquals(listOf("工作", "排期"), plan.args.tags)

        val service = FakeVaultService()
        val out = executor(service).invoke("create_note", plan.args, AuditActor.AI)
        assertTrue(out.ok)
        assertNotNull(out.pending)
        assertEquals("在「笔记」新建笔记「周三复盘」（约 13 字，标签：工作、排期）", out.pending!!.summary)
    }

    @Test
    fun compactPlanAllowsPathLikeContentButNotTitle() = runTest {
        val registry = ToolRegistry.createDefault()
        // 正文允许出现 /（笔记正文常含日期、分数、路径样文本）
        val ok = ActionPlanParser.parse(
            "create_note|title=排期|content=参考 /storage/ 说明",
            registry
        )
        assertTrue(ok is PlanParseResult.Success)
        // 标题仍受路径样内容限制
        val bad = ActionPlanParser.parse(
            "create_note|title=/storage/秘密|content=正文",
            registry
        )
        assertTrue(bad is PlanParseResult.Failure)
    }

    @Test
    fun plannerForcesConfirmForNoteWriteTools() = runTest {
        val outputs = ArrayDeque(
            listOf(
                "create_note|title=周三复盘|content=下周三前完成排期调整",
                "delete_note|noteIds=note-1"
            )
        )
        val llm = object : ActionLlm {
            override suspend fun generate(prompt: String, maxTokens: Int): String = outputs.removeFirst()
        }
        val planner = ActionPlanner(llm, 0.6)
        val create = planner.plan("帮我记一条笔记：下周三前完成排期调整")
        assertTrue(create is ActionDecision.Execute)
        assertEquals("create_note", (create as ActionDecision.Execute).plan.tool)
        assertTrue(create.plan.needConfirm)
        assertEquals("下周三前完成排期调整", create.plan.args.text("content"))

        val delete = planner.plan("把 note-1 这条笔记删掉")
        assertTrue(delete is ActionDecision.Execute)
        assertEquals("delete_note", (delete as ActionDecision.Execute).plan.tool)
        assertTrue(delete.plan.needConfirm)
    }
}
