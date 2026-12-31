package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.rag.KnowledgeDoc
import com.vaultguard.app.core.rag.KnowledgeKind

/** 账户检索条件（由 ToolRegistry 校验后传入，不含任何敏感字段） */
data class AccountQuery(
    val query: String? = null,
    val tag: String? = null,
    val limit: Int = 20
)

/** 账号摘要（给 AI 的模型视图，不含密码/卡号/证件号等敏感值） */
data class AccountSummary(
    val id: String,
    val typeLabel: String,
    val title: String,
    val subtitle: String,
    val tags: List<String> = emptyList()
)

/** 账号卡字段（给 UI 的完整视图；secret 仅作展示提示，值本身不脱敏） */
data class AccountField(
    val label: String,
    val value: String,
    val secret: Boolean = false
)

/** 账号卡 UI 视图：由 UI 直接完整展示，密码不出现在聊天文本或 modelView 中 */
data class AccountCard(
    val id: String,
    val typeLabel: String,
    val title: String,
    val subtitle: String,
    val fields: List<AccountField>,
    val note: String = "",
    val tags: List<String> = emptyList()
)

/** 媒体检索条件；timeRange 取 today / last_week / last_month / last_year / all */
data class MediaQuery(
    val mediaType: String = "any",
    val query: String? = null,
    val timeRange: String? = null,
    val albumId: String? = null,
    val tags: List<String> = emptyList(),
    val limit: Int = 20
)

/** 媒体摘要（不含文件路径/密文位置等存储细节） */
data class MediaSummary(
    val id: String,
    val name: String,
    val isVideo: Boolean,
    val size: Long = 0L,
    val addedAt: Long = 0L,
    val durationMs: Long = 0L,
    val source: String = "",
    val tags: List<String> = emptyList(),
    val album: String = "",
    val aiCaption: String = "",
    /** 视频检索命中的片段时间点（按匹配度降序、同分按时间升序）；非视频或未命中为空 */
    val matchedSegments: List<MediaSegmentHit> = emptyList(),
    /** 视频 AI 索引进度（仅视频）；null 表示尚未建立索引 */
    val videoIndexStatus: com.vaultguard.app.core.ai.video.VideoIndexStatus? = null,
    val videoIndexProcessed: Int = 0,
    val videoIndexTotal: Int = 0
)

/**
 * 安全取帧结果：由 VaultService.getVideoFrame 在内存中解密 SYV1 密文并解码目标时间点画面，
 * 长边不超过 maxEdge，JPEG 字节只存在于内存；不产生任何明文临时文件。
 */
class VideoFrame(
    val videoId: String,
    val tMs: Long,
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int
)

/** 批量写操作结果：changed 为实际受影响数量，missingIds 为找不到或不允许操作的 ID */
data class MediaUpdate(
    val changed: Int,
    val missingIds: List<String> = emptyList()
)

/** 从图片识别结果新增条目的请求（只在内存中传递，敏感值由仓储加密落盘） */
data class NewAccountRequest(
    val type: com.vaultguard.app.core.model.ItemType,
    val title: String,
    val username: String = "",
    val password: String = "",
    val url: String = "",
    val bankName: String = "",
    val branchName: String = "",
    val cardNumber: String = "",
    val cardHolder: String = "",
    val realName: String = "",
    val idNumber: String = "",
    val note: String = ""
)

// ---------------- 笔记域（v1.11） ----------------

/** 笔记检索条件；query / tag 为空表示不过滤 */
data class NoteQuery(
    val query: String? = null,
    val tag: String? = null,
    val limit: Int = 10
)

/** 笔记摘要（给 AI 模型视图与结果卡片；只含命中片段，不暴露完整正文） */
data class NoteSummary(
    val id: String,
    val title: String,
    val snippet: String = "",
    val tags: List<String> = emptyList(),
    val updatedAt: Long = 0L,
    val charCount: Int = 0,
    /** 本地 AI 摘要（v1.16；空串表示尚未生成） */
    val aiSummary: String = "",
    /** 本地 AI 自动标签（v1.16） */
    val aiTags: List<String> = emptyList()
)

