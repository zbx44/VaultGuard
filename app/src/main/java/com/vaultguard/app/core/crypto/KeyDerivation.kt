package com.vaultguard.app.core.crypto

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 从主密码派生 256 位 KEK（Key Encryption Key）。
 * 使用 PBKDF2-HMAC-SHA256（Android 8+ 与 JDK 原生支持，无第三方加密依赖），
 * 主密码本身绝不保存、绝不写入磁盘或日志。
 */
object KeyDerivation {
    fun derive(password: CharArray, salt: ByteArray, iterations: Int = CryptoConstants.KDF_ITERATIONS): ByteArray {
        require(password.isNotEmpty()) { "Password must not be empty" }
        require(salt.size == CryptoConstants.SALT_BYTES) { "Invalid salt length" }
        require(iterations >= 100_000) { "Iterations too low" }
        val spec = PBEKeySpec(password, salt, iterations, CryptoConstants.MASTER_KEY_BYTES * 8)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
