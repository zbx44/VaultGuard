package com.vaultguard.app.core.model

import kotlinx.serialization.Serializable

/** 媒体类型常量：旧版本写入的条目没有 kind 字段，默认按图片处理 */
object MediaKind {
    const val IMAGE = "image"
    const val VIDEO = "video"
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
    val ownerItemId: String? = null
) {
    val isVideo: Boolean get() = kind == MediaKind.VIDEO
    val isNoteImage: Boolean get() = ownerItemId != null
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
