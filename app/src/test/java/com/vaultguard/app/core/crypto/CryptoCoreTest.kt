package com.vaultguard.app.core.crypto

import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaIndex
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.util.GeneratorOptions
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.core.util.TotpGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID
import javax.crypto.AEADBadTagException

class CryptoCoreTest {

    @Test
    fun pbkdf2DerivesStableKeyAndWipesSpec() {
        val salt = AesGcmCipher.randomBytes(CryptoConstants.SALT_BYTES)
        val password = "correct horse battery staple 2026".toCharArray()
        val k1 = KeyDerivation.derive(password, salt, 100_000)
        val k2 = KeyDerivation.derive(password, salt, 100_000)
        val k3 = KeyDerivation.derive("wrong password 2026".toCharArray(), salt, 100_000)
        assertEquals(32, k1.size)
        assertArrayEquals(k1, k2)
        assertNotEquals(k1.asList(), k3.asList())
    }

    @Test
    fun aesGcmRoundTripWithAad() {
        val key = AesGcmCipher.randomBytes(32)
        val aad = "vaultguard:item:v1:abc".toByteArray()
        val plain = "账号=alice\n密码=S3cr3t!".toByteArray()
        val sealed = AesGcmCipher.encrypt(key, plain, aad)
        assertArrayEquals(plain, AesGcmCipher.decrypt(key, sealed, aad))
        assertNotEquals(plain.asList(), sealed.ciphertext.fromBase64().asList())
    }

    @Test(expected = AEADBadTagException::class)
    fun aesGcmRejectsTamperedCiphertext() {
        val key = AesGcmCipher.randomBytes(32)
        val aad = "aad".toByteArray()
        val sealed = AesGcmCipher.encrypt(key, "secret".toByteArray(), aad)
        val bytes = sealed.ciphertext.fromBase64()
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        AesGcmCipher.decrypt(key, sealed.copy(ciphertext = bytes.toBase64()), aad)
    }

    @Test(expected = AEADBadTagException::class)
    fun aesGcmRejectsWrongAad() {
        val key = AesGcmCipher.randomBytes(32)
        val sealed = AesGcmCipher.encrypt(key, "secret".toByteArray(), "aad-1".toByteArray())
        AesGcmCipher.decrypt(key, sealed, "aad-2".toByteArray())
    }

    @Test
    fun vaultFileJsonRoundTrip() {
        val file = VaultFile(
            kdf = KdfParams(salt = AesGcmCipher.randomBytes(16).toBase64()),
            wrappedMasterKey = SealedBlob(
                iv = AesGcmCipher.randomBytes(12).toBase64(),
                ciphertext = AesGcmCipher.randomBytes(48).toBase64()
            )
        )
        val json = VaultFile.toJson(file)
        assertEquals(file, VaultFile.fromJson(json))
        assertTrue(!json.contains("password"))
    }

    @Test
    fun generatorRespectsOptionsAndLength() {
        val pwd = PasswordTools.generate(
            GeneratorOptions(length = 24, upper = true, lower = true, digits = true, symbols = true)
        )
        assertEquals(24, pwd.length)
        assertTrue(pwd.any { it.isUpperCase() })
        assertTrue(pwd.any { it.isLowerCase() })
        assertTrue(pwd.any { it.isDigit() })
        assertTrue(pwd.any { it in "!@#$%^&*()-_=+[]{}:,.?/" })
    }

    @Test
    fun masterPasswordStrengthChecks() {
        assertEquals(
            PasswordTools.Strength.WEAK,
            PasswordTools.assessMasterPassword("123456").level
        )
        assertEquals(
            PasswordTools.Strength.STRONG,
            PasswordTools.assessMasterPassword("K7#mQ2!vX9@pL4&nR8wZ").level
        )
    }

