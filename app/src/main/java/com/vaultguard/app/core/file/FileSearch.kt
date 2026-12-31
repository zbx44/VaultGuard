package com.vaultguard.app.core.file

import com.vaultguard.app.core.model.FileFulltextIndex
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.note.NoteFulltext
import java.util.Locale

/**
 * 文件域检索与命名规范化（纯 Kotlin，无 Android 依赖，可在 JVM 单测中验证）：
 * - 分词复用笔记域同款 [NoteFulltext.weightedTokens]（中文单字 + 双字 bigram，英文/数字小写单词）；
 * - 索引文本 = 文件名 + 文件夹路径 + 类型标签（如 PDF / 表格 / 图片）+ AI 摘要与自动标签（v1.16，若有），
 *   支持按名称、文件夹、类型与 AI 摘要 / 标签查文件；
 * - 虚拟文件夹只是清单里的路径字符串（"" 为根目录），无真实目录结构，重命名/移动都只改加密清单；
 * - 回收站文件不进入倒排索引。
 */
object FileSearch {
    const val INDEX_VERSION = FileFulltextIndex.FILE_FULLTEXT_VERSION
    const val MAX_NAME = 120
    const val MAX_FOLDER = 100
    const val MAX_FOLDER_SEGMENTS = 5
    const val MAX_FOLDER_SEGMENT = 30
    const val MAX_QUERY = 60
    const val MAX_INDEX_CHARS = 4_000
    const val ROOT_LABEL = "根目录"
    const val UNTITLED = "未命名文件"

    data class Hit(val fileId: String, val score: Int, val matchedTokens: List<String>)

    private val WHITESPACE = Regex("\\s+")
    private val ILLEGAL_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")
    private val ROOT_ALIASES = setOf("", "根目录", "根", "root", "/")

