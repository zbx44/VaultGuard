package com.vaultguard.app.core.ai

/**
 * 聊天入口的意图判定（规则先行，不依赖模型）：
 * 带图片的消息先判断用户是不是要“把内容加到个人信息”，确认后才进入
 * “判断类型 → 按类型提取字段 → 确认卡 → 保存”的流程；
 * 加标签、移相册、删照片等媒体操作不会被误判为新增条目。
 */
object ItemChatIntent {
    private val ADD_WORDS = listOf("加", "保存", "录入", "新增", "存", "记", "个人信息", "添加", "收", "写入", "导入")
    private val MEDIA_ACTION_WORDS = listOf("标签", "相册", "回收站", "删除", "移入", "移到", "加密视频")

    /** 空文本默认视为“加到个人信息”（用户只发了一张图） */
    fun isAddToPersonalInfo(text: String): Boolean {
        if (text.isBlank()) return true
        if (MEDIA_ACTION_WORDS.any { text.contains(it) }) return false
        return ADD_WORDS.any { text.contains(it) }
    }
}
