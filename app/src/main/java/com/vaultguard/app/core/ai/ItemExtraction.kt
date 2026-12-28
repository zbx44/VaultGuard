package com.vaultguard.app.core.ai

import com.vaultguard.app.core.model.ItemType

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

    /** 标题为空时按类型与字段生成可读标题 */
    fun suggestedTitle(): String = title.ifBlank {
        when (type) {
            ItemType.CARD -> bankName.takeIf { it.isNotBlank() }?.let { "${it}银行卡" } ?: "银行卡"
            ItemType.IDENTITY -> realName.takeIf { it.isNotBlank() }?.let { "$it 证件" } ?: "身份信息"
            ItemType.PASSWORD -> username.ifBlank { "账号信息" }
            else -> "图片识别条目"
        }.take(80)
    }
}

/** 图片 → 条目字段提取提示词（本地 Qwen3.5 多模态，输出“字段：值”逐行文本） */
object ItemExtractionPrompts {
    const val MAX_TOKENS = 320

    val INSTRUCTION: String = """
这是密码保险箱里的一张图片（可能是账号密码截图、银行卡卡面或证件照片）。请提取图中能看清的信息，严格按下面格式逐行输出，每行“字段：值”，不要输出解释或 Markdown：
类型：账号 或 银行卡 或 证件 或其他
标题：简短名称，如“招商银行储蓄卡”“微信”
账号：...
密码：...
网址：...
银行：...
开户行：...
卡号：...
持卡人：...
姓名：...
证件号：...
备注：...
看不清或没有的字段写：无。不要猜测，不要编造数字。
""".trimIndent()
}

/**
 * 宽松解析本地小模型输出的“字段：值”文本：
 * 兼容中英文冒号、常见别名、无说明文字的噪声与“无/不确定”占位值；解析不出时返回 hasUsefulInfo=false。
 */
object ItemExtractionParser {

    private val SPECIAL_TOKEN = Regex("<\\|[^|>]*\\|>")
    private val BULLET_PREFIX = Regex("^([-*•·]|\\d{1,2}[.、)）])\\s*")
    private val NONE_VALUES = setOf(
        "无", "没有", "空", "暂无", "未知", "不确定", "看不清", "看不到", "未识别", "不适用",
        "none", "null", "n/a", "na", "-", "—", "/", "无。"
    )

    fun parse(raw: String): ItemExtraction {
        val text = SPECIAL_TOKEN.replace(raw, "")
            .replace("", "")
            .replace("\r\n", "\n").replace('\r', '\n')
            .trim()
        if (text.isEmpty()) return ItemExtraction()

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

        for (rawLine in text.lines()) {
            val line = rawLine.trim().replace(BULLET_PREFIX, "").trim()
            if (line.isEmpty()) continue
            val idxCn = line.indexOf('：')
            val idxEn = line.indexOf(':')
            val idx = when {
                idxCn >= 0 && idxEn >= 0 -> minOf(idxCn, idxEn)
                idxCn >= 0 -> idxCn
                idxEn >= 0 -> idxEn
                else -> -1
            }
            if (idx <= 0) continue
            val key = normalizeKey(line.substring(0, idx))
            val value = cleanValue(line.substring(idx + 1))
            if (value.isBlank()) continue
            when (key) {
                "类型", "类别", "type" -> typeRaw = value
                "标题", "名称", "title", "name", "应用", "网站名称" -> title = title.ifBlank { value }
                "账号", "帐号", "用户名", "账户", "username", "account", "user", "登录名" ->
                    account = account.ifBlank { value }
                "密码", "口令", "password", "pwd", "pass" -> password = password.ifBlank { value }
                "网址", "网站", "链接", "url", "website" -> url = url.ifBlank { value }
                "银行", "银行名称", "bank", "发卡行" -> bankName = bankName.ifBlank { value }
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
            typeRaw.contains("身份") || typeRaw.contains("证件") || typeRaw.contains("身份证") -> ItemType.IDENTITY
            typeRaw.contains("账号") || typeRaw.contains("密码") || typeRaw.contains("登录") ||
                typeRaw.contains("账户") -> ItemType.PASSWORD
            else -> null
        }
        val cardDigits = extractCardNumber(cardNumber)
        // 只有明确是证件/未给类型时才在整段文字里找 18 位证件号，避免把 18 位银行卡号误当身份证号
        val idDigits = extractIdNumber(idNumber, if (explicitType == null || explicitType == ItemType.IDENTITY) text else "")
        val type = explicitType ?: when {
            idDigits.isNotBlank() -> ItemType.IDENTITY
            cardDigits.isNotBlank() || bankName.isNotBlank() || cardHolder.isNotBlank() -> ItemType.CARD
            account.isNotBlank() || password.isNotBlank() || url.isNotBlank() -> ItemType.PASSWORD
            else -> ItemType.PASSWORD
        }

        var username = ""
        var finalCardNumber = cardDigits
        when (type) {
            ItemType.CARD -> if (finalCardNumber.isBlank()) finalCardNumber = extractCardNumber(account)
            ItemType.IDENTITY -> {
                if (realName.isBlank()) realName = cardHolder
            }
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
        // 标题兜底
        val finalTitle = title.ifBlank {
            when (type) {
                ItemType.CARD -> bankName.takeIf { it.isNotBlank() }?.let { "${it}银行卡" } ?: "银行卡"
                ItemType.IDENTITY -> realName.takeIf { it.isNotBlank() }?.let { "$it 证件" } ?: "身份信息"
                else -> username.ifBlank { "账号信息" }
            }
        }.take(80)

        return ItemExtraction(
            type = type,
            title = finalTitle,
            username = username.take(120),
            password = password.take(200),
            url = url.take(300),
            bankName = bankName.take(60),
            branchName = branchName.take(80),
            cardNumber = finalCardNumber.take(64),
            cardHolder = cardHolder.take(60),
            realName = realName.take(60),
            idNumber = idDigits.take(40),
            note = note.take(500)
        )
    }

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase().replace(" ", "").replace("_", "").trim('*', '#', '【', '】', '[', ']')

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
        if (v.lowercase() in NONE_VALUES) return ""
        return v
    }

    private fun extractCardNumber(raw: String): String {
        val cleaned = raw.replace(" ", "").replace("-", "")
        val digits = cleaned.filter { it.isDigit() }
        if (digits.length in 12..19) return digits
        return Regex("\\d{16,19}").find(raw.replace(" ", "").replace("-", ""))?.value.orEmpty()
    }

    private fun extractIdNumber(raw: String, fullText: String): String {
        fun normalize(s: String): String = s.replace(" ", "").uppercase()
        val a = normalize(raw)
        if (ID_PATTERN.matches(a)) return a
        val fromRaw = ID_PATTERN.find(a)?.value
        if (fromRaw != null) return fromRaw
        return ID_PATTERN.find(normalize(fullText))?.value.orEmpty()
    }

    private fun looksLikeUrl(value: String): Boolean =
        value.startsWith("http://", true) || value.startsWith("https://", true) ||
            (value.contains('.') && !value.contains(' ') && !value.contains('@'))

    private fun extractPasswordHint(text: String): String {
        val m = Regex("(?i)密码\\s*[:：]\\s*([^\\s，,。；;]+)").find(text) ?: return ""
        return cleanValue(m.groupValues[1])
    }

    private val ID_PATTERN = Regex("\\d{17}[\\dX]|\\d{15}")
}
