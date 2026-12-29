package com.vaultguard.app.core.ai.action

/**
 * ActionPlanner 的提示词（v1.9.6 起精简为「一行指令」格式）：
 * 本地 0.8B 模型逐 token 生成较慢，旧版长说明 + 6 个长示例既有较重的预填充，
 * 又要求输出约 50 token 的完整 JSON，一次对话常要等约 10 秒。
 * 现改为：
 * - 精简说明 + 4 个短示例（预算档位内继续裁剪示例数量）；
 * - 模型只输出一行 `工具|参数=值|参数=值`（约 8~15 token）；
 * - 仍兼容完整 JSON 输出（[ActionPlanParser] 会兜底解析，便于测试与模型偶发输出）。
 */
object ActionPrompts {

    /** 单次规划生成 token 的硬上限（配合 AiBudget.maxTokens 使用） */
    const val MAX_TOKENS = 96

    /** 工具与参数约束说明（与 ActionPlanParser / ToolRegistry 的校验保持一致） */
    val TOOL_GUIDE: String = """
你是本地保险箱「私语」的指令解析器。把用户的话转成一行指令，只输出这一行，不要解释、不要输出 JSON。

指令格式：工具|参数=值|参数=值
可用工具：
- search_accounts|query=名称 ：查账号/密码/银行卡/证件，query 是条目或网站名称，不要带“密码、账号、用户名”等词
- search_media|mediaType=photo|query=关键词|timeRange=last_week ：找照片或视频；mediaType 可选 photo/video/any，timeRange 可选 today/last_week/last_month/last_year/all（不需要的参数可省略）
- update_tags|mediaIds=m-1,m-2|add=标签|remove=标签 ：给图片/视频加或去标签，mediaIds 只能用用户原话里出现的 ID
- unknown ：与保险箱无关、要改密码/删条目/转账付款，或拿不准时

规则：
- 用户问某个网站或条目的“密码、账号、账号密码、用户名”时，用 search_accounts，query 只保留名称，例如“文档中台密码”→ search_accounts|query=文档中台。
- 找照片或视频用 search_media；打标签用 update_tags。
- 只输出一行，不要输出解释、不要用代码块。
""".trimIndent()

    /** 4 个短示例：查条目密码、找照片、加标签、不支持意图 */
    val FEW_SHOT_EXAMPLES: List<String> = listOf(
        """示例1：
用户：文档中台密码
输出：search_accounts|query=文档中台""",
        """示例2：
用户：找一下上周的身份证照片
输出：search_media|mediaType=photo|query=身份证|timeRange=last_week""",
        """示例3：
用户：给图片 m-1 加「旅行」标签
输出：update_tags|mediaIds=m-1|add=旅行""",
        """示例4：
用户：帮我把这个月的工资转给房东
输出：unknown"""
    )

    /** 完整 few-shot（4 个示例） */
    val FEW_SHOT: String = FEW_SHOT_EXAMPLES.joinToString("\n\n")

    /** 按本地 AI 预算取前 count 个示例；count<=0 表示不带示例 */
    fun fewShot(count: Int = FEW_SHOT_EXAMPLES.size): String =
        if (count <= 0) "" else FEW_SHOT_EXAMPLES.take(count.coerceAtMost(FEW_SHOT_EXAMPLES.size)).joinToString("\n\n")

    const val RETRY_HINT =
        "上一次输出格式不对。请只输出一行：工具|参数=值（例如 search_accounts|query=文档中台），不要解释，不要 JSON，不要代码块。"

    /** 清理用户输入中的控制字符并限制长度，避免污染提示词 */
    fun sanitizeUserText(text: String): String =
        text.replace(Regex("[\\p{Cntrl}&&[^\\n\\t]]"), " ").trim().take(300)

    fun buildUserPrompt(userText: String, fewShotCount: Int = FEW_SHOT_EXAMPLES.size): String = buildString {
        append(TOOL_GUIDE)
        val shots = fewShot(fewShotCount)
        if (shots.isNotBlank()) {
            append("\n\n")
            append(shots)
        }
        append("\n\n用户：")
        append(sanitizeUserText(userText))
        append("\n输出：")
    }

    fun buildRetryPrompt(
        userText: String,
        previousOutput: String,
        reason: String,
        fewShotCount: Int = FEW_SHOT_EXAMPLES.size
    ): String = buildString {
        append(TOOL_GUIDE)
        val shots = fewShot(fewShotCount)
        if (shots.isNotBlank()) {
            append("\n\n")
            append(shots)
        }
        append("\n\n用户：")
        append(sanitizeUserText(userText))
        append("\n")
        append(RETRY_HINT)
        append("上次错误：")
        append(reason.take(60))
        append("\n上次输出：")
        append(previousOutput.replace(Regex("[\\p{Cntrl}]"), " ").take(120))
        append("\n输出：")
    }
}
