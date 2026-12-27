package com.vaultguard.app.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.security.MessageDigest

/**
 * 图片指纹：
 * - SHA-256 识别完全相同文件；
 * - dHash（64 位）把图片缩为 9x8 灰度，比较相邻像素得到结构指纹，用于近似重复初筛。
 * 只在内存中解码，不写明文临时文件。
 */
object ImageFingerprint {
    data class Fingerprint(val sha256: String, val perceptualHash: String)

    fun compute(bytes: ByteArray): Fingerprint =
        Fingerprint(sha256Hex(bytes), dHashHex(bytes))

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun dHashHex(bytes: ByteArray): String {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ""
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 256) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return ""
            val small = Bitmap.createScaledBitmap(decoded, 9, 8, true)
            if (small !== decoded) decoded.recycle()
            val pixels = IntArray(9 * 8)
            small.getPixels(pixels, 0, 9, 0, 0, 9, 8)
            small.recycle()
            var hash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    val left = luminance(pixels[y * 9 + x])
                    val right = luminance(pixels[y * 9 + x + 1])
                    if (left > right) hash = hash or (1L shl bit)
                    bit++
                }
            }
            "%016x".format(hash)
        }.getOrDefault("")
    }

    private fun luminance(pixel: Int): Int {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (r * 30 + g * 59 + b * 11) / 100
    }

    /** 两个 16 位十六进制 dHash 的汉明距离（0~64）；任一为空返回 65（不视为相似） */
    fun hamming(a: String, b: String): Int = DuplicateFinder.hammingHex(a, b)
}
