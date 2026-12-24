package com.clickey.launcher

import com.clickey.launcher.cli.CliAdapterCatalog
import com.clickey.launcher.cli.CliExtManifest
import com.clickey.launcher.data.PdfDocumentReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class PdfDocumentReaderTest {
    @Test
    fun `content stream extracts literal escaped hex and TJ strings`() {
        val stream = """
            BT /F1 12 Tf
            (Hello) Tj
            (a\(b\)\n\101) '
            <FEFF4F60597D> Tj
            [(Foo) -300 (Bar)] TJ
            ET
        """.trimIndent()
        val text = PdfDocumentReader.extractTextFromContentStream(stream)
        assertTrue(text.contains("Hello"))
        assertTrue(text.contains("a(b)\nA"))
        assertTrue(text.contains("你好"))
        assertTrue(text.contains("Foo Bar"))
    }

    @Test
    fun `flate compressed pdf stream is inflated and parsed`() {
        val content = "BT (Compressed PDF Text) Tj ET".toByteArray(Charsets.US_ASCII)
        val deflater = Deflater()
        deflater.setInput(content)
        deflater.finish()
        val compressed = ByteArrayOutputStream()
        val buf = ByteArray(256)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            compressed.write(buf, 0, n)
        }
        deflater.end()
        val payload = compressed.toByteArray()
        val header = "1 0 obj\n<< /Length ${payload.size} /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.US_ASCII)
        val footer = "\nendstream\nendobj\n".toByteArray(Charsets.US_ASCII)
        val pdfBytes = header + payload + footer

        val extracted = PdfDocumentReader.extractPdfText(pdfBytes, 10_000)
        assertEquals("Compressed PDF Text", extracted)
    }

    @Test
    fun `docx xml extracts paragraphs tabs escapes and skips tracked deletions`() {
        val xml = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>关于开展2026年度绩效考核的通知</w:t></w:r></w:p>
                <w:p><w:r><w:t xml:space="preserve">各部门 &amp; 员工：</w:t></w:r><w:del><w:r><w:delText>草稿</w:delText></w:r></w:del></w:p>
                <w:p><w:r><w:t>一、考核时间</w:t></w:r><w:r><w:tab/><w:t>12月20日</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val text = com.clickey.launcher.data.OfficeDocumentReader.extractDocxText(xml)
        assertEquals("关于开展2026年度绩效考核的通知\n各部门 & 员工：\n一、考核时间\t12月20日", text)
    }

    @Test
    fun `xlsx zip extracts sheets with shared inline numeric and boolean cells`() {
        val wb = """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets><sheet name="绩效汇总" sheetId="1"/></sheets></workbook>"""
        val sst = """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>姓名</t></si><si><r><t>考核</t></r><r><t>结果</t></r></si></sst>"""
        val sheet = """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
            <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="inlineStr"><is><t>达标</t></is></c></row>
            <row r="2"><c r="A2" t="inlineStr"><is><t>张三</t></is></c><c r="B2"><v>92.5</v></c><c r="C2" t="b"><v>1</v></c></row>
        </sheetData></worksheet>"""
        val tmp = kotlin.io.path.createTempFile("test_sheet", ".xlsx").toFile()
        try {
            java.util.zip.ZipOutputStream(tmp.outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("xl/workbook.xml")); z.write(wb.toByteArray()); z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("xl/sharedStrings.xml")); z.write(sst.toByteArray()); z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/sheet1.xml")); z.write(sheet.toByteArray()); z.closeEntry()
            }
            val res = com.clickey.launcher.data.OfficeDocumentReader.extract(tmp)
            assertEquals(null, res.error)
            assertEquals("[工作表: 绩效汇总]\n姓名\t考核结果\t达标\n张三\t92.5\tTRUE", res.text)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `pptx zip extracts slide paragraphs and speaker notes in order`() {
        val slide1 = """<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree>
            <p:sp><p:txBody><a:p><a:r><a:t>2026 年度规划</a:t></a:r></a:p><a:p><a:r><a:t>目标 &amp; 路径</a:t></a:r></a:p></p:txBody></p:sp>
        </p:spTree></p:cSld></p:sld>"""
        val slide2 = """<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree>
            <p:sp><p:txBody><a:p><a:r><a:t>谢谢观看</a:t></a:r></a:p></p:txBody></p:sp>
        </p:spTree></p:cSld></p:sld>"""
        val notes1 = """<p:notes xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree>
            <p:sp><p:txBody><a:p><a:r><a:t>开场白备注</a:t></a:r></a:p></p:txBody></p:sp>
        </p:spTree></p:cSld></p:notes>"""
        val tmp = kotlin.io.path.createTempFile("test_slides", ".pptx").toFile()
        try {
            java.util.zip.ZipOutputStream(tmp.outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("ppt/slides/slide1.xml")); z.write(slide1.toByteArray()); z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("ppt/slides/slide2.xml")); z.write(slide2.toByteArray()); z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("ppt/notesSlides/notesSlide1.xml")); z.write(notes1.toByteArray()); z.closeEntry()
            }
            val res = com.clickey.launcher.data.OfficeDocumentReader.extract(tmp)
            assertEquals(null, res.error)
            assertEquals("[第 1 页]\n2026 年度规划\n目标 & 路径\n备注: 开场白备注\n\n[第 2 页]\n谢谢观看", res.text)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `vision json content field is unwrapped to plain text`() {
        val raw = """{"content":"Red and blue.","base_resp":{"status_code":0}}"""
        val parsed = com.clickey.launcher.cli.CliOutputParser.parseReply(raw, com.clickey.launcher.cli.CliExtOutputSpec(mode = "auto"))
        assertEquals("Red and blue.", parsed.text)
    }

    @Test
    fun `mmx adapter provides vision and transcribe entries by default`() {
        val manifest = CliExtManifest(id = "mmx-cli", runtime = "node", entry = "dist/mmx.mjs {args}")
        val enriched = CliAdapterCatalog.applyTo(manifest, "npm:mmx-cli@1.0.31", emptyMap())
        assertTrue(enriched.visionEntry.contains("vision describe --image \"{file}\""))
        assertTrue(enriched.transcribeEntry.contains("speech transcribe --file \"{file}\""))
    }
}
