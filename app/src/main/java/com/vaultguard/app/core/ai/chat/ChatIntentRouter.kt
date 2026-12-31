package com.vaultguard.app.core.ai.chat

import java.util.Locale

/**
 * 主聊天入口的规则路由（v1.17）：先判断用户这句话是不是在操作/查询保险箱里的内容
 * （个人信息、相册、视频、文件、笔记、资料等）。
 * - 命中 → 走现有 ActionPlanner → ToolExecutor 流程（查找/新增/删除/更新，写操作仍出确认卡）；
 * - 未命中 → 交给本地大模型自由对话（不限制话题，携带前 3 次对话上下文）。
 *
 * 只做零成本的规则判断：宁可把边界情况交给现有流程（模型判 unknown 时仍会转自由对话），
 * 也不要把明确的保险箱操作漏到自由对话里（那样模型不会真的读写保险箱）。
 */
object ChatIntentRouter {

    /** 保险箱资产 / 内容类名词 */
    private val VAULT_OBJECTS = listOf(
        "个人信息", "条目", "账号", "帐号", "账户", "帐户", "密码", "用户名", "登录名", "登陆名",
        "银行卡", "卡号", "身份证", "证件", "手机号", "邮箱",
        "相册", "照片", "图片", "视频", "媒体", "缩略图",
        "文件", "文件夹", "文档",
        "笔记", "备忘", "标签",
        "回收站", "保险箱", "资料", "备份"
    )

    /** 查找 / 增加 / 删除 / 更新 等动作词 */
    private val ACTIONS = listOf(
        "找", "查", "搜", "翻", "看看", "看一下", "打开", "显示", "列出", "哪些", "有多少", "是什么", "是多少", "在哪",
        "加", "添加", "新增", "新建", "创建", "保存", "录入", "写入", "记笔记", "记录一下", "整理", "收藏",
        "删除", "删掉", "删了", "移除", "清空", "移入", "移到", "移动", "挪到", "恢复",
        "更新", "修改", "改", "重命名", "改名", "编辑", "标记", "打标签", "标注", "导出", "备份"
    )

    /** 无需搭配名词就能确定是保险箱操作的短语（记笔记、回忆笔记内容等） */
    private val SPECIAL_TRIGGERS = listOf(
        "帮我记", "记一下", "记一条", "记下来", "记个", "记录一下", "写笔记", "新建笔记", "做个笔记", "备忘",
        "之前记", "记过", "记的", "之前写", "写过", "之前说", "之前提", "笔记里", "记录里", "资料里", "问答"
    )

    /** 短查询省略动词的写法（如「文档中台密码」「我的 GitHub 账号」） */
    private val QUERY_SUFFIX = listOf(
        "密码", "账号", "帐号", "账户", "帐户", "用户名", "登录名", "卡号", "身份证号", "证件号", "验证码"
    )

    fun isVaultOperation(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return false
        if (SPECIAL_TRIGGERS.any { text.contains(it) }) return true
        if (text.length <= 24 && QUERY_SUFFIX.any { text.endsWith(it) }) return true
        val hasObject = VAULT_OBJECTS.any { text.contains(it) }
        if (!hasObject) return false
        if (text.contains("笔记") && text.contains("写")) return true
        return ACTIONS.any { text.contains(it) }
    }
}
