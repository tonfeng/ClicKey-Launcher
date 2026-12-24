package com.clickey.launcher.cli

import android.content.Context
import java.io.File

object ExtensionSandbox {
    const val WORKSPACE_ALIAS = "workspace"
    private const val MAX_READ_BYTES = 128 * 1024
    private const val MAX_WRITE_BYTES = 256 * 1024
    private val secretDirs = setOf(".ssh", ".gnupg", ".aws", ".mmx", ".claude", ".codex", ".gemini")

    fun sanitizeAlias(raw: String): String =
        raw.lowercase().removePrefix("/").replace(Regex("[^a-z0-9._-]"), "_").ifBlank { "ext" }

    fun packageDir(context: Context, alias: String): File =
        File(File(context.filesDir, "cli_extensions"), sanitizeAlias(alias))

    fun workspaceDir(context: Context): File =
        File(context.filesDir, "agent_workspace").apply { mkdirs() }

    fun baseDir(context: Context, alias: String): File =
        if (alias == WORKSPACE_ALIAS) workspaceDir(context) else packageDir(context, alias)

    @Synchronized
    fun prepareHome(context: Context, pkgDir: File): File {
        val alias = sanitizeAlias(pkgDir.name)
        val home = File(context.filesDir, "ext_home/$alias").apply { mkdirs() }
        val marker = File(home, ".migrated")
        if (!marker.exists()) {
            val legacy = File(context.filesDir, "home")
            if (legacy.isDirectory) {
                legacy.listFiles()?.forEach { child ->
                    val dest = File(home, child.name)
                    if (!dest.exists() && !child.name.startsWith("ext_home")) {
                        runCatching { if (child.isDirectory) child.copyRecursively(dest, overwrite = false) else child.copyTo(dest, overwrite = false) }
                    }
                }
            }
            runCatching { marker.writeText("1") }
        }
        return home
    }

    fun prepareTmp(context: Context, alias: String): File =
        File(context.cacheDir, "ext_tmp/${sanitizeAlias(alias)}").apply { mkdirs() }

    fun isSecretPath(file: File): Boolean {
        val name = file.name.lowercase()
        if (name == ".env" || name.startsWith(".env.")) return true
        if (name.endsWith(".key") || name.endsWith(".pem") || name.endsWith(".p12") || name.endsWith(".keystore")) return true
        if ("secret" in name || "credential" in name || "token" in name || "cookie" in name) return true
        if (file.parentFile?.name?.lowercase() in secretDirs && name in setOf("config.json", "settings.json", "auth.json")) return true
        return file.path.split(File.separator).any { it.lowercase() in setOf(".ssh", ".gnupg", ".aws") }
    }

    fun resolveInside(base: File, relPath: String): File {
        val clean = relPath.trim().removePrefix("./")
        require(clean.isNotBlank() && !clean.contains('\u0000')) { "路径不能为空" }
        require(!File(clean).isAbsolute) { "仅允许访问扩展目录内的相对路径" }
        val baseCanon = base.canonicalFile
        val target = File(baseCanon, clean).canonicalFile
        require(target.path == baseCanon.path || target.path.startsWith(baseCanon.path + File.separator)) {
            "禁止访问扩展目录以外的路径: $relPath"
        }
        return target
    }

    fun listFiles(context: Context, alias: String, relDir: String = "", maxEntries: Int = 100): List<String> {
        val base = baseDir(context, alias)
        val dir = if (relDir.isBlank()) base else resolveInside(base, relDir)
        if (!dir.exists()) return emptyList()
        require(dir.isDirectory) { "不是目录: $relDir" }
        return dir.walkTopDown()
            .filter { f -> f != base && !isSecretPath(f) && !f.path.contains("${File.separator}node_modules${File.separator}") }
            .take(maxEntries)
            .map { f ->
                val rel = f.relativeTo(base).path
                if (f.isDirectory) "$rel/" else "$rel (${f.length()} B)"
            }
            .toList()
    }

    fun readText(context: Context, alias: String, relPath: String, maxChars: Int = 60_000): String {
        val file = resolveInside(baseDir(context, alias), relPath)
        require(file.isFile) { "文件不存在: $relPath" }
        require(!isSecretPath(file)) { "出于安全考虑，禁止读取凭证/密钥文件: $relPath" }
        val bytes = file.inputStream().use { input ->
            val buf = ByteArray(MAX_READ_BYTES + 1)
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n < 0) break
                total += n
            }
            buf.copyOf(total)
        }
        require(!bytes.take(4096).contains(0)) { "仅支持读取文本文件: $relPath" }
        val text = String(bytes, Charsets.UTF_8)
        val redacted = redactSecrets(text)
        return if (redacted.length > maxChars) redacted.take(maxChars) + "\n...（已截断）" else redacted
    }

    @Synchronized
    fun writeText(context: Context, alias: String, relPath: String, content: String): File {
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_WRITE_BYTES) { "写入内容超过 256 KB 上限" }
        val file = resolveInside(baseDir(context, alias), relPath)
        require(!isSecretPath(file)) { "出于安全考虑，禁止修改凭证/密钥文件: $relPath" }
        require(!file.isDirectory) { "目标是目录: $relPath" }
        if (file.exists()) backupFile(context, alias, file)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
        return file
    }

    @Synchronized
    fun rollback(context: Context, alias: String, relPath: String): Boolean {
        val base = baseDir(context, alias)
        val file = resolveInside(base, relPath)
        val rel = runCatching { file.relativeTo(base).path }.getOrNull() ?: return false
        val backupDir = File(context.cacheDir, "ext_backups/${sanitizeAlias(alias)}/$rel")
        val latest = backupDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("${file.name}.") && it.name.endsWith(".bak") }
            ?.maxByOrNull { it.lastModified() }
            ?: return false
        file.parentFile?.mkdirs()
        latest.copyTo(file, overwrite = true)
        return true
    }

    private fun backupFile(context: Context, alias: String, file: File) {
        val base = baseDir(context, alias)
        val rel = runCatching { file.relativeTo(base).path }.getOrNull() ?: return
        val dir = File(context.cacheDir, "ext_backups/${sanitizeAlias(alias)}/$rel").apply { mkdirs() }
        runCatching { file.copyTo(File(dir, "${file.name}.${System.currentTimeMillis()}.bak"), overwrite = true) }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }
    }

    private val secretValueRegex = Regex(
        "(?i)((?:api[_-]?key|apikey|password|passwd|secret|token|authorization|access[_-]?key)\"?\\s*[:=]\\s*\")([^\"\\r\\n]{4,})(\")"
    )

    internal fun redactSecrets(text: String): String =
        text.replace(secretValueRegex) { m -> "${m.groupValues[1]}***REDACTED***${m.groupValues[3]}" }
}
