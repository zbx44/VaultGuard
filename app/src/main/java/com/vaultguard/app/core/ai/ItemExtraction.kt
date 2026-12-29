package com.vaultguard.app.core.ai

import com.vaultguard.app.core.model.ItemType
import java.util.Locale

/** 本地模型从图片中提取出的条目字段（只在内存中使用，不写日志、不写审计） */
data class ItemExtraction(
    val type: ItemType = ItemType.PASSWORD,
    val title: String = "",
    val username: String = "",
    val password: String = "",
    val url: String = "",
    val bankName: String = "",
    val branchName: String = "",
    val cardNumber: String = "",
    val cardHolder: String = "",
    val realName: String = "",
    val idNumber: String = "",
    val note: String = ""
) {
    val hasUsefulInfo: Boolean
        get() = listOf(
            username, password, url, bankName, branchName, cardNumber,
            cardHolder, realName, idNumber, note
        ).any { it.isNotBlank() }

    /**
     * 账号字段可能没读对：小模型常见把「密码」栏的值抄到「账号」里，导致账号为空或与密码完全相同。
     * 这种情况需要再用「补读」提示词单独确认一次账号与标题。
     */
    val accountLooksUncertain: Boolean
        get() = type == ItemType.PASSWORD && password.isNotBlank() &&
            (username.isBlank() || username == password)

    /**
     * 是否具备真实的账号条目特征（用于把被误判为“其他备注”的账号截图救回来）：
     * 至少有密码/账号，并且出现了像样的网站地址，或账号本身是邮箱/手机号。
     * 普通便签里提到的 WiFi 密码、IP 管理地址、座机电话不会满足，避免把备注误改成账号。
     */
    fun looksLikeAccount(): Boolean {
        if (type != ItemType.PASSWORD) return false
        val user = username.trim()
        val hasPass = password.isNotBlank()
        val hasUser = user.isNotBlank()
        val site = url.isNotBlank() && ItemExtractionParser.looksLikeSite(url)
        if (site && (hasPass || hasUser)) return true
        if (hasPass && (ItemExtractionParser.looksLikeEmail(user) || ItemExtractionParser.looksLikeMobile(user))) {
            return true
        }
        return false
    }

    /**
     * “其他备注”的结果是否可能是账号/密码截图被误分类：
     * 备注很短、标题与备注相同，或备注里出现用户名/密码/网站等账号线索。
     * 命中后会再用账号提示词识别一次，确认像账号才改判，否则保留备注结果。
     */
    fun noteMayBeAccountCard(): Boolean {
        if (type != ItemType.CUSTOM) return false
        val n = note.trim()
        if (n.isEmpty()) return false
        if (n.length <= 24 || n == title.trim()) return true
        return ACCOUNT_HINT.containsMatchIn(n)
    }

    /** 标题为空时按类型与字段生成可读标题 */
    fun suggestedTitle(): String = title.ifBlank {
        when (type) {
            ItemType.CARD -> bankName.takeIf { it.isNotBlank() }?.let { "${it}银行卡" } ?: "银行卡"
            ItemType.IDENTITY -> realName.takeIf { it.isNotBlank() }?.let { "$it 证件" } ?: "身份信息"
            ItemType.CUSTOM -> note.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(20) ?: "备注信息"
            ItemType.SECURE_NOTE -> "安全笔记"
            ItemType.PASSWORD -> username.takeIf { it.isNotBlank() && it != password } ?: "账号信息"
            else -> "图片识别条目"
        }.take(80)
    }

    private companion object {
        /** 备注里出现这些词，说明可能是被误判成“其他备注”的账号截图 */
        val ACCOUNT_HINT = Regex(
            "用户名|账号|帐号|帐户|账户|登录名|密码|网站|网址|站点|username|password|account|login",
            RegexOption.IGNORE_CASE
        )
    }
}

/**
 * 图片 → 条目字段的两阶段提示词（本地 Qwen3.5 多模态，输出“字段：值”逐行文本）：
 * 1. [CLASSIFY_INSTRUCTION]：先只判断图片类型（账号密码 / 银行卡 / 证件 / 其他备注）；
 * 2. [instructionFor]：按类型给一套精简、针对性强的字段清单与示例；
 * 3. [REPAIR_INSTRUCTION]：账号可疑时只补读“标题 + 账号”两项。
 * 本地 0.8B 模型对长提示词和多字段混合任务容易串栏，分步 + 按类型收窄字段能明显降低误读。
 */
