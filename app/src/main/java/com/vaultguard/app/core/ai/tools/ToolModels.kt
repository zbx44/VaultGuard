package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs

/** 工具领域（两阶段路由按域选工具；域标签用于域内提示词的文案） */
enum class ToolDomain(val label: String) {
    ACCOUNT("账号"),
    MEDIA("照片/视频"),
    NOTE("笔记"),
    FILE("文件"),
    RAG("资料问答")
}

/**
 * 写操作风险等级（v1.14.0）：只有 [LOW] 且用户在设置中打开「低风险免确认」时，
 * 才能跳过确认卡直接执行并审计 `auto_approve`；删除、创建等一律保持强制确认。
 */
enum class ToolRisk(val label: String) {
    LOW("低风险"),
    MEDIUM("中风险"),
    HIGH("高风险")
}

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
    /** 笔记检索结果卡片（点笔记可跳转详情） */
    data class Notes(val notes: List<NoteSummary>, val query: NoteQuery) : ResultCardData
    /** 文件检索结果卡片（点文件可跳转到所在文件夹） */
    data class Files(val files: List<FileSummary>, val query: FileQuery) : ResultCardData
    /** 本地 RAG 回答卡片（回答文本 + 来源列表；点来源可跳转到对应笔记 / 文件 / 条目） */
    data class Rag(val answer: String, val sources: List<RagSource>) : ResultCardData
}

/** 待确认的写操作（确认卡数据）；confirm 后一次性消费 */
data class PendingAction(
    val confirmationId: String,
    val tool: String,
    val args: ActionArgs,
    val summary: String,
    val affectedIds: List<String>,
    val affectedLabels: List<String>,
    val reversible: Boolean,
    val createdAt: Long,
    val expiresAt: Long,
    val actor: AuditActor = AuditActor.AI
)

/** 写操作确认卡上展示的目标对象（id 参与审计的对象 ID，label 用于确认卡文案） */
data class ToolTarget(val id: String, val label: String)

/**
 * 工具元数据（spec 驱动工具链的核心）：
 * 新增工具：定义 ToolSpec 并注册进 [ToolRegistry] 即可 —— 参数白名单、取值约束、必填/业务校验、
 * 提示词说明行、确认卡目标与摘要、审计排除项全部从这里派生，解析器/执行器/规划器不再写死工具名。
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
    /**
     * 写操作风险等级：默认写操作按 [ToolRisk.HIGH] 处理（保守，不可免确认）；
     * 只读工具不涉及确认，默认 [ToolRisk.LOW]。仅可逆的低风险写操作（打标签/加相册/文件改名）显式标 LOW。
     */
    val risk: ToolRisk = if (readOnly) ToolRisk.LOW else ToolRisk.HIGH,
    /** 是否在规划阶段暴露给模型；第二轮工具（如删除/加相册）只由结果卡触发 */
    val plannerVisible: Boolean = true,
    val stage: ToolStage = ToolStage.PLAN,
    /** 提示词中的工具说明行；为空时按名称、参数与 description 自动生成 */
    val guide: String? = null,
    /** 字符串参数最大长度（默认 60） */
    val argMaxLengths: Map<String, Int> = emptyMap(),
    /** 枚举型字符串参数的可选值（比较前转小写） */
    val argChoices: Map<String, Set<String>> = emptyMap(),
    /** 整数参数范围（默认 1..50） */
    val argIntRanges: Map<String, IntRange> = emptyMap(),
    /** 列表参数单元素最大长度（默认 64）与最大项数（默认 50） */
    val argListItemMax: Map<String, Int> = emptyMap(),
    val argListMaxSize: Map<String, Int> = emptyMap(),
    /** 允许包含路径/斜杠等字符的文本参数（如笔记正文）；默认拒绝 content:// 与 /storage/ 等值 */
    val allowPathLikeArgs: Set<String> = emptySet(),
    /** 必填参数名 */
    val requiredArgs: List<String> = emptyList(),
    /** 跨字段业务校验：返回中文原因，null 表示通过（解析阶段与执行前校验共用） */
    val validateArgs: ((ActionArgs) -> String?)? = null,
    /** 审计摘要中不记录的参数名（正文等；敏感字段名已默认排除） */
    val auditExcludedArgs: Set<String> = emptySet(),
    /** 确认卡目标解析；为空时按 mediaIds 查询媒体名称 */
    val resolveTargets: (suspend (ActionArgs, VaultService) -> List<ToolTarget>)? = null,
    /** 确认卡摘要文案；为空时使用默认「description：目标列表」 */
    val confirmSummary: ((ActionArgs, List<ToolTarget>) -> String)? = null,
    val execute: suspend (ActionArgs, VaultService) -> ToolExecution
)

/** 参数校验结果：Ok 携带规范化后的参数 */
sealed interface ToolValidation {
    data class Ok(val args: ActionArgs) : ToolValidation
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
