package com.vaultguard.app.core.ai.action

/**
 * ActionPlanner 的 few-shot 提示词。
 * 要求本地模型只输出一个 JSON 对象，不输出 Markdown 或解释；解析失败时 ActionPlanner 会重试一次并兜底。
 */
object ActionPrompts {

    const val MAX_TOKENS = 220

    /** 工具与参数约束说明（与 ActionPlanParser / ToolRegistry 的校验保持一致） */
    val TOOL_GUIDE: String = """
你是本地加密保险箱「私语」的指令解析器。根据用户的话，选择一个工具并输出 JSON。只能使用下面三个工具之一：

1. search_accounts（查账号/密码/银行卡/身份信息等条目，只读）
   参数：query（可选，关键词：标题/用户名/网站/备注/标签。只填条目名称或网站名，不要带“密码、账号”等词），tag（可选，标签），limit（可选，1~50，默认 10）
2. search_media（找图片或视频，只读）
   参数：mediaType（photo/video/any），query（可选，文件名/描述/标签关键词），timeRange（可选：today/last_week/last_month/last_year/all），albumId（可选，相册名），tags（可选，字符串数组），limit（可选，1~50，默认 20）
3. update_tags（给图片/视频加标签或去标签，写操作，必须确认）
   参数：mediaIds（必填，字符串数组，只能用用户原话里给出的 ID），add（可选，要加的标签数组），remove（可选，要去的标签数组）

规则：
- 只输出一个 JSON 对象，不要 Markdown 代码块，不要解释。
- 字段固定为 intent、tool、args、confidence、needConfirm。
- 用户说“某网站/某条目的密码、账号、账号密码、用户名、登录名”，或想查看、查询、回忆密码时，都用 search_accounts，query 只保留那个名称（如“文档中台密码”“文档中台账号密码”都输出 query 为“文档中台”），不要输出 unknown。
- 拿不准或用户没给必要信息（例如加标签但没给图片 ID）时，confidence 要低（<0.5），或输出 intent 为 "unknown"、tool 为空字符串。
- 不要编造 mediaIds；不要输出 path、file、uri、key、password 等参数。
- 只有删除/修改密码、删除条目、转账、付款这类写操作或与保险箱无关的请求，才输出 unknown。
""".trimIndent()

    /** 6 个少样本示例：查某条目密码、查账号、找照片、找视频、不支持意图、加标签 */
    val FEW_SHOT_EXAMPLES: List<String> = listOf(
        """示例1：
用户：文档中台密码
输出：{"intent":"search_accounts","tool":"search_accounts","args":{"query":"文档中台","limit":10},"confidence":0.92,"needConfirm":false}""",
        """示例2：
用户：帮我找一下 GitHub 的账号
输出：{"intent":"search_accounts","tool":"search_accounts","args":{"query":"GitHub","limit":10},"confidence":0.92,"needConfirm":false}""",
        """示例3：
用户：找一下上周拍的身份证照片
输出：{"intent":"search_media","tool":"search_media","args":{"mediaType":"photo","query":"身份证","timeRange":"last_week","limit":20},"confidence":0.82,"needConfirm":false}""",
        """示例4：
用户：最近一个月下载的视频有哪些
输出：{"intent":"search_media","tool":"search_media","args":{"mediaType":"video","timeRange":"last_month","limit":20},"confidence":0.88,"needConfirm":false}""",
        """示例5：
用户：帮我把这个月的工资转给房东
输出：{"intent":"unknown","tool":"","args":{},"confidence":0.15,"needConfirm":false}""",
        """示例6：
用户：给图片 m-1024 和 m-2048 加上「旅行」标签，去掉「风景」标签
输出：{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1024","m-2048"],"add":["旅行"],"remove":["风景"]},"confidence":0.86,"needConfirm":true}"""
    )

    /** 完整 few-shot（6 个示例） */
    val FEW_SHOT: String = FEW_SHOT_EXAMPLES.joinToString("\n\n")

    /** 按本地 AI 预算取前 count 个示例；count<=0 表示不带示例 */
    fun fewShot(count: Int = FEW_SHOT_EXAMPLES.size): String =
        if (count <= 0) "" else FEW_SHOT_EXAMPLES.take(count.coerceAtMost(FEW_SHOT_EXAMPLES.size)).joinToString("\n\n")

    const val RETRY_HINT =
        "上一次输出不是合法 JSON 或不符合约束。请只输出一个 JSON 对象，不要 Markdown 代码块，不要解释。"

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
        append(previousOutput.replace(Regex("[\\p{Cntrl}]"), " ").take(200))
        append("\n输出：")
    }
}
