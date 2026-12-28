package com.vaultguard.app.core.ai.action

/** 本地 LLM 的文本生成入口（测试中可用 fake 替换，不依赖真实模型） */
fun interface ActionLlm {
    suspend fun generate(prompt: String, maxTokens: Int): String
}

/**
 * 把用户自然语言变成 [ActionDecision]：
 * 1. 让本地模型按少样本提示词输出 JSON；
 * 2. 严格解析（未知工具、路径/密钥参数、非法 JSON 都拒绝）；
 * 3. 解析失败重试一次，仍失败走 [ActionDecision.Fallback]（兜底人工入口）；
 * 4. 低置信度或未知意图走 [ActionDecision.Clarify]（追问，不猜）。
 */
class ActionPlanner(
    private val llm: ActionLlm,
    private val minConfidence: Double = DEFAULT_MIN_CONFIDENCE
) {
    suspend fun plan(userText: String): ActionDecision {
        val input = ActionPrompts.sanitizeUserText(userText)
        if (input.isBlank()) {
            return ActionDecision.Clarify("请告诉我想做什么，例如「找 GitHub 账号」或「找上周的照片」。")
        }
        val first = runCatching { llm.generate(ActionPrompts.buildUserPrompt(input), ActionPrompts.MAX_TOKENS) }
            .getOrElse { t ->
                return ActionDecision.Fallback(
                    "本地 AI 暂时不可用（${t.message ?: "模型未就绪"}）。可以到「设置 → 本地 AI 模型」检查，或直接使用下方入口手动查找。"
                )
            }
        when (val parsed = ActionPlanParser.parse(first)) {
            is PlanParseResult.Success -> return decide(parsed.plan)
            is PlanParseResult.Failure -> {
                val second = runCatching {
                    llm.generate(
                        ActionPrompts.buildRetryPrompt(input, first, parsed.reason),
                        ActionPrompts.MAX_TOKENS
                    )
                }.getOrElse { t ->
                    return ActionDecision.Fallback(
                        "本地 AI 暂时不可用（${t.message ?: "模型未就绪"}）。可以到「设置 → 本地 AI 模型」检查，或直接使用下方入口手动查找。"
                    )
                }
                return when (val retried = ActionPlanParser.parse(second)) {
                    is PlanParseResult.Success -> decide(retried.plan)
                    is PlanParseResult.Failure -> ActionDecision.Fallback(
                        "没能理解这句话，可以换个说法再试，或点击下方入口手动查找。"
                    )
                }
            }
        }
    }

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
