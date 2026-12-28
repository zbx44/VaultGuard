package com.vaultguard.app.core.uc

enum class UcInputKind { HLS_PLAYLIST, SINGLE_VIDEO, UNSUPPORTED }

/**
 * 文件形态嗅探：只根据内容（而非扩展名）识别，因为 UC 导出的单文件可能是 .dat / .uc / .mp4。
 * 无法识别为可直接导入的视频流时归为 [UcInputKind.UNSUPPORTED]，由调用方提示导出 MP4。
 */
object UcFormatDetector {

    const val SNIFF_BYTES = 512

    fun sniff(firstBytes: ByteArray, name: String = ""): UcInputKind {
        val len = minOf(firstBytes.size, 64)
        val head = String(firstBytes, 0, len, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (head.startsWith("#EXTM3U")) return UcInputKind.HLS_PLAYLIST
        if (looksLikeVideo(firstBytes)) return UcInputKind.SINGLE_VIDEO
        return UcInputKind.UNSUPPORTED
    }

    /** 识别常见未加密视频容器/流：MP4/MOV、MPEG-TS、MKV/WebM、FLV、AVI、MPEG-PS */
    fun looksLikeVideo(bytes: ByteArray): Boolean {
        if (bytes.size >= 12 && ascii(bytes, 4, 4) == "ftyp" || bytes.size >= 12 && ascii(bytes, 4, 4) == "moov" ||
            bytes.size >= 12 && ascii(bytes, 4, 4) == "mdat" || bytes.size >= 12 && ascii(bytes, 4, 4) == "free"
        ) {
            return true
        }
        if (bytes.size >= 4 && ascii(bytes, 0, 4) == "\u001A\u0045\u00DF\u00A3") return true
        if (bytes.size >= 3 && ascii(bytes, 0, 3) == "FLV") return true
        if (bytes.size >= 12 && ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "AVI ") return true
        if (bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0 && (bytes[1].toInt() and 0xFF) == 0 &&
            (bytes[2].toInt() and 0xFF) == 1 && (bytes[3].toInt() and 0xFF) == 0xBA
        ) {
            return true
        }
        // MPEG-TS：188 字节包，同步字节 0x47；至少连续 2 个包确认
        if (bytes.size >= 377 && (bytes[0].toInt() and 0xFF) == 0x47 && (bytes[188].toInt() and 0xFF) == 0x47) {
            return true
        }
        return false
    }

    fun guidance(): String =
        "无法识别该文件为可直接导入的视频流（可能是 UC 私有加密格式）。请先在 UC 浏览器中把视频导出为 MP4，再用本页「选择单个视频文件」导入。"

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.ISO_8859_1)
}
