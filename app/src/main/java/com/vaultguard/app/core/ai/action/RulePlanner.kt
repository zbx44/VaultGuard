package com.vaultguard.app.core.ai.action

/**
 * 规则兜底规划器：当本地小模型把明显属于「查账号 / 查密码」的话误判为 unknown 或置信度过低时，
 * 用确定性规则还原出一条 search_accounts 计划，避免 0.8B 模型不认识短句（如「文档中台密码」）。
 *
 * 只在非常窄的范围接管：
 * - 用户话里必须出现账号类词（账号/密码/用户名/登录名/账户等）；
 * - 出现修改/删除/重置/转账/付款/导出/新增/标签等写操作或媒体词时一律不接管（返回 null），仍走模型追问；
 * - 关键词只保留条目名称/网站名/用户名，自动剥掉「帮我找一下」「个人信息里面」「的密码」「账号密码」等前后缀。
 */
object RulePlanner {

    private val ACCOUNT_WORDS = listOf("账号", "帐号", "密码", "用户名", "登录名", "登陆名", "账户", "帐户", "登录", "登陆")

    /** 媒体、标签、相册类词：交给模型处理，规则误伤风险高 */
    private val MEDIA_WORDS = listOf("照片", "图片", "相册", "视频", "标签", "媒体")

    /** 写操作 / 危险动作：绝不规则接管，仍交给模型追问或拒绝 */
    private val BLOCK_WORDS = listOf(
        "修改", "更改", "改掉", "改成", "重置", "删除", "删掉", "清空", "移除", "注销",
        "转账", "转给", "付款", "支付", "发给", "发送", "分享", "告诉", "导出", "备份",
        "设置", "关闭", "开启", "取消", "新增", "添加", "保存", "录入", "打开"
    )

    /** 前缀按长度从长到短匹配，避免「帮我」先被剥掉留下「找一下」 */
    private val PREFIXES = listOf(
        "请问一下", "帮我查一下", "帮我找一下", "帮我查询", "帮我查看", "帮我找", "帮我查", "帮忙查",
        "个人信息里面", "个人信息里", "个人信息中", "账号里面", "里面",
        "查一下", "查一查", "找一下", "看一下", "我想找", "我想查", "查询", "查看", "查找", "搜索",
        "搜一下", "查下", "找下", "看看", "请问", "我的", "想要", "要查", "要找", "搜", "找", "查"
    ).sortedByDescending { it.length }

    private val SUFFIXES = listOf(
        "账号密码是什么", "的账号密码", "的账号和密码", "账号和密码", "账号密码", "登录密码", "登陆密码",
        "是多少", "是什么", "在哪里", "在哪儿", "的账号", "的帐号", "的密码", "账号", "帐号", "密码",
        "用户名", "登录名", "登陆名", "账户", "帐户", "多少", "一下", "呢", "吗", "啊", "吧", "的",
        "？", "?", "。", "，", ",", "：", ":", " "
    ).sortedByDescending { it.length }

    /** 词级停用词：query 按空格拆词后过滤，防止「文档中台 密码」这类带空格的 query 检索不到 */
    private val STOP_TOKENS = setOf(
        "密码", "账号", "帐号", "用户名", "登录", "登陆", "登录名", "登陆名", "账户", "帐户",
        "的", "一下", "查", "找", "查询", "查看", "查找", "我的", "是多少", "是什么", "多少",
        "个人信息", "里面", "帮我", "请问", "搜索", "搜"
    )

    /** 为明显属于账号检索的话生成计划；不满足条件返回 null，由调用方保持原有追问/兜底 */
    fun fallback(userText: String): ActionPlan? {
        val text = userText.trim()
        if (text.isEmpty()) return null
        if (BLOCK_WORDS.any { text.contains(it) }) return null
        if (MEDIA_WORDS.any { text.contains(it) }) return null
        if (ACCOUNT_WORDS.none { text.contains(it) }) return null
        val keyword = extractKeyword(text)
        return ActionPlan(
            intent = Intent.SEARCH_ACCOUNTS,
            tool = "search_accounts",
            args = ActionArgs(query = keyword, limit = 10),
            confidence = 0.9,
            needConfirm = false
        )
    }

    /**
     * 从一句话里提取检索关键词：反复剥离开头请求语与结尾的账号类后缀，
     * 再按空格拆词去掉停用词；全部剥空返回 null（表示不带关键词列出全部条目）。
     */
    fun extractKeyword(raw: String): String? {
        var s = raw.trim()
        var guard = 0
        while (guard++ < 12) {
            val t = s.trim()
            if (t.isEmpty()) break
            val prefix = PREFIXES.firstOrNull { t.startsWith(it) }
            if (prefix != null) {
                s = t.removePrefix(prefix)
                continue
            }
            val suffix = SUFFIXES.firstOrNull { t.endsWith(it) }
            if (suffix != null) {
                s = t.removeSuffix(suffix)
                continue
            }
            break
        }
        val cleaned = s.trim().trim('的', '　', ' ', '，', ',', '。', '？', '?', '：', ':', '"', '“', '”', '「', '」')
        val tokens = cleaned.split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in STOP_TOKENS }
        val joined = tokens.joinToString(" ").trim()
        return joined.takeIf { it.isNotEmpty() }
    }
}
