package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.AiBudget
import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.ActionDecision
import com.vaultguard.app.core.ai.action.ActionLlm
import com.vaultguard.app.core.ai.action.ActionPlanParser
import com.vaultguard.app.core.ai.action.ActionPlanner
import com.vaultguard.app.core.ai.action.ActionPrompts
import com.vaultguard.app.core.ai.action.ArgValue
import com.vaultguard.app.core.ai.action.PlanParseResult
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.rag.KnowledgeCorpus
import com.vaultguard.app.core.rag.KnowledgeDoc
import com.vaultguard.app.core.rag.KnowledgeKind
import com.vaultguard.app.core.rag.LocalRag
import com.vaultguard.app.core.rag.RagAnswerer
import com.vaultguard.app.core.rag.RagPrompts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RagToolsTest {

    private fun executor(
        service: FakeVaultService,
        answerer: RagAnswerer? = null,
        audit: InMemoryAuditLog = InMemoryAuditLog()
    ): ToolExecutor = ToolExecutor(
        registry = ToolRegistry.createDefault(answerer),
        service = service,
        audit = audit,
        clock = { 1_000L },
        newId = { "confirm-1" }
    )

    private fun askArgs(question: String? = null, limit: Int? = null): ActionArgs {
        var args = ActionArgs()
        if (question != null) args = args.withValue("question", ArgValue.Text(question))
        if (limit != null) args = args.withValue("limit", ArgValue.Number(limit))
        return args
    }

    private fun doc(
        id: String,
        refId: String = id,
        kind: KnowledgeKind = KnowledgeKind.NOTE,
        title: String = "笔记",
        text: String = "",
        tags: List<String> = emptyList(),
        folder: String = "",
        updatedAt: Long = 100L
    ) = KnowledgeDoc(id, kind, refId, title, text, tags, updatedAt, folder)

    private fun sampleDocs(): List<KnowledgeDoc> = listOf(
        doc(
            id = "note:n-1:0",
            refId = "n-1",
            kind = KnowledgeKind.NOTE,
            title = "周三复盘",
            text = "下周三前完成排期调整，周五前同步给团队。",
            tags = listOf("工作"),
            updatedAt = 100L
        ),
        doc(
            id = "file:f-1",
            refId = "f-1",
            kind = KnowledgeKind.FILE,
            title = "预算表.xlsx",
            text = "类型：表格；所在文件夹：工作/财务",
            folder = "工作/财务",
            updatedAt = 200L
        ),
        doc(
            id = "account:a-1",
            refId = "a-1",
            kind = KnowledgeKind.ACCOUNT,
            title = "GitHub",
            text = "账号密码；用户名：demo_user；备注：开发账号",
            tags = listOf("开发"),
            updatedAt = 300L
        )
    )

    private fun serviceWith(vararg docs: KnowledgeDoc): FakeVaultService = FakeVaultService().apply {
        knowledgeDocs.addAll(docs)
    }

    @Test
    fun askVaultAnswersWithLocalModelAndBuildsRagCard() = runTest {
        val service = serviceWith(*sampleDocs().toTypedArray())
        var promptSeen = ""
        val answerer = RagAnswerer { prompt ->
            promptSeen = prompt
            "回答：下周三前要完成排期调整。"
        }
        val out = executor(service, answerer).invoke("ask_vault", askArgs(" 排期什么时候调整？ "), AuditActor.AI)
        assertTrue(out.ok)
        assertNull(out.pending)
        // cleanAnswer 去掉“回答：”前缀
        assertEquals("下周三前要完成排期调整。", out.text)

        val card = out.uiView as ResultCardData.Rag
        assertEquals("下周三前要完成排期调整。", card.answer)
        assertEquals(1, card.sources.size)
        val source = card.sources.single()
        assertEquals(KnowledgeKind.NOTE, source.kind)
        assertEquals("n-1", source.refId)
        assertEquals("周三复盘", source.title)
        assertTrue(source.snippet.contains("排期"))
        assertEquals(1, service.knowledgeDocsCalls)

        // 传给本地模型的提示词包含规则、资料与问题
        assertTrue(promptSeen.contains("只根据下面资料用中文回答"))
        assertTrue(promptSeen.contains("资料1（笔记·周三复盘）："))
        assertTrue(promptSeen.contains("问题：排期什么时候调整？"))
        // 模型视图只给来源类型与标题，不回传正文片段
        assertTrue(out.modelView.contains("\"tool\":\"ask_vault\""))
        assertTrue(out.modelView.contains("\"found\":1"))
        assertTrue(out.modelView.contains("\"answered\":true"))
        assertTrue(out.modelView.contains("\"kind\":\"笔记\""))
        assertTrue(out.modelView.contains("\"title\":\"周三复盘\""))
        assertFalse(out.modelView.contains("下周三前完成"))
    }

    @Test
    fun askVaultSupportsMultiKindSourcesAndDeduplicatesSameReference() = runTest {
        val service = serviceWith(
            doc(id = "note:n-1:0", refId = "n-1", title = "报销说明", text = "报销流程：先整理发票，再提交审批。", tags = listOf("财务"), updatedAt = 100L),
            doc(id = "note:n-1:1", refId = "n-1", title = "报销说明", text = "报销流程补充：发票需在月底前提交。", updatedAt = 100L),
            doc(id = "file:f-1", refId = "f-1", kind = KnowledgeKind.FILE, title = "财务报销表.xlsx", text = "类型：表格；所在文件夹：财务报销", folder = "财务报销", updatedAt = 200L),
            doc(id = "account:a-1", refId = "a-1", kind = KnowledgeKind.ACCOUNT, title = "报销系统", text = "账号密码；备注：公司报销账号", updatedAt = 300L)
        )
        val out = executor(service, answerer = null).invoke("ask_vault", askArgs("报销流程", limit = 6), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Rag
        // 来源按原对象去重：同一篇笔记的两个片段只出现一次
        assertEquals(1, card.sources.count { it.refId == "n-1" })
        assertEquals(setOf(KnowledgeKind.NOTE, KnowledgeKind.FILE, KnowledgeKind.ACCOUNT), card.sources.map { it.kind }.toSet())
        val fileSource = card.sources.first { it.kind == KnowledgeKind.FILE }
        assertEquals("财务报销", fileSource.folder)
        // 未注入回答器时降级为摘录式回答
        assertTrue(out.text.startsWith("根据资料："))
        assertTrue(out.modelView.contains("\"answered\":false"))
        assertTrue(out.modelView.contains("\"kind\":\"文件\""))
        assertFalse(out.modelView.contains("\"found\":0"))
    }

    @Test
    fun askVaultFallsBackToExtractWhenAnswererFailsOrReturnsBlank() = runTest {
        val service = serviceWith(*sampleDocs().toTypedArray())
        val args = askArgs("排期什么时候调整？")

        val failing = RagAnswerer { throw IllegalStateException("模型未就绪") }
        val failed = executor(service, failing).invoke("ask_vault", args, AuditActor.AI)
        assertTrue(failed.ok)
        assertTrue(failed.text.startsWith("根据资料：笔记「周三复盘」："))
        val failedCard = failed.uiView as ResultCardData.Rag
        assertEquals(failed.text, failedCard.answer)
        assertTrue(failed.modelView.contains("\"answered\":false"))

        val blank = RagAnswerer { "  回答：   " }
        val blankOut = executor(service, blank).invoke("ask_vault", args, AuditActor.AI)
        assertTrue(blankOut.ok)
        assertTrue(blankOut.text.startsWith("根据资料："))
        assertTrue(blankOut.modelView.contains("\"answered\":false"))
    }

    @Test
    fun askVaultWithNoMatchOrEmptyCorpusReturnsHintWithoutCallingModel() = runTest {
        val service = serviceWith(*sampleDocs().toTypedArray())
        var calls = 0
        val answerer = RagAnswerer { calls++; "不应该被调用" }
        val miss = executor(service, answerer).invoke("ask_vault", askArgs("今天天气怎么样"), AuditActor.AI)
        assertTrue(miss.ok)
        assertNull(miss.uiView)
        assertTrue(miss.text.contains("没有在笔记、文件内容、账号备注或照片/视频描述里找到相关资料"))
        assertTrue(miss.modelView.contains("\"found\":0"))
        assertEquals(0, calls)

        val emptyService = FakeVaultService()
        val empty = executor(emptyService, answerer).invoke("ask_vault", askArgs("排期"), AuditActor.AI)
        assertTrue(empty.ok)
        assertNull(empty.uiView)
        assertTrue(empty.text.contains("还没有可用于回答的资料"))
        assertTrue(empty.modelView.contains("empty_corpus"))
        assertEquals(1, emptyService.knowledgeDocsCalls)
        assertEquals(0, calls)
    }

    @Test
    fun askVaultRejectsInvalidParametersWithoutTouchingStorage() = runTest {
        val service = serviceWith(*sampleDocs().toTypedArray())
        var calls = 0
        val answerer = RagAnswerer { calls++; "回答" }
        val executor = executor(service, answerer)

        val missing = executor.invoke("ask_vault", ActionArgs(), AuditActor.AI)
        assertFalse(missing.ok)
        assertTrue(missing.error!!.contains("参数不合法"))
        assertTrue(missing.error!!.contains("question 不能为空"))

        val blank = executor.invoke("ask_vault", askArgs("   "), AuditActor.AI)
        assertFalse(blank.ok)
        assertTrue(blank.error!!.contains("question 不能为空"))

        val tooLong = executor.invoke("ask_vault", askArgs("问".repeat(RagPrompts.MAX_QUESTION + 1)), AuditActor.AI)
        assertFalse(tooLong.ok)
        assertTrue(tooLong.error!!.contains("question 不能超过 ${RagPrompts.MAX_QUESTION} 字"))

        val badLimitLow = executor.invoke("ask_vault", askArgs("排期", limit = 0), AuditActor.AI)
        assertFalse(badLimitLow.ok)
        assertTrue(badLimitLow.error!!.contains("limit 必须在 1..10 之间"))

        val badLimitHigh = executor.invoke("ask_vault", askArgs("排期", limit = 11), AuditActor.AI)
        assertFalse(badLimitHigh.ok)
        assertTrue(badLimitHigh.error!!.contains("limit 必须在 1..10 之间"))

        val unsupported = executor.invoke(
            "ask_vault",
            askArgs("排期").withValue("folder", ArgValue.Text("工作")),
            AuditActor.AI
        )
        assertFalse(unsupported.ok)
        assertTrue(unsupported.error!!.contains("不支持参数"))
        assertTrue(unsupported.error!!.contains("folder"))

        assertEquals(0, service.knowledgeDocsCalls)
        assertEquals(0, calls)
    }

    @Test
    fun askVaultLimitControlsResultSizeAndDefaultsToFive() = runTest {
        val docs = (1..6).map { i ->
            doc(id = "note:n-$i:0", refId = "n-$i", title = "排期$i", text = "排期调整方案第 $i 版", updatedAt = 100L + i)
        }
        val service = serviceWith(*docs.toTypedArray())
        val executor = executor(service, answerer = null)

        val two = executor.invoke("ask_vault", askArgs("排期", limit = 2), AuditActor.AI)
        assertTrue(two.ok)
        val twoCard = two.uiView as ResultCardData.Rag
        assertEquals(2, twoCard.sources.size)

        val default = executor.invoke("ask_vault", askArgs("排期"), AuditActor.AI)
        val defaultCard = default.uiView as ResultCardData.Rag
        assertEquals(LocalRag.DEFAULT_LIMIT, defaultCard.sources.size)
    }

    @Test
    fun askVaultAcceptsCompactInstructionAndPlannerExecutesItAsReadOnly() = runTest {
        val registry = ToolRegistry.createDefault()
        val parsed = ActionPlanParser.parse("ask_vault|question=报销流程是什么", registry)
        assertTrue(parsed is PlanParseResult.Success)
        parsed as PlanParseResult.Success
        assertEquals("ask_vault", parsed.plan.tool)
        assertEquals("报销流程是什么", parsed.plan.args.text("question"))
        assertEquals("ask_vault", parsed.plan.intent.name)

        // 路径样取值仍被解析器拒绝（未登记 allowPathLikeArgs）
        val bad = ActionPlanParser.parse("ask_vault|question=看 file:///storage/x", registry)
        assertFalse(bad is PlanParseResult.Success)

        var seenPrompt = ""
        val planner = ActionPlanner(
            llm = ActionLlm { prompt, _ ->
                seenPrompt = prompt
                "ask_vault|question=报销流程"
            },
            budgetProvider = { AiBudget.DEFAULT },
            registry = registry
        )
        val decision = planner.plan("我之前记的报销流程是什么")
        assertTrue(decision is ActionDecision.Execute)
        val plan = (decision as ActionDecision.Execute).plan
        assertEquals("ask_vault", plan.tool)
        assertEquals("报销流程", plan.args.text("question"))
        // 只读工具不需要确认卡
        assertFalse(plan.needConfirm)
        assertTrue(seenPrompt.contains("示例4："))
        assertTrue(seenPrompt.contains("ask_vault|question=报销流程"))
    }

    @Test
    fun askVaultSpecAndPromptsExposeRagGuidance() {
        val registry = ToolRegistry.createDefault()
        val spec = registry.spec(ToolRegistry.TOOL_ASK_VAULT)!!
        assertEquals(ToolDomain.RAG, spec.domain)
        assertTrue(spec.readOnly)
        assertFalse(spec.needConfirm)
        assertTrue(spec.plannerVisible)
        assertEquals(setOf("question", "limit"), spec.argSchema.keys)
        assertTrue(spec.guide!!.contains("ask_vault|question=问题"))

        val guide = ActionPrompts.buildToolGuide(registry)
        assertTrue(guide.contains("ask_vault|question=问题"))
        assertTrue(guide.contains("问“我之前记过/写过什么"))
        assertTrue(guide.contains("search_files"))
        assertEquals(7, ActionPrompts.FEW_SHOT_EXAMPLES.size)
        assertTrue(ActionPrompts.FEW_SHOT_EXAMPLES[3].contains("ask_vault|question=报销流程"))
        assertTrue(ActionPrompts.FEW_SHOT_EXAMPLES[4].contains("search_files|query=预算"))
        // 预算裁剪：前 3 条不含第 4 条（问资料），前 4 条包含
        val prompt3 = ActionPrompts.buildUserPrompt("问题", fewShotCount = 3, registry = registry)
        assertFalse(prompt3.contains("示例4："))
        assertTrue(prompt3.contains("示例3："))
        assertTrue(prompt3.contains("ask_vault"))

    }

    @Test
    fun askVaultAnswersFromExtractedFileContentAndReturnsFileSource() = runTest {
        val fileDocs = KnowledgeCorpus.fileDocs(
            FileMeta(
                id = "f-9",
                name = "报销制度.docx",
                folder = "财务",
                mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                size = 2048L,
                addedAt = 10L,
                updatedAt = 50L
            ),
            "出差住宿标准：一线城市每晚不超过五百元，其他城市不超过三百元。报销需在出差结束后七个工作日内提交发票。"
        )
        val service = serviceWith(*fileDocs.toTypedArray())
        val out = executor(service, answerer = null).invoke("ask_vault", askArgs("出差住宿标准是多少"), AuditActor.AI)
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Rag
        assertTrue(card.answer.contains("五百元"))
        val source = card.sources.single()
        assertEquals(KnowledgeKind.FILE, source.kind)
        assertEquals("f-9", source.refId)
        assertEquals("报销制度.docx", source.title)
        assertEquals("财务", source.folder)
        assertTrue(source.snippet.contains("住宿"))
        assertFalse("文件正文不应进入模型视图", out.modelView.contains("五百元"))
    }
}