object ItemExtractionPrompts {
    const val MAX_TOKENS = 320
    const val NOTE_MAX_TOKENS = 420
    const val REPAIR_MAX_TOKENS = 48
    const val CLASSIFY_MAX_TOKENS = 12

    val CLASSIFY_INSTRUCTION: String = """
看这张图片，判断它主要是什么类型。只输出下面四个词中的一个，不要解释：
账号密码
银行卡
证件
其他备注
规则：
- 图上出现“用户名、账号、密码、网站、邮箱、手机号、登录”等字段，或顶部有网站域名，或界面是账号详情/密码卡片 → 输出：账号密码
- 图上出现银行卡号、银行名称 → 输出：银行卡
- 图上出现姓名和身份证号/证件号码 → 输出：证件
- 只有文字便签、WiFi、地址、门禁等与登录无关的内容 → 输出：其他备注
输出：
""".trimIndent()

    val PASSWORD_INSTRUCTION: String = """
这是密码保险箱里的一张“账号密码”图片（可能是网站/App 的账号设置页、密码卡片或登录信息截图）。请提取图中能看清的信息，严格按下面格式逐行输出，每行“字段：值”，不要输出解释或 Markdown：
类型：账号
标题：网站或应用的名称（如 GitHub、微信）；图片顶部或网址里是哪个网站，就写哪个网站名
账号：登录用的邮箱、手机号或用户名
密码：登录密码
网址：登录地址
备注：其他信息
规则：
- 图中的字段名可能是“帐户名称 / 账户名称 / 账号 / 用户名 / 邮箱”，它们的值都填到“账号”。
- 图中的“站点 / 登录地址 / 链接 / 网站”填到“网址”。
- 标题写网站或应用名称：顶部是域名（如 www.example.net）就写域名主体（example）；不要写“密码保险箱界面 / 登录界面 / 密码 / 账号 / 用户名 / 网站”这些界面词或字段名。
- 看清哪一栏是账号、哪一栏是密码，不要把密码填到账号里。
- 账号、密码、网址必须逐字符照抄图片（注意区分 z/c、0/o、1/l），不要改写、补全或纠正。
- 看不清或图中没有的字段写“无”，不要猜测。
示例1：
图中顶部是 github.com，有“帐户名称 octocat@example.com”“站点 https://github.com/login”“密码 S3cret!Pass”
输出：
类型：账号
标题：GitHub
账号：octocat@example.com
密码：S3cret!Pass
网址：https://github.com/login
备注：无
示例2：
图中顶部是 www.example.net，页面有“用户名 13800138000”“密码 Passw0rd”“网站 www.example.net”“备注 未添加任何备注”
输出：
类型：账号
标题：example
账号：13800138000
密码：Passw0rd
网址：www.example.net
备注：无
""".trimIndent()

    val CARD_INSTRUCTION: String = """
这是密码保险箱里的一张“银行卡”图片。请提取图中能看清的信息，严格按下面格式逐行输出，每行“字段：值”，不要输出解释或 Markdown：
类型：银行卡
标题：银行名 + 卡种，如“招商银行储蓄卡”
银行：发卡银行名称
开户行：开户支行（没有写“无”）
卡号：银行卡号
持卡人：持卡人姓名
备注：其他信息
规则：看不清或没有的字段写“无”，不要编造数字。
""".trimIndent()

    val IDENTITY_INSTRUCTION: String = """
这是密码保险箱里的一张“证件”图片。请提取图中能看清的信息，严格按下面格式逐行输出，每行“字段：值”，不要输出解释或 Markdown：
类型：证件
标题：姓名 + 证件类型，如“张三 身份证”
姓名：证件上的姓名
证件号：身份证号或证件号码
备注：其他信息
规则：看不清或没有的字段写“无”，不要编造数字。
""".trimIndent()

