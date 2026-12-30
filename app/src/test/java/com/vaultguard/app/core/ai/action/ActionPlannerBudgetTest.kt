package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.AiBudget
import com.vaultguard.app.core.ai.AiTier
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPlannerBudgetTest {

    private class RecordingLlm(private val handler: suspend (String, Int) -> String) : ActionLlm {
        val prompts = mutableListOf<String>()
        val maxTokens = mutableListOf<Int>()
        var calls = 0
        override suspend fun generate(prompt: String, maxTokens: Int): String {
            calls++
            prompts.add(prompt)
            this.maxTokens.add(maxTokens)
            return handler(prompt, maxTokens)
        }
    }

    private val validAccount =
        """{"intent":"search_accounts","tool":"search_accounts","args":{"query":"GitHub","limit":5},"confidence":0.9,"needConfirm":false}"""

    @Test
    fun unavailableBudgetSkipsModelAndFallsBackToRules() = runTest {
        val llm = RecordingLlm { _, _ -> validAccount }
        val planner = ActionPlanner(llm = llm, budgetProvider = { AiBudget.UNAVAILABLE })
        val decision = planner.plan("找 GitHub 账号")
        assertTrue(decision is ActionDecision.Fallback)
        val message = (decision as ActionDecision.Fallback).message
        assertTrue(message.contains("不可用"))
        assertTrue(message.contains("规则兜底"))
        assertEquals(0, llm.calls)
    }

    @Test
    fun highBudgetUsesDomainPromptForRoutedInputAndTokens() = runTest {
        val llm = RecordingLlm { _, _ -> validAccount }
        val planner = ActionPlanner(llm = llm, budgetProvider = { AiBudget.forTier(AiTier.HIGH) })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals(listOf(96), llm.maxTokens)
        // v1.14 两阶段路由：MEDIA 域短提示词只带该域工具/示例（示例2、示例6 + 通用示例7），不再带其他域工具与示例1/3/4
        val prompt = llm.prompts.single()
        assertTrue(prompt.contains("search_media"))
        assertTrue(prompt.contains("update_tags"))
        assertFalse(prompt.contains("search_notes"))
        assertFalse(prompt.contains("search_files"))
        assertFalse(prompt.contains("ask_vault"))
        assertFalse(prompt.contains("search_accounts"))
        assertTrue(prompt.contains("示例2："))
        assertTrue(prompt.contains("示例6："))
        assertTrue(prompt.contains("示例7："))
        assertFalse(prompt.contains("示例4："))
    }

    @Test
    fun highBudgetFallsBackToFullPromptWhenDomainIsAmbiguous() = runTest {
        val llm = RecordingLlm { _, _ -> validAccount }
        val planner = ActionPlanner(llm = llm, budgetProvider = { AiBudget.forTier(AiTier.HIGH) })
        val decision = planner.plan("帮我处理一下那个东西")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals(listOf(96), llm.maxTokens)
        assertEquals(1, llm.calls)
        val prompt = llm.prompts.single()
        // 无域信号 → 单阶段全量提示词（4 条示例、全部工具）
        assertTrue(prompt.contains("示例1："))
        assertTrue(prompt.contains("示例4："))
        assertTrue(prompt.contains("search_files"))
        assertTrue(prompt.contains("ask_vault"))
    }

    @Test
    fun mediumBudgetTrimsFewShotAndMaxTokens() = runTest {
        val llm = RecordingLlm { _, _ -> validAccount }
        val planner = ActionPlanner(llm = llm, budgetProvider = { AiBudget.forTier(AiTier.MEDIUM) })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals(listOf(80), llm.maxTokens)
        assertTrue(llm.prompts.single().contains("示例2："))
        assertFalse(llm.prompts.single().contains("示例3："))
        assertFalse(llm.prompts.single().contains("示例4："))
    }

    @Test
    fun lowBudgetUsesSingleShotAndFallsBackWithoutRetry() = runTest {
        val llm = RecordingLlm { _, _ -> "这不是 JSON" }
        val planner = ActionPlanner(llm = llm, budgetProvider = { AiBudget.forTier(AiTier.LOW) })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        val message = (decision as ActionDecision.Fallback).message
        assertTrue(message.contains("单次尝试"))
        assertEquals(1, llm.calls)
        assertEquals(listOf(64), llm.maxTokens)
        assertTrue(llm.prompts.single().contains("示例1："))
        assertFalse(llm.prompts.single().contains("示例2："))
    }

    @Test
    fun lowBudgetStillResolvesValidJson() = runTest {
        val llm = RecordingLlm { _, _ -> validAccount }
        val planner = ActionPlanner(llm = llm, budgetProvider = { AiBudget.forTier(AiTier.LOW) })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Execute)
        assertEquals(1, llm.calls)
    }

    @Test
    fun budgetTimeoutFallsBackWithTimeoutMessage() = runTest {
        val llm = RecordingLlm { _, _ ->
            delay(1_000)
            validAccount
        }
        val budget = AiBudget.forTier(AiTier.LOW).copy(timeoutMs = 50L)
        val planner = ActionPlanner(llm = llm, budgetProvider = { budget })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        val message = (decision as ActionDecision.Fallback).message
        assertTrue(message.contains("超时"))
        assertEquals(1, llm.calls)
    }

    @Test
    fun retryUsesBudgetTimeoutToo() = runTest {
        val counter = intArrayOf(0)
        val timed = RecordingLlm { _, _ ->
            counter[0]++
            if (counter[0] == 1) {
                "坏输出"
            } else {
                delay(1_000)
                validAccount
            }
        }
        val budget = AiBudget.forTier(AiTier.MEDIUM).copy(timeoutMs = 50L)
        val planner = ActionPlanner(llm = timed, budgetProvider = { budget })
        val decision = planner.plan("帮我找一下上周的照片")
        assertTrue(decision is ActionDecision.Fallback)
        assertTrue((decision as ActionDecision.Fallback).message.contains("超时"))
        assertEquals(2, timed.calls)
    }

    @Test
    fun plannerReadsLatestBudgetFromProvider() = runTest {
        var current = AiBudget.UNAVAILABLE
        val llm = RecordingLlm { _, _ -> validAccount }
        val planner = ActionPlanner(llm = llm, budgetProvider = { current })
        assertTrue(planner.plan("帮我找一下上周的照片") is ActionDecision.Fallback)
        assertEquals(0, llm.calls)
        current = AiBudget.forTier(AiTier.HIGH)
        assertTrue(planner.plan("帮我找一下上周的照片") is ActionDecision.Execute)
        assertEquals(1, llm.calls)
    }

    @Test
    fun zeroFewShotStillIncludesToolGuide() = runTest {
        val prompt = ActionPrompts.buildUserPrompt("找 GitHub 账号", fewShotCount = 0)
        assertTrue(prompt.contains("search_accounts"))
        assertFalse(prompt.contains("示例1："))
        assertEquals("", ActionPrompts.fewShot(0))
    }
}
