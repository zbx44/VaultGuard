package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.AiBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** 本地 LLM 的文本生成入口（测试中可用 fake 替换，不依赖真实模型） */
fun interface ActionLlm {
    suspend fun generate(prompt: String, maxTokens: Int): String
}

/**
 * 把用户自然语言变成 [ActionDecision]：
 * 1. 从预算提供者读取本地 AI 自检档位对应的 [AiBudget]（maxTokens / 超时 / 重试 / few-shot 数量）；
 * 2. 预算为「不可用」时不再调用模型，直接走规则兜底（AI 入口在界面层同步关闭）；
 * 3. 明确的账号/密码类查询先走 [RulePlanner] 规则快路径，立即返回结果、不调用模型；
 * 4. 其余请求让本地模型按预算内的 few-shot 提示词输出一行指令，严格解析；
 * 5. 解析失败或超时时按预算重试（0 次则直接兜底），仍失败走 [ActionDecision.Fallback]；
 * 6. 低置信度或未知意图走 [ActionDecision.Clarify]（追问，不猜）。
 */
class ActionPlanner(
    private val llm: ActionLlm,
    private val minConfidence: Double = DEFAULT_MIN_CONFIDENCE,
    private val budgetProvider: () -> AiBudget = { AiBudget.DEFAULT }
) {
    suspend fun plan(userText: String): ActionDecision {
        val budget = budgetProvider()
        if (!budget.available) {
            return ActionDecision.Fallback(
                "本地 AI 当前不可用（预算档位：${budget.tier.label}）。已切换为规则兜底，请直接使用下方入口手动查找。"
            )
        }
        val input = ActionPrompts.sanitizeUserText(userText)
        if (input.isBlank()) {
            return ActionDecision.Clarify("请告诉我想做什么，例如「找 GitHub 账号」或「找上周的照片」。")
        }
        // 规则快路径：明确的账号/密码类查询直接按关键词检索，不调用模型（0.8B 模型一次规划要数秒）
        RulePlanner.fallback(input)?.let { return ActionDecision.Execute(it) }
        val maxTokens = budget.maxTokens.coerceAtLeast(1)
        val retries = budget.retries.coerceAtLeast(0)
        val first = callLlm(
            ActionPrompts.buildUserPrompt(input, budget.fewShotCount),
            maxTokens,
            budget.timeoutMs
        ).getOrElse { t -> return unavailableFallback(t) }
        when (val parsed = ActionPlanParser.parse(first)) {
            is PlanParseResult.Success -> return resolveWithRuleFallback(parsed.plan, input)
            is PlanParseResult.Failure -> {
                if (retries <= 0) {
                    return ActionDecision.Fallback(
                        "本地 AI 输出不符合要求（当前预算：${budget.tier.label}档 · 单次尝试），" +
                            "已切换为规则兜底，请直接使用下方入口手动查找。"
                    )
                }
                val second = callLlm(
                    ActionPrompts.buildRetryPrompt(input, first, parsed.reason, budget.fewShotCount),
                    maxTokens,
                    budget.timeoutMs
                ).getOrElse { t -> return unavailableFallback(t) }
                return when (val retried = ActionPlanParser.parse(second)) {
                    is PlanParseResult.Success -> resolveWithRuleFallback(retried.plan, input)
                    is PlanParseResult.Failure -> ActionDecision.Fallback(
                        "没能理解这句话，可以换个说法再试，或点击下方入口手动查找。"
                    )
                }
            }
        }
    }

    /**
     * 模型解析成功后归类；若模型把明显的账号查询误判为 unknown / 低置信度，用规则兜底还原为
     * search_accounts（只接管账号类只读查询，写操作与媒体请求仍走追问），避免小模型对短句失灵。
     */
    private fun resolveWithRuleFallback(plan: ActionPlan, input: String): ActionDecision {
        val decision = decide(plan)
        if (decision is ActionDecision.Clarify) {
            RulePlanner.fallback(input)?.let { return ActionDecision.Execute(it) }
        }
        return decision
    }

    /** 按预算超时调用模型；超时转为可读错误，外层取消照常向上传播 */
    private suspend fun callLlm(prompt: String, maxTokens: Int, timeoutMs: Long): Result<String> = try {
        val text = if (timeoutMs > 0L) {
            withTimeout(timeoutMs) { llm.generate(prompt, maxTokens) }
        } else {
            llm.generate(prompt, maxTokens)
        }
        Result.success(text)
    } catch (t: TimeoutCancellationException) {
        Result.failure(IllegalStateException("推理超时（>${timeoutMs} ms）", t))
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        Result.failure(t)
    }

    private fun unavailableFallback(t: Throwable): ActionDecision.Fallback =
        ActionDecision.Fallback(
            "本地 AI 暂时不可用（${t.message ?: "模型未就绪"}）。可以到「设置 → 本地 AI 性能自检」检测，或直接使用下方入口手动查找。"
        )

    /** 把已解析的计划归为执行 / 追问 */
    fun decide(plan: ActionPlan): ActionDecision {
        val tool = plan.tool
        if (plan.intent == Intent.UNKNOWN || tool == null || tool !in ActionPlanParser.ALLOWED_TOOLS) {
            return ActionDecision.Clarify(
                "我还不太确定你想做什么。可以找账号、找照片/视频，或给图片加标签；也可以直接点下方入口。",
                plan
            )
        }
        if (plan.confidence < minConfidence) {
            return ActionDecision.Clarify(
                clarifyQuestion(plan),
                plan
            )
        }
        // 只读工具不需要确认；写工具一律需要确认
        val readOnly = tool != "update_tags"
        return ActionDecision.Execute(plan.copy(needConfirm = if (readOnly) false else true))
    }

    private fun clarifyQuestion(plan: ActionPlan): String = when (plan.intent) {
        Intent.SEARCH_ACCOUNTS -> "你是想查哪方面的账号？可以告诉我网站名、标题或标签。"
        Intent.SEARCH_MEDIA -> "你是想找照片还是视频？大概是什么内容或时间范围？"
        Intent.UPDATE_TAGS -> "要给哪些图片/视频加标签？请说得再具体些。"
        Intent.UNKNOWN -> "我还不太确定你想做什么，可以换个说法再试。"
    }

    companion object {
        const val DEFAULT_MIN_CONFIDENCE = 0.6
    }
}