    /** 文件名是否合法：非空、≤120 字、不含路径分隔符与控制字符、不是 . 或 .. */
    fun isValidName(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty() || n.length > MAX_NAME) return false
        if (n == "." || n == "..") return false
        if (n.any { it.code < 0x20 }) return false
        return n.none { it in "/\\:*?\"<>|" }
    }

    /** 规范化文件名：空白压缩、非法字符替换为下划线、限制长度并尽量保留扩展名；无法得到有效名称返回空串 */
    fun sanitizeName(raw: String): String {
        var name = cleanSegment(raw)
        if (name.isEmpty() || name == "." || name == "..") return ""
        if (name.length > MAX_NAME) {
            val dot = name.lastIndexOf('.')
            val ext = if (dot in 1 until name.length && name.length - dot <= 16) name.substring(dot) else ""
            name = name.take(MAX_NAME - ext.length) + ext
        }
        return name
    }

    /** 单段名称清洗：先把空白（含制表符/换行）压成空格，再把其余非法字符换成下划线，去首尾空白与 . _ */
    private fun cleanSegment(raw: String): String =
        raw.replace(WHITESPACE, " ").replace(ILLEGAL_NAME_CHARS, "_").trim().trim('.', '_', ' ').trim()

    /**
     * 规范化文件夹路径：统一斜杠、去掉空段与 . / ..、清洗非法字符、限制每段 30 字 / 最多 5 级 / 总长 100 字；
     * "根目录"、"根"、"root"、"/" 与空串都表示根目录（返回 ""）。
     */
    fun normalizeFolder(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.lowercase(Locale.ROOT) in ROOT_ALIASES) return ""
        val segments = cleaned.replace('\\', '/').split('/')
            .map { cleanSegment(it) }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { it.take(MAX_FOLDER_SEGMENT) }
            .take(MAX_FOLDER_SEGMENTS)
        val out = ArrayList<String>()
        var total = 0
        for (seg in segments) {
            val next = total + seg.length + if (out.isEmpty()) 0 else 1
            if (next > MAX_FOLDER) break
            out.add(seg)
            total = next
        }
        return out.joinToString("/")
    }

    fun folderLabel(folder: String): String = folder.ifBlank { ROOT_LABEL }

    /** 上一级文件夹；根目录的上一级仍是根目录 */
    fun parentFolder(folder: String): String {
        val idx = folder.lastIndexOf('/')
        return if (idx <= 0) "" else folder.substring(0, idx)
    }

    /**
     * 取 folder 相对 current 的第一级子文件夹名：
     * folder 等于 current 或不在 current 内时返回空串（调用方据此跳过）。
     */
    fun childName(folder: String, current: String): String {
        if (folder == current) return ""
        val prefix = if (current.isEmpty()) "" else "$current/"
        if (prefix.isNotEmpty() && !folder.startsWith(prefix)) return ""
        return folder.removePrefix(prefix).substringBefore('/')
    }

    /** folder 是否位于 base（含 base 本身）内；base 为空表示根目录范围（即全部文件） */
    fun inFolder(folder: String, base: String): Boolean =
        base.isEmpty() || folder == base || folder.startsWith("$base/")

    /** 按扩展名 / MIME 推断类型标签（用于列表展示、确认卡与搜索索引） */
    fun typeLabel(name: String, mime: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val m = mime.lowercase(Locale.ROOT)
        return when {
            ext == "pdf" -> "PDF"
            ext in setOf("doc", "docx", "odt", "rtf") -> "文档"
            ext in setOf("xls", "xlsx", "csv", "ods") -> "表格"
            ext in setOf("ppt", "pptx", "odp") -> "演示文稿"
            ext in setOf("txt", "md", "log", "json", "xml") -> "文本"
            ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic") || m.startsWith("image/") -> "图片"
            ext in setOf("mp4", "mkv", "mov", "avi", "webm", "3gp") || m.startsWith("video/") -> "视频"
            ext in setOf("mp3", "wav", "flac", "aac", "m4a", "ogg") || m.startsWith("audio/") -> "音频"
            ext in setOf("zip", "rar", "7z", "tar", "gz") -> "压缩包"
            ext == "apk" -> "安装包"
            ext in setOf("kt", "java", "py", "js", "ts", "html", "css", "sh", "bat") -> "代码"
            else -> "文件"
        }
    }

    private fun indexText(meta: FileMeta): String = buildString {
        append(meta.name)
        append('\n')
        if (meta.folder.isNotBlank()) {
            append(meta.folder.replace('/', ' '))
            append('\n')
        }
        append(typeLabel(meta.name, meta.mime))
        // v1.16：AI 摘要与自动标签也进入索引（无摘要 / 标签的文件索引内容与之前一致）
        if (meta.aiTags.isNotEmpty()) {
            append('\n')
            append(meta.aiTags.joinToString(" "))
        }
        if (meta.aiSummary.isNotBlank()) {
            append('\n')
            append(meta.aiSummary)
        }
    }

    /** 由一组文件元数据全量重建倒排索引（回收站文件不入索引） */
    fun build(metas: List<FileMeta>, now: Long = System.currentTimeMillis()): FileFulltextIndex {
        var index = FileFulltextIndex(version = INDEX_VERSION, updatedAt = now)
        for (meta in metas) {
            if (meta.isTrashed) continue
            index = upsert(index, meta, now)
        }
        return index
    }

    /** 新增 / 更新一个文件的倒排记录（重命名或移动后旧词元会被清除）；回收站文件等价于移除 */
    fun upsert(index: FileFulltextIndex, meta: FileMeta, now: Long = System.currentTimeMillis()): FileFulltextIndex {
        val cleaned = removeTokens(index, meta.id)
        if (meta.isTrashed) return cleaned.copy(version = INDEX_VERSION, updatedAt = now)
        val tokens = NoteFulltext.weightedTokens(indexText(meta).take(MAX_INDEX_CHARS))
        val postings = cleaned.postings.toMutableMap()
        val tokenList = tokens.keys.toList()
        for (token in tokenList) {
            val ids = postings[token].orEmpty()
            if (meta.id !in ids) postings[token] = ids + meta.id
        }
        return FileFulltextIndex(
            version = INDEX_VERSION,
            updatedAt = now,
            postings = postings,
            tokensByFile = cleaned.tokensByFile + (meta.id to tokenList)
        )
    }

    /** 删除一个文件的全部倒排记录 */
    fun remove(index: FileFulltextIndex, fileId: String, now: Long = System.currentTimeMillis()): FileFulltextIndex =
        removeTokens(index, fileId).copy(version = INDEX_VERSION, updatedAt = now)

    private fun removeTokens(index: FileFulltextIndex, fileId: String): FileFulltextIndex {
        val recorded = index.tokensByFile.containsKey(fileId)
        val oldTokens = index.tokensByFile[fileId].orEmpty()
        if (!recorded && oldTokens.isEmpty()) return index
        val postings = index.postings.toMutableMap()
        for (token in oldTokens) {
            val ids = postings[token] ?: continue
            val remaining = ids.filterNot { it == fileId }
            if (remaining.isEmpty()) postings.remove(token) else postings[token] = remaining
        }
        if (!recorded) {
            for ((token, ids) in postings.entries.toList()) {
                if (fileId !in ids) continue
                val remaining = ids.filterNot { it == fileId }
                if (remaining.isEmpty()) postings.remove(token) else postings[token] = remaining
            }
        }
        return index.copy(postings = postings, tokensByFile = index.tokensByFile - fileId)
    }

    /** 检索：OR 语义 + 词元权重打分；查询含双字 / 单词时只用权重 2 词元匹配；按分数降序、同分按 fileId 升序 */
    fun search(index: FileFulltextIndex, query: String): List<Hit> {
        val queryTokens = NoteFulltext.weightedTokens(query.take(MAX_QUERY))
        if (queryTokens.isEmpty()) return emptyList()
        val effective = if (queryTokens.values.any { it >= 2 }) {
            queryTokens.filterValues { it >= 2 }
        } else {
            queryTokens
        }
        val scores = HashMap<String, Int>()
        val matched = HashMap<String, MutableList<String>>()
        for ((token, weight) in effective) {
            val ids = index.postings[token] ?: continue
            for (id in ids) {
                scores[id] = (scores[id] ?: 0) + weight
                matched.getOrPut(id) { mutableListOf() }.add(token)
            }
        }
        return scores.map { (id, score) -> Hit(id, score, matched[id].orEmpty().sorted()) }
            .sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.fileId })
    }
}
