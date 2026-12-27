package com.vaultguard.app.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * 条目图片备注的前处理：
 * - 按需采样解码，避免超大图片 OOM；
 * - 按 EXIF 方向旋正后重新编码为 JPEG，天然剥离 GPS/设备等 EXIF 元数据；
 * - 长边压缩到 2048 以内，既保证卡面/证件可读，又控制密文体积。
 *
 * 明文只在内存中短暂存在，不写任何临时明文文件；调用方用完后应擦除字节数组。
 */
object NoteImageProcessor {
    const val MAX_EDGE = 2048
    const val JPEG_QUALITY = 88

    data class PreparedImage(
        val bytes: ByteArray,
        val name: String,
        val mime: String = "image/jpeg"
    )

    suspend fun prepare(
        context: Context,
        uri: Uri,
        fallbackName: String? = null
    ): PreparedImage? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_EDGE) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null

            val orientation = readOrientation(context, uri)
            val rotated = applyOrientation(decoded, orientation)
            if (rotated !== decoded) decoded.recycle()

            val maxEdge = maxOf(rotated.width, rotated.height)
            val scaled = if (maxEdge > MAX_EDGE) {
                val ratio = MAX_EDGE.toFloat() / maxEdge
                val w = (rotated.width * ratio).toInt().coerceAtLeast(1)
                val h = (rotated.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(rotated, w, h, true).also {
                    if (it !== rotated) rotated.recycle()
                }
            } else rotated

            val out = ByteArrayOutputStream()
            try {
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            } finally {
                scaled.recycle()
            }
            val base = fallbackName
                ?.substringAfterLast('/')
                ?.substringBeforeLast('.')
                ?.trim()
                ?.take(60)
                ?.takeIf { it.isNotBlank() }
                ?: "图片备注-${System.currentTimeMillis()}"
            PreparedImage(bytes = out.toByteArray(), name = "$base.jpg")
        }.getOrNull()
    }

    /** 编辑页预览本地待添加图片（相册 URI / 拍照临时文件），只读缩略图 */
    suspend fun loadLocalThumbnail(context: Context, uri: Uri, maxEdge: Int = 240): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdge) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }.getOrNull()
        }

    private fun readOrientation(context: Context, uri: Uri): Int =
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return source
        }
        return runCatching {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }.getOrDefault(source)
    }
}
