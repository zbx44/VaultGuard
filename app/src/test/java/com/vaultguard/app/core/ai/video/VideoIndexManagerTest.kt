package com.vaultguard.app.core.ai.video

import com.vaultguard.app.core.ai.AiTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoIndexManagerTest {

    private suspend fun waitUntil(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(5)
        }
    }

    private fun manager(
        scope: CoroutineScope,
        service: FakeVideoFrameService,
        analyzer: VideoSegmentAnalyzer,
        store: MemoryVideoIndexStore,
        enabled: Boolean = true,
        tier: AiTier = AiTier.HIGH,
        applyTags: suspend (String, List<String>) -> Int = { _, _ -> 0 }
    ): VideoIndexManager = VideoIndexManager(
        service = service,
        store = store,
        analyzer = analyzer,
        modelVersion = { "model-a" },
        scope = scope,
        autoIndexEnabled = { enabled },
        tierProvider = { tier },
        applyVideoTags = applyTags,
        clock = { 2_000L }
    )

    @Test
    fun autoEnqueueRespectsSettingAndLowTier() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            val disabled = manager(scope, service, FakeSegmentAnalyzer(), store, enabled = false)
            disabled.enqueueAfterImport("v1", 120_000L)
            delay(80)
            assertTrue(store.map.isEmpty())
            assertTrue(service.requested.isEmpty())

            val low = manager(scope, service, FakeSegmentAnalyzer(), store, enabled = true, tier = AiTier.LOW)
            low.enqueueAfterImport("v1", 120_000L)
            delay(80)
            assertTrue(store.map.isEmpty())
            assertTrue(service.requested.isEmpty())

            // 手动建索引在低端档位仍可用
            low.start("v1", 120_000L)
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            assertEquals(2, store.map["v1"]!!.segments.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun autoEnqueueOnHighTierRunsInBackgroundToCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.enqueueAfterImport("v1", 180_000L)
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            val index = mgr.indexes.value["v1"]
            assertNotNull(index)
            assertEquals(3, index!!.segments.size)
            assertEquals(3, index.totalFrames)
            assertEquals(3, index.processedFrames)
            assertEquals(listOf(0L, 60_000L, 120_000L), service.requested)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pauseSavesProgressAndResumeDoesNotReprocessFinishedFrames() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            val analyzer = FakeSegmentAnalyzer(blockKey = "frame:60000", blockGate = gate)
            val mgr = manager(scope, service, analyzer, store)
            mgr.start("v1", 180_000L)

            waitUntil { store.map["v1"]?.processedUntilMs == 0L }
            mgr.pause("v1")
            waitUntil {
                val idx = store.map["v1"]
                idx?.status == VideoIndexStatus.PAUSED && idx.pausedByUser
            }
            val paused = store.map["v1"]!!
            assertEquals(1, paused.segments.size)
            assertEquals(0L, paused.processedUntilMs)
            assertTrue(mgr.indexes.value["v1"]!!.pausedByUser)
            val requestedWhilePaused = service.requested.size
            delay(80)
            assertEquals(requestedWhilePaused, service.requested.size)

            // 继续：已完成帧（0s）不再重新取帧/识别
            gate.complete(Unit)
            mgr.resume("v1", 180_000L)
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            val done = store.map["v1"]!!
            assertEquals(listOf(0L, 60_000L, 120_000L), done.segments.map { it.tMs })
            assertEquals(1, service.requested.count { it == 0L })
            assertEquals(1, done.segments.count { it.tMs == 0L })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun lockPausesAndSavesProgressUnlockResumesFromBreakpoint() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            val analyzer = FakeSegmentAnalyzer(blockKey = "frame:60000", blockGate = gate)
            val mgr = manager(scope, service, analyzer, store)
            mgr.start("v1", 180_000L)
            waitUntil { store.map["v1"]?.processedUntilMs == 0L }

            mgr.onLocked()
            waitUntil {
                val idx = store.map["v1"]
                idx?.status == VideoIndexStatus.PAUSED && !idx.pausedByUser
            }
            // 锁定时清空内存状态，磁盘（fake store）保留已保存进度
            waitUntil { mgr.indexes.value.isEmpty() }
            assertEquals(1, store.map["v1"]!!.segments.size)

            // 模拟重新解锁：从断点继续，不重复已完成的 0s
            gate.complete(Unit)
            val callsBefore = service.requested.count { it == 0L }
            mgr.onUnlocked()
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            val done = store.map["v1"]!!
            assertEquals(listOf(0L, 60_000L, 120_000L), done.segments.map { it.tMs })
            assertEquals(callsBefore, service.requested.count { it == 0L })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resumeAfterRestartUsesPersistedRunningState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 180_000L,
                status = VideoIndexStatus.RUNNING,
                processedUntilMs = 60_000L,
                segments = listOf(
                    VideoSegment(0L, "旧帧0", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION),
                    VideoSegment(60_000L, "旧帧1", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION)
                ),
                modelVersion = "model-a",
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION
            )
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.onUnlocked()
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            assertEquals(listOf(120_000L), service.requested)
            assertEquals(3, store.map["v1"]!!.segments.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun userPausedIndexIsNotAutoResumedOnUnlock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 120_000L,
                status = VideoIndexStatus.PAUSED,
                processedUntilMs = 0L,
                segments = listOf(VideoSegment(0L, "旧帧0", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION)),
                modelVersion = "model-a",
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION,
                pausedByUser = true
            )
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.onUnlocked()
            delay(100)
            assertEquals(VideoIndexStatus.PAUSED, store.map["v1"]!!.status)
            assertTrue(service.requested.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun deleteIndexAndReindexClearsAndRebuilds() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.start("v1", 120_000L)
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            assertEquals(2, service.requested.size)

            mgr.deleteIndex("v1")
            waitUntil { store.map["v1"] == null && mgr.indexes.value["v1"] == null }
            assertNull(store.map["v1"])

            mgr.reindex("v1", 120_000L)
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            assertEquals(4, service.requested.size)
            assertEquals(2, store.map["v1"]!!.segments.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun completedIndexAutoAppliesAggregatedTagsWithoutManualConfirm() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val applied = mutableListOf<List<String>>()
            val store = MemoryVideoIndexStore()
            val mgr = manager(
                scope = scope,
                service = FakeVideoFrameService(),
                analyzer = FakeSegmentAnalyzer(),
                store = store,
                applyTags = { id, tags ->
                    applied.add(listOf(id) + tags)
                    1
                }
            )
            mgr.start("v1", 120_000L)
            waitUntil { store.map["v1"]?.status == VideoIndexStatus.COMPLETED && applied.isNotEmpty() }
            // 索引完成时自动把聚合标签写入视频正式标签，无需再调用 applySuggestions
            assertEquals(listOf(listOf("v1", "海边", "日落", "风景")), applied)
            assertEquals(1, applied.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applySuggestionsWritesAggregatedTagsOnlyWhenInvoked() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val applied = mutableListOf<List<String>>()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 120_000L,
                status = VideoIndexStatus.COMPLETED,
                segments = listOf(
                    VideoSegment(0L, "海边", listOf("海边", "日落"), "model-a", VideoSegmentPrompts.PROMPT_VERSION),
                    VideoSegment(60_000L, "海边", listOf("海边", "风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION)
                ),
                videoTagSuggestions = listOf("海边", "日落", "风景"),
                modelVersion = "model-a",
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION
            )
            val mgr = manager(
                scope = scope,
                service = FakeVideoFrameService(),
                analyzer = FakeSegmentAnalyzer(),
                store = store,
                applyTags = { id, tags ->
                    applied.add(listOf(id) + tags)
                    1
                }
            )
            mgr.refreshFromStore()
            waitUntil { mgr.indexes.value["v1"]?.videoTagSuggestions != null }
            val changed = mgr.applySuggestions("v1")
            assertEquals(1, changed)
            assertEquals(listOf(listOf("v1", "海边", "日落", "风景")), applied)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleCompletedIndexIsRebuiltOnUnlockWhenAutoIndexAllowed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 120_000L,
                status = VideoIndexStatus.COMPLETED,
                processedUntilMs = 60_000L,
                segments = listOf(
                    VideoSegment(0L, "半句、", listOf("风景"), "model-a", 1),
                    VideoSegment(60_000L, "半句、", listOf("风景"), "model-a", 1)
                ),
                modelVersion = "model-a",
                promptVersion = 1
            )
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.onUnlocked()
            waitUntil {
                val idx = store.map["v1"]
                idx != null && idx.status == VideoIndexStatus.COMPLETED &&
                    idx.segments.all { it.promptVersion == VideoSegmentPrompts.PROMPT_VERSION }
            }
            assertEquals(listOf(0L, 60_000L), service.requested)
            assertEquals(VideoSegmentPrompts.PROMPT_VERSION, store.map["v1"]!!.promptVersion)
            assertTrue(store.map["v1"]!!.segments.none { it.desc == "半句、" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleCompletedIndexIsKeptWhenAutoIndexDisabledForManualReindex() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 120_000L,
                status = VideoIndexStatus.COMPLETED,
                processedUntilMs = 60_000L,
                segments = listOf(VideoSegment(0L, "旧帧", listOf("风景"), "model-a", 1)),
                modelVersion = "model-a",
                promptVersion = 1
            )
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store, enabled = false)
            mgr.onUnlocked()
            delay(100)
            assertTrue(service.requested.isEmpty())
            assertEquals(1, store.map["v1"]!!.promptVersion)

            // 手动重新分析后才按新规则重建
            mgr.reindex("v1", 120_000L)
            waitUntil { store.map["v1"]?.promptVersion == VideoSegmentPrompts.PROMPT_VERSION && store.map["v1"]?.status == VideoIndexStatus.COMPLETED }
            assertEquals(listOf(0L, 60_000L), service.requested)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun quickLockUnlockDoesNotLetStaleCleanupHideCompletedIndex() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 120_000L,
                status = VideoIndexStatus.COMPLETED,
                processedUntilMs = 60_000L,
                segments = listOf(
                    VideoSegment(0L, "海边", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION),
                    VideoSegment(60_000L, "海边", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION)
                ),
                modelVersion = "model-a",
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION
            )
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.onUnlocked()
            waitUntil { mgr.indexes.value["v1"]?.status == VideoIndexStatus.COMPLETED }

            // 锁定后立刻重新解锁（旧锁定会话的异步收尾仍在进行）
            mgr.onLocked()
            assertTrue(mgr.indexes.value.isEmpty())
            mgr.onUnlocked()
            waitUntil { mgr.indexes.value["v1"]?.status == VideoIndexStatus.COMPLETED }
            delay(120)

            // 旧会话的清理协程不得把新会话的内存索引清空，也不得把已完成索引改回暂停
            assertEquals(VideoIndexStatus.COMPLETED, mgr.indexes.value["v1"]?.status)
            assertEquals(VideoIndexStatus.COMPLETED, store.map["v1"]?.status)
            assertTrue(service.requested.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun completedIndexSurvivesLockUnlockCycleAndIsNotReindexed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = FakeVideoFrameService()
            val store = MemoryVideoIndexStore()
            store.map["v1"] = VideoSegmentIndex(
                videoId = "v1",
                durationMs = 120_000L,
                status = VideoIndexStatus.COMPLETED,
                processedUntilMs = 60_000L,
                segments = listOf(
                    VideoSegment(0L, "海边", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION),
                    VideoSegment(60_000L, "海边", listOf("风景"), "model-a", VideoSegmentPrompts.PROMPT_VERSION)
                ),
                modelVersion = "model-a",
                promptVersion = VideoSegmentPrompts.PROMPT_VERSION
            )
            val mgr = manager(scope, service, FakeSegmentAnalyzer(), store)
            mgr.onUnlocked()
            waitUntil { mgr.indexes.value["v1"]?.status == VideoIndexStatus.COMPLETED }

            mgr.onLocked()
            delay(80)
            assertEquals(VideoIndexStatus.COMPLETED, store.map["v1"]?.status)

            mgr.onUnlocked()
            waitUntil { mgr.indexes.value["v1"]?.status == VideoIndexStatus.COMPLETED }
            delay(80)
            assertEquals(VideoIndexStatus.COMPLETED, mgr.indexes.value["v1"]?.status)
            assertTrue("已完成索引解锁后不应重新抽帧/重新索引", service.requested.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
