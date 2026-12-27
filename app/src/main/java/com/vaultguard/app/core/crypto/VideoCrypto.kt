package com.vaultguard.app.core.crypto

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 视频密文格式损坏 / 被截断 / 被篡改时抛出 */
class VideoFormatException(message: String) : IOException(message)

/**
 * 分块 AES-256-GCM 视频加密格式（SYV1），用于大视频的流式加解密与随机读取。
 *
 * 文件布局：[Header 73 字节][Chunk 0][Chunk 1]…[Chunk n-1]
 *  - Header 固定段(29B)：magic "SYV1"(4) | version(1) | chunkSize(4) | 随机 salt(16) | sealedMetaLen(4)
 *  - Header 加密段(44B)：iv(12) + AES-GCM(meta 16B：chunkCount(4)+plaintextSize(8)+reserved(4)) + tag(16)
 *  - Chunk i：iv(12) + AES-GCM(明文块) + tag(16)；除最后一块外明文块大小均为 chunkSize
 *
 * 安全属性：
 *  - 每块独立随机 IV；AAD 绑定 videoId、文件随机 salt、块序号与 chunkSize，
 *    防止调包、重排、截断、跨文件拼接；salt 被改则头部与块认证都会失败。
 *  - 元数据（块数、明文总长）本身也由 VMK 加密认证，读取时严格校验块数与文件长度。
 *  - 除最后一块外块长固定，可按明文偏移直接定位任意块，支持播放器随机 seek，无需整文件解密。
 */
object VideoCrypto {
    const val DEFAULT_CHUNK_SIZE = 1024 * 1024
    const val MIN_CHUNK_SIZE = 16 * 1024
    const val MAX_CHUNK_SIZE = 8 * 1024 * 1024

    private const val MAGIC = "SYV1"
    private const val VERSION = 1
    private const val SALT_BYTES = 16
    private const val META_PLAIN_BYTES = 16
    private const val IV_BYTES = CryptoConstants.IV_BYTES
    private const val TAG_BYTES = 16
    private const val SEALED_META_BYTES = IV_BYTES + META_PLAIN_BYTES + TAG_BYTES
    private const val FIXED_HEADER_BYTES = 4 + 1 + 4 + SALT_BYTES + 4
    const val HEADER_BYTES = FIXED_HEADER_BYTES + SEALED_META_BYTES
    const val RECORD_OVERHEAD = IV_BYTES + TAG_BYTES

    data class Meta(
        val chunkSize: Int,
        val chunkCount: Int,
        val plaintextSize: Long
    ) {
        val sealedFileSize: Long
            get() = HEADER_BYTES.toLong() + plaintextSize + RECORD_OVERHEAD.toLong() * chunkCount
    }

    /** 流式加密：逐块读入 input，写入 target（先写临时内容，最后回填并 fsync 头部） */
    fun encryptToFile(
        vmk: ByteArray,
        id: String,
        input: InputStream,
        target: File,
        chunkSize: Int = DEFAULT_CHUNK_SIZE
    ): Meta {
        requireKey(vmk)
        require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) { "Invalid chunk size: $chunkSize" }
        val key = SecretKeySpec(vmk, "AES")
        val salt = AesGcmCipher.randomBytes(SALT_BYTES)
        val saltHex = salt.toHex()
        val buffer = ByteArray(chunkSize)
        var chunkCount = 0
        var plaintextSize = 0L

