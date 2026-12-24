package com.clickey.launcher.cli

import android.content.Context
import com.clickey.launcher.R
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.SettingsRepository
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class CliExtAuthSpec(
    val mode: String = "api_key",
    val env: String = "CLICKEY_API_KEY",
    val loginUrl: String = "",
    val loginArgs: String = ""
)

/**
 * 原生 CLI 登录行为的适配（纯函数，可单测）。
 *
 * mmx 的 [auth login] 在无 `--region` 时会自动探测区域；
 * 探测失败（无网络 / key 无效）时直接抛错且**不落盘**，
 * 而带 `--region` 时即便验证失败也会落盘 config.json（"Saving the explicitly selected region"）。
 * 因此对这类依赖区域探测的 CLI，我们按 key 前缀推断一个回退 region，
 * 保证凭证在弱网/无网环境下也能写入磁盘，避免 "No credentials found." 死锁。
 */
object CliLoginFallback {
    /** 形如 mmx 的区域 flag：global / cn。 */
    private val regionFlagRegex = Regex("(--region(?:\\s+|=)\\S+)", RegexOption.IGNORE_CASE)

    /** key 前缀 → 区域。MiniMax 国内 Token Plan key 多以 sk-cp- 开头。 */
    private fun inferRegionFromKey(key: String): String? = when {
        key.startsWith("sk-cp-") -> "cn"
        key.startsWith("sk-api-") -> "global"
        else -> null
    }

    /**
     * 登录模板已含显式 region 时原样返回；
     * 否则若能从 key 推断出 region，则把 `--region <推断值>` 追加到 [loginArgs]。
     */
    fun apply(loginArgs: String, key: String): String {
        if (loginArgs.isBlank()) return loginArgs
        if (regionFlagRegex.containsMatchIn(loginArgs)) return loginArgs
        val region = inferRegionFromKey(key) ?: return loginArgs
        return "$loginArgs --region $region"
    }
}

@Serializable
data class CliExtManifest(
    val id: String,
    val name: String = "",
    val version: String = "1.0.0",
    val runtime: String = "shell",
    val entry: String = "",
    val serviceEntry: String = "",
    val aiEntry: String = "",
    val aiCapable: Boolean = true,
    val description: String = "",
    val model: String = "",
    val origin: String = "",
    val auth: CliExtAuthSpec = CliExtAuthSpec(),
    val output: CliExtOutputSpec = CliExtOutputSpec(mode = "raw"),
    val aiOutput: CliExtOutputSpec = CliExtOutputSpec(mode = "auto"),
    val visionEntry: String = "",
    val transcribeEntry: String = "",
    val documentEntry: String = "",
    val documentMimeTypes: List<String> = emptyList(),
    val capabilities: List<CliExtCapability> = emptyList(),
    // 生成型能力：文本进、文件出，与上面的媒体理解链路（文件进、文本出）方向相反
    val imageEntry: String = "",
    val videoEntry: String = "",
    val speechEntry: String = "",
    // 搜索型能力：文本进、文本出（结构化结果），介于生成与媒体理解之间
    val searchEntry: String = "",
    // runtime = "apk" 时：扩展包内携带一个独立 APK，由扩展系统负责安装与记录
    val apkPackage: String = "",
    val apkAuthority: String = ""
)

/**
 * 生成型能力种类。
 *
 * 与 [CliExtensionPackageManager.MediaKind]（媒体理解：文件进、文本出）方向相反，
 * 生成型是文本进、文件出，故单独建模，不混入 FileInputRoute。
 */
enum class CliGenKind(val label: String, val defaultExt: String) {
    IMAGE("图片", "jpg"),
    VIDEO("视频", "mp4"),
    SPEECH("语音", "mp3")
}

