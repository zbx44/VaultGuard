package com.vaultguard.app.core.ai.video

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 视频 AI 索引任务状态（持久化在加密索引文件内） */
@Serializable
enum class VideoIndexStatus(val label: String) {
    /** 已排队等待执行（导入后自动入队/用户手动开始） */
    QUEUED("排队中"),
    /** 正在逐帧识别；应用被杀后留在文件中的 RUNNING 会在下次解锁时按断点续跑 */
    RUNNING("索引中"),
    /** 已暂停（用户暂停或锁定/退出时保存） */
    PAUSED("已暂停"),
    /** 全部时间点处理完成（允许部分帧 skipped） */
    COMPLETED("已完成"),
    /** 所有帧都识别失败，保留索引文件与元数据，可手动重新索引 */
    FAILED("识别失败")
}

/** 单个时间点的画面描述（每 60 秒 1 帧，每帧独立调用一次模型） */
@Serializable
data class VideoSegment(
    val tMs: Long,
    val desc: String,
    val tags: List<String> = emptyList(),
    val modelVersion: String = "",
    val promptVersion: Int = 0
)

/**
 * 视频片段索引（加密缓存文件 vault/index/video_segments/<videoId>.enc.json）：
 * 可删除可重建，不属于正式资产，不改动视频的正式标签。
 */
@Serializable
data class VideoSegmentIndex(
    val videoId: String,
    val durationMs: Long = 0L,
    val frameIntervalMs: Long = VideoIndexTimeline.FRAME_INTERVAL_MS,
    val status: VideoIndexStatus = VideoIndexStatus.QUEUED,
    /** 已处理到的最后一个时间点（毫秒）；-1 表示尚未处理任何帧 */
    val processedUntilMs: Long = -1L,
    val segments: List<VideoSegment> = emptyList(),
    /** 单帧重试后仍失败的时间点，续跑时不会重复处理 */
    val skippedTimes: List<Long> = emptyList(),
    /** 视频级标签建议：由代码按片段标签频次聚合，不调用模型做全片摘要 */
    val videoTagSuggestions: List<String> = emptyList(),
    val modelVersion: String = "",
    val promptVersion: Int = 0,
    /** 用户主动暂停：解锁后不自动继续；锁定导致的暂停为 false，解锁后自动续跑 */
    val pausedByUser: Boolean = false,
    val updatedAt: Long = 0L,
    val error: String = ""
) {
    val totalFrames: Int get() = VideoIndexTimeline.frameTimes(durationMs, frameIntervalMs).size
    val processedFrames: Int get() = (segments.map { it.tMs } + skippedTimes).distinct().count { it >= 0L }
    val isComplete: Boolean get() = status == VideoIndexStatus.COMPLETED

    /** 锁定/退出/被杀后需要自动续跑的状态（用户主动暂停的不算） */
    val isResumableAfterUnlock: Boolean
        get() = !pausedByUser && (
            status == VideoIndexStatus.QUEUED ||
                status == VideoIndexStatus.RUNNING ||
                status == VideoIndexStatus.PAUSED
            )

    /** 模型或提示词版本变化时标记需重建（旧提示词/旧模型产出的片段不再可信） */
    fun isStale(modelVersion: String, promptVersion: Int): Boolean {
        if (segments.isEmpty()) return false
        if (this.modelVersion != modelVersion || this.promptVersion != promptVersion) return true
        return segments.any { it.modelVersion != modelVersion || it.promptVersion != promptVersion }
    }
}

/** 抽帧时间点规则：t=0s、60s、120s… 直到小于视频时长；时长不足 60 秒只抽 0s */
object VideoIndexTimeline {
    const val FRAME_INTERVAL_MS = 60_000L

    fun frameTimes(durationMs: Long, intervalMs: Long = FRAME_INTERVAL_MS): List<Long> {
        val step = if (intervalMs > 0L) intervalMs else FRAME_INTERVAL_MS
        if (durationMs <= 0L) return listOf(0L)
        val out = ArrayList<Long>()
        var t = 0L
        while (t < durationMs) {
            out.add(t)
            t += step
        }
        if (out.isEmpty()) out.add(0L)
        return out
    }
}

/** 单帧模型输出解析结果 */
data class VideoSegmentResult(
    val desc: String,
    val tags: List<String>
)

/**
 * 解析单帧识别的 JSON：{"desc":"完整描述画面，不超过60字","tags":["2-4个中文标签"]}。
 * 容忍 Markdown 代码块、前后解释文字与多余空白；不是合法 JSON 或没有可用内容时返回 null（由调用方重试/跳过）。
 */
object VideoSegmentParser {
    /** 描述硬上限（提示词要求 60 字，这里留出余量避免完整句子被硬截断） */
    const val MAX_DESC = 80
    const val MAX_TAGS = 4
    private const val MAX_TAG_LENGTH = 12
    /** 截断后不应残留的悬空分隔符 */
    private val TRAILING_SEPARATORS = charArrayOf('、', '，', ',', '；', ';', '：', ':', '·', '—', '-', ' ')

