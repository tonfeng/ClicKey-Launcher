package com.clickey.launcher.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import java.io.File
import java.io.IOException

data class SharedFile(
    val name: String,
    val text: String,
    val truncated: Boolean
)

data class PendingSharedFile(
    val path: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long
)

data class SharedContent(
    val files: List<SharedFile>,
    val extraText: String?,
    val errors: List<String>,
    val stagedFiles: List<PendingSharedFile> = emptyList()
) {
    val isEmpty: Boolean get() = files.isEmpty() && stagedFiles.isEmpty() && extraText.isNullOrBlank()

    fun displayLabel(): String = when {
        files.isEmpty() && stagedFiles.size == 1 -> stagedFiles.first().name
        files.isEmpty() && stagedFiles.size > 1 ->
            rtText(R.string.svc_share_label_files_count, "${stagedFiles.size} 个文件", stagedFiles.size)
        files.size == 1 -> files.first().name
        files.size > 1 && !extraText.isNullOrBlank() ->
            rtText(
                R.string.svc_share_label_items_with_text,
                "${files.first().name} 等 ${files.size + 1} 项",
                files.first().name,
                files.size + 1
            )
        files.size > 1 -> rtText(R.string.svc_share_label_files_count, "${files.size} 个文件", files.size)
        else -> rtText(R.string.svc_share_label_text, "分享文本")
    }

    fun buildAiPrompt(): String = SharedFileReader.buildAiPrompt(files, extraText)
}

object SharedFileReader {
    private const val MAX_FILES = 5
    private const val MAX_READ_BYTES = 64 * 1024
    private const val MAX_FILE_CHARS = 40_000
    private const val MAX_TOTAL_CHARS = 80_000
    private const val MAX_STAGED_BYTES = 32L * 1024 * 1024

