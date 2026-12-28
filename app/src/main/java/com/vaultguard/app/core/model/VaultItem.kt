package com.vaultguard.app.core.model

import kotlinx.serialization.Serializable
import java.util.UUID

/** 条目类型：后续扩展只需在此追加枚举值并在 UI 注册对应表单，密文格式无需变更 */
@Serializable
enum class ItemType(val displayName: String, val selectable: Boolean = true) {
    PASSWORD("账号密码"),
    /** 安全笔记暂不开放入口；保留枚举值以兼容历史加密备份 */
    SECURE_NOTE("安全笔记", false),
    CARD("银行卡"),
    IDENTITY("身份信息"),
    /** 新建入口隐藏（用户 2026-12-27 确认暂不需要动态口令）；底层生成与旧条目仍保留 */
    OTP("动态口令", false),
    CUSTOM("自定义");

    companion object {
        val SELECTABLE: List<ItemType> = entries.filter { it.selectable }
    }
}

@Serializable
enum class FieldKind { TEXT, SECRET, URL }

@Serializable
data class CustomField(
    val label: String,
    val value: String,
    val kind: FieldKind = FieldKind.TEXT
)

/**
 * 一条保险箱记录。所有字段（含标题）在落盘前整体作为明文经 AES-256-GCM 加密，
 * 磁盘上只能看到随机 UUID 与密文，看不到标题、类型或数量以外的任何语义信息。
 *
 * 新增的类型专用字段均带默认值，旧版本密文可无损读取。
 */
@Serializable
data class VaultItem(
    val id: String = UUID.randomUUID().toString(),
    val type: ItemType = ItemType.PASSWORD,
    val title: String = "",
    val username: String = "",
    val password: String = "",
    val url: String = "",
    val note: String = "",
    // 银行卡
    val bankName: String = "",
    val branchName: String = "",
    val cardNumber: String = "",
    val cardHolder: String = "",
    // 身份信息（本人 / 他人）
    val identityOwner: String = "本人",
    val realName: String = "",
    val idNumber: String = "",
    // 动态口令（RFC 6238 TOTP）
    val otpIssuer: String = "",
    val otpAccount: String = "",
    val otpSecret: String = "",
    val otpPeriod: Int = 30,
    val otpDigits: Int = 6,
    val otpAlgorithm: String = "SHA1",
    val customFields: List<CustomField> = emptyList(),
    /** 条目标签（供 search_accounts 按标签过滤；默认空，旧密文可无损读取） */
    val tags: List<String> = emptyList(),
    /** 绑定到本条目的加密图片备注 ID（密文存于媒体目录，归属关系仅在密文条目中可见） */
    val noteImageIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val subtitle: String
        get() = when (type) {
            ItemType.SECURE_NOTE -> "安全笔记"
            ItemType.CARD -> buildList {
                if (bankName.isNotBlank()) add(bankName)
                val tail = cardNumber.takeLast(4)
                if (tail.isNotBlank()) add("尾号 $tail")
            }.joinToString(" · ").ifBlank { "银行卡" }
            ItemType.IDENTITY -> buildList {
                if (identityOwner.isNotBlank()) add(identityOwner)
                if (realName.isNotBlank()) add(realName)
            }.joinToString(" · ").ifBlank { "身份信息" }
            ItemType.OTP -> otpIssuer.ifBlank { otpAccount.ifBlank { "动态口令" } }
            ItemType.CUSTOM -> "自定义"
            else -> username.ifBlank { url.ifBlank { "无附加信息" } }
        }
}
