package com.vaultguard.app.core.uc

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.util.Locale

/** UC 导入请求：单文件（mp4/dat/uc 等可识别视频流）或 SAF 文件夹中的 m3u8 分片集 */
sealed interface UcImportRequest {
    val displayName: String

    data class SingleFile(val uri: Uri, override val displayName: String) : UcImportRequest
    data class Playlist(val treeUri: Uri, val playlistUri: Uri, override val displayName: String) : UcImportRequest
}

/** SAF 文件夹中的一个文档（m3u8 / ts / key / 单文件） */
data class UcDocument(
    val uri: Uri,
    val docId: String,
    val name: String,
    val mime: String,
    val size: Long
)

/** SAF 文档读取辅助（不申请存储权限，仅使用用户授权的 URI） */
object SafDocuments {

    fun listChildren(context: Context, treeUri: Uri): List<UcDocument> {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val out = ArrayList<UcDocument>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    val uri = runCatching {
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }.getOrNull() ?: continue
                    out.add(UcDocument(uri, docId, name, mime, size))
                }
            }
        }
        return out
    }

    fun openInput(context: Context, uri: Uri): InputStream? =
        runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()

    fun readBytes(context: Context, uri: Uri, limit: Int): ByteArray? {
        val input = openInput(context, uri) ?: return null
        return input.use { readLimited(it, limit) }
    }

    fun readText(context: Context, uri: Uri, limit: Int): String? =
        readBytes(context, uri, limit)?.toString(Charsets.UTF_8)

    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) {
                        val name = c.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "UC视频"
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw UcUnsupportedException("文件过大，无法作为 m3u8 或密钥读取")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

/**
 * 在用户通过 SAF 授权的文件夹内解析 m3u8 的相对路径（分片 / 密钥）：
 * - 分片名相对 m3u8 所在目录解析；按文档 ID 精确匹配，失败再按文件名兜底；
 * - 网络链接（http/https）与绝对路径不做联网读取：前者提示离线不可用，后者按文件名兜底；
 * - 密钥：先在同目录按 URI 查找，找不到用用户手动选择的密钥文件，仍无则抛可读错误。
 */
class UcFolderResolver(
    private val context: Context,
    treeUri: Uri,
    playlistUri: Uri,
    docs: List<UcDocument>
) {
    private val byDocId: Map<String, UcDocument> = docs.associateBy { it.docId }
    private val byName: Map<String, UcDocument> = docs.associateBy { it.name.lowercase(Locale.ROOT) }
    private val playlistDocId: String = runCatching { DocumentsContract.getDocumentId(playlistUri) }.getOrNull().orEmpty()
    private val baseDir: String = playlistDocId.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    /** 解析播放列表或密钥里的相对路径；网络地址返回 null */
    fun resolve(uriText: String): UcDocument? {
        val raw = uriText.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return null
        val noQuery = raw.substringBefore('?').substringBefore('#')
        val decoded = runCatching { URLDecoder.decode(noQuery, "UTF-8") }.getOrDefault(noQuery).replace('\\', '/')
        val rel = decoded.removePrefix("./")
        val candidate = if (rel.startsWith("/")) rel.trimStart('/') else baseDir + rel
        byDocId[normalizePath(candidate)]?.let { return it }
        val base = decoded.substringAfterLast('/')
        return byName[base.lowercase(Locale.ROOT)]
    }

    fun openSegment(uriText: String): InputStream {
        val lower = uriText.trim().lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            throw UcUnsupportedException("m3u8 中的分片使用网络地址，离线无法导入。请从 UC 导出为 MP4 后导入。")
        }
        val doc = resolve(uriText) ?: throw UcUnsupportedException(
            "找不到分片文件「${uriText.takeLast(48)}」。请确认 m3u8 与 ts 分片在同一文件夹，并使用「选择文件夹」导入。"
        )
        return SafDocuments.openInput(context, doc.uri)
            ?: throw UcUnsupportedException("无法读取分片：${doc.name}")
    }

    fun provideKey(key: HlsKey, userKey: ByteArray?): ByteArray {
        val uriText = key.uri?.trim().orEmpty()
        if (uriText.isNotEmpty()) {
            val lower = uriText.lowercase(Locale.ROOT)
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                val doc = resolve(uriText)
                if (doc != null) {
                    val bytes = SafDocuments.readBytes(context, doc.uri, 4096)
                        ?: throw UcUnsupportedException("无法读取 AES-128 密钥文件「${doc.name}」")
                    return Aes128Key.parse(bytes) ?: throw UcUnsupportedException(
                        "密钥文件「${doc.name}」不是标准 AES-128 密钥（需 16 字节原始密钥或 32 位十六进制文本）。"
                    )
                }
            }
            if (userKey != null) return userKey
            throw UcUnsupportedException(
                if (lower.startsWith("http")) {
                    "密钥地址是网络链接，且未提供密钥文件。请选择 16 字节标准 AES-128 密钥文件，或从 UC 导出为 MP4 后导入。"
                } else {
                    "找不到密钥文件「${uriText.takeLast(48)}」。请把密钥文件放到与 m3u8 同一文件夹，或在导入页选择密钥文件；也可以从 UC 导出为 MP4 后导入。"
                }
            )
        }
        if (userKey != null) return userKey
        throw UcUnsupportedException("m3u8 声明了 AES-128 加密但没有密钥文件。请选择标准密钥文件，或从 UC 导出为 MP4 后导入。")
    }

    private fun normalizePath(path: String): String {
        val parts = path.split('/')
        val stack = ArrayList<String>()
        for (part in parts) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack.add(part)
            }
        }
        return stack.joinToString("/")
    }
}

/**
 * 尽力辅助扫描常见 UC 下载目录（Android 11+ 通常无权读取，失败返回空列表即可，
 * UI 会提示改用 SAF 文件选择器 / 从 UC 导出 MP4）。
 */
object UcLocalScan {
    private val CANDIDATE_DIRS = listOf(
        "/storage/emulated/0/UCDownloads",
        "/storage/emulated/0/Download/UC",
        "/storage/emulated/0/Download/uc",
        "/storage/emulated/0/ucdownloads",
        "/storage/emulated/0/Android/data/com.UCMobile/download"
    )
    private val EXTS = setOf("m3u8", "mp4", "ts", "dat", "uc", "mkv", "flv")

    fun scan(limit: Int = 20): List<File> {
        val out = ArrayList<File>()
        for (dir in CANDIDATE_DIRS) {
            if (out.size >= limit) break
            runCatching {
                val files = File(dir).listFiles() ?: return@runCatching
                files.filter { it.isFile && it.canRead() && it.extension.lowercase(Locale.ROOT) in EXTS }
                    .sortedByDescending { it.lastModified() }
                    .forEach { if (out.size < limit) out.add(it) }
            }
        }
        return out
    }
}