        RandomAccessFile(target, "rw").use { raf ->
            raf.setLength(0L)
            raf.write(ByteArray(HEADER_BYTES))
            while (true) {
                val read = readFullyUpTo(input, buffer)
                if (read <= 0) break
                val iv = AesGcmCipher.randomBytes(IV_BYTES)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.ENCRYPT_MODE,
                    key,
                    GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
                )
                cipher.updateAAD(chunkAad(id, saltHex, chunkCount, chunkSize))
                val sealed = cipher.doFinal(buffer, 0, read)
                raf.write(iv)
                raf.write(sealed)
                chunkCount++
                plaintextSize += read
                if (read < chunkSize) break
            }
            val sealedMeta = sealMeta(key, id, saltHex, chunkCount, plaintextSize)
            val header = ByteBuffer.allocate(HEADER_BYTES)
            header.put(MAGIC.toByteArray(Charsets.US_ASCII))
            header.put(VERSION.toByte())
            header.putInt(chunkSize)
            header.put(salt)
            header.putInt(sealedMeta.size)
            header.put(sealedMeta)
            raf.seek(0L)
            raf.write(header.array())
            raf.fd.sync()
        }
        buffer.wipe()
        val meta = Meta(chunkSize, chunkCount, plaintextSize)
        check(target.length() == meta.sealedFileSize) { "Encrypted video size mismatch" }
        return meta
    }

    /** 打开视频密文用于随机/顺序读取；失败（格式错误、密钥不对、被篡改）抛异常 */
    fun openReader(file: File, vmk: ByteArray, id: String): Reader {
        requireKey(vmk)
        val raf = RandomAccessFile(file, "r")
        try {
            if (raf.length() < HEADER_BYTES) throw VideoFormatException("视频密文不完整")
            val header = ByteArray(HEADER_BYTES)
            raf.readFully(header)
            val magic = String(header, 0, 4, Charsets.US_ASCII)
            if (magic != MAGIC) throw VideoFormatException("不是有效的视频密文格式")
            val version = header[4].toInt() and 0xFF
            if (version != VERSION) throw VideoFormatException("不支持的视频密文版本：$version")
            val bb = ByteBuffer.wrap(header)
            bb.position(5)
            val chunkSize = bb.int
            if (chunkSize !in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) {
                throw VideoFormatException("视频分块大小异常：$chunkSize")
            }
            val salt = ByteArray(SALT_BYTES)
            bb.get(salt)
            val sealedLen = bb.int
            if (sealedLen != SEALED_META_BYTES) throw VideoFormatException("视频密文头长度异常")
            val sealedMeta = ByteArray(SEALED_META_BYTES)
            bb.get(sealedMeta)
            val saltHex = salt.toHex()
            val key = SecretKeySpec(vmk, "AES")
            val iv = sealedMeta.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(headerAad(id, saltHex))
            val plain = cipher.doFinal(sealedMeta, IV_BYTES, SEALED_META_BYTES - IV_BYTES)
            val metaBuf = ByteBuffer.wrap(plain)
            val chunkCount = metaBuf.int
            val plaintextSize = metaBuf.long
            plain.wipe()
            if (chunkCount < 0 || plaintextSize < 0) throw VideoFormatException("视频元数据异常")
            val expectedCount = if (plaintextSize == 0L) 0 else ((plaintextSize - 1) / chunkSize + 1).toInt()
            if (chunkCount != expectedCount) throw VideoFormatException("视频分块数量与长度不一致")
            val meta = Meta(chunkSize, chunkCount, plaintextSize)
            if (raf.length() != meta.sealedFileSize) {
                throw VideoFormatException("视频密文长度不一致（可能被截断或追加）")
            }
            return Reader(raf, id, saltHex, key, meta)
        } catch (t: Throwable) {
            runCatching { raf.close() }
            throw t
        }
    }

    /** 顺序解密到输出流（测试与兜底导出用） */
    fun decryptToStream(file: File, vmk: ByteArray, id: String, out: OutputStream) {
        openReader(file, vmk, id).use { reader ->
            val buf = ByteArray(64 * 1024)
            var pos = 0L
            while (true) {
                val n = reader.read(pos, buf, 0, buf.size)
                if (n <= 0) break
                out.write(buf, 0, n)
                pos += n
            }
        }
    }

    class Reader internal constructor(
        private val raf: RandomAccessFile,
        private val id: String,
        private val saltHex: String,
        private val key: SecretKeySpec,
        val meta: Meta
    ) : Closeable {
        private var cachedIndex = -1
        private var cachedChunk = ByteArray(0)

        val size: Long get() = meta.plaintextSize

        /** 从明文偏移 plainOffset 读取最多 length 字节；返回实际读取数，末尾返回 -1 */
        @Synchronized
        fun read(plainOffset: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (plainOffset < 0 || plainOffset >= meta.plaintextSize) return -1
            val wanted = minOf(length.toLong(), meta.plaintextSize - plainOffset).toInt()
            var position = plainOffset
            var written = 0
            while (written < wanted) {
                val chunkIndex = (position / meta.chunkSize).toInt()
                val inChunk = (position % meta.chunkSize).toInt()
                if (chunkIndex != cachedIndex) loadChunk(chunkIndex)
                val take = minOf(cachedChunk.size - inChunk, wanted - written)
                System.arraycopy(cachedChunk, inChunk, buffer, offset + written, take)
                position += take
                written += take
            }
            return written
        }

        private fun loadChunk(index: Int) {
            if (index < 0 || index >= meta.chunkCount) throw VideoFormatException("无效的视频分块序号")
            val chunkPlainLen = minOf(meta.chunkSize.toLong(), meta.plaintextSize - index.toLong() * meta.chunkSize).toInt()
            val recordOffset = HEADER_BYTES.toLong() + index.toLong() * (meta.chunkSize.toLong() + RECORD_OVERHEAD)
            val recordLen = IV_BYTES + chunkPlainLen + TAG_BYTES
            if (recordOffset + recordLen > raf.length()) throw VideoFormatException("视频密文被截断")
            val record = ByteArray(recordLen)
            raf.seek(recordOffset)
            raf.readFully(record)
            val iv = record.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(chunkAad(id, saltHex, index, meta.chunkSize))
            val plain = cipher.doFinal(record, IV_BYTES, recordLen - IV_BYTES)
            if (plain.size != chunkPlainLen) throw VideoFormatException("视频分块长度异常")
            if (cachedChunk.size != plain.size) cachedChunk = plain else System.arraycopy(plain, 0, cachedChunk, 0, plain.size)
            cachedIndex = index
        }

        @Synchronized
        override fun close() {
            runCatching { raf.close() }
            cachedIndex = -1
            cachedChunk = ByteArray(0)
        }
    }

    private fun sealMeta(
        key: SecretKeySpec,
        id: String,
        saltHex: String,
        chunkCount: Int,
        plaintextSize: Long
    ): ByteArray {
        val plain = ByteBuffer.allocate(META_PLAIN_BYTES)
            .putInt(chunkCount)
            .putLong(plaintextSize)
            .putInt(0)
            .array()
        val iv = AesGcmCipher.randomBytes(IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            key,
            GCMParameterSpec(CryptoConstants.GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(headerAad(id, saltHex))
        val body = cipher.doFinal(plain)
        plain.wipe()
        return iv + body
    }

    private fun headerAad(id: String, saltHex: String): ByteArray =
        "vaultguard:video-header:v1:$id:$saltHex".toByteArray(Charsets.UTF_8)

    private fun chunkAad(id: String, saltHex: String, index: Int, chunkSize: Int): ByteArray =
        "vaultguard:video-chunk:v1:$id:$saltHex:$index:$chunkSize".toByteArray(Charsets.UTF_8)

    private fun readFullyUpTo(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            if (n == 0) continue
            total += n
        }
        return total
    }

    private fun requireKey(vmk: ByteArray) {
        require(vmk.size == CryptoConstants.MASTER_KEY_BYTES) { "Invalid AES-256 key length" }
    }

    private fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(digits[v ushr 4]).append(digits[v and 0x0F])
        }
        return sb.toString()
    }
}
