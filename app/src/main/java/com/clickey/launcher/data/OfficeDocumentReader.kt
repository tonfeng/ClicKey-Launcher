package com.clickey.launcher.data

import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import java.io.File
import java.util.zip.ZipFile

data class OfficeExtraction(
    val text: String,
    val truncated: Boolean,
    val error: String? = null
)

object OfficeDocumentReader {
    private const val MAX_XML_BYTES = 8 * 1024 * 1024
    private const val MAX_SHEETS = 20
    private const val MAX_ROWS_PER_SHEET = 500
    private const val MAX_SLIDES = 100

    fun extract(file: File, maxChars: Int = 50_000): OfficeExtraction =
        when (file.extension.lowercase()) {
            "docx" -> extractDocx(file, maxChars)
            "xlsx" -> extractXlsx(file, maxChars)
            "pptx" -> extractPptx(file, maxChars)
            else -> OfficeExtraction(
                "",
                false,
                rtText(
                    R.string.svc_office_err_unsupported_format,
                    "暂不支持的 Office 格式: ${file.extension}",
                    file.extension
                )
            )
        }

    fun extractDocx(file: File, maxChars: Int = 50_000): OfficeExtraction =
        readZipXmls(file, maxChars, rtText(R.string.svc_office_label_docx, "Word 文档")) { zip, readEntry ->
            val xml = readEntry("word/document.xml") ?: return@readZipXmls OfficeExtraction(
                "",
                false,
                rtText(
                    R.string.svc_office_err_docx_missing_body,
                    "不是有效的 Word 文档（缺少 word/document.xml）"
                )
            )
            val text = extractDocxText(xml)
            if (text.isBlank()) {
                OfficeExtraction("", false, rtText(R.string.svc_office_err_docx_no_text, "文档中未提取到文字内容"))
            } else {
                OfficeExtraction(text, false)
            }
        }

    fun extractXlsx(file: File, maxChars: Int = 50_000): OfficeExtraction =
        readZipXmls(file, maxChars, rtText(R.string.svc_office_label_xlsx, "Excel 表格")) { zip, readEntry ->
            val sharedStrings = readEntry("xl/sharedStrings.xml")?.let { parseSharedStrings(it) }.orEmpty()
            val sheetNames = readEntry("xl/workbook.xml")?.let { parseSheetNames(it) }.orEmpty()
            val sheets = zip.entries().asSequence()
                .map { it.name }
                .filter { it.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) }
                .sortedBy { it.substringAfterLast("sheet").substringBefore(".xml").toIntOrNull() ?: Int.MAX_VALUE }
                .take(MAX_SHEETS)
                .toList()
            if (sheets.isEmpty()) {
                return@readZipXmls OfficeExtraction(
                    "",
                    false,
                    rtText(R.string.svc_office_err_xlsx_no_sheets, "不是有效的 Excel 表格（缺少工作表）")
                )
            }

