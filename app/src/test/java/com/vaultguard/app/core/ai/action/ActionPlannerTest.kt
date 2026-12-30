package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.tools.ArgType
import com.vaultguard.app.core.ai.tools.ToolDomain
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.ai.tools.ToolSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPlannerTest {

    private class ScriptedLlm(private val outputs: ArrayDeque<String>) : ActionLlm {
        val prompts = mutableListOf<String>()
        override suspend fun generate(prompt: String, maxTokens: Int): String {
            prompts.add(prompt)
            return outputs.removeFirstOrNull() ?: error("没有更多预置输出")
        }
    }

    private fun planner(vararg outputs: String, minConfidence: Double = 0.6): Pair<ActionPlanner, ScriptedLlm> {
        val llm = ScriptedLlm(ArrayDeque(outputs.toList()))
        return ActionPlanner(llm, minConfidence) to llm
    }

    private val validAccount =
        """{"intent":"search_accounts","tool":"search_accounts","args":{"query":"GitHub","limit":5},"confidence":0.9,"needConfirm":false}"""
    private val validTags =
        """{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1"],"add":["旅行"]},"confidence":0.85,"needConfirm":false}"""

    @Test
    fun executesReadOnlyPlanWithoutConfirmation() = runTest {
        val (planner, llm) = planner(validAccount)
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Execute)
        val plan = (decision as ActionDecision.Execute).plan
        assertEquals("search_accounts", plan.tool)
        assertEquals("GitHub", plan.args.query)
        assertFalse(plan.needConfirm)
        assertEquals(1, llm.prompts.size)
        assertTrue(llm.prompts.first().contains("帮我找一下上周的照片"))
    }

    @Test
    fun forcesNeedConfirmForWriteTools() = runTest {
        val (planner, _) = planner(validTags)
        val decision = planner.plan("给这张照片加旅行标签") as ActionDecision.Execute
        assertEquals("update_tags", decision.plan.tool)
        assertTrue(decision.plan.needConfirm)
    }

    @Test
    fun forcesNoConfirmForReadOnlyToolsEvenIfModelSaysTrue() = runTest {
        val raw = """{"intent":"search_accounts","tool":"search_accounts","args":{"query":"银行"},"confidence":0.9,"needConfirm":true}"""
        val (planner, _) = planner(raw)
        val decision = planner.plan("找银行账号") as ActionDecision.Execute
        assertFalse(decision.plan.needConfirm)
    }

    @Test
    fun lowConfidenceAsksForClarification() = runTest {
        val raw = """{"intent":"search_media","tool":"search_media","args":{"mediaType":"any"},"confidence":0.3,"needConfirm":false}"""
        val (planner, _) = planner(raw)
        val decision = planner.plan("找那个东西")
        assertTrue(decision is ActionDecision.Clarify)
        val question = (decision as ActionDecision.Clarify).question
        assertTrue(question.isNotBlank())
    }

    @Test
    fun unknownIntentAsksForClarification() = runTest {
        val raw = """{"intent":"unknown","tool":null,"args":{},"confidence":0.95,"needConfirm":false}"""
        val (planner, _) = planner(raw)
        val decision = planner.plan("帮我给张三转账 100 元")
        assertTrue(decision is ActionDecision.Clarify)
        assertEquals(Intent.UNKNOWN, (decision as ActionDecision.Clarify).plan?.intent)
    }

    @Test
    fun retriesOnceAfterInvalidJsonThenSucceeds() = runTest {
        val (planner, llm) = planner("这不是 JSON", validAccount)
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals(2, llm.prompts.size)
        assertTrue(llm.prompts[1].contains("无法解析") || llm.prompts[1].contains("JSON"))
    }

    @Test
    fun fallsBackAfterTwoFailures() = runTest {
        val (planner, llm) = planner("坏输出一", "坏输出二")
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        assertTrue((decision as ActionDecision.Fallback).message.isNotBlank())
        assertEquals(2, llm.prompts.size)
    }

    @Test
    fun fallsBackWhenModelUnavailable() = runTest {
        val llm = object : ActionLlm {
            var calls = 0
            override suspend fun generate(prompt: String, maxTokens: Int): String {
                calls++
                error("尚未导入本地模型文件")
            }
        }
        val planner = ActionPlanner(llm)
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        assertTrue((decision as ActionDecision.Fallback).message.contains("本地 AI 暂时不可用"))
        assertEquals(1, llm.calls)
    }

    @Test
    fun blankInputClarifiesWithoutCallingModel() = runTest {
        val (planner, llm) = planner()
        val decision = planner.plan("   ")
        assertTrue(decision is ActionDecision.Clarify)
        assertTrue(llm.prompts.isEmpty())
    }

    @Test
    fun unknownIntentForAccountQueryFallsBackToRuleSearch() = runTest {
        val unknown = """{"intent":"unknown","tool":"","args":{},"confidence":0.9,"needConfirm":false}"""
        val cases = mapOf(
            "文档中台密码" to "文档中台",
            "文档中台账号密码" to "文档中台",
            "个人信息里面文档中台密码" to "文档中台",
            "帮我找一下 GitHub 的账号" to "GitHub"
        )
        for ((text, expected) in cases) {
            val (planner, _) = planner(unknown)
            val decision = planner.plan(text)
            assertTrue("$text 应走规则兜底执行", decision is ActionDecision.Execute)
            val plan = (decision as ActionDecision.Execute).plan
            assertEquals("search_accounts", plan.tool)
            assertEquals(expected, plan.args.query)
            assertFalse(plan.needConfirm)
        }
    }

    @Test
    fun ruleFallbackAlsoCoversLowConfidenceAccountPlans() = runTest {
        val weak = """{"intent":"search_accounts","tool":"search_accounts","args":{"query":"账号"},"confidence":0.3,"needConfirm":false}"""
        val (planner, _) = planner(weak)
        val decision = planner.plan("文档中台账号")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals("文档中台", (decision as ActionDecision.Execute).plan.args.query)
    }

    @Test
    fun ruleFallbackNeverTakesOverWritesOrMedia() = runTest {
        val unknown = """{"intent":"unknown","tool":"","args":{},"confidence":0.9,"needConfirm":false}"""
        for (text in listOf("修改 GitHub 密码", "删除我的账号", "把文档中台的密码转给同事", "找一下有账号的照片")) {
            val (planner, _) = planner(unknown)
            assertTrue("$text 不应被规则接管", planner.plan(text) is ActionDecision.Clarify)
        }
    }

    @Test
    fun clearAccountQuerySkipsModelForInstantAnswer() = runTest {
        // 旧版对“文档中台密码”也要先跑一次模型（数秒）；现在规则快路径直接出结果
        val (planner, llm) = planner()
        val decision = planner.plan("文档中台密码")
        assertTrue(decision is ActionDecision.Execute)
        val plan = (decision as ActionDecision.Execute).plan
        assertEquals("search_accounts", plan.tool)
        assertEquals("文档中台", plan.args.query)
        assertTrue("命中规则快路径时不应调用模型", llm.prompts.isEmpty())
    }

    @Test
    fun acceptsCompactOneLinePlanWithoutJson() = runTest {
        val (planner, llm) = planner("search_media|mediaType=photo|query=身份证|timeRange=last_week")
        val decision = planner.plan("帮我找一下上周的身份证照片")
        assertTrue(decision is ActionDecision.Execute)
        val plan = (decision as ActionDecision.Execute).plan
        assertEquals("search_media", plan.tool)
        assertEquals("photo", plan.args.mediaType)
        assertEquals("身份证", plan.args.query)
        assertEquals("last_week", plan.args.timeRange)
        assertEquals(1, llm.prompts.size)
    }

    @Test
    fun compactUnknownAsksForClarification() = runTest {
        val (planner, _) = planner("unknown")
        val decision = planner.plan("帮我给张三转账一百元")
        assertTrue(decision is ActionDecision.Clarify)
    }

    @Test
    fun ruleKeywordExtractionHandlesCommonPhrasings() {
        assertEquals("文档中台", RulePlanner.extractKeyword("请问文档中台的密码是多少"))
        assertEquals("文档中台", RulePlanner.extractKeyword("查一下 文档中台 的 密码"))
        assertEquals("文档中台", RulePlanner.extractKeyword("文档中台 账号 密码"))
        assertEquals("微信", RulePlanner.extractKeyword("我的微信登录密码"))
        assertEquals(null, RulePlanner.extractKeyword("密码"))
        assertEquals(null, RulePlanner.extractKeyword("账号密码是什么"))
    }

    private fun registryWith(spec: ToolSpec): ToolRegistry =
        ToolRegistry(ToolRegistry.createDefault().all() + spec)

    private fun noteToolSpec(plannerVisible: Boolean = true) = ToolSpec(
        name = "create_memo",
        description = "新建一条加密笔记（写操作，必须用户确认后执行）",
        domain = ToolDomain.NOTE,
        keywords = listOf("笔记", "记录"),
        argSchema = mapOf("title" to ArgType.STRING, "content" to ArgType.STRING),
        readOnly = false,
        needConfirm = true,
        plannerVisible = plannerVisible,
        argMaxLengths = mapOf("title" to 80, "content" to 5000),
        allowPathLikeArgs = setOf("content"),
        requiredArgs = listOf("title")
    ) { _, _ -> error("测试不执行") }

    @Test
    fun newPlannerVisibleWriteToolIsSpecDrivenNeedsConfirmAndAppearsInPrompt() = runTest {
        val registry = registryWith(noteToolSpec())
        val llm = ScriptedLlm(ArrayDeque(listOf("create_memo|title=会议记录|content=下周三复盘：带/斜杠的内容")))
        val planner = ActionPlanner(llm, registry = registry)
        val decision = planner.plan("帮我记一下周三复盘")
        assertTrue(decision is ActionDecision.Execute)
        val plan = (decision as ActionDecision.Execute).plan
        assertEquals("create_memo", plan.tool)
        assertEquals(Intent.ofTool("create_memo"), plan.intent)
        assertEquals("会议记录", plan.args.text("title"))
        assertEquals("下周三复盘：带/斜杠的内容", plan.args.text("content"))
        // 旧实现按 tool != "update_tags" 判只读，新写工具会被误判为免确认；现由 ToolSpec.needConfirm 决定
        assertTrue("新写工具必须要求确认", plan.needConfirm)
        val prompt = llm.prompts.single()
        assertTrue("提示词应自动包含新工具", prompt.contains("create_memo"))
        assertTrue(prompt.contains("新建一条加密笔记"))
    }

    @Test
    fun registeredButNonPlannerVisibleToolIsNotExecutedAndHiddenFromPrompt() = runTest {
        val registry = registryWith(noteToolSpec(plannerVisible = false))
        val llm = ScriptedLlm(ArrayDeque(listOf("create_memo|title=会议记录")))
        val planner = ActionPlanner(llm, registry = registry)
        val decision = planner.plan("帮我记一下周三复盘")
        assertFalse(decision is ActionDecision.Execute)
        assertFalse("未暴露给规划器的工具不应出现在提示词", llm.prompts.first().contains("create_memo"))
    }
}