    @Test
    fun masterPasswordOnlyNeedsSixCharacters() {
        assertTrue(PasswordTools.isAcceptableMasterPassword("123456"))
        assertTrue(PasswordTools.isAcceptableMasterPassword("abcdef"))
        assertTrue(PasswordTools.isAcceptableMasterPassword("K7#mQ2!vX9@pL4&nR8wZ"))
        assertFalse(PasswordTools.isAcceptableMasterPassword(""))
        assertFalse(PasswordTools.isAcceptableMasterPassword("12345"))
        assertFalse(PasswordTools.isAcceptableMasterPassword("abcde"))
        // 6 位纯数字虽然偏弱，但按新规则允许创建；强度提示仍保留
        assertEquals(PasswordTools.Strength.WEAK, PasswordTools.assessMasterPassword("123456").level)
        assertTrue(PasswordTools.assessMasterPassword("abc123").hint.isNotBlank())
    }

    @Test
    fun legacyBiometricFieldsAreIgnoredAndDropped() {
        val legacy = """
            {"format":"vaultguard.encrypted.v1","version":1,
             "kdf":{"algorithm":"PBKDF2WithHmacSHA256","iterations":600000,"salt":"AAAA"},
             "wrappedMasterKey":{"iv":"AAAA","ciphertext":"AAAA"},
             "biometricWrappedMasterKey":{"iv":"AAAA","ciphertext":"AAAA"},
             "biometricMode":"compat","items":[],"failedAttempts":0,"lockedUntil":0,"updatedAt":1}
        """.trimIndent()
        val parsed = VaultFile.fromJson(legacy)
        assertEquals(0, parsed.items.size)
        val rewritten = VaultFile.toJson(parsed)
        assertFalse(rewritten.contains("biometric"))
        assertEquals(parsed, VaultFile.fromJson(rewritten))
    }

    @Test
    fun totpMatchesRfc6238Vectors() {
        // RFC 6238 Appendix B: Base32("12345678901234567890"), SHA1, 30s, 8 digits
        val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        assertEquals("94287082", TotpGenerator.generate(secret, 30, 8, "SHA1", 59_000L))
        assertEquals("07081804", TotpGenerator.generate(secret, 30, 8, "SHA1", 1_111_111_109_000L))
        assertEquals("14050471", TotpGenerator.generate(secret, 30, 8, "SHA1", 1_111_111_111_000L))
        assertEquals("89005924", TotpGenerator.generate(secret, 30, 8, "SHA1", 1_234_567_890_000L))
        assertEquals("69279037", TotpGenerator.generate(secret, 30, 8, "SHA1", 2_000_000_000_000L))
    }

    @Test
    fun totpRejectsInvalidBase32AndRespectsSixDigits() {
        assertEquals(null, TotpGenerator.generate("not-valid-base32!!!", 30, 6, "SHA1", 59_000L))
        val code = TotpGenerator.generate(
            "gezd gnbv gy3t qojq gezd gnbv gy3t qojq", 30, 6, "SHA1", 59_000L
        )
        assertEquals("287082", code)
        assertEquals(1, TotpGenerator.secondsRemaining(30, 29_000L))
    }

    @Test
    fun mediaEncryptionRoundTripAndAadBinding() {
        val vmk = AesGcmCipher.randomBytes(32)
        val id = UUID.randomUUID().toString()
        val image = ByteArray(4096) { (it % 251).toByte() }
        val sealed = MediaCrypto.seal(vmk, id, image)
        assertArrayEquals(image, MediaCrypto.open(vmk, id, sealed))
        try {
            MediaCrypto.open(vmk, "another-image-id", sealed)
            fail("AAD mismatch must be rejected")
        } catch (_: AEADBadTagException) {
            // expected
        }
    }

    @Test
    fun mediaIndexRoundTripAndLegacyItemCompatibility() {
        val vmk = AesGcmCipher.randomBytes(32)
        val index = MediaIndex(listOf(MediaEntry("m1", "IMG_2026.jpg", "image/jpeg", 98765)))
        assertEquals(index, MediaCrypto.openIndex(vmk, MediaCrypto.sealIndex(vmk, index)))

        val legacy = """{"id":"abc","type":"PASSWORD","title":"t","username":"u","password":"p","url":"","note":"","customFields":[],"createdAt":1,"updatedAt":1}"""
        val item = VaultFile.JsonCodec.decodeFromString<VaultItem>(legacy)
        assertEquals("本人", item.identityOwner)
        assertEquals(30, item.otpPeriod)
    }
}
