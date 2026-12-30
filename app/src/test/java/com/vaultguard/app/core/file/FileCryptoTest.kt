package com.vaultguard.app.core.file

import com.vaultguard.app.core.crypto.AesGcmCipher
import com.vaultguard.app.core.crypto.VideoCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.AEADBadTagException

class FileCryptoTest {

    private val vmk = ByteArray(32) { (it + 7).toByte() }

    private fun tempFile(): File = File.createTempFile("siyu-file-test", ".enc")

    @Test
    fun encryptsToSyv1WithNamespacedAadAndDecryptsRoundTrip() {
        val fileId = "f-123"
        assertEquals("file:$fileId", FileCrypto.aadId(fileId))
        assertEquals(VideoCrypto.DEFAULT_CHUNK_SIZE, FileCrypto.CHUNK_SIZE)

        val chunk = 16 * 1024
        val plain = ByteArray(chunk * 2 + 777) { ((it * 13) % 251).toByte() }
        val target = tempFile()
        try {
            val meta = FileCrypto.encryptToFile(vmk, fileId, ByteArrayInputStream(plain), target, chunk)
            assertEquals(3, meta.chunkCount)
            assertEquals(plain.size.toLong(), meta.plaintextSize)
            assertEquals(meta.sealedFileSize, target.length())
            assertNotEquals(plain.toList(), target.readBytes().toList())

            // 流式解密得到原文
            val out = ByteArrayOutputStream()
            FileCrypto.decryptToStream(target, vmk, fileId, out)
            assertArrayEquals(plain, out.toByteArray())

            // 随机读取：开头 / 跨块边界 / 末尾
            FileCrypto.openReader(target, vmk, fileId).use { reader ->
                assertEquals(plain.size.toLong(), reader.size)
                val buf = ByteArray(64)
                for (offset in listOf(0L, chunk - 5L, chunk.toLong(), chunk * 2L + 3L)) {
                    val n = reader.read(offset, buf, 0, buf.size)
                    val expected = plain.copyOfRange(offset.toInt(), minOf(plain.size, offset.toInt() + buf.size))
                    assertEquals(expected.size, n)
                    assertArrayEquals(expected, buf.copyOf(n))
                }
                assertEquals(-1, reader.read(plain.size.toLong(), buf, 0, 1))
            }
        } finally {
            target.delete()
        }
    }

    @Test
    fun fileCiphertextIsIsolatedFromVideoNamespaceAndWrongKey() {
        val fileId = "same-id"
        val plain = "机密文件内容".repeat(200).toByteArray()
        val target = tempFile()
        try {
            FileCrypto.encryptToFile(vmk, fileId, ByteArrayInputStream(plain), target)

            // 同一 ID 直接当视频密文（无 "file:" 前缀）打不开
            try {
                VideoCrypto.openReader(target, vmk, fileId)
                fail("文件密文不能被当成视频密文解密")
            } catch (_: AEADBadTagException) {
                // expected
            }
            // 换密钥打不开
            try {
                FileCrypto.openReader(target, AesGcmCipher.randomBytes(32), fileId)
                fail("错误密钥必须被拒绝")
            } catch (_: AEADBadTagException) {
                // expected
            }
            // 换 fileId 打不开
            try {
                FileCrypto.openReader(target, vmk, "other-id")
                fail("fileId 必须绑定在 AAD 中")
            } catch (_: AEADBadTagException) {
                // expected
            }
            // 反之：视频密文也不能用文件命名空间打开
            val videoFile = tempFile()
            try {
                VideoCrypto.encryptToFile(vmk, fileId, ByteArrayInputStream(plain), videoFile)
                try {
                    FileCrypto.openReader(videoFile, vmk, fileId)
                    fail("视频密文不能被当成文件密文解密")
                } catch (_: AEADBadTagException) {
                    // expected
                }
            } finally {
                videoFile.delete()
            }
        } finally {
            target.delete()
        }
    }

    @Test
    fun emptyFileEncryptsAndDecryptsToEmpty() {
        val target = tempFile()
        try {
            val meta = FileCrypto.encryptToFile(vmk, "f-empty", ByteArrayInputStream(ByteArray(0)), target)
            assertEquals(0L, meta.plaintextSize)
            assertEquals(0, meta.chunkCount)
            assertTrue(target.length() > 0L)
            val out = ByteArrayOutputStream()
            FileCrypto.decryptToStream(target, vmk, "f-empty", out)
            assertEquals(0, out.size())
        } finally {
            target.delete()
        }
    }
}