    val NOTE_INSTRUCTION: String = """
这是密码保险箱里的一张图片，不属于账号密码、银行卡或证件，而是要记录下来的“其他备注”。请提取图中所有重要的文字，严格按下面格式逐行输出，不要输出解释或 Markdown：
类型：其他
标题：简短名称，如“WiFi 密码”“门禁密码”“收货地址”
备注：把图中的关键文字和数字完整写出来，多项内容用分号隔开
规则：看不清写“无”，不要编造；尽量保留原文中的数字和字母。
""".trimIndent()

    /** 类型判断失败或调用超时时的通用提示词（字段与解析器别名完全对齐） */
    val GENERIC_INSTRUCTION: String = """
这是密码保险箱里的一张图片（可能是账号密码截图、银行卡卡面、证件照片或需要记录的备注）。请提取图中能看清的信息，严格按下面格式逐行输出，每行“字段：值”，不要输出解释或 Markdown：
类型：账号 或 银行卡 或 证件 或其他
标题：简短名称（账号写网站/应用名，如 GitHub；银行卡写银行+卡种；证件写姓名+证件；其他写简短名称）。不要写“密码 / 账号 / 用户名”这些字段名
账号：登录用的邮箱、手机号或用户名（图中“帐户名称 / 账户名称 / 账号 / 用户名”的值）
密码：登录密码
网址：登录地址（图中“站点 / 登录地址 / 链接”的值）
银行：发卡银行名称
开户行：开户支行
卡号：银行卡号
持卡人：持卡人姓名
姓名：证件姓名
证件号：身份证号或证件号码
备注：其他信息
规则：看清哪一栏是账号、哪一栏是密码，不要把密码填到账号里；看不清或没有的字段写“无”，不要猜测，不要编造数字。
""".trimIndent()

    val REPAIR_INSTRUCTION: String = """
再看一遍这张图片，只读取“标题”和“账号”两项。严格输出两行，不要解释：
标题：网站或应用的名称（如 GitHub、微信）；如果是银行卡写银行名，证件写姓名
账号：图中“帐户名称 / 账户名称 / 账号 / 用户名 / 邮箱”一栏的值（没有就写“无”）
""".trimIndent()

    /** 按类型选择专用提示词；类型未知时退回通用提示词 */
    fun instructionFor(type: ItemType?): String = when (type) {
        ItemType.CARD -> CARD_INSTRUCTION
        ItemType.IDENTITY -> IDENTITY_INSTRUCTION
        ItemType.CUSTOM, ItemType.SECURE_NOTE -> NOTE_INSTRUCTION
        ItemType.PASSWORD -> PASSWORD_INSTRUCTION
        else -> GENERIC_INSTRUCTION
    }

    fun maxTokensFor(type: ItemType?): Int = when (type) {
        ItemType.CUSTOM, ItemType.SECURE_NOTE -> NOTE_MAX_TOKENS
        null -> NOTE_MAX_TOKENS
        else -> MAX_TOKENS
    }
}

/**
 * 宽松解析本地小模型输出的“字段：值”文本：
 * 兼容中英文冒号、常见别名（帐户名称/站点/登录密码等）、无说明文字的噪声与“无/未添加”占位值；
 * 标题若是“密码/账号”等字段标签会丢弃，改用网址域名或类型字段生成标题；
 * 解析不出时返回 hasUsefulInfo=false。
 */
object ItemExtractionParser {

    private val SPECIAL_TOKEN = Regex("<\\|[^|>]*\\|>")
    private val BULLET_PREFIX = Regex("^([-*•·]|\\d{1,2}[.、)）])\\s*")
    private val NONE_VALUES = setOf(
        "无", "没有", "空", "暂无", "未知", "不确定", "看不清", "看不到", "未识别", "不适用",
        "none", "null", "n/a", "na", "-", "—", "/", "无。",
        "未添加任何备注", "无备注", "没有备注", "暂无备注", "未填写", "未设置", "未添加"
    )
    private val NONE_PREFIX = listOf("未添加", "没有添加", "未填写", "未设置", "暂无")

