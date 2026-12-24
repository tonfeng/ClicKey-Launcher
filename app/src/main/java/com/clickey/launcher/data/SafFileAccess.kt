package com.clickey.launcher.data

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract

data class SafRoot(val uri: Uri, val name: String)

data class SafFileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val mimeType: String
)

data class SafTextContent(
    val entry: SafFileEntry,
    val text: String,
    val truncated: Boolean
)

data class SafWriteResult(
    val entry: SafFileEntry,
    val bytesWritten: Int,
    val overwritten: Boolean
)

class SafException(val code: String, message: String) : Exception(message)

object SafFileAccess {
    private const val PREFS = "clickey_saf_files"
    private const val KEY_ROOTS = "roots"
    private const val MAX_DEPTH = 16
    private const val MAX_NAME_LEN = 255
    const val MAX_READ_BYTES = 256 * 1024
    const val MAX_WRITE_BYTES = 256 * 1024

    private val docProjection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    fun normalizeRelativePath(raw: String?): String? {
        val trimmed = raw?.trim()?.replace('\\', '/') ?: return ""
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "/") return ""
        if (trimmed.startsWith("/") || trimmed.contains('\u0000') || Regex("^[A-Za-z]:").containsMatchIn(trimmed)) {
            return null
        }
        val segments = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.size > MAX_DEPTH) return null
        if (segments.any { it == ".." || it.length > MAX_NAME_LEN || it.contains('\u0000') }) return null
        return segments.joinToString("/")
    }

    fun isValidFileName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." &&
            !name.contains('/') && !name.contains('\\') && !name.contains('\u0000') &&
            name.length <= MAX_NAME_LEN

    fun isGranted(context: Context): Boolean = roots(context).isNotEmpty()

    fun roots(context: Context): List<SafRoot> {
        val persisted = context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .associateBy { it.uri.toString() }
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_ROOTS, emptySet()).orEmpty()
        return saved.mapNotNull { raw ->
            val uri = Uri.parse(raw)
            val perm = persisted[raw] ?: return@mapNotNull null
            SafRoot(uri, queryRootName(context, uri) ?: perm.uri.lastPathSegment.orEmpty().ifBlank { raw })
        }.sortedBy { it.name }
    }

    fun addRoot(context: Context, uri: Uri): Result<SafRoot> = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val root = SafRoot(uri, queryRootName(context, uri) ?: uri.lastPathSegment.orEmpty().ifBlank { "已授权目录" })
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_ROOTS, emptySet()).orEmpty().toMutableSet().apply { add(uri.toString()) }
        prefs.edit().putStringSet(KEY_ROOTS, next).apply()
        root
    }

    fun removeRoot(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_ROOTS, emptySet()).orEmpty().toMutableSet().apply { remove(uri.toString()) }
        prefs.edit().putStringSet(KEY_ROOTS, next).apply()
    }

    fun list(context: Context, rawPath: String?, limit: Int): List<SafFileEntry> {
        val available = requireRoots(context)
        val path = requireValidPath(rawPath)
        if (path.isEmpty() && available.size > 1) {
            return available.take(limit).map {
                SafFileEntry(it.name, it.name, true, 0L, 0L, DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
        val (root, rel) = selectRoot(available, path)
        val folder = resolveNode(context, root, rel)
        if (!folder.isDirectory) throw SafException("NOT_A_DIRECTORY", "不是文件夹: $rel")
        val prefix = rel
        return queryChildren(context, root, folder.documentId).take(limit).map { child ->
            child.toEntry(if (prefix.isEmpty()) child.name else "$prefix/${child.name}")
        }
    }

    fun readText(context: Context, rawPath: String?, maxChars: Int): SafTextContent {
        val available = requireRoots(context)
        val path = requireValidPath(rawPath)
        if (path.isEmpty()) throw SafException("INVALID_PATH", "请提供要读取的文件路径")
        val (root, rel) = selectRoot(available, path)
        val node = resolveNode(context, root, rel)
        if (node.isDirectory) throw SafException("IS_DIRECTORY", "该路径是文件夹，请使用 files.list: $rel")
        if (node.sizeBytes > MAX_READ_BYTES) {
            throw SafException("FILE_TOO_LARGE", "文件超过 ${MAX_READ_BYTES / 1024} KB，暂不支持读取")
        }
        val uri = DocumentsContract.buildDocumentUriUsingTree(root.uri, node.documentId)
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(MAX_READ_BYTES + 1)
                var total = 0
                while (total < buf.size) {
                    val n = input.read(buf, total, buf.size - total)
                    if (n < 0) break
                    total += n
                }
                buf.copyOf(total)
            } ?: throw SafException("READ_FAILED", "无法打开文件: $rel")
        } catch (e: SafException) {
            throw e
        } catch (e: Exception) {
            throw SafException("READ_FAILED", "读取文件失败: ${e.message ?: rel}")
        }
        if (bytes.take(minOf(bytes.size, 8192)).contains(0)) {
            throw SafException("BINARY_FILE", "该文件看起来是二进制文件，仅支持读取文本文件")
        }
        val decoded = String(bytes, Charsets.UTF_8)
        val truncated = decoded.length > maxChars
        return SafTextContent(node.toEntry(rel), if (truncated) decoded.take(maxChars) else decoded, truncated)
    }

    fun extractDocument(context: Context, rawPath: String?, maxChars: Int): SafTextContent {
        val available = requireRoots(context)
        val path = requireValidPath(rawPath)
        if (path.isEmpty()) throw SafException("INVALID_PATH", "请提供要读取的文件路径")
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("pdf", "docx", "xlsx", "pptx")) {
            throw SafException("UNSUPPORTED_FORMAT", "暂不支持提取该格式: $ext")
        }
        val (root, rel) = selectRoot(available, path)
        val node = resolveNode(context, root, rel)
        if (node.isDirectory) throw SafException("IS_DIRECTORY", "该路径是文件夹: $rel")
        val uri = DocumentsContract.buildDocumentUriUsingTree(root.uri, node.documentId)
        val temp = java.io.File.createTempFile("doc_extract_", ".$ext", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > PdfDocumentReaderMaxBytes) throw SafException("FILE_TOO_LARGE", "文档超过 16 MB，无法提取")
                        output.write(buf, 0, n)
                    }
                }
            } ?: throw SafException("READ_FAILED", "无法打开文件: $rel")
            val text = if (ext == "pdf") {
                val res = PdfDocumentReader.extract(context, temp, maxChars, maxRenderPages = 0)
                if (res.text.isBlank()) throw SafException("NO_TEXT_LAYER", "该 PDF 无内嵌文本层（可能为扫描件），请通过系统分享交给 AI 视觉解析")
                res.text to res.truncated
            } else {
                val res = OfficeDocumentReader.extract(temp, maxChars)
                if (res.text.isBlank()) throw SafException("NO_TEXT_LAYER", res.error ?: "未提取到文字内容")
                res.text to res.truncated
            }
            return SafTextContent(node.toEntry(rel), text.first, text.second)
        } catch (e: SafException) {
            throw e
        } catch (e: Exception) {
            throw SafException("READ_FAILED", "文档解析失败: ${e.message ?: rel}")
        } finally {
            temp.delete()
        }
    }

    private const val PdfDocumentReaderMaxBytes = 16L * 1024 * 1024

    fun writeText(context: Context, rawPath: String?, content: String, overwrite: Boolean): SafWriteResult {
        val available = requireRoots(context)
        val path = requireValidPath(rawPath)
        if (path.isEmpty()) throw SafException("INVALID_PATH", "请提供要写入的文件路径")
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_WRITE_BYTES) {
            throw SafException("CONTENT_TOO_LARGE", "写入内容超过 ${MAX_WRITE_BYTES / 1024} KB 上限")
        }
        val (root, rel) = selectRoot(available, path)
        val slash = rel.lastIndexOf('/')
        val parentRel = if (slash >= 0) rel.substring(0, slash) else ""
        val fileName = if (slash >= 0) rel.substring(slash + 1) else rel
        if (!isValidFileName(fileName)) throw SafException("INVALID_PATH", "非法文件名: $fileName")

        val parent = resolveNode(context, root, parentRel)
        if (!parent.isDirectory) throw SafException("NOT_A_DIRECTORY", "上级路径不是文件夹: $parentRel")
        val existing = findChild(context, root, parent.documentId, fileName)
        if (existing != null && !overwrite) {
            throw SafException("FILE_EXISTS", "文件已存在: $rel（如需覆盖请传 overwrite=true）")
        }
        val targetUri = if (existing != null) {
            if (existing.isDirectory) throw SafException("IS_DIRECTORY", "同名文件夹已存在: $rel")
            DocumentsContract.buildDocumentUriUsingTree(root.uri, existing.documentId)
        } else {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(root.uri, parent.documentId)
            try {
                DocumentsContract.createDocument(context.contentResolver, parentUri, "text/plain", fileName)
                    ?: throw SafException("WRITE_FAILED", "无法创建文件: $rel")
            } catch (e: SafException) {
                throw e
            } catch (e: Exception) {
                throw SafException("WRITE_FAILED", "创建文件失败: ${e.message ?: rel}")
            }
        }
        try {
            context.contentResolver.openOutputStream(targetUri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(content)
            } ?: throw SafException("WRITE_FAILED", "无法写入文件: $rel")
        } catch (e: SafException) {
            throw e
        } catch (e: Exception) {
            throw SafException("WRITE_FAILED", "写入文件失败: ${e.message ?: rel}")
        }
        val written = findChild(context, root, parent.documentId, fileName)
            ?.toEntry(rel)
            ?: SafFileEntry(fileName, rel, false, bytes.size.toLong(), System.currentTimeMillis(), "text/plain")
        return SafWriteResult(written, bytesWritten = bytes.size, overwritten = existing != null)
    }

    private data class Node(
        val documentId: String,
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModified: Long,
        val mimeType: String
    ) {
        fun toEntry(path: String) = SafFileEntry(name, path, isDirectory, sizeBytes, lastModified, mimeType)
    }

    private fun requireRoots(context: Context): List<SafRoot> =
        roots(context).ifEmpty {
            throw SafException("NO_FOLDER_GRANTED", "尚未授权文件夹，请在 设置 › 能力权限 › 文件访问 中选择文件夹")
        }

    private fun requireValidPath(raw: String?): String =
        normalizeRelativePath(raw) ?: throw SafException("INVALID_PATH", "非法路径（仅支持授权目录内的相对路径，不允许 .. 或绝对路径）")

    private fun selectRoot(roots: List<SafRoot>, path: String): Pair<SafRoot, String> {
        if (roots.size == 1) return roots.first() to path
        val first = path.substringBefore('/')
        val matched = roots.firstOrNull { it.name == first }
        return if (matched != null) matched to path.substringAfter('/', "") else roots.first() to path
    }

    private fun resolveNode(context: Context, root: SafRoot, relPath: String): Node {
        val rootDocId = DocumentsContract.getTreeDocumentId(root.uri)
        if (relPath.isEmpty()) {
            return queryNode(context, root.uri, rootDocId, root.name)
                ?: Node(rootDocId, root.name, true, 0L, 0L, DocumentsContract.Document.MIME_TYPE_DIR)
        }
        var current = queryNode(context, root.uri, rootDocId, root.name)
            ?: Node(rootDocId, root.name, true, 0L, 0L, DocumentsContract.Document.MIME_TYPE_DIR)
        var walked = ""
        for (segment in relPath.split('/')) {
            if (!current.isDirectory) throw SafException("NOT_A_DIRECTORY", "路径中的 $walked 不是文件夹")
            val child = findChild(context, root, current.documentId, segment)
                ?: throw SafException("NOT_FOUND", "文件或文件夹不存在: $relPath")
            walked = if (walked.isEmpty()) segment else "$walked/$segment"
            current = child
        }
        return current
    }

    private fun findChild(context: Context, root: SafRoot, parentDocId: String, name: String): Node? =
        queryChildren(context, root, parentDocId).firstOrNull { it.name == name }

    private fun queryNode(context: Context, uri: Uri, docId: String, fallbackName: String): Node? {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
        return context.contentResolver.query(docUri, docProjection, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.toNode(fallbackName) else null
        }
    }

    private fun queryChildren(context: Context, root: SafRoot, parentDocId: String): List<Node> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(root.uri, parentDocId)
        val out = mutableListOf<Node>()
        context.contentResolver.query(childrenUri, docProjection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                c.toNode("")?.let { out.add(it) }
            }
        }
        return out.sortedWith(compareByDescending<Node> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    private fun Cursor.toNode(fallbackName: String): Node? {
        val idIdx = getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        if (idIdx < 0 || isNull(idIdx)) return null
        val nameIdx = getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeIdx = getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
        val sizeIdx = getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
        val modIdx = getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        val mime = if (mimeIdx >= 0 && !isNull(mimeIdx)) getString(mimeIdx) else ""
        return Node(
            documentId = getString(idIdx),
            name = if (nameIdx >= 0 && !isNull(nameIdx)) getString(nameIdx) else fallbackName,
            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
            sizeBytes = if (sizeIdx >= 0 && !isNull(sizeIdx)) getLong(sizeIdx) else 0L,
            lastModified = if (modIdx >= 0 && !isNull(modIdx)) getLong(modIdx) else 0L,
            mimeType = mime
        )
    }

    private fun queryRootName(context: Context, uri: Uri): String? = runCatching {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        context.contentResolver.query(
            docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
    }.getOrNull()

    private fun ByteArray.contains(b: Byte): Boolean {
        for (v in this) if (v == b) return true
        return false
    }
}
