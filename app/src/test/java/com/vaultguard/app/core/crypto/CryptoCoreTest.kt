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
import java.io.ByteArrayInputStream
import java.io.File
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
            GeneratorOptions(length = 20, upper = true, lower = true, digits = true, symbols = true)
        )
        assertEquals(20, pwd.length)
        assertTrue(pwd.any { it.isUpperCase() })
        assertTrue(pwd.any { it.isLowerCase() })
        assertTrue(pwd.any { it.isDigit() })
        assertTrue(pwd.any { it in "!@#$%^&*()-_=+[]{}:,.?/" })
    }

    @Test
    fun generatorDefaultsToTenAndClampsToSixToTwenty() {
        assertEquals(10, GeneratorOptions().length)
        assertEquals(10, PasswordTools.generate(GeneratorOptions()).length)
        assertEquals(6, PasswordTools.generate(GeneratorOptions(length = 3)).length)
        assertEquals(20, PasswordTools.generate(GeneratorOptions(length = 99)).length)
        // 默认 10 位且四类字符全开时，每类至少出现一次
        repeat(20) {
            val pwd = PasswordTools.generate(GeneratorOptions())
            assertEquals(10, pwd.length)
            assertTrue(pwd.any { it.isUpperCase() })
            assertTrue(pwd.any { it.isLowerCase() })
            assertTrue(pwd.any { it.isDigit() })
            assertTrue(pwd.any { it in "!@#$%^&*()-_=+[]{}:,.?/" })
        }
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
    fun mediaIndexRoundTripAndLegacyItemCompatibility() {        val vmk = AesGcmCipher.randomBytes(32)
        val index = MediaIndex(listOf(MediaEntry("m1", "IMG_2026.jpg", "image/jpeg", 98765L)))
        assertEquals(index, MediaCrypto.openIndex(vmk, MediaCrypto.sealIndex(vmk, index)))

        val legacy = """{"id":"abc","type":"PASSWORD","title":"t","username":"u","password":"p","url":"","note":"","customFields":[],"createdAt":1,"updatedAt":1}"""
        val item = VaultFile.JsonCodec.decodeFromString<VaultItem>(legacy)
        assertEquals("本人", item.identityOwner)
        assertEquals(30, item.otpPeriod)
    }

    @Test
    fun noteImageAadBindsItemAndImage() {
        val vmk = AesGcmCipher.randomBytes(32)
        val itemA = UUID.randomUUID().toString()
        val itemB = UUID.randomUUID().toString()
        val imageId = UUID.randomUUID().toString()
        val plain = ByteArray(4096) { (it % 251).toByte() }
        val sealed = MediaCrypto.sealNote(vmk, itemA, imageId, plain)
        assertArrayEquals(plain, MediaCrypto.openNote(vmk, itemA, imageId, sealed))
        // 换到另一条目、换图片 ID、或当作加密相册图片打开，均必须认证失败
        for (attempt in listOf<() -> Unit>(
            { MediaCrypto.openNote(vmk, itemB, imageId, sealed) },
            { MediaCrypto.openNote(vmk, itemA, UUID.randomUUID().toString(), sealed) },
            { MediaCrypto.open(vmk, imageId, sealed) }
        )) {
            try {
                attempt()
                fail("AAD mismatch must be rejected")
            } catch (_: AEADBadTagException) {
                // expected
            }
        }
    }

    @Test
    fun noteImageFieldsDefaultForLegacyData() {
        val legacyItem = """{"id":"abc","type":"CARD","title":"银行卡","bankName":"某银行"}"""
        val item = VaultFile.JsonCodec.decodeFromString<VaultItem>(legacyItem)
        assertTrue(item.noteImageIds.isEmpty())

        val legacyEntry = """{"id":"m1","name":"a.jpg","mime":"image/jpeg"}"""
        val entry = VaultFile.JsonCodec.decodeFromString<MediaEntry>(legacyEntry)
        assertEquals(null, entry.ownerItemId)
        assertFalse(entry.isNoteImage)

        val note = MediaEntry(
            id = "n1", name = "card.jpg", mime = "image/jpeg",
            ownerItemId = item.id
        )
        val roundTrip = VaultFile.JsonCodec.decodeFromString<MediaEntry>(
            VaultFile.JsonCodec.encodeToString(MediaEntry.serializer(), note)
        )
        assertEquals(note, roundTrip)
        assertTrue(roundTrip.isNoteImage)
        assertEquals(item.id, roundTrip.ownerItemId)
    }

    @Test
    fun otpTypeHiddenFromNewEntriesButLegacyStillDecodes() {
        val selectable = com.vaultguard.app.core.model.ItemType.SELECTABLE
        assertFalse(com.vaultguard.app.core.model.ItemType.OTP in selectable)
        assertTrue(com.vaultguard.app.core.model.ItemType.PASSWORD in selectable)
        assertTrue(com.vaultguard.app.core.model.ItemType.CARD in selectable)
        assertTrue(com.vaultguard.app.core.model.ItemType.IDENTITY in selectable)
        assertTrue(com.vaultguard.app.core.model.ItemType.CUSTOM in selectable)
        val legacyOtp = """{"id":"o1","type":"OTP","title":"旧动态口令","otpIssuer":"GitHub","otpSecret":"JBSWY3DPEHPK3PXP"}"""
        val item = VaultFile.JsonCodec.decodeFromString<VaultItem>(legacyOtp)
        assertEquals(com.vaultguard.app.core.model.ItemType.OTP, item.type)
        assertEquals("JBSWY3DPEHPK3PXP", item.otpSecret)
    }

    // ---------------- 视频分块加密（SYV1） ----------------

    private fun tempVideoFile(): File = File.createTempFile("siyu-video-test", ".enc")

    @Test
    fun legacyMediaEntryJsonDefaultsToImage() {
        val legacy = """{"id":"m1","name":"a.jpg","mime":"image/jpeg","size":1024,"addedAt":1}"""
        val entry = VaultFile.JsonCodec.decodeFromString<MediaEntry>(legacy)
        assertFalse(entry.isVideo)
        assertEquals(1024L, entry.size)
        assertEquals(0L, entry.durationMs)
        val video = MediaEntry(
            id = "v1", name = "clip.mp4", mime = "video/mp4", size = 5_000_000L,
            kind = com.vaultguard.app.core.model.MediaKind.VIDEO, durationMs = 61_000L,
            width = 1920, height = 1080
        )
        val roundTrip = VaultFile.JsonCodec.decodeFromString<MediaEntry>(
            VaultFile.JsonCodec.encodeToString(MediaEntry.serializer(), video)
        )
        assertEquals(video, roundTrip)
        assertTrue(roundTrip.isVideo)
    }

    @Test
    fun videoChunkedRoundTripSupportsRandomReadsAndSeek() {
        val vmk = AesGcmCipher.randomBytes(32)
        val id = UUID.randomUUID().toString()
        val chunkSize = 16 * 1024
        val plain = ByteArray(chunkSize * 2 + 12_345) { ((it * 31) % 251).toByte() }
        val file = tempVideoFile()
        try {
            val meta = VideoCrypto.encryptToFile(vmk, id, ByteArrayInputStream(plain), file, chunkSize)
            assertEquals(3, meta.chunkCount)
            assertEquals(plain.size.toLong(), meta.plaintextSize)
            assertEquals(meta.sealedFileSize, file.length())
            assertNotEquals(plain.toList(), file.readBytes().toList())

            VideoCrypto.openReader(file, vmk, id).use { reader ->
                assertEquals(plain.size.toLong(), reader.size)
                // 顺序读取（每次 5000 字节，跨越块边界）
                val buf = ByteArray(plain.size)
                var pos = 0
                while (pos < buf.size) {
                    val n = reader.read(pos.toLong(), buf, pos, 5000)
                    assertTrue(n > 0)
                    pos += n
                }
                assertArrayEquals(plain, buf)
                // 随机读取：起点、块边界、末尾
                for (offset in listOf(0L, 1L, chunkSize - 5L, chunkSize.toLong(), chunkSize * 2L - 3L, plain.size - 7L)) {
                    val len = 40
                    val out = ByteArray(len)
                    val n = reader.read(offset, out, 0, len)
                    val expected = plain.copyOfRange(offset.toInt(), minOf(plain.size, offset.toInt() + len))
                    assertEquals(expected.size, n)
                    assertArrayEquals(expected, out.copyOf(n))
                }
                assertEquals(-1, reader.read(plain.size.toLong(), ByteArray(16), 0, 16))
            }

            // 视频 ID 与密钥都绑定在认证中：换 ID 或换密钥都打不开
            try {
                VideoCrypto.openReader(file, vmk, "another-video-id")
                fail("video id 必须绑定在 AAD 中")
            } catch (_: AEADBadTagException) {
                // expected
            }
            try {
                VideoCrypto.openReader(file, AesGcmCipher.randomBytes(32), id)
                fail("错误密钥必须被拒绝")
            } catch (_: AEADBadTagException) {
                // expected
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun videoCiphertextRejectsTamperReorderAndTruncation() {
        val vmk = AesGcmCipher.randomBytes(32)
        val id = UUID.randomUUID().toString()
        val chunkSize = 16 * 1024
        val plain = ByteArray(chunkSize * 2 + 100) { (it % 199).toByte() }
        val file = tempVideoFile()
        try {
            val meta = VideoCrypto.encryptToFile(vmk, id, ByteArrayInputStream(plain), file, chunkSize)
            assertEquals(3, meta.chunkCount)
            val original = file.readBytes()

            // 1) 改动某一块密文：读取该块时应认证失败
            val tampered = original.copyOf()
            val record0CipherByte = VideoCrypto.HEADER_BYTES + 12 + 100
            tampered[record0CipherByte] = (tampered[record0CipherByte].toInt() xor 0x01).toByte()
            val f1 = tempVideoFile()
            try {
                f1.writeBytes(tampered)
                VideoCrypto.openReader(f1, vmk, id).use { reader ->
                    try {
                        reader.read(0L, ByteArray(64), 0, 64)
                        fail("被篡改的块必须拒绝")
                    } catch (_: AEADBadTagException) {
                        // expected
                    }
                }
            } finally {
                f1.delete()
            }

            // 2) 交换第 0 块与第 1 块记录：块序号绑定在 AAD 中，必须失败
            val recordSize = chunkSize + VideoCrypto.RECORD_OVERHEAD
            assertTrue(original.size >= VideoCrypto.HEADER_BYTES + recordSize * 2)
            val swapped = original.copyOf()
            System.arraycopy(
                original, VideoCrypto.HEADER_BYTES,
                swapped, VideoCrypto.HEADER_BYTES + recordSize, recordSize
            )
            System.arraycopy(
                original, VideoCrypto.HEADER_BYTES + recordSize,
                swapped, VideoCrypto.HEADER_BYTES, recordSize
            )
            val f2 = tempVideoFile()
            try {
                f2.writeBytes(swapped)
                VideoCrypto.openReader(f2, vmk, id).use { reader ->
                    try {
                        reader.read(0L, ByteArray(64), 0, 64)
                        fail("重排的块必须拒绝")
                    } catch (_: AEADBadTagException) {
                        // expected
                    }
                }
            } finally {
                f2.delete()
            }

            // 3) 截断文件：读取时立即发现长度不一致
            val f3 = tempVideoFile()
            try {
                f3.writeBytes(original.copyOf(original.size - 1))
                try {
                    VideoCrypto.openReader(f3, vmk, id).close()
                    fail("截断的密文必须拒绝")
                } catch (_: VideoFormatException) {
                    // expected
                }
            } finally {
                f3.delete()
            }

            // 4) 篡改头部 salt：头部元数据认证失败
            val badSalt = original.copyOf()
            badSalt[9] = (badSalt[9].toInt() xor 0xFF).toByte()
            val f4 = tempVideoFile()
            try {
                f4.writeBytes(badSalt)
                try {
                    VideoCrypto.openReader(f4, vmk, id).close()
                    fail("头部 salt 被篡改必须拒绝")
                } catch (_: AEADBadTagException) {
                    // expected
                }
            } finally {
                f4.delete()
            }

            // 5) 尾部追加垃圾数据：长度校验拒绝
            val f5 = tempVideoFile()
            try {
                f5.writeBytes(original + byteArrayOf(1, 2, 3))
                try {
                    VideoCrypto.openReader(f5, vmk, id).close()
                    fail("尾部被追加数据必须拒绝")
                } catch (_: VideoFormatException) {
                    // expected
                }
            } finally {
                f5.delete()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun videoEmptyPayloadAndThumbAad() {
        val vmk = AesGcmCipher.randomBytes(32)
        val id = UUID.randomUUID().toString()
        val file = tempVideoFile()
        try {
            val meta = VideoCrypto.encryptToFile(vmk, id, ByteArrayInputStream(ByteArray(0)), file)
            assertEquals(0, meta.chunkCount)
            assertEquals(0L, meta.plaintextSize)
            assertEquals(VideoCrypto.HEADER_BYTES.toLong(), file.length())
            VideoCrypto.openReader(file, vmk, id).use { reader ->
                assertEquals(-1, reader.read(0L, ByteArray(8), 0, 8))
            }
        } finally {
            file.delete()
        }

        val thumb = ByteArray(256) { it.toByte() }
        val sealed = MediaCrypto.sealThumb(vmk, id, thumb)
        assertArrayEquals(thumb, MediaCrypto.openThumb(vmk, id, sealed))
        try {
            MediaCrypto.openThumb(vmk, "other-id", sealed)
            fail("缩略图 AAD 必须绑定视频 ID")
        } catch (_: AEADBadTagException) {
            // expected
        }
    }
}
