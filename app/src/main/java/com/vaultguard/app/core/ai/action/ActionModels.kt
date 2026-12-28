package com.vaultguard.app.core.ai.action

/** AI 原生交互支持的用户意图；未知/不支持的意图归为 [UNKNOWN]，由 UI 追问或引导人工入口 */
enum class Intent {
    SEARCH_ACCOUNTS,
    SEARCH_MEDIA,
    UPDATE_TAGS,
    UNKNOWN
}

/**
 * 工具参数白名单模型（不含任何路径、密钥、密码字段）。
 * 所有字段都由 ActionPlanParser 逐项校验类型与取值，ToolRegistry 再做业务范围校验。
 */
data class ActionArgs(
    // search_accounts
    val query: String? = null,
    val tag: String? = null,
    // search_media
    val mediaType: String? = null,
    val timeRange: String? = null,
    val albumId: String? = null,
    val tags: List<String>? = null,
    // 通用
    val limit: Int? = null,
    // update_tags / trash_media / add_to_album
    val mediaIds: List<String>? = null,
    val add: List<String>? = null,
    val remove: List<String>? = null,
    val album: String? = null,
    // create_account（仅由图片识别结果生成，不进入模型规划白名单；敏感值只存在内存，不写入审计摘要）
    val itemType: String? = null,
    val title: String? = null,
    val username: String? = null,
    val password: String? = null,
    val url: String? = null,
    val bankName: String? = null,
    val branchName: String? = null,
    val cardNumber: String? = null,
    val cardHolder: String? = null,
    val realName: String? = null,
    val idNumber: String? = null,
    val note: String? = null
) {
    /** 审计用参数摘要：只包含白名单字段，绝不包含密码等敏感值 */
    fun summary(): String {
        val parts = buildList {
            query?.takeIf { it.isNotBlank() }?.let { add("query=${clip(it)}") }
            tag?.takeIf { it.isNotBlank() }?.let { add("tag=${clip(it)}") }
            mediaType?.takeIf { it.isNotBlank() }?.let { add("mediaType=${clip(it)}") }
            timeRange?.takeIf { it.isNotBlank() }?.let { add("timeRange=${clip(it)}") }
            albumId?.takeIf { it.isNotBlank() }?.let { add("albumId=${clip(it)}") }
            album?.takeIf { it.isNotBlank() }?.let { add("album=${clip(it)}") }
            tags?.takeIf { it.isNotEmpty() }?.let { add("tags=${clipList(it)}") }
            mediaIds?.takeIf { it.isNotEmpty() }?.let { add("mediaIds=${clipList(it)}") }
            add?.takeIf { it.isNotEmpty() }?.let { add("add=${clipList(it)}") }
            remove?.takeIf { it.isNotEmpty() }?.let { add("remove=${clipList(it)}") }
            limit?.let { add("limit=$it") }
            itemType?.takeIf { it.isNotBlank() }?.let { add("itemType=${clip(it)}") }
            // 账号新增只记录类型与标题；账号/密码/卡号/证件号/备注等值一律不进入摘要
            title?.takeIf { it.isNotBlank() }?.let { add("title=${clip(it)}") }
        }
        return parts.joinToString(", ").ifBlank { "-" }
    }

    private fun clip(s: String): String = if (s.length <= 24) s else s.take(24) + "…"

    private fun clipList(list: List<String>): String {
        val shown = list.take(4).joinToString("|") { clip(it) }
        return if (list.size > 4) "[$shown+${list.size - 4}]" else "[$shown]"
    }
}

/** ActionPlanner 输出：模型解析后的可执行计划 */
data class ActionPlan(
    val intent: Intent,
    val tool: String?,
    val args: ActionArgs = ActionArgs(),
    val confidence: Double = 0.0,
    val needConfirm: Boolean = false
)

/** ActionPlanner 的最终决策：执行 / 追问 / 兜底人工入口 */
sealed interface ActionDecision {
    data class Execute(val plan: ActionPlan) : ActionDecision
    /** 低置信度、意图未知或信息不足：必须追问，不能靠猜执行 */
    data class Clarify(val question: String, val plan: ActionPlan? = null) : ActionDecision
    /** 模型不可用或连续解析失败：给出兜底提示（UI 同时展示人工入口） */
    data class Fallback(val message: String) : ActionDecision
}
