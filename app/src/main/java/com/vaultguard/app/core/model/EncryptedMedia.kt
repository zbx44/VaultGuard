package com.vaultguard.app.core.model

import kotlinx.serialization.Serializable

/** 媒体类型常量：旧版本写入的条目没有 kind 字段，默认按图片处理 */
object MediaKind {
    const val IMAGE = "image"
    const val VIDEO = "video"
}

/** 媒体来源常量（仅存于加密索引；旧条目为空串，UI 按文件名推断） */
object MediaSource {
    const val LOCAL = "local"
    const val QUARK = "quark"
    const val UC = "uc"
    const val ALBUM = "album"

    fun label(source: String, name: String = ""): String = when (source) {
        UC -> "UC"
        QUARK -> "夸克"
        LOCAL -> "本机"
        ALBUM -> "相册"
        else -> if (name.contains("quark", ignoreCase = true) || name.contains("夸克")) "夸克" else "本机"
    }
}

/** 图片 / 视频元数据；整个索引本身也用 VMK 加密后写入保险箱文件，磁盘上不可见 */
@Serializable
data class MediaEntry(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val kind: String = MediaKind.IMAGE,
    /** 视频时长（毫秒），图片为 0 */
    val durationMs: Long = 0L,
    /** 视频尺寸，图片为 0 */
    val width: Int = 0,
    val height: Int = 0,
    /** 非空表示是某条目的图片备注（值为条目 ID）；为空且非视频则属于加密相册 */
    val ownerItemId: String? = null,
    /** 明文 SHA-256（完全相同查重），仅存于加密索引内 */
    val sha256: String = "",
    /** 64 位感知哈希 dHash（近似重复初筛），仅图片 */
    val perceptualHash: String = "",
    /** 本地模型生成的分析结果（全部随索引加密） */
    val aiCaption: String = "",
    val aiTags: List<String> = emptyList(),
    val aiCategory: String = "",
    val aiAnalyzedAt: Long = 0L,
    val aiModel: String = "",
    /** 用户/AI 标签（随索引加密；可用于 search_media 过滤与 update_tags 写入） */
    val tags: List<String> = emptyList(),
    /** 来源：MediaSource 常量；旧条目为空串 */
    val source: String = "",
    /** 所属相册名（空表示未加入相册） */
    val album: String = "",
    /** 非 0 表示已移入回收站（可恢复）；相册/视频列表与搜索均不包含 */
    val deletedAt: Long = 0L
) {
    val isVideo: Boolean get() = kind == MediaKind.VIDEO
    val isNoteImage: Boolean get() = ownerItemId != null
    val isTrashed: Boolean get() = deletedAt > 0L
}

@Serializable
data class MediaIndex(
    val entries: List<MediaEntry> = emptyList()
)

/** 仅存在于加密导出包中的图片密文附件（内容本身已是 AES-GCM 密文） */
@Serializable
data class SealedMediaArchive(
    val id: String,
    val payload: String
)
