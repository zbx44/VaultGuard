package com.vaultguard.app.core.util

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.pow

/**
 * RFC 6238 TOTP 动态口令生成器。
 * 支持 SHA1 / SHA256 / SHA512、6 或 8 位、自定义周期，密钥为标准 Base32。
 */
object TotpGenerator {
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun generate(
        secretBase32: String,
        period: Int = 30,
        digits: Int = 6,
        algorithm: String = "SHA1",
        timeMillis: Long = System.currentTimeMillis()
    ): String? {
        val key = decodeBase32(secretBase32) ?: return null
        val safePeriod = period.coerceIn(15, 120)
        val safeDigits = digits.coerceIn(6, 8)
        val algo = when (algorithm.uppercase()) {
            "SHA256" -> "HmacSHA256"
            "SHA512" -> "HmacSHA512"
            else -> "HmacSHA1"
        }
        val counter = timeMillis / 1000L / safePeriod
        val message = ByteArray(8) { i ->
            (counter shr (56 - 8 * i)).toByte()
        }
        val mac = Mac.getInstance(algo).apply {
            init(SecretKeySpec(key, algo))
        }
        val hash = mac.doFinal(message)
        val offset = hash[hash.lastIndex].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val modulus = 10.0.pow(safeDigits).toLong()
        return (binary % modulus).toString().padStart(safeDigits, '0')
    }

    fun secondsRemaining(period: Int = 30, timeMillis: Long = System.currentTimeMillis()): Int {
        val safePeriod = period.coerceIn(15, 120)
        return (safePeriod - (timeMillis / 1000L % safePeriod)).toInt()
    }

    /** 宽松解析 Base32：忽略空格、连字符与填充符，大小写不敏感 */
    fun decodeBase32(input: String): ByteArray? {
        val cleaned = input.uppercase().filter { it != ' ' && it != '-' && it != '=' && it != '\n' }
        if (cleaned.isEmpty() || cleaned.any { it !in BASE32_ALPHABET }) return null
        var buffer = 0
        var bits = 0
        val out = ByteArray(cleaned.length * 5 / 8)
        var index = 0
        for (ch in cleaned) {
            buffer = (buffer shl 5) or BASE32_ALPHABET.indexOf(ch)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                if (index < out.size) {
                    out[index++] = (buffer shr bits).toByte()
                }
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        return if (index == 0) null else out.copyOf(index)
    }
}
