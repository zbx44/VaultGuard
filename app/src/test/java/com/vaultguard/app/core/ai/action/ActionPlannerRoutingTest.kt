package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.AiBudget
import com.vaultguard.app.core.ai.AiTier
import com.vaultguard.app.core.ai.tools.ToolDomain
import com.vaultguard.app.core.ai.tools.ToolRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.14.0 两阶段路由：规则选域 → 域内短提示词规划；歧义/LOW 档退化单阶段；域内解析失败用全量提示词重试一次 */
class ActionPlannerRoutingTest {

    private class ScriptedLlm(private val outputs: List<String>) : ActionLlm {
        val prompts = mutableListOf<String>()
        val maxTokens = mutableListOf<Int>()
        override suspend fun generate(prompt: String, maxTokens: Int): String {
            prompts.add(prompt)
            this.maxTokens.add(maxTokens)
            return outputs.getOrNull(prompts.size - 1) ?: error("没有更多预置输出")
        }
    }

    private fun planner(budget: AiBudget, vararg outputs: String): Pair<ActionPlanner, ScriptedLlm> {
        val llm = ScriptedLlm(outputs.toList())
        return ActionPlanner(llm, budgetProvider = { budget }) to llm
    }

    private val toolLine = Regex("^- [a-z][a-z0-9_]*\\|")

    /** 提示词里的工具说明行数量（形如“- search_media|mediaType=photo …”） */
    private fun guideLines(prompt: String): Int = prompt.lines().count { toolLine.containsMatchIn(it) }

