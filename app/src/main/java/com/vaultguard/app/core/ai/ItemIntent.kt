package com.vaultguard.app.core.ai

/**
 * 聊天入口的图片意图判定（规则先行，不依赖模型）：
 * 带图片的消息先判断用户是不是要“把内容加到个人信息”，是则进入
 * “判断类型 → 按类型提取字段 → 确认卡 → 保存”的流程；
 * 其余任意问题（v1.17 起）交给本地多模态模型自由回答（不限制问题内容）。
 * 加标签、移相册、删照片等媒体操作不会被误判为新增条目，
 * 「这张图里加了几个人」「图片中保存的是什么」这类提问也不会被误判为保存指令。
 */
object ItemChatIntent {
    private val MEDIA_ACTION_WORDS = listOf("标签", "相册", "回收站", "删除", "移入", "移到", "加密视频")

    /** 个人信息类名词：需要搭配保存类动词才算“加到个人信息” */
    private val PERSONAL_NOUNS = listOf(
        "个人信息", "条目", "账号", "帐号", "账户", "帐户", "银行卡", "证件", "密码", "用户名", "验证码", "备注"
    )

    private val SAVE_VERBS = listOf("加", "添加", "保存", "录入", "新增", "存", "写入", "导入", "记", "收")

    /** 省略宾语但明确指向图片的保存指令（如「把这个加到个人信息」「帮我保存这张图」） */
    private val POINTING_SAVE_PHRASES = listOf(
        "把这个", "把这张", "把它", "把图片", "把照片", "帮我保存", "帮我存", "帮我记", "新增一个", "录入这张", "存入"
    )

    /** 空文本默认视为“加到个人信息”（兼容旧调用；聊天页空白输入会补全默认提示语） */
    fun isAddToPersonalInfo(text: String): Boolean {
        if (text.isBlank()) return true
        if (MEDIA_ACTION_WORDS.any { text.contains(it) }) return false
        if (PERSONAL_NOUNS.any { text.contains(it) } && SAVE_VERBS.any { text.contains(it) }) return true
        return POINTING_SAVE_PHRASES.any { text.contains(it) }
    }
}
