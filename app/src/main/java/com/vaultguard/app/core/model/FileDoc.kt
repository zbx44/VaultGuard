package com.vaultguard.app.core.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * 加密文件（v1.12 文件域）：
 * - 文件内容用分块密文存放在 vault/files/<id>.enc（复用 SYV1 分块格式，AAD 以 "file:" 命名空间隔离）；
 * - 文件名、虚拟文件夹、类型与大小只保存在加密清单 vault/files/files-index.enc.json 中；
 * - 磁盘上只能看到随机 ID 与密文，看不到文件名、类型与目录结构。
 */
@Serializable
data class FileEntry(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** 虚拟文件夹路径（"" 表示根目录；多级用 "/" 分隔，如 "工作/合同"） */
    val folder: String = "",
    val mime: String = "application/octet-stream",
    /** 明文大小（字节） */
    val size: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** 非 0 表示已移入回收站（可恢复）；不参与列表、搜索与 AI 检索 */
    val deletedAt: Long = 0L
) {
    val isTrashed: Boolean get() = deletedAt > 0L

    fun toMeta(): FileMeta = FileMeta(
        id = id,
        name = name,
        folder = folder,
        mime = mime,
        size = size,
        addedAt = addedAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt
    )
}

/** 文件元数据（存于加密清单 vault/files/files-index.enc.json；供列表、回收站、搜索与确认卡展示） */
@Serializable
data class FileMeta(
    val id: String,
    val name: String,
    val folder: String = "",
    val mime: String = "application/octet-stream",
    val size: Long = 0L,
    val addedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deletedAt: Long = 0L,
    /** 本地 AI 生成的摘要（v1.16；仅可读文件，空串表示尚未生成） */
    val aiSummary: String = "",
    /** 本地 AI 自动标签（v1.16；与用户标签不同，文件域目前没有手写标签） */
    val aiTags: List<String> = emptyList(),
    /** 摘要生成时间（毫秒）；0 表示尚未生成 */
    val aiSummaryAt: Long = 0L,
    /** 生成摘要的本地模型标识（仅作数据来源记录） */
    val aiModel: String = ""
) {
    val isTrashed: Boolean get() = deletedAt > 0L
}

/** 文件元数据清单（整体加密；文件名唯一来源，随备份 ZIP 一起导出） */
@Serializable
data class FileIndex(val files: List<FileMeta> = emptyList())

/**
 * 文件全文倒排索引（vault/index/files-fulltext.enc.json，可随时由清单重建）：
 * postings 为 词元 → 文件 ID 列表；tokensByFile 记录每个文件的词元，用于增量更新 / 删除。
 */
@Serializable
data class FileFulltextIndex(
    val version: Int = FILE_FULLTEXT_VERSION,
    val updatedAt: Long = 0L,
    val postings: Map<String, List<String>> = emptyMap(),
    val tokensByFile: Map<String, List<String>> = emptyMap()
) {
    companion object {
        const val FILE_FULLTEXT_VERSION = 1
    }
}
