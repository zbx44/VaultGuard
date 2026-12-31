package com.vaultguard.app.core.file

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** 可内置查看的文件类别（判定只看扩展名 / MIME，不读取内容） */
enum class FileViewKind(val label: String) {
    TEXT("纯文本"),
    MARKDOWN("Markdown 文本"),
    HTML("网页"),
    DOCX("Word 文档"),
    XLSX("Excel 表格"),
    PPTX("PowerPoint 演示文稿"),
    NONE("不支持直接查看")
}

/** 文件查看结果：text 为可显示的纯文本；truncated 表示原文超过上限已截断；message 非 null 表示不可查看的原因 */
data class FileView(
    val kind: FileViewKind,
    val text: String = "",
    val truncated: Boolean = false,
    /** 非 null 表示不能直接查看的原因（此时 text 为空） */
    val message: String? = null
) {
    val viewable: Boolean get() = message == null
}

data class ExtractResult(val text: String, val truncated: Boolean = false)

/**
 * 文件内置查看与文本提取（纯 Kotlin，无 Android 依赖，可在 JVM 单测中验证）：
 * - 纯文本 / Markdown / 代码类：按 UTF-8（带 BOM 识别）解码，明显不是 UTF-8 时回退 GB18030；
 * - HTML：剥离 script/style/注释与标签，解码常见实体，按块级标签保留换行（不加载外部资源、不执行脚本）；
 * - Office（docx / xlsx / pptx）：用 JDK/Android 自带的 ZipInputStream + DOM 解析 OOXML 提取文字，
 *   不引入第三方库、不落临时文件；只读取需要的 XML 条目并限制解压体积；
 * - PDF、旧版二进制 Office（doc/xls/ppt）、压缩包、安装包等不在此列，由界面引导下载后用其他应用打开。
 */
object FilePreview {

    /** 纯文本 / HTML 解密读取的最大字节数，超过则提示下载后查看 */
    const val MAX_TEXT_BYTES = 512 * 1024

    /** Office 文档解密读取的最大字节数（原文件大小），超过则提示下载后查看 */
    const val MAX_OFFICE_BYTES = 8 * 1024 * 1024

    /** 预览界面最多展示的字符数 */
    const val MAX_TEXT_CHARS = 20_000

    /** 提供给 RAG 语料的单文件最多字符数（与 KnowledgeCorpus.MAX_FILE_CHARS 保持一致） */
    const val MAX_RAG_CHARS = 4_000

    /** 单个 XML 条目解压后的最大字节数，防止压缩包炸弹 */
    private const val MAX_ZIP_ENTRY_BYTES = 8 * 1024 * 1024

    private val TEXT_EXTS = setOf(
        "txt", "text", "log", "json", "xml", "csv", "tsv", "ini", "cfg", "conf", "properties",
        "yaml", "yml", "toml", "srt", "ass", "java", "kt", "kts", "py", "js", "ts", "css",
        "sh", "bat", "sql", "c", "cpp", "h", "hpp", "go", "rs", "php", "rb", "gradle", "pro"
    )
    private val MARKDOWN_EXTS = setOf("md", "markdown", "mdown", "mkd")
    private val HTML_EXTS = setOf("html", "htm", "xhtml", "shtml")
    private val DOCX_EXTS = setOf("docx", "docm", "dotx")
    private val XLSX_EXTS = setOf("xlsx", "xlsm", "xltx")
    private val PPTX_EXTS = setOf("pptx", "pptm", "potx", "ppsx")

