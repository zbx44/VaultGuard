package com.vaultguard.app.core.ai.chat

import kotlinx.serialization.Serializable

/**
 * 聊天记录持久化模型（只保存对话文本，不保存结果卡片/确认卡，也不保存任何密码等敏感值）。
 * 由 VaultRepository 用 VMK + 独立 AAD 加密写入 vault/chat.enc.json，磁盘上只有密文。
 */
@Serializable
data class StoredChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val kind: String = ChatTurnKind.REPLY.name,
    val timestamp: Long = 0L,
    /** 该条用户消息是否附带图片（图片本身不落盘，只保留标记） */
    val hasImage: Boolean = false,
    /** 附件来源标签（如「加密相册图片·xxx」「加密文件·xxx」；空串表示无附件），v1.17 */
    val attachmentLabel: String = ""
)

@Serializable
data class ChatHistoryFile(
    val messages: List<StoredChatMessage> = emptyList()
)
