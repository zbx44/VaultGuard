package com.vaultguard.app.core.ai.video

import com.vaultguard.app.core.ai.tools.VideoFrame
import com.vaultguard.app.core.ai.tools.FakeVaultService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内存版索引存储（模拟加密缓存文件；索引器只通过抽象读写） */
internal class MemoryVideoIndexStore : VideoIndexStore {
    val map = LinkedHashMap<String, VideoSegmentIndex>()
    val saves = mutableListOf<VideoSegmentIndex>()
    val deleted = mutableListOf<String>()

    override suspend fun load(videoId: String): VideoSegmentIndex? = map[videoId]
    override suspend fun save(index: VideoSegmentIndex) {
        map[index.videoId] = index
        saves.add(index)
    }
    override suspend fun delete(videoId: String) {
        deleted.add(videoId)
        map.remove(videoId)
    }
    override suspend fun list(): List<VideoSegmentIndex> = map.values.toList()
}

/** 测试用取帧器：返回只含 "frame:<tMs>" 的伪 JPEG 字节，并记录请求的时间点 */
internal class FakeVideoFrameService(
    private val failTimes: Set<Long> = emptySet()
) : FakeVaultService() {
    val requested = mutableListOf<Long>()
    val returnedBytes = mutableListOf<ByteArray>()

    init {
        videoFrameProvider = { videoId, tMs, _ ->
            requested.add(tMs)
            if (tMs in failTimes) {
                null
            } else {
                val bytes = "frame:$tMs".toByteArray()
                if (tMs == 0L) returnedBytes.add(bytes)
                VideoFrame(videoId, tMs, bytes, 64, 48)
            }
        }
    }
}

/** 测试用单帧模型：记录每次调用内容，可按帧返回无效输出；可对指定帧挂起等待（测暂停/锁定） */
internal class FakeSegmentAnalyzer(
    private val invalidKeys: Set<String> = emptySet(),
    private val validJson: String = """{"desc":"海边日落，海面波光粼粼","tags":["海边","日落","风景"]}""",
    private val blockKey: String? = null,
    private val blockGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
) : VideoSegmentAnalyzer {
    data class Call(
        val key: String,
        val instruction: String,
        val maxTokens: Int,
        val bytes: ByteArray
    )

    val calls = mutableListOf<Call>()

    override suspend fun analyze(jpegBytes: ByteArray, instruction: String, maxTokens: Int): String {
        val key = String(jpegBytes)
        calls.add(Call(key, instruction, maxTokens, jpegBytes))
        if (blockKey != null && key == blockKey && blockGate != null) {
            blockGate.await()
        }
        return if (key in invalidKeys) "这不是 JSON, 只是解释文字" else validJson
    }
}

class VideoIndexerTest {

    private fun indexer(
        service: FakeVaultService,
        analyzer: VideoSegmentAnalyzer,
        store: VideoIndexStore,
        modelVersion: String = "model-a"
    ): VideoIndexer = VideoIndexer(
        service = service,
        analyzer = analyzer,
        store = store,
        modelVersion = modelVersion,
        clock = { 1_000L }
    )

    @Test
    fun seventyTwoMinuteVideoIndependentFrameCallsAndClearBuffers() = runTest {
        val service = FakeVideoFrameService()
        val analyzer = FakeSegmentAnalyzer()
        val store = MemoryVideoIndexStore()
        val duration = 72L * 60L * 1000L
        val result = indexer(service, analyzer, store).run("v1", duration)

        assertEquals(72, service.requested.size)
        assertEquals(72, analyzer.calls.size)
        assertEquals(VideoIndexStatus.COMPLETED, result.status)
        assertEquals(72, result.segments.size)
        assertEquals(72, result.processedFrames)
        assertEquals(72, result.totalFrames)
        assertEquals(0L, result.segments.first().tMs)
        assertEquals(4_260_000L, result.segments.last().tMs)
        assertTrue(result.segments.all { it.modelVersion == "model-a" && it.promptVersion == VideoSegmentPrompts.PROMPT_VERSION })
        assertTrue(result.videoTagSuggestions.contains("风景"))

        // 每次只调一次模型、每次都带单帧提示词与固定 maxTokens，不把多帧塞进同一个 prompt
        assertEquals(VideoSegmentPrompts.INSTRUCTION, analyzer.calls.first().instruction)
        assertTrue(analyzer.calls.all { it.maxTokens == VideoIndexer.DEFAULT_MAX_TOKENS })
        assertTrue(analyzer.calls.map { it.key }.distinct().size == 72)
        // 识别完成后帧字节被清零
        assertTrue(analyzer.calls.all { call -> call.bytes.all { it == 0.toByte() } })
        // 索引每帧落盘一次，最终为完成状态
        assertTrue(store.saves.size >= 72)
        assertEquals(VideoIndexStatus.COMPLETED, store.map["v1"]!!.status)
    }

    @Test
    fun parseFailureRetriesOnceThenSkipsAndContinues() = runTest {
        val badKey = "frame:120000"
        val service = FakeVideoFrameService()
        val analyzer = FakeSegmentAnalyzer(invalidKeys = setOf(badKey))
        val store = MemoryVideoIndexStore()
        val result = indexer(service, analyzer, store).run("v1", 300_000L) // 0,60,120,180,240 共 5 帧

        assertEquals(2, analyzer.calls.count { it.key == badKey })
        assertEquals(1, result.skippedTimes.count { it == 120_000L })
        assertEquals(4, result.segments.size)
        assertTrue(result.segments.none { it.tMs == 120_000L })
        assertEquals(VideoIndexStatus.COMPLETED, result.status)
        assertEquals(5, result.processedFrames)
        // 后续帧不被阻塞
        assertTrue(result.segments.any { it.tMs == 180_000L })
        assertTrue(result.segments.any { it.tMs == 240_000L })
    }

