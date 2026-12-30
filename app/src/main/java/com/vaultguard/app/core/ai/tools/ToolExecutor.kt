package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import java.util.UUID

/**
 * 确认执行器（v1.10 起完全由 ToolSpec 驱动，不感知具体工具名）：
 * - 只读工具：校验参数 → 执行 → 返回结果卡片（modelView + uiView）并写审计；
 * - 写工具：校验参数 → 由 spec.resolveTargets / confirmSummary 生成 [PendingAction] 确认卡，不执行；
 * - 低风险免确认（v1.14，默认关闭）：当 [autoApproveLowRisk] 为 true 且写工具 risk == LOW（打标签 / 加相册 /
 *   文件改名）时跳过确认卡直接执行，审计 action 记为 `auto_approve`；删除、新建、移动、修改、新增条目等
 *   非 LOW 风险工具仍必须确认；
 * - [confirm] 后才真正执行写操作，执行前再次校验白名单与参数；确认一次性、有有效期；
 * - 审计只记录时间、主体、工具、动作、参数摘要、对象 ID、结果；参数摘要与对象 ID 均来自 spec 配置，
 *   敏感字段与正文默认不落审计（ToolSpec.auditExcludedArgs）。
 */
class ToolExecutor(
    private val registry: ToolRegistry,
    private val service: VaultService,
    private val audit: AuditLog,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val pendingTtlMs: Long = DEFAULT_PENDING_TTL_MS,
    /** 「低风险写操作不再确认」开关（设置页，默认关闭）；每次调用时实时读取 */
    private val autoApproveLowRisk: () -> Boolean = { false }
) {
    private val pending = LinkedHashMap<String, PendingAction>()
    private val pendingLock = Any()

    /** 统一入口：按 ToolSpec.readOnly 自动分流执行或生成确认卡（LOW 风险写操作在开关打开时直接执行） */
    suspend fun invoke(toolName: String, args: ActionArgs, actor: AuditActor = AuditActor.AI): ToolOutput {
        val spec = registry.spec(toolName)
            ?: return ToolOutput(false, toolName, error = "未知工具：$toolName")
        return when (val validation = registry.validate(toolName, args)) {
            is ToolValidation.Invalid -> {
                log(toolName, "invoke", args.summary(spec.auditExcludedArgs), emptyList(), "invalid:${validation.message}", actor, null)
                ToolOutput(false, toolName, error = "参数不合法：${validation.message}")
            }
            is ToolValidation.Ok -> when {
                spec.readOnly -> executeRead(spec, validation.args, actor)
                canAutoApprove(spec) -> executeAutoApproved(spec, validation.args, actor)
                else -> prepareWrite(spec, validation.args, actor)
            }
        }
    }

    /** 仅「需要确认的写工具 + 风险 LOW + 设置开关打开」三条同时满足才免确认 */
    private fun canAutoApprove(spec: ToolSpec): Boolean =
        !spec.readOnly && spec.needConfirm && spec.risk == ToolRisk.LOW && autoApproveLowRisk()

    /** 低风险写操作免确认直接执行：与 confirm 相同的校验后执行路径，审计 action=auto_approve */
    private suspend fun executeAutoApproved(spec: ToolSpec, args: ActionArgs, actor: AuditActor): ToolOutput {
        val targets = if (spec.resolveTargets != null) {
            spec.resolveTargets.invoke(args, service)
        } else {
            defaultMediaTargets(args)
        }
        val affectedIds = targets.map { it.id }
        val summary = spec.confirmSummary?.invoke(args, targets)
            ?: "${spec.description}：${formatTargets(targets)}"
        val execution = try {
            spec.execute(args, service)
        } catch (t: Throwable) {
            log(spec.name, ACTION_AUTO_APPROVE, args.summary(spec.auditExcludedArgs), affectedIds, "error:${t.message ?: "未知错误"}", actor, null)
            return ToolOutput(false, spec.name, error = "执行失败：${t.message ?: "未知错误"}")
        }
        log(spec.name, ACTION_AUTO_APPROVE, args.summary(spec.auditExcludedArgs), affectedIds + listOfNotNull(execution.createdId), "ok", actor, null)
        return ToolOutput(
            ok = true,
            tool = spec.name,
            modelView = execution.modelView,
            uiView = execution.card,
            text = "已免确认直接执行（低风险）：${execution.text.ifBlank { summary }}",
            createdId = execution.createdId
        )
    }

    private suspend fun executeRead(spec: ToolSpec, args: ActionArgs, actor: AuditActor): ToolOutput {
        val execution = try {
            spec.execute(args, service)
        } catch (t: Throwable) {
            log(spec.name, "execute", args.summary(spec.auditExcludedArgs), emptyList(), "error:${t.message ?: "未知错误"}", actor, null)
            return ToolOutput(false, spec.name, error = "查询失败：${t.message ?: "未知错误"}")
        }
        log(spec.name, "execute", args.summary(spec.auditExcludedArgs), emptyList(), "ok", actor, null)
        return ToolOutput(
            ok = true,
            tool = spec.name,
            modelView = execution.modelView,
            uiView = execution.card,
            text = execution.text,
            createdId = execution.createdId
        )
    }

    private suspend fun prepareWrite(spec: ToolSpec, args: ActionArgs, actor: AuditActor): ToolOutput {
        val now = clock()
        val targets = if (spec.resolveTargets != null) {
            spec.resolveTargets.invoke(args, service)
        } else {
            defaultMediaTargets(args)
        }
        val affectedIds = targets.map { it.id }
        val labels = targets.map { it.label }
        val summary = spec.confirmSummary?.invoke(args, targets)
            ?: "${spec.description}：${formatTargets(targets)}"
        val action = PendingAction(
            confirmationId = uniqueId(),
            tool = spec.name,
            args = args,
            summary = summary,
            affectedIds = affectedIds,
            affectedLabels = labels,
            reversible = spec.reversible,
            createdAt = now,
            expiresAt = now + pendingTtlMs,
            actor = actor
        )
        synchronized(pendingLock) {
            val iterator = pending.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.expiresAt < now) iterator.remove()
            }
            pending[action.confirmationId] = action
        }
        log(spec.name, "prepare", args.summary(spec.auditExcludedArgs), affectedIds, "pending_confirm", actor, action.confirmationId)
        return ToolOutput(
            ok = true,
            tool = spec.name,
            pending = action,
            text = "请确认以下操作：${action.summary}"
        )
    }

    /** 用户确认后执行写操作；执行前再次做白名单与参数校验 */
    suspend fun confirm(confirmationId: String, actor: AuditActor = AuditActor.MANUAL): ToolOutput {
        val action = synchronized(pendingLock) { pending.remove(confirmationId) }
            ?: return ToolOutput(false, "", error = "确认已失效或不存在，请重新发起操作")
        val spec = registry.spec(action.tool)
            ?: return ToolOutput(false, action.tool, error = "工具不存在：${action.tool}")
        if (spec.readOnly) {
            return ToolOutput(false, action.tool, error = "只读工具不需要确认")
        }
        val argsSummary = action.args.summary(spec.auditExcludedArgs)
        if (clock() > action.expiresAt) {
            log(action.tool, "confirm", argsSummary, action.affectedIds, "expired", actor, confirmationId)
            return ToolOutput(false, action.tool, error = "确认已过期，请重新发起操作")
        }
        val args = when (val validation = registry.validate(action.tool, action.args)) {
            is ToolValidation.Invalid -> {
                log(action.tool, "confirm", argsSummary, action.affectedIds, "invalid:${validation.message}", actor, confirmationId)
                return ToolOutput(false, action.tool, error = "参数已失效：${validation.message}")
            }
            is ToolValidation.Ok -> validation.args
        }
        val execution = try {
            spec.execute(args, service)
        } catch (t: Throwable) {
            log(action.tool, "confirm", argsSummary, action.affectedIds, "error:${t.message ?: "未知错误"}", actor, confirmationId)
            return ToolOutput(false, action.tool, error = "执行失败：${t.message ?: "未知错误"}")
        }
        log(action.tool, "confirm", argsSummary, action.affectedIds + listOfNotNull(execution.createdId), "ok", actor, confirmationId)
        return ToolOutput(
            ok = true,
            tool = action.tool,
            modelView = execution.modelView,
            uiView = execution.card,
            text = execution.text,
            createdId = execution.createdId
        )
    }

    /** 取消确认卡：不执行任何修改，只记一条取消审计 */
    suspend fun cancel(confirmationId: String, actor: AuditActor = AuditActor.MANUAL): Boolean {
        val action = synchronized(pendingLock) { pending.remove(confirmationId) } ?: return false
        val spec = registry.spec(action.tool)
        val excluded = spec?.auditExcludedArgs ?: emptySet()
        log(action.tool, "cancel", action.args.summary(excluded), action.affectedIds, "cancelled", actor, confirmationId)
        return true
    }

    fun pending(confirmationId: String): PendingAction? =
        synchronized(pendingLock) { pending[confirmationId] }

    private fun uniqueId(): String {
        var id = newId()
        var guard = 0
        while (synchronized(pendingLock) { pending.containsKey(id) } && guard++ < 8) id = newId()
        return id
    }

    private suspend fun defaultMediaTargets(args: ActionArgs): List<ToolTarget> {
        val ids = args.mediaIds.orEmpty()
        val media = runCatching { service.mediaByIds(ids) }.getOrDefault(emptyList())
        val nameById = media.associate { it.id to it.name }
        return ids.map { ToolTarget(it, nameById[it] ?: it) }
    }

    private fun formatTargets(targets: List<ToolTarget>): String = when {
        targets.isEmpty() -> "0 个对象"
        targets.size <= 3 -> targets.joinToString("、") { it.label }
        else -> targets.take(3).joinToString("、") { it.label } + " 等 ${targets.size} 个"
    }

    private suspend fun log(
        tool: String,
        action: String,
        argsSummary: String,
        objectIds: List<String>,
        result: String,
        actor: AuditActor,
        confirmationId: String?
    ) {
        runCatching {
            audit.append(
                AuditEntry(
                    timestamp = clock(),
                    actor = actor,
                    tool = tool.ifBlank { "unknown" },
                    action = action,
                    argsSummary = argsSummary.take(240),
                    objectIds = objectIds.take(50),
                    result = result.take(160),
                    confirmationId = confirmationId
                )
            )
        }
    }

    companion object {
        const val DEFAULT_PENDING_TTL_MS = 10 * 60 * 1000L

        /** 低风险免确认自动执行的审计动作名 */
        const val ACTION_AUTO_APPROVE = "auto_approve"
    }
}
