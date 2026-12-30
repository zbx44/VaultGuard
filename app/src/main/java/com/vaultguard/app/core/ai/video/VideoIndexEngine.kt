package com.vaultguard.app.core.ai.video

import com.vaultguard.app.core.ai.tools.VaultService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/**
 * 单帧模型识别调用抽象（生产环境走 LocalLlm.describeImage，测试用 fake 替换）：
 * 每次只传一帧 JPEG 字节与单帧提示词，不把多帧塞进同一个 prompt。
 */
fun interface VideoSegmentAnalyzer {
    suspend fun analyze(jpegBytes: ByteArray, instruction: String, maxTokens: Int): String
}

/**
 * 加密片段索引的存储抽象（生产环境由 VaultRepository 实现，密文文件为
 * vault/index/video_segments/<videoId>.enc.json）；索引器不接触文件路径、密钥或加密参数。
 */
interface VideoIndexStore {
    suspend fun load(videoId: String): VideoSegmentIndex?
    suspend fun save(index: VideoSegmentIndex)
    suspend fun delete(videoId: String)
    suspend fun list(): List<VideoSegmentIndex>
}

/**
 * 视频片段索引器（纯逻辑，可在 JVM 单测中运行）：
 * - 时间点：0, 60s, 120s… < durationMs（首帧必须抽；不抽等于/超过 duration 的时间点）；
 * - 串行处理每帧：VaultService.getVideoFrame → 内存 JPEG → 单帧模型识别 → 解析 JSON → 写入片段；
 * - 单帧取帧/模型失败重试 1 次，仍失败记入 skippedTimes 并继续下一帧，不阻塞整个任务；
 * - 每帧处理完立即写入加密索引（断点续跑依据 processedUntilMs + segments/skippedTimes，不重复已完成帧）；
 * - 每帧独立调用模型，帧字节用完后清零；不写任何明文临时文件。
 */
class VideoIndexer(
    private val service: VaultService,
    private val analyzer: VideoSegmentAnalyzer,
    private val store: VideoIndexStore,
    private val modelVersion: String,
    private val maxTokens: Int = DEFAULT_MAX_TOKENS,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEdge: Int = DEFAULT_MAX_EDGE
) {
    /**
     * 执行或继续索引：
     * - [restart] 为 true 时丢弃旧索引从 0s 重新开始（重新索引）；
     * - 否则从旧索引的 processedUntilMs 之后继续，不重复已完成/已跳过的帧；
     * - 模型或提示词版本变化导致旧索引过期时同样从 0s 重建。
     */
    suspend fun run(
        videoId: String,
        durationMs: Long,
        restart: Boolean = false,
        onProgress: (VideoSegmentIndex) -> Unit = {}
    ): VideoSegmentIndex {
        val existing = if (restart) null else store.load(videoId)
        // 模型/提示词变化或上次全部失败（FAILED）时不沿用旧进度，从 0s 重建
        val usable = existing?.takeIf {
            it.status != VideoIndexStatus.FAILED &&
                !it.isStale(modelVersion, VideoSegmentPrompts.PROMPT_VERSION)
        }
        val totalDuration = when {
            durationMs > 0L -> durationMs
            usable != null && usable.durationMs > 0L -> usable.durationMs
            else -> 0L
        }
        var index = if (usable != null) {
            usable.copy(
                videoId = videoId,
                durationMs = totalDuration,
                frameIntervalMs = VideoIndexTimeline.FRAME_INTERVAL_MS,
                status = VideoIndexStatus.RUNNING,
                modelVersion = modelVersion,
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION,
                pausedByUser = false,
                error = "",
                updatedAt = clock()
            )
        } else {
            VideoSegmentIndex(
                videoId = videoId,
                durationMs = totalDuration,
                frameIntervalMs = VideoIndexTimeline.FRAME_INTERVAL_MS,
                status = VideoIndexStatus.RUNNING,
                processedUntilMs = -1L,
                modelVersion = modelVersion,
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION,
                updatedAt = clock()
            )
        }
        store.save(index)
        onProgress(index)

        val times = VideoIndexTimeline.frameTimes(totalDuration, index.frameIntervalMs)
        val done = (index.segments.map { it.tMs } + index.skippedTimes).toSet()
        val pending = times.filter { it > index.processedUntilMs && it !in done }

        for (t in pending) {
            currentCoroutineContext().ensureActive()
            val segment = processFrame(videoId, t)
            index = if (segment != null) {
                index.copy(
                    segments = (index.segments + segment).sortedBy { it.tMs },
                    processedUntilMs = maxOf(index.processedUntilMs, t),
                    updatedAt = clock()
                )
            } else {
                index.copy(
                    skippedTimes = (index.skippedTimes + t).distinct().sorted(),
                    processedUntilMs = maxOf(index.processedUntilMs, t),
                    updatedAt = clock()
                )
            }
            store.save(index)
            onProgress(index)
        }

        val allFailed = index.segments.isEmpty() && index.skippedTimes.isNotEmpty()
        val finished = index.copy(
            status = if (allFailed) VideoIndexStatus.FAILED else VideoIndexStatus.COMPLETED,
            videoTagSuggestions = VideoSegmentAggregator.suggestTags(index.segments),
            error = if (allFailed) "所有帧识别失败，可重试或重新索引" else "",
            updatedAt = clock()
        )
        store.save(finished)
        onProgress(finished)
        return finished
    }

    /**
     * 取帧 + 单帧识别，最多尝试 [MAX_ATTEMPTS] 次：
     * 每次尝试都重新走安全取帧接口，取帧失败、模型异常或 JSON 解析失败都算一次失败；
     * 全部失败返回 null（由调用方记入 skippedTimes 并继续下一帧）。
     */
    private suspend fun processFrame(videoId: String, tMs: Long): VideoSegment? {
        repeat(MAX_ATTEMPTS) {
            val frame = try {
                service.getVideoFrame(videoId, tMs, maxEdge)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            } ?: return@repeat
            val jpeg = frame.jpegBytes
            if (jpeg.isEmpty()) {
                jpeg.fill(0)
                return@repeat
            }
            try {
                val raw = callModel(jpeg) ?: return@repeat
                val parsed = VideoSegmentParser.parse(raw) ?: return@repeat
                return VideoSegment(
                    tMs = tMs,
                    desc = parsed.desc,
                    tags = parsed.tags,
                    modelVersion = modelVersion,
                    promptVersion = VideoSegmentPrompts.PROMPT_VERSION
                )
            } finally {
                // 明文帧只在内存短暂存在，识别完立即清零
                jpeg.fill(0)
            }
        }
        return null
    }

    private suspend fun callModel(jpeg: ByteArray): String? = try {
        val raw = if (timeoutMs > 0L) {
            withTimeout(timeoutMs) { analyzer.analyze(jpeg, VideoSegmentPrompts.INSTRUCTION, maxTokens) }
        } else {
            analyzer.analyze(jpeg, VideoSegmentPrompts.INSTRUCTION, maxTokens)
        }
        raw
    } catch (_: TimeoutCancellationException) {
        null
    } catch (c: CancellationException) {
        throw c
    } catch (_: Throwable) {
        null
    }

    companion object {
        /** 每帧最多调用模型 2 次：首次 + 解析/调用失败重试 1 次 */
        const val MAX_ATTEMPTS = 2

        /** 单帧描述 60 字 + JSON 结构与标签的 token 余量（96 偏紧，容易把 JSON 或列举项截断） */
        const val DEFAULT_MAX_TOKENS = 160
        const val DEFAULT_TIMEOUT_MS = 90_000L
        const val DEFAULT_MAX_EDGE = 768
    }
}
