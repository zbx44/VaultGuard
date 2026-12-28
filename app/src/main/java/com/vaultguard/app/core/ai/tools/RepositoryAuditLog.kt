package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.storage.VaultRepository

/** 用 [VaultRepository] 的 VMK 加密审计文件（vault/audit.enc.json）实现 [AuditLog] */
class RepositoryAuditLog(private val repository: VaultRepository) : AuditLog {
    override suspend fun append(entry: AuditEntry) {
        repository.appendAudit(entry)
    }

    override suspend fun recent(limit: Int): List<AuditEntry> =
        runCatching { repository.readAudit(limit) }.getOrDefault(emptyList())

    override suspend fun clear() {
        runCatching { repository.clearAudit() }
    }
}
