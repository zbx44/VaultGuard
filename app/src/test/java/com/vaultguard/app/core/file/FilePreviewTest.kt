package com.vaultguard.app.core.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FilePreviewTest {

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun docxBytes(vararg paragraphs: String): ByteArray {
        val body = paragraphs.joinToString("") { p -> "<w:p><w:r><w:t>$p</w:t></w:r></w:p>" }
        val xml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""" +
            "<w:body>$body</w:body></w:document>"
        return zipOf(
            "[Content_Types].xml" to "<Types/>",
            "word/document.xml" to xml
        )
    }

    private fun xlsxBytes(): ByteArray {
        val shared = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            "<si><t>姓名</t></si><si><t>张三</t></si><si><r><t>备</t></r><r><t>注</t></r></si></sst>"
        val workbook = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<sheets><sheet name="预算" sheetId="1"/><sheet name="明细" sheetId="2"/></sheets></workbook>"""
        val sheet1 = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<worksheet><sheetData>""" +
            """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>""" +
            """<row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>42.5</v></c><c r="C2" t="b"><v>1</v></c></row>""" +
            "</sheetData></worksheet>"
        val sheet2 = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>直接写入的文本</t></is></c></row></sheetData></worksheet>"""
        return zipOf(
            "xl/sharedStrings.xml" to shared,
            "xl/workbook.xml" to workbook,
            "xl/worksheets/sheet1.xml" to sheet1,
            "xl/worksheets/sheet2.xml" to sheet2
        )
    }

    private fun pptxBytes(): ByteArray {
        val slide1 = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" """ +
            """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree>""" +
            "<p:sp><p:txBody><a:p><a:r><a:t>年度总结</a:t></a:r><a:r><a:t>汇报</a:t></a:r></a:p>" +
            "<a:p><a:r><a:t>第二段</a:t></a:r></a:p></p:txBody></p:sp>" +
            "</p:spTree></p:cSld></p:sld>"
        val slide2 = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" """ +
            """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree>""" +
            "<p:sp><p:txBody><a:p><a:r><a:t>明年计划</a:t></a:r></a:p></p:txBody></p:sp>" +
            "</p:spTree></p:cSld></p:sld>"
        return zipOf(
            "ppt/slides/slide2.xml" to slide2,
            "ppt/slides/slide1.xml" to slide1,
            "ppt/slides/_rels/slide1.xml.rels" to "<Relationships/>"
        )
    }

    @Test
    fun classifiesViewableKindsByExtensionAndMime() {
        assertEquals(FileViewKind.TEXT, FilePreview.viewKind("说明.txt", "text/plain"))
        assertEquals(FileViewKind.TEXT, FilePreview.viewKind("配置.JSON", "application/json"))
        assertEquals(FileViewKind.MARKDOWN, FilePreview.viewKind("README.md", "text/markdown"))
        assertEquals(FileViewKind.HTML, FilePreview.viewKind("index.html", "text/html"))
        assertEquals(FileViewKind.HTML, FilePreview.viewKind("page.HTM", "application/octet-stream"))
        assertEquals(FileViewKind.DOCX, FilePreview.viewKind("周报.docx", "application/octet-stream"))
        assertEquals(FileViewKind.XLSX, FilePreview.viewKind("预算表.xlsx", ""))
        assertEquals(FileViewKind.PPTX, FilePreview.viewKind("汇报.pptx", ""))

        // PDF / 旧版二进制 Office / 压缩包 / 安装包 / 图片视频不内置查看
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("合同.pdf", "application/pdf"))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("旧文档.doc", "application/msword"))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("旧表格.xls", ""))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("旧演示.ppt", ""))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("资料.zip", "application/zip"))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("安装包.apk", "application/vnd.android.package-archive"))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("照片.jpg", "image/jpeg"))
        assertFalse(FilePreview.canView("视频.mp4", "video/mp4"))
        assertTrue(FilePreview.canView("笔记.md", ""))
        assertTrue(FilePreview.extractable("计划.xlsx", ""))

        // 没有扩展名时按 MIME 兜底
        assertEquals(FileViewKind.TEXT, FilePreview.viewKind("readme", "text/plain"))
        assertEquals(FileViewKind.HTML, FilePreview.viewKind("page", "text/html"))
        assertEquals(FileViewKind.DOCX, FilePreview.viewKind(
            "document", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        ))
        assertEquals(FileViewKind.NONE, FilePreview.viewKind("blob", "application/octet-stream"))
    }

    @Test
    fun decodesUtf8BomAndGbkText() {
        val utf8 = "第一行：会议纪要\n第二行：待办事项".toByteArray(Charsets.UTF_8)
        assertEquals("第一行：会议纪要\n第二行：待办事项", FilePreview.decodeText(utf8))

        // UTF-8 BOM 不进入正文
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "标题内容".toByteArray(Charsets.UTF_8)
        assertEquals("标题内容", FilePreview.decodeText(withBom))

        // 不是合法 UTF-8 的中文 txt（GB18030）回退解码不乱码
        val gbkBytes = "这是一段用国标编码保存的中文文本内容，请正确显示。".toByteArray(Charset.forName("GB18030"))
        assertEquals("这是一段用国标编码保存的中文文本内容，请正确显示。", FilePreview.decodeText(gbkBytes))

        // UTF-16 LE BOM
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "宽字符文本".toByteArray(Charsets.UTF_16LE)
        assertEquals("宽字符文本", FilePreview.decodeText(utf16))
    }

    @Test
    fun extractsVisibleTextFromHtmlWithoutScriptsOrStyles() {
        val html = """
            <!DOCTYPE html>
            <html><head><title>收货须知</title>
            <style>p { color: red; }</style>
            <script>alert('xss')</script></head>
            <body>
              <h1>收货须知</h1>
              <p>请在&nbsp;3&nbsp;天内确认&amp;提交，价格 &lt; 100 元。</p>
              <ul><li>第一项</li><li>第二项 &#20013;&#x6587;</li></ul>
            </body></html>
        """.trimIndent()
        val result = FilePreview.extract(FileViewKind.HTML, html.toByteArray(Charsets.UTF_8))
        assertNotNull(result)
        val text = result!!.text
        assertTrue(text.contains("收货须知"))
        assertTrue(text.contains("请在 3 天内确认&提交，价格 < 100 元。"))
        assertTrue(text.contains("第一项\n第二项 中文"))
        assertFalse("脚本内容不应出现", text.contains("alert"))
        assertFalse("样式内容不应出现", text.contains("color: red"))
        assertFalse("标签不应残留", text.contains("<p>"))
        assertTrue(text.startsWith("收货须知"))
    }

    @Test
    fun extractsDocxParagraphs() {
        val bytes = docxBytes("周报", "本周完成加密文件查看", "下周计划：支持下载")
        val result = FilePreview.extract(FileViewKind.DOCX, bytes)
        assertNotNull(result)
        assertEquals("周报\n本周完成加密文件查看\n下周计划：支持下载", result!!.text)
        assertFalse(result.truncated)
    }

    @Test
    fun extractsXlsxSharedStringsNumbersBooleansAndInlineStrings() {
        val result = FilePreview.extract(FileViewKind.XLSX, xlsxBytes())
        assertNotNull(result)
        val text = result!!.text
        assertTrue(text.contains("— 预算 —"))
        assertTrue(text.contains("姓名\t张三"))
        assertTrue(text.contains("备注\t42.5\tTRUE"))
        assertTrue(text.contains("— 明细 —"))
        assertTrue(text.contains("直接写入的文本"))
        // 预算表在前、明细表在后
        assertTrue(text.indexOf("— 预算 —") < text.indexOf("— 明细 —"))
    }

    @Test
    fun extractsPptxSlidesInOrder() {
        val result = FilePreview.extract(FileViewKind.PPTX, pptxBytes())
        assertNotNull(result)
        val text = result!!.text
        assertEquals("— 第 1 页 —\n年度总结汇报\n第二段\n— 第 2 页 —\n明年计划", text)
    }

    @Test
    fun truncatesLongTextOnLineBoundaryAndFlagsTruncated() {
        val text = (1..100).joinToString("\n") { "第${it}行：这里是较长的说明文字内容" }
        val result = FilePreview.extract(FileViewKind.TEXT, text.toByteArray(Charsets.UTF_8), maxChars = 80)
        assertNotNull(result)
        assertTrue(result!!.truncated)
        assertTrue(result.text.length <= 80)
        // 在完整行处截断，不留半行
        val lines = result.text.split('\n')
        assertTrue(lines.last() == "第${lines.size}行：这里是较长的说明文字内容")
        // 短文本不截断
        val short = FilePreview.extract(FileViewKind.TEXT, "很短".toByteArray(Charsets.UTF_8), maxChars = 80)
        assertEquals("很短", short!!.text)
        assertFalse(short.truncated)
    }

    @Test
    fun extractReturnsNullForCorruptOfficeOrUnsupportedKind() {
        assertNull(FilePreview.extract(FileViewKind.DOCX, "不是 zip 的损坏文件".toByteArray()))
        assertNull(FilePreview.extract(FileViewKind.XLSX, zipOf("readme.txt" to "没有工作表")))
        assertNull(FilePreview.extract(FileViewKind.PPTX, zipOf("word/document.xml" to "<a/>")))
        assertNull(FilePreview.extract(FileViewKind.NONE, "任意内容".toByteArray()))
        // 空文本返回空串而不是 null（由调用方提示“没有可显示的文本”）
        val empty = FilePreview.extract(FileViewKind.TEXT, ByteArray(0))
        assertNotNull(empty)
        assertEquals("", empty!!.text)
    }

    @Test
    fun previewConstantsKeepSafeLimits() {
        assertEquals(512 * 1024, FilePreview.MAX_TEXT_BYTES)
        assertEquals(8 * 1024 * 1024, FilePreview.MAX_OFFICE_BYTES)
        assertEquals(20_000, FilePreview.MAX_TEXT_CHARS)
        assertTrue(FilePreview.MAX_RAG_CHARS <= FilePreview.MAX_TEXT_CHARS)
    }
}
