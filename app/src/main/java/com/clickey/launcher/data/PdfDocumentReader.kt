package com.clickey.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.clickey.launcher.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.DataFormatException
import java.util.zip.Inflater

data class PdfExtraction(
    val pageCount: Int,
    val text: String,
    val truncated: Boolean,
    val renderedPages: List<File>,
    val error: String? = null
)

object PdfDocumentReader {
    private const val MAX_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_STREAMS = 200
    private const val MAX_INFLATED_STREAM = 4 * 1024 * 1024

    fun extract(context: Context, file: File, maxChars: Int = 50_000, maxRenderPages: Int = 3): PdfExtraction {
        if (!file.isFile) {
            return PdfExtraction(0, "", false, emptyList(), context.getString(R.string.data_pdf_err_file_not_found))
        }
        val pageCount = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { it.pageCount }
            }
        }.getOrElse { e ->
            return PdfExtraction(
                0, "", false, emptyList(),
                e.message ?: context.getString(R.string.data_pdf_err_open_failed)
            )
        }

        val bytes = file.inputStream().use { input ->
            val buf = ByteArray(MAX_FILE_BYTES + 1)
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n < 0) break
                total += n
            }
            buf.copyOf(total)
        }
        val rawText = extractPdfText(bytes, maxChars)
        if (rawText.isNotBlank()) {
            val truncated = rawText.length > maxChars || bytes.size > MAX_FILE_BYTES
            return PdfExtraction(pageCount, rawText.take(maxChars), truncated, emptyList())
        }

        val rendered = renderPages(context, file, pageCount, maxRenderPages)
        return PdfExtraction(pageCount, "", false, rendered)
    }

    private fun renderPages(context: Context, file: File, pageCount: Int, maxPages: Int): List<File> {
        if (pageCount <= 0 || maxPages <= 0) return emptyList()
        val dir = File(context.cacheDir, "shared_inbox").apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val out = mutableListOf<File>()
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val limit = minOf(pageCount, maxPages)
                    for (idx in 0 until limit) {
                        renderer.openPage(idx).use { page ->
                            val scale = (1400f / maxOf(page.width, page.height).coerceAtLeast(1)).coerceIn(0.5f, 2.5f)
                            val w = (page.width * scale).toInt().coerceAtLeast(1)
                            val h = (page.height * scale).toInt().coerceAtLeast(1)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(android.graphics.Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val dest = File(dir, "${stamp}_pdf_page_${idx + 1}.png")
                            dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                            bmp.recycle()
                            out.add(dest)
                        }
                    }
                }
            }
        }
        return out
    }

    internal fun extractPdfText(bytes: ByteArray, maxChars: Int): String {
        val latin = String(bytes, StandardCharsets.ISO_8859_1)
        val sb = StringBuilder()
        var searchFrom = 0
        var streams = 0
        while (streams < MAX_STREAMS && sb.length < maxChars) {
            val idx = latin.indexOf("stream", searchFrom)
            if (idx < 0) break
            if (idx > 0 && (latin[idx - 1].isLetterOrDigit())) {
                searchFrom = idx + 6
                continue
            }
            var dataStart = idx + 6
            when {
                latin.startsWith("\r\n", dataStart) -> dataStart += 2
                latin.startsWith("\n", dataStart) || latin.startsWith("\r", dataStart) -> dataStart += 1
                else -> {
                    searchFrom = dataStart
                    continue
                }
            }
            val endIdx = latin.indexOf("endstream", dataStart)
            if (endIdx < 0) break
            var dataEnd = endIdx
            while (dataEnd > dataStart && (latin[dataEnd - 1] == '\r' || latin[dataEnd - 1] == '\n')) dataEnd--
            val prevObj = latin.lastIndexOf("endobj", idx)
            val objStart = if (prevObj < 0) (idx - 400).coerceAtLeast(0) else prevObj + 6
            val dict = latin.substring(objStart, idx)
            searchFrom = endIdx + 9
            streams++

            val streamBytes = bytes.copyOfRange(dataStart, dataEnd.coerceAtLeast(dataStart))
            val decoded: ByteArray? = when {
                !dict.contains("/Filter") -> streamBytes
                dict.contains("/FlateDecode") -> inflateFlate(streamBytes, MAX_INFLATED_STREAM)
                else -> null
            }
            if (decoded != null) {
                val content = String(decoded, StandardCharsets.ISO_8859_1)
                if (content.contains("Tj") || content.contains("TJ") || content.contains("'") || content.contains("\"")) {
                    val piece = extractTextFromContentStream(content)
                    if (piece.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append("\n")
                        sb.append(piece)
                    }
                }
            }
        }
        return sb.toString().lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    internal fun inflateFlate(data: ByteArray, maxBytes: Int): ByteArray? = runCatching {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
            val buf = ByteArray(8192)
            while (!inflater.finished() && out.size() < maxBytes) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, minOf(n, maxBytes - out.size()))
                }
            }
            out.toByteArray()
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }.getOrNull()

    internal fun extractTextFromContentStream(src: String): String {
        val out = StringBuilder()
        val operands = ArrayDeque<Any>()
        var arrayText: StringBuilder? = null
        var i = 0
        val n = src.length

        fun appendText(s: String) {
            if (s.isNotEmpty()) out.append(s)
        }

        while (i < n) {
            val c = src[i]
            when {
                c == '%' -> while (i < n && src[i] != '\n' && src[i] != '\r') i++
                c.isWhitespace() -> i++
                c == '(' -> {
                    val (bytes, next) = parseLiteralString(src, i)
                    val decoded = decodePdfBytes(bytes)
                    if (arrayText != null) arrayText.append(decoded) else operands.addLast(bytes)
                    i = next
                }
                c == '<' && i + 1 < n && src[i + 1] != '<' -> {
                    val end = src.indexOf('>', i + 1)
                    if (end < 0) break
                    val decoded = decodePdfBytes(decodeHex(src.substring(i + 1, end)))
                    if (arrayText != null) arrayText.append(decoded) else operands.addLast(decodeHex(src.substring(i + 1, end)))
                    i = end + 1
                }
                c == '[' -> {
                    arrayText = StringBuilder()
                    i++
                }
                c == ']' -> {
                    arrayText?.let { operands.addLast(it.toString()) }
                    arrayText = null
                    i++
                }
                c == '/' -> {
                    i++
                    while (i < n && !src[i].isWhitespace() && src[i] !in "[]()<>/%") i++
                    if (arrayText == null) operands.addLast(byteArrayOf())
                }
                c == '<' || c == '>' -> {
                    i += if (i + 1 < n && src[i + 1] == c) 2 else 1
                }
                else -> {
                    val start = i
                    while (i < n && !src[i].isWhitespace() && src[i] !in "[]()<>/%") i++
                    val token = src.substring(start, i)
                    if (arrayText != null) {
                        val kerning = token.toFloatOrNull()
                        if (kerning != null && kerning < -150f) arrayText.append(' ')
                    } else when (token) {
                        "Tj", "'", "\"" -> {
                            val last = operands.lastOrNull { it is ByteArray } as? ByteArray
                            if (token != "Tj" && out.isNotEmpty() && out.last() != '\n') out.append('\n')
                            if (last != null) appendText(decodePdfBytes(last))
                            operands.clear()
                        }
                        "TJ" -> {
                            val last = operands.lastOrNull { it is String } as? String
                            if (last != null) appendText(last)
                            operands.clear()
                        }
                        "Td", "TD", "T*", "ET" -> {
                            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                            operands.clear()
                        }
                        else -> if (token.isNotEmpty() && token.first().isLetter()) operands.clear()
                    }
                }
            }
        }
        return out.toString().trim()
    }

    private fun parseLiteralString(src: String, start: Int): Pair<ByteArray, Int> {
        val out = ByteArrayOutputStream()
        var depth = 1
        var i = start + 1
        val n = src.length
        while (i < n && depth > 0) {
            val c = src[i]
            when {
                c == '\\' && i + 1 < n -> {
                    val next = src[i + 1]
                    when (next) {
                        'n' -> { out.write('\n'.code); i += 2 }
                        'r' -> { out.write('\r'.code); i += 2 }
                        't' -> { out.write('\t'.code); i += 2 }
                        'b' -> { out.write('\b'.code); i += 2 }
                        'f' -> { out.write(12); i += 2 }
                        '\r', '\n' -> {
                            i += 2
                            if (next == '\r' && i < n && src[i] == '\n') i++
                        }
                        in '0'..'7' -> {
                            var value = 0
                            var count = 0
                            var j = i + 1
                            while (j < n && count < 3 && src[j] in '0'..'7') {
                                value = value * 8 + (src[j] - '0')
                                j++
                                count++
                            }
                            out.write(value and 0xFF)
                            i = j
                        }
                        else -> { out.write(next.code and 0xFF); i += 2 }
                    }
                }
                c == '(' -> { depth++; out.write('('.code); i++ }
                c == ')' -> {
                    depth--
                    if (depth > 0) out.write(')'.code)
                    i++
                }
                else -> { out.write(c.code and 0xFF); i++ }
            }
        }
        return out.toByteArray() to i
    }

    private fun decodeHex(raw: String): ByteArray {
        val hex = raw.filter { !it.isWhitespace() }.let { if (it.length % 2 == 1) "${it}0" else it }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
        return out
    }

    internal fun decodePdfBytes(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return runCatching { String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE) }
                .getOrDefault(String(bytes, StandardCharsets.ISO_8859_1))
        }
        if (bytes.isNotEmpty() && bytes.all { it in 9..13 || it in 32..126 }) {
            return String(bytes, StandardCharsets.US_ASCII)
        }
        val utf8 = runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrDefault("")
        if (utf8.isNotEmpty() && !utf8.contains('\uFFFD')) return utf8
        return String(bytes, StandardCharsets.ISO_8859_1)
    }
}
