package com.vaultguard.app.core.storage

import android.Manifest
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 系统相册读取与删除的适配层。
 * Android 11+ 不允许 App 静默删除相册照片，必须通过 MediaStore.createDeleteRequest
 * 由系统弹出确认框；用户确认后照片才会从相册消失。
 */
data class AlbumImage(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateAddedSeconds: Long,
    val sizeBytes: Long
)

sealed interface GallerySaveResult {
    data class Success(val uri: Uri, val name: String) : GallerySaveResult
    data object PermissionRequired : GallerySaveResult
    data class Failure(val message: String) : GallerySaveResult
}

object MediaAlbumService {
    private const val GALLERY_ALBUM_NAME = "私语"

    fun requiredReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, requiredReadPermission()) ==
            PackageManager.PERMISSION_GRANTED

    /** Android 9 及以下写公共相册需要 WRITE_EXTERNAL_STORAGE；Android 10+ 走 MediaStore 无需权限 */
    fun hasGalleryWritePermission(context: Context): Boolean =
        Build.VERSION.SDK_INT > Build.VERSION_CODES.P ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 把解密后的图片写回系统相册的 Pictures/私语 目录。
     * 写入的是原始文件字节（无损、保留原格式），不经过有损重编码。
     */
    suspend fun saveImageToGallery(
        context: Context,
        displayName: String?,
        mimeType: String?,
        bytes: ByteArray
    ): GallerySaveResult = withContext(Dispatchers.IO) {
        if (!hasGalleryWritePermission(context)) return@withContext GallerySaveResult.PermissionRequired
        val safeMime = mimeType
            ?.lowercase(Locale.US)
            ?.takeIf { it.startsWith("image/") && it.length > "image/".length }
            ?: "image/jpeg"
        val baseName = buildGalleryFileName(displayName, safeMime)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveScoped(context, baseName, safeMime, bytes)
            } else {
                saveLegacy(context, baseName, safeMime, bytes)
            }
        }.fold(
            onSuccess = { GallerySaveResult.Success(it.uri, it.name) },
            onFailure = { GallerySaveResult.Failure(it.message ?: "写入相册失败") }
        )
    }

    private data class SavedImage(val uri: Uri, val name: String)

    private fun saveScoped(
        context: Context,
        name: String,
        mime: String,
        bytes: ByteArray
    ): SavedImage {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}${File.separator}${GALLERY_ALBUM_NAME}"
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("系统相册拒绝写入")
        try {
            val stream = resolver.openOutputStream(uri) ?: error("无法打开相册输出流")
            stream.use { out ->
                out.write(bytes)
                out.flush()
            }
            val completed = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, completed, null, null)
            return SavedImage(uri, name)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context,
        name: String,
        mime: String,
        bytes: ByteArray
    ): SavedImage {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            GALLERY_ALBUM_NAME
        )
        if (!dir.exists() && !dir.mkdirs()) error("无法创建相册目录")
        val file = uniqueFile(dir, name)
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
        }
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
        return SavedImage(Uri.fromFile(file), file.name)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$index$ext")
            index++
        }
        return candidate
    }

    private fun buildGalleryFileName(displayName: String?, mime: String): String {
        val clean = displayName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .trim('.')
            .take(80)
        var name = clean.ifBlank {
            "siyu_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.${extensionFor(mime)}"
        }
        if (!name.contains('.')) name += ".${extensionFor(mime)}"
        return name
    }

    private fun extensionFor(mime: String): String = when (mime) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        "image/heic", "image/heif" -> "heic"
        else -> "jpg"
    }

    suspend fun readBytes(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
    }

    fun displayName(context: Context, uri: Uri): String? = query(context.contentResolver, uri, OpenableColumns.DISPLAY_NAME)

    fun mimeType(context: Context, uri: Uri): String? = query(context.contentResolver, uri, MediaStore.MediaColumns.MIME_TYPE)

    private fun query(resolver: ContentResolver, uri: Uri, column: String): String? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    /** 将相册选择器返回的 DocumentsProvider URI 转为 MediaStore URI，供系统删除请求使用 */
    fun toMediaStoreUri(context: Context, uri: Uri): Uri? {
        if (uri.authority == MediaStore.AUTHORITY) return uri
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        if (uri.authority == "com.android.providers.media.documents") {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            val parts = docId.split(":")
            if (parts.size == 2) {
                val id = parts[1].toLongOrNull() ?: return null
                val collection = when (parts[0]) {
                    "external" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    "internal" -> MediaStore.Images.Media.INTERNAL_CONTENT_URI
                    else -> return null
                }
                return ContentUris.withAppendedId(collection, id)
            }
        }
        // 其他文件选择器：按 _data 路径反查 MediaStore 图片记录
        val path = query(context.contentResolver, uri, MediaStore.MediaColumns.DATA) ?: return null
        return runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.Images.Media.DATA}=?",
                arrayOf(path),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        cursor.getLong(0)
                    )
                } else null
            }
        }.getOrNull()
    }

    /** Android 11+：返回系统删除确认弹窗的 PendingIntent；返回 null 表示系统拒绝 */
    fun createDeleteRequest(context: Context, uris: List<Uri>): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return null
        val mediaUris = uris.mapNotNull { toMediaStoreUri(context, it) }.distinct()
        if (mediaUris.isEmpty()) return null
        return runCatching {
            MediaStore.createDeleteRequest(context.contentResolver, mediaUris)
        }.getOrNull()
    }

    /** Android 10 及以下：尝试直接删除，返回成功删除的条数 */
    fun deleteLegacy(context: Context, uris: List<Uri>): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || !hasReadPermission(context)) return 0
        var count = 0
        for (uri in uris) {
            val target = toMediaStoreUri(context, uri) ?: uri
            count += runCatching { context.contentResolver.delete(target, null, null) }.getOrDefault(0)
        }
        return count
    }

    /** 查询系统相册中的全部图片（按时间倒序），供 App 内多选使用 */
    suspend fun listImages(context: Context): List<AlbumImage> = withContext(Dispatchers.IO) {
        val result = ArrayList<AlbumImage>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.SIZE
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    result.add(
                        AlbumImage(
                            id = id,
                            uri = ContentUris.withAppendedId(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id
                            ),
                            displayName = if (cursor.isNull(nameCol)) "IMG_$id" else cursor.getString(nameCol),
                            dateAddedSeconds = if (cursor.isNull(dateCol)) 0L else cursor.getLong(dateCol),
                            sizeBytes = if (cursor.isNull(sizeCol)) 0L else cursor.getLong(sizeCol)
                        )
                    )
                }
            }
        }
        result
    }

    /** 读取相册缩略图：Android 10+ 走系统缩略图接口，Android 9 采样解码 */
    suspend fun loadThumbnail(context: Context, uri: Uri, maxEdge: Int = 320): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(
                        uri, android.util.Size(maxEdge, maxEdge), null
                    )
                } else {
                    val bounds = android.graphics.BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    context.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
                    }
                    var sample = 1
                    while (bounds.outWidth / sample > maxEdge || bounds.outHeight / sample > maxEdge) {
                        sample *= 2
                    }
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, opts)
                    }
                }
            }.getOrNull()
        }
}
