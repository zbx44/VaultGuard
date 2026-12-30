package com.vaultguard.app.core.ai.action

import java.util.Locale

/**
 * AI 原生交互支持的意图。
 * 从 v1.10.0 起不再是写死的枚举：意图名就是工具名（[ofTool]），
 * 新增工具只需在 ToolRegistry 注册 ToolSpec，无需改动这里；无法识别/放弃时归为 [UNKNOWN]。
 */
@JvmInline
value class Intent private constructor(val name: String) {
    companion object {
        val SEARCH_ACCOUNTS = Intent("search_accounts")
        val SEARCH_MEDIA = Intent("search_media")
        val UPDATE_TAGS = Intent("update_tags")
        val SEARCH_NOTES = Intent("search_notes")
        val CREATE_NOTE = Intent("create_note")
        val UPDATE_NOTE = Intent("update_note")
        val DELETE_NOTE = Intent("delete_note")
        val SEARCH_FILES = Intent("search_files")
        val RENAME_FILE = Intent("rename_file")
        val MOVE_FILE = Intent("move_file")
        val DELETE_FILE = Intent("delete_file")
        val ASK_VAULT = Intent("ask_vault")
        val UNKNOWN = Intent("unknown")

        private val UNKNOWN_WORDS = setOf("unknown", "unsupported", "none", "")
        private val NAME_PATTERN = Regex("[a-z][a-z0-9_]{0,40}")

        fun ofTool(tool: String): Intent = Intent(tool)

        /** 解析模型输出的 intent 字段；兼容连字符写法与 unknown 别名，不合法返回 null */
        fun parse(raw: String): Intent? {
            val normalized = raw.trim().lowercase(Locale.ROOT).replace('-', '_')
            if (normalized in UNKNOWN_WORDS) return UNKNOWN
            if (!NAME_PATTERN.matches(normalized)) return null
            return Intent(normalized)
        }
    }

    override fun toString(): String = name
}

/** 工具参数值：供 ToolSpec 泛化解析/校验与审计摘要使用 */
sealed interface ArgValue {
    data class Text(val value: String) : ArgValue
    data class Number(val value: Int) : ArgValue
    data class Items(val value: List<String>) : ArgValue
}

