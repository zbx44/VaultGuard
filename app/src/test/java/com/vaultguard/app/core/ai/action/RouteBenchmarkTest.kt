package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.AiBudget
import com.vaultguard.app.core.ai.AiTier
import com.vaultguard.app.core.ai.tools.ToolRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 两阶段路由对比测试（v1.14.0）：在 14 条标注话术上比较单阶段全量提示词与两阶段（规则选域 + 域内短提示词）。
 * - 路由召回、候选工具数、提示词字符数与模型调用次数均为真实计算；
 * - “模拟准确率”采用显式假设的误选模型：候选工具 m 个时选对概率 p(m) = 1 / (1 + 0.12 × (m - 1))，
 *   仅用于把“候选越多越容易选错”的机制量化为数字，不代表真机 0.8B 模型的实测准确率。
 */
class RouteBenchmarkTest {

    private data class Case(val text: String, val expectedOutput: String, val expectedTool: String?)

    private val cases = listOf(
        Case("帮我找一下上周的身份证照片", "search_media|mediaType=photo|query=身份证|timeRange=last_week", "search_media"),
        Case("给图片 m-1 加旅行标签", "update_tags|mediaIds=m-1|add=旅行", "update_tags"),
        Case("找一下所有的视频", "search_media|mediaType=video", "search_media"),
        Case("帮我记一条笔记：周三复盘，下周三前完成排期", "create_note|title=周三复盘|content=下周三前完成排期", "create_note"),
        Case("找一下关于会议的笔记", "search_notes|query=会议", "search_notes"),
        Case("删除笔记 n-1", "delete_note|noteIds=n-1", "delete_note"),
        Case("找一下预算表的文件", "search_files|query=预算", "search_files"),
        Case("把文件 f-1 重命名为年度预算", "rename_file|fileId=f-1|newName=年度预算", "rename_file"),
        Case("把文件 f-1 移到工作报告", "move_file|fileId=f-1|folder=工作报告", "move_file"),
        Case("之前记的报销流程是什么", "ask_vault|question=报销流程", "ask_vault"),
        Case("资料里有没有写路由器的事", "ask_vault|question=路由器", "ask_vault"),
        Case("我记过的东西里有没有报销流程", "ask_vault|question=报销流程", "ask_vault"),
        // 域信号并列（记的 vs 笔记）→ 不路由，退化单阶段全量提示词
        Case("我上周记的笔记是什么", "search_notes|query=上周", "search_notes"),
        // 规则快路径拒绝（“修改”类写操作不接管）→ 账号域内无可用工具 → 追问
        Case("修改我的账号密码", "unknown", null)
    )

    /** 理想模型：目标工具出现在提示词的可用工具列表里就输出它，否则 unknown（用于测“路由召回”） */
    private class OracleLlm(private val expectedOutput: String) : ActionLlm {
        val prompts = mutableListOf<String>()
        override suspend fun generate(prompt: String, maxTokens: Int): String {
            prompts.add(prompt)
            if (expectedOutput == "unknown") return "unknown"
            val tool = expectedOutput.substringBefore('|')
            return if (prompt.lines().any { it.startsWith("- $tool|") }) expectedOutput else "unknown"
        }
    }

    private fun countListedTools(prompt: String): Int =
        prompt.lines().count { TOOL_LINE.containsMatchIn(it) }

    /** 模拟误选模型：候选 m 个时选对概率 1/(1+0.12×(m-1)) */
    private fun expectedAccuracy(candidates: Int): Double = 1.0 / (1.0 + CONFUSION * (candidates - 1))

    @Test
    fun twoStageRoutingKeepsRecallWhileShrinkingCandidatesPromptAndCalls() = runTest {
        val registry = ToolRegistry.createDefault()
        val fullCandidates = registry.plannerVisible().size
        assertEquals(12, fullCandidates)
        val budget = AiBudget.forTier(AiTier.HIGH)

        var singleChars = 0
        var twoStageChars = 0
        var twoStageCandidates = 0
        var totalCalls = 0
        var correct = 0
        var singleExpected = 0.0
        var twoStageExpected = 0.0

        for (case in cases) {
            // 单阶段基线：同一预算档位的全量提示词（12 个工具）
            val fullPrompt = ActionPrompts.buildUserPrompt(case.text, budget.fewShotCount, registry)
            singleChars += fullPrompt.length
            singleExpected += expectedAccuracy(fullCandidates)

            // 两阶段：真实走 ActionPlanner（规则选域 → 域内短提示词；歧义退化单阶段）
            val llm = OracleLlm(case.expectedOutput)
            val planner = ActionPlanner(llm, budgetProvider = { budget }, registry = registry)
            val decision = planner.plan(case.text)
            totalCalls += llm.prompts.size
            val prompt = llm.prompts.single()
            twoStageChars += prompt.length
            twoStageCandidates += countListedTools(prompt)
            twoStageExpected += expectedAccuracy(countListedTools(prompt))

            val expectedTool = case.expectedTool
            if (expectedTool == null) {
                assertTrue("「${case.text}」应追问", decision is ActionDecision.Clarify)
            } else {
                val tool = (decision as? ActionDecision.Execute)?.plan?.tool
                assertEquals("「${case.text}」应识别为 $expectedTool", expectedTool, tool)
            }
            correct++
        }

        val n = cases.size
        val singleAvgChars = singleChars.toDouble() / n
        val twoStageAvgChars = twoStageChars.toDouble() / n
        val twoStageAvgCandidates = twoStageCandidates.toDouble() / n
        val singleAcc = singleExpected / n
        val twoStageAcc = twoStageExpected / n

        assertEquals("全部话术应识别成功（路由召回 100%）", n, correct)
        assertEquals("两阶段路由不增加模型调用次数（每句 1 次）", n, totalCalls)
        assertTrue(
            "域内候选工具数应明显少于全量（$twoStageAvgCandidates vs $fullCandidates）",
            twoStageAvgCandidates <= fullCandidates * 0.4
        )
        assertTrue(
            "域内提示词应明显短于全量（$twoStageAvgChars vs $singleAvgChars 字符）",
            twoStageAvgChars < singleAvgChars * 0.6
        )
        assertTrue(
            "模拟准确率应显著高于单阶段（$twoStageAcc vs $singleAcc）",
            twoStageAcc >= singleAcc + 0.3
        )
        assertTrue("模拟准确率不应低于 0.8（实际 $twoStageAcc）", twoStageAcc >= 0.8)
        println(
            "ROUTE_BENCH n=$n singleAvgChars=${"%.0f".format(singleAvgChars)} twoStageAvgChars=${"%.0f".format(twoStageAvgChars)} " +
                "singleCandidates=$fullCandidates twoStageAvgCandidates=${"%.1f".format(twoStageAvgCandidates)} " +
                "singleExpectedAcc=${"%.2f".format(singleAcc)} twoStageExpectedAcc=${"%.2f".format(twoStageAcc)} calls=$totalCalls"
        )
    }

    private companion object {
        const val CONFUSION = 0.12
        val TOOL_LINE = Regex("^- [a-z][a-z0-9_]*\\|")
    }
}
