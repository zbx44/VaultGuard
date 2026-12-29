package com.vaultguard.app.core.ai.action

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale

/** 解析结果：成功给出 [ActionPlan]，失败给出可读原因（由 ActionPlanner 决定重试/兜底） */
sealed interface PlanParseResult {
    data class Success(val plan: ActionPlan) : PlanParseResult
    data class Failure(val reason: String) : PlanParseResult
}

/**
 * ActionPlan 严格 JSON 解析器：
 * - 只接受 [ALLOWED_TOOLS] 中的 3 个规划工具；
 * - 只允许各工具的白名单参数，拒绝路径 / 密钥 / 密码类参数；
 * - 兼容剥离 ```json 代码块围栏与前后解释文字；
 * - 任何异常都返回 [PlanParseResult.Failure]，绝不抛出到调用方。
 */
object ActionPlanParser {

    /** 规划器允许的工具 → 参数白名单 */
    val ALLOWED_TOOLS: Map<String, Set<String>> = mapOf(
        "search_accounts" to setOf("query", "tag", "limit"),
        "search_media" to setOf("mediaType", "query", "timeRange", "albumId", "tags", "limit"),
        "update_tags" to setOf("mediaIds", "add", "remove")
    )

    private val TOOL_INTENTS: Map<String, Intent> = mapOf(
        "search_accounts" to Intent.SEARCH_ACCOUNTS,
        "search_media" to Intent.SEARCH_MEDIA,
        "update_tags" to Intent.UPDATE_TAGS
    )

    private val TOP_LEVEL_KEYS = setOf("intent", "tool", "args", "confidence", "needConfirm")

    /** 路径 / 密钥 / 密码类参数名一律拒绝（即使出现在 args 里） */
    private val FORBIDDEN_KEY = Regex(
        "(?i).*(path|file|dir|uri|url|key|secret|password|passwd|pwd|token|vmk|kek|salt|iv|nonce|cipher|keystore).*"
    )

    /** 参数值里不允许出现文件路径 / 内容 URI 等指向本机文件的内容 */
    private val FORBIDDEN_VALUE = Regex(
        "(?i).*(content://|file://|/storage/|/sdcard/|/data/|/system/|\\\\|\\u0000).*"
    )

    private val MEDIA_TYPES = setOf("photo", "video", "any")
    private val TIME_RANGES = setOf("today", "last_week", "last_month", "last_year", "all")

    private const val MAX_TEXT = 60
    private const val MAX_TAG = 20
    private const val MAX_LIST = 50
    private const val DEFAULT_CONFIDENCE = 0.9

    private val COMPACT_PREFIXES = listOf("输出：", "输出:", "答案：", "答案:", "指令：", "指令:", "Output:", "output:")
    private val UNKNOWN_WORDS = setOf("unknown", "none", "null", "")
    private val LIST_KEYS = setOf("tags", "mediaIds", "add", "remove")

    fun parse(raw: String): PlanParseResult {
        val jsonText = extractJsonObject(raw)
        if (jsonText != null) {
            val jsonResult = parseJson(jsonText)
            if (jsonResult is PlanParseResult.Success) return jsonResult
            // 少数输出同时夹带解释与一行指令：JSON 失败时再尝试紧凑行
            parseCompact(raw)?.let { return it }
            return jsonResult
        }
        parseCompact(raw)?.let { return it }
        return PlanParseResult.Failure("没有找到 JSON 对象或指令行")
    }

