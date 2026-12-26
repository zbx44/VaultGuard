package com.vaultguard.app.core.model

import kotlinx.serialization.Serializable

/** 图片元数据；整个索引本身也用 VMK 加密后写入保险箱文件，磁盘上不可见 */
@Serializable
data class MediaEntry(
    val id: String,
    val name: String,
    val mime: String,
    val size: Int,
    val addedAt: Long = System.currentTimeMillis()
)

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
