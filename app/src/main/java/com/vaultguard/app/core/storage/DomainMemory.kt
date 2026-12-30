package com.vaultguard.app.core.storage

import java.util.concurrent.CopyOnWriteArrayList

/**
 * 资产域内存缓存的统一清理入口（v1.10 新增）：
 * 锁定 / 导入备份时一次性清空所有域的内存缓存（缓存文件、媒体索引、视频片段索引，以及后续的
 * 笔记全文索引、RAG 向量等）。新增域时必须通过 [register] 登记清理动作，避免散落在各处漏清，
 * 导致锁定后内存仍残留明文数据。
 */
class DomainMemory {
    private val clearers = CopyOnWriteArrayList<Pair<String, () -> Unit>>()

    /** 登记（或替换）某个域的内存清理动作；域名为空或动作重复登记以最后一次为准 */
    fun register(domain: String, clear: () -> Unit) {
        require(domain.isNotBlank()) { "domain 不能为空" }
        clearers.removeAll { it.first == domain }
        clearers.add(domain to clear)
    }

    /** 清理已登记的全部域；单个动作失败不影响其他域，返回失败域名列表（正常为空） */
    fun clearAll(): List<String> {
        val failed = mutableListOf<String>()
        for ((domain, clear) in clearers) {
            runCatching { clear() }.onFailure { failed.add(domain) }
        }
        return failed
    }

    fun domains(): List<String> = clearers.map { it.first }
}