    /** 这些词是字段标签或界面描述而不是标题：小模型常把“密码”“密码保险箱界面”当标题输出，必须丢弃后重新生成 */
    private val GENERIC_TITLES = setOf(
        "密码", "账号", "帐号", "账户", "帐户", "用户名", "登录名", "账号密码", "帐号密码",
        "个人信息", "信息", "资料", "网站", "网址", "链接", "应用", "标题", "名称", "内容",
        "图片", "截图", "未知", "其他", "其它", "笔记", "备注", "资料信息",
        "密码保险箱界面", "密码保险箱", "密码保险箱页面", "保险箱界面", "密码管理界面", "密码管理器",
        "账号密码界面", "账号详情", "账号界面", "个人信息界面", "登录界面", "登录页面", "登录页",
        "界面", "页面", "网页", "网页截图", "手机截图", "屏幕截图", "截图界面", "应用界面",
        "password", "account", "login", "username", "title", "name", "info", "information",
        "credential", "credentials", "note", "screenshot", "image"
    )

    /** 常见网站域名 → 可读名称（长后缀优先匹配） */
    private val SITE_NAMES: List<Pair<String, String>> = listOf(
        "github.com" to "GitHub",
        "gitee.com" to "Gitee",
        "gitlab.com" to "GitLab",
        "accounts.google.com" to "Google",
        "mail.google.com" to "Gmail",
        "google.com" to "Google",
        "gmail.com" to "Gmail",
        "mail.qq.com" to "QQ 邮箱",
        "wx.qq.com" to "微信",
        "qq.com" to "QQ",
        "weixin.qq.com" to "微信",
        "wechat.com" to "微信",
        "alipay.com" to "支付宝",
        "taobao.com" to "淘宝",
        "tmall.com" to "天猫",
        "jd.com" to "京东",
        "baidu.com" to "百度",
        "pan.baidu.com" to "百度网盘",
        "aliyundrive.com" to "阿里云盘",
        "alipan.com" to "阿里云盘",
        "pan.quark.cn" to "夸克网盘",
        "quark.cn" to "夸克",
        "123pan.com" to "123 云盘",
        "123pan.cn" to "123 云盘",
        "bilibili.com" to "哔哩哔哩",
        "douyin.com" to "抖音",
        "xiaohongshu.com" to "小红书",
        "weibo.com" to "微博",
        "zhihu.com" to "知乎",
        "wps.cn" to "WPS",
        "wps.com" to "WPS",
        "feishu.cn" to "飞书",
        "larksuite.com" to "飞书",
        "dingtalk.com" to "钉钉",
        "mail.163.com" to "网易邮箱",
        "163.com" to "网易",
        "126.com" to "126 邮箱",
        "sina.com.cn" to "新浪",
        "apple.com" to "Apple",
        "icloud.com" to "iCloud",
        "microsoft.com" to "Microsoft",
        "live.com" to "Microsoft",
        "outlook.com" to "Outlook",
        "netflix.com" to "Netflix",
        "steampowered.com" to "Steam",
        "steamcommunity.com" to "Steam",
        "amazon.cn" to "亚马逊",
        "amazon.com" to "亚马逊",
        "pinduoduo.com" to "拼多多",
        "yangkeduo.com" to "拼多多",
        "meituan.com" to "美团",
        "ctrip.com" to "携程",
        "12306.cn" to "铁路 12306"
    ).sortedByDescending { it.first.length }

    private val HOST_LIKE = Regex("^(https?://)?[a-z0-9-]+(\\.[a-z0-9-]+)+(/.*)?$", RegexOption.IGNORE_CASE)
    private val ID_PATTERN = Regex("\\d{17}[\\dX]|\\d{15}")

