package com.vaultguard.app.core.util

import com.vaultguard.app.core.crypto.AesGcmCipher
import kotlin.math.log2

data class GeneratorOptions(
    val length: Int = PasswordTools.DEFAULT_GENERATOR_LENGTH,
    val upper: Boolean = true,
    val lower: Boolean = true,
    val digits: Boolean = true,
    val symbols: Boolean = true,
    val excludeAmbiguous: Boolean = true
)

/** 无取模偏差的安全随机下标 */
private fun secureIndex(bound: Int): Int {
    val limit = Int.MAX_VALUE - (Int.MAX_VALUE % bound)
    while (true) {
        val bytes = AesGcmCipher.randomBytes(4)
        val value = ((bytes[0].toInt() and 0x7F) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
        if (value < limit) return value % bound
    }
}

object PasswordTools {
    /** 主密码的最低长度要求 */
    const val MIN_MASTER_PASSWORD_LENGTH = 6

    /** 密码生成器：默认 10 位，可在 6~20 位之间调整 */
    const val DEFAULT_GENERATOR_LENGTH = 10
    const val MIN_GENERATOR_LENGTH = 6
    const val MAX_GENERATOR_LENGTH = 20

    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    private const val DIGITS = "0123456789"
    private const val SYMBOLS = "!@#$%^&*()-_=+[]{}:,.?/"
    private const val AMBIGUOUS = "O0Il1|`'\""

    /** 使用 SecureRandom 生成密码，并强制保证每个已勾选字符集至少出现一个字符 */
    fun generate(options: GeneratorOptions): String {
        val groups = buildList {
            if (options.upper) add(UPPER.filterOut(options.excludeAmbiguous))
            if (options.lower) add(LOWER.filterOut(options.excludeAmbiguous))
            if (options.digits) add(DIGITS.filterOut(options.excludeAmbiguous))
            if (options.symbols) add(SYMBOLS.filterOut(options.excludeAmbiguous))
        }
        require(groups.isNotEmpty()) { "至少选择一个字符集" }
        val length = options.length.coerceIn(MIN_GENERATOR_LENGTH, MAX_GENERATOR_LENGTH)
        require(length >= groups.size) { "密码长度过短" }
        val all = groups.joinToString("")
        val chars = groups.mapTo(mutableListOf()) { it[secureIndex(it.length)] }
        while (chars.size < length) {
            chars.add(all[secureIndex(all.length)])
        }
        for (i in chars.indices.reversed()) {
            val j = secureIndex(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        return chars.joinToString("")
    }

    private fun String.filterOut(exclude: Boolean): String =
        if (exclude) filter { it !in AMBIGUOUS } else this

    /** 是否满足主密码最低长度（6 位） */
    fun isAcceptableMasterPassword(password: CharSequence): Boolean =
        password.length >= MIN_MASTER_PASSWORD_LENGTH

    /** 主密码强度评估：仅作提示，不阻止创建；长度优先，给出明确改进建议 */
    fun assessMasterPassword(password: String): StrengthAssessment {
        if (!isAcceptableMasterPassword(password)) {
            return StrengthAssessment(Strength.WEAK, "主密码至少需要 $MIN_MASTER_PASSWORD_LENGTH 位")
        }
        val classes = listOf(
            Regex("[a-z]"), Regex("[A-Z]"), Regex("[0-9]"), Regex("[^a-zA-Z0-9]")
        ).count { it.containsMatchIn(password) }
        val entropy = password.length * log2(classes * 16.0)
        val repeated = Regex("(.)\\1{3,}").containsMatchIn(password)
        val common = listOf("password", "123456", "qwerty", "admin", "111111", "abc123", "iloveyou")
            .any { password.lowercase().contains(it) }
        return when {
            common || repeated -> StrengthAssessment(Strength.WEAK, "包含常见词或连续重复字符，请更换")
            entropy >= 90 && classes == 4 -> StrengthAssessment(Strength.STRONG, "强度高，适合作为主密码")
            entropy >= 65 -> StrengthAssessment(Strength.MEDIUM, "可用，建议加入更多字符类型或增加长度")
            else -> StrengthAssessment(Strength.WEAK, "建议增加长度并混合大小写、数字与符号")
        }
    }

    enum class Strength(val label: String) { WEAK("弱"), MEDIUM("中"), STRONG("强") }
    data class StrengthAssessment(val level: Strength, val hint: String)
}
