package com.vaultguard.app.core.storage

import android.Manifest
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import com.vaultguard.app.core.media.EncryptedVideoDataSource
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

/** 系统媒体库中的视频条目（供 App 内视频多选页使用） */
data class AlbumVideo(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateAddedSeconds: Long,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val folder: String
)

/** 从视频文件读取到的元数据（时长、尺寸、原始大小） */
data class VideoInfo(
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0L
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

    fun requiredVideoPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasVideoReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, requiredVideoPermission()) ==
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

    /**
     * 把解密后的视频流式写入系统媒体库的 Movies/私语 目录（v1.15「视频可下载」）：
     * Android 10+ 走 MediaStore（无需权限），Android 9 及以下写公共 Movies 目录并触发媒体扫描；
     * [write] 在 IO 线程内拿到输出流边解密边写入，不产生临时明文文件。
     */
    suspend fun saveVideoToGallery(
        context: Context,
        displayName: String?,
        mimeType: String?,
        write: suspend (java.io.OutputStream) -> Unit
    ): GallerySaveResult = withContext(Dispatchers.IO) {
        if (!hasGalleryWritePermission(context)) return@withContext GallerySaveResult.PermissionRequired
        val safeMime = mimeType
            ?.lowercase(Locale.US)
            ?.takeIf { it.startsWith("video/") && it.length > "video/".length }
            ?: "video/mp4"
        val baseName = buildVideoGalleryFileName(displayName, safeMime)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveVideoScoped(context, baseName, safeMime, write)
            } else {
                saveVideoLegacy(context, baseName, safeMime, write)
            }
        }.fold(
            onSuccess = { GallerySaveResult.Success(it.uri, it.name) },
            onFailure = { GallerySaveResult.Failure(it.message ?: "写入媒体库失败") }
        )
    }

    private suspend fun saveVideoScoped(
        context: Context,
        name: String,
        mime: String,
        write: suspend (java.io.OutputStream) -> Unit
    ): SavedImage {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MOVIES}${File.separator}${GALLERY_ALBUM_NAME}"
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("系统媒体库拒绝写入")
        try {
            val stream = resolver.openOutputStream(uri) ?: error("无法打开媒体库输出流")
            stream.use { out ->
                write(out)
                out.flush()
            }
            val completed = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, completed, null, null)
            return SavedImage(uri, name)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun saveVideoLegacy(
        context: Context,
        name: String,
        mime: String,
        write: suspend (java.io.OutputStream) -> Unit
    ): SavedImage {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            GALLERY_ALBUM_NAME
        )
        if (!dir.exists() && !dir.mkdirs()) error("无法创建视频目录")
        val file = uniqueFile(dir, name)
        try {
            FileOutputStream(file).use { out ->
                write(out)
                out.flush()
            }
        } catch (t: Throwable) {
            runCatching { file.delete() }
            throw t
        }
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
        return SavedImage(Uri.fromFile(file), file.name)
    }

    private fun buildVideoGalleryFileName(displayName: String?, mime: String): String {
        val clean = displayName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .trim('.')
            .take(80)
        var name = clean.ifBlank {
            "siyu_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.${videoExtensionFor(mime)}"
        }
        if (!name.contains('.')) name += ".${videoExtensionFor(mime)}"
        return name
    }

    private fun videoExtensionFor(mime: String): String = when (mime) {
        "video/webm" -> "webm"
        "video/x-matroska" -> "mkv"
        "video/3gpp" -> "3gp"
        "video/quicktime" -> "mov"
        "video/mp2t" -> "ts"
        else -> "mp4"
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
    fun toMediaStoreUri(context: Context, uri: Uri, video: Boolean = false): Uri? {
        if (uri.authority == MediaStore.AUTHORITY) return uri
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        if (uri.authority == "com.android.providers.media.documents") {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            val parts = docId.split(":")
            if (parts.size == 2) {
                val id = parts[1].toLongOrNull() ?: return null
                val collection = when (parts[0]) {
                    "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    "external" -> if (video) {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                    "internal" -> if (video) {
                        MediaStore.Video.Media.INTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Images.Media.INTERNAL_CONTENT_URI
                    }
                    else -> return null
                }
                return ContentUris.withAppendedId(collection, id)
            }
        }
        // 其他文件选择器：按 _data 路径反查 MediaStore 图片/视频记录
        val path = query(context.contentResolver, uri, MediaStore.MediaColumns.DATA) ?: return null
        val collection = if (video) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DATA}=?",
                arrayOf(path),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    ContentUris.withAppendedId(collection, cursor.getLong(0))
                } else null
            }
        }.getOrNull()
    }

    /** Android 11+：返回系统删除确认弹窗的 PendingIntent；返回 null 表示系统拒绝 */
    fun createDeleteRequest(context: Context, uris: List<Uri>, video: Boolean = false): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return null
        val mediaUris = uris.mapNotNull { toMediaStoreUri(context, it, video) }.distinct()
        if (mediaUris.isEmpty()) return null
        return runCatching {
            MediaStore.createDeleteRequest(context.contentResolver, mediaUris)
        }.getOrNull()
    }

    /** Android 10 及以下：尝试直接删除，返回成功删除的条数 */
    fun deleteLegacy(context: Context, uris: List<Uri>, video: Boolean = false): Int {
        val permitted = if (video) hasVideoReadPermission(context) else hasReadPermission(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || !permitted) return 0
        var count = 0
        for (uri in uris) {
            val target = toMediaStoreUri(context, uri, video) ?: uri
            count += runCatching { context.contentResolver.delete(target, null, null) }.getOrDefault(0)
        }
        return count
    }

    fun isMediaStoreUri(uri: Uri): Boolean = uri.authority == MediaStore.AUTHORITY

    /**
     * 通过系统文件选择器（SAF）选的视频不在 MediaStore 中，无法走 createDeleteRequest；
     * 尝试用 DocumentsContract / ContentResolver 直接删除原文件。失败则需用户手动删除。
     */
    fun deleteSafDocument(context: Context, uri: Uri): Boolean {
        if (isMediaStoreUri(uri)) return false
        val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            .getOrDefault(false)
        if (deleted) return true
        return runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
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

    // ---------------- 视频 ----------------

    private val QUARK_MARKERS = listOf("quark", "夸克")

    /** 判断视频是否来自夸克浏览器下载（检查路径、文件夹名与文件名） */
    fun isQuarkSource(vararg texts: String?): Boolean =
        texts.any { text -> text != null && QUARK_MARKERS.any { text.contains(it, ignoreCase = true) } }

    /** 查询系统媒体库中的视频（按时间倒序）；onlyQuark 为 true 时只保留夸克下载目录下的视频 */
    @Suppress("DEPRECATION")
    suspend fun listVideos(context: Context, onlyQuark: Boolean): List<AlbumVideo> = withContext(Dispatchers.IO) {
        val result = ArrayList<AlbumVideo>()
        val projection = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.DATE_ADDED)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.WIDTH)
            add(MediaStore.Video.Media.HEIGHT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                add(MediaStore.Video.Media.DATA)
            }
        }.toTypedArray()
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                val widthCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                val folderCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                }
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = if (cursor.isNull(nameCol)) "VID_$id.mp4" else cursor.getString(nameCol)
                    val folder = if (folderCol >= 0 && !cursor.isNull(folderCol)) cursor.getString(folderCol) else ""
                    if (onlyQuark && !isQuarkSource(folder, name)) continue
                    result.add(
                        AlbumVideo(
                            id = id,
                            uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id),
                            displayName = name,
                            dateAddedSeconds = if (cursor.isNull(dateCol)) 0L else cursor.getLong(dateCol),
                            sizeBytes = if (cursor.isNull(sizeCol)) 0L else cursor.getLong(sizeCol),
                            durationMs = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol) else 0L,
                            width = if (widthCol >= 0 && !cursor.isNull(widthCol)) cursor.getInt(widthCol) else 0,
                            height = if (heightCol >= 0 && !cursor.isNull(heightCol)) cursor.getInt(heightCol) else 0,
                            folder = folder
                        )
                    )
                }
            }
        }
        result
    }

    /** 读取视频时长、画面尺寸与文件大小；解析失败时返回 0 值，不影响加密流程 */
    fun readVideoInfo(context: Context, uri: Uri): VideoInfo {
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) size = c.getLong(0)
            }
        }
        var duration = 0L
        var width = 0
        var height = 0
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                val tmp = width
                width = height
                height = tmp
            }
        } catch (_: Throwable) {
            // 部分格式 MediaMetadataRetriever 无法解析，忽略元数据
        } finally {
            runCatching { retriever.release() }
        }
        return VideoInfo(duration, width, height, size)
    }

    /** 取视频首帧并缩放到最长边不超过 maxEdge，用于加密缩略图与选择页预览 */
    fun extractVideoFrame(context: Context, uri: Uri, maxEdge: Int = 360): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val frame = extractFirstFrame(retriever) ?: return null
            scaleFrame(frame, maxEdge)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 从 SYV1 分块加密的视频密文中取首帧（不落明文临时文件），用于：
     * - UC m3u8 合并导入完成后生成缩略图；
     * - 视频列表为缺少缩略图的旧条目回填第一帧。
     */
    fun extractEncryptedVideoFrame(
        file: File,
        vmk: ByteArray,
        id: String,
        maxEdge: Int = 360
    ): Bitmap? {
        var source: EncryptedVideoDataSource? = null
        val retriever = MediaMetadataRetriever()
        return try {
            val opened = EncryptedVideoDataSource(file, id, vmk)
            source = opened
            retriever.setDataSource(opened)
            val frame = extractFirstFrame(retriever) ?: return null
            scaleFrame(frame, maxEdge)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { source?.close() }
        }
    }

    private fun extractFirstFrame(retriever: MediaMetadataRetriever): Bitmap? =
        runCatching {
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
            ?: runCatching { retriever.getFrameAtTime(-1L) }.getOrNull()
            ?: runCatching {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
            }.getOrNull()

    /**
     * 从 SYV1 分块加密的视频密文中按时间点取帧（AI 视频索引专用）：
     * - 仍通过 EncryptedVideoDataSource 把解密数据源交给系统解码器，不传文件路径、不写明文临时文件；
     * - 优先取目标时间点的同步帧（OPTION_CLOSEST_SYNC），失败再退到精确帧（OPTION_CLOSEST）
     *   与上一个同步帧（OPTION_PREVIOUS_SYNC）；tMs=0 时最后回退首帧提取逻辑；
     * - 返回缩放到长边 ≤ maxEdge 的 Bitmap，失败返回 null。
     */
    fun extractEncryptedVideoFrameAt(
        file: File,
        vmk: ByteArray,
        id: String,
        tMs: Long,
        maxEdge: Int = 768
    ): Bitmap? {
        val targetUs = tMs.coerceAtLeast(0L) * 1000L
        var source: EncryptedVideoDataSource? = null
        val retriever = MediaMetadataRetriever()
        return try {
            val opened = EncryptedVideoDataSource(file, id, vmk)
            source = opened
            retriever.setDataSource(opened)
            val frame = runCatching {
                retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }.getOrNull()
                ?: runCatching {
                    retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST)
                }.getOrNull()
                ?: runCatching {
                    retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
                }.getOrNull()
                ?: (if (targetUs == 0L) extractFirstFrame(retriever) else null)
                ?: return null
            scaleFrame(frame, maxEdge)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { source?.close() }
        }
    }

    /** 把内存 Bitmap 压缩为 JPEG 字节（不落地、不写文件） */
    fun encodeJpeg(bitmap: Bitmap, quality: Int = 82): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        return if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
    }

    private fun scaleFrame(frame: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(frame.width, frame.height)
        if (longest <= maxEdge || longest == 0) return frame
        val scale = maxEdge.toFloat() / longest
        val w = (frame.width * scale).toInt().coerceAtLeast(1)
        val h = (frame.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(frame, w, h, true).also { if (it !== frame) frame.recycle() }
    }

    suspend fun loadVideoThumbnail(context: Context, uri: Uri, maxEdge: Int = 320): Bitmap? =
        withContext(Dispatchers.IO) { extractVideoFrame(context, uri, maxEdge) }
}