    /**
     * 解析模型输出。
     * @param forcedType 第一阶段判断出的图片类型；传入后以它为准（避免第二阶段输出类型漂移）
     */
    fun parse(raw: String, forcedType: ItemType? = null): ItemExtraction {
        val text = normalizeText(raw)
        if (text.isEmpty()) return ItemExtraction(type = forcedType ?: ItemType.PASSWORD)

        var typeRaw = ""
        var title = ""
        var account = ""
        var password = ""
        var url = ""
        var bankName = ""
        var branchName = ""
        var cardNumber = ""
        var cardHolder = ""
        var realName = ""
        var idNumber = ""
        var note = ""
        var lastKey = ""

        for (rawLine in text.lines()) {
            val line = rawLine.trim().replace(BULLET_PREFIX, "").trim()
            if (line.isEmpty()) continue
            val split = splitKeyValue(line)
            if (split == null) {
                // 多行备注：仅当上一条是“备注”且这一行不像结束语时续接
                if (lastKey == "备注" && !isNoteNoise(line)) {
                    val cont = cleanValue(line)
                    if (cont.isNotBlank()) note = if (note.isBlank()) cont else note + "\n" + cont
                }
                continue
            }
            val key = normalizeKey(split.first)
            val value = cleanValue(split.second)
            lastKey = key
            if (value.isBlank()) continue
            when (key) {
                "类型", "类别", "type" -> typeRaw = value
                "标题", "名称", "title", "name", "应用", "应用名称", "网站名称", "服务名" ->
                    title = title.ifBlank { value }
                "账号", "帐号", "用户名", "账户", "帐户", "帐户名称", "账户名称", "账号名称", "帐号名称",
                "登录账号", "登录名", "邮箱", "电子邮箱", "email", "e-mail", "username", "account",
                "accountname", "user", "login" -> account = account.ifBlank { value }
                "密码", "口令", "登录密码", "password", "pwd", "pass" -> password = password.ifBlank { value }
                "网址", "网站", "链接", "url", "website", "站点", "站点地址", "登录网址", "登录地址", "web" ->
                    url = url.ifBlank { value }
                "银行", "银行名称", "bank", "发卡行", "发卡银行" -> bankName = bankName.ifBlank { value }
                "开户行", "支行", "支行名称", "branch" -> branchName = branchName.ifBlank { value }
                "卡号", "银行卡号", "卡号码", "card", "cardnumber" -> cardNumber = cardNumber.ifBlank { value }
                "持卡人", "cardholder" -> cardHolder = cardHolder.ifBlank { value }
                "姓名", "真实姓名", "realname" -> realName = realName.ifBlank { value }
                "证件号", "身份证号", "身份证号码", "身份证", "idnumber", "id" ->
                    idNumber = idNumber.ifBlank { value }
                "备注", "说明", "note", "notes", "描述", "description" -> note = note.ifBlank { value }
            }
        }

        val explicitType = when {
            typeRaw.contains("银行卡") || typeRaw.contains("储蓄卡") || typeRaw.contains("信用卡") ||
                typeRaw.equals("卡", ignoreCase = true) -> ItemType.CARD
            typeRaw.contains("身份") || typeRaw.contains("证件") || typeRaw.contains("身份证") ||
                typeRaw.contains("护照") -> ItemType.IDENTITY
            typeRaw.contains("其他") || typeRaw.contains("其它") || typeRaw.contains("备注") ||
                typeRaw.contains("便签") || typeRaw.contains("笔记") -> ItemType.CUSTOM
            typeRaw.contains("账号") || typeRaw.contains("帐号") || typeRaw.contains("密码") ||
                typeRaw.contains("登录") || typeRaw.contains("账户") || typeRaw.contains("帐户") -> ItemType.PASSWORD
            else -> null
        }
        val effectiveType = forcedType ?: explicitType
        val cardDigits = extractCardNumber(cardNumber)
        // 只有明确是证件或未给类型时才在整段文字里找 18 位证件号，避免把 18 位银行卡号误当身份证号
        val allowTextId = effectiveType == null || effectiveType == ItemType.IDENTITY
        val idDigits = extractIdNumber(idNumber, if (allowTextId) text else "")
        val type = effectiveType ?: when {
            idDigits.isNotBlank() -> ItemType.IDENTITY
            cardDigits.isNotBlank() || bankName.isNotBlank() || cardHolder.isNotBlank() -> ItemType.CARD
            account.isNotBlank() || password.isNotBlank() || url.isNotBlank() -> ItemType.PASSWORD
            note.isNotBlank() -> ItemType.CUSTOM
            else -> ItemType.PASSWORD
        }

        var username = ""
        var finalCardNumber = cardDigits
        when (type) {
            ItemType.CARD -> if (finalCardNumber.isBlank()) finalCardNumber = extractCardNumber(account)
            ItemType.IDENTITY -> if (realName.isBlank()) realName = cardHolder
            ItemType.CUSTOM, ItemType.SECURE_NOTE -> Unit
            else -> {
                username = account
                if (url.isBlank() && looksLikeUrl(account)) {
                    url = account
                }
            }
        }
        if (type == ItemType.PASSWORD && password.isBlank()) {
            password = extractPasswordHint(text)
        }

        val finalTitle = buildTitle(
            type = type,
            rawTitle = title,
            url = url,
            bankName = bankName,
            realName = realName,
            username = username,
            password = password,
            note = note
        )

        return ItemExtraction(
            type = type,
            title = finalTitle,
            username = if (type == ItemType.PASSWORD) username.take(120) else "",
            password = if (type == ItemType.PASSWORD) password.take(200) else "",
            url = if (type == ItemType.PASSWORD) url.take(300) else "",
            bankName = if (type == ItemType.CARD) bankName.take(60) else "",
            branchName = if (type == ItemType.CARD) branchName.take(80) else "",
            cardNumber = if (type == ItemType.CARD) finalCardNumber.take(64) else "",
            cardHolder = if (type == ItemType.CARD) cardHolder.take(60) else "",
            realName = if (type == ItemType.IDENTITY) realName.take(60) else "",
            idNumber = if (type == ItemType.IDENTITY) idDigits.take(40) else "",
            note = note.take(500)
        )
    }