/** 笔记详情（UI 与修改前查询使用；不含任何存储路径） */
data class NoteCard(
    val id: String,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

/** 新建笔记请求（标题为空时由正文首行推导） */
data class NewNoteRequest(
    val title: String = "",
    val content: String = "",
    val tags: List<String> = emptyList()
)

/** 修改笔记请求；为 null 的字段保持不变 */
data class NotePatch(
    val id: String,
    val title: String? = null,
    val content: String? = null,
    val tags: List<String>? = null
)

/** 笔记批量写操作结果：changed 为实际受影响数量，missingIds 为找不到或不允许操作的 ID */
data class NoteUpdate(
    val changed: Int,
    val missingIds: List<String> = emptyList()
)

// ---------------- 文件域（v1.12） ----------------

/** 文件检索条件；query / folder 为空表示不过滤；folder 非空时只查该文件夹（含子文件夹） */
data class FileQuery(
    val query: String? = null,
    val folder: String? = null,
    val limit: Int = 20
)

/** 文件摘要（给 AI 模型视图与结果卡片；不含任何本机路径 / 密文信息） */
data class FileSummary(
    val id: String,
    val name: String,
    /** 虚拟文件夹路径（"" 表示根目录） */
    val folder: String = "",
    val mime: String = "",
    val size: Long = 0L,
    val updatedAt: Long = 0L,
    /** 本地 AI 自动标签（v1.16；非空表示已生成过摘要与标签） */
    val tags: List<String> = emptyList(),
    /** 本地 AI 摘要（v1.16；空串表示尚未生成） */
    val aiSummary: String = ""
)

/** 文件详情（确认卡目标解析 / 改名 / 移动回执使用） */
data class FileCard(
    val id: String,
    val name: String,
    val folder: String = "",
    val mime: String = "",
    val size: Long = 0L,
    val addedAt: Long = 0L,
    val updatedAt: Long = 0L
)

/** 文件批量写操作结果：changed 为实际受影响数量，missingIds 为找不到或不允许操作的 ID */
data class FileUpdate(
    val changed: Int,
    val missingIds: List<String> = emptyList()
)

/**
 * 可读取文件的正文（v1.17 聊天文件问答使用；只在内存中传递，不接触路径/密钥）：
 * readable 为 false 时 message 说明不可读的原因（如 PDF/旧版 Office/压缩包/文件过大/无文本）。
 */
data class FileText(
    val id: String,
    val name: String,
    val text: String = "",
    val readable: Boolean = false,
    val message: String = ""
)

// ---------------- 本地 RAG（v1.13） ----------------

/** RAG 回答的来源（给 UI 来源卡片；只含标题与命中片段，不含任何敏感字段） */
data class RagSource(
    val kind: KnowledgeKind,
    val refId: String,
    val title: String,
    val snippet: String = "",
    /** 文件所在虚拟文件夹（其他类型为空串） */
    val folder: String = "",
    val updatedAt: Long = 0L
)

/**
 * 领域门面：UI 与 AI 工具共用，AI 工具只能通过本接口读写保险箱，
 * 不接触文件路径、密钥、加密参数。
 */
interface VaultService {
    suspend fun searchAccounts(query: AccountQuery): List<AccountSummary>
    suspend fun accountCards(ids: List<String>): List<AccountCard>
    suspend fun searchMedia(query: MediaQuery): List<MediaSummary>
    suspend fun mediaByIds(ids: List<String>): List<MediaSummary>
    suspend fun updateTags(ids: List<String>, add: List<String>, remove: List<String>): MediaUpdate
    suspend fun trashMedia(ids: List<String>): MediaUpdate
    suspend fun addToAlbum(ids: List<String>, album: String): MediaUpdate
    /** 新增一条个人信息条目（写操作，必须先经确认卡确认），返回新建条目对应的 UI 账号卡 */
    suspend fun createAccount(request: NewAccountRequest): AccountCard

    /**
     * 安全取帧：按 videoId + tMs 从 SYV1 密文按需解密并解码目标帧，返回内存 JPEG（长边 ≤ maxEdge）。
     * AI 与索引器只能通过本接口取帧，不接触文件路径、密钥或加密参数；失败返回 null（不抛异常）。
     * 默认实现返回 null，便于测试用 fake 只覆盖所需方法。
     */
    suspend fun getVideoFrame(videoId: String, tMs: Long, maxEdge: Int = 768): VideoFrame? = null

    /**
     * 视频检索的索引提示（例如「索引中，可先播放或稍后搜索」）；没有需要提示的情况返回空串。
     * 默认实现返回空串。
     */
    suspend fun videoIndexHint(): String = ""

    // ---------------- 笔记域（v1.11；默认实现便于测试用 fake 只覆盖所需方法） ----------------

    /** 笔记检索（只读；返回命中片段与来源笔记 ID） */
    suspend fun searchNotes(query: NoteQuery): List<NoteSummary> = emptyList()

    /** 按 ID 取笔记详情（确认卡目标解析 / 修改前查询） */
    suspend fun noteCards(ids: List<String>): List<NoteCard> = emptyList()

    /** 新建笔记（写操作，必须先经确认卡确认） */
    suspend fun createNote(request: NewNoteRequest): NoteCard = error("当前版本不支持笔记")

    /** 修改笔记（写操作，必须先经确认卡确认）；找不到或已移入回收站返回 null */
    suspend fun updateNote(patch: NotePatch): NoteCard? = null

    /** 把笔记移入回收站（写操作，必须先经确认卡确认，可恢复） */
    suspend fun trashNotes(ids: List<String>): NoteUpdate = NoteUpdate(changed = 0, missingIds = ids)

    // ---------------- 文件域（v1.12；默认实现便于测试用 fake 只覆盖所需方法） ----------------

    /** 文件检索（只读；按文件名 / 文件夹 / 类型检索） */
    suspend fun searchFiles(query: FileQuery): List<FileSummary> = emptyList()

    /** 按 ID 取文件详情（确认卡目标解析 / 改名 / 移动前查询） */
    suspend fun fileCards(ids: List<String>): List<FileCard> = emptyList()

    /** 给文件改名（写操作，必须先经确认卡确认）；找不到或已移入回收站返回 null */
    suspend fun renameFile(id: String, name: String): FileCard? = null

    /** 把文件移动到指定虚拟文件夹（写操作，必须先经确认卡确认；folder 为空表示根目录）；找不到返回 null */
    suspend fun moveFile(id: String, folder: String): FileCard? = null

    /** 把文件移入回收站（写操作，必须先经确认卡确认，可恢复） */
    suspend fun trashFiles(ids: List<String>): FileUpdate = FileUpdate(changed = 0, missingIds = ids)

    // ---------------- 本地 RAG（v1.13；默认实现便于测试用 fake 只覆盖所需方法） ----------------

    /**
     * 本地 RAG 语料（只读）：由仓储从有效笔记、文件清单与可读文件正文（txt / md / html / docx / xlsx / pptx）、
     * 账号条目的非敏感字段、媒体 AI 描述与视频片段文本组装；
     * 密码 / 完整卡号 / 证件号 / OTP 密钥等敏感字段绝不进入语料。
     */
    suspend fun knowledgeDocs(): List<KnowledgeDoc> = emptyList()

    // ---------------- 聊天附件问答（v1.17；默认实现便于测试用 fake 只覆盖所需方法） ----------------

    /**
     * 读取加密文件的可提取正文（txt / md / html / docx / xlsx / pptx）；文件不存在或已移入回收站返回 null，
     * 不可提取文字时返回 readable=false 与原因。只在内存中返回，不产生明文临时文件。
     */
    suspend fun fileText(id: String): FileText? = null

    /**
     * 读取加密相册图片的解密字节（聊天里从加密相册选图问答使用）；非图片、回收站或不存在返回 null。
     * 字节只存在于内存，调用方用完负责清零。
     */
    suspend fun mediaImageBytes(id: String): ByteArray? = null
}