    private fun parseJson(jsonText: String): PlanParseResult {
        val root = try {
            Json.parseToJsonElement(jsonText)
        } catch (t: Throwable) {
            return PlanParseResult.Failure("JSON 语法错误")
        }
        if (root !is JsonObject) return PlanParseResult.Failure("顶层必须是 JSON 对象")

        // 顶层字段必须全部在白名单内（防止夹带 password 等字段）
        root.keys.firstOrNull { it !in TOP_LEVEL_KEYS }?.let {
            return PlanParseResult.Failure("不允许的字段：$it")
        }

        val tool = root.string("tool")?.trim().orEmpty()
        val intentRaw = root.string("intent")?.trim().orEmpty()

        if (tool.isNotEmpty()) {
            if (tool !in ALLOWED_TOOLS) return PlanParseResult.Failure("未知工具：$tool")
            val expectedIntent = TOOL_INTENTS.getValue(tool)
            if (intentRaw.isNotEmpty()) {
                val parsedIntent = parseIntent(intentRaw)
                    ?: return PlanParseResult.Failure("未知意图：$intentRaw")
                if (parsedIntent != expectedIntent) {
                    return PlanParseResult.Failure("intent 与 tool 不一致")
                }
            }
        } else {
            // tool 为空：只接受 UNKNOWN / unknown 意图，表示模型主动放弃
            val parsed = parseIntent(intentRaw)
            if (parsed != Intent.UNKNOWN) {
                return PlanParseResult.Failure(if (parsed == null) "未知意图：$intentRaw" else "缺少工具名")
            }
        }

        val confidence = when (val c = root["confidence"]) {
            // 精简输出可省略 confidence：合法 JSON 且工具/参数通过校验时视为高置信
            null, is JsonNull -> DEFAULT_CONFIDENCE
            is JsonPrimitive -> c.doubleOrNull ?: return PlanParseResult.Failure("confidence 必须是数字")
            else -> return PlanParseResult.Failure("confidence 必须是数字")
        }.coerceIn(0.0, 1.0)

        val needConfirm = when (val n = root["needConfirm"]) {
            null, is JsonNull -> false
            is JsonPrimitive -> n.booleanOrNull ?: return PlanParseResult.Failure("needConfirm 必须是布尔值")
            else -> return PlanParseResult.Failure("needConfirm 必须是布尔值")
        }

        val argsObj = when (val a = root["args"]) {
            null, is JsonNull -> JsonObject(emptyMap())
            is JsonObject -> a
            else -> return PlanParseResult.Failure("args 必须是对象")
        }

        if (tool.isEmpty()) {
            if (argsObj.isNotEmpty()) return PlanParseResult.Failure("未知意图不应携带参数")
            return PlanParseResult.Success(
                ActionPlan(Intent.UNKNOWN, null, ActionArgs(), confidence, needConfirm)
            )
        }

        val args = parseArgs(tool, argsObj).getOrElse { return PlanParseResult.Failure(it.message ?: "参数不合法") }
        return PlanParseResult.Success(
            ActionPlan(
                intent = TOOL_INTENTS.getValue(tool),
                tool = tool,
                args = args,
                confidence = confidence,
                needConfirm = needConfirm
            )
        )
    }

    /**
     * 解析一行式紧凑指令（v1.9.6 起模型默认输出格式）：
     * `工具|key=value|key=value`，如 `search_accounts|query=文档中台`；
     * 列表参数（mediaIds/tags/add/remove）用逗号分隔；`unknown` 表示无法处理。
     * 逐行扫描，跳过解释文字、示例行与代码围栏，解析失败返回 null。
     */
    private fun parseCompact(raw: String): PlanParseResult? {
        for (rawLine in raw.lineSequence()) {
            val candidate = rawLine.trim().trim('`', '"', '“', '”', '\'', ' ')
            if (candidate.isEmpty() || candidate.startsWith("```")) continue
            if (candidate.startsWith("用户：") || candidate.startsWith("用户:") || candidate.startsWith("示例")) continue
            parseCompactCandidate(candidate)?.let { return it }
        }
        return null
    }

