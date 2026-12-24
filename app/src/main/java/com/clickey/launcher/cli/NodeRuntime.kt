package com.clickey.launcher.cli

import android.content.Context
import java.io.File

object NodeRuntime {
    private const val NPM_ASSET_VERSION = "12.2.3-zip"

    fun nodeBinary(context: Context): String? {
        val packaged = File(context.applicationInfo.nativeLibraryDir, "libnode_exec.so")
        if (packaged.canExecute()) return packaged.path
        val candidates = listOf(
            File(context.filesDir, "bin/node").path,
            "/system/bin/node",
            "/data/data/com.termux/files/usr/bin/node"
        )
        return candidates.firstOrNull { File(it).canExecute() }
    }

    @Synchronized
    fun prepare(context: Context): Map<String, String> {
        val home = File(context.filesDir, "home").apply { mkdirs() }
        val tmp = File(context.cacheDir, "node_tmp").apply { mkdirs() }
        val binDir = File(context.filesDir, "bin").apply { mkdirs() }
        val caFile = File(context.filesDir, "cacert.pem")
        ensureNpmExtracted(context)
        if (!caFile.isFile) {
            runCatching {
                context.assets.open("cacert.pem").use { input -> caFile.outputStream().use { input.copyTo(it) } }
            }
        }
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val path = listOf(nativeDir, binDir.path, "/system/bin").joinToString(":")
        return mapOf(
            "LD_LIBRARY_PATH" to nativeDir,
            "HOME" to home.path,
            "TMPDIR" to tmp.path,
            "PATH" to path,
            "NO_COLOR" to "1",
            "CI" to "1",
            "NODE_NO_WARNINGS" to "1",
            "SSL_CERT_FILE" to caFile.path,
            "SSL_CERT_DIR" to "/system/etc/security/cacerts",
            "NODE_EXTRA_CA_CERTS" to caFile.path,
            "CURL_CA_BUNDLE" to caFile.path,
            "GIT_SSL_CAINFO" to caFile.path
        )
    }

    fun npmCliJs(context: Context): File? {
        ensureNpmExtracted(context)
        val f = File(context.filesDir, "npm/bin/npm-cli.js")
        return if (f.isFile) f else null
    }

    private fun ensureNpmExtracted(context: Context) {
        val marker = File(context.filesDir, "npm/.version")
        if (marker.isFile && marker.readText() == NPM_ASSET_VERSION &&
            File(context.filesDir, "npm/bin/npm-cli.js").isFile
        ) return
        val dest = File(context.filesDir, "npm")
        runCatching {
            if (dest.exists()) dest.deleteRecursively()
            dest.mkdirs()
            context.assets.open("node_npm_bundle.dat").use { input ->
                extractZip(input, dest)
            }
            marker.parentFile?.mkdirs()
            marker.writeText(NPM_ASSET_VERSION)
        }.onFailure { android.util.Log.e("NodeRuntime", "Failed to extract npm", it) }
    }

    private fun extractZip(input: java.io.InputStream, dest: File) {
        java.util.zip.ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(dest, entry.name).canonicalFile
                require(out.path.startsWith(dest.canonicalPath + File.separator)) { "Bad zip entry: ${entry.name}" }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { fos -> zip.copyTo(fos) }
                }
                zip.closeEntry()
            }
        }
    }

    fun splitCommandLine(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var hasToken = false
        for (ch in input) {
            when {
                escaped -> { cur.append(ch); escaped = false; hasToken = true }
                ch == '\\' && quote != '\'' -> { escaped = true; hasToken = true }
                quote != null -> {
                    if (ch == quote) quote = null else cur.append(ch)
                    hasToken = true
                }
                ch == '\'' || ch == '"' -> { quote = ch; hasToken = true }
                ch.isWhitespace() -> {
                    if (hasToken) { out.add(cur.toString()); cur.setLength(0); hasToken = false }
                }
                else -> { cur.append(ch); hasToken = true }
            }
        }
        if (escaped) cur.append('\\')
        if (hasToken) out.add(cur.toString())
        return out
    }
}
