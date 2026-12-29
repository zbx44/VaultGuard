package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.video.VideoSegment

/** 视频检索命中的片段（UI 用来展示时间点并支持点击 seek 播放） */
data class MediaSegmentHit(
    val tMs: Long,
    val desc: String,
    val tags: List<String> = emptyList(),
    val score: Int = 0
)

/** 片段匹配（纯逻辑）：按 desc/标签命中查询词打分，分数高在前、同分按时间先后 */
object VideoSegmentSearch {
    const val DEFAULT_MAX_HITS = 5

    fun match(
        tokens: List<String>,
        segments: List<VideoSegment>,
        maxHits: Int = DEFAULT_MAX_HITS
    ): List<MediaSegmentHit> {
        val query = tokens.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (query.isEmpty() || segments.isEmpty() || maxHits <= 0) return emptyList()
        return segments.mapNotNull { segment ->
            val desc = segment.desc.lowercase()
            val tags = segment.tags.map { it.lowercase() }
            var score = 0
            for (token in query) {
                if (desc.contains(token)) score += 2
                if (tags.any { it.contains(token) || token.contains(it) }) score += 1
            }
            if (score <= 0) null else MediaSegmentHit(
                tMs = segment.tMs,
                desc = segment.desc,
                tags = segment.tags,
                score = score
            )
        }
            .sortedWith(compareByDescending<MediaSegmentHit> { it.score }.thenBy { it.tMs })
            .take(maxHits)
    }
}
