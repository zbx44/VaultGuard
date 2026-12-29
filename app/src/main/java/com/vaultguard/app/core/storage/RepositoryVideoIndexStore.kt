package com.vaultguard.app.core.storage

import com.vaultguard.app.core.ai.video.VideoIndexStore
import com.vaultguard.app.core.ai.video.VideoSegmentIndex

/**
 * 用 VaultRepository 的加密缓存文件（vault/index/video_segments/<videoId>.enc.json）
 * 实现视频索引存储；索引器不接触文件路径、密钥或加密参数。
 */
class RepositoryVideoIndexStore(private val repository: VaultRepository) : VideoIndexStore {
    override suspend fun load(videoId: String): VideoSegmentIndex? =
        repository.readVideoSegmentIndex(videoId)

    override suspend fun save(index: VideoSegmentIndex) =
        repository.saveVideoSegmentIndex(index)

    override suspend fun delete(videoId: String) =
        repository.deleteVideoSegmentIndex(videoId)

    override suspend fun list(): List<VideoSegmentIndex> =
        repository.listVideoIndexes()
}