    private val SCRIPT_STYLE = Regex("(?is)<(script|style|noscript|template)[^>]*>.*?</\\1>")
    private val HTML_COMMENT = Regex("(?s)<!--.*?-->")
    private val BLOCK_BREAK = Regex(
        "(?i)</(p|div|li|tr|table|section|article|header|footer|h[1-6]|title|blockquote|pre|ul|ol|dl|dd|dt)>"
    )
    private val BR_TAG = Regex("(?i)<br\\s*/?>")
    private val CELL_END = Regex("(?i)</t[dh]>")
    private val ANY_TAG = Regex("(?s)<[^>]+>")
    private val HTML_ENTITY = Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);")
    private val MULTI_BLANK = Regex("\\n{3,}")

    /** 按扩展名（其次 MIME）判断能否在应用内直接查看 */
    fun viewKind(name: String, mime: String = ""): FileViewKind {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val m = mime.lowercase(Locale.ROOT)
        return when {
            ext in MARKDOWN_EXTS -> FileViewKind.MARKDOWN
            ext in HTML_EXTS -> FileViewKind.HTML
            ext in DOCX_EXTS -> FileViewKind.DOCX
            ext in XLSX_EXTS -> FileViewKind.XLSX
            ext in PPTX_EXTS -> FileViewKind.PPTX
            ext in TEXT_EXTS -> FileViewKind.TEXT
            ext.isNotEmpty() -> FileViewKind.NONE
            else -> when {
                m.startsWith("text/html") -> FileViewKind.HTML
                m.startsWith("text/markdown") -> FileViewKind.MARKDOWN
                m.startsWith("text/") || m == "application/json" || m == "application/xml" -> FileViewKind.TEXT
                DOCX_MIME.any { m == it } -> FileViewKind.DOCX
                XLSX_MIME.any { m == it } -> FileViewKind.XLSX
                PPTX_MIME.any { m == it } -> FileViewKind.PPTX
                else -> FileViewKind.NONE
            }
        }
    }

    fun canView(name: String, mime: String = ""): Boolean = viewKind(name, mime) != FileViewKind.NONE

    /** 该类型是否需要在应用内解密读取内容做 RAG 语料（与能否查看完全一致） */
    fun extractable(name: String, mime: String = ""): Boolean = canView(name, mime)

    /**
     * 从明文内容提取可显示文本；kind 为 NONE、压缩数据损坏或缺少关键条目时返回 null。
     * 文本类按 [maxChars] 截断（尽量在换行处断开），Office 文档先提取全文再统一截断。
     */
    fun extract(kind: FileViewKind, bytes: ByteArray, maxChars: Int = MAX_TEXT_CHARS): ExtractResult? {
        if (kind == FileViewKind.NONE) return null
        val text = runCatching {
            when (kind) {
                FileViewKind.TEXT, FileViewKind.MARKDOWN -> decodeText(bytes)
                FileViewKind.HTML -> htmlToText(decodeText(bytes))
                FileViewKind.DOCX -> extractDocx(bytes)
                FileViewKind.XLSX -> extractXlsx(bytes)
                FileViewKind.PPTX -> extractPptx(bytes)
                FileViewKind.NONE -> null
            }
        }.getOrNull() ?: return null
        return clamp(text, maxChars)
    }

    private fun clamp(text: String, maxChars: Int): ExtractResult {
        if (text.length <= maxChars) return ExtractResult(text, false)
        val head = text.substring(0, maxChars)
        val cut = head.lastIndexOf('\n')
        val kept = if (cut >= maxChars * 3 / 4) head.substring(0, cut) else head
        return ExtractResult(kept.trimEnd(), true)
    }

    /** 文本解码：识别 UTF-8 / UTF-16 BOM；不是合法 UTF-8 且替换符较多时回退 GB18030（常见中文 txt） */
    fun decodeText(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        val bad = utf8.count { it == '\uFFFD' }
        if (bad > 0 && bad * 20L > utf8.length.coerceAtLeast(1)) {
            runCatching { String(bytes, Charset.forName("GB18030")) }.getOrNull()?.let { gbk ->
                if (gbk.count { it == '\uFFFD' } < bad) return gbk
            }
        }
        return utf8
    }

    /** HTML 转纯文本：去脚本/样式/注释/标签，保留块级换行与表格单元格分隔，解码常见实体 */
    fun htmlToText(html: String): String {
        if (html.isEmpty()) return ""
        var s = html.replace(SCRIPT_STYLE, " ").replace(HTML_COMMENT, " ")
        s = BR_TAG.replace(s, "\n")
        s = BLOCK_BREAK.replace(s, "\n")
        s = CELL_END.replace(s, "\t")
        s = ANY_TAG.replace(s, "")
        s = decodeEntities(s)
        val lines = s.split('\n').map { line ->
            line.replace('\u00A0', ' ').replace(Regex("[ \\t]+"), " ").trim()
        }
        val out = lines.joinToString("\n").replace(MULTI_BLANK, "\n\n").trim()
        return out
    }

    private fun decodeEntities(text: String): String = HTML_ENTITY.replace(text) { m ->
        val body = m.groupValues[1]
        when {
            body.startsWith("#x") || body.startsWith("#X") ->
                body.substring(2).toIntOrNull(16)?.let { cp -> codePointString(cp) } ?: m.value
            body.startsWith("#") ->
                body.substring(1).toIntOrNull()?.let { cp -> codePointString(cp) } ?: m.value
            else -> when (body.lowercase(Locale.ROOT)) {
                "nbsp" -> " "
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "mdash" -> "—"
                "ndash" -> "–"
                "hellip" -> "…"
                "ldquo" -> "“"
                "rdquo" -> "”"
                "lsquo" -> "‘"
                "rsquo" -> "’"
                "middot" -> "·"
                "times" -> "×"
                "yen" -> "¥"
                else -> m.value
            }
        }
    }

    private fun codePointString(cp: Int): String? =
        if (cp in 0..0x10FFFF && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else null

    // ---------------- OOXML 文本提取 ----------------

    private fun parseXml(bytes: ByteArray): org.w3c.dom.Document? = runCatching {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isExpandEntityReferences = false
        // 禁用 DOCTYPE / 外部实体（Android 与 JDK 支持的 feature 不完全一致，逐个尝试）
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }.getOrNull()

    /** 只解压需要的条目，单个条目超过上限直接跳过（防止 zip 炸弹） */
    private fun readZip(bytes: ByteArray, wanted: (String) -> Boolean): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || !wanted(entry.name)) continue
                val data = readLimited(zip, MAX_ZIP_ENTRY_BYTES)
                if (data != null) out[entry.name] = data
            }
        }
        return out
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun extractDocx(bytes: ByteArray): String? {
        val xml = readZip(bytes) { it == "word/document.xml" }["word/document.xml"] ?: return null
        val doc = parseXml(xml) ?: return null
        val paragraphs = doc.getElementsByTagName("w:p")
        val sb = StringBuilder()
        for (i in 0 until paragraphs.length) {
            val p = paragraphs.item(i) as? Element ?: continue
            val texts = p.getElementsByTagName("w:t")
            val line = StringBuilder()
            for (j in 0 until texts.length) {
                line.append(texts.item(j).textContent.orEmpty())
            }
            sb.append(line.toString().trimEnd()).append('\n')
        }
        return normalizeLines(sb.toString())
    }

    private fun extractXlsx(bytes: ByteArray): String? {
        val entries = readZip(bytes) { name ->
            name == "xl/sharedStrings.xml" || name == "xl/workbook.xml" ||
                (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
        }
        val shared = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) }.orEmpty()
        val sheetNames = entries["xl/workbook.xml"]?.let { parseSheetNames(it) }.orEmpty()
        val sheets = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedBy { sheetIndex(it) }
        if (sheets.isEmpty()) return null
        val sb = StringBuilder()
        sheets.forEachIndexed { index, entry ->
            val rows = entries[entry]?.let { parseSheetRows(it, shared) }.orEmpty()
            if (rows.isEmpty()) return@forEachIndexed
            val name = sheetNames.getOrNull(index)?.takeIf { it.isNotBlank() } ?: "工作表 ${index + 1}"
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append("— ").append(name).append(" —\n")
            sb.append(rows.joinToString("\n"))
        }
        return normalizeLines(sb.toString())
    }

    private fun extractPptx(bytes: ByteArray): String? {
        val entries = readZip(bytes) {
            it.startsWith("ppt/slides/slide") && it.endsWith(".xml")
        }
        val slides = entries.keys
            .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedBy { Regex("slide(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE }
        if (slides.isEmpty()) return null
        val sb = StringBuilder()
        slides.forEachIndexed { index, slide ->
            val doc = entries[slide]?.let { parseXml(it) } ?: return@forEachIndexed
            val paragraphs = doc.getElementsByTagName("a:p")
            val lines = ArrayList<String>()
            for (i in 0 until paragraphs.length) {
                val p = paragraphs.item(i) as? Element ?: continue
                val texts = p.getElementsByTagName("a:t")
                val line = StringBuilder()
                for (j in 0 until texts.length) line.append(texts.item(j).textContent.orEmpty())
                val trimmed = line.toString().trim()
                if (trimmed.isNotEmpty()) lines.add(trimmed)
            }
            if (lines.isEmpty()) return@forEachIndexed
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append("— 第 ").append(index + 1).append(" 页 —\n")
            sb.append(lines.joinToString("\n"))
        }
        return normalizeLines(sb.toString())
    }

    private fun parseSharedStrings(xml: ByteArray): List<String> {
        val doc = parseXml(xml) ?: return emptyList()
        val items = doc.getElementsByTagName("si")
        val out = ArrayList<String>(items.length)
        for (i in 0 until items.length) {
            val si = items.item(i) as? Element ?: continue
            val texts = si.getElementsByTagName("t")
            val sb = StringBuilder()
            for (j in 0 until texts.length) sb.append(texts.item(j).textContent.orEmpty())
            out.add(sb.toString())
        }
        return out
    }

    private fun parseSheetNames(xml: ByteArray): List<String> {
        val doc = parseXml(xml) ?: return emptyList()
        val sheets = doc.getElementsByTagName("sheet")
        val out = ArrayList<String>(sheets.length)
        for (i in 0 until sheets.length) {
            val el = sheets.item(i) as? Element ?: continue
            out.add(el.getAttribute("name"))
        }
        return out
    }

    private fun parseSheetRows(xml: ByteArray, shared: List<String>): List<String> {
        val doc = parseXml(xml) ?: return emptyList()
        val rows = doc.getElementsByTagName("row")
        val out = ArrayList<String>(rows.length)
        for (i in 0 until rows.length) {
            val row = rows.item(i) as? Element ?: continue
            val cells = row.getElementsByTagName("c")
            val values = ArrayList<String>(cells.length)
            for (j in 0 until cells.length) {
                val c = cells.item(j) as? Element ?: continue
                values.add(cellText(c, shared))
            }
            val line = values.joinToString("\t").trimEnd('\t', ' ')
            if (line.isNotBlank()) out.add(line)
        }
        return out
    }

    private fun cellText(cell: Element, shared: List<String>): String {
        val type = cell.getAttribute("t")
        if (type == "inlineStr") {
            val texts = cell.getElementsByTagName("t")
            val sb = StringBuilder()
            for (i in 0 until texts.length) sb.append(texts.item(i).textContent.orEmpty())
            return sb.toString()
        }
        val raw = directChildText(cell, "v")
        return when (type) {
            "s" -> raw.trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
            "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
            "str" -> raw
            else -> raw
        }
    }

    private fun directChildText(parent: Element, tag: String): String {
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element && node.nodeName == tag) return node.textContent.orEmpty()
            node = node.nextSibling
        }
        return ""
    }

    private fun sheetIndex(path: String): Int =
        Regex("sheet(\\d+)\\.xml$").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE

    private fun normalizeLines(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')
            .split('\n')
            .joinToString("\n") { it.trimEnd() }
            .replace(MULTI_BLANK, "\n\n")
            .trim()

    private val DOCX_MIME = listOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-word.document.macroenabled.12"
    )
    private val XLSX_MIME = listOf(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-excel.sheet.macroenabled.12"
    )
    private val PPTX_MIME = listOf(
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.ms-powerpoint.presentation.macroenabled.12"
    )
}