    @Test
    fun frameExtractionFailureRetriesOnceThenSkips() = runTest {
        val service = FakeVideoFrameService(failTimes = setOf(60_000L))
        val analyzer = FakeSegmentAnalyzer()
        val store = MemoryVideoIndexStore()
        val result = indexer(service, analyzer, store).run("v1", 180_000L)

        assertEquals(2, service.requested.count { it == 60_000L })
        assertEquals(listOf(60_000L), result.skippedTimes)
        assertEquals(listOf(0L, 120_000L), result.segments.map { it.tMs })
        assertEquals(VideoIndexStatus.COMPLETED, result.status)
    }

    @Test
    fun allFramesFailedKeepsMetadataAndMarksFailed() = runTest {
        val service = FakeVideoFrameService(failTimes = setOf(0L, 60_000L))
        val store = MemoryVideoIndexStore()
        val result = indexer(service, FakeSegmentAnalyzer(), store).run("v1", 120_000L)

        assertEquals(VideoIndexStatus.FAILED, result.status)
        assertTrue(result.segments.isEmpty())
        assertEquals(listOf(0L, 60_000L), result.skippedTimes)
        assertEquals(120_000L, result.durationMs)
        assertEquals("v1", result.videoId)
        assertTrue(result.error.isNotBlank())
    }

    @Test
    fun resumeFromProcessedUntilMsDoesNotReprocessFinishedFrames() = runTest {
        val service = FakeVideoFrameService()
        val analyzer = FakeSegmentAnalyzer()
        val store = MemoryVideoIndexStore()
        store.map["v1"] = VideoSegmentIndex(
            videoId = "v1",
            durationMs = 180_000L,
            status = VideoIndexStatus.RUNNING,
            processedUntilMs = 60_000L,
            segments = listOf(
                VideoSegment(0L, "已完成的第 0 帧", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION),
                VideoSegment(60_000L, "已完成的第 1 帧", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION)
            ),
            modelVersion = "model-a",
            promptVersion = VideoSegmentPrompts.PROMPT_VERSION
        )
        val result = indexer(service, analyzer, store).run("v1", 180_000L)

        assertEquals(listOf(120_000L), service.requested)
        assertEquals(listOf(0L, 60_000L, 120_000L), result.segments.map { it.tMs })
        assertEquals(VideoIndexStatus.COMPLETED, result.status)
        assertEquals(3, result.processedFrames)
    }

    @Test
    fun cancelDuringRunSavesProgressAndNextRunContinues() = runTest {
        val service = FakeVideoFrameService()
        val analyzer = FakeSegmentAnalyzer()
        val store = MemoryVideoIndexStore()
        val idx = indexer(service, analyzer, store)
        var job: kotlinx.coroutines.Job? = null
        job = launch {
            idx.run("v1", 300_000L) { progress ->
                if (progress.segments.size >= 2) job?.cancel()
            }
        }
        job.join()

        val partial = store.map["v1"]
        assertNotNull(partial)
        assertTrue(partial!!.segments.size >= 2)
        assertTrue(partial.status == VideoIndexStatus.RUNNING || partial.status == VideoIndexStatus.PAUSED)
        val savedTimes = partial.segments.map { it.tMs }.toSet()
        val requestedBefore = service.requested.toSet()

        // 另起一个续跑任务（模拟重启后从断点继续）：已完成帧不再请求取帧
        val service2 = FakeVideoFrameService()
        val result = indexer(service2, FakeSegmentAnalyzer(), store).run("v1", 300_000L)
        assertTrue(service2.requested.none { it in savedTimes })
        assertTrue(service2.requested.size == 5 - savedTimes.size)
        assertEquals(5, result.segments.size)
        assertEquals(VideoIndexStatus.COMPLETED, result.status)
        assertTrue(requestedBefore.isNotEmpty())
    }

    @Test
    fun restartAndStaleModelVersionRebuildFromZero() = runTest {
        val service = FakeVideoFrameService()
        val analyzer = FakeSegmentAnalyzer()
        val store = MemoryVideoIndexStore()
        val idx = indexer(service, analyzer, store)
        idx.run("v1", 120_000L)
        assertEquals(2, service.requested.size)

        // restart = true：重新索引覆盖旧片段
        val restarted = idx.run("v1", 120_000L, restart = true)
        assertEquals(4, service.requested.size)
        assertEquals(listOf(0L, 60_000L), restarted.segments.map { it.tMs })

        // 模型版本变化：旧索引标记需重建并自动从 0s 重跑
        val rebuilt = indexer(FakeVideoFrameService(), FakeSegmentAnalyzer(), store, modelVersion = "model-b")
            .run("v1", 120_000L)
        assertEquals("model-b", rebuilt.modelVersion)
        assertTrue(rebuilt.segments.all { it.modelVersion == "model-b" })
        assertTrue(store.map["v1"]!!.isStale("model-a", VideoSegmentPrompts.PROMPT_VERSION))
        assertFalse(store.map["v1"]!!.isStale("model-b", VideoSegmentPrompts.PROMPT_VERSION))
    }
}