            val out = StringBuilder()
            sheets.forEachIndexed { idx, path ->
                if (out.length >= maxChars) return@forEachIndexed
                val xml = readEntry(path) ?: return@forEachIndexed
                val rows = extractSheetRows(xml, sharedStrings)
                if (rows.isNotBlank()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    val name = xmlUnescape(
                        sheetNames.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Sheet${idx + 1}"
                    )
                    out.append(rtText(R.string.svc_office_worksheet_header, "[工作表: $name]", name))
                    out.append('\n').append(rows)
                }
            }
            if (out.isBlank()) {
                OfficeExtraction("", false, rtText(R.string.svc_office_err_xlsx_no_text, "表格中未提取到内容"))
            } else {
                OfficeExtraction(out.toString(), false)
            }
        }

    fun extractPptx(file: File, maxChars: Int = 50_000): OfficeExtraction =
        readZipXmls(file, maxChars, rtText(R.string.svc_office_label_pptx, "PPT 演示文稿")) { zip, readEntry ->
            val slides = zip.entries().asSequence()
                .map { it.name }
                .filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { it.substringAfterLast("slide").substringBefore(".xml").toIntOrNull() ?: Int.MAX_VALUE }
                .take(MAX_SLIDES)
                .toList()
            if (slides.isEmpty()) {
                return@readZipXmls OfficeExtraction(
                    "",
                    false,
                    rtText(R.string.svc_office_err_pptx_no_slides, "不是有效的 PPT（缺少幻灯片）")
                )
            }

            val out = StringBuilder()
            slides.forEachIndexed { idx, path ->
                if (out.length >= maxChars) return@forEachIndexed
                val xml = readEntry(path) ?: return@forEachIndexed
                val body = extractDrawingParagraphs(xml)
                val slideNo = path.substringAfterLast("slide").substringBefore(".xml")
                val notes = readEntry("ppt/notesSlides/notesSlide$slideNo.xml")
                    ?.let { extractDrawingParagraphs(it) }.orEmpty()
                if (body.isNotBlank() || notes.isNotBlank()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    out.append(rtText(R.string.svc_office_slide_header, "[第 ${idx + 1} 页]", idx + 1))
                    if (body.isNotBlank()) out.append('\n').append(body)
                    if (notes.isNotBlank()) {
                        out.append(rtText(R.string.svc_office_slide_notes, "\n备注: $notes", notes))
                    }
                }
            }
            if (out.isBlank()) {
                OfficeExtraction("", false, rtText(R.string.svc_office_err_pptx_no_text, "幻灯片中未提取到文字"))
            } else {
                OfficeExtraction(out.toString(), false)
            }
        }

    private inline fun readZipXmls(
        file: File,
        maxChars: Int,
        label: String,
        block: (ZipFile, (String) -> String?) -> OfficeExtraction
    ): OfficeExtraction {
        if (!file.isFile) {
            return OfficeExtraction("", false, rtText(R.string.svc_office_err_file_missing, "文件不存在"))
        }
        return runCatching {
            ZipFile(file).use { zip ->
                val oversized = booleanArrayOf(false)
                val readEntry: (String) -> String? = { name ->
                    zip.getEntry(name)?.let { entry ->
                        zip.getInputStream(entry).use { input ->
                            val buf = ByteArray(MAX_XML_BYTES + 1)
                            var total = 0
                            while (total < buf.size) {
                                val n = input.read(buf, total, buf.size - total)
                                if (n < 0) break
                                total += n
                            }
                            if (total > MAX_XML_BYTES) oversized[0] = true
                            String(buf, 0, minOf(total, MAX_XML_BYTES), Charsets.UTF_8)
                        }
                    }
                }
                val result = block(zip, readEntry)
                if (result.error != null || result.text.isBlank()) result
                else result.copy(
                    text = result.text.take(maxChars),
                    truncated = result.truncated || oversized[0] || result.text.length > maxChars
                )
            }
        }.getOrElse { e ->
            OfficeExtraction(
                "",
                false,
                e.message ?: rtText(R.string.svc_office_err_parse_failed, "$label 解析失败", label)
            )
        }
    }

    internal fun parseSharedStrings(xml: String): List<String> {
        val siRegex = Regex("<si\\b[^>]*>([\\s\\S]*?)</si>")
        val tRegex = Regex("<t(?:\\s[^>]*)?>([\\s\\S]*?)</t>")
        return siRegex.findAll(xml).map { si ->
            tRegex.findAll(si.groupValues[1]).joinToString("") { xmlUnescape(it.groupValues[1]) }
        }.toList()
    }

    internal fun parseSheetNames(xml: String): List<String> {
        val sheetRegex = Regex("<sheet\\b[^>]*?\\bname=\"([^\"]*)\"")
        return sheetRegex.findAll(xml).map { xmlUnescape(it.groupValues[1]) }.toList()
    }

    internal fun extractSheetRows(xml: String, sharedStrings: List<String>): String {
        val rowRegex = Regex("<row\\b[^>]*>([\\s\\S]*?)</row>")
        val cellRegex = Regex("<c\\b([^>]*?)(?:/>|>([\\s\\S]*?)</c>)")
        val attrTRegex = Regex("\\bt=\"([^\"]*)\"")
        val vRegex = Regex("<v(?:\\s[^>]*)?>([\\s\\S]*?)</v>")
        val isRegex = Regex("<is\\b[^>]*>([\\s\\S]*?)</is>")
        val tRegex = Regex("<t(?:\\s[^>]*)?>([\\s\\S]*?)</t>")

        return rowRegex.findAll(xml).take(MAX_ROWS_PER_SHEET).map { row ->
            cellRegex.findAll(row.groupValues[1]).map { cell ->
                val attrs = cell.groupValues[1]
                val body = cell.groupValues[2]
                val type = attrTRegex.find(attrs)?.groupValues?.get(1).orEmpty()
                val rawV = vRegex.find(body)?.groupValues?.get(1).orEmpty()
                when (type) {
                    "s" -> rawV.trim().toIntOrNull()?.let { sharedStrings.getOrNull(it).orEmpty() } ?: ""
                    "inlineStr" -> isRegex.find(body)?.groupValues?.get(1)
                        ?.let { inner -> tRegex.findAll(inner).joinToString("") { xmlUnescape(it.groupValues[1]) } }.orEmpty()
                    "b" -> if (rawV.trim() == "1") "TRUE" else "FALSE"
                    else -> xmlUnescape(rawV)
                }
            }.toList().dropLastWhile { it.isEmpty() }.joinToString("\t")
        }.filter { it.isNotBlank() }.joinToString("\n")
    }

    internal fun extractDrawingParagraphs(xml: String): String {
        val pRegex = Regex("<a:p\\b[^>]*>([\\s\\S]*?)</a:p>")
        val tRegex = Regex("<a:t(?:\\s[^>]*)?>([\\s\\S]*?)</a:t>")
        return pRegex.findAll(xml).map { p ->
            tRegex.findAll(p.groupValues[1]).joinToString("") { xmlUnescape(it.groupValues[1]) }.trim()
        }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private val tokenRegex = Regex("</w:p>|<w:tab\\s*/>|<w:br\\s*/>|<w:t(?:\\s[^>]*)?>([\\s\\S]*?)</w:t>|<w:del\\b[\\s\\S]*?</w:del>")

    internal fun extractDocxText(xml: String): String {
        val sb = StringBuilder()
        var last = 0
        for (match in tokenRegex.findAll(xml)) {
            val whole = match.value
            when {
                whole.startsWith("<w:del") -> Unit
                whole.startsWith("<w:tab") -> sb.append('\t')
                whole.startsWith("<w:t>") || whole.startsWith("<w:t ") -> sb.append(xmlUnescape(match.groupValues[1]))
                else -> if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
            }
            last = match.range.last + 1
        }
        if (last == 0) return ""
        return sb.toString()
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun xmlUnescape(s: String): String =
        s.replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace(Regex("&#(x?[0-9A-Fa-f]+);")) { m ->
                val raw = m.groupValues[1]
                val code = if (raw.startsWith("x", ignoreCase = true)) raw.drop(1).toIntOrNull(16) else raw.toIntOrNull()
                code?.let { runCatching { String(Character.toChars(it)) }.getOrNull() } ?: m.value
            }
            .replace("&amp;", "&")
}
