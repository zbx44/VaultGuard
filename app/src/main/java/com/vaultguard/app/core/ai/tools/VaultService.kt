package com.vaultguard.app.core.ai.tools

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
    val aiCaption: String = ""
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
}
