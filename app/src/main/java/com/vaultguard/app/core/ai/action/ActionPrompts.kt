package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.tools.ArgType
import com.vaultguard.app.core.ai.tools.ToolDomain
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.ai.tools.ToolSpec

/**
 * ActionPlanner 的提示词（v1.9.6 起精简为「一行指令」格式；v1.10 起「可用工具」列表从 ToolRegistry 派生；
 * v1.14 起支持两阶段路由的域内短提示词）：
 * 本地 0.8B 模型逐 token 生成较慢，旧版长说明 + 6 个长示例既有较重的预填充，
 * 又要求输出约 50 token 的完整 JSON，一次对话常要等约 10 秒。
 * 现改为：
 * - 精简说明 + 短示例（预算档位内继续裁剪示例数量）；
 * - 模型只输出一行 `工具|参数=值|参数=值`（约 8~15 token）；
 * - 工具说明行来自各 ToolSpec.guide（未配置时按名称/参数/描述自动生成），新增工具无需改提示词；
 * - 两阶段路由：第一阶段 [DomainRouter] 用规则选域后，第二阶段只带该域的工具、规则与示例
 *   （[buildDomainUserPrompt]），提示词显著变短；全量提示词（[buildUserPrompt]）用于 LOW 档、
 *   规则不确定的输入，以及域内解析失败后的重试兜底；
 * - 仍兼容完整 JSON 输出（[ActionPlanParser] 会兜底解析，便于测试与模型偶发输出）。
 */
object ActionPrompts {

    /** 单次规划生成 token 的硬上限（配合 AiBudget.maxTokens 使用） */
    const val MAX_TOKENS = 96

    /** 默认注册表下的工具与参数约束说明（兼容旧引用） */
    val TOOL_GUIDE: String
        get() = buildToolGuide(ToolRegistry.createDefault())

    /** 通用输出约束：全量与域内提示词都带上 */
    private const val OUTPUT_RULE = "- 只输出一行，不要输出解释、不要用代码块。"

    /** 各域规则：单阶段全量提示词全部带上，两阶段域内提示词只带当前域那一条 */
    private val DOMAIN_RULES: List<Pair<ToolDomain, String>> = listOf(
        ToolDomain.ACCOUNT to
            "- 用户问某个网站或条目的“密码、账号、账号密码、用户名”时，用 search_accounts，query 只保留名称，例如“文档中台密码”→ search_accounts|query=文档中台。",
        ToolDomain.MEDIA to "- 找照片或视频用 search_media；打标签用 update_tags。",
        ToolDomain.NOTE to "- 找笔记用 search_notes；用户说“记一下/帮我记/记一条笔记”用 create_note，正文保留用户原话。",
        ToolDomain.FILE to "- 找文件用 search_files；文件改名用 rename_file，移动到别的文件夹用 move_file；文件卡片里的 ID 可以直接用。",
        ToolDomain.RAG to "- 问“我之前记过/写过什么、笔记或资料里怎么说”用 ask_vault，question 写核心问题（去掉“我之前记的”等词）。"
    )

    private const val UNKNOWN_LINE = "- unknown ：与保险箱无关、要改密码/删条目/转账付款，或拿不准时"
    private const val UNKNOWN_DOMAIN_LINE = "- unknown ：不属于这类需求、要改密码/删条目/转账付款，或拿不准时"

    /** 单阶段全量提示词的工具与规则说明（全部 plannerVisible 工具） */
    fun buildToolGuide(registry: ToolRegistry): String = buildToolGuide(registry, null)

    /**
     * 工具与规则说明。[domain] 为 null 时输出全量提示词；指定域时只输出该域工具、该域规则与输出约束，
     * 用于两阶段路由第二阶段的域内短提示词（例如 MEDIA 域只列 search_media 与 update_tags）。
     */
    fun buildToolGuide(registry: ToolRegistry, domain: ToolDomain?): String = buildString {
        if (domain == null) {
            appendLine("你是本地保险箱「私语」的指令解析器。把用户的话转成一行指令，只输出这一行，不要解释、不要输出 JSON。")
        } else {
            appendLine("你是本地保险箱「私语」的指令解析器。用户的话属于「${domain.label}」类，只从下面工具里选一个，只输出这一行，不要解释、不要输出 JSON。")
        }
        appendLine()
        appendLine("指令格式：工具|参数=值|参数=值")
        appendLine("可用工具：")
        registry.plannerVisible()
            .filter { domain == null || it.domain == domain }
            .forEach { spec -> appendLine(spec.guide ?: defaultGuideLine(spec)) }
        appendLine(if (domain == null) UNKNOWN_LINE else UNKNOWN_DOMAIN_LINE)
        appendLine()
        appendLine("规则：")
        DOMAIN_RULES.forEach { (ruleDomain, rule) ->
            if (domain == null || ruleDomain == domain) appendLine(rule)
        }
        appendLine(OUTPUT_RULE)
    }.trimEnd()

    /** 新工具未提供 guide 时的自动说明行：工具名|参数=占位 … ：描述 */
    private fun defaultGuideLine(spec: ToolSpec): String {
        val args = spec.argSchema.entries.joinToString("|") { (name, type) ->
            val placeholder = when (type) {
                ArgType.INT -> "数字"
                ArgType.STRING_LIST -> "多个值用逗号分隔"
                ArgType.STRING -> spec.argChoices[name]?.firstOrNull() ?: "值"
            }
            "$name=$placeholder"
        }
        val signature = if (args.isEmpty()) spec.name else "${spec.name}|$args"
        return "- $signature ：${spec.description}"
    }