    /** 解析第一阶段的类型判断输出；无法判断时返回 null */
    fun parseType(raw: String): ItemType? {
        val t = normalizeText(raw).lowercase(Locale.ROOT)
        if (t.isBlank()) return null
        return when {
            t.contains("银行卡") || t.contains("信用卡") || t.contains("储蓄卡") ||
                t.contains("卡面") || t.contains("bank") -> ItemType.CARD
            t.contains("证件") || t.contains("身份证") || t.contains("护照") ||
                t.contains("驾照") || t.contains("identity") -> ItemType.IDENTITY
            t.contains("其他") || t.contains("其它") || t.contains("备注") ||
                t.contains("便签") || t.contains("笔记") || t.contains("note") || t.contains("other") ->
                ItemType.CUSTOM
            t.contains("账号") || t.contains("帐号") || t.contains("帐户") || t.contains("账户") ||
                t.contains("密码") || t.contains("登录") || t.contains("password") ||
                t.contains("account") || t.contains("login") -> ItemType.PASSWORD
            else -> null
        }
    }

    /**
     * 把“补读”结果合并回第一次提取：只更新标题、账号（必要时补网址）。
     * 补读出的账号为空/为“无”/仍等于密码时不采用；此时清空可疑账号，宁缺毋错。
     */
    fun applyRepair(base: ItemExtraction, raw: String): ItemExtraction {
        val text = normalizeText(raw)
        var title = ""
        var account = ""
        var url = ""
        for (rawLine in text.lines()) {
            val line = rawLine.trim().replace(BULLET_PREFIX, "").trim()
            val split = splitKeyValue(line) ?: continue
            val key = normalizeKey(split.first)
            val value = cleanValue(split.second)
            if (value.isBlank()) continue
            when (key) {
                "标题", "名称", "title", "name", "应用", "网站名称", "站点名称" -> title = title.ifBlank { value }
                "账号", "帐号", "用户名", "账户", "帐户", "帐户名称", "账户名称", "账号名称", "邮箱",
                "email", "username", "account", "user", "登录名" -> account = account.ifBlank { value }
                "网址", "网站", "链接", "url", "website", "站点" -> url = url.ifBlank { value }
            }
        }
        var updated = base
        val repairedTitle = sanitizeTitle(title)
        if (repairedTitle.isNotBlank()) updated = updated.copy(title = repairedTitle)
        if (updated.url.isBlank() && url.isNotBlank()) updated = updated.copy(url = url.take(300))
        val candidate = account.trim()
        if (candidate.isNotBlank() && candidate != base.password && !looksLikeUrl(candidate)) {
            updated = updated.copy(username = candidate.take(120), title = updated.title.ifBlank { repairedTitle })
        } else {
            updated = clearUncertainAccount(updated)
        }
        return updated
    }

