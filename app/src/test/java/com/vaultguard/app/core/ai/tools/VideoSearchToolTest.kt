package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.video.VideoIndexStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSearchToolTest {

    private fun executor(service: FakeVaultService): ToolExecutor =
        ToolExecutor(
            registry = ToolRegistry.createDefault(),
            service = service,
            audit = InMemoryAuditLog(),
            clock = { 1_000L },
            newId = { "confirm-1" }
        )

    @Test
    fun searchMediaReturnsMatchedSegmentTimesAndIncompleteIndexHint() = runTest {
        val service = FakeVaultService().apply {
            media.add(
                MediaSummary(
                    id = "video-1",
                    name = "旅行记录.mp4",
                    isVideo = true,
                    durationMs = 300_000L,
                    tags = listOf("旅行"),
                    matchedSegments = listOf(
                        MediaSegmentHit(
                            tMs = 120_000L,
                            desc = "海边日落，海面波光粼粼",
                            tags = listOf("海边", "日落"),
                            score = 3
                        )
                    ),
                    videoIndexStatus = VideoIndexStatus.RUNNING,
                    videoIndexProcessed = 2,
                    videoIndexTotal = 5
                )
            )
            indexHint = "索引中，可先播放或稍后搜索"
        }
        val out = executor(service).invoke(
            "search_media",
            ActionArgs(mediaType = "video", query = "海边"),
            AuditActor.AI
        )
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Media
        assertEquals(1, card.items.size)
        assertEquals(120_000L, card.items.first().matchedSegments.first().tMs)
        assertTrue(out.text.contains("索引中，可先播放或稍后搜索"))
        assertTrue(out.modelView.contains("matchedSegments"))
        assertTrue(out.modelView.contains("\"timeSec\":120"))
        assertTrue(out.modelView.contains("海边日落"))
        assertEquals("video", service.mediaQueries.last().mediaType)
        assertEquals("海边", service.mediaQueries.last().query)
    }

    @Test
    fun completedIndexHasNoIncompleteHint() = runTest {
        val service = FakeVaultService().apply {
            media.add(
                MediaSummary(
                    id = "video-2",
                    name = "猫.mp4",
                    isVideo = true,
                    matchedSegments = listOf(MediaSegmentHit(60_000L, "一只橘猫", listOf("猫"), 2)),
                    videoIndexStatus = VideoIndexStatus.COMPLETED,
                    videoIndexProcessed = 3,
                    videoIndexTotal = 3
                )
            )
            indexHint = ""
        }
        val out = executor(service).invoke(
            "search_media",
            ActionArgs(mediaType = "video", query = "猫"),
            AuditActor.AI
        )
        assertTrue(out.ok)
        assertFalse(out.text.contains("索引中"))
        assertTrue(out.modelView.contains("\"indexStatus\":\"COMPLETED\""))
        assertTrue(out.modelView.contains("\"tMs\":60000"))
    }

    @Test
    fun videoIndexHintIsReadOnlyAndSafeWhenSearchEmpty() = runTest {
        val service = FakeVaultService().apply { indexHint = "索引中，可先播放或稍后搜索" }
        val out = executor(service).invoke(
            "search_media",
            ActionArgs(mediaType = "video", query = "海边"),
            AuditActor.AI
        )
        assertTrue(out.ok)
        val card = out.uiView as ResultCardData.Media
        assertTrue(card.items.isEmpty())
        // 空结果不追加索引提示，避免误导为已有匹配
        assertFalse(out.text.contains("索引中"))
    }
}
