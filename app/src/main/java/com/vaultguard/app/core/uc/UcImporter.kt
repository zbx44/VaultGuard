package com.vaultguard.app.core.uc

import com.vaultguard.app.core.crypto.VideoCrypto
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class UcImportResult(
    val plaintextSize: Long,
    val segmentCount: Int,
    val durationMs: Long
)

/**
 * UC 视频导入器（纯 Kotlin / JVM 可测）：
 * - 单文件：流式读取原始视频字节；
 * - m3u8：按索引顺序合并分片，标准 AES-128-CBC/PKCS7 在读取时流式解密；
 * - 解密/合并后的字节流直接交给 [VideoCrypto.encryptToFile] 按 1 MiB 分块写入 SYV1 密文，
 *   全程不产生明文临时文件；失败/取消只留下被清理的 .tmp 与目标密文，不返回半成品。
 */
object UcImporter {

    const val CHUNK_SIZE = VideoCrypto.DEFAULT_CHUNK_SIZE

    /** 计算分片 IV：优先 #EXT-X-KEY 的 IV；缺省用分片序号作为 128 位大端整数（RFC 8216） */
    fun ivFor(key: HlsKey?, sequence: Int): ByteArray {
        val raw = key?.ivHex?.removePrefix("0x")?.removePrefix("0X")?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            if (raw.length > 32 || !raw.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                throw UcUnsupportedException("AES-128 IV 格式不正确")
            }
            val hex = raw.padStart(32, '0')
            return ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
        return ByteArray(16).also { iv ->
            for (i in 0..7) {
                iv[15 - i] = ((sequence.toLong() shr (8 * i)) and 0xFF).toByte()
            }
        }
    }

    /** 单文件导入：输入流 → SYV1 密文文件；成功后 target 存在，失败/取消不留 target 与 .tmp */
    fun importSingle(
        vmk: ByteArray,
        id: String,
        input: InputStream,
        target: File,
        onProgress: (Long) -> Unit = {},
        checkCancel: () -> Unit = {}
    ): UcImportResult {
        var plainBytes = 0L
        val counting = object : InputStream() {
            override fun read(): Int {
                checkCancel()
                val b = input.read()
                if (b >= 0) onProgress(++plainBytes)
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                checkCancel()
                val n = input.read(b, off, len)
                if (n > 0) {
                    plainBytes += n
                    onProgress(plainBytes)
                }
                return n
            }

            override fun close() = input.close()
        }
        val meta = encryptToTarget(vmk, id, counting, target, checkCancel)
        return UcImportResult(meta.plaintextSize, 1, 0L)
    }

    /**
     * m3u8 + ts 导入：
     * @param openSegment 打开分片原始字节流（未解密）；相对路径解析由调用方负责
     * @param provideKey 按 #EXT-X-KEY 提供 16 字节 AES-128 密钥
     */
    fun importHls(
        vmk: ByteArray,
        id: String,
        playlist: HlsPlaylist,
        openSegment: (String) -> InputStream,
        provideKey: (HlsKey) -> ByteArray,
        target: File,
        onProgress: (Long) -> Unit = {},
        checkCancel: () -> Unit = {}
    ): UcImportResult {
        val concat = HlsConcatInputStream(playlist, openSegment, provideKey, onProgress, checkCancel)
        val meta = try {
            encryptToTarget(vmk, id, concat, target, checkCancel)
        } finally {
            runCatching { concat.close() }
        }
        return UcImportResult(meta.plaintextSize, playlist.segments.size, playlist.totalDurationMs)
    }

    private fun encryptToTarget(
        vmk: ByteArray,
        id: String,
        input: InputStream,
        target: File,
        checkCancel: () -> Unit
    ): VideoCrypto.Meta {
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val temp = File(parent, target.name + ".tmp")
        runCatching { temp.delete() }
        var renamed = false
        try {
            checkCancel()
            val meta = VideoCrypto.encryptToFile(vmk, id, input, temp, CHUNK_SIZE)
            checkCancel()
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IOException("无法写入加密视频文件")
            renamed = true
            return meta
        } catch (t: Throwable) {
            runCatching { temp.delete() }
            if (renamed) runCatching { target.delete() }
            throw t
        }
    }

    /** 顺序合并分片；AES-128 分片在读取时流式解密，每次只保留一个分片的输入流 */
    private class HlsConcatInputStream(
        private val playlist: HlsPlaylist,
        private val openSegment: (String) -> InputStream,
        private val provideKey: (HlsKey) -> ByteArray,
        private val onProgress: (Long) -> Unit,
        private val checkCancel: () -> Unit
    ) : InputStream() {
        private var index = 0
        private var current: InputStream? = null
        private var total = 0L
        private val keyCache = HashMap<String, ByteArray>()

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                checkCancel()
                val stream = current ?: openNext() ?: return -1
                val n = stream.read(b, off, len)
                if (n > 0) {
                    total += n
                    onProgress(total)
                    return n
                }
                if (n < 0) {
                    runCatching { stream.close() }
                    current = null
                    index++
                }
            }
        }

        private fun openNext(): InputStream? {
            while (index < playlist.segments.size) {
                val segment = playlist.segments[index]
                val raw = openSegment(segment.uri)
                val key = segment.key
                val stream: InputStream = if (key != null && key.method == "AES-128") {
                    val keyBytes = keyCache.getOrPut(key.uri.orEmpty()) {
                        val bytes = provideKey(key)
                        if (bytes.size != 16) throw UcUnsupportedException("AES-128 密钥长度不是 16 字节")
                        bytes
                    }
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(keyBytes, "AES"),
                        IvParameterSpec(ivFor(key, segment.sequence))
                    )
                    CipherInputStream(raw, cipher)
                } else {
                    raw
                }
                current = stream
                return stream
            }
            return null
        }

        override fun close() {
            runCatching { current?.close() }
            current = null
        }
    }
}
