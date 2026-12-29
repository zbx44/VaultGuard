package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import java.util.UUID

/**
 * 确认执行器：
 * - 只读工具：校验参数 → 执行 → 返回结果卡片（modelView + uiView）并写审计；
 * - 写工具：校验参数 → 只生成 [PendingAction] 确认卡，不执行；
 * - [confirm] 后才真正执行写操作，执行前再次校验白名单与参数；确认一次性、有有效期；
 * - 审计只记录时间、主体、工具、动作、参数摘要、对象 ID、结果，不记录密码。
 */
class ToolExecutor(
    private val registry: ToolRegistry,
    private val service: VaultService,
    private val audit: AuditLog,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val pendingTtlMs: Long = DEFAULT_PENDING_TTL_MS
) {
    private val pending = LinkedHashMap<String, PendingAction>()
    private val pendingLock = Any()

    /** 统一入口：按 ToolSpec.readOnly 自动分流执行或生成确认卡 */
    suspend fun invoke(toolName: String, args: ActionArgs, actor: AuditActor = AuditActor.AI): ToolOutput {
        val spec = registry.spec(toolName)
            ?: return ToolOutput(false, toolName, error = "未知工具：$toolName")
        return when (val validation = registry.validate(toolName, args)) {
            is ToolValidation.Invalid -> {
                log(toolName, "invoke", args.summary(), emptyList(), "invalid:${validation.message}", actor, null)
                ToolOutput(false, toolName, error = "参数不合法：${validation.message}")
            }
            is ToolValidation.Ok ->
                if (spec.readOnly) executeRead(spec, validation.args, actor)
                else prepareWrite(spec, validation.args, actor)
        }
    }

    private suspend fun executeRead(spec: ToolSpec, args: ActionArgs, actor: AuditActor): ToolOutput {
        val execution = try {
            spec.execute(args, service)
        } catch (t: Throwable) {
            log(spec.name, "execute", args.summary(), emptyList(), "error:${t.message ?: "未知错误"}", actor, null)
            return ToolOutput(false, spec.name, error = "查询失败：${t.message ?: "未知错误"}")
        }
        log(spec.name, "execute", args.summary(), emptyList(), "ok", actor, null)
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
        val affectedIds = args.mediaIds.orEmpty()
        val media = runCatching { service.mediaByIds(affectedIds) }.getOrDefault(emptyList())
        val labelById = media.associate { it.id to it.name }
        val labels = affectedIds.map { labelById[it] ?: it }
        val action = PendingAction(
            confirmationId = uniqueId(),
            tool = spec.name,
            args = args,
            summary = summarize(spec, args, labels),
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
        log(spec.name, "prepare", args.summary(), affectedIds, "pending_confirm", actor, action.confirmationId)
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
        if (clock() > action.expiresAt) {
            log(action.tool, "confirm", action.args.summary(), action.affectedIds, "expired", actor, confirmationId)
            return ToolOutput(false, action.tool, error = "确认已过期，请重新发起操作")
        }
        val args = when (val validation = registry.validate(action.tool, action.args)) {
            is ToolValidation.Invalid -> {
                log(action.tool, "confirm", action.args.summary(), action.affectedIds, "invalid:${validation.message}", actor, confirmationId)
                return ToolOutput(false, action.tool, error = "参数已失效：${validation.message}")
            }
            is ToolValidation.Ok -> validation.args
        }
        val execution = try {
            spec.execute(args, service)
        } catch (t: Throwable) {
            log(action.tool, "confirm", action.args.summary(), action.affectedIds, "error:${t.message ?: "未知错误"}", actor, confirmationId)
            return ToolOutput(false, action.tool, error = "执行失败：${t.message ?: "未知错误"}")
        }
        log(action.tool, "confirm", action.args.summary(), action.affectedIds + listOfNotNull(execution.createdId), "ok", actor, confirmationId)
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
        log(action.tool, "cancel", action.args.summary(), action.affectedIds, "cancelled", actor, confirmationId)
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

    private fun summarize(spec: ToolSpec, args: ActionArgs, labels: List<String>): String {
        if (spec.name == ToolRegistry.TOOL_CREATE_ACCOUNT) return summarizeCreateAccount(args)
        val count = args.mediaIds?.size ?: 0
        val target = when {
            labels.isEmpty() -> "$count 个对象"
            labels.size <= 3 -> labels.joinToString("、")
            else -> labels.take(3).joinToString("、") + " 等 $count 个"
        }
        return when (spec.name) {
            ToolRegistry.TOOL_UPDATE_TAGS -> buildString {
                append("为 $count 个媒体")
                if (!args.add.isNullOrEmpty()) append("添加标签「${args.add.joinToString("、")}」")
                if (!args.remove.isNullOrEmpty()) {
                    if (!args.add.isNullOrEmpty()) append("，")
                    append("移除标签「${args.remove.joinToString("、")}」")
                }
                append("：").append(target)
            }
            ToolRegistry.TOOL_ADD_TO_ALBUM -> "把 $count 个媒体加入相册「${args.album.orEmpty()}」：$target"
            ToolRegistry.TOOL_TRASH_MEDIA -> "把 $count 个媒体移入回收站（可恢复）：$target"
            else -> "${spec.description}：$target"
        }
    }

    /** 确认卡文案：只展示类型、标题与「是否填写」，绝不显示密码/完整卡号/完整证件号 */
    private fun summarizeCreateAccount(args: ActionArgs): String {
        val typeLabel = when (args.itemType) {
            "card" -> "银行卡"
            "identity" -> "身份信息"
            "note" -> "其他备注"
            else -> "账号密码"
        }
        val title = args.title.orEmpty().ifBlank { "未命名条目" }
        val details = buildList {
            args.username?.takeIf { it.isNotBlank() }?.let { add("账号：$it") }
            args.password?.takeIf { it.isNotBlank() }?.let { add("密码：已识别（确认后加密保存）") }
            args.url?.takeIf { it.isNotBlank() }?.let { add("网址：$it") }
            args.bankName?.takeIf { it.isNotBlank() }?.let { add("银行：$it") }
            args.branchName?.takeIf { it.isNotBlank() }?.let { add("开户行：$it") }
            args.cardNumber?.takeIf { it.isNotBlank() }?.let { add("卡号尾号：${it.takeLast(4)}") }
            args.cardHolder?.takeIf { it.isNotBlank() }?.let { add("持卡人：$it") }
            args.realName?.takeIf { it.isNotBlank() }?.let { add("姓名：$it") }
            args.idNumber?.takeIf { it.isNotBlank() }?.let { add("证件号：已识别（确认后加密保存）") }
            args.note?.takeIf { it.isNotBlank() }?.let { add("备注：已填写") }
        }.joinToString("；")
        val missingAccount = args.itemType == "password" && args.username.isNullOrBlank()
        val hint = if (missingAccount) "（未确认登录账号，可保存后在条目里补充）" else ""
        return "在「个人信息」新增一条${typeLabel}「$title」" + if (details.isNotEmpty()) "（$details）" else "" + hint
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
    }
}