    @Test
    fun mediaDomainPromptOnlyContainsMediaToolsRulesAndExamples() = runTest {
        val (planner, llm) = planner(AiBudget.forTier(AiTier.HIGH), "update_tags|mediaIds=m-1|add=旅行")
        val decision = planner.plan("给图片 m-1 加旅行标签")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals("update_tags", (decision as ActionDecision.Execute).plan.tool)
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains("属于「照片/视频」类"))
        assertTrue(prompt.contains("search_media"))
        assertTrue(prompt.contains("update_tags"))
        assertTrue(prompt.contains("打标签用 update_tags"))
        assertTrue(prompt.contains("示例2："))
        assertTrue(prompt.contains("示例6："))
        assertTrue(prompt.contains("示例7："))
        assertFalse(prompt.contains("search_accounts"))
        assertFalse(prompt.contains("search_notes"))
        assertFalse(prompt.contains("create_note"))
        assertFalse(prompt.contains("search_files"))
        assertFalse(prompt.contains("ask_vault"))
        assertFalse(prompt.contains("示例3："))
        assertEquals(2, guideLines(prompt))
    }

    @Test
    fun ragDomainPromptOnlyExposesAskVault() = runTest {
        val (planner, llm) = planner(AiBudget.forTier(AiTier.HIGH), "ask_vault|question=报销流程")
        val decision = planner.plan("我之前记的报销流程是什么")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals("ask_vault", (decision as ActionDecision.Execute).plan.tool)
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains("属于「资料问答」类"))
        assertTrue(prompt.contains("ask_vault"))
        assertTrue(prompt.contains("示例4："))
        assertTrue(prompt.contains("示例7："))
        assertFalse(prompt.contains("search_notes"))
        assertFalse(prompt.contains("search_media"))
        assertFalse(prompt.contains("search_files"))
        assertFalse(prompt.contains("示例2："))
        assertEquals(1, guideLines(prompt))
    }

    @Test
    fun ambiguousInputUsesSingleStageFullPromptWithOneCall() = runTest {
        // “记的”(RAG 2 分) 与“笔记”(NOTE 2 分) 并列 → 不路由，直接全量提示词
        val (planner, llm) = planner(AiBudget.forTier(AiTier.HIGH), "search_notes|query=上周")
        val decision = planner.plan("我上周记的笔记是什么")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals("search_notes", (decision as ActionDecision.Execute).plan.tool)
        assertEquals(1, llm.prompts.size)
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains("search_accounts"))
        assertTrue(prompt.contains("search_media"))
        assertTrue(prompt.contains("search_notes"))
        assertTrue(prompt.contains("search_files"))
        assertTrue(prompt.contains("ask_vault"))
        assertTrue(prompt.contains("示例4："))
        assertEquals(12, guideLines(prompt))
    }

    @Test
    fun lowBudgetSkipsRoutingAndUsesSingleStagePrompt() = runTest {
        // 同一句话在 HIGH 档会路由到 MEDIA（2 个工具）；LOW 档退化为单阶段全量短表（12 个工具、1 条示例）
        val text = "帮我找一下上周的照片"
        val (planner, llm) = planner(AiBudget.forTier(AiTier.LOW), "search_media|mediaType=photo")
        val decision = planner.plan(text)
        assertTrue(decision is ActionDecision.Execute)
        assertEquals(1, llm.prompts.size)
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains("示例1："))
        assertFalse(prompt.contains("示例2："))
        assertEquals(12, guideLines(prompt))

        val full = ActionPrompts.buildUserPrompt(text, fewShotCount = 4)
        val domain = ActionPrompts.buildDomainUserPrompt(text, ToolDomain.MEDIA, fewShotCount = 4)
        assertTrue("域内提示词应明显短于全量提示词", domain.length < full.length * 0.6)
    }

    @Test
    fun everyDomainPromptIsShorterAndExposesFewerToolsThanFullPrompt() {
        val text = "示例请求"
        val full = ActionPrompts.buildUserPrompt(text, fewShotCount = 4)
        val expectedToolCounts = mapOf(
            ToolDomain.ACCOUNT to 1,
            ToolDomain.MEDIA to 2,
            ToolDomain.NOTE to 4,
            ToolDomain.FILE to 4,
            ToolDomain.RAG to 1
        )
        assertEquals(12, guideLines(full))
        for ((domain, expectedTools) in expectedToolCounts) {
            val domainPrompt = ActionPrompts.buildDomainUserPrompt(text, domain, fewShotCount = 4)
            assertEquals("$domain 工具数", expectedTools, guideLines(domainPrompt))
            assertTrue("$domain 域内提示词应明显短于全量提示词", domainPrompt.length < full.length * 0.65)
            assertTrue("$domain 域内提示词仍带 unknown 兜底", domainPrompt.contains("unknown"))
            assertTrue("$domain 域内提示词仍带输出约束", domainPrompt.contains("只输出一行"))
        }
    }

    @Test
    fun domainPromptCarriesOnlyItsOwnRule() {
        val filePrompt = ActionPrompts.buildDomainUserPrompt("找文件", ToolDomain.FILE, fewShotCount = 4)
        assertTrue(filePrompt.contains("rename_file"))
        assertTrue(filePrompt.contains("move_file"))
        assertFalse(filePrompt.contains("记一下"))
        assertFalse(filePrompt.contains("search_media"))
        assertFalse(filePrompt.contains("ask_vault"))

        val notePrompt = ActionPrompts.buildDomainUserPrompt("记笔记", ToolDomain.NOTE, fewShotCount = 4)
        assertTrue(notePrompt.contains("create_note"))
        assertFalse(notePrompt.contains("search_files"))
        assertFalse(notePrompt.contains("search_media"))
    }

    @Test
    fun domainParseFailureRetriesOnceWithFullPrompt() = runTest {
        val (planner, llm) = planner(
            AiBudget.forTier(AiTier.HIGH),
            "这不是指令",
            "search_media|mediaType=photo|query=身份证"
        )
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Execute)
        val plan = (decision as ActionDecision.Execute).plan
        assertEquals("search_media", plan.tool)
        assertEquals("身份证", plan.args.query)
        assertEquals(2, llm.prompts.size)
        assertFalse("第一次为域内短提示词", llm.prompts[0].contains("search_files"))
        val retry = llm.prompts[1]
        assertTrue("重试改用单阶段全量提示词", retry.contains("search_files") && retry.contains("search_accounts"))
        assertTrue(retry.contains("上一次输出格式不对"))
        assertTrue(retry.contains("这不是指令"))
    }

    @Test
    fun domainParseFailureTwiceFallsBackWithoutThirdCall() = runTest {
        val (planner, llm) = planner(AiBudget.forTier(AiTier.HIGH), "乱码一", "乱码二")
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        assertEquals(2, llm.prompts.size)
        assertTrue((decision as ActionDecision.Fallback).message.contains("换个说法"))
    }

    @Test
    fun routedUnknownAsksForClarificationWithoutSecondCall() = runTest {
        val (planner, llm) = planner(AiBudget.forTier(AiTier.HIGH), "unknown")
        val decision = planner.plan("修改 GitHub 密码")
        assertTrue(decision is ActionDecision.Clarify)
        assertEquals(1, llm.prompts.size)
        assertTrue(llm.prompts.single().contains("属于「账号」类"))
    }

    @Test
    fun routedTimeoutFallsBackAsUnavailableWithSingleCall() = runTest {
        val llm = object : ActionLlm {
            var calls = 0
            override suspend fun generate(prompt: String, maxTokens: Int): String {
                calls++
                delay(500)
                return "search_media|mediaType=photo"
            }
        }
        val budget = AiBudget.forTier(AiTier.HIGH).copy(timeoutMs = 30L)
        val planner = ActionPlanner(llm, budgetProvider = { budget })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        assertTrue((decision as ActionDecision.Fallback).message.contains("超时"))
        assertEquals(1, llm.calls)
    }

    @Test
    fun examplesForSelectsDomainExamplesKeepingOriginalNumbers() {
        val media2 = ActionPrompts.examplesFor(ToolDomain.MEDIA, 2)
        assertTrue(media2.contains("示例2："))
        assertTrue(media2.contains("示例6："))
        assertFalse(media2.contains("示例7："))
        assertFalse(media2.contains("示例3："))

        val media4 = ActionPrompts.examplesFor(ToolDomain.MEDIA, 4)
        assertTrue(media4.contains("示例7："))
        assertFalse(media4.contains("示例4："))

        val rag = ActionPrompts.examplesFor(ToolDomain.RAG, 4)
        assertTrue(rag.contains("示例4："))
        assertTrue(rag.contains("示例7："))
        assertFalse(rag.contains("示例2："))

        val note1 = ActionPrompts.examplesFor(ToolDomain.NOTE, 1)
        assertTrue(note1.contains("示例3："))
        assertFalse(note1.contains("示例7："))

        assertEquals("", ActionPrompts.examplesFor(ToolDomain.FILE, 0))
        assertEquals(7, ActionPrompts.FEW_SHOT_EXAMPLES.size)
    }

    @Test
    fun domainPromptSanitizesUserText() {
        val prompt = ActionPrompts.buildDomainUserPrompt("找照片\u0007\n第二行", ToolDomain.MEDIA, fewShotCount = 2)
        assertTrue(prompt.contains("用户：找照片 \n第二行"))
        assertFalse(prompt.contains("\u0007"))
        assertTrue(prompt.contains(ToolRegistry.TOOL_SEARCH_MEDIA))
    }
}