    /** 账号仍与密码相同（补读失败/无结果）时清空账号，避免把密码当账号保存 */
    fun clearUncertainAccount(extraction: ItemExtraction): ItemExtraction =
        if (extraction.type == ItemType.PASSWORD && extraction.password.isNotBlank() &&
            extraction.username == extraction.password
        ) {
            extraction.copy(username = "")
        } else extraction

    /** 从网址/域名推断网站名：github.com → GitHub、weixin.qq.com → 微信 */
    fun titleFromUrl(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val withScheme = if (s.contains("://")) s else "https://$s"
        val host = runCatching { java.net.URI(withScheme).host }.getOrNull()
            ?.lowercase(Locale.ROOT)
            ?.removePrefix("www.")
            ?: s.substringAfter("://").substringBefore('/').substringBefore(':')
                .substringBefore('@').lowercase(Locale.ROOT).removePrefix("www.")
        if (host.isEmpty() || host == "localhost" || host.all { it.isDigit() || it == '.' }) return ""
        for ((site, name) in SITE_NAMES) {
            if (host == site || host.endsWith(".$site")) return name
        }
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size < 2) return ""
        val secondLevel = setOf("com", "net", "org", "gov", "edu", "co", "ac")
        val labelIndex = if (parts.size >= 3 && parts[parts.size - 2] in secondLevel && parts.last().length == 2) {
            parts.size - 3
        } else {
            parts.size - 2
        }
        val label = parts.getOrNull(labelIndex).orEmpty()
        if (label.isEmpty() || label.all { it.isDigit() }) return host
        return label.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    private fun buildTitle(
        type: ItemType,
        rawTitle: String,
        url: String,
        bankName: String,
        realName: String,
        username: String,
        password: String,
        note: String
    ): String {
        val cleaned = sanitizeTitle(rawTitle)
        val candidate = when {
            cleaned.isNotBlank() -> normalizeDomainTitle(cleaned)
            type == ItemType.PASSWORD && url.isNotBlank() -> titleFromUrl(url)
            else -> ""
        }
        if (candidate.isNotBlank()) return candidate.take(80)
        return when (type) {
            ItemType.CARD -> bankName.takeIf { it.isNotBlank() }?.let { "${it}银行卡" } ?: "银行卡"
            ItemType.IDENTITY -> realName.takeIf { it.isNotBlank() }?.let { "$it 证件" } ?: "身份信息"
            ItemType.CUSTOM, ItemType.SECURE_NOTE ->
                note.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(20) ?: "备注信息"
            else -> username.takeIf { it.isNotBlank() && it != password } ?: "账号信息"
        }.take(80)
    }

