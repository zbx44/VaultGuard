package com.vaultguard.app.core.ai.video

import com.vaultguard.app.core.ai.tools.VideoSegmentSearch
import com.vaultguard.app.core.crypto.AesGcmCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoIndexModelsTest {

    @Test
    fun timelineSeventyTwoMinutesYieldsSeventyTwoFramesEveryMinute() {
        val durationMs = 72L * 60L * 1000L
        val times = VideoIndexTimeline.frameTimes(durationMs)
        assertEquals(72, times.size)
        assertEquals(0L, times.first())
        assertEquals(60_000L, times[1])
        assertEquals(4_260_000L, times.last())
        assertTrue(times.all { it < durationMs })
        assertEquals(72, times.map { it / 60_000L }.distinct().size)
    }

    @Test
    fun timelineShortVideoOnlyTakesZeroSecondFrame() {
        assertEquals(listOf(0L), VideoIndexTimeline.frameTimes(59_999L))
        assertEquals(listOf(0L), VideoIndexTimeline.frameTimes(30_000L))
        assertEquals(listOf(0L), VideoIndexTimeline.frameTimes(0L))
        assertEquals(listOf(0L), VideoIndexTimeline.frameTimes(-1L))
        // 恰好 60 秒整：60 秒不小于时长，不抽
        assertEquals(listOf(0L), VideoIndexTimeline.frameTimes(60_000L))
        assertEquals(listOf(0L, 60_000L), VideoIndexTimeline.frameTimes(60_001L))
        assertEquals(listOf(0L, 60_000L, 120_000L), VideoIndexTimeline.frameTimes(180_000L))
    }

    @Test
    fun parserReadsStrictJson() {
        val result = VideoSegmentParser.parse(
            """{"desc":"海边日落，海浪拍打礁石","tags":["海边","日落","风景"]}"""
        )
        assertNotNull(result)
        assertEquals("海边日落，海浪拍打礁石", result!!.desc)
        assertEquals(listOf("海边", "日落", "风景"), result.tags)
    }

    @Test
    fun parserToleratesMarkdownFenceAndExtraTextAndTruncates() {
        val raw = """
            好的，结果如下：
            ```json
            {"desc":"${"很长的描述".repeat(30)}","tags":["标签一","标签二","标签三","标签四","标签五"]}
            ```
        """.trimIndent()
        val result = VideoSegmentParser.parse(raw)
        assertNotNull(result)
        assertEquals(VideoSegmentParser.MAX_DESC, result!!.desc.length)
        assertTrue(result.desc.endsWith("…"))
        assertFalse(result.desc.endsWith("、"))
        assertEquals(VideoSegmentParser.MAX_TAGS, result.tags.size)
        assertTrue(result.tags.none { it.length > 12 })
    }

    @Test
    fun parserKeepsCompleteLongSentenceInsteadOfCuttingAtThirtyChars() {
        // 复现视频帧描述被 30 字上限截成「…阿莫西林胶囊、。」的问题：44 字完整列举必须原样保留
        val desc = "一张黑色桌子上摆放着四盒药，分别是替戈拉生片、阿莫西林胶囊、头孢克肟胶囊和奥美拉唑肠溶胶囊"
        val result = VideoSegmentParser.parse("""{"desc":"$desc。","tags":["药","桌子"]}""")
        assertNotNull(result)
        assertEquals(desc, result!!.desc)
        assertTrue(result.desc.length > 30)
        assertEquals(listOf("药", "桌子"), result.tags)
    }

    @Test
    fun parserTrimsDanglingSeparatorsAndCutsAtSentenceOrClauseBoundary() {
        // 模型自己漏写结尾、留下悬空顿号/逗号时不把分隔符存成描述的结尾
        val dangling = VideoSegmentParser.parse("""{"desc":"桌上有四盒药，分别是替戈拉生片、阿莫西林胶囊、","tags":[]}""")
        assertNotNull(dangling)
        assertEquals("桌上有四盒药，分别是替戈拉生片、阿莫西林胶囊", dangling!!.desc)

        // 超过上限时在完整分句处截断并加省略号提示，不留下半句列举或悬空顿号
        val first = "一张黑色桌子上摆放着四盒药，分别是替戈拉生片、阿莫西林胶囊、头孢克肟胶囊和奥美拉唑肠溶胶囊。"
        val sentence = first + "另外画面右下角还能看到一杯水、一串钥匙、一本打开的书、一支黑色签字笔和一盏亮着的台灯"
        val capped = VideoSegmentParser.parse("""{"desc":"$sentence","tags":["药"]}""")
        assertNotNull(capped)
        assertTrue(capped!!.desc.startsWith(first))
        assertTrue(capped.desc.endsWith("…"))
        assertTrue(capped.desc.length <= VideoSegmentParser.MAX_DESC)
        assertFalse(capped.desc.endsWith("、…"))
        assertFalse(capped.desc.endsWith("，…"))
        assertEquals(VideoSegmentPrompts.PROMPT_VERSION, 2)
        assertTrue(VideoSegmentPrompts.INSTRUCTION.contains("不超过60字"))
        assertFalse(VideoSegmentPrompts.INSTRUCTION.contains("不超过30字"))
    }

    @Test
    fun parserAcceptsCommaSeparatedTagsAndChineseKeys() {
        val result = VideoSegmentParser.parse("""{"描述":"一只橘猫在沙发上睡觉","标签":"猫，宠物, 室内"}""")
        assertNotNull(result)
        assertEquals("一只橘猫在沙发上睡觉", result!!.desc)
        assertEquals(listOf("猫", "宠物", "室内"), result.tags)
    }

    @Test
    fun parserReturnsNullForInvalidOrEmptyContent() {
        assertNull(VideoSegmentParser.parse(""))
        assertNull(VideoSegmentParser.parse("这不是 JSON"))
        assertNull(VideoSegmentParser.parse("{broken"))
        assertNull(VideoSegmentParser.parse("""{"foo":"bar"}"""))
        assertNull(VideoSegmentParser.parse("""{"desc":"","tags":[]}"""))
        // 模型偶发的特殊 token 被剥离后仍可解析
        assertNotNull(VideoSegmentParser.parse("""<|end|>{"desc":"测试","tags":["测试"]}<|end|>"""))
    }

    @Test
    fun aggregatorCountsTagFrequencyAndFiltersNoise() {
        val segments = listOf(
            VideoSegment(tMs = 0, desc = "a", tags = listOf("风景", "海边", "日落")),
            VideoSegment(tMs = 60_000, desc = "b", tags = listOf("风景", "海边", "人像")),
            VideoSegment(tMs = 120_000, desc = "c", tags = listOf("风景", "山脉", "日落")),
            VideoSegment(tMs = 180_000, desc = "d", tags = listOf("风景", "海边", "偶发"))
        )
        val suggestions = VideoSegmentAggregator.suggestTags(segments)
        assertEquals("风景", suggestions.first())
        assertTrue("海边" in suggestions)
        assertTrue("日落" in suggestions)
        assertFalse("偶发" in suggestions) // 帧数 >= 4 时仅出现 1 次的标签视为噪声
        assertTrue(suggestions.size <= VideoSegmentAggregator.MAX_SUGGESTIONS)
    }

    @Test
    fun aggregatorForFewFramesKeepsSingleOccurrenceTags() {
        val segments = listOf(
            VideoSegment(tMs = 0, desc = "a", tags = listOf("猫", "室内")),
            VideoSegment(tMs = 60_000, desc = "b", tags = listOf("猫"))
        )
        assertEquals(listOf("猫", "室内"), VideoSegmentAggregator.suggestTags(segments))
    }

    @Test
    fun segmentSearchRanksByScoreThenTimeAndRespectsLimit() {
        val segments = listOf(
            VideoSegment(tMs = 120_000, desc = "海边日落", tags = listOf("海边", "日落")),
            VideoSegment(tMs = 0, desc = "城市街道", tags = listOf("城市")),
            VideoSegment(tMs = 60_000, desc = "海边散步", tags = listOf("海边", "散步")),
            VideoSegment(tMs = 180_000, desc = "海边日落全景", tags = listOf("海边", "日落", "风景"))
        )
        val hits = VideoSegmentSearch.match(listOf("海边", "日落"), segments, maxHits = 2)
        assertEquals(2, hits.size)
        // 120s 与 180s 同时包含两个词：按时间先后
        assertEquals(120_000L, hits[0].tMs)
        assertEquals(180_000L, hits[1].tMs)
        assertTrue(hits[0].score >= hits[1].score)

        val all = VideoSegmentSearch.match(listOf("海边"), segments, maxHits = 10)
        assertEquals(3, all.size)
        // 三帧同分，按时间先后排序
        assertEquals(listOf(60_000L, 120_000L, 180_000L), all.map { it.tMs })
        assertTrue(VideoSegmentSearch.match(emptyList(), segments).isEmpty())
    }

    @Test
    fun encryptedIndexCipherRoundTripAndTamperDetection() {
        val vmk = AesGcmCipher.randomBytes(32)
        val index = VideoSegmentIndex(
            videoId = "video-1",
            durationMs = 120_000,
            status = VideoIndexStatus.COMPLETED,
            processedUntilMs = 60_000,
            segments = listOf(
                VideoSegment(
                    tMs = 0,
                    desc = "海边日落",
                    tags = listOf("海边", "日落"),
                    modelVersion = "model-a",
                    promptVersion = 1
                )
            ),
            videoTagSuggestions = listOf("海边"),
            modelVersion = "model-a",
            promptVersion = 1,
            updatedAt = 100L
        )
        val sealed = VideoIndexCipher.seal(vmk, index)
        // 落盘文本是密文：不应出现明文描述、标签或 videoId 之外的敏感内容
        assertFalse(sealed.contains("海边日落"))
        assertFalse(sealed.contains("video-1"))
        val opened = VideoIndexCipher.open(vmk, "video-1", sealed)
        assertEquals(index, opened)

        // 换 key / 换 videoId（AAD 不匹配）/ 篡改密文均失败
        assertNull(VideoIndexCipher.open(AesGcmCipher.randomBytes(32), "video-1", sealed))
        assertNull(VideoIndexCipher.open(vmk, "video-2", sealed))
        assertNull(VideoIndexCipher.open(vmk, "video-1", sealed.replace("\"ciphertext\":\"", "\"ciphertext\":\"A")))
    }
}
