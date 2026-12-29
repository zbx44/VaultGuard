package com.vaultguard.app.core.uc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UcBatchTest {

    @Test
    fun progressTextShowsBatchPositionAndDetail() {
        assertEquals("正在导入：video.mp4", UcBatchText.progress(0, 1, "video.mp4"))
        assertEquals(
            "正在导入：video.mp4 · 已处理 3 MiB",
            UcBatchText.progress(0, 1, "video.mp4", "已处理 3 MiB")
        )
        assertEquals("正在导入 2/3：b.m3u8", UcBatchText.progress(1, 3, "b.m3u8"))
        assertEquals(
            "正在导入 2/3：b.m3u8 · 合并分片并加密…",
            UcBatchText.progress(1, 3, "b.m3u8", "合并分片并加密…")
        )
    }

    @Test
    fun errorSummaryIsNullWithoutFailures() {
        val result = UcImportBatchResult(
            total = 2,
            successIds = listOf("id-1", "id-2"),
            succeededIndexes = setOf(0, 1),
            failures = emptyList(),
            cancelled = false
        )
        assertNull(UcBatchText.errorSummary(result))
        assertTrue(result.allSucceeded)
    }

    @Test
    fun errorSummaryForAllFailedListsEveryReason() {
        val result = UcImportBatchResult(
            total = 2,
            successIds = emptyList(),
            succeededIndexes = emptySet(),
            failures = listOf(
                UcImportFailure(0, "a.uc", "无法识别"),
                UcImportFailure(1, "b.m3u8", "找不到分片文件")
            ),
            cancelled = false
        )
        val summary = UcBatchText.errorSummary(result)
        assertTrue(summary!!.startsWith("以下 2 个视频未能导入："))
        assertTrue(summary.contains("· a.uc：无法识别"))
        assertTrue(summary.contains("· b.m3u8：找不到分片文件"))
        assertFalse(result.allSucceeded)
    }

    @Test
    fun errorSummaryForPartialSuccessMentionsKeptFailures() {
        val result = UcImportBatchResult(
            total = 3,
            successIds = listOf("id-1"),
            succeededIndexes = setOf(0),
            failures = listOf(UcImportFailure(2, "c.mp4", "存储空间不足")),
            cancelled = false
        )
        val summary = UcBatchText.errorSummary(result)
        assertTrue(summary!!.startsWith("已成功导入 1 个，1 个失败"))
        assertTrue(summary.contains("失败项已保留在待导入清单"))
        assertTrue(summary.contains("· c.mp4：存储空间不足"))
        assertFalse(result.allSucceeded)
    }

    @Test
    fun cancelResultIsNeverAllSucceededAndKeepsCompletedCount() {
        val result = UcImportBatchResult(
            total = 3,
            successIds = listOf("id-1"),
            succeededIndexes = setOf(0),
            failures = emptyList(),
            cancelled = true
        )
        assertFalse(result.allSucceeded)
        assertEquals("已取消导入：已完成 1 个，当前视频未保留", UcBatchText.cancelToast(result.successIds.size))
        assertEquals("已取消导入，未留下任何文件", UcBatchText.cancelToast(0))
    }

    @Test
    fun completeToastDistinguishesSingleAndBatch() {
        assertEquals("已导入 UC 视频：a.mp4（已加密存储）", UcBatchText.completeToast(1, "a.mp4"))
        assertEquals("已导入 3 个 UC 视频（已加密存储）", UcBatchText.completeToast(3, "a.mp4"))
    }
}
