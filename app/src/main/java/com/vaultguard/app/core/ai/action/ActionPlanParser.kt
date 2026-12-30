package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.tools.ArgType
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.ai.tools.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
 * ActionPlan 严格解析器（v1.10 起由 [ToolRegistry] 的 ToolSpec 驱动）：
 * - 可用工具、参数白名单、类型/取值/长度/数量约束全部来自 plannerVisible 的 ToolSpec；
 * - 只拒绝参数名明显属于路径/密钥/密码类、且未登记在 schema 的字段；
 * - 兼容剥离 ```json 代码块围栏与前后解释文字；
 * - 任何异常都返回 [PlanParseResult.Failure]，绝不抛出到调用方。
 */
object ActionPlanParser {

    /** 默认注册表下规划器允许的工具 → 参数白名单（兼容旧引用） */
    val ALLOWED_TOOLS: Map<String, Set<String>>
        get() = allowedTools(ToolRegistry.createDefault())

    fun allowedTools(registry: ToolRegistry): Map<String, Set<String>> =
        registry.plannerVisible().associate { it.name to it.argSchema.keys }

    private val TOP_LEVEL_KEYS = setOf("intent", "tool", "args", "confidence", "needConfirm")

    /** 未登记在 schema 的路径 / 密钥 / 密码类参数名一律拒绝（即使出现在 args 里） */
    private val FORBIDDEN_KEY = Regex(
        "(?i).*(path|dir|uri|url|key|secret|password|passwd|pwd|token|vmk|kek|salt|iv|nonce|cipher|keystore).*"
    )

    /** 参数值里不允许出现文件路径 / 内容 URI 等指向本机文件的内容（允许路径的参数需在 ToolSpec.allowPathLikeArgs 登记） */
    private val FORBIDDEN_VALUE = Regex(
        "(?i).*(content://|file://|/storage/|/sdcard/|/data/|/system/|\\\\|\\u0000).*"
    )

    private const val DEFAULT_MAX_LENGTH = 60
    private const val DEFAULT_ITEM_MAX = 64
    private const val DEFAULT_LIST_MAX = 50
    private val DEFAULT_INT_RANGE = 1..50
    private const val DEFAULT_CONFIDENCE = 0.9

    private val COMPACT_PREFIXES = listOf("输出：", "输出:", "答案：", "答案:", "指令：", "指令:", "Output:", "output:")
    private val UNKNOWN_WORDS = setOf("unknown", "none", "null", "")

    fun parse(raw: String, registry: ToolRegistry = ToolRegistry.createDefault()): PlanParseResult {
        val jsonText = extractJsonObject(raw)
        if (jsonText != null) {
            val jsonResult = parseJson(jsonText, registry)
            if (jsonResult is PlanParseResult.Success) return jsonResult
            // 少数输出同时夹带解释与一行指令：JSON 失败时再尝试紧凑行
            parseCompact(raw, registry)?.let { return it }
            return jsonResult
        }
        parseCompact(raw, registry)?.let { return it }
        return PlanParseResult.Failure("没有找到 JSON 对象或指令行")
    }

    private fun parseJson(jsonText: String, registry: ToolRegistry): PlanParseResult {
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

        val spec: ToolSpec?
        if (tool.isNotEmpty()) {
            val found = registry.spec(tool)?.takeIf { it.plannerVisible }
                ?: return PlanParseResult.Failure("未知工具：$tool")
            if (intentRaw.isNotEmpty()) {
                val parsedIntent = Intent.parse(intentRaw)
                    ?: return PlanParseResult.Failure("未知意图：$intentRaw")
                if (parsedIntent != Intent.ofTool(tool)) {
                    return PlanParseResult.Failure("intent 与 tool 不一致")
                }
            }
            spec = found
        } else {
            // tool 为空：只接受 UNKNOWN / unknown 意图，表示模型主动放弃
            val parsed = Intent.parse(intentRaw)
            if (parsed != Intent.UNKNOWN) {
                return PlanParseResult.Failure(if (parsed == null) "未知意图：$intentRaw" else "缺少工具名")
            }
            spec = null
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

        if (spec == null) {
            if (argsObj.isNotEmpty()) return PlanParseResult.Failure("未知意图不应携带参数")
            return PlanParseResult.Success(
                ActionPlan(Intent.UNKNOWN, null, ActionArgs(), confidence, needConfirm)
            )
        }

        val args = parseArgs(spec, argsObj).getOrElse { return PlanParseResult.Failure(it.message ?: "参数不合法") }
        return PlanParseResult.Success(
            ActionPlan(
                intent = Intent.ofTool(spec.name),
                tool = spec.name,
                args = args,
                confidence = confidence,
                needConfirm = needConfirm
            )
        )
    }

    /**
     * 解析一行式紧凑指令（v1.9.6 起模型默认输出格式）：
     * `工具|key=value|key=value`，如 `search_accounts|query=文档中台`；
     * 列表参数用逗号分隔；`unknown` 表示无法处理。
     * 逐行扫描，跳过解释文字、示例行与代码围栏，解析失败返回 null。
     */
    private fun parseCompact(raw: String, registry: ToolRegistry): PlanParseResult? {
        val allowed = allowedTools(registry)
        for (rawLine in raw.lineSequence()) {
            val candidate = rawLine.trim().trim('`', '"', '“', '”', '\'', ' ')
            if (candidate.isEmpty() || candidate.startsWith("```")) continue
            if (candidate.startsWith("用户：") || candidate.startsWith("用户:") || candidate.startsWith("示例")) continue
            parseCompactCandidate(candidate, registry, allowed)?.let { return it }
        }
        return null
    }

    private fun parseCompactCandidate(
        line: String,
        registry: ToolRegistry,
        allowed: Map<String, Set<String>>
    ): PlanParseResult? {
        var text = line
        for (prefix in COMPACT_PREFIXES) {
            if (text.startsWith(prefix)) {
                text = text.removePrefix(prefix).trim()
                break
            }
        }
        text = text.replace('｜', '|').trim().trim('`', '"', '“', '”', '\'')
        text = text.trimEnd('。', '；', ';', '.')
        // 只跳过 JSON 行；一行式指令的正文参数可能包含 { }（如笔记正文），不能因为包含花括号就拒绝
        if (text.isEmpty() || text.first() == '{' || text.first() == '}') return null
        val parts = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        val toolRaw = parts.first().lowercase(Locale.ROOT).trim('"', '\'')
        val tool = when {
            toolRaw in allowed -> toolRaw
            toolRaw in UNKNOWN_WORDS -> ""
            else -> return null
        }
        val spec = if (tool.isEmpty()) null else registry.spec(tool)!!

        var args = ActionArgs()
        for (part in parts.drop(1)) {
            val eq = part.indexOf('=')
            if (eq <= 0) return null
            val key = part.substring(0, eq).trim()
            val type = spec?.argSchema?.get(key) ?: return null
            val rawValue = part.substring(eq + 1).trim().trim('"', '\'', '“', '”')
            if (rawValue.isEmpty() || rawValue.equals("无", ignoreCase = true) || rawValue.equals("null", ignoreCase = true)) continue
            when (type) {
                ArgType.INT -> {
                    val range = spec.argIntRanges[key] ?: DEFAULT_INT_RANGE
                    val n = rawValue.toIntOrNull()?.takeIf { it in range } ?: return null
                    args = args.withValue(key, ArgValue.Number(n))
                }
                ArgType.STRING_LIST -> {
                    val maxItems = spec.argListMaxSize[key] ?: DEFAULT_LIST_MAX
                    val itemMax = spec.argListItemMax[key] ?: DEFAULT_ITEM_MAX
                    val items = rawValue.split(',', '，', '、')
                        .map { it.trim().trim('"', '\'', '“', '”') }
                        .filter { it.isNotEmpty() }
                    if (items.isEmpty() || items.size > maxItems) return null
                    if (items.any { it.length > itemMax }) return null
                    if (key !in spec.allowPathLikeArgs && items.any { FORBIDDEN_VALUE.matches(it) }) return null
                    args = args.withValue(key, ArgValue.Items(items))
                }
                ArgType.STRING -> {
                    val maxLen = spec.argMaxLengths[key] ?: DEFAULT_MAX_LENGTH
                    if (rawValue.length > maxLen) return null
                    if (key !in spec.allowPathLikeArgs && FORBIDDEN_VALUE.matches(rawValue)) return null
                    val choices = spec.argChoices[key]
                    val value = if (choices != null) {
                        val lowered = rawValue.lowercase(Locale.ROOT)
                        if (lowered !in choices) return null
                        lowered
                    } else {
                        rawValue
                    }
                    args = args.withValue(key, ArgValue.Text(value))
                }
            }
        }

        if (tool.isEmpty()) {
            if (parts.size > 1) return null
            return PlanParseResult.Success(ActionPlan(Intent.UNKNOWN, null, ActionArgs(), 0.1, false))
        }
        if (spec!!.requiredArgs.any { args.value(it) == null }) return null
        if (spec.validateArgs?.invoke(args) != null) return null
        return PlanParseResult.Success(
            ActionPlan(
                intent = Intent.ofTool(tool),
                tool = tool,
                args = args,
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

    private fun parseArgs(spec: ToolSpec, obj: JsonObject): Result<ActionArgs> {
        var args = ActionArgs()
        for ((key, element) in obj) {
            val type = spec.argSchema[key]
            if (type == null) {
                return if (FORBIDDEN_KEY.matches(key)) {
                    Result.failure(IllegalArgumentException("不允许的参数：$key"))
                } else {
                    Result.failure(IllegalArgumentException("工具 ${spec.name} 不支持参数：$key"))
                }
            }
            if (element is JsonNull) continue
            when (type) {
                ArgType.STRING -> {
                    val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                        ?: return Result.failure(IllegalArgumentException("$key 必须是字符串"))
                    val clean = value.trim()
                    val maxLen = spec.argMaxLengths[key] ?: DEFAULT_MAX_LENGTH
                    if (clean.length > maxLen) return Result.failure(IllegalArgumentException("$key 过长"))
                    if (key !in spec.allowPathLikeArgs && FORBIDDEN_VALUE.matches(clean)) {
                        return Result.failure(IllegalArgumentException("$key 不允许包含路径或链接"))
                    }
                    val choices = spec.argChoices[key]
                    val normalized = if (choices != null && clean.isNotEmpty()) {
                        val lowered = clean.lowercase(Locale.ROOT)
                        if (lowered !in choices) {
                            return Result.failure(IllegalArgumentException("$key 只能是 ${choices.joinToString(" / ")}"))
                        }
                        lowered
                    } else {
                        clean
                    }
                    if (normalized.isNotEmpty()) args = args.withValue(key, ArgValue.Text(normalized))
                }
                ArgType.INT -> {
                    val n = (element as? JsonPrimitive)?.intOrNull
                        ?: return Result.failure(IllegalArgumentException("$key 必须是整数"))
                    val range = spec.argIntRanges[key] ?: DEFAULT_INT_RANGE
                    if (n !in range) {
                        return Result.failure(IllegalArgumentException("$key 超出范围 ${range.first}..${range.last}"))
                    }
                    args = args.withValue(key, ArgValue.Number(n))
                }
                ArgType.STRING_LIST -> {
                    val array = element as? JsonArray
                        ?: return Result.failure(IllegalArgumentException("$key 必须是字符串数组"))
                    val maxItems = spec.argListMaxSize[key] ?: DEFAULT_LIST_MAX
                    if (array.size > maxItems) return Result.failure(IllegalArgumentException("$key 数量过多"))
                    val itemMax = spec.argListItemMax[key] ?: DEFAULT_ITEM_MAX
                    val out = ArrayList<String>(array.size)
                    for (item in array) {
                        val primitive = item as? JsonPrimitive
                        if (primitive == null || !primitive.isString) {
                            return Result.failure(IllegalArgumentException("$key 必须是字符串数组"))
                        }
                        val value = primitive.content.trim()
                        if (value.isEmpty() || value.length > itemMax) {
                            return Result.failure(IllegalArgumentException("$key 中的值不能为空且不超过 $itemMax 字"))
                        }
                        if (key !in spec.allowPathLikeArgs && FORBIDDEN_VALUE.matches(value)) {
                            return Result.failure(IllegalArgumentException("$key 不合法"))
                        }
                        out.add(value)
                    }
                    if (out.isNotEmpty()) args = args.withValue(key, ArgValue.Items(out))
                }
            }
        }
        spec.requiredArgs.firstOrNull { args.value(it) == null }?.let {
            return Result.failure(IllegalArgumentException("缺少参数：$it"))
        }
        spec.validateArgs?.invoke(args)?.let {
            return Result.failure(IllegalArgumentException(it))
        }
        return Result.success(args)
    }

    private fun JsonObject.string(key: String): String? {
        val e = this[key] ?: return null
        if (e is JsonNull) return null
        val p = e as? JsonPrimitive ?: return null
        return if (p.isString) p.content else null
    }
}