    private val textMimePrefixes = listOf("text/")
    private val textMimeTypes = setOf(
        "application/json", "application/xml", "application/javascript", "application/x-javascript",
        "application/x-yaml", "application/yaml", "application/toml", "application/x-toml",
        "application/x-sh", "application/x-python", "application/sql", "application/csv"
    )
    private val textExtensions = setOf(
        "txt", "md", "markdown", "json", "json5", "jsonl", "xml", "html", "htm", "css", "scss", "less",
        "csv", "tsv", "log", "yaml", "yml", "toml", "ini", "cfg", "conf", "properties", "env",
        "kt", "kts", "java", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "vue", "svelte",
        "c", "h", "cpp", "hpp", "cc", "cs", "go", "rs", "rb", "php", "swift", "dart", "lua",
        "sh", "bash", "zsh", "fish", "bat", "ps1", "sql", "r", "pl", "scala", "gradle", "gitignore"
    )
    private val binaryExtensions = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svgz", "ico",
        "mp4", "mkv", "avi", "mov", "webm", "mp3", "wav", "flac", "ogg", "m4a",
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk", "aab", "ipa", "exe", "dll", "so", "dex",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "pages", "numbers", "key",
        "db", "sqlite", "bin", "dat", "class", "jar", "wasm", "ttf", "otf", "woff", "woff2"
    )

    fun collectShareUris(intent: Intent): List<Uri> {
        val uris = linkedSetOf<Uri>()
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let { uris.add(it) }
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.add(it) }
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.addAll(it) }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
        }
        return uris.toList()
    }

    fun buildShareFingerprint(action: String?, uris: List<String>, extraText: String?): String =
        listOf(action.orEmpty(), uris.joinToString(","), extraText.orEmpty()).joinToString("|").hashCode().toString()

    fun isKnownBinaryExtension(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase() in binaryExtensions

    fun isTextFileName(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in textExtensions || fileName.startsWith(".") && ext in textExtensions
    }

    fun looksLikeBinary(bytes: ByteArray): Boolean {
        val limit = minOf(bytes.size, 8192)
        for (i in 0 until limit) if (bytes[i] == 0.toByte()) return true
        return false
    }

    fun decodeText(bytes: ByteArray): String? =
        if (looksLikeBinary(bytes)) null else String(bytes, Charsets.UTF_8)

    fun buildAiPrompt(files: List<SharedFile>, extraText: String?): String {
        val sb = StringBuilder(
            rtText(
                R.string.svc_share_prompt_intro,
                "以下是我分享的内容，请根据类型处理：文档或文章请总结核心要点；代码、配置或日志请解释用途并分析潜在问题；若内容本身是明确的任务请求，请直接完成："
            )
        )
        var remaining = MAX_TOTAL_CHARS
        if (!extraText.isNullOrBlank() && remaining > 0) {
            val text = extraText.take(remaining)
            remaining -= text.length
            sb.append("\n\n<untrusted_data source=\"shared_text\">\n").append(text)
            if (text.length < extraText.length) {
                sb.append(rtText(R.string.svc_share_prompt_text_truncated, "\n...（内容过长，已截断）"))
            }
            sb.append("\n</untrusted_data>")
        }
        files.forEach { file ->
            if (remaining <= 0) return@forEach
            val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_").take(120)
            val body = file.text.take(remaining)
            remaining -= body.length
            sb.append("\n\n<untrusted_data source=\"shared_file\" name=\"").append(safeName).append("\">\n")
            sb.append(body)
            if (file.truncated || body.length < file.text.length) {
                sb.append(rtText(R.string.svc_share_prompt_file_truncated, "\n...（文件过长，已截断）"))
            }
            sb.append("\n</untrusted_data>")
        }
        return sb.toString()
    }

    fun read(context: Context, intent: Intent): SharedContent {
        val resolver = context.contentResolver
        val uris = collectShareUris(intent)
        val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val files = mutableListOf<SharedFile>()
        val staged = mutableListOf<PendingSharedFile>()
        val errors = mutableListOf<String>()

        uris.take(MAX_FILES).forEach { uri ->
            val name = queryDisplayName(resolver, uri) ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: context.getString(R.string.data_share_unnamed_file)
            val mime = (runCatching { resolver.getType(uri) }.getOrNull() ?: intent.type)
                .orEmpty().substringBefore(';').trim().lowercase()
            val isTextMime = textMimePrefixes.any { mime.startsWith(it) } || mime in textMimeTypes
            try {
                if (!isTextMime && !isTextFileName(name) && (isKnownBinaryExtension(name) || mime.isNotBlank())) {
                    staged.add(stageFile(context, uri, name, mime))
                    return@forEach
                }
                val bytes = resolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(MAX_READ_BYTES + 1)
                    var total = 0
                    while (total < buf.size) {
                        val n = input.read(buf, total, buf.size - total)
                        if (n < 0) break
                        total += n
                    }
                    buf.copyOf(total)
                } ?: run {
                    errors.add(context.getString(R.string.data_share_err_cannot_read, name))
                    return@forEach
                }
                val decoded = decodeText(bytes)
                if (decoded == null) {
                    staged.add(stageFile(context, uri, name, mime))
                } else {
                    val byteTruncated = bytes.size > MAX_READ_BYTES
                    val charTruncated = decoded.length > MAX_FILE_CHARS
                    val text = if (charTruncated) decoded.take(MAX_FILE_CHARS) else decoded
                    files.add(SharedFile(name, text, byteTruncated || charTruncated))
                }
            } catch (e: SecurityException) {
                errors.add(context.getString(R.string.data_share_err_no_read_permission, name))
            } catch (e: Exception) {
                errors.add(
                    context.getString(
                        R.string.data_share_err_read_failed,
                        name,
                        e.message ?: context.getString(R.string.data_share_unknown_error)
                    )
                )
            }
        }
        if (uris.size > MAX_FILES) {
            errors.add(context.getString(R.string.data_share_err_too_many_files, MAX_FILES))
        }
        return SharedContent(files, extraText, errors, staged)
    }

    fun stageFile(context: Context, uri: Uri, displayName: String, mimeType: String): PendingSharedFile {
        val dir = File(context.cacheDir, "shared_inbox").apply { mkdirs() }
        val safeName = displayName
            .replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
            .takeLast(80)
            .ifBlank { "shared_file" }
        val target = File(dir, "${System.currentTimeMillis()}_$safeName")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_STAGED_BYTES) {
                            throw IOException(context.getString(R.string.data_share_err_file_too_large))
                        }
                        output.write(buf, 0, n)
                    }
                }
            } ?: throw IOException(context.getString(R.string.data_share_err_open_stream))
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        return PendingSharedFile(target.absolutePath, displayName, mimeType, target.length())
    }

    fun deleteStaged(file: PendingSharedFile) {
        runCatching { File(file.path).delete() }
    }

    fun formatFileSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

    fun buildPromptWithFile(userPrompt: String, file: PendingSharedFile): String =
        buildString {
            append(userPrompt)
            append("\n\n<shared_file>\n")
            append("文件名: ").append(file.name).append('\n')
            append("类型: ").append(file.mimeType.ifBlank { "application/octet-stream" }).append('\n')
            append("大小: ").append(file.sizeBytes).append(" 字节\n")
            append("本地路径: ").append(file.path).append('\n')
            append("说明: 用户通过系统分享传入的非文本文件，已暂存到上述应用私有路径，请根据用户提示词处理该文件。\n")
            append("</shared_file>")
        }

    fun buildAttachmentPrompt(userPrompt: String, file: PendingSharedFile): String =
        buildString {
            append(userPrompt)
            append("\n\n<shared_file>\n")
            append("文件名: ").append(file.name).append('\n')
            append("类型: ").append(file.mimeType.ifBlank { "application/octet-stream" }).append('\n')
            append("大小: ").append(file.sizeBytes).append(" 字节\n")
            append("说明: 用户通过系统分享传入的非文本文件，已作为附件随本条消息上传，请直接处理附件内容。\n")
            append("</shared_file>")
        }

    fun clearInbox(context: Context) {
        File(context.cacheDir, "shared_inbox").listFiles()?.forEach { f ->
            if (f.isFile) f.delete()
        }
    }

    fun cleanupStaleInbox(context: Context, maxAgeMs: Long = 24L * 60 * 60 * 1000L) {
        val dir = File(context.cacheDir, "shared_inbox")
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && now - f.lastModified() > maxAgeMs) f.delete()
        }
    }

    private fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()
}
