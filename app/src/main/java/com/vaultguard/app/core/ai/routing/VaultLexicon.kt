package com.vaultguard.app.core.ai.routing

import com.vaultguard.app.core.ai.tools.ToolDomain

/**
 * 本地 AI 路由的统一词表（v1.19.0，纯 Kotlin，无 Android 依赖）：
 * 聊天入口 [com.vaultguard.app.core.ai.chat.ChatIntentRouter]、两阶段选域 [com.vaultguard.app.core.ai.action.DomainRouter]
 * 与规则快路径 [com.vaultguard.app.core.ai.action.RulePlanner] 原先各自维护词表，「问答/记一下/密码」等词在多处重复
 * 且口径不一致，新增或调整一个词要改三处。现在所有词只在此定义一次：
 * - 资产名词、域线索词在此统一定义，[domainSignals] 供选域打分，[vaultObjects] 供聊天入口判断；
 * - 聊天入口的动作、触发短语、查询后缀、复合词遮蔽表在此统一定义；
 * - 规则快路径（查账号）的账号词、媒体拦截词、写操作拦截词在此统一定义。
 *
 * 注意：选域信号（[domainSignals]）保持 v1.14 的口径（例如「身份证/手机号/邮箱」只是聊天层的资产名词，
 * 不参与选域打分），避免选域结果发生变化。
 */
object VaultLexicon {

    // ---------------- 资产名词（按域） ----------------

    /** 账号域：参与选域打分的名词 */
    private val ACCOUNT_DOMAIN_NOUNS = listOf(
        "账号", "帐号", "密码", "用户名", "登录名", "登陆名", "账户", "帐户", "银行卡", "条目"
    )

    /** 账号域：仅聊天层识别为资产、不参与选域打分的名词 */
    private val ACCOUNT_CHAT_ONLY_NOUNS = listOf("个人信息", "卡号", "身份证", "证件", "手机号", "邮箱")

    val ACCOUNT_NOUNS: List<String> = ACCOUNT_DOMAIN_NOUNS + ACCOUNT_CHAT_ONLY_NOUNS
    val MEDIA_NOUNS = listOf("照片", "图片", "视频", "相册", "媒体", "标签", "缩略图")
    val NOTE_NOUNS = listOf("笔记", "备忘")
    val FILE_NOUNS = listOf("文件", "文件夹", "文档")
    val RAG_NOUNS = listOf("资料")
    val SHARED_NOUNS = listOf("回收站", "保险箱", "备份")

    // ---------------- 域线索词（仅用于选域打分） ----------------

    val ACCOUNT_CLUES = listOf("网站", "网址", "平台", "登录", "登陆", "password", "account")
    val MEDIA_CLUES = listOf("打标签", "标记", "拍", "photo", "video", "album", "tag")
    val NOTE_CREATE_PHRASES = listOf(
        "记一下", "帮我记", "记一条", "记下来", "记个", "写笔记", "新建笔记", "记录一下"
    )
    val NOTE_CLUES = NOTE_CREATE_PHRASES + listOf("note")
    val FILE_CLUES = listOf("目录", "改名", "重命名", "移动到", "移到", "挪到", "file", "folder", "rename")
    val RAG_RECALL_PHRASES = listOf(
        "记过", "记的", "写过", "之前说", "之前写", "之前提", "笔记里", "记录里", "资料里", "问答"
    )
    val RAG_CLUES = RAG_RECALL_PHRASES + listOf("rag")

    /** 域 → 选域打分词（名词 + 线索词）；同一域内不重复，按命中词字数求和 */
    val domainSignals: Map<ToolDomain, List<String>> = linkedMapOf(
        ToolDomain.ACCOUNT to ACCOUNT_DOMAIN_NOUNS + ACCOUNT_CLUES,
        ToolDomain.MEDIA to MEDIA_NOUNS + MEDIA_CLUES,
        ToolDomain.NOTE to NOTE_NOUNS + NOTE_CLUES,
        ToolDomain.FILE to FILE_NOUNS + FILE_CLUES,
        ToolDomain.RAG to RAG_NOUNS + RAG_CLUES
    )

