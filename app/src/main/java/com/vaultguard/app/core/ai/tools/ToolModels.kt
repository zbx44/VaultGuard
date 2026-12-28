package com.vaultguard.app.core.ai.tools

/** 工具领域；NOTE / FILE / RAG 为后续扩展预留，本轮不实现 */
enum class ToolDomain { ACCOUNT, MEDIA, NOTE, FILE, RAG }

/** 两阶段路由：PLAN 阶段可被 ActionPlanner 暴露给模型；EXECUTE 阶段只由结果卡/确认卡/人工入口触发 */
enum class ToolStage { PLAN, EXECUTE }

enum class ArgType { STRING, INT, STRING_LIST }

/** 一次工具执行的内部结果（由 ToolSpec.execute 返回） */
data class ToolExecution(
    val modelView: String,
    val card: ResultCardData? = null,
    val text: String,
    /** 新建对象（如 create_account）的 ID；仅内存中回传给 UI，用于附加图片备注等后续操作 */
    val createdId: String? = null
)

/** 工具返回给 UI 的结果卡片数据（uiView） */
sealed interface ResultCardData {
    data class Accounts(val accounts: List<AccountCard>) : ResultCardData
    data class Media(val items: List<MediaSummary>, val query: MediaQuery) : ResultCardData
    data class WriteDone(val summary: String, val affectedIds: List<String>, val changed: Int) : ResultCardData
}

/** 待确认的写操作（确认卡数据）；confirm 后一次性消费 */
data class PendingAction(
    val confirmationId: String,
    val tool: String,
    val args: com.vaultguard.app.core.ai.action.ActionArgs,
    val summary: String,
    val affectedIds: List<String>,
    val affectedLabels: List<String>,
    val reversible: Boolean,
    val createdAt: Long,
    val expiresAt: Long,
    val actor: AuditActor = AuditActor.AI
)

/**
 * 工具元数据。新增工具：在 [ToolRegistry] 中定义 ToolSpec（名称、领域、关键词、参数 schema、只读/需确认、
 * 执行函数）并注册即可；ActionPlanParser 的规划白名单仅开放给模型可理解的少量工具。
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val domain: ToolDomain,
    val keywords: List<String>,
    val argSchema: Map<String, ArgType>,
    val readOnly: Boolean,
    val needConfirm: Boolean,
    val reversible: Boolean = false,
    /** 是否在规划阶段暴露给模型；第二轮工具（如删除/加相册）只由结果卡触发 */
    val plannerVisible: Boolean = true,
    val stage: ToolStage = ToolStage.PLAN,
    val execute: suspend (com.vaultguard.app.core.ai.action.ActionArgs, VaultService) -> ToolExecution
)

/** 参数校验结果：Ok 携带规范化后的参数 */
sealed interface ToolValidation {
    data class Ok(val args: com.vaultguard.app.core.ai.action.ActionArgs) : ToolValidation
    data class Invalid(val message: String) : ToolValidation
}

/** 工具调用统一输出：只读返回 modelView+uiView；写操作返回 pending（确认卡）或执行结果 */
data class ToolOutput(
    val ok: Boolean,
    val tool: String,
    val modelView: String = "",
    val uiView: ResultCardData? = null,
    val pending: PendingAction? = null,
    val text: String = "",
    val error: String? = null,
    val createdId: String? = null
)
