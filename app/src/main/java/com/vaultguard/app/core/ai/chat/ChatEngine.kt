package com.vaultguard.app.core.ai.chat

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.ActionDecision
import com.vaultguard.app.core.ai.action.ActionPlanner
import com.vaultguard.app.core.ai.action.Intent
import com.vaultguard.app.core.ai.tools.AuditActor
import com.vaultguard.app.core.ai.tools.PendingAction
import com.vaultguard.app.core.ai.tools.ResultCardData
import com.vaultguard.app.core.ai.tools.ToolExecutor
import com.vaultguard.app.core.ai.tools.ToolOutput

enum class ChatTurnKind { REPLY, CLARIFY, FALLBACK, CONFIRM, EXECUTED, ERROR }

/** 一轮对话的结果（纯数据，UI 直接渲染成消息/卡片；不含任何密码文本） */
data class ChatTurn(
    val text: String,
    val cards: List<ResultCardData> = emptyList(),
    val pending: PendingAction? = null,
    val kind: ChatTurnKind = ChatTurnKind.REPLY,
    /** 新建对象（create_account）的 ID，供 UI 在确认后附加图片备注等 */
    val createdId: String? = null,
    /**
     * 模型明确判断这句话与保险箱无关（unknown / 未识别为任何工具）。
     * v1.17 起主聊天在规则命中保险箱意图、但模型判 unknown 时转为大模型自由对话。
     */
    val unknownIntent: Boolean = false
)

/**
 * 聊天业务编排（不依赖 Android）：自然语言 → ActionPlanner → ToolExecutor → 结果卡/确认卡。
 * UI 层（ChatViewModel）只负责把 [ChatTurn] 转成消息列表与页面跳转。
 */
class ChatEngine(
    private val planner: ActionPlanner,
    private val executor: ToolExecutor
) {
    /** 用户输入一句话：只读工具直接返回卡片；写工具只返回确认卡，不执行 */
    suspend fun handle(text: String): ChatTurn {
        return when (val decision = planner.plan(text)) {
            is ActionDecision.Execute -> {
                val plan = decision.plan
                val tool = plan.tool
                    ?: return ChatTurn("我还不太确定你想做什么，可以换个说法再试。", kind = ChatTurnKind.CLARIFY)
                toTurn(executor.invoke(tool, plan.args, AuditActor.AI))
            }
            is ActionDecision.Clarify -> {
                val plan = decision.plan
                val unknown = plan == null || plan.intent == Intent.UNKNOWN
                ChatTurn(decision.question, kind = ChatTurnKind.CLARIFY, unknownIntent = unknown)
            }
            is ActionDecision.Fallback -> ChatTurn(decision.message, kind = ChatTurnKind.FALLBACK)
        }
    }

    /** 结果卡上的「加相册 / 打标签 / 删除」：生成确认卡，不直接执行 */
    suspend fun prepareAction(tool: String, args: ActionArgs, actor: AuditActor = AuditActor.AI): ChatTurn =
        toTurn(executor.invoke(tool, args, actor))

    /** 用户点确认卡「确认执行」 */
    suspend fun confirm(confirmationId: String): ChatTurn =
        toTurn(executor.confirm(confirmationId, AuditActor.MANUAL))

    /** 用户点确认卡「取消」 */
    suspend fun cancel(confirmationId: String): ChatTurn {
        executor.cancel(confirmationId, AuditActor.MANUAL)
        return ChatTurn("已取消，未做任何修改。", kind = ChatTurnKind.REPLY)
    }

    private fun toTurn(output: ToolOutput): ChatTurn {
        if (!output.ok) {
            return ChatTurn(output.error ?: "操作失败，请稍后重试。", kind = ChatTurnKind.ERROR)
        }
        output.pending?.let { pending ->
            return ChatTurn(
                text = output.text.ifBlank { "请确认以下操作：${pending.summary}" },
                pending = pending,
                kind = ChatTurnKind.CONFIRM
            )
        }
        val card = output.uiView
        val kind = when (card) {
            is ResultCardData.WriteDone -> ChatTurnKind.EXECUTED
            else -> ChatTurnKind.REPLY
        }
        return ChatTurn(
            text = output.text,
            cards = listOfNotNull(card),
            kind = kind,
            createdId = output.createdId
        )
    }
}
