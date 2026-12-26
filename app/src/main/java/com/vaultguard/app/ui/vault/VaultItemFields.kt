package com.vaultguard.app.ui.vault

import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.VaultItem

/** 按条目类型动态生成的表单字段定义 */
data class FieldSpec(
    val key: String,
    val label: String,
    val value: String,
    val secret: Boolean = false,
    val multiline: Boolean = false,
    val choices: List<String> = emptyList(),
    val canGenerate: Boolean = false
)

fun fieldsFor(item: VaultItem): List<FieldSpec> = when (item.type) {
    ItemType.PASSWORD -> listOf(
        FieldSpec("username", "账号 / 用户名", item.username),
        FieldSpec("password", "密码", item.password, secret = true, canGenerate = true),
        FieldSpec("url", "网址", item.url),
        FieldSpec("note", "备注", item.note, multiline = true)
    )

    ItemType.CARD -> listOf(
        FieldSpec("bankName", "银行名称", item.bankName),
        FieldSpec("branchName", "开户行", item.branchName),
        FieldSpec("cardNumber", "账号 / 卡号", item.cardNumber),
        FieldSpec("password", "密码（取款 / 查询密码）", item.password, secret = true, canGenerate = true),
        FieldSpec("cardHolder", "持卡人", item.cardHolder),
        FieldSpec("note", "备注", item.note, multiline = true)
    )

    ItemType.IDENTITY -> listOf(
        FieldSpec("identityOwner", "归属", item.identityOwner, choices = listOf("本人", "他人")),
        FieldSpec("realName", "姓名", item.realName),
        FieldSpec("idNumber", "身份证号码", item.idNumber, secret = true),
        FieldSpec("note", "备注", item.note, multiline = true)
    )

    ItemType.OTP -> listOf(
        FieldSpec("otpIssuer", "服务商 / 发行方", item.otpIssuer),
        FieldSpec("otpAccount", "账号", item.otpAccount),
        FieldSpec("otpSecret", "动态口令密钥（Base32）", item.otpSecret, secret = true),
        FieldSpec("otpPeriod", "刷新周期（秒）", item.otpPeriod.toString(), choices = listOf("15", "30", "60")),
        FieldSpec("otpDigits", "口令位数", item.otpDigits.toString(), choices = listOf("6", "8")),
        FieldSpec("otpAlgorithm", "哈希算法", item.otpAlgorithm, choices = listOf("SHA1", "SHA256", "SHA512")),
        FieldSpec("note", "备注", item.note, multiline = true)
    )

    ItemType.CUSTOM, ItemType.SECURE_NOTE -> listOf(
        FieldSpec("note", "备注", item.note, multiline = true)
    )
}

fun updateField(item: VaultItem, key: String, value: String): VaultItem = when (key) {
    "username" -> item.copy(username = value)
    "password" -> item.copy(password = value)
    "url" -> item.copy(url = value)
    "note" -> item.copy(note = value)
    "bankName" -> item.copy(bankName = value)
    "branchName" -> item.copy(branchName = value)
    "cardNumber" -> item.copy(cardNumber = value)
    "cardHolder" -> item.copy(cardHolder = value)
    "identityOwner" -> item.copy(identityOwner = value)
    "realName" -> item.copy(realName = value)
    "idNumber" -> item.copy(idNumber = value)
    "otpIssuer" -> item.copy(otpIssuer = value)
    "otpAccount" -> item.copy(otpAccount = value)
    "otpSecret" -> item.copy(otpSecret = value)
    "otpPeriod" -> item.copy(otpPeriod = value.toIntOrNull()?.coerceIn(15, 120) ?: 30)
    "otpDigits" -> item.copy(otpDigits = value.toIntOrNull()?.coerceIn(6, 8) ?: 6)
    "otpAlgorithm" -> item.copy(otpAlgorithm = value)
    else -> item
}

/** 详情/编辑共用的搜索文本（仅内存匹配） */
fun searchableText(item: VaultItem): String = buildList {
    add(item.title)
    add(item.username)
    add(item.url)
    add(item.note)
    add(item.bankName)
    add(item.branchName)
    add(item.cardNumber)
    add(item.cardHolder)
    add(item.realName)
    add(item.idNumber)
    add(item.otpIssuer)
    add(item.otpAccount)
    addAll(item.customFields.map { it.label + " " + it.value })
}.joinToString(" ")