    private fun parseCompactCandidate(line: String): PlanParseResult? {
        var text = line
        for (prefix in COMPACT_PREFIXES) {
            if (text.startsWith(prefix)) {
                text = text.removePrefix(prefix).trim()
                break
            }
        }
        text = text.replace('｜', '|').trim().trim('`', '"', '“', '”', '\'')
        text = text.trimEnd('。', '；', ';', '.')
        if (text.isEmpty() || text.contains('{') || text.contains('}')) return null
        val parts = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        val toolRaw = parts.first().lowercase(Locale.ROOT).trim('"', '\'')
        val tool = when {
            toolRaw in ALLOWED_TOOLS -> toolRaw
            toolRaw in UNKNOWN_WORDS -> ""
            else -> return null
        }

        val strings = mutableMapOf<String, String>()
        val lists = mutableMapOf<String, List<String>>()
        var limit: Int? = null
        for (part in parts.drop(1)) {
            val eq = part.indexOf('=')
            if (eq <= 0) return null
            val key = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim().trim('"', '\'', '“', '”')
            if (key !in ALLOWED_TOOLS.getValue(tool)) return null
            if (value.isEmpty() || value.equals("无", ignoreCase = true) || value.equals("null", ignoreCase = true)) continue
            if (key == "limit") {
                limit = value.toIntOrNull()?.takeIf { it in 1..50 } ?: return null
                continue
            }
            if (value.length > MAX_TEXT * 4 || FORBIDDEN_VALUE.matches(value)) return null
            if (key in LIST_KEYS) {
                val items = value.split(',', '，', '、')
                    .map { it.trim().trim('"', '\'', '“', '”') }
                    .filter { it.isNotEmpty() }
                if (items.isEmpty() || items.size > MAX_LIST) return null
                val maxLen = if (key == "mediaIds") 64 else MAX_TAG
                if (items.any { it.length > maxLen || FORBIDDEN_VALUE.matches(it) }) return null
                lists[key] = items
            } else {
                strings[key] = value
            }
        }

        if (tool.isEmpty()) {
            if (limit != null || strings.isNotEmpty() || lists.isNotEmpty()) return null
            return PlanParseResult.Success(ActionPlan(Intent.UNKNOWN, null, ActionArgs(), 0.1, false))
        }

        val mediaType = strings["mediaType"]?.takeIf { it.isNotEmpty() }
        if (mediaType != null && mediaType !in MEDIA_TYPES) return null
        val timeRange = strings["timeRange"]?.takeIf { it.isNotEmpty() }
        if (timeRange != null && timeRange !in TIME_RANGES) return null
        if (strings.values.any { it.length > MAX_TEXT }) return null
        val args = ActionArgs(
            query = strings["query"]?.takeIf { it.isNotEmpty() },
            tag = strings["tag"]?.takeIf { it.isNotEmpty() },
            limit = limit,
            mediaType = mediaType,
            timeRange = timeRange,
            albumId = strings["albumId"]?.takeIf { it.isNotEmpty() },
            tags = lists["tags"]?.takeIf { it.isNotEmpty() },
            mediaIds = lists["mediaIds"]?.takeIf { it.isNotEmpty() },
            add = lists["add"]?.takeIf { it.isNotEmpty() },
            remove = lists["remove"]?.takeIf { it.isNotEmpty() }
        )
        val validated = validatePerTool(tool, args).getOrElse { return null }
        return PlanParseResult.Success(
            ActionPlan(
                intent = TOOL_INTENTS.getValue(tool),
                tool = tool,
                args = validated,
                confidence = DEFAULT_CONFIDENCE,
                needConfirm = false
            )
        )
    }