    /** 丢弃“密码/账号/用户名”等字段标签与“××界面/页面/截图”等界面描述；标题本身就是域名时转成网站名 */
    private fun sanitizeTitle(raw: String): String {
        var t = raw.trim().trim('“', '”', '"', '「', '」', '\'', '`').trim()
        if (t.isEmpty()) return ""
        val head = t.substringBefore('：').substringBefore(':').trim().lowercase(Locale.ROOT)
        val low = t.lowercase(Locale.ROOT)
        if (head in GENERIC_TITLES || low in GENERIC_TITLES) return ""
        if (t.length <= 16 && (t.endsWith("界面") || t.endsWith("页面") || t.endsWith("截图") || t.endsWith("页"))) return ""
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) {
            t = titleFromUrl(t).ifBlank { return "" }
        }
        return t
    }

    private fun normalizeDomainTitle(title: String): String {
        val t = title.trim()
        if (!HOST_LIKE.matches(t)) return t
        // 只有看起来像纯域名（无中文、无空格）时才做映射
        return titleFromUrl(t).ifBlank { t }
    }

    /** 拆出“字段：值”；无冒号或冒号在开头时返回 null */
    private fun splitKeyValue(line: String): Pair<String, String>? {
        val idxCn = line.indexOf('：')
        val idxEn = line.indexOf(':')
        val idx = when {
            idxCn >= 0 && idxEn >= 0 -> minOf(idxCn, idxEn)
            idxCn >= 0 -> idxCn
            idxEn >= 0 -> idxEn
            else -> -1
        }
        if (idx <= 0) return null
        return line.substring(0, idx) to line.substring(idx + 1)
    }

    private fun normalizeText(raw: String): String = SPECIAL_TOKEN.replace(raw, "")
        .replace("\uFEFF", "")
        .replace("\r\n", "\n").replace('\r', '\n')
        .trim()

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(" ", "").replace("_", "").trim('*', '#', '【', '】', '[', ']')

    private fun cleanValue(raw: String): String {
        var v = raw.trim()
        if (v.length >= 2) {
            val pairs = listOf('"' to '"', '“' to '”', '「' to '」', '《' to '》', '`' to '`', '\'' to '\'')
            for ((open, close) in pairs) {
                if (v.first() == open && v.last() == close) {
                    v = v.substring(1, v.length - 1).trim()
                    break
                }
            }
        }
        v = v.trimEnd('。', '；', ';', '，', ',')
        if (isNoneValue(v)) return ""
        return v
    }

    private fun isNoneValue(v: String): Boolean {
        val low = v.lowercase(Locale.ROOT).trimEnd('。', '.', '！', '!')
        if (low in NONE_VALUES) return true
        return v.length <= 12 && NONE_PREFIX.any { v.startsWith(it) }
    }

    private fun isNoteNoise(line: String): Boolean {
        val t = line.trim()
        return t.startsWith("希望") || t.startsWith("以上") || t.startsWith("注意：") ||
            t.startsWith("注：") || t.startsWith("说明：") || t.startsWith("输出：")
    }

    private fun extractCardNumber(raw: String): String {
        val cleaned = raw.replace(" ", "").replace("-", "")
        val digits = cleaned.filter { it.isDigit() }
        if (digits.length in 12..19) return digits
        return Regex("\\d{16,19}").find(raw.replace(" ", "").replace("-", ""))?.value.orEmpty()
    }

    private fun extractIdNumber(raw: String, fullText: String): String {
        fun normalize(s: String): String = s.replace(" ", "").uppercase(Locale.ROOT)
        val a = normalize(raw)
        if (ID_PATTERN.matches(a)) return a
        val fromRaw = ID_PATTERN.find(a)?.value
        if (fromRaw != null) return fromRaw
        return ID_PATTERN.find(normalize(fullText))?.value.orEmpty()
    }

    private fun looksLikeUrl(value: String): Boolean =
        value.startsWith("http://", true) || value.startsWith("https://", true) ||
            (value.contains('.') && !value.contains(' ') && !value.contains('@'))

    /**
     * 是否像真实网站地址（如 www.example.net、https://github.com/login），
     * 排除纯 IP（192.168.1.1）与本地地址，避免把路由器管理地址当成账号网址。
     */
    fun looksLikeSite(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.contains(' ')) return false
        val withScheme = if (s.contains("://")) s else "https://$s"
        val host = runCatching { java.net.URI(withScheme).host }.getOrNull()
            ?: s.substringAfter("://").substringBefore('/').substringBefore(':').substringBefore('?')
        val h = host.lowercase(Locale.ROOT).removePrefix("www.")
        if (h.isEmpty() || h.contains(' ') || h == "localhost") return false
        val labels = h.split('.').filter { it.isNotEmpty() }
        if (labels.size < 2) return false
        val tld = labels.last()
        return tld.length >= 2 && tld.all { it in 'a'..'z' }
    }

    fun looksLikeEmail(value: String): Boolean {
        val v = value.trim()
        val at = v.indexOf('@')
        if (at <= 0 || at != v.lastIndexOf('@')) return false
        val host = v.substring(at + 1)
        return host.contains('.') && !host.startsWith('.') && !host.endsWith('.') && !host.contains(' ')
    }

    /** 中国大陆 11 位手机号 */
    fun looksLikeMobile(value: String): Boolean =
        Regex("^1[3-9]\\d{9}$").matches(value.trim())

    private fun extractPasswordHint(text: String): String {
        val m = Regex("(?i)密码\\s*[:：]\\s*([^\\s，,。；;]+)").find(text) ?: return ""
        return cleanValue(m.groupValues[1])
    }
}