    /**
     * 7 个短示例（v1.13 起第 4 条改为本地 RAG 提问，找文件顺延到第 5 条）：
     * 查条目密码、找照片、记笔记、问资料、找文件、加标签、不支持意图。
     * 单阶段全量提示词按 fewShotCount 取前 N 个（HIGH 4 条含记笔记与问资料；MEDIUM 2 条、LOW 1 条）；
     * 两阶段域内提示词只取该域示例（保持原编号）+ 通用 unknown 示例，最多 fewShotCount 条。
     */
    val FEW_SHOT_EXAMPLES: List<String> = listOf(
        """示例1：
用户：文档中台密码
输出：search_accounts|query=文档中台""",
        """示例2：
用户：找一下上周的身份证照片
输出：search_media|mediaType=photo|query=身份证|timeRange=last_week""",
        """示例3：
用户：帮我记一条笔记：周三复盘，下周三前完成排期调整
输出：create_note|title=周三复盘|content=下周三前完成排期调整""",
        """示例4：
用户：我之前记的报销流程是什么
输出：ask_vault|question=报销流程""",
        """示例5：
用户：找一下预算表的文件
输出：search_files|query=预算""",
        """示例6：
用户：给图片 m-1 加「旅行」标签
输出：update_tags|mediaIds=m-1|add=旅行""",
        """示例7：
用户：帮我把这个月的工资转给房东
输出：unknown"""
    )

    /** 每条示例所属的域；null 表示通用（unknown 拒答），任何域的短提示词都可带上 */
    private val EXAMPLE_DOMAINS: List<ToolDomain?> = listOf(
        ToolDomain.ACCOUNT, // 示例1 查账号
        ToolDomain.MEDIA,   // 示例2 找照片
        ToolDomain.NOTE,    // 示例3 记笔记
        ToolDomain.RAG,     // 示例4 问资料
        ToolDomain.FILE,    // 示例5 找文件
        ToolDomain.MEDIA,   // 示例6 加标签
        null                // 示例7 不支持意图
    )

    /** 完整 few-shot（7 个示例） */
    val FEW_SHOT: String = FEW_SHOT_EXAMPLES.joinToString("\n\n")

    /** 按本地 AI 预算取前 count 个示例；count<=0 表示不带示例 */
    fun fewShot(count: Int = FEW_SHOT_EXAMPLES.size): String =
        if (count <= 0) "" else FEW_SHOT_EXAMPLES.take(count.coerceAtMost(FEW_SHOT_EXAMPLES.size)).joinToString("\n\n")

    /**
     * 域内示例：该域示例在前（保留原编号），再补通用示例（unknown），最多 count 条。
     * 例如 MEDIA 域为 示例2（找照片）、示例6（加标签）、示例7（unknown）；RAG 域为 示例4、示例7。
     */
    fun examplesFor(domain: ToolDomain, count: Int = FEW_SHOT_EXAMPLES.size): String {
        if (count <= 0) return ""
        val domainIdx = FEW_SHOT_EXAMPLES.indices.filter { EXAMPLE_DOMAINS.getOrNull(it) == domain }
        val genericIdx = FEW_SHOT_EXAMPLES.indices.filter { EXAMPLE_DOMAINS.getOrNull(it) == null }
        return (domainIdx + genericIdx).take(count).joinToString("\n\n") { FEW_SHOT_EXAMPLES[it] }
    }

    const val RETRY_HINT =
        "上一次输出格式不对。请只输出一行：工具|参数=值（例如 search_accounts|query=文档中台），不要解释，不要 JSON，不要代码块。"

    /** 清理用户输入中的控制字符并限制长度，避免污染提示词 */
    fun sanitizeUserText(text: String): String =
        text.replace(Regex("[\\p{Cntrl}&&[^\\n\\t]]"), " ").trim().take(300)

    /** 单阶段全量提示词：全部 plannerVisible 工具 + 全部规则 + 前 fewShotCount 个示例 */
    fun buildUserPrompt(
        userText: String,
        fewShotCount: Int = FEW_SHOT_EXAMPLES.size,
        registry: ToolRegistry = ToolRegistry.createDefault()
    ): String = buildString {
        append(buildToolGuide(registry))
        val shots = fewShot(fewShotCount)
        if (shots.isNotBlank()) {
            append("\n\n")
            append(shots)
        }
        append("\n\n用户：")
        append(sanitizeUserText(userText))
        append("\n输出：")
    }

    /** 两阶段路由第二阶段的域内短提示词：只含该域工具、该域规则与该域示例 */
    fun buildDomainUserPrompt(
        userText: String,
        domain: ToolDomain,
        fewShotCount: Int = FEW_SHOT_EXAMPLES.size,
        registry: ToolRegistry = ToolRegistry.createDefault()
    ): String = buildString {
        append(buildToolGuide(registry, domain))
        val shots = examplesFor(domain, fewShotCount)
        if (shots.isNotBlank()) {
            append("\n\n")
            append(shots)
        }
        append("\n\n用户：")
        append(sanitizeUserText(userText))
        append("\n输出：")
    }

    /** 失败重试提示词（全量提示词，带上次输出与错误原因） */
    fun buildRetryPrompt(
        userText: String,
        previousOutput: String,
        reason: String,
        fewShotCount: Int = FEW_SHOT_EXAMPLES.size,
        registry: ToolRegistry = ToolRegistry.createDefault()
    ): String = buildString {
        append(buildToolGuide(registry))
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