/**
 * 工具参数白名单模型（不含任何路径、密钥、密码字段）。
 * 所有字段都由 ActionPlanParser 按 ToolSpec.argSchema 逐项校验类型与取值，ToolRegistry 再做业务范围校验。
 * 新资产域（笔记/文件/RAG 等）的参数可继续加具名字段，也可通过 [extra] 以
 * `args.withValue("noteId", ArgValue.Text(...))` 方式扩展，无需改动解析器。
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
    val note: String? = null,
    /** 新工具/参数域的可扩展参数：键必须在对应 ToolSpec.argSchema 中登记 */
    val extra: Map<String, ArgValue> = emptyMap()
) {
    /** 读取任意参数值（具名字段优先，未设置时回退到 extra 中的同名参数） */
    fun value(name: String): ArgValue? {
        val named: ArgValue? = when (name) {
            "query" -> query?.let(ArgValue::Text)
            "tag" -> tag?.let(ArgValue::Text)
            "limit" -> limit?.let(ArgValue::Number)
            "mediaType" -> mediaType?.let(ArgValue::Text)
            "timeRange" -> timeRange?.let(ArgValue::Text)
            "albumId" -> albumId?.let(ArgValue::Text)
            "tags" -> tags?.let(ArgValue::Items)
            "mediaIds" -> mediaIds?.let(ArgValue::Items)
            "add" -> add?.let(ArgValue::Items)
            "remove" -> remove?.let(ArgValue::Items)
            "album" -> album?.let(ArgValue::Text)
            "itemType" -> itemType?.let(ArgValue::Text)
            "title" -> title?.let(ArgValue::Text)
            "username" -> username?.let(ArgValue::Text)
            "password" -> password?.let(ArgValue::Text)
            "url" -> url?.let(ArgValue::Text)
            "bankName" -> bankName?.let(ArgValue::Text)
            "branchName" -> branchName?.let(ArgValue::Text)
            "cardNumber" -> cardNumber?.let(ArgValue::Text)
            "cardHolder" -> cardHolder?.let(ArgValue::Text)
            "realName" -> realName?.let(ArgValue::Text)
            "idNumber" -> idNumber?.let(ArgValue::Text)
            "note" -> note?.let(ArgValue::Text)
            else -> null
        }
        return named ?: extra[name]
    }

    fun text(name: String): String? = (value(name) as? ArgValue.Text)?.value

    fun number(name: String): Int? = (value(name) as? ArgValue.Number)?.value

    fun items(name: String): List<String>? = (value(name) as? ArgValue.Items)?.value

    /** 设置具名字段或 extra 参数；传 null 表示清除该参数 */
    fun withValue(name: String, value: ArgValue?): ActionArgs = when (name) {
        "query" -> copy(query = (value as? ArgValue.Text)?.value)
        "tag" -> copy(tag = (value as? ArgValue.Text)?.value)
        "limit" -> copy(limit = (value as? ArgValue.Number)?.value)
        "mediaType" -> copy(mediaType = (value as? ArgValue.Text)?.value)
        "timeRange" -> copy(timeRange = (value as? ArgValue.Text)?.value)
        "albumId" -> copy(albumId = (value as? ArgValue.Text)?.value)
        "tags" -> copy(tags = (value as? ArgValue.Items)?.value)
        "mediaIds" -> copy(mediaIds = (value as? ArgValue.Items)?.value)
        "add" -> copy(add = (value as? ArgValue.Items)?.value)
        "remove" -> copy(remove = (value as? ArgValue.Items)?.value)
        "album" -> copy(album = (value as? ArgValue.Text)?.value)
        "itemType" -> copy(itemType = (value as? ArgValue.Text)?.value)
        "title" -> copy(title = (value as? ArgValue.Text)?.value)
        "username" -> copy(username = (value as? ArgValue.Text)?.value)
        "password" -> copy(password = (value as? ArgValue.Text)?.value)
        "url" -> copy(url = (value as? ArgValue.Text)?.value)
        "bankName" -> copy(bankName = (value as? ArgValue.Text)?.value)
        "branchName" -> copy(branchName = (value as? ArgValue.Text)?.value)
        "cardNumber" -> copy(cardNumber = (value as? ArgValue.Text)?.value)
        "cardHolder" -> copy(cardHolder = (value as? ArgValue.Text)?.value)
        "realName" -> copy(realName = (value as? ArgValue.Text)?.value)
        "idNumber" -> copy(idNumber = (value as? ArgValue.Text)?.value)
        "note" -> copy(note = (value as? ArgValue.Text)?.value)
        else -> if (value == null) copy(extra = extra - name) else copy(extra = extra + (name to value))
    }

    /** 当前已携带的全部参数名（按白名单用于校验） */
    fun fieldNames(): Set<String> = buildSet {
        if (query != null) add("query")
        if (tag != null) add("tag")
        if (limit != null) add("limit")
        if (mediaType != null) add("mediaType")
        if (timeRange != null) add("timeRange")
        if (albumId != null) add("albumId")
        if (tags != null) add("tags")
        if (mediaIds != null) add("mediaIds")
        if (add != null) add("add")
        if (remove != null) add("remove")
        if (album != null) add("album")
        if (itemType != null) add("itemType")
        if (title != null) add("title")
        if (username != null) add("username")
        if (password != null) add("password")
        if (url != null) add("url")
        if (bankName != null) add("bankName")
        if (branchName != null) add("branchName")
        if (cardNumber != null) add("cardNumber")
        if (cardHolder != null) add("cardHolder")
        if (realName != null) add("realName")
        if (idNumber != null) add("idNumber")
        if (note != null) add("note")
        addAll(extra.keys)
    }

    /**
     * 审计用参数摘要：只包含白名单字段，绝不包含密码等敏感值；
     * 工具可通过 ToolSpec.auditExcludedArgs 追加不落审计的参数名（如笔记正文）。
     */
    fun summary(excluded: Set<String> = emptySet()): String {
        val skip = SENSITIVE_SUMMARY_ARGS + excluded
        val known = SUMMARY_ORDER.filter { it in fieldNames() && it !in skip }
        val extras = extra.keys.filter { it !in SUMMARY_ORDER && it !in skip }.sorted()
        val parts = (known + extras).mapNotNull { name ->
            when (val v = value(name)) {
                is ArgValue.Text -> "$name=${clip(v.value)}"
                is ArgValue.Number -> "$name=${v.value}"
                is ArgValue.Items -> "$name=${clipList(v.value)}"
                null -> null
            }
        }
        return parts.joinToString(", ").ifBlank { "-" }
    }

    private fun clip(s: String): String = if (s.length <= 24) s else s.take(24) + "…"

    private fun clipList(list: List<String>): String {
        val shown = list.take(4).joinToString("|") { clip(it) }
        return if (list.size > 4) "[$shown+${list.size - 4}]" else "[$shown]"
    }

    companion object {
        /** 永远不进入审计摘要的参数名（敏感值、正文） */
        val SENSITIVE_SUMMARY_ARGS: Set<String> = setOf(
            "username", "password", "url", "bankName", "branchName", "cardNumber",
            "cardHolder", "realName", "idNumber", "note", "content", "text", "body"
        )

        private val SUMMARY_ORDER = listOf(
            "query", "tag", "mediaType", "timeRange", "albumId", "album",
            "tags", "mediaIds", "add", "remove", "limit", "itemType", "title"
        )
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
