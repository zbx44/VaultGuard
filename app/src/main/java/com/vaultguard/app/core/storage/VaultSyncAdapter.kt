package com.vaultguard.app.core.storage

/**
 * 后续扩展云同步时的统一接入点。
 * 约定：适配器只接收/返回已加密的 VaultFile JSON 密文，服务端永远无法解密，
 * 因此任何云盘、自建服务器或端到端同步服务都可以即插即用而不破坏本地安全模型。
 */
interface VaultSyncAdapter {
    val id: String
    val displayName: String

    /** 上传密文载荷 */
    suspend fun push(encryptedPayload: String): Result<Unit>

    /** 拉取远端密文载荷；无远端数据时返回 null */
    suspend fun pull(): Result<String?>
}
