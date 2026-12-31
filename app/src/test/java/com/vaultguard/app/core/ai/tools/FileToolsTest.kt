package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.ActionDecision
import com.vaultguard.app.core.ai.action.ActionLlm
import com.vaultguard.app.core.ai.action.ActionPlanParser
import com.vaultguard.app.core.ai.action.ActionPlanner
import com.vaultguard.app.core.ai.action.ArgValue
import com.vaultguard.app.core.ai.action.Intent
import com.vaultguard.app.core.ai.action.PlanParseResult
import com.vaultguard.app.core.model.FileMeta
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileToolsTest {

    private fun executor(service: FakeVaultService, audit: InMemoryAuditLog = InMemoryAuditLog()): ToolExecutor =
        ToolExecutor(
            registry = ToolRegistry.createDefault(),
            service = service,
            audit = audit,
            clock = { 1_000L },
            newId = { "confirm-1" }
        )

    private fun sampleFile(
        id: String = "f-1",
        name: String = "预算表.xlsx",
        folder: String = "工作/财务",
        mime: String = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        size: Long = 18_432L,
        updatedAt: Long = 200L,
        deletedAt: Long = 0L
    ) = FileMeta(
        id = id,
        name = name,
        folder = folder,
        mime = mime,
        size = size,
        addedAt = 100L,
        updatedAt = updatedAt,
        deletedAt = deletedAt
    )

    private fun twoFiles() = FakeVaultService().apply {
        files.add(sampleFile())
        files.add(sampleFile(id = "f-2", name = "旅行清单.md", folder = "个人", mime = "text/markdown", size = 2_048L, updatedAt = 300L))
    }

    @Test
    fun searchFilesReturnsFilesCardAndModelViewWithoutPaths() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val out = executor.invoke("search_files", ActionArgs(query = " 预算 ", limit = 5), AuditActor.AI)
        assertTrue(out.ok)
        assertNull(out.pending)
        val card = out.uiView as ResultCardData.Files
        assertEquals(1, card.files.size)
        assertEquals("f-1", card.files.first().id)
        assertEquals("预算表.xlsx", card.files.first().name)
        assertEquals("工作/财务", card.files.first().folder)
        assertEquals("预算", card.query.query)
        assertEquals(5, card.query.limit)
        assertEquals("预算", service.fileQueries.last().query)
        assertEquals(5, service.fileQueries.last().limit)
        assertTrue(out.modelView.contains("\"tool\":\"search_files\""))
        assertTrue(out.modelView.contains("\"name\":\"预算表.xlsx\""))
        assertTrue(out.modelView.contains("\"type\":\"表格\""))
        assertTrue(out.modelView.contains("\"folder\":\"工作/财务\""))
        assertTrue(out.text.contains("找到 1 个匹配的文件"))
    }

    @Test
    fun searchFilesSupportsFolderScopeAndDefaultLimit() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        // 只给 folder：限定在该文件夹（含子文件夹）内按更新时间列出
        val scoped = executor.invoke(
            "search_files",
            ActionArgs().withValue("folder", ArgValue.Text("工作")),
            AuditActor.AI
        )
        assertTrue(scoped.ok)
        val card = scoped.uiView as ResultCardData.Files
        assertEquals(listOf("f-1"), card.files.map { it.id })
        assertEquals("工作", card.query.folder)
        assertEquals(20, card.query.limit)

        // 没有参数时列出全部（默认 limit 20）
        val all = executor.invoke("search_files", ActionArgs(), AuditActor.AI)
        val allCard = all.uiView as ResultCardData.Files
        assertEquals(listOf("f-2", "f-1"), allCard.files.map { it.id })
        assertNull(allCard.query.query)
        assertEquals(20, service.fileQueries.last().limit)
    }

    @Test
    fun searchFilesIncludesAiSummaryAndAutoTagsInCardAndModelView() = runTest {
        val service = twoFiles()
        service.files[0] = sampleFile().copy(
            aiSummary = "2026 年度预算汇总与审批说明",
            aiTags = listOf("财务", "预算"),
            aiSummaryAt = 500L,
            aiModel = "Qwen3.5-0.8B-Q4_K_M"
        )
        val out = executor(service).invoke("search_files", ActionArgs(query = "年度预算汇总"), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Files
        assertEquals(listOf("f-1"), card.files.map { it.id })
        assertEquals(listOf("财务", "预算"), card.files.first().tags)
        assertEquals("2026 年度预算汇总与审批说明", card.files.first().aiSummary)
        assertTrue(out.modelView.contains("\"summary\":\"2026 年度预算汇总与审批说明\""))
        assertTrue(out.modelView.contains("\"tags\":[\"财务\",\"预算\"]"))
    }

    @Test
    fun searchFilesEmptyResultGivesManualHint() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val out = executor.invoke("search_files", ActionArgs(query = "不存在的文件"), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Files
        assertTrue(card.files.isEmpty())
        assertTrue(out.text.contains("没有找到匹配的文件"))
        assertTrue(out.text.contains("「加密文件」"))
    }

    @Test
    fun renameFileRequiresConfirmThenRenamesWithoutLeakingOtherFields() = runTest {
        val service = twoFiles()
        val audit = InMemoryAuditLog()
        val executor = executor(service, audit)
        val args = ActionArgs()
            .withValue("fileId", ArgValue.Text(" f-1 "))
            .withValue("newName", ArgValue.Text("  2026预算.xlsx  "))

        val out = executor.invoke("rename_file", args, AuditActor.AI)
        assertTrue(out.ok)
        assertNull(out.uiView)
        val pending = out.pending
        assertNotNull(pending)
        // 未确认前不改动存储
        assertTrue(service.renameFileCalls.isEmpty())
        assertEquals("预算表.xlsx", service.files.first().name)
        assertTrue(pending!!.reversible)
        assertEquals("rename_file", pending.tool)
        assertEquals("把文件「预算表.xlsx」重命名为「2026预算.xlsx」", pending.summary)
        assertEquals(listOf("f-1"), pending.affectedIds)
        assertEquals(listOf("预算表.xlsx"), pending.affectedLabels)

        val prepared = audit.recent(1).first()
        assertEquals("prepare", prepared.action)
        assertEquals("pending_confirm", prepared.result)
        assertTrue(prepared.argsSummary.contains("fileId=f-1"))
        assertTrue(prepared.argsSummary.contains("newName=2026预算.xlsx"))

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(listOf("f-1" to "2026预算.xlsx"), service.renameFileCalls)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已把文件重命名为「2026预算.xlsx」（已加密）", card.summary)
        assertEquals(listOf("f-1"), card.affectedIds)
        assertEquals(1, card.changed)
        assertTrue(confirmed.modelView.contains("\"tool\":\"rename_file\""))
        assertTrue(confirmed.modelView.contains("\"updated\":1"))
        assertTrue(confirmed.modelView.contains("\"name\":\"2026预算.xlsx\""))

        val executed = audit.recent(1).first()
        assertEquals("confirm", executed.action)
        assertEquals("ok", executed.result)
        assertEquals(listOf("f-1"), executed.objectIds)
    }

    @Test
    fun cancelRenameLeavesFileUntouched() = runTest {
        val service = twoFiles()
        val audit = InMemoryAuditLog()
        val executor = executor(service, audit)
        val args = ActionArgs()
            .withValue("fileId", ArgValue.Text("f-1"))
            .withValue("newName", ArgValue.Text("不要改名.xlsx"))
        val pending = executor.invoke("rename_file", args, AuditActor.AI).pending!!
        assertTrue(executor.cancel(pending.confirmationId))
        assertTrue(service.renameFileCalls.isEmpty())
        assertEquals("预算表.xlsx", service.files.first().name)
        val cancelled = audit.recent(1).first()
        assertEquals("cancel", cancelled.action)
        assertEquals("cancelled", cancelled.result)
        // 已取消的确认号不能再用
        assertFalse(executor.confirm(pending.confirmationId).ok)
        assertTrue(service.renameFileCalls.isEmpty())
    }

    @Test
    fun renameFileMissingFileReportsNotUpdated() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        // 已移入回收站的文件不能改名
        service.files.add(sampleFile(id = "f-trashed", name = "旧文件.pdf", deletedAt = 9_000L))
        val args = ActionArgs()
            .withValue("fileId", ArgValue.Text("f-trashed"))
            .withValue("newName", ArgValue.Text("新名字.pdf"))
        val out = executor.invoke("rename_file", args, AuditActor.AI)
        val pending = out.pending!!
        assertEquals(listOf("f-trashed"), pending.affectedIds)
        // 目标不在有效文件里，回退显示 ID
        assertEquals("把文件「f-trashed」重命名为「新名字.pdf」", pending.summary)

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("没有找到要改名的文件（可能已删除或移入回收站）", card.summary)
        assertEquals(0, card.changed)
        assertTrue(confirmed.modelView.contains("\"updated\":0"))
        assertFalse(confirmed.modelView.contains("\"name\""))
    }

    @Test
    fun moveFileRequiresConfirmThenMovesWithFolderLabel() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val args = ActionArgs()
            .withValue("fileId", ArgValue.Text("f-1"))
            .withValue("folder", ArgValue.Text(" 个人/票据 "))
        val out = executor.invoke("move_file", args, AuditActor.AI)
        assertTrue(out.ok)
        val pending = out.pending!!
        assertTrue(service.moveFileCalls.isEmpty())
        assertTrue(pending.reversible)
        assertEquals("把文件「预算表.xlsx」移动到「个人/票据」", pending.summary)
        assertEquals(listOf("f-1"), pending.affectedIds)

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(listOf("f-1" to "个人/票据"), service.moveFileCalls)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已把文件「预算表.xlsx」移动到「个人/票据」（已加密）", card.summary)
        assertEquals(listOf("f-1"), card.affectedIds)
        assertEquals(1, card.changed)
        assertTrue(confirmed.modelView.contains("\"tool\":\"move_file\""))
        assertTrue(confirmed.modelView.contains("\"moved\":1"))
        assertTrue(confirmed.modelView.contains("\"folder\":\"个人/票据\""))
    }

    @Test
    fun moveFileToRootNormalizesFolderAliases() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val args = ActionArgs()
            .withValue("fileId", ArgValue.Text("f-1"))
            .withValue("folder", ArgValue.Text("根目录"))
        val pending = executor.invoke("move_file", args, AuditActor.AI).pending!!
        assertEquals("把文件「预算表.xlsx」移动到「根目录」", pending.summary)

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(listOf("f-1" to "根目录"), service.moveFileCalls)
        assertTrue(service.files.first().folder.isEmpty())
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已把文件「预算表.xlsx」移动到「根目录」（已加密）", card.summary)
        assertTrue(confirmed.modelView.contains("\"folder\":\"根目录\""))
    }

    @Test
    fun moveFileMissingFileReportsNotMoved() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val args = ActionArgs()
            .withValue("fileId", ArgValue.Text("f-404"))
            .withValue("folder", ArgValue.Text("工作"))
        val pending = executor.invoke("move_file", args, AuditActor.AI).pending!!
        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("没有找到要移动的文件（可能已删除或移入回收站）", card.summary)
        assertEquals(0, card.changed)
        assertTrue(confirmed.modelView.contains("\"moved\":0"))
    }

    @Test
    fun deleteFileMovesToTrashOnlyAfterConfirm() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val args = ActionArgs().withValue("fileIds", ArgValue.Items(listOf("f-1")))
        val out = executor.invoke("delete_file", args, AuditActor.AI)
        assertTrue(out.ok)
        val pending = out.pending
        assertNotNull(pending)
        assertTrue(service.trashFileCalls.isEmpty())
        assertFalse(service.files.first().isTrashed)
        assertTrue(pending!!.reversible)
        assertEquals("把 1 个文件移入回收站（可恢复）：预算表.xlsx", pending.summary)
        assertEquals(listOf("f-1"), pending.affectedIds)

        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        assertEquals(listOf(listOf("f-1")), service.trashFileCalls)
        assertTrue(service.files.first().isTrashed)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已把 1 个文件移入回收站（可恢复）", card.summary)
        assertEquals(listOf("f-1"), card.affectedIds)
        assertEquals(1, card.changed)
        assertTrue(confirmed.modelView.contains("\"trashed\":1"))
        assertFalse(confirmed.text.contains("未找到"))
    }

    @Test
    fun deleteFileMissingIdsAreReportedInText() = runTest {
        val service = twoFiles()
        val executor = executor(service)
        val args = ActionArgs().withValue("fileIds", ArgValue.Items(listOf("f-1", "f-404")))
        val pending = executor.invoke("delete_file", args, AuditActor.AI).pending!!
        assertEquals("把 2 个文件移入回收站（可恢复）：预算表.xlsx、f-404", pending.summary)
        val confirmed = executor.confirm(pending.confirmationId)
        assertTrue(confirmed.ok)
        val card = confirmed.uiView as ResultCardData.WriteDone
        assertEquals("已把 1 个文件移入回收站（可恢复）", card.summary)
        assertEquals(1, card.changed)
        assertTrue(confirmed.text.contains("1 个未找到或已删除"))
        assertTrue(confirmed.modelView.contains("f-404"))
    }

    @Test
    fun fileToolsRejectInvalidArgs() = runTest {
        val service = FakeVaultService()
        val executor = executor(service)

        // rename_file
        val renameMissingId = executor.invoke(
            "rename_file",
            ActionArgs().withValue("newName", ArgValue.Text("新名字.txt")),
            AuditActor.AI
        )
        assertFalse(renameMissingId.ok)
        assertTrue(renameMissingId.error.orEmpty().contains("fileId"))

        val renameBlankName = executor.invoke(
            "rename_file",
            ActionArgs().withValue("fileId", ArgValue.Text("f-1")).withValue("newName", ArgValue.Text("   ")),
            AuditActor.AI
        )
        assertFalse(renameBlankName.ok)
        assertTrue(renameBlankName.error.orEmpty().contains("newName"))

        for (bad in listOf("a/b.txt", "a\\b.txt", "a:b.txt", "a*.txt", "..", ".")) {
            val out = executor.invoke(
                "rename_file",
                ActionArgs().withValue("fileId", ArgValue.Text("f-1")).withValue("newName", ArgValue.Text(bad)),
                AuditActor.AI
            )
            assertFalse("非法文件名应被拒绝：$bad", out.ok)
            assertTrue(out.error.orEmpty().contains("newName"))
        }

        val renameTooLong = executor.invoke(
            "rename_file",
            ActionArgs().withValue("fileId", ArgValue.Text("f-1"))
                .withValue("newName", ArgValue.Text("长".repeat(121) + ".txt")),
            AuditActor.AI
        )
        assertFalse(renameTooLong.ok)
        assertTrue(renameTooLong.error.orEmpty().contains("120"))

        val renameBadId = executor.invoke(
            "rename_file",
            ActionArgs().withValue("fileId", ArgValue.Text("f-1/../x")).withValue("newName", ArgValue.Text("x.txt")),
            AuditActor.AI
        )
        assertFalse(renameBadId.ok)
        assertTrue(renameBadId.error.orEmpty().contains("非法 ID"))

        // move_file
        val moveMissingFolder = executor.invoke(
            "move_file",
            ActionArgs().withValue("fileId", ArgValue.Text("f-1")),
            AuditActor.AI
        )
        assertFalse(moveMissingFolder.ok)
        assertTrue(moveMissingFolder.error.orEmpty().contains("folder"))

        val moveBlankFolder = executor.invoke(
            "move_file",
            ActionArgs().withValue("fileId", ArgValue.Text("f-1")).withValue("folder", ArgValue.Text("   ")),
            AuditActor.AI
        )
        assertFalse(moveBlankFolder.ok)
        assertTrue(moveBlankFolder.error.orEmpty().contains("folder"))

        val moveTooLongFolder = executor.invoke(
            "move_file",
            ActionArgs().withValue("fileId", ArgValue.Text("f-1")).withValue("folder", ArgValue.Text("夹".repeat(101))),
            AuditActor.AI
        )
        assertFalse(moveTooLongFolder.ok)
        assertTrue(moveTooLongFolder.error.orEmpty().contains("100"))

        // search_files
        val longQuery = executor.invoke("search_files", ActionArgs(query = "词".repeat(61)), AuditActor.AI)
        assertFalse(longQuery.ok)
        assertTrue(longQuery.error.orEmpty().contains("query 不能超过 60 字"))

        val longFolder = executor.invoke(
            "search_files",
            ActionArgs().withValue("folder", ArgValue.Text("夹".repeat(101))),
            AuditActor.AI
        )
        assertFalse(longFolder.ok)
        assertTrue(longFolder.error.orEmpty().contains("folder 不能超过 100 字"))

        for (badLimit in listOf(0, 51)) {
            val out = executor.invoke("search_files", ActionArgs(limit = badLimit), AuditActor.AI)
            assertFalse(out.ok)
            assertTrue(out.error.orEmpty().contains("limit"))
        }

        // delete_file
        val deleteMissing = executor.invoke("delete_file", ActionArgs(), AuditActor.AI)
        assertFalse(deleteMissing.ok)
        assertTrue(deleteMissing.error.orEmpty().contains("fileIds"))

        val deleteEmpty = executor.invoke(
            "delete_file",
            ActionArgs().withValue("fileIds", ArgValue.Items(emptyList())),
            AuditActor.AI
        )
        assertFalse(deleteEmpty.ok)
        assertTrue(deleteEmpty.error.orEmpty().contains("fileIds"))

        val deleteTooMany = executor.invoke(
            "delete_file",
            ActionArgs().withValue("fileIds", ArgValue.Items(List(51) { "f-$it" })),
            AuditActor.AI
        )
        assertFalse(deleteTooMany.ok)
        assertTrue(deleteTooMany.error.orEmpty().contains("最多 50"))

        val deleteBadId = executor.invoke(
            "delete_file",
            ActionArgs().withValue("fileIds", ArgValue.Items(listOf("f-1", "a/b"))),
            AuditActor.AI
        )
        assertFalse(deleteBadId.ok)
        assertTrue(deleteBadId.error.orEmpty().contains("非法 ID"))

        // 不支持的参数
        val unknownArg = executor.invoke("search_files", ActionArgs(tag = "工作"), AuditActor.AI)
        assertFalse(unknownArg.ok)
        assertTrue(unknownArg.error.orEmpty().contains("不支持参数"))

        // 任何非法调用都没有触碰存储
        assertTrue(service.fileQueries.isEmpty())
        assertTrue(service.renameFileCalls.isEmpty())
        assertTrue(service.moveFileCalls.isEmpty())
        assertTrue(service.trashFileCalls.isEmpty())
    }

    @Test
    fun compactPlanForSearchRenameMoveAndDelete() = runTest {
        val registry = ToolRegistry.createDefault()

        val search = ActionPlanParser.parse("search_files|query=预算", registry)
        assertTrue(search is PlanParseResult.Success)
        val searchPlan = (search as PlanParseResult.Success).plan
        assertEquals("search_files", searchPlan.tool)
        assertEquals("预算", searchPlan.args.query)
        assertEquals(Intent.SEARCH_FILES, searchPlan.intent)
        assertNull(searchPlan.args.limit)
        // 交给执行器时补齐默认 limit=20
        val searchOut = executor(twoFiles()).invoke("search_files", searchPlan.args, AuditActor.AI)
        assertTrue(searchOut.ok)
        assertEquals(20, (searchOut.uiView as ResultCardData.Files).query.limit)

        val rename = ActionPlanParser.parse("rename_file|fileId=f-1|newName=2026预算.xlsx", registry)
        assertTrue(rename is PlanParseResult.Success)
        val renamePlan = (rename as PlanParseResult.Success).plan
        assertEquals("rename_file", renamePlan.tool)
        assertEquals("f-1", renamePlan.args.text("fileId"))
        assertEquals("2026预算.xlsx", renamePlan.args.text("newName"))

        val move = ActionPlanParser.parse("move_file|fileId=f-1|folder=个人/票据", registry)
        assertTrue(move is PlanParseResult.Success)
        val movePlan = (move as PlanParseResult.Success).plan
        assertEquals("move_file", movePlan.tool)
        assertEquals("个人/票据", movePlan.args.text("folder"))

        val delete = ActionPlanParser.parse("delete_file|fileIds=f-1,f-2", registry)
        assertTrue(delete is PlanParseResult.Success)
        val deletePlan = (delete as PlanParseResult.Success).plan
        assertEquals("delete_file", deletePlan.tool)
        assertEquals(listOf("f-1", "f-2"), deletePlan.args.items("fileIds"))

        // 计划参数直接交给执行器：改名仍走确认卡
        val service = twoFiles()
        val out = executor(service).invoke(renamePlan.tool.orEmpty(), renamePlan.args, AuditActor.AI)
        assertTrue(out.ok)
        assertEquals("把文件「预算表.xlsx」重命名为「2026预算.xlsx」", out.pending!!.summary)
    }

    @Test
    fun compactPlanRejectsPathLikeArgsInFileNameAndIds() {
        val registry = ToolRegistry.createDefault()
        // 新文件名不允许出现路径分隔符
        assertTrue(ActionPlanParser.parse("rename_file|fileId=f-1|newName=/storage/secret.txt", registry) is PlanParseResult.Failure)
        assertTrue(ActionPlanParser.parse("rename_file|fileId=f-1|newName=a/b.txt", registry) is PlanParseResult.Failure)
        // 目标文件夹不允许出现反斜杠或内容 URI
        assertTrue(ActionPlanParser.parse("move_file|fileId=f-1|folder=content://x", registry) is PlanParseResult.Failure)
        assertTrue(ActionPlanParser.parse("move_file|fileId=f-1|folder=a\\b", registry) is PlanParseResult.Failure)
        // 文件 ID 白名单
        assertTrue(ActionPlanParser.parse("delete_file|fileIds=f-1,f/2", registry) is PlanParseResult.Failure)
    }

    @Test
    fun plannerForcesConfirmForFileWriteTools() = runTest {
        val outputs = ArrayDeque(
            listOf(
                "search_files|query=预算",
                "rename_file|fileId=f-1|newName=2026预算.xlsx",
                "move_file|fileId=f-1|folder=个人/票据",
                "delete_file|fileIds=f-1,f-2"
            )
        )
        val llm = object : ActionLlm {
            override suspend fun generate(prompt: String, maxTokens: Int): String = outputs.removeFirst()
        }
        val planner = ActionPlanner(llm, 0.6)

        val search = planner.plan("找一下预算的文件")
        assertTrue(search is ActionDecision.Execute)
        search as ActionDecision.Execute
        assertEquals("search_files", search.plan.tool)
        assertFalse(search.plan.needConfirm)
        assertEquals("预算", search.plan.args.query)

        val rename = planner.plan("帮我把 f-1 改名为 2026预算.xlsx")
        assertTrue(rename is ActionDecision.Execute)
        rename as ActionDecision.Execute
        assertEquals("rename_file", rename.plan.tool)
        assertTrue(rename.plan.needConfirm)

        val move = planner.plan("帮我把 f-1 移到 个人/票据 文件夹")
        assertTrue(move is ActionDecision.Execute)
        move as ActionDecision.Execute
        assertEquals("move_file", move.plan.tool)
        assertTrue(move.plan.needConfirm)

        val delete = planner.plan("把 f-1、f-2 两个文件删掉")
        assertTrue(delete is ActionDecision.Execute)
        delete as ActionDecision.Execute
        assertEquals("delete_file", delete.plan.tool)
        assertTrue(delete.plan.needConfirm)
        assertEquals(listOf("f-1", "f-2"), delete.plan.args.items("fileIds"))
    }

    @Test
    fun fileToolSpecsExposeExpectedGuidesAndArgConstraints() {
        val registry = ToolRegistry.createDefault()
        val search = registry.spec("search_files")!!
        assertTrue(search.guide!!.contains("search_files|query="))
        assertTrue(search.guide!!.contains("folder="))
        val rename = registry.spec("rename_file")!!
        assertTrue(rename.guide!!.contains("rename_file|fileId=ID|newName="))
        val move = registry.spec("move_file")!!
        assertTrue(move.guide!!.contains("move_file|fileId=ID|folder="))
        val delete = registry.spec("delete_file")!!
        assertTrue(delete.guide!!.contains("delete_file|fileIds="))
        // prompt 规则行包含文件域说明
        val guide = com.vaultguard.app.core.ai.action.ActionPrompts.buildToolGuide(registry)
        assertTrue(guide.contains("找文件用 search_files"))
        assertTrue(guide.contains("rename_file"))
        assertTrue(guide.contains("move_file"))
        assertTrue(guide.contains("delete_file"))
    }
}
