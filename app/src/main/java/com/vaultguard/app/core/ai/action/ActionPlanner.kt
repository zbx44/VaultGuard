package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.AiBudget
import com.vaultguard.app.core.ai.AiTier
import com.vaultguard.app.core.ai.tools.ToolDomain
import com.vaultguard.app.core.ai.tools.ToolRegistry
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
 * 4. 两阶段路由（v1.14）：第一阶段 [DomainRouter] 用规则选域（HIGH/MEDIUM 档）；命中唯一域时
 *    第二阶段只带该域工具/规则/示例的短提示词生成一行指令；LOW 档预算紧、或规则信号不明确
 *    （无信号/并列）时不路由，直接用单阶段全量提示词；
 * 5. 域内提示词解析失败时，改用单阶段全量提示词重试一次（放宽兜底，不多于原重试次数）；
 * 6. 解析失败或超时按预算重试（0 次则直接兜底），仍失败走 [ActionDecision.Fallback]；
 * 7. 低置信度或未知意图走 [ActionDecision.Clarify]（追问，不猜）。
 *
 * v1.10 起工具集合、参数白名单与是否需要确认全部从 [registry] 的 ToolSpec 派生，
 * 新增工具只需注册 spec，规划器本身不再写死任何工具名。
 */
class ActionPlanner(
    private val llm: ActionLlm,
    private val minConfidence: Double = DEFAULT_MIN_CONFIDENCE,
    private val budgetProvider: () -> AiBudget = { AiBudget.DEFAULT },
    private val registry: ToolRegistry = ToolRegistry.createDefault()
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
        // 两阶段路由第一阶段：LOW 档位（无重试、maxTokens 最小）退化为单阶段短提示词；其余按规则选域
        val domain = if (budget.tier == AiTier.LOW) null else DomainRouter.routeByRules(input)
        return if (domain != null) {
            planWithinDomain(input, domain, budget, maxTokens)
        } else {
            planSingleStage(input, budget, maxTokens)
        }
    }

    /**
     * 第二阶段（域内规划）：只带该域工具、规则与示例的短提示词生成计划。
     * 解析失败时改用单阶段全量提示词重试一次（可能是路由选错域或模型没按域内格式输出）。
     */
    private suspend fun planWithinDomain(
        input: String,
        domain: ToolDomain,
        budget: AiBudget,
        maxTokens: Int
    ): ActionDecision {
        val first = callLlm(
            ActionPrompts.buildDomainUserPrompt(input, domain, budget.fewShotCount, registry),
            maxTokens,
            budget.timeoutMs
        ).getOrElse { t -> return unavailableFallback(t) }
        return when (val parsed = ActionPlanParser.parse(first, registry)) {
            is PlanParseResult.Success -> resolveWithRuleFallback(parsed.plan, input)
            is PlanParseResult.Failure -> retryWithFullPrompt(input, first, parsed.reason, budget, maxTokens)
        }
    }

    /** 单阶段规划：全量工具表提示词（LOW 档、规则未命中明确域、或域内解析失败后的重试兜底） */
    private suspend fun planSingleStage(input: String, budget: AiBudget, maxTokens: Int): ActionDecision {
        val first = callLlm(
            ActionPrompts.buildUserPrompt(input, budget.fewShotCount, registry),
            maxTokens,
            budget.timeoutMs
        ).getOrElse { t -> return unavailableFallback(t) }
        return when (val parsed = ActionPlanParser.parse(first, registry)) {
            is PlanParseResult.Success -> resolveWithRuleFallback(parsed.plan, input)
            is PlanParseResult.Failure -> retryWithFullPrompt(input, first, parsed.reason, budget, maxTokens)
        }
    }

    /** 解析失败后的重试：使用单阶段全量提示词并带上上次输出与错误原因；预算不允许重试或再次失败则兜底 */
    private suspend fun retryWithFullPrompt(
        input: String,
        previousOutput: String,
        reason: String,
        budget: AiBudget,
        maxTokens: Int
    ): ActionDecision {
        if (budget.retries <= 0) {
            return ActionDecision.Fallback(
                "本地 AI 输出不符合要求（当前预算：${budget.tier.label}档 · 单次尝试），" +
                    "已切换为规则兜底，请直接使用下方入口手动查找。"
            )
        }
        val second = callLlm(
            ActionPrompts.buildRetryPrompt(input, previousOutput, reason, budget.fewShotCount, registry),
            maxTokens,
            budget.timeoutMs
        ).getOrElse { t -> return unavailableFallback(t) }
        return when (val retried = ActionPlanParser.parse(second, registry)) {
            is PlanParseResult.Success -> resolveWithRuleFallback(retried.plan, input)
            is PlanParseResult.Failure -> ActionDecision.Fallback(
                "没能理解这句话，可以换个说法再试，或点击下方入口手动查找。"
            )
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

    private fun unavailableFallback(t: Throwable): ActionDecision =
        ActionDecision.Fallback(
            "本地 AI 暂时不可用（${t.message ?: "模型未就绪"}）。可以到「设置 → 本地 AI 性能自检」检测，或直接使用下方入口手动查找。"
        )

    /**
     * 把已解析的计划归为执行 / 追问：
     * - 工具必须已注册且在规划阶段可见（未注册/仅执行阶段的工具一律追问，不会被误执行）；
     * - 是否需要确认完全读取 ToolSpec.needConfirm（写工具默认需要确认，不再按工具名硬编码）。
     */
    fun decide(plan: ActionPlan): ActionDecision {
        val tool = plan.tool
        val spec = tool?.let { registry.spec(it) }
        if (spec == null || !spec.plannerVisible) {
            return ActionDecision.Clarify(
                "我还不太确定你想做什么。可以找账号、问资料、找笔记、找文件、找照片/视频，或给图片加标签；也可以直接点下方入口。",
                plan
            )
        }
        if (plan.confidence < minConfidence) {
            return ActionDecision.Clarify(
                clarifyQuestion(plan),
                plan
            )
        }
        val needConfirm = !spec.readOnly && spec.needConfirm
        return ActionDecision.Execute(plan.copy(needConfirm = needConfirm))
    }

    private fun clarifyQuestion(plan: ActionPlan): String = when (plan.intent.name) {
        Intent.SEARCH_ACCOUNTS.name -> "你是想查哪方面的账号？可以告诉我网站名、标题或标签。"
        Intent.SEARCH_MEDIA.name -> "你是想找照片还是视频？大概是什么内容或时间范围？"
        Intent.UPDATE_TAGS.name -> "要给哪些图片/视频加标签？请说得再具体些。"
        Intent.SEARCH_NOTES.name -> "你想找哪方面的笔记？可以说说标题或正文里的关键词。"
        Intent.CREATE_NOTE.name -> "想记什么内容？可以告诉我标题和正文，我会先给你确认卡。"
        Intent.UPDATE_NOTE.name -> "要修改哪条笔记？请告诉我笔记标题或 ID，以及要改的内容。"
        Intent.DELETE_NOTE.name -> "要删除哪条笔记？请告诉我笔记标题或 ID。"
        Intent.SEARCH_FILES.name -> "你想找什么文件？可以告诉我文件名里的关键词，或它所在的文件夹。"
        Intent.RENAME_FILE.name -> "要改哪个文件的名字？请告诉我文件名称或 ID，以及新名字。"
        Intent.MOVE_FILE.name -> "要把哪个文件移到哪个文件夹？请告诉我文件名称或 ID 和目标文件夹。"
        Intent.DELETE_FILE.name -> "要删除哪个文件？请告诉我文件名或 ID。"
        Intent.ASK_VAULT.name -> "你想问哪方面的内容？可以告诉我主题或关键词，我会从笔记、文件等资料里查找。"
        else -> "我还不太确定你想做什么，可以换个说法再试。"
    }

    companion object {
        const val DEFAULT_MIN_CONFIDENCE = 0.6
    }
}