class CliExtensionPackageManager(
    private val context: Context,
    private val db: AppDatabase,
    private val settingsRepo: SettingsRepository
) {
    private companion object {
        const val CAPABILITIES_FILE = "capabilities.json"
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val http = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).build()
    private val rootDir: File get() = File(context.filesDir, "cli_extensions").apply { mkdirs() }
    private val binDir: File get() = File(context.filesDir, "bin").apply { mkdirs() }

    @Volatile
    private var activeProcess: Process? = null

    fun cancelActiveProcess() {
        runCatching { activeProcess?.destroyForcibly() }
        activeProcess = null
    }

    /**
     * 创建空白扩展骨架并默认授予 AI 读写与后台运行权限，供 AI 自行编写新扩展。
     */
    suspend fun createBlankExtension(
        alias: String,
        runtime: String = "node",
        name: String = "",
        description: String = ""
    ): String = withContext(Dispatchers.IO) {
        val safe = ExtensionSandbox.sanitizeAlias(alias)
        require(safe != ExtensionSandbox.WORKSPACE_ALIAS && safe != "self") { context.getString(R.string.cli_ext_alias_reserved, safe) }
        require(db.extensionDao().get(safe) == null && !File(rootDir, safe).exists()) { context.getString(R.string.cli_ext_alias_exists, safe) }
        val dir = prepareDir(safe)
        val manifest = when (runtime.lowercase()) {
            "shell", "sh" -> {
                File(dir, "run.sh").writeText(
                    "#!/system/bin/sh\n# 参数可通过 \$@ 或环境变量 CLICKEY_ARGS 获取\necho \"hello from /$safe\"\n",
                    Charsets.UTF_8
                )
                CliExtManifest(
                    id = safe, name = name.ifBlank { safe }, runtime = "shell",
                    entry = "sh run.sh {args}", aiCapable = true, aiEntry = "sh run.sh {args}",
                    description = description.ifBlank { context.getString(R.string.cli_ext_desc_shell_default) }
                )
            }
            "js", "rhino" -> {
                File(dir, "index.js").writeText(
                    "// Rhino JS 扩展：使用 print() 输出结果\nprint('hello from /$safe');\n",
                    Charsets.UTF_8
                )
                CliExtManifest(
                    id = safe, name = name.ifBlank { safe }, runtime = "js",
                    entry = "index.js", aiCapable = true,
                    description = description.ifBlank { context.getString(R.string.cli_ext_desc_js_default) }
                )
            }
            else -> {
                File(dir, "package.json").writeText(
                    """{"name":"$safe","version":"0.1.0","private":true,"main":"index.js"}""",
                    Charsets.UTF_8
                )
                File(dir, "index.js").writeText(
                    """#!/usr/bin/env node
// ClicKey Node 扩展模板：支持普通命令调用与后台 HTTP 服务实例
const args = process.argv.slice(2);
if (process.env.CLICKEY_BACKGROUND === '1' || process.env.PORT) {
  const http = require('http');
  const port = Number(process.env.PORT || 3000);
  const host = process.env.HOST || '127.0.0.1';
  const srv = http.createServer((req, res) => {
    res.setHeader('content-type', 'application/json; charset=utf-8');
    res.end(JSON.stringify({ ok: true, alias: '$safe', url: req.url, args }));
  });
  srv.listen(port, host, () => console.log('listening on http://' + host + ':' + srv.address().port));
} else {
  console.log('hello from /$safe', args.join(' '));
}
""",
                    Charsets.UTF_8
                )
                CliExtManifest(
                    id = safe, name = name.ifBlank { safe }, runtime = "node",
                    entry = "index.js {args}", serviceEntry = "node index.js",
                    aiCapable = true, aiEntry = "index.js {args}",
                    description = description.ifBlank { context.getString(R.string.cli_ext_desc_node_default) }
                )
            }
        }
        writeManifest(dir, manifest)
        db.extensionDao().upsert(
            ExtensionEntity(
                alias = safe, type = "cli", target = dir.path,
                aiExposed = true, allowAiWrite = true,
                networkMode = "loopback", backgroundAllowed = true
            )
        )
        context.getString(R.string.cli_ext_created, safe, manifest.runtime)
    }

    fun updateAdapterCatalog(url: String): String =
        runCatching { CliAdapterCatalog.updateFromUrl(context, url) }
            .getOrElse { context.getString(R.string.cli_ext_catalog_update_failed, it.message.orEmpty()) }

    fun resetAdapterCatalog(): String {
        CliAdapterCatalog.reset(context)
        return context.getString(R.string.cli_ext_catalog_reset, CliAdapterCatalog.load(context).size)
    }

    fun extensionDir(alias: String): File = File(rootDir, alias.lowercase().removePrefix("/"))

    fun readManifest(alias: String): CliExtManifest? {
        val f = File(extensionDir(alias), "clickey-ext.json")
        if (!f.isFile) return null
        return runCatching { json.decodeFromString<CliExtManifest>(f.readText()) }.getOrNull()
    }

    suspend fun install(
        source: String,
        registry: String = "https://registry.npmmirror.com",
        onOutput: ((String) -> Unit)? = null
    ): String = withContext(Dispatchers.IO) {
        val src = source.trim()
        if (src.isEmpty()) return@withContext context.getString(R.string.cli_usage_ext_install)
        runCatching {
            when {
                src.startsWith("npm:", ignoreCase = true) -> installNpm(src.substringAfter(":").trim(), registry, onOutput)
                src.startsWith("http://") || src.startsWith("https://") -> installUrl(src, onOutput)
                src.startsWith("content://") -> installContent(android.net.Uri.parse(src))
                else -> installLocal(File(src.removePrefix("file://")))
            }
        }.getOrElse {
            android.util.Log.e("CliExtInstall", "install failed: $src", it)
            context.getString(R.string.cli_ext_install_failed, it.message.orEmpty())
        }
    }

    private suspend fun installNpm(spec: String, registry: String, onOutput: ((String) -> Unit)?): String {
        require(spec.isNotBlank()) { context.getString(R.string.cli_ext_npm_name_empty) }
        val (pkgName, version) = if (spec.startsWith("@")) {
            val at = spec.indexOf('@', 1)
            if (at > 0) spec.substring(0, at) to spec.substring(at + 1) else spec to "latest"
        } else {
            val at = spec.indexOf('@')
            if (at > 0) spec.substring(0, at) to spec.substring(at + 1) else spec to "latest"
        }
        val metaUrl = "${registry.trimEnd('/')}/${pkgName.replace("/", "%2F")}"
        val meta = httpGet(metaUrl)
        val root = json.parseToJsonElement(meta).jsonObject
        val resolved = if (version == "latest") root["dist-tags"]?.jsonObject?.get("latest")?.jsonPrimitive?.content
            ?: error(context.getString(R.string.cli_ext_no_latest, pkgName)) else version
        val verObj = root["versions"]?.jsonObject?.get(resolved)?.jsonObject
            ?: error(context.getString(R.string.cli_ext_version_not_found, pkgName, resolved))
        val tarball = verObj["dist"]?.jsonObject?.get("tarball")?.jsonPrimitive?.content
            ?: error(context.getString(R.string.cli_ext_missing_tarball))
        val pkgJson = verObj
        val alias = pkgJson["name"]?.jsonPrimitive?.content?.substringAfterLast('/')?.sanitizeAlias()
            ?: pkgName.substringAfterLast('/').sanitizeAlias()
        val dest = prepareDir(alias)
        val tgz = File(dest, "_pkg.tgz")
        downloadTo(tarball, tgz)
        tgz.inputStream().buffered().use { extractTarGz(it, dest, stripPrefix = "package/") }
        tgz.delete()

        val binRel = when (val bin = pkgJson["bin"]) {
            is JsonObject -> bin.values.firstOrNull()?.jsonPrimitive?.content
            else -> bin?.jsonPrimitive?.content
        }
        val mainRel = pkgJson["main"]?.jsonPrimitive?.content?.trim().orEmpty()
        val startScript = pkgJson["scripts"]?.jsonObject?.get("start")?.jsonPrimitive?.content?.trim().orEmpty()
        val serviceEntry = when {
            binRel != null -> ""
            startScript.isNotBlank() -> startScript
            mainRel.isNotBlank() -> mainRel
            else -> ""
        }
        val isServicePkg = binRel == null && serviceEntry.isNotBlank()
        val entryRel = binRel ?: mainRel.ifBlank { "index.js" }
        val inlineManifest = pkgJson["clickey"]?.let { el ->
            runCatching {
                val obj = el.jsonObject.toMutableMap()
                if (!obj.containsKey("id")) obj["id"] = kotlinx.serialization.json.JsonPrimitive(alias)
                json.decodeFromJsonElement(CliExtManifest.serializer(), kotlinx.serialization.json.JsonObject(obj))
            }.getOrNull()
        }
        val baseManifest = inlineManifest ?: CliExtManifest(
            id = alias,
            name = pkgJson["name"]?.jsonPrimitive?.content ?: alias,
            version = resolved,
            runtime = if (findNode() != null) "node" else "shell",
            entry = "$entryRel {args}",
            serviceEntry = serviceEntry,
            aiCapable = !isServicePkg,
            description = pkgJson["description"]?.jsonPrimitive?.content.orEmpty(),
            origin = "npm:$pkgName@$resolved"
        )
        writeManifest(dest, CliAdapterCatalog.applyTo(context, baseManifest, pkgName))
        onOutput?.invoke(context.getString(R.string.cli_ext_downloading, pkgName, resolved))
        val depNote = installNpmDependencies(dest, registry, onOutput)
        val serviceNote = if (isServicePkg) {
            context.getString(
                R.string.cli_ext_service_detected,
                if (startScript.isNotBlank()) "scripts.start" else "main",
                alias
            )
        } else ""
        return registerInstalled(alias, "npm:$pkgName@$resolved") + serviceNote + depNote
    }

    private suspend fun installUrl(url: String, onOutput: ((String) -> Unit)? = null): String {
        val clean = url.substringBefore("?")
        val fileName = clean.substringAfterLast('/').ifBlank { "extension" }
        val alias = fileName.substringBeforeLast('.').sanitizeAlias()
        val dest = prepareDir(alias)
        when {
            clean.endsWith(".zip", true) || clean.endsWith(".tgz", true) || clean.endsWith(".tar.gz", true) -> {
                val archive = File(dest, "_pkg.${if (clean.endsWith(".zip", true)) "zip" else "tgz"}")
                downloadTo(url, archive)
                if (archive.extension == "zip") archive.inputStream().use { extractZip(it, dest) }
                else archive.inputStream().buffered().use { extractTarGz(it, dest, stripPrefix = "") }
                archive.delete()
                val nested = File(dest, "clickey-ext.json")
                if (!nested.isFile) {
                    dest.listFiles()?.firstOrNull { File(it, "clickey-ext.json").isFile }?.let { sub ->
                        sub.listFiles()?.forEach { f -> f.renameTo(File(dest, f.name)) }
                        sub.delete()
                    }
                }
                if (!File(dest, "clickey-ext.json").isFile) error(context.getString(R.string.cli_ext_archive_missing_manifest))
            }
            clean.endsWith(".json", true) -> {
                val manifest = json.decodeFromString<CliExtManifest>(httpGet(url))
                val manifestAlias = manifest.id.sanitizeAlias()
                val targetDir = if (manifestAlias != alias) prepareDir(manifestAlias) else dest
                writeManifest(targetDir, manifest)
                val entryFile = File(manifest.entry.substringBefore(" "))
                if (!entryFile.isAbsolute && manifest.runtime in listOf("js", "shell", "node")) {
                    val sibling = url.substringBeforeLast('/') + "/" + manifest.entry.substringBefore(" ")
                    runCatching { downloadTo(sibling, File(targetDir, entryFile.path)) }
                }
                return registerInstalled(manifestAlias, url)
            }
            else -> {
                val ext = fileName.substringAfterLast('.', "").lowercase()
                val runtime = if (ext in listOf("js", "mjs")) "js" else "shell"
                downloadTo(url, File(dest, fileName))
                writeManifest(dest, CliExtManifest(id = alias, runtime = runtime, entry = "$fileName {args}"))
            }
        }
        return registerInstalled(alias, url)
    }

    private suspend fun installLocal(src: File): String {
        require(src.exists()) { context.getString(R.string.cli_ext_path_not_exist, src.path) }
        val lowerName = src.name.lowercase()
        val isArchive = src.isFile && (lowerName.endsWith(".zip") || lowerName.endsWith(".tgz") || lowerName.endsWith(".tar.gz"))
        val baseName = when {
            src.isDirectory -> src.name
            lowerName.endsWith(".tar.gz") -> src.name.dropLast(7)
            else -> src.name.substringBeforeLast('.')
        }
        val alias = baseName.sanitizeAlias()
        val dest = prepareDir(alias)
        when {
            src.isDirectory -> {
                requireNotNull(src.listFiles()) { context.getString(R.string.cli_ext_dir_unreadable) }
                copyDir(src, dest)
            }
            isArchive -> {
                if (lowerName.endsWith(".zip")) src.inputStream().use { extractZip(it, dest) }
                else src.inputStream().buffered().use { extractTarGz(it, dest, stripPrefix = "") }
                if (!File(dest, "clickey-ext.json").isFile) {
                    dest.listFiles()?.firstOrNull { File(it, "clickey-ext.json").isFile }?.let { sub ->
                        sub.listFiles()?.forEach { f -> f.renameTo(File(dest, f.name)) }
                        sub.delete()
                    }
                }
            }
            else -> src.inputStream().use { input -> File(dest, src.name).outputStream().use { input.copyTo(it) } }
        }
        if (!File(dest, "clickey-ext.json").isFile && src.isFile) {
            val ext = src.extension.lowercase()
            val runtime = if (ext in listOf("js", "mjs")) "js" else "shell"
            writeManifest(dest, CliExtManifest(id = alias, runtime = runtime, entry = "${src.name} {args}"))
        }
        return registerInstalled(alias, src.path)
    }

    private suspend fun installContent(uri: android.net.Uri): String {
        val resolver = context.contentResolver
        var displayName = "extension.zip"
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) displayName = c.getString(idx) ?: displayName
            }
        }
        val alias = displayName.substringBeforeLast('.').sanitizeAlias()
        val dest = prepareDir(alias)
        val lower = displayName.lowercase()
        when {
            lower.endsWith(".zip") -> {
                val archive = File(dest, "_pkg.zip")
                resolver.openInputStream(uri)?.use { input -> archive.outputStream().use { input.copyTo(it) } }
                    ?: error(context.getString(R.string.cli_ext_read_file_failed))
                archive.inputStream().use { extractZip(it, dest) }
                archive.delete()
                if (!File(dest, "clickey-ext.json").isFile) error(context.getString(R.string.cli_ext_archive_missing_manifest))
            }
            lower.endsWith(".tgz") || lower.endsWith(".tar.gz") -> {
                val archive = File(dest, "_pkg.tgz")
                resolver.openInputStream(uri)?.use { input -> archive.outputStream().use { input.copyTo(it) } }
                    ?: error(context.getString(R.string.cli_ext_read_file_failed))
                archive.inputStream().buffered().use { extractTarGz(it, dest, stripPrefix = "") }
                archive.delete()
            }
            lower.endsWith(".json") -> {
                val text = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error(context.getString(R.string.cli_ext_read_file_failed))
                val manifest = json.decodeFromString<CliExtManifest>(text)
                writeManifest(dest, manifest)
            }
            else -> {
                resolver.openInputStream(uri)?.use { input -> File(dest, displayName).outputStream().use { input.copyTo(it) } }
                    ?: error(context.getString(R.string.cli_ext_read_file_failed))
                val runtime = if (lower.endsWith(".js") || lower.endsWith(".mjs")) "js" else "shell"
                writeManifest(dest, CliExtManifest(id = alias, runtime = runtime, entry = "$displayName {args}"))
            }
        }
        return registerInstalled(alias, displayName)
    }

    /**
     * runtime = "apk"：扩展包只承载一个独立 APK（例如定位插件），扩展系统负责安装与记录。
     * 系统不允许静默安装，因此这里提交会话后由用户在系统弹窗里确认。
     */
    private suspend fun installApkExtension(
        alias: String,
        manifest: CliExtManifest,
        origin: String
    ): String = withContext(Dispatchers.IO) {
        val apkName = manifest.entry.substringBefore(" ").ifBlank { "plugin.apk" }
        val apk = File(extensionDir(alias), apkName)
        require(apk.isFile) { context.getString(R.string.cli_ext_apk_missing, apkName) }
        val pkg = manifest.apkPackage.ifBlank { ApkInstaller.packageNameOf(context, apk).orEmpty() }
        require(pkg.isNotBlank()) { context.getString(R.string.cli_ext_apk_package_unreadable, apkName) }
        db.extensionDao().upsert(ExtensionEntity(alias, "apk", pkg))
        if (!ApkInstaller.canRequestInstall(context)) {
            return@withContext context.getString(R.string.cli_ext_apk_no_install_permission, alias, pkg, origin)
        }
        val sessionId = runCatching { ApkInstaller.install(context, apk) }.getOrElse {
            return@withContext context.getString(R.string.cli_ext_apk_install_failed, pkg, it.message.orEmpty())
        }
        context.getString(R.string.cli_ext_apk_install_submitted, pkg, sessionId.toString())
    }

    private suspend fun registerInstalled(alias: String, origin: String): String {
        val loaded = readManifest(alias) ?: error(context.getString(R.string.cli_ext_manifest_invalid))
        val manifest = loaded.copy(origin = origin)
        writeManifest(extensionDir(alias), manifest)
        if (manifest.runtime == "apk") return installApkExtension(alias, manifest, origin)
        clearLegacyShims(alias, manifest)
        val cmd = if (manifest.runtime == "http") manifest.entry else "${extensionDir(alias).path}/${manifest.entry}"
        db.extensionDao().upsert(ExtensionEntity(alias, "cli", cmd))
        val mode = CliAuthMode.fromName(manifest.auth.mode)
        val prev = settingsRepo.currentSettings().cliAuths[alias]
        settingsRepo.setCliExtensionAuth(
            alias,
            prev?.copy(
                mode = mode,
                modelName = prev.modelName.ifBlank { manifest.model }
            ) ?: CliExtensionAuth(
                mode = mode,
                oauthAuthUrl = manifest.auth.loginUrl,
                modelName = manifest.model
            )
        )
        if (manifest.aiCapable) {
            val currentAlias = settingsRepo.currentSettings().activeCliAlias
            val resolved = CliExtensionRuntime.resolveActiveAlias(
                currentAlias, db.extensionDao().observeAll().first()
            )
            if (resolved != currentAlias) settingsRepo.setActiveCliAlias(resolved)
        }
        val runtimeNote = if (needsNode(manifest) && findNode() == null) {
            context.getString(R.string.cli_ext_node_missing_note)
        } else ""
        // 前缀「已安装扩展 /」被 ExtensionDeviceTools 的正则与 SettingsAiSections 的 startsWith 匹配，保持原文
        return "已安装扩展 /" + context.getString(
            R.string.cli_ext_installed_suffix,
            alias,
            manifest.version,
            manifest.runtime,
            origin,
            runtimeNote
        )
    }

    fun describe(alias: String): String? {
        val manifest = readManifest(alias) ?: return null
        val dir = extensionDir(alias)
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        val sizeKb = files.sumOf { it.length() } / 1024.0
        return buildString {
            appendLine("/$alias · ${manifest.name.ifBlank { manifest.id }} (v${manifest.version})")
            appendLine(
                context.getString(
                    R.string.cli_ext_info_runtime,
                    manifest.runtime,
                    context.getString(if (manifest.aiCapable) R.string.cli_common_yes else R.string.cli_common_no)
                )
            )
            if (manifest.model.isNotBlank()) appendLine(context.getString(R.string.cli_ext_info_model, manifest.model))
            appendLine(context.getString(R.string.cli_ext_info_entry, manifest.entry))
            if (manifest.serviceEntry.isNotBlank()) {
                appendLine(context.getString(R.string.cli_ext_info_service_entry, manifest.serviceEntry))
            }
            if (manifest.origin.isNotBlank()) appendLine(context.getString(R.string.cli_ext_info_origin, manifest.origin))
            if (manifest.description.isNotBlank()) {
                appendLine(context.getString(R.string.cli_ext_info_description, manifest.description))
            }
            appendLine(
                context.getString(
                    R.string.cli_ext_info_dir,
                    dir.path,
                    files.size,
                    "%.1f".format(sizeKb)
                )
            )
            append(
                context.getString(
                    R.string.cli_ext_info_auth,
                    manifest.auth.mode + if (manifest.auth.loginArgs.isNotBlank()) {
                        context.getString(R.string.cli_ext_info_auto_login)
                    } else ""
                )
            )
            val probed = readCapabilities(alias)
            if (probed != null) {
                appendLine()
                appendLine(context.getString(R.string.cli_ext_info_probed, probed.capabilities.size))
                probed.capabilities.forEach { cap ->
                    val flags = cap.params.filter { it.required }.joinToString(" ") { it.flag }
                    appendLine("  · ${cap.command}${if (flags.isNotEmpty()) "  [$flags]" else ""}")
                }
            }
        }
    }

    /** 读取已缓存的能力探测结果。 */
    fun readCapabilities(alias: String): CliCapabilityProbeResult? {
        val f = File(extensionDir(alias), CAPABILITIES_FILE)
        if (!f.isFile) return null
        return runCatching { json.decodeFromString<CliCapabilityProbeResult>(f.readText()) }.getOrNull()
    }

    /**
     * 探测扩展 CLI 自报的能力，并缓存到扩展目录的 capabilities.json。
     *
     * 优先读取 CLI 提供的机器可读能力清单（Anthropic tool schema 格式），
     * 退化时解析 --help 文本。探测过程只读、无需凭据。
     */
    suspend fun probeCapabilities(alias: String, onOutput: ((String) -> Unit)? = null): String =
        withContext<String>(Dispatchers.IO) {
            val manifest = readManifest(alias) ?: return@withContext context.getString(R.string.cli_ext_not_installed, alias)
            val dir = extensionDir(alias)
            val entryTokens = NodeRuntime.splitCommandLine(manifest.entry)
            val entryRel = entryTokens.firstOrNull().orEmpty()
            if (entryRel.isBlank()) return@withContext context.getString(R.string.cli_ext_entry_empty, alias)

            // Node 扩展直接执行入口脚本；shell 扩展沿用与运行期一致的 sh -c 方式
            val nodeCmd: List<String>? = if (manifest.runtime == "node") {
                val node = findNode() ?: return@withContext context.getString(R.string.cli_ext_node_missing_probe)
                val entryFile = File(dir, entryRel)
                if (!entryFile.isFile) return@withContext context.getString(R.string.cli_ext_entry_not_exist, entryRel)
                listOf(node, entryFile.path)
            } else {
                null
            }

            val notes = mutableListOf<String>()
            var capabilities = emptyList<CliExtCapability>()
            var globalFlags = emptyList<CliExtGlobalFlag>()

            fun runCli(vararg args: String): String {
                val cmd = nodeCmd?.plus(args)
                    ?: listOf(
                        "/system/bin/sh", "-c",
                        manifest.entry.replace("{args}", args.joinToString(" ") { shellQuote(it) })
                    )
                val out = runProcess(
                    cmd, dir, "", CliExtensionAuth(), manifest,
                    timeoutSec = 60, isAiPrompt = true
                )
                return out.text
            }

            val topHelp = runCli("--help")
            val resources = CliCapabilityProbe.parseResources(topHelp)
            globalFlags = CliCapabilityProbe.parseGlobalFlags(topHelp)
            if (resources.isEmpty()) notes += context.getString(R.string.cli_ext_probe_no_resources)

            // L1：优先尝试 CLI 自带的机器可读能力清单
            for (candidate in CliCapabilityProbe.planSchemaCandidates(resources)) {
                val raw = runCli(*candidate.toTypedArray())
                val parsed = CliCapabilityProbe.parseToolSchema(raw, resources.map { it.name })
                if (parsed.isNotEmpty()) {
                    capabilities = parsed
                    notes += context.getString(R.string.cli_ext_probe_source, candidate.joinToString(" "))
                    break
                }
            }

            // L2：退化解析帮助文本
            if (capabilities.isEmpty()) {
                val commands = mutableListOf<CliExtCapability>()
                for (r in resources) {
                    val resHelp = runCli(r.name, "--help")
                    for (cmd in CliCapabilityProbe.parseHelpCommands(resHelp)) {
                        commands += CliExtCapability(
                            id = CliCapabilityProbe.capabilityId(cmd),
                            kind = CliCapabilityProbe.kindOf(cmd),
                            title = cmd,
                            command = cmd,
                            source = "help"
                        )
                    }
                }
                capabilities = commands
                if (capabilities.isNotEmpty()) notes += context.getString(R.string.cli_ext_probe_source_help)
            }

            if (capabilities.isEmpty()) {
                return@withContext context.getString(
                    R.string.cli_ext_probe_none,
                    alias,
                    if (notes.isEmpty()) "" else context.getString(
                        R.string.cli_ext_probe_notes,
                        notes.joinToString(context.getString(R.string.cli_common_list_separator))
                    )
                )
            }

            val result = CliCapabilityProbeResult(
                alias = alias,
                probedAt = System.currentTimeMillis(),
                capabilities = capabilities,
                globalFlags = globalFlags,
                notes = notes
            )
            runCatching { File(dir, CAPABILITIES_FILE).writeText(json.encodeToString(result)) }
            onOutput?.invoke(context.getString(R.string.cli_ext_probed, alias, capabilities.size))
            context.getString(R.string.cli_ext_probed_detail, alias, capabilities.size) +
                capabilities.joinToString("\n") { cap ->
                    val flags = cap.params.filter { it.required }.joinToString(" ") { it.flag }
                    "  · ${cap.command}${if (flags.isNotEmpty()) context.getString(R.string.cli_ext_caps_required, flags) else ""}"
                } +
                if (notes.isEmpty()) "" else "\n" + context.getString(
                    R.string.cli_ext_probe_notes_source,
                    notes.joinToString(context.getString(R.string.cli_common_list_separator))
                )
        }

    suspend fun update(alias: String): String {
        val manifest = readManifest(alias)
            ?: return context.getString(R.string.cli_ext_not_package, alias)
        if (!manifest.origin.startsWith("npm:", ignoreCase = true)) {
            return context.getString(R.string.cli_ext_update_npm_only)
        }
        return install(manifest.origin.substringAfter(":").substringBefore("@"))
    }

    fun removeFiles(alias: String): Boolean {
        val dir = extensionDir(alias)
        binDir.listFiles()?.forEach { shim ->
            if (shim.isFile && runCatching { shim.readText().contains("cli_extensions/${dir.name}/") }.getOrDefault(false)) {
                shim.delete()
            }
        }
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    private fun commandNames(alias: String, manifest: CliExtManifest): Set<String> {
        val names = mutableSetOf(alias.removePrefix("/"), manifest.id.substringAfterLast('/'))
        runCatching {
            val pkg = json.parseToJsonElement(File(extensionDir(alias), "package.json").readText()).jsonObject
            when (val bin = pkg["bin"]) {
                is JsonObject -> bin.keys.forEach { names.add(it) }
                else -> bin?.jsonPrimitive?.content?.let { names.add(it.substringAfterLast('/')) }
            }
        }
        return names.filter { it.matches(Regex("[a-zA-Z0-9._-]+")) }.toSet()
    }

    private fun nodeEntryInvocation(alias: String, manifest: CliExtManifest): String? {
        if (manifest.runtime != "node") return null
        val node = findNode() ?: return null
        val entryRel = NodeRuntime.splitCommandLine(manifest.entry).firstOrNull().orEmpty()
        if (entryRel.isBlank()) return null
        val entryFile = File(extensionDir(alias), entryRel)
        if (!entryFile.isFile) return null
        return "${shellQuote(node)} ${shellQuote(entryFile.path)}"
    }

    private fun clearLegacyShims(alias: String, manifest: CliExtManifest) {
        commandNames(alias, manifest).forEach { name ->
            val f = File(binDir, name)
            if (f.isFile && runCatching { f.readText().contains("cli_extensions/") }.getOrDefault(false)) f.delete()
        }
    }

    private fun needsNode(manifest: CliExtManifest): Boolean =
        manifest.runtime == "node" ||
            (manifest.runtime == "shell" && manifest.origin.startsWith("npm:", ignoreCase = true) && manifest.entry.endsWith(".mjs {args}"))

    data class ProcessOutput(
        val text: String,
        val result: CliCommandResult?,
        val rawText: String? = null,
        val isAiReply: Boolean = false,
        val thinking: String? = null,
        val usage: CliTokenUsage? = null
    )

    private fun plainOutput(text: String) = ProcessOutput(text, null)

    enum class MediaKind { VISION, AUDIO, DOCUMENT }

    /** 生成型能力的执行结果：产物文件路径 + CLI 原始输出。 */
    data class GenerateResult(
        val kind: CliGenKind,
        val artifacts: List<java.io.File>,
        val text: String,
        val result: CliCommandResult?
    )

    /**
     * 执行生成型能力（图片/视频/语音合成）。
     *
     * 与媒体理解链路方向相反：入参是文本提示词，产物是文件。
     * 产物写入 cacheDir/cli_out/<alias>/ 下，便于后续分享或查看。
     */
    suspend fun executeGenerate(
        ext: ExtensionEntity,
        prompt: String,
        kind: CliGenKind,
        auth: CliExtensionAuth,
        allowedCapabilities: List<String> = emptyList(),
        onOutput: ((String) -> Unit)? = null
    ): GenerateResult? = withContext<GenerateResult?>(Dispatchers.IO) {
        var manifest = readManifest(ext.alias) ?: return@withContext null
        val tpl = when (kind) {
            CliGenKind.IMAGE -> manifest.imageEntry
            CliGenKind.VIDEO -> manifest.videoEntry
            CliGenKind.SPEECH -> manifest.speechEntry
        }
        if (tpl.isBlank()) {
            manifest = applyAdapterRules(manifest, ext.alias, manifest.origin)
        }
        val template = when (kind) {
            CliGenKind.IMAGE -> manifest.imageEntry
            CliGenKind.VIDEO -> manifest.videoEntry
            CliGenKind.SPEECH -> manifest.speechEntry
        }
        if (template.isBlank()) return@withContext null
        if (prompt.isBlank()) return@withContext plainGenerate(kind, context.getString(R.string.cli_ext_prompt_empty))
        if (!auth.isReady) {
            return@withContext plainGenerate(
                kind,
                context.getString(R.string.cli_ext_not_logged_in, ext.alias, auth.statusLabel)
            )
        }
        if (!needsNode(manifest)) return@withContext null
        val node = findNode() ?: return@withContext plainGenerate(kind, context.getString(R.string.cli_ext_no_node_runtime))
        val dir = extensionDir(ext.alias)
        val outDir = File(context.cacheDir, "cli_out/${ext.alias}").apply { mkdirs() }
        val outFile = File(outDir, "gen_${System.currentTimeMillis()}.${kind.defaultExt}")
        val entryTokens = NodeRuntime.splitCommandLine(manifest.entry)
        val entryScript = entryTokens.firstOrNull().orEmpty()
        val parts = listOf(entryScript) + NodeRuntime.splitCommandLine(template)
        val cmd = mutableListOf(node)
        parts.forEachIndexed { idx, part ->
            when (part) {
                "{prompt}" -> cmd.add(prompt)
                "{outFile}" -> cmd.add(outFile.absolutePath)
                "{outDir}" -> cmd.add(outDir.absolutePath)
                "{args}" -> cmd.add(prompt)
                else -> {
                    val f = java.io.File(dir, part)
                    cmd.add(if (idx == 0 && f.exists()) f.path else part)
                }
            }
        }
        val out = runWithCredentialRetry(ext, manifest, auth, true, onOutput) {
            runProcess(
                cmd, dir, prompt, auth, manifest, timeoutSec = 600,
                allowedCapabilities = allowedCapabilities, isAiPrompt = true,
                networkMode = ExtensionNetworkMode.from(db.extensionDao().get(ext.alias)?.networkMode)
            ) { line ->
                onOutput?.invoke(com.clickey.launcher.data.SecretCipher.redact(line, auth.apiKey))
            }
        }
        val parsed = parseProcessOutput(out, manifest, auth, isAiPrompt = true)
        // 产物信息在原始 JSON 的 saved 字段里，解析后的文本已剥离该字段，故必须从 raw 取
        val artifacts = CliGenerateArtifacts.collect(out.text, outDir, outFile)
        GenerateResult(kind, artifacts, parsed.text, parsed.result)
    }

    private fun plainGenerate(kind: CliGenKind, message: String) =
        GenerateResult(kind, emptyList(), message, CliCommandResult(failed = true))

    /**
     * 执行 web 搜索（文本进、文本出，无产物文件）。
     *
     * 仅当该扩展确实声明了 search 能力（capabilities 含 kind=search）时才会真正调用，
     * 否则返回 null 让调用方给出「该 CLI 不支持搜索」提示。
     */
    suspend fun executeSearch(
        ext: ExtensionEntity,
        query: String,
        auth: CliExtensionAuth,
        allowedCapabilities: List<String> = emptyList(),
        onOutput: ((String) -> Unit)? = null
    ): ProcessOutput? = withContext<ProcessOutput?>(Dispatchers.IO) {
        var manifest = readManifest(ext.alias) ?: return@withContext null
        if (manifest.searchEntry.isBlank()) {
            manifest = applyAdapterRules(manifest, ext.alias, manifest.origin)
        }
        if (manifest.searchEntry.isBlank()) return@withContext null
        if (query.isBlank()) {
            return@withContext ProcessOutput(
                text = context.getString(R.string.cli_ext_search_empty),
                result = CliCommandResult(failed = true)
            )
        }
        if (!auth.isReady) {
            return@withContext ProcessOutput(
                text = context.getString(R.string.cli_ext_not_logged_in, ext.alias, auth.statusLabel),
                result = CliCommandResult(failed = true)
            )
        }
        if (!needsNode(manifest)) return@withContext null
        val node = findNode() ?: return@withContext ProcessOutput(
            text = context.getString(R.string.cli_ext_no_node_runtime),
            result = CliCommandResult(failed = true)
        )
        val dir = extensionDir(ext.alias)
        val entryTokens = NodeRuntime.splitCommandLine(manifest.entry)
        val entryScript = entryTokens.firstOrNull().orEmpty()
        val parts = listOf(entryScript) + NodeRuntime.splitCommandLine(manifest.searchEntry)
        val cmd = mutableListOf(node)
        parts.forEachIndexed { idx, part ->
            when (part) {
                "{prompt}" -> cmd.add(query)
                "{args}" -> cmd.add(query)
                else -> {
                    val f = java.io.File(dir, part)
                    cmd.add(if (idx == 0 && f.exists()) f.path else part)
                }
            }
        }
        runWithCredentialRetry(ext, manifest, auth, true, onOutput) {
            runProcess(
                cmd, dir, query, auth, manifest, timeoutSec = 120,
                allowedCapabilities = allowedCapabilities, isAiPrompt = true,
                networkMode = ExtensionNetworkMode.from(db.extensionDao().get(ext.alias)?.networkMode)
            ) { line ->
                onOutput?.invoke(com.clickey.launcher.data.SecretCipher.redact(line, auth.apiKey))
            }
        }
    }


    fun resolveMediaCapabilities(alias: String, origin: String = ""): ModelFileCapabilities {
        val raw = readManifest(alias) ?: return ModelFileCapabilities()
        val manifest = applyAdapterRules(raw, alias, origin.ifBlank { raw.origin })
        return ModelFileCapabilities(
            visionEntry = manifest.visionEntry,
            transcribeEntry = manifest.transcribeEntry,
            documentEntry = manifest.documentEntry,
            documentMimeTypes = manifest.documentMimeTypes
        )
    }

    /**
     * 合并适配表与探测结果，并在两者都缺失时用探测到的能力推导调用模板。
     *
     * 优先级：manifest 内联配置 > 适配表 > 探测推导。
     */
    private fun applyAdapterRules(
        manifest: CliExtManifest,
        alias: String,
        origin: String
    ): CliExtManifest {
        val probe = readCapabilities(alias)
        val specs = CliAdapterCatalog.load(context)
        var merged = CliAdapterCatalog.applyTo(manifest, origin, specs, probe?.capabilities.orEmpty())
        val caps = merged.capabilities
        val flags = probe?.globalFlags.orEmpty()
        if (merged.aiEntry.isBlank()) {
            merged = merged.copy(aiEntry = CliCapabilityProbe.deriveChatEntry(caps, flags))
        }
        if (merged.visionEntry.isBlank()) {
            merged = merged.copy(visionEntry = CliCapabilityProbe.deriveVisionEntry(caps, flags))
        }
        if (merged.transcribeEntry.isBlank()) {
            merged = merged.copy(transcribeEntry = CliCapabilityProbe.deriveTranscribeEntry(caps, flags))
        }
        if (merged.imageEntry.isBlank()) {
            merged = merged.copy(imageEntry = CliCapabilityProbe.deriveImageEntry(caps, flags))
        }
        if (merged.videoEntry.isBlank()) {
            merged = merged.copy(videoEntry = CliCapabilityProbe.deriveVideoEntry(caps, flags))
        }
        if (merged.speechEntry.isBlank()) {
            merged = merged.copy(speechEntry = CliCapabilityProbe.deriveSpeechEntry(caps, flags))
        }
        if (merged.searchEntry.isBlank()) {
            merged = merged.copy(searchEntry = CliCapabilityProbe.deriveSearchEntry(caps, flags))
        }
        return merged
    }

    suspend fun executeMedia(
        ext: ExtensionEntity,
        mediaFile: java.io.File,
        prompt: String,
        kind: MediaKind,
        auth: CliExtensionAuth,
        allowedCapabilities: List<String> = emptyList(),
        onOutput: ((String) -> Unit)? = null
    ): ProcessOutput? = withContext<ProcessOutput?>(Dispatchers.IO) {
        var manifest = readManifest(ext.alias) ?: return@withContext null
        val needsEnrich = when (kind) {
            MediaKind.VISION -> manifest.visionEntry.isBlank()
            MediaKind.AUDIO -> manifest.transcribeEntry.isBlank()
            MediaKind.DOCUMENT -> manifest.documentEntry.isBlank()
        }
        if (needsEnrich) {
            manifest = applyAdapterRules(manifest, ext.alias, manifest.origin)
        }
        if (!auth.isReady) {
            return@withContext plainOutput(context.getString(R.string.cli_ext_not_logged_in, ext.alias, auth.statusLabel))
        }
        val tpl = when (kind) {
            MediaKind.VISION -> manifest.visionEntry
            MediaKind.AUDIO -> manifest.transcribeEntry
            MediaKind.DOCUMENT -> manifest.documentEntry
        }
        if (tpl.isBlank()) return@withContext null
        if (manifest.runtime != "node") return@withContext null
        val node = findNode() ?: return@withContext plainOutput(context.getString(R.string.cli_ext_no_node_runtime))
        val dir = extensionDir(ext.alias)
        val entryTokens = NodeRuntime.splitCommandLine(manifest.entry)
        val entryScript = entryTokens.firstOrNull().orEmpty()
        val parts = listOf(entryScript) + NodeRuntime.splitCommandLine(tpl)
        val cmd = mutableListOf(node)
        parts.forEachIndexed { idx, part ->
            when (part) {
                "{file}" -> cmd.add(mediaFile.absolutePath)
                "{prompt}" -> cmd.add(prompt)
                "{args}" -> if (prompt.isNotBlank()) cmd.add(prompt)
                else -> {
                    val f = java.io.File(dir, part)
                    cmd.add(if (idx == 0 && f.exists()) f.path else part)
                }
            }
        }
        val out = runWithCredentialRetry(ext, manifest, auth, true, onOutput) {
            runProcess(
                cmd, dir, prompt, auth, manifest, timeoutSec = 120,
                allowedCapabilities = allowedCapabilities, isAiPrompt = true,
                networkMode = ExtensionNetworkMode.from(db.extensionDao().get(ext.alias)?.networkMode)
            ) { line ->
                onOutput?.invoke(com.clickey.launcher.data.SecretCipher.redact(line, auth.apiKey))
            }
        }
        parseProcessOutput(out, manifest, auth, isAiPrompt = true)
    }

    suspend fun execute(
        ext: ExtensionEntity,
        args: String,
        auth: CliExtensionAuth,
        isAiPrompt: Boolean = false,
        aiContext: String = "",
        allowedCapabilities: List<String> = emptyList(),
        onOutput: ((String) -> Unit)? = null
    ): ProcessOutput? = withContext<ProcessOutput?>(Dispatchers.IO) {
        val manifest = readManifest(ext.alias) ?: return@withContext null
        executeParsed(manifest, ext, args, auth, isAiPrompt, aiContext, allowedCapabilities, onOutput)
    }

    private fun parseProcessOutput(
        out: ProcessOutput,
        manifest: CliExtManifest,
        auth: CliExtensionAuth,
        isAiPrompt: Boolean
    ): ProcessOutput {
        val baseSpec = if (isAiPrompt) manifest.aiOutput else manifest.output
        val isRegexOverride = auth.outputMode == "regex"
        val spec = baseSpec.copy(
            mode = auth.outputMode.ifBlank { baseSpec.mode },
            textPath = if (isRegexOverride) baseSpec.textPath else auth.outputPath.ifBlank { baseSpec.textPath },
            regex = if (isRegexOverride) auth.outputPath else baseSpec.regex
        )
        val res = out.result
        if (res?.exitCode == 0) {
            val parsed = CliOutputParser.parseReply(out.text, spec)
            return out.copy(
                text = parsed.text,
                rawText = if (parsed.text != out.text || parsed.thinking != null) out.text else null,
                isAiReply = isAiPrompt,
                thinking = parsed.thinking,
                usage = parsed.usage
            )
        }
        if (res != null && res.exitCode != null && res.exitCode != 0) {
            val errMsg = CliOutputParser.extractError(out.text, spec.errorPath)
            if (!errMsg.isNullOrBlank()) {
                return out.copy(text = errMsg, rawText = out.text, isAiReply = false)
            }
        }
        return out.copy(isAiReply = isAiPrompt)
    }

    private suspend fun executeParsed(
        manifest: CliExtManifest,
        ext: ExtensionEntity,
        args: String,
        auth: CliExtensionAuth,
        isAiPrompt: Boolean,
        aiContext: String,
        allowedCapabilities: List<String>,
        onOutput: ((String) -> Unit)?
    ): ProcessOutput {
        var effectiveManifest = manifest
        if (isAiPrompt && auth.aiTemplate.isBlank() && effectiveManifest.aiEntry.isBlank()) {
            val enriched = applyAdapterRules(effectiveManifest, ext.alias, effectiveManifest.origin)
            if (enriched.aiEntry.isNotBlank()) {
                // 仅回写调用模板；能力声明保持作者原值，避免探测快照固化后盖过新探测结果
                writeManifest(extensionDir(ext.alias), enriched.copy(capabilities = effectiveManifest.capabilities))
                effectiveManifest = enriched
            }
        }
        val manifest = effectiveManifest
        if (!auth.isReady) return plainOutput(context.getString(R.string.cli_ext_not_logged_in, ext.alias, auth.statusLabel))
        val dir = extensionDir(ext.alias)
        return when (manifest.runtime) {
            "js" -> {
                val script = File(dir, manifest.entry.substringBefore(" "))
                if (!script.isFile) return plainOutput(context.getString(R.string.cli_ext_js_entry_missing, script.name))
                plainOutput(CliJsSandbox.execute(context, script, args, auth, dir, allowedCapabilities, onOutput))
            }
            "node" -> {
                val node = findNode() ?: return plainOutput(context.getString(R.string.cli_ext_node_missing_exec, manifest.name))
                clearLegacyShims(ext.alias, manifest)
                val aiTpl = auth.aiTemplate.ifBlank { manifest.aiEntry }
                if (isAiPrompt && aiTpl.isBlank()) {
                    return plainOutput(context.getString(R.string.cli_ext_ai_template_missing, ext.alias, ext.alias))
                }
                val entryTokens = NodeRuntime.splitCommandLine(manifest.entry)
                val entryScript = entryTokens.firstOrNull().orEmpty()
                val parts = if (isAiPrompt && aiTpl.isNotBlank()) {
                    listOf(entryScript) + NodeRuntime.splitCommandLine(aiTpl)
                } else {
                    entryTokens
                }
                val fullPrompt = if (isAiPrompt && aiContext.isNotBlank() && !aiTpl.contains("{context}")) {
                    "$aiContext\n\nUser: $args"
                } else args
                val cmd = mutableListOf(node)
                var argsInserted = false
                parts.forEachIndexed { idx, part ->
                    when {
                        part == "{prompt}" && isAiPrompt -> { cmd.add(fullPrompt); argsInserted = true }
                        part == "{context}" && isAiPrompt -> { cmd.add(aiContext); argsInserted = true }
                        part == "{args}" -> {
                            if (isAiPrompt) cmd.add(fullPrompt) else cmd.addAll(NodeRuntime.splitCommandLine(args))
                            argsInserted = true
                        }
                        else -> {
                            val f = File(dir, part)
                            cmd.add(if (idx == 0 && f.exists()) f.path else part)
                        }
                    }
                }
                if (!argsInserted && args.isNotBlank()) cmd.add(fullPrompt)
                val netMode = ExtensionNetworkMode.from(db.extensionDao().get(ext.alias)?.networkMode)
                val out = runWithCredentialRetry(ext, manifest, auth, isAiPrompt, onOutput) {
                    runProcess(
                        cmd, dir, args, auth, manifest, timeoutSec = if (isAiPrompt) 120 else 45,
                        allowedCapabilities = allowedCapabilities, isAiPrompt = isAiPrompt,
                        networkMode = netMode
                    ) { line ->
                        onOutput?.invoke(com.clickey.launcher.data.SecretCipher.redact(line, auth.apiKey))
                    }
                }
                parseProcessOutput(out, manifest, auth, isAiPrompt)
            }
            "http" -> plainOutput(CliExtensionRuntime.execute(ext, args, auth, aiAllowed = true))
            else -> {
                if (needsNode(manifest) && findNode() == null) {
                    return plainOutput(context.getString(R.string.cli_ext_node_not_installed, ext.alias))
                }
                val cmd = manifest.entry.replace("{args}", shellQuote(args)).replace("{key}", auth.apiKey)
                val out = runWithCredentialRetry(ext, manifest, auth, isAiPrompt, onOutput) {
                    runProcess(
                        listOf("/system/bin/sh", "-c", cmd), dir, args, auth, manifest,
                        allowedCapabilities = allowedCapabilities, isAiPrompt = isAiPrompt,
                        networkMode = ExtensionNetworkMode.from(db.extensionDao().get(ext.alias)?.networkMode),
                        onOutput = onOutput
                    )
                }
                parseProcessOutput(out, manifest, auth, isAiPrompt)
            }
        }
    }

    suspend fun runManifestLogin(
        ext: ExtensionEntity,
        auth: CliExtensionAuth,
        onOutput: ((String) -> Unit)? = null
    ): String? = withContext(Dispatchers.IO) {
        val manifest = readManifest(ext.alias)
        // 按 key 前缀推断回退 region，避免 mmx 这类 CLI 在弱网下探测失败而不落盘
        val loginArgs = CliLoginFallback.apply(
            auth.loginCommand.ifBlank { manifest?.auth?.loginArgs.orEmpty() },
            auth.apiKey
        )
        if (loginArgs.isBlank() || auth.apiKey.isBlank()) return@withContext null
        val dir = manifest?.let { extensionDir(ext.alias) } ?: dirFor(ext)
        val effectiveManifest = manifest ?: CliExtManifest(id = ext.alias)
        if (manifest != null) clearLegacyShims(ext.alias, manifest)
        val entryToken = NodeRuntime.splitCommandLine(effectiveManifest.entry).firstOrNull().orEmpty()
        val entryInvocation = manifest?.let { nodeEntryInvocation(ext.alias, it) }
            ?: if (entryToken.isNotBlank()) shellQuote(entryToken) else ""
        val keyToken = shellQuote(auth.apiKey)
        val expanded = loginArgs
            .replace("{key}", keyToken)
            .replace("{alias}", ext.alias)
            .replace("{entry}", entryInvocation)
        val resolved = if (manifest != null && !loginArgs.contains("{entry}")) {
            val invocation = nodeEntryInvocation(ext.alias, manifest)
            val first = NodeRuntime.splitCommandLine(expanded).firstOrNull()
            when {
                invocation == null -> expanded
                first != null && first in commandNames(ext.alias, manifest) -> {
                    val idx = expanded.indexOf(first)
                    if (idx >= 0) expanded.substring(0, idx) + invocation + expanded.substring(idx + first.length) else expanded
                }
                else -> "$invocation $expanded"
            }
        } else expanded
        val cmd = if (loginArgs.contains("{key}")) resolved else "${resolved.trimEnd()} $keyToken"
        val out = runProcess(listOf("/system/bin/sh", "-c", cmd), dir, "", auth, effectiveManifest, onOutput = onOutput)
        val ok = out.result?.isError != true
        if (ok) {
            settingsRepo.setCliExtensionAuth(ext.alias, auth.copy(credentialSynced = true))
        }
        return@withContext if (ok) {
            context.getString(R.string.cli_ext_login_written)
        } else {
            context.getString(R.string.cli_ext_login_failed, out.text.replace(auth.apiKey, "***").take(200))
        }
    }

    private suspend fun runWithCredentialRetry(
        ext: ExtensionEntity,
        manifest: CliExtManifest,
        auth: CliExtensionAuth,
        isAiPrompt: Boolean,
        onOutput: ((String) -> Unit)?,
        block: suspend () -> ProcessOutput
    ): ProcessOutput {
        val first = block()
        val loginTpl = auth.loginCommand.ifBlank { manifest.auth.loginArgs }
        if (isAiPrompt && auth.apiKey.isNotBlank() && loginTpl.isNotBlank() &&
            first.result?.isError == true && looksLikeMissingCredentials(first.text)
        ) {
            onOutput?.invoke(context.getString(R.string.cli_ext_auto_login_running))
            runManifestLogin(ext, auth, onOutput = onOutput)
            return block()
        }
        return first
    }

    private fun looksLikeMissingCredentials(text: String): Boolean {
        val t = text.lowercase()
        return "no credentials found" in t || "not logged in" in t ||
            "authentication required" in t || "missing api key" in t ||
            "api key is required" in t || ("please run" in t && "login" in t)
    }

    private fun dirFor(ext: ExtensionEntity): File =
        extensionDir(ext.alias).takeIf { it.isDirectory } ?: File(context.filesDir, "home").apply { mkdirs() }

    private fun runProcess(
        cmd: List<String>,
        dir: File,
        args: String,
        auth: CliExtensionAuth,
        manifest: CliExtManifest,
        timeoutSec: Long = 45,
        allowedCapabilities: List<String> = emptyList(),
        isAiPrompt: Boolean = false,
        networkMode: ExtensionNetworkMode = ExtensionNetworkMode.LOOPBACK,
        onOutput: ((String) -> Unit)? = null
    ): ProcessOutput {
        val maxLineChars = if (isAiPrompt) 65_536 else 4_000
        val maxBufChars = if (isAiPrompt) 512_000 else 16_000
        val maxResultChars = if (isAiPrompt) 400_000 else 4_000
        val startMs = System.currentTimeMillis()
        val pb = ProcessBuilder(cmd)
            .directory(dir)
            .redirectErrorStream(true)
        pb.environment().putAll(NodeRuntime.prepare(context))
        pb.environment()["HOME"] = ExtensionSandbox.prepareHome(context, dir).path
        pb.environment()["TMPDIR"] = ExtensionSandbox.prepareTmp(context, dir.name).path
        val localBin = File(dir, "node_modules/.bin").path
        pb.environment()["PATH"] = "$localBin:${pb.environment()["PATH"].orEmpty()}"
        ExtensionNetGuard.applyMode(pb.environment(), ExtensionNetGuard.guardFile(context), networkMode)
        pb.environment()["CLICKEY_ARGS"] = args
        pb.environment()["CLICKEY_EXTENSION_DIR"] = dir.path
        pb.environment()["CLICKEY_WORKSPACE_DIR"] = ExtensionSandbox.workspaceDir(context).path
        pb.environment()["CLICKEY_CAPABILITIES"] = allowedCapabilities.joinToString(",")
        if (auth.apiKey.isNotBlank()) {
            pb.environment()["CLICKEY_API_KEY"] = auth.apiKey
            val targetEnv = auth.envKey.ifBlank { manifest.auth.env }
            if (targetEnv.isNotBlank()) pb.environment()[targetEnv] = auth.apiKey
        }
        return runCatching {
            val proc = pb.start()
            activeProcess = proc
            val buf = StringBuilder()
            val ansiRegex = Regex("\u001B\\[[0-9;?]*[a-zA-Z]")
            try {
                proc.inputStream.bufferedReader().use { reader ->
                    val lineBuf = StringBuilder()
                    fun flushFrame() {
                        if (lineBuf.isEmpty()) return
                        val clean = lineBuf.toString().replace(ansiRegex, "").trimEnd()
                        lineBuf.setLength(0)
                        if (clean.isNotBlank()) {
                            synchronized(buf) { if (buf.length < maxBufChars) buf.appendLine(clean) }
                            onOutput?.invoke(clean.take(1000))
                        }
                    }
                    while (true) {
                        val ch = reader.read()
                        if (ch < 0) break
                        when (ch.toChar()) {
                            '\n', '\r' -> flushFrame()
                            else -> if (lineBuf.length < maxLineChars) lineBuf.append(ch.toChar())
                        }
                    }
                    flushFrame()
                }
                if (!proc.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    return ProcessOutput(
                        context.getString(
                            R.string.cli_ext_exec_timeout,
                            timeoutSec.toString(),
                            synchronized(buf) { buf.toString() }.takeLast(1500)
                        ),
                        CliCommandResult(timedOut = true, durationMs = System.currentTimeMillis() - startMs)
                    )
                }
            } finally {
                if (activeProcess === proc) activeProcess = null
            }
            val exit = proc.exitValue()
            val elapsed = System.currentTimeMillis() - startMs
            val clean = com.clickey.launcher.data.SecretCipher.redact(synchronized(buf) { buf.toString() }.trim(), auth.apiKey)
            if (exit != 0) {
                ProcessOutput(
                    context.getString(R.string.cli_ext_exit_code, exit, if (clean.isBlank()) "" else ": ${clean.takeLast(2000)}"),
                    CliCommandResult(exitCode = exit, durationMs = elapsed)
                )
            } else {
                ProcessOutput(
                    clean.take(maxResultChars).ifBlank { context.getString(R.string.cli_ext_no_output) },
                    CliCommandResult(exitCode = 0, durationMs = elapsed)
                )
            }
        }.getOrElse {
            ProcessOutput(
                context.getString(R.string.cli_ext_exec_error, it.message.orEmpty()),
                CliCommandResult(failed = true, durationMs = System.currentTimeMillis() - startMs)
            )
        }
    }

    private fun installNpmDependencies(dir: File, registry: String, onOutput: ((String) -> Unit)?): String {
        val node = findNode() ?: return ""
        val npmCli = NodeRuntime.npmCliJs(context) ?: return context.getString(R.string.cli_ext_npm_missing)
        val pkgFile = File(dir, "package.json")
        if (!pkgFile.isFile) return ""
        val manifest = readManifest(dir.name) ?: CliExtManifest(id = dir.name)
        val out = runProcess(
            listOf(
                node, npmCli.path, "install", "--omit=dev", "--no-audit", "--no-fund",
                "--loglevel=warn", "--fetch-retries=1", "--fetch-timeout=20000",
                "--registry=${registry.trimEnd('/')}"
            ),
            dir, "", CliExtensionAuth(), manifest, timeoutSec = 120, onOutput = onOutput
        )
        return if (out.result?.isError == true) {
            context.getString(R.string.cli_ext_dep_install_hint, out.text)
        } else {
            context.getString(R.string.cli_ext_dep_ready)
        }
    }

    /**
     * 构建后台服务实例的启动命令。优先使用 serviceEntry，否则回退到 entry；
     * 支持 {args}、{port} 占位符，自动接管 node 可执行文件路径，其余命令经 sh -c 执行。
     */
    fun buildBackgroundCommand(
        alias: String,
        manifest: CliExtManifest,
        extraArgs: String,
        port: Int
    ): List<String> {
        val dir = extensionDir(alias)
        val tpl = manifest.serviceEntry.ifBlank { manifest.entry }
        require(tpl.isNotBlank()) { context.getString(R.string.cli_ext_background_entry_missing, alias) }
        val tokens = NodeRuntime.splitCommandLine(tpl)
        val argTokens = NodeRuntime.splitCommandLine(extraArgs)
        val expanded = mutableListOf<String>()
        var inserted = false
        tokens.forEachIndexed { idx, part ->
            when (part) {
                "{args}" -> { expanded.addAll(argTokens); inserted = true }
                "{port}" -> expanded.add(port.toString())
                else -> {
                    val f = File(dir, part)
                    expanded.add(if (idx == 0 && f.exists()) f.path else part)
                }
            }
        }
        if (!inserted && argTokens.isNotEmpty()) expanded.addAll(argTokens)
        val first = expanded.firstOrNull().orEmpty()
        val node = findNode()
        val nodeEntry = if (manifest.runtime == "node" && first.isNotBlank() && !first.startsWith("-")) {
            listOf(first, "$first.js", "$first.mjs", "$first.cjs", "$first/index.js")
                .map { File(dir, it) }
                .firstOrNull { it.isFile }
        } else null
        return when {
            first == "node" || first.endsWith("/node") -> {
                requireNotNull(node) { context.getString(R.string.cli_ext_no_node_runtime) }
                listOf(node) + expanded.drop(1)
            }
            first.endsWith(".js") || first.endsWith(".mjs") || first.endsWith(".cjs") -> {
                requireNotNull(node) { context.getString(R.string.cli_ext_no_node_runtime) }
                listOf(node) + expanded
            }
            nodeEntry != null -> {
                requireNotNull(node) { context.getString(R.string.cli_ext_no_node_runtime) }
                listOf(node, nodeEntry.path) + expanded.drop(1)
            }
            else -> listOf("/system/bin/sh", "-c", expanded.joinToString(" ") { shellQuote(it) })
        }
    }

    internal fun findNode(): String? = NodeRuntime.nodeBinary(context)

    private fun prepareDir(alias: String): File {
        val dir = extensionDir(alias)
        if (dir.exists()) dir.deleteRecursively()
        dir.mkdirs()
        return dir
    }

    private fun writeManifest(dir: File, manifest: CliExtManifest) {
        File(dir, "clickey-ext.json").writeText(json.encodeToString(manifest))
    }

    private fun httpGet(url: String): String =
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}: $url")
            resp.body?.string() ?: error(context.getString(R.string.cli_ext_empty_response_url, url))
        }

    private fun downloadTo(url: String, dest: File) {
        dest.parentFile?.mkdirs()
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error(context.getString(R.string.cli_ext_download_failed, resp.code, url))
            val body = resp.body ?: error(context.getString(R.string.cli_ext_empty_response_url, url))
            body.byteStream().use { input -> FileOutputStream(dest).use { input.copyTo(it) } }
        }
    }

    private fun extractZip(input: java.io.InputStream, dest: File) {
        var count = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++count > 2000) error(context.getString(R.string.cli_ext_too_many_files))
                val out = safeChild(dest, entry.name)
                if (entry.isDirectory) out.mkdirs()
                else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { zip.copyTo(it) }
                }
            }
        }
    }

    private fun extractTarGz(input: java.io.InputStream, dest: File, stripPrefix: String) {
        GZIPInputStream(input).use { gz ->
            val buf = ByteArray(512)
            var count = 0
            while (true) {
                var offset = 0
                while (offset < 512) {
                    val n = gz.read(buf, offset, 512 - offset)
                    if (n < 0) return
                    offset += n
                }
                val allZero = buf.all { b -> b == 0.toByte() }
                if (allZero) break
                val name = String(buf, 0, 100).trimEnd('\u0000')
                if (name.isBlank()) break
                val sizeOct = String(buf, 124, 12).trim('\u0000', ' ').ifBlank { "0" }
                val size = sizeOct.toLongOrNull(8) ?: 0L
                val type = buf[156]
                val entryName = if (stripPrefix.isNotEmpty() && name.startsWith(stripPrefix)) name.removePrefix(stripPrefix) else name
                if (++count > 2000) error(context.getString(R.string.cli_ext_too_many_files))
                if (entryName.isNotBlank() && type != '5'.code.toByte()) {
                    val out = safeChild(dest, entryName)
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { fos ->
                        var remaining = size
                        val data = ByteArray(8192)
                        while (remaining > 0) {
                            val n = gz.read(data, 0, minOf(data.size.toLong(), remaining).toInt())
                            if (n < 0) break
                            fos.write(data, 0, n)
                            remaining -= n
                        }
                    }
                    val modeOct = String(buf, 100, 8).trim('\u0000', ' ').ifBlank { "0" }
                    val mode = modeOct.toIntOrNull(8) ?: 0
                    if (mode and 0b111000 != 0) out.setExecutable(true, false)
                }
                val pad = (512 - (size % 512)) % 512
                var skipped = 0L
                while (skipped < pad) {
                    val n = gz.read(buf, 0, (pad - skipped).toInt())
                    if (n < 0) break
                    skipped += n
                }
            }
        }
    }

    private fun safeChild(dest: File, name: String): File {
        val out = File(dest, name).canonicalFile
        require(out.path.startsWith(dest.canonicalPath + File.separator)) { context.getString(R.string.cli_ext_illegal_path, name) }
        return out
    }

    private fun copyDir(src: File, dst: File) {
        src.listFiles()?.forEach { f ->
            val target = File(dst, f.name)
            if (f.isDirectory) { target.mkdirs(); copyDir(f, target) } else f.copyTo(target, overwrite = true)
        }
    }

    private fun String.sanitizeAlias(): String =
        substringBefore('@').lowercase().replace(Regex("[^a-z0-9_\\-]"), "_").trim('_').ifBlank { "ext" }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