    private val SPECIAL_TOKEN = Regex("<\\|[^|>]*\\|>")
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val DESC_KEYS = listOf("desc", "description", "描述", "内容")
    private val TAG_KEYS = listOf("tags", "tag", "标签", "关键词")

    fun parse(raw: String): VideoSegmentResult? {
        val text = SPECIAL_TOKEN.replace(raw, "").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return null
        val jsonText = extractJsonObject(text) ?: return null
        val obj = runCatching { json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull() ?: return null
        val desc = DESC_KEYS.firstNotNullOfOrNull { key -> stringValue(obj[key]) }
            ?.let { cleanDesc(it) }
            .orEmpty()
        val tags = TAG_KEYS.firstNotNullOfOrNull { key -> tagValue(obj[key]) }.orEmpty()
        if (desc.isBlank() && tags.isEmpty()) return null
        return VideoSegmentResult(desc = desc, tags = tags)
    }

    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun primitiveContent(element: JsonElement?): String? {
        if (element !is JsonPrimitive || element is JsonNull) return null
        return element.content.takeIf { it.isNotBlank() }
    }

    private fun stringValue(element: JsonElement?): String? = primitiveContent(element)

    private fun cleanDesc(raw: String): String {
        val cleaned = raw
            .replace(SPECIAL_TOKEN, "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('"', '“', '”', '「', '」', '\'', '。', ' ', '\n')
        val bounded = if (cleaned.length <= MAX_DESC) cleaned else cutDesc(cleaned, MAX_DESC)
        return bounded.trimEnd(*TRAILING_SEPARATORS).trim()
    }

    /**
     * 超过上限时优先在完整句末截断，其次在分句处截断并加省略号提示，
     * 绝不在列举中间硬切出「阿莫西林胶囊、。」这类悬空半句。
     */
    private fun cutDesc(text: String, max: Int): String {
        val head = text.substring(0, max)
        val sentenceEnd = head.indexOfLast { it in "。！？!?" }
        val clauseEnd = head.indexOfLast { it in "，,；;、" }
        return when {
            sentenceEnd >= clauseEnd && sentenceEnd >= 0 ->
                head.substring(0, sentenceEnd + 1).trimEnd(*TRAILING_SEPARATORS)
            clauseEnd >= 0 ->
                head.substring(0, clauseEnd).trimEnd(*TRAILING_SEPARATORS).take(max - 1) + "…"
            else ->
                head.trimEnd(*TRAILING_SEPARATORS).take(max - 1) + "…"
        }
    }

    private fun tagValue(element: JsonElement?): List<String>? {
        if (element == null || element is JsonNull) return null
        val raw: List<String> = when (element) {
            is JsonArray -> element.mapNotNull { primitiveContent(it) }
            is JsonPrimitive -> element.content.split(Regex("[，,、;；\\s]+"))
            else -> return null
        }
        val tags = raw.map { it.trim().trim('#', '“', '”', '"', '。', '.') }
            .filter { it.isNotEmpty() }
            .map { it.take(MAX_TAG_LENGTH) }
            .distinct()
            .take(MAX_TAGS)
        return tags.ifEmpty { null }
    }
}

/** 单帧识别提示词：要求只输出 JSON，禁止 Markdown 和解释 */
object VideoSegmentPrompts {
    /** 提示词版本；提示词改动时递增，旧索引会被标记为需重建（v2：描述上限 30→60 字并要求完整句，v1.14.1） */
    const val PROMPT_VERSION = 2

    val INSTRUCTION: String = """看这张视频截图，用中文客观、完整地描述画面并给出标签。描述要写成通顺完整的句子，说清场景、主体和数量；画面里有列举的物品时把名称写全，不要写到一半就省略，不超过60字。只输出一个 JSON 对象，不要 Markdown 代码块，不要解释：
{"desc":"完整描述画面，不超过60字","tags":["2-4个中文标签"]}"""
}

/** 代码聚合片段标签频次生成视频级标签建议（不做全片摘要、不调用模型） */
object VideoSegmentAggregator {
    const val MAX_SUGGESTIONS = 5

    fun suggestTags(segments: List<VideoSegment>, limit: Int = MAX_SUGGESTIONS): List<String> {
        if (segments.isEmpty() || limit <= 0) return emptyList()
        val counts = LinkedHashMap<String, Int>()
        for (segment in segments) {
            for (raw in segment.tags) {
                val tag = raw.trim()
                if (tag.isEmpty()) continue
                counts[tag] = (counts[tag] ?: 0) + 1
            }
        }
        // 帧数较多时至少出现 2 次才作为视频级标签，避免偶发噪声
        val minCount = if (segments.size >= 4) 2 else 1
        return counts.entries
            .filter { it.value >= minCount }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }
}
