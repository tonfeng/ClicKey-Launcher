package com.clickey.launcher.cli

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.clickey.launcher.R
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.SkillEntity
import com.clickey.launcher.tool.rtText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream

data class ParsedSkill(
    val name: String,
    val description: String,
    val body: String
)

object SkillManager {
    private val frontmatterRegex = Regex("\\A---\\s*\\r?\\n([\\s\\S]*?)\\r?\\n---\\s*\\r?\\n?([\\s\\S]*)\\z")

    fun skillsRoot(context: Context): File = File(context.filesDir, "skills").apply { mkdirs() }

    fun skillDir(context: Context, name: String): File =
        File(skillsRoot(context), sanitizeName(name))

    fun sanitizeName(raw: String): String =
        raw.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "-").trim('-').take(48).ifBlank { "skill" }

    fun parseSkillMarkdown(raw: String, fallbackName: String = "skill"): ParsedSkill {
        val m = frontmatterRegex.find(raw.trim())
        val front = m?.groupValues?.get(1).orEmpty()
        val body = (m?.groupValues?.get(2) ?: raw).trim()
        fun field(key: String): String = front.lines()
            .firstOrNull { it.trimStart().startsWith("$key:") }
            ?.substringAfter(":")
            ?.trim()
            ?.removeSurrounding("\"")
            ?.removeSurrounding("'")
            .orEmpty()
        val heading = body.lines().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim().orEmpty()
        return ParsedSkill(
            name = sanitizeName(field("name").ifBlank { fallbackName }),
            description = field("description")
                .ifBlank { heading.ifBlank { rtText(R.string.rt_skill_custom_description, "自定义技能 $fallbackName", fallbackName) } }
                .take(300),
            body = body
        )
    }

    fun formatSkillMarkdown(name: String, description: String, body: String): String {
        val safeDesc = description.replace("\r", " ").replace("\n", " ").trim()
        val cleanBody = body.trim().removePrefix("---").trimStart()
        return "---\nname: ${sanitizeName(name)}\ndescription: $safeDesc\n---\n\n$cleanBody\n"
    }

    suspend fun save(
        context: Context,
        db: AppDatabase,
        name: String,
        description: String,
        body: String,
        enabled: Boolean = true
    ): SkillEntity = withContext(Dispatchers.IO) {
        val safeName = sanitizeName(name)
        val existing = db.skillDao().get(safeName)
        val dir = skillDir(context, safeName).apply { mkdirs() }
        val md = formatSkillMarkdown(safeName, description, body)
        val target = File(dir, "SKILL.md")
        val tmp = File(dir, ".SKILL.md.tmp")
        tmp.writeText(md, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(md, Charsets.UTF_8)
            tmp.delete()
        }
        val entity = SkillEntity(
            name = safeName,
            description = description.trim()
                .ifBlank { context.getString(R.string.rt_skill_custom_description, safeName) }
                .take(300),
            enabled = enabled,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        db.skillDao().upsert(entity)
        entity
    }

    suspend fun setEnabled(db: AppDatabase, name: String, enabled: Boolean) {
        val safe = sanitizeName(name)
        val cur = db.skillDao().get(safe) ?: return
        db.skillDao().upsert(cur.copy(enabled = enabled, updatedAt = System.currentTimeMillis()))
    }

    suspend fun delete(context: Context, db: AppDatabase, name: String) = withContext(Dispatchers.IO) {
        val safe = sanitizeName(name)
        db.skillDao().delete(safe)
        skillDir(context, safe).deleteRecursively()
    }

    fun readContent(context: Context, name: String, resource: String? = null, maxChars: Int = 40_000): String {
        val dir = skillDir(context, name)
        val target = if (resource.isNullOrBlank()) File(dir, "SKILL.md") else ExtensionSandbox.resolveInside(dir, resource)
        require(target.isFile) { context.getString(R.string.rt_skill_file_not_found, resource ?: "SKILL.md") }
        require(!ExtensionSandbox.isSecretPath(target)) { context.getString(R.string.rt_skill_secret_forbidden) }
        val text = target.readText(Charsets.UTF_8)
        return if (resource.isNullOrBlank()) parseSkillMarkdown(text, name).body.take(maxChars) else text.take(maxChars)
    }

    fun listResources(context: Context, name: String): List<String> {
        val dir = skillDir(context, name)
        if (!dir.isDirectory) return emptyList()
        return dir.walkTopDown().filter { it.isFile && !ExtensionSandbox.isSecretPath(it) }.take(50)
            .map { it.relativeTo(dir).path }.toList()
    }

    suspend fun importUri(context: Context, db: AppDatabase, uri: Uri): String = withContext(Dispatchers.IO) {
        val displayName = queryName(context, uri) ?: "imported-skill.md"
        when {
            displayName.endsWith(".zip", true) -> importZip(context, db, uri, displayName)
            else -> {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error(context.getString(R.string.rt_skill_read_failed))
                require(raw.length <= 512 * 1024) { context.getString(R.string.rt_skill_too_large) }
                val parsed = parseSkillMarkdown(raw, displayName.substringBeforeLast('.'))
                save(context, db, parsed.name, parsed.description, parsed.body, enabled = true)
                context.getString(R.string.rt_skill_imported, parsed.name)
            }
        }
    }

    private fun importZip(context: Context, db: AppDatabase, uri: Uri, displayName: String): String {
        val staging = File(context.cacheDir, "skill_import_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zip ->
                    var total = 0L
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val out = ExtensionSandbox.resolveInside(staging, entry.name)
                        if (entry.isDirectory) out.mkdirs() else {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { zip.copyTo(it) }
                            total += out.length()
                            require(total <= 5 * 1024 * 1024) { context.getString(R.string.rt_skill_zip_too_large) }
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error(context.getString(R.string.rt_skill_zip_read_failed))
            val mdFile = staging.walkTopDown().firstOrNull { it.isFile && it.name.equals("SKILL.md", true) }
                ?: error(context.getString(R.string.rt_skill_md_missing))
            val rootDir = mdFile.parentFile!!
            val parsed = parseSkillMarkdown(mdFile.readText(Charsets.UTF_8), displayName.substringBeforeLast('.'))
            val dest = skillDir(context, parsed.name)
            if (dest.exists()) dest.deleteRecursively()
            rootDir.copyRecursively(dest, overwrite = true)
            val existing = kotlinx.coroutines.runBlocking { db.skillDao().get(parsed.name) }
            val entity = SkillEntity(
                name = parsed.name,
                description = parsed.description,
                enabled = true,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
            kotlinx.coroutines.runBlocking { db.skillDao().upsert(entity) }
            val fileCount = dest.walkTopDown().filter { it.isFile }.count()
            return context.getString(R.string.rt_skill_imported_with_files, parsed.name, fileCount)
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun syncFromDisk(context: Context, db: AppDatabase) = withContext(Dispatchers.IO) {
        skillsRoot(context).listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val md = File(dir, "SKILL.md")
            if (md.isFile && db.skillDao().get(dir.name) == null) {
                val parsed = parseSkillMarkdown(md.readText(Charsets.UTF_8), dir.name)
                db.skillDao().upsert(SkillEntity(parsed.name, parsed.description, enabled = true))
            }
        }
    }

    /**
     * 首次启动播种内置技能；用户主动删除后不再重复恢复，也不覆盖用户修改。
     */
    suspend fun seedBuiltinSkills(
        context: Context,
        db: AppDatabase,
        settingsRepo: com.clickey.launcher.data.SettingsRepository
    ) = withContext(Dispatchers.IO) {
        BUILTIN_SKILLS.forEach { (name, desc, body) ->
            if (!settingsRepo.isBuiltinSkillSeeded(name)) {
                if (db.skillDao().get(name) == null) {
                    save(context, db, name, desc, body, enabled = true)
                }
                settingsRepo.markBuiltinSkillSeeded(name)
            }
        }
    }

    private val BUILTIN_SKILLS = listOf(
        Triple(
            "extension-guide",
            "ClicKey 扩展规则指南：创建、修改、配置、调试扩展与后台服务实例（含网络回环/NAT/透传）时使用",
            """
# ClicKey 扩展开发与管理规则

当需要创建新扩展、修改自身或其他扩展代码/清单、配置权限与网络、启动或调试后台服务实例时，严格遵循本指南。

## 1. 目录与沙盒边界
- 每个扩展拥有独立目录 `files/cli_extensions/<alias>/` 与独立 `HOME`（`files/ext_home/<alias>`）。
- 清单文件为扩展根目录下的 `clickey-ext.json`；`workspace` 是所有扩展共享的工作区（`files/agent_workspace`）。
- 禁止路径穿越（`..`），禁止读取或写入 `.env`、私钥、Cookie、登录态等敏感文件；`ext.read` 会自动过滤密钥。
- `ext.write` 覆盖已有文件前会自动备份（保留最近 5 份）；修改导致异常时用 `ext.rollback` 回滚。

## 2. 权限模型
- **自身**：当前 AI 来源扩展默认可读；修改文件需开启「AI 可改文件」(`allowAiWrite`)。
- **其他扩展**：读取文件、调用（`ext.invoke`）、修改配置（`ext.configure`）、启停实例均需目标扩展开启「AI 可调用」(`aiExposed`)；写入文件还需「AI 可改文件」。
- **创建/安装新扩展**：需用户在 `设置 › AI 集成 › 安装与管理 CLI 扩展` 开启「允许 AI 创建扩展」。未开启时 `ext.create` / `ext.install` 会返回 `PERMISSION_DENIED`，应提示用户开启而非反复重试。
- 通过 `ext.create` 创建的空白扩展默认开启 `aiExposed`、`allowAiWrite`、`backgroundAllowed`，可直接编写与调试。
- **删除扩展**：`ext.delete` 仅允许删除未在后台运行、非当前 AI 自身、且未被其他扩展代码/配置或技能引用的扩展；调用后会挂起并等待用户在底部审批条确认，批准或拒绝后自动继续后续轮次。

## 3. 清单 `clickey-ext.json` 关键字段
- `id`（必填，与目录别名一致）、`name`、`version`、`description`。
- `runtime`：`node`（内置 Node 运行时，推荐）、`shell`（`/system/bin/sh`）、`js`（Rhino 同步脚本，不支持长驻后台）、`http`（无本地进程）。
- `entry`：前台命令入口，如 `"index.js {args}"` 或 `"sh run.sh {args}"`。
- `serviceEntry`：后台服务入口（可选），如 `"node server.js"`；留空则回退使用 `entry`。
- `aiEntry` / `aiCapable`：AI 提示词入口及是否可作为 AI 来源；纯服务应用应设 `aiCapable: false`。
- `output` / `aiOutput`：输出解析（`raw` / `auto` / JSON 字段路径）。
- 占位符：`{args}` 命令参数、`{port}` 实例端口、`{key}` API 密钥（仅 shell）。

## 4. 运行时环境变量
- 通用：`HOME`、`TMPDIR`、`CLICKEY_EXTENSION_DIR`、`CLICKEY_WORKSPACE_DIR`、`CLICKEY_ALIAS`。
- 后台实例额外注入：`CLICKEY_BACKGROUND=1`、`PORT`、`HOST`、`CLICKEY_PORT`、`CLICKEY_HOST`、`CLICKEY_SERVICE_URL`、`CLICKEY_NETWORK_MODE`、`CLICKEY_NAT_EXTERNAL_PORT`（NAT 模式）。
- 服务应优先读取 `process.env.PORT` 与 `process.env.HOST`，启动后打印 `listening on http://<host>:<port>` 以便自动识别端口。

## 5. 三档网络模式（`networkMode`）
- `loopback`（内部回环，默认）：强制仅监听 `127.0.0.1`，仅本机与 AI（`ext.request`）可访问；即使代码写 `0.0.0.0` 也会被门控收敛。
- `nat`（受控端口映射）：进程仍仅监听 `127.0.0.1:<internalPort>`，由 ClicKey 用户态 TCP 转发器监听 `0.0.0.0:<natExternalPort>` 转发到内部端口，仅暴露指定端口到局域网。内外端口不能相同；`0` 表示自动分配空闲端口。
- `passthrough`（全接口透传）：不做监听限制或代理，可直接绑定任意网卡 IP（Wi-Fi/VPN）、IPv6、UDP 广播/组播（mDNS/SSDP）。
- 修改网络模式或端口后，需 `ext.stop` 再 `ext.start` 重启实例生效。

## 6. 标准开发与调试流程
1. **创建**：`ext.create`（指定 `alias`、`runtime: "node"|"shell"|"js"`）。
2. **编写**：`ext.write` 写入 `index.js` / `run.sh`；如需调整入口或描述，用 `ext.read` 读取后 `ext.write` 更新 `clickey-ext.json`。
3. **测试命令**：`ext.invoke`（`aiPrompt: false`）验证普通参数输出。
4. **运行后台服务**：`ext.start` → `ext.status` 查看 PID/回环地址/局域网地址 → 异常时用 `ext.logs` 查看最近日志并修复 → `ext.request`（仅限 `127.0.0.1`）调用 HTTP 接口验证 → 完成后 `ext.stop` 强制停止整个进程树。
5. **安装第三方扩展**：`ext.install` 支持 `npm:<包名>[@版本]`、`.zip/.tgz/.js/.sh/.json` URL；无 `bin` 的 npm 包会自动识别 `scripts.start` 或 `main` 作为服务入口。

## 7. 注意事项
- 前台 `ext.invoke` 有超时限制（普通 45s，AI 120s），长驻服务必须走后台实例。
- 强制停止会递归终止整个子进程树；不要在扩展内守护无法退出的孤儿进程。
- 常用 CLI：`/ext list`、`/ext info <别名>`、`/ext status [别名]`、`/ext logs <别名>`、`/ext net <别名> <loopback|nat|passthrough> [外部端口]`、`/ext bg <别名> <on|off>`。
            """.trim()
        )
    )


    private fun queryName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
}
