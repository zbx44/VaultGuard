package com.vaultguard.app.core.uc

/** m3u8 的 #EXT-X-KEY 标签；本轮只支持 NONE 与标准 AES-128 */
data class HlsKey(
    val method: String,
    val uri: String? = null,
    val ivHex: String? = null
)

data class HlsSegment(
    val uri: String,
    val durationMs: Long,
    val sequence: Int,
    val key: HlsKey?
)

data class HlsPlaylist(
    val segments: List<HlsSegment>,
    val keys: List<HlsKey>
) {
    val totalDurationMs: Long get() = segments.sumOf { it.durationMs }
    val usesAes128: Boolean get() = segments.any { it.key?.method == "AES-128" }
}

/**
 * 标准 HLS m3u8 解析器（纯 Kotlin，可 JVM 单测）：
 * - 只支持媒体播放列表（含 .ts 分片）；主播放列表（#EXT-X-STREAM-INF）、
 *   #EXT-X-MAP（fMP4）、#EXT-X-BYTERANGE、以及 SAMPLE-AES 等非标准加密一律抛出
 *   [UcUnsupportedException]，由调用方提示「从 UC 导出 MP4 后导入」；
 * - 支持多段 #EXT-X-KEY / #EXT-X-KEY:METHOD=NONE，IV 缺省按分片序号（RFC 8216）推导。
 */
object HlsPlaylistParser {

    fun parse(text: String): HlsPlaylist {
        val lines = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        if (lines.none { it.trim() == "#EXTM3U" }) {
            throw UcUnsupportedException("不是有效的 m3u8 索引文件（缺少 #EXTM3U）")
        }
        var sequence = 0
        var currentKey: HlsKey? = null
        var pendingDurationMs = 0L
        var pendingStreamInf = false
        val segments = ArrayList<HlsSegment>()
        val keys = ArrayList<HlsKey>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    sequence = line.substringAfter(':').trim().toIntOrNull()?.coerceAtLeast(0)
                        ?: throw UcUnsupportedException("m3u8 的 #EXT-X-MEDIA-SEQUENCE 无法解析")
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val method = attrs["METHOD"]?.uppercase() ?: throw UcUnsupportedException("m3u8 的 #EXT-X-KEY 缺少 METHOD")
                    when (method) {
                        "NONE" -> currentKey = null
                        "AES-128" -> {
                            val iv = attrs["IV"]?.let { validateIv(it) }
                            val key = HlsKey("AES-128", attrs["URI"], iv)
                            currentKey = key
                            keys.add(key)
                        }
                        else -> throw UcUnsupportedException(
                            "该 m3u8 使用了非标准加密方式（$method），无法离线解密导入。请先在 UC 浏览器中导出为 MP4，再回来导入。"
                        )
                    }
                }
                line.startsWith("#EXT-X-MAP") -> throw UcUnsupportedException(
                    "该 m3u8 使用 fMP4 初始化分片（#EXT-X-MAP），暂不支持离线合并。请先从 UC 导出为 MP4 再导入。"
                )
                line.startsWith("#EXT-X-BYTERANGE") -> throw UcUnsupportedException(
                    "该 m3u8 使用字节范围分片（#EXT-X-BYTERANGE），暂不支持离线合并。请先从 UC 导出为 MP4 再导入。"
                )
                line.startsWith("#EXT-X-STREAM-INF") -> pendingStreamInf = true
                line.startsWith("#EXTINF:") -> {
                    val value = line.substringAfter(':').substringBefore(',').trim()
                    pendingDurationMs = ((value.toDoubleOrNull() ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                }
                line.startsWith("#") -> Unit
                else -> {
                    if (pendingStreamInf) {
                        throw UcUnsupportedException(
                            "这是多码率主播放列表，不是媒体分片列表。请选择包含 .ts 分片的具体 m3u8，或从 UC 导出 MP4 后导入。"
                        )
                    }
                    segments.add(HlsSegment(line, pendingDurationMs, sequence, currentKey))
                    sequence++
                    pendingDurationMs = 0L
                }
            }
        }
        if (segments.isEmpty()) {
            throw UcUnsupportedException("m3u8 中没有找到可导入的分片。请确认选择的是 UC 导出的媒体播放列表。")
        }
        return HlsPlaylist(segments, keys)
    }

    /** 解析 `METHOD=AES-128,URI="key.bin",IV=0x...` 形式的属性表（支持引号内逗号） */
    fun parseAttributes(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && (raw[i] == ',' || raw[i].isWhitespace())) i++
            val eq = raw.indexOf('=', i)
            if (eq < 0) break
            val key = raw.substring(i, eq).trim().uppercase()
            i = eq + 1
            val value: String
            if (i < n && raw[i] == '"') {
                val end = raw.indexOf('"', i + 1)
                if (end < 0) throw UcUnsupportedException("m3u8 属性引号不匹配")
                value = raw.substring(i + 1, end)
                i = end + 1
            } else {
                val comma = raw.indexOf(',', i)
                value = if (comma < 0) raw.substring(i).trim() else raw.substring(i, comma).trim()
                i = if (comma < 0) n else comma + 1
            }
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    private fun validateIv(raw: String): String {
        val hex = raw.removePrefix("0x").removePrefix("0X").trim()
        if (hex.isEmpty() || hex.length > 32 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            throw UcUnsupportedException("m3u8 的 AES-128 IV 格式不正确")
        }
        return hex
    }
}

/** 标准 AES-128 密钥归一化：接受 16 字节原始密钥，或 32 位十六进制文本 */
object Aes128Key {
    fun parse(bytes: ByteArray): ByteArray? {
        if (bytes.size == 16) return bytes.copyOf()
        val text = bytes.toString(Charsets.US_ASCII).trim()
        if (text.length == 32 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(16) { i -> text.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
        return null
    }
}