    /** 聊天入口使用的全部资产名词（去重） */
    val vaultObjects: List<String> = (
        ACCOUNT_NOUNS + MEDIA_NOUNS + NOTE_NOUNS + FILE_NOUNS + RAG_NOUNS + SHARED_NOUNS
        ).distinct()

    // ---------------- 聊天入口：动作 / 触发 / 查询后缀 ----------------

    /** 明确的查找动作 */
    val lookupActions = listOf("找", "查", "搜", "翻", "看看", "看一下", "打开", "显示", "列出")

    /** 明确的写入 / 删除 / 更新动作 */
    val writeActions = listOf(
        "加", "添加", "新增", "新建", "创建", "保存", "录入", "写入", "记笔记", "记录一下", "整理", "收藏",
        "删除", "删掉", "删了", "移除", "清空", "移入", "移到", "移动", "挪到", "恢复",
        "更新", "修改", "改", "重命名", "改名", "编辑", "标记", "打标签", "标注", "导出", "备份"
    )

    /** 明确动作（查找 + 写入 + 更新），命中一个即可配合资产名词判为保险箱操作 */
    val strongActions: List<String> = lookupActions + writeActions

    /**
     * 弱疑问词：单独出现不足以判为保险箱操作（「密码学是什么」「文件系统是什么」是知识问题），
     * 只有当它与查询后缀紧邻（「账号是什么」「密码是多少」）或句中带「我的」时才算。
     * 放在这里集中维护，不再混进强动作表。
     */
    val questionWords = listOf("哪些", "有多少", "是什么", "是多少", "在哪")

    /**
     * 无需搭配资产名词即可判为保险箱操作的短语（记笔记、回忆之前记过的内容等）。
     * v1.19.0 收紧：不再使用过宽的「记的 / 记过 / 之前说 / 之前写 / 之前提 / 写过」，
     * 改为带第一人称或明确回忆语境的写法，避免「复利是怎么记的」「他之前说…」误入规划器。
     */
    val specialTriggers: List<String> = (
        NOTE_CREATE_PHRASES + listOf(
            "做个笔记", "备忘", "我之前记", "我之前写", "我之前说", "我之前提", "我记过", "我记的",
            "之前记过", "之前记的", "之前写过", "笔记里", "记录里", "资料里", "问答"
        )
        ).distinct()

    /** 短查询省略动词的写法（如「文档中台密码」「我的 GitHub 账号」） */
    val querySuffixes = listOf(
        "密码", "账号", "帐号", "账户", "帐户", "用户名", "登录名", "卡号", "身份证号", "证件号", "验证码"
    )

    /**
     * 含资产词但整体不是保险箱概念的常见复合词：做名词匹配前先遮蔽，
     * 避免「密码学是什么」「文件系统是什么」被当成保险箱查询。
     */
    val objectCompoundExclusions = listOf(
        "密码学", "密码法", "密码技术", "密码箱", "文件系统"
    )

    /**
     * 含动作字但整体不是保险箱动作的常见复合词：做动作匹配前先遮蔽，
     * 避免「文件加密是什么」里的「加」被当成加标签/加相册。
     */
    val actionCompoundExclusions = listOf(
        "加密", "参加", "加班", "加油", "加工", "加热", "加速", "加以"
    )

    // ---------------- 规则快路径（RulePlanner，查账号） ----------------

    /** 出现即视为「可能在问账号/密码」的词（规则快路径入口） */
    val ruleAccountWords = listOf(
        "账号", "帐号", "密码", "用户名", "登录名", "登陆名", "账户", "帐户", "登录", "登陆"
    )

    /** 媒体/标签类词：交给模型处理，规则不接管 */
    val ruleMediaWords = listOf("照片", "图片", "相册", "视频", "标签", "媒体")

    /** 写操作 / 危险动作：规则绝不接管，仍交给模型追问或拒绝 */
    val ruleBlockWords = listOf(
        "修改", "更改", "改掉", "改成", "重置", "删除", "删掉", "清空", "移除", "注销",
        "转账", "转给", "付款", "支付", "发给", "发送", "分享", "告诉", "导出", "备份",
        "设置", "关闭", "开启", "取消", "新增", "添加", "保存", "录入", "打开"
    )
}
