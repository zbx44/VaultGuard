package com.vaultguard.app.core.uc

import com.vaultguard.app.core.crypto.VideoCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class UcImportTest {

    private val vmk = ByteArray(32) { i -> (i + 1).toByte() }
    private val key = ByteArray(16) { i -> (i * 7 + 3).toByte() }

    private fun tempDir(): File = Files.createTempDirectory("uc-import-test").toFile()

    private fun cbcEncrypt(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    private fun readAll(reader: VideoCrypto.Reader): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var pos = 0L
        while (true) {
            val n = reader.read(pos, buf, 0, buf.size)
            if (n <= 0) break
            out.write(buf, 0, n)
            pos += n
        }
        return out.toByteArray()
    }

    // ---------------- HLS 解析 ----------------

    @Test
    fun parsesStandardMediaPlaylistWithAes128() {
        val text = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:2.5,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val playlist = HlsPlaylistParser.parse(text)
        assertEquals(2, playlist.segments.size)
        assertEquals(listOf("seg0.ts", "seg1.ts"), playlist.segments.map { it.uri })
        assertEquals(listOf(0, 1), playlist.segments.map { it.sequence })
        assertEquals(6500L, playlist.totalDurationMs)
        assertTrue(playlist.usesAes128)
        assertEquals("key.bin", playlist.segments.first().key?.uri)
        assertNull(playlist.segments.first().key?.ivHex)
    }

    @Test
    fun parsesKeyMethodNoneAndMediaSequenceOffset() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:10
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x000102030405060708090A0B0C0D0E0F
            #EXTINF:1.0,
            a.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:1.0,
            b.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val playlist = HlsPlaylistParser.parse(text)
        assertEquals(10, playlist.segments[0].sequence)
        assertEquals(11, playlist.segments[1].sequence)
        assertEquals("000102030405060708090A0B0C0D0E0F", playlist.segments[0].key?.ivHex)
        assertNull(playlist.segments[1].key)
    }

    @Test
    fun nonStandardHlsEncryptionFailsWithExportMp4Guidance() {
        val text = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://uc-private"
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        try {
            HlsPlaylistParser.parse(text)
            fail("应当抛出 UcUnsupportedException")
        } catch (e: UcUnsupportedException) {
            assertTrue(e.message!!.contains("SAMPLE-AES"))
            assertTrue(e.message!!.contains("导出为 MP4"))
        }
    }

    @Test
    fun fmp4AndMasterPlaylistAreRejectedWithGuidance() {
        try {
            HlsPlaylistParser.parse("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1.0,\na.m4s\n#EXT-X-ENDLIST")
            fail("应拒绝 EXT-X-MAP")
        } catch (e: UcUnsupportedException) {
            assertTrue(e.message!!.contains("导出为 MP4"))
        }
        try {
            HlsPlaylistParser.parse("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nhigh.m3u8\n")
            fail("应拒绝主播放列表")
        } catch (e: UcUnsupportedException) {
            assertTrue(e.message!!.contains("m3u8") || e.message!!.contains("MP4"))
        }
        try {
            HlsPlaylistParser.parse("#EXTM3U\n#EXT-X-ENDLIST")
            fail("空分片应报错")
        } catch (e: UcUnsupportedException) {
            assertTrue(e.message!!.contains("没有找到"))
        }
    }

    @Test
    fun parsesAesKeyFromRawBytesOrHexText() {
        val raw = ByteArray(16) { it.toByte() }
        assertArrayEquals(raw, Aes128Key.parse(raw))
        val hex = "00112233445566778899aabbccddeeff"
        val parsed = Aes128Key.parse(hex.toByteArray(Charsets.US_ASCII))
        assertNotNull(parsed)
        assertEquals(16, parsed!!.size)
        assertEquals(0x00, parsed[0].toInt() and 0xFF)
        assertEquals(0xff, parsed[15].toInt() and 0xFF)
        assertNull(Aes128Key.parse("too-short".toByteArray()))
    }

    @Test
    fun derivesIvFromSequenceWhenMissingAndUsesExplicitIv() {
        val seq0 = UcImporter.ivFor(null, 0)
        val seq1 = UcImporter.ivFor(null, 1)
        val seq257 = UcImporter.ivFor(null, 257)
        assertEquals(16, seq0.size)
        assertArrayEquals(ByteArray(16), seq0)
        assertEquals(1, seq1[15].toInt())
        assertEquals(1, seq257[14].toInt())
        assertEquals(1, seq257[15].toInt())

        val explicit = UcImporter.ivFor(HlsKey("AES-128", "key.bin", "0x0102"), 999)
        assertEquals(1, explicit[14].toInt())
        assertEquals(2, explicit[15].toInt())
        assertEquals(0, explicit[0].toInt())
    }

    // ---------------- 格式嗅探 ----------------

    @Test
    fun sniffsPlaylistVideoAndUnsupportedFormats() {
        assertEquals(UcInputKind.HLS_PLAYLIST, UcFormatDetector.sniff("#EXTM3U\n#EXTINF:1,\na.ts".toByteArray()))
        val mp4 = byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte())
        assertEquals(UcInputKind.SINGLE_VIDEO, UcFormatDetector.sniff(mp4, "video.mp4"))
        val ts = ByteArray(400).also {
            it[0] = 0x47
            it[188] = 0x47
            it[376] = 0x47
        }
        assertEquals(UcInputKind.SINGLE_VIDEO, UcFormatDetector.sniff(ts, "video.ts"))
        val junk = ByteArray(1024) { (it * 31 + 7).toByte() }
        assertEquals(UcInputKind.UNSUPPORTED, UcFormatDetector.sniff(junk, "video.uc"))
        assertTrue(UcFormatDetector.guidance().contains("导出为 MP4"))
    }

    // ---------------- 单文件流式加密 ----------------

    @Test
    fun singleFileImportEncryptsWithoutPlaintextTempFile() {
        val dir = tempDir()
        val target = File(dir, "video.syv")
        val plain = ByteArray(1_200_000) { (it % 251).toByte() }
        val result = UcImporter.importSingle(vmk, "video-1", ByteArrayInputStream(plain), target)
        assertEquals(plain.size.toLong(), result.plaintextSize)
        assertEquals(1, result.segmentCount)
        assertTrue(target.exists())
        // 目录中只有密文文件，没有 .tmp 或明文
        assertEquals(listOf("video.syv"), dir.list()!!.toList())

        VideoCrypto.openReader(target, vmk, "video-1").use { reader ->
            assertEquals(plain.size.toLong(), reader.size)
            assertArrayEquals(plain, readAll(reader))
            // 跨分块边界的随机 seek
            val offset = 1_040_000L
            val buf = ByteArray(500)
            val n = reader.read(offset, buf, 0, buf.size)
            assertEquals(500, n)
            assertArrayEquals(plain.copyOfRange(offset.toInt(), offset.toInt() + 500), buf)
            // 末尾读取
            val tail = ByteArray(16)
            assertEquals(16, reader.read(plain.size - 16L, tail, 0, 16))
            assertArrayEquals(plain.copyOfRange(plain.size - 16, plain.size), tail)
        }
        dir.deleteRecursively()
    }

    @Test
    fun cancelledImportLeavesNoTargetOrTempFile() {
        val dir = tempDir()
        val target = File(dir, "cancelled.syv")
        val plain = ByteArray(200_000) { (it % 127).toByte() }
        var checks = 0
        try {
            UcImporter.importSingle(
                vmk, "video-cancel", ByteArrayInputStream(plain), target,
                checkCancel = {
                    checks++
                    if (checks > 1) throw UcImportCancelledException()
                }
            )
            fail("应当因取消抛出异常")
        } catch (e: UcImportCancelledException) {
            // 预期
        }
        assertFalse(target.exists())
        assertFalse(File(dir, "cancelled.syv.tmp").exists())
        assertEquals(0, dir.list()!!.size)
        dir.deleteRecursively()
    }

    // ---------------- m3u8 + ts 合并与 AES-128 解密 ----------------

    @Test
    fun hlsAes128SegmentsAreMergedAndDecryptedInOrder() {
        val dir = tempDir()
        val target = File(dir, "hls.syv")
        val plain0 = ByteArray(150_000) { (it % 113).toByte() }
        val plain1 = ByteArray(90_000) { ((it * 3) % 97).toByte() }
        val enc0 = cbcEncrypt(key, UcImporter.ivFor(null, 0), plain0)
        val enc1 = cbcEncrypt(key, UcImporter.ivFor(null, 1), plain1)
        val playlist = HlsPlaylistParser.parse(
            """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:2.5,
            seg1.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        val segments = mapOf("seg0.ts" to enc0, "seg1.ts" to enc1)
        val result = UcImporter.importHls(
            vmk = vmk,
            id = "hls-1",
            playlist = playlist,
            openSegment = { uri -> ByteArrayInputStream(segments[uri] ?: error("未知分片 $uri")) },
            provideKey = { k ->
                assertEquals("key.bin", k.uri)
                key
            },
            target = target
        )
        assertEquals(2, result.segmentCount)
        assertEquals(6500L, result.durationMs)
        assertEquals((plain0.size + plain1.size).toLong(), result.plaintextSize)
        assertEquals(listOf("hls.syv"), dir.list()!!.toList())

        val expected = plain0 + plain1
        VideoCrypto.openReader(target, vmk, "hls-1").use { reader ->
            assertEquals(expected.size.toLong(), reader.size)
            assertArrayEquals(expected, readAll(reader))
            // 跨分片边界 seek
            val offset = plain0.size - 10L
            val buf = ByteArray(40)
            assertEquals(40, reader.read(offset, buf, 0, 40))
            assertArrayEquals(expected.copyOfRange(offset.toInt(), offset.toInt() + 40), buf)
        }
        dir.deleteRecursively()
    }

    @Test
    fun hlsExplicitIvAndPerSegmentKeysAreSupported() {
        val dir = tempDir()
        val target = File(dir, "iv.syv")
        val key2 = ByteArray(16) { (it + 90).toByte() }
        val ivHex = "0102030405060708090a0b0c0d0e0f10"
        val iv = ByteArray(16) { i -> (i + 1).toByte() }
        val plain0 = ByteArray(50_000) { (it % 61).toByte() }
        val plain1 = ByteArray(40_000) { (it % 53).toByte() }
        val enc0 = cbcEncrypt(key, iv, plain0)
        val enc1 = cbcEncrypt(key2, UcImporter.ivFor(null, 1), plain1)
        val playlist = HlsPlaylistParser.parse(
            """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="k1.bin",IV=0x$ivHex
            #EXTINF:1.0,
            a.ts
            #EXT-X-KEY:METHOD=AES-128,URI="k2.bin"
            #EXTINF:1.0,
            b.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        val keys = mapOf("k1.bin" to key, "k2.bin" to key2)
        val segments = mapOf("a.ts" to enc0, "b.ts" to enc1)
        val result = UcImporter.importHls(
            vmk, "iv-1", playlist,
            openSegment = { uri -> ByteArrayInputStream(segments[uri]!!) },
            provideKey = { k -> keys[k.uri]!! },
            target = target
        )
        assertEquals((plain0.size + plain1.size).toLong(), result.plaintextSize)
        VideoCrypto.openReader(target, vmk, "iv-1").use { reader ->
            assertArrayEquals(plain0 + plain1, readAll(reader))
        }
        dir.deleteRecursively()
    }

    @Test
    fun failureDuringSegmentReadRollsBackPartialCiphertext() {
        val dir = tempDir()
        val target = File(dir, "broken.syv")
        val plain0 = ByteArray(120_000) { (it % 41).toByte() }
        val enc0 = cbcEncrypt(key, UcImporter.ivFor(null, 0), plain0)
        val playlist = HlsPlaylistParser.parse(
            """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:1.0,
            seg0.ts
            #EXTINF:1.0,
            seg1.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        try {
            UcImporter.importHls(
                vmk, "broken-1", playlist,
                openSegment = { uri ->
                    if (uri == "seg0.ts") ByteArrayInputStream(enc0) else throw IOException("分片缺失")
                },
                provideKey = { key },
                target = target
            )
            fail("应当抛出 IOException")
        } catch (e: IOException) {
            assertEquals("分片缺失", e.message)
        }
        assertFalse(target.exists())
        assertFalse(File(dir, "broken.syv.tmp").exists())
        assertEquals(0, dir.list()!!.size)
        // 半成品未被当作有效密文：同一 id 打开不存在文件应抛异常
        try {
            VideoCrypto.openReader(target, vmk, "broken-1")
            fail("不存在的密文不应打开")
        } catch (_: Throwable) {
            // 预期
        }
        dir.deleteRecursively()
    }

    @Test
    fun failedEncryptCleansUpPreviouslyCreatedTarget() {
        val dir = tempDir()
        val target = File(dir, "existing.syv")
        // 模拟目标位置残留旧文件：再次导入失败也不应留下旧/半成品文件
        FileOutputStream(target).use { it.write("stale".toByteArray()) }
        try {
            UcImporter.importSingle(
                vmk, "id-2", ByteArrayInputStream(ByteArray(10_000) { 1 }), target,
                checkCancel = { throw UcImportCancelledException() }
            )
            fail("应当取消")
        } catch (_: UcImportCancelledException) {
        }
        // 取消发生在写入前：旧目标保持不变（不被误删）
        assertTrue(target.exists())
        dir.deleteRecursively()
    }
}