    /** 从模型输出中抽取 JSON 对象：优先去掉 Markdown 代码块围栏，再取首尾大括号之间内容 */
    fun extractJsonObject(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        val fence = Regex("```(?:json|JSON)?\\s*([\\s\\S]*?)```").find(text)
        if (fence != null) {
            text = fence.groupValues[1].trim()
        } else {
            text = text.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (text.endsWith("```")) text = text.removeSuffix("```").trim()
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun parseIntent(raw: String): Intent? = when (raw.trim().lowercase()) {
        "search_accounts", "search-accounts" -> Intent.SEARCH_ACCOUNTS
        "search_media", "search-media" -> Intent.SEARCH_MEDIA
        "update_tags", "update-tags" -> Intent.UPDATE_TAGS
        "unknown", "unsupported", "none", "" -> Intent.UNKNOWN
        else -> null
    }

    private fun parseArgs(tool: String, obj: JsonObject): Result<ActionArgs> {
        val allowed = ALLOWED_TOOLS.getValue(tool)
        for (key in obj.keys) {
            if (FORBIDDEN_KEY.matches(key)) return Result.failure(IllegalArgumentException("不允许的参数：$key"))
            if (key !in allowed) return Result.failure(IllegalArgumentException("工具 $tool 不支持参数：$key"))
        }
        val strings = mutableMapOf<String, String>()
        for (key in listOf("query", "tag", "mediaType", "timeRange", "albumId")) {
            val element = obj[key] ?: continue
            if (element is JsonNull) continue
            val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: return Result.failure(IllegalArgumentException("$key 必须是字符串"))
            val clean = value.trim()
            if (clean.length > MAX_TEXT) return Result.failure(IllegalArgumentException("$key 过长"))
            if (FORBIDDEN_VALUE.matches(clean)) {
                return Result.failure(IllegalArgumentException("$key 不允许包含路径或链接"))
            }
            strings[key] = clean
        }
        val mediaType = strings["mediaType"]?.takeIf { it.isNotEmpty() }
        if (mediaType != null && mediaType !in MEDIA_TYPES) {
            return Result.failure(IllegalArgumentException("mediaType 只能是 photo / video / any"))
        }
        val timeRange = strings["timeRange"]?.takeIf { it.isNotEmpty() }
        if (timeRange != null && timeRange !in TIME_RANGES) {
            return Result.failure(IllegalArgumentException("timeRange 只能是 today / last_week / last_month / last_year / all"))
        }
        val limit = when (val l = obj["limit"]) {
            null, is JsonNull -> null
            is JsonPrimitive -> {
                val n = l.intOrNull ?: return Result.failure(IllegalArgumentException("limit 必须是整数"))
                if (n !in 1..50) return Result.failure(IllegalArgumentException("limit 超出范围 1..50"))
                n
            }
            else -> return Result.failure(IllegalArgumentException("limit 必须是整数"))
        }
        val tags = stringList(obj, "tags").getOrElse { return Result.failure(it) }
        val mediaIds = stringList(obj, "mediaIds").getOrElse { return Result.failure(it) }
        val add = stringList(obj, "add").getOrElse { return Result.failure(it) }
        val remove = stringList(obj, "remove").getOrElse { return Result.failure(it) }
        for ((name, list) in listOf("tags" to tags, "add" to add, "remove" to remove)) {
            if (list.any { it.isBlank() || it.length > MAX_TAG }) {
                return Result.failure(IllegalArgumentException("$name 中的标签不能为空且不超过 $MAX_TAG 字"))
            }
            if (list.size > MAX_LIST) return Result.failure(IllegalArgumentException("$name 数量过多"))
        }
        if (mediaIds.any { it.isBlank() || it.length > 64 || FORBIDDEN_VALUE.matches(it) }) {
            return Result.failure(IllegalArgumentException("mediaIds 不合法"))
        }
        if (mediaIds.size > MAX_LIST) return Result.failure(IllegalArgumentException("mediaIds 数量过多"))

        val args = ActionArgs(
            query = strings["query"]?.takeIf { it.isNotEmpty() },
            tag = strings["tag"]?.takeIf { it.isNotEmpty() },
            limit = limit,
            mediaType = mediaType,
            timeRange = timeRange,
            albumId = strings["albumId"]?.takeIf { it.isNotEmpty() },
            tags = tags?.takeIf { it.isNotEmpty() },
            mediaIds = mediaIds?.takeIf { it.isNotEmpty() },
            add = add?.takeIf { it.isNotEmpty() },
            remove = remove?.takeIf { it.isNotEmpty() }
        )
        return validatePerTool(tool, args)
    }

    /** 工具维度的必填约束（细粒度范围由 ToolRegistry 再做一次） */
    private fun validatePerTool(tool: String, args: ActionArgs): Result<ActionArgs> = when (tool) {
        "search_accounts" -> {
            if (listOfNotNull(args.mediaType, args.timeRange, args.albumId).isNotEmpty() ||
                args.tags != null || args.mediaIds != null || args.add != null || args.remove != null || args.album != null
            ) {
                Result.failure(IllegalArgumentException("search_accounts 参数越界"))
            } else Result.success(args)
        }
        "search_media" -> {
            if (args.tag != null || args.mediaIds != null || args.add != null || args.remove != null || args.album != null) {
                Result.failure(IllegalArgumentException("search_media 参数越界"))
            } else Result.success(args)
        }
        "update_tags" -> {
            if (args.query != null || args.tag != null || args.limit != null || args.mediaType != null ||
                args.timeRange != null || args.albumId != null || args.tags != null || args.album != null
            ) {
                Result.failure(IllegalArgumentException("update_tags 参数越界"))
            } else if (args.mediaIds.isNullOrEmpty()) {
                Result.failure(IllegalArgumentException("update_tags 缺少 mediaIds"))
            } else if (args.add.isNullOrEmpty() && args.remove.isNullOrEmpty()) {
                Result.failure(IllegalArgumentException("update_tags 需要 add 或 remove"))
            } else Result.success(args)
        }
        else -> Result.failure(IllegalArgumentException("未知工具：$tool"))
    }

    /** 可选字符串数组：字段缺失或为 null 视为空列表；存在但类型/内容非法返回 failure */
    private fun stringList(obj: JsonObject, key: String): Result<List<String>> {
        val element: JsonElement = obj[key] ?: return Result.success(emptyList())
        if (element is JsonNull) return Result.success(emptyList())
        val array = element as? JsonArray
            ?: return Result.failure(IllegalArgumentException("$key 必须是字符串数组"))
        val out = ArrayList<String>(array.size)
        for (item in array) {
            val primitive = item as? JsonPrimitive
                ?: return Result.failure(IllegalArgumentException("$key 必须是字符串数组"))
            if (!primitive.isString) return Result.failure(IllegalArgumentException("$key 必须是字符串数组"))
            val value = primitive.content.trim()
            if (FORBIDDEN_VALUE.matches(value) && key == "mediaIds") {
                return Result.failure(IllegalArgumentException("$key 不合法"))
            }
            out.add(value)
        }
        return Result.success(out)
    }

    private fun JsonObject.string(key: String): String? {
        val e = this[key] ?: return null
        if (e is JsonNull) return null
        val p = e as? JsonPrimitive ?: return null
        return if (p.isString) p.content else null
    }
}
