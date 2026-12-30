package com.vaultguard.app.core.ai.tools

import kotlinx.serialization.Serializable

/** 审计主体：AI 发起 / 用户手动确认或操作 / 系统 */
@Serializable
enum class AuditActor { AI, MANUAL, SYSTEM }

/**
 * 一条审计记录：字段固定为时间、主体、工具、动作、参数摘要、对象 ID、结果。
 * 参数摘要只来自 [com.vaultguard.app.core.ai.action.ActionArgs.summary]，绝不记录密码等敏感值。
 */
@Serializable
data class AuditEntry(
    val timestamp: Long,
    val actor: AuditActor,
    val tool: String,
    /** execute / prepare / confirm / cancel / auto_approve（低风险免确认自动执行） */
    val action: String,
    val argsSummary: String,
    val objectIds: List<String> = emptyList(),
    val result: String,
    val confirmationId: String? = null
)

/** 审计文件内容（以 VMK 加密写入独立文件 vault/audit.enc.json，不改变现有保险箱格式） */
@Serializable
data class AuditFile(
    val entries: List<AuditEntry> = emptyList()
)

interface AuditLog {
    suspend fun append(entry: AuditEntry)
    suspend fun recent(limit: Int = 50): List<AuditEntry>
    suspend fun clear()
}

/** 内存审计（JVM 单测与降级场景使用），最多保留 maxEntries 条 */
class InMemoryAuditLog(private val maxEntries: Int = 300) : AuditLog {
    private val entries = ArrayDeque<AuditEntry>()

    override suspend fun append(entry: AuditEntry) {
        entries.addLast(entry)
        while (entries.size > maxEntries) entries.removeFirst()
    }

    override suspend fun recent(limit: Int): List<AuditEntry> =
        entries.toList().takeLast(limit.coerceAtLeast(0)).reversed()

    override suspend fun clear() {
        entries.clear()
    }
}
