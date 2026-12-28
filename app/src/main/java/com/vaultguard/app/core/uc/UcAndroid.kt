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
        return listChildren(context, treeUri, treeDocId)
    }

    /**
     * 列出指定目录文档（parentDocId，可为所选文件夹本身或其任意子目录）的直接子项。
     * m3u8 中引用的分片/密钥可能位于与 m3u8 同级的子目录（如 xxx.m3u8_contents/0），
     * 需要按需进入子目录，而不能只扫描所选文件夹的第一层。
     */
    fun listChildren(context: Context, treeUri: Uri, parentDocId: String): List<UcDocument> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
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
 * - 分片/密钥名相对 m3u8 所在目录解析：先按文档 ID 精确匹配，再沿相对路径按名称逐级进入子目录
 *   （UC 新版导出为 xxx.m3u8 + 同级 xxx.m3u8_contents/0、0.key… 目录结构），最后在所选文件夹按文件名兜底；
 * - 子目录内容按需列出并缓存，避免 500+ 分片反复查询 SAF；
 * - 网络链接（http/https）不做联网读取：提示离线不可用；
 * - 密钥：先按 URI 查找（同样支持子目录），找不到用用户手动选择的密钥文件，仍无则抛可读错误。
 */
class UcFolderResolver(
    private val context: Context,
    private val treeUri: Uri,
    playlistUri: Uri,
    docs: List<UcDocument>
) {
    private val byDocId: MutableMap<String, UcDocument> = HashMap<String, UcDocument>().apply {
        docs.forEach { put(normalizePath(it.docId), it) }
    }
    private val byName: Map<String, UcDocument> = docs.associateBy { it.name.lowercase(Locale.ROOT) }
    private val playlistDocId: String = runCatching { DocumentsContract.getDocumentId(playlistUri) }.getOrNull().orEmpty()
    private val baseDir: String = playlistDocId.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    private val treeDocId: String = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
    private val dirChildren: MutableMap<String, List<UcDocument>> = HashMap()
    private val resolveCache: MutableMap<String, UcDocument?> = HashMap()

    init {
        if (treeDocId.isNotEmpty()) dirChildren[normalizePath(treeDocId)] = docs
    }

    /** 解析播放列表或密钥里的相对路径；网络地址返回 null */
    fun resolve(uriText: String): UcDocument? {
        val raw = uriText.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return null
        val noQuery = raw.substringBefore('?').substringBefore('#')
        val decoded = runCatching { URLDecoder.decode(noQuery, "UTF-8") }.getOrDefault(noQuery).replace('\\', '/')
        val rel = decoded.removePrefix("./")
        val normalizedRel = normalizePath(rel)
        if (normalizedRel.isEmpty()) return null
        if (resolveCache.containsKey(normalizedRel)) return resolveCache[normalizedRel]

        // 1) 文档 ID 精确匹配：m3u8 同目录下的分片/密钥（路径型 provider 也可直接命中子目录）
        val candidate = if (rel.startsWith("/")) normalizedRel else normalizePath(baseDir + rel)
        byDocId[candidate]?.let {
            resolveCache[normalizedRel] = it
            return it
        }

        // 2) 从 m3u8 所在目录（所选文件夹）沿相对路径逐级查找，支持 xxx.m3u8_contents/0 这类子目录
        val segments = normalizedRel.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isNotEmpty()) {
            var current: List<UcDocument> = dirChildren[normalizePath(treeDocId)] ?: emptyList()
            var reached = true
            for (i in 0 until segments.lastIndex) {
                val dir = current.firstOrNull { isDirectory(it) && it.name.equals(segments[i], ignoreCase = true) }
                if (dir == null) {
                    reached = false
                    break
                }
                current = childrenOf(dir.docId)
            }
            if (reached) {
                val fileName = segments.last()
                val found = current.firstOrNull { !isDirectory(it) && it.name.equals(fileName, ignoreCase = true) }
                if (found != null) {
                    resolveCache[normalizedRel] = found
                    return found
                }
            }
        }

        // 3) 兜底：所选文件夹根目录下的同名文件
        val fallback = byName[normalizedRel.substringAfterLast('/').lowercase(Locale.ROOT)]
        resolveCache[normalizedRel] = fallback
        return fallback
    }

    private fun childrenOf(dirDocId: String): List<UcDocument> {
        val key = normalizePath(dirDocId)
        dirChildren[key]?.let { return it }
        val children = runCatching { SafDocuments.listChildren(context, treeUri, dirDocId) }.getOrDefault(emptyList())
        dirChildren[key] = children
        children.forEach { byDocId[normalizePath(it.docId)] = it }
        return children
    }

    private fun isDirectory(doc: UcDocument): Boolean =
        doc.mime == DocumentsContract.Document.MIME_TYPE_DIR

    fun openSegment(uriText: String): InputStream {
        val lower = uriText.trim().lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            throw UcUnsupportedException("m3u8 中的分片使用网络地址，离线无法导入。请从 UC 导出为 MP4 后导入。")
        }
        val doc = resolve(uriText) ?: throw UcUnsupportedException(
            "找不到分片文件「${uriText.takeLast(48)}」。请确认 m3u8 文件及分片（或 m3u8 同级的 _contents 分片子目录）都在所选文件夹内，并使用「选择文件夹」重新授权导入。"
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
