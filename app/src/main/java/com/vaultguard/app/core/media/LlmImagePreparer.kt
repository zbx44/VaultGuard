package com.vaultguard.app.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * 送本地小模型识别的图片预处理：长边压到 768、JPEG 82，既减小 IPC 体积，
 * 也控制视觉编码耗时与内存峰值；明文只在内存中短暂存在。
 */
object LlmImagePreparer {
    const val MAX_EDGE = 768
    const val QUALITY = 82

    fun prepare(imageBytes: ByteArray): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_EDGE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            imageBytes, 0, imageBytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return@runCatching null
        val maxEdge = maxOf(decoded.width, decoded.height)
        val scaled = if (maxEdge > MAX_EDGE) {
            val ratio = MAX_EDGE.toFloat() / maxEdge
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * ratio).toInt().coerceAtLeast(1),
                (decoded.height * ratio).toInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else decoded
        val out = ByteArrayOutputStream()
        try {
            scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        } finally {
            scaled.recycle()
        }
        out.toByteArray()
    }.getOrNull()
}
