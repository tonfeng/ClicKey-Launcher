package com.clickey.launcher.tool

import android.content.Context
import com.clickey.launcher.cli.CliExtensionAuth
import com.clickey.launcher.cli.CliExtensionPackageManager
import com.clickey.launcher.cli.CliExtensionRuntime
import com.clickey.launcher.cli.ExtensionDeletionApprover
import com.clickey.launcher.cli.ExtensionInstanceManager
import com.clickey.launcher.cli.ExtensionSandbox
import com.clickey.launcher.cli.PendingExtensionDeletion
import com.clickey.launcher.cli.SkillManager
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiRuntimeMode
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.SettingsRepository
import com.clickey.launcher.data.exposedCapabilitiesForExtension
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun containsAliasRef(text: String, alias: String): Boolean {
    if (text.isBlank() || alias.isBlank()) return false
    return Regex("""(?<![a-zA-Z0-9_-])/?${Regex.escape(alias)}(?![a-zA-Z0-9_-])""").containsMatchIn(text)
}

object ExtensionDeviceTools {
    fun create(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        packageManager: CliExtensionPackageManager,
        instanceManager: ExtensionInstanceManager,
        deletionApprover: ExtensionDeletionApprover
    ): List<DeviceTool> = listOf(
        extList(context, db, settingsRepo, packageManager, instanceManager),
        extInvoke(db, settingsRepo, packageManager),
        extRead(context, db, settingsRepo),
        extWrite(context, db, settingsRepo),
        extRollback(context, db, settingsRepo),
        extConfigure(db, settingsRepo),
        extInstall(db, settingsRepo, packageManager),
        extCreate(db, settingsRepo, packageManager),
        extDelete(context, db, settingsRepo, packageManager, instanceManager, deletionApprover),
        extUpdate(db, settingsRepo, packageManager),
        extStart(db, settingsRepo, instanceManager),
        extStop(db, settingsRepo, instanceManager),
        extStatus(db, settingsRepo, instanceManager),
        extLogs(db, settingsRepo, instanceManager),
        extRequest(db, settingsRepo, instanceManager),
        skillsList(db),
        skillsRead(context, db),
        skillsSave(context, db)
    )

    private fun isSelf(cfg: LauncherSettings, alias: String): Boolean =
        cfg.aiRuntimeMode == AiRuntimeMode.CLI && cfg.activeCliAlias.equals(alias, ignoreCase = true)

    private suspend fun requireExt(db: AppDatabase, cfg: LauncherSettings, alias: String, write: Boolean): ExtensionEntity {
        val safe = ExtensionSandbox.sanitizeAlias(alias)
        if (safe == ExtensionSandbox.WORKSPACE_ALIAS) return ExtensionEntity(safe, "workspace", "")
        val ext = db.extensionDao().get(safe) ?: throw IllegalArgumentException("扩展不存在: /$safe")
        if (!isSelf(cfg, safe) && !ext.aiExposed) {
            throw SecurityException("扩展 /$safe 未开启「AI 可调用」，请在 设置 › CLI 扩展 中开启")
        }
        if (write && !ext.allowAiWrite) {
            throw SecurityException("扩展 /$safe 未开启「允许 AI 修改文件」，无法写入")
        }
        return ext
    }

    private fun targetAlias(args: JsonObject, ctx: DeviceToolContext): String =
        args.optString("alias") ?: ctx.callerId.ifBlank { ExtensionSandbox.WORKSPACE_ALIAS }

    private fun extList(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        pm: CliExtensionPackageManager,
        instanceManager: ExtensionInstanceManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.list",
            title = "列出扩展插件",
            description = "列出当前 AI 可访问的扩展（自身 + 已开启 AI 调用的扩展）及其模型、写权限、后台运行与网络暴露状态",
            capability = AiCapability.PLUGINS,
            inputSchema = emptyObjectSchema()
        )
    ) { _, ctx ->
        val cfg = ctx.settings
        val exts = db.extensionDao().observeAll().first()
        val arr = buildJsonArray {
            exts.filter { isSelf(cfg, it.alias) || it.aiExposed }.forEach { ext ->
                val manifest = pm.readManifest(ext.alias)
                val auth = cfg.cliAuths[ext.alias] ?: CliExtensionAuth()
                val inst = instanceManager.get(ext.alias)
                add(buildJsonObject {
                    put("alias", ext.alias)
                    put("isSelf", isSelf(cfg, ext.alias))
                    put("aiExposed", ext.aiExposed)
                    put("allowAiWrite", ext.allowAiWrite)
                    put("networkMode", ext.networkMode)
                    put("natExternalPort", ext.natExternalPort)
                    put("backgroundAllowed", ext.backgroundAllowed)
                    put("serviceEntry", manifest?.serviceEntry.orEmpty())
                    put("instanceStatus", inst.statusLabel)
                    put("instancePort", inst.port)
                    put("instanceInternalPort", inst.internalPort)
                    put("model", manifest?.model ?: auth.modelName)
                    put("status", auth.statusLabel)
                    put("directory", ExtensionSandbox.packageDir(context, ext.alias).path)
                })
            }
            add(buildJsonObject {
                put("alias", ExtensionSandbox.WORKSPACE_ALIAS)
                put("type", "shared_workspace")
                put("allowAiWrite", true)
                put("directory", ExtensionSandbox.workspaceDir(context).path)
            })
        }
        DeviceToolResult.success("共 ${arr.size} 个可访问扩展/工作区", arr)
    }

    private fun extInvoke(db: AppDatabase, settingsRepo: SettingsRepository, pm: CliExtensionPackageManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.invoke",
            title = "调用扩展插件",
            description = "调用其他已开启「AI 可调用」的扩展命令或 AI 能力（类似 IDE 插件调用）；不可递归调用自身 AI 提示",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，如 mmx-cli"),
                    "args" to stringParam("传给扩展的命令参数或提示词"),
                    "aiPrompt" to booleanParam("是否以 AI 提示词模式调用（默认 false，执行扩展普通命令）", false)
                ),
                required = listOf("alias", "args")
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(args.optString("alias") ?: "")
        val ext = requireExt(db, ctx.settings, alias, write = false)
        val extArgs = args.optString("args") ?: ""
        val asAi = args.optBoolean("aiPrompt", false)
        if (asAi && isSelf(ctx.settings, alias)) {
            return@DeviceTool DeviceToolResult.error("SELF_RECURSION", "不能递归调用当前 AI 自身；请直接回答，或用 ext.read/ext.write 维护自身文件")
        }
        val auth = ctx.settings.cliAuths[alias] ?: CliExtensionAuth()
        if (pm.readManifest(alias) != null) {
            val caps = exposedCapabilitiesForExtension(ctx.settings.capabilityLevels, ctx.settings.localMode, true).map { it.name }
            val res = pm.execute(ext, extArgs, auth, isAiPrompt = asAi, allowedCapabilities = caps)
                ?: return@DeviceTool DeviceToolResult.error("EXEC_FAILED", "扩展 /$alias 执行失败")
            if (res.result?.exitCode != 0) return@DeviceTool DeviceToolResult.error("EXEC_FAILED", res.text)
            DeviceToolResult.success(res.text)
        } else {
            val text = CliExtensionRuntime.execute(ext, extArgs, auth, aiAllowed = true)
            DeviceToolResult.success(text)
        }
    }

    private fun extRead(context: Context, db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.read",
            title = "读取扩展文件",
            description = "读取自身或被授权扩展目录内的文本文件（自动过滤密钥）；path 留空则列出目录结构。alias 默认自身",
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身，或 workspace 共享工作区"),
                    "path" to stringParam("目录内相对路径；留空表示列出文件清单")
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = false)
        val path = args.optString("path").orEmpty()
        if (path.isBlank()) {
            val files = ExtensionSandbox.listFiles(context, alias)
            DeviceToolResult.success(if (files.isEmpty()) "目录为空或尚未创建" else files.joinToString("\n"))
        } else {
            DeviceToolResult.success(ExtensionSandbox.readText(context, alias, path))
        }
    }

    private fun extWrite(context: Context, db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.write",
            title = "修改扩展文件",
            description = "修改自身（需开启允许 AI 修改）或已授权扩展/workspace 内的文件；覆盖前自动备份，可用 ext.rollback 回滚",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身"),
                    "path" to stringParam("目录内相对路径，如 clickey-ext.json 或 bin/cli.js"),
                    "content" to stringParam("完整文件内容（UTF-8 文本，≤256KB）")
                ),
                required = listOf("path", "content")
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = true)
        val path = args.optString("path") ?: return@DeviceTool DeviceToolResult.error("INVALID_PATH", "缺少 path")
        val content = (args["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少 content")
        val existed = ExtensionSandbox.resolveInside(ExtensionSandbox.baseDir(context, alias), path).exists()
        ExtensionSandbox.writeText(context, alias, path, content)
        DeviceToolResult.success("已写入 $alias/$path（${content.length} 字符）" + if (existed) "，旧版本已备份，可用 ext.rollback 回滚" else "")
    }

    private fun extRollback(context: Context, db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.rollback",
            title = "回滚扩展文件",
            description = "将自身或已授权扩展的文件恢复到最近一次 AI 修改前的备份，用于自我修复失败后的回退",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身"),
                    "path" to stringParam("要恢复的文件相对路径")
                ),
                required = listOf("path")
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = true)
        val path = args.optString("path") ?: return@DeviceTool DeviceToolResult.error("INVALID_PATH", "缺少 path")
        val ok = ExtensionSandbox.rollback(context, alias, path)
        if (ok) DeviceToolResult.success("已回滚 $alias/$path ✓")
        else DeviceToolResult.error("NO_BACKUP", "未找到 $alias/$path 的历史备份")
    }

    private fun extDelete(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        pm: CliExtensionPackageManager,
        im: ExtensionInstanceManager,
        approver: ExtensionDeletionApprover
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.delete",
            title = "删除扩展",
            description = "删除未在运行且无依赖的扩展（不可恢复，需用户开启「允许 AI 创建扩展」并在弹出审批条中确认）",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("要删除的扩展别名"),
                    "reason" to stringParam("删除原因（展示给用户审批）")
                ),
                required = listOf("alias")
            )
        )
    ) { args, ctx ->
        if (!com.clickey.launcher.data.canAiCreateExtensions(ctx.settings)) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_DENIED",
                "未开启「允许 AI 创建扩展」权限，无法删除扩展；请在 设置 › AI 集成 › 安装与管理 CLI 扩展 顶部开启"
            )
        }
        val alias = ExtensionSandbox.sanitizeAlias(args.optString("alias") ?: "")
        if (alias == ExtensionSandbox.WORKSPACE_ALIAS || alias == "self") {
            return@DeviceTool DeviceToolResult.error("INVALID_TARGET", "不允许删除保留目录 /$alias")
        }
        if (isSelf(ctx.settings, alias)) {
            return@DeviceTool DeviceToolResult.error("INVALID_TARGET", "不能删除当前正在运行的 AI 自身 /$alias，请先切换 AI 来源")
        }
        val ext = db.extensionDao().get(alias)
            ?: return@DeviceTool DeviceToolResult.error("NOT_FOUND", "扩展不存在: /$alias")
        if (im.get(alias).isActive) {
            return@DeviceTool DeviceToolResult.error("EXTENSION_RUNNING", "扩展 /$alias 正在后台运行，请先调用 ext.stop 停止后再删除")
        }

        val dependents = mutableListOf<String>()
        val others = db.extensionDao().observeAll().first().filter { !it.alias.equals(alias, ignoreCase = true) }
        others.forEach { other ->
            val auth = ctx.settings.cliAuths[other.alias]
            val cfgText = listOfNotNull(auth?.aiTemplate, auth?.envKey).joinToString("\n")
            val manifestText = pm.readManifest(other.alias)?.toString().orEmpty()
            val dir = ExtensionSandbox.packageDir(context, other.alias)
            val codeHits = runCatching {
                dir.walkTopDown()
                    .filter { f ->
                        f.isFile && f.length() in 1..65_536 &&
                            !f.path.contains("/node_modules/") &&
                            f.extension.lowercase() in listOf("js", "mjs", "cjs", "sh", "json", "md", "txt")
                    }
                    .filter { f -> runCatching { containsAliasRef(f.readText(Charsets.UTF_8), alias) }.getOrDefault(false) }
                    .take(3)
                    .map { f -> "/${other.alias}/${f.relativeTo(dir).path}" }
                    .toList()
            }.getOrDefault(emptyList())
            if (containsAliasRef(cfgText, alias) || containsAliasRef(manifestText, alias) || codeHits.isNotEmpty()) {
                dependents.add("/${other.alias}" + if (codeHits.isNotEmpty()) " (${codeHits.joinToString(", ")})" else "")
            }
        }
        db.skillDao().observeAll().first().filter { it.enabled }.forEach { skill ->
            val body = runCatching { SkillManager.readContent(context, skill.name) }.getOrDefault("")
            if (containsAliasRef(body, alias)) dependents.add("技能 ${skill.name}")
        }
        if (dependents.isNotEmpty()) {
            return@DeviceTool DeviceToolResult.error(
                "HAS_DEPENDENTS",
                "扩展 /$alias 仍被以下对象引用，请先解除依赖后再删除：\n" + dependents.joinToString("\n")
            )
        }

        val manifest = pm.readManifest(alias)
        val fileCount = runCatching {
            ExtensionSandbox.packageDir(context, alias).walkTopDown().count { it.isFile }
        }.getOrDefault(0)
        val detail = buildString {
            append("版本 ${manifest?.version ?: "未知"} · $fileCount 个文件 · 目录 files/cli_extensions/$alias")
            args.optString("reason")?.takeIf { it.isNotBlank() }?.let { append("\n原因: $it") }
        }
        val approved = approver.requestApproval(
            PendingExtensionDeletion(alias = alias, name = manifest?.name ?: ext.type, detail = detail)
        )
        if (!approved) {
            return@DeviceTool DeviceToolResult.error("APPROVAL_REJECTED", "用户未批准（或超时未确认）删除扩展 /$alias，操作已取消")
        }
        im.stop(alias, "删除扩展前停止")
        db.extensionDao().delete(alias)
        pm.removeFiles(alias)
        settingsRepo.removeCliExtensionAuth(alias)
        DeviceToolResult.success("已删除扩展 /$alias 及其本地文件与凭证 ✓")
    }

    private fun extConfigure(db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.configure",
            title = "配置扩展选项",
            description = "维护已授权扩展的非敏感配置（AI 暴露、写权限、网络暴露、后台运行、固定端口、模型名、AI 参数模板），不涉及 API 密钥",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身"),
                    "aiExposed" to booleanParam("是否允许其他 AI 调用该扩展"),
                    "allowAiWrite" to booleanParam("是否允许 AI 修改该扩展文件"),
                    "networkMode" to stringParam("网络模式：loopback=内部回环(仅127.0.0.1) / nat=受控端口映射(仅暴露指定外部端口) / passthrough=全接口协议透传"),
                    "natExternalPort" to intParam("NAT 模式下的外部映射端口（0 表示自动分配空闲端口）", minimum = 0, maximum = 65535),
                    "backgroundAllowed" to booleanParam("是否允许以实例方式后台运行"),
                    "servicePort" to intParam("后台实例固定内部监听端口（0 表示自动分配空闲端口）", minimum = 0, maximum = 65535),
                    "modelName" to stringParam("模型名称"),
                    "aiTemplate" to stringParam("AI 对话参数模板")
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        val ext = requireExt(db, ctx.settings, alias, write = false)
        if (alias == ExtensionSandbox.WORKSPACE_ALIAS) return@DeviceTool DeviceToolResult.error("INVALID_TARGET", "workspace 无需配置")
        val next = ext.copy(
            aiExposed = args["aiExposed"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull } ?: ext.aiExposed,
            allowAiWrite = args["allowAiWrite"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull } ?: ext.allowAiWrite,
            networkMode = args.optString("networkMode")?.let { com.clickey.launcher.cli.ExtensionNetworkMode.from(it).name.lowercase() } ?: ext.networkMode,
            natExternalPort = if (args.containsKey("natExternalPort")) args.optInt("natExternalPort", ext.natExternalPort).coerceIn(0, 65535) else ext.natExternalPort,
            backgroundAllowed = args["backgroundAllowed"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull } ?: ext.backgroundAllowed,
            servicePort = if (args.containsKey("servicePort")) args.optInt("servicePort", ext.servicePort).coerceIn(0, 65535) else ext.servicePort
        )
        db.extensionDao().upsert(next)
        val prevAuth = ctx.settings.cliAuths[alias] ?: CliExtensionAuth()
        val nextAuth = prevAuth.copy(
            modelName = args.optString("modelName") ?: prevAuth.modelName,
            aiTemplate = args.optString("aiTemplate") ?: prevAuth.aiTemplate
        )
        if (nextAuth != prevAuth) settingsRepo.setCliExtensionAuth(alias, nextAuth)
        DeviceToolResult.success(
            "已更新 /$alias 配置（aiExposed=${next.aiExposed}, allowAiWrite=${next.allowAiWrite}, " +
                "networkMode=${next.networkMode}, natExternalPort=${next.natExternalPort}, " +
                "backgroundAllowed=${next.backgroundAllowed}, servicePort=${next.servicePort}）"
        )
    }

    private fun extInstall(db: AppDatabase, settingsRepo: SettingsRepository, pm: CliExtensionPackageManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.install",
            title = "安装扩展",
            description = "从 npm（npm:包名）或 URL 拉取安装新的 CLI 扩展到本机（需开启「允许 AI 创建扩展」权限）",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(mapOf("source" to stringParam("npm:<包名> 或扩展包 URL")), required = listOf("source"))
        )
    ) { args, _ ->
        if (!com.clickey.launcher.data.canAiCreateExtensions(settingsRepo.currentSettings())) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_DENIED",
                "未开启「允许 AI 创建扩展」权限，无法自行安装扩展；请在 设置 › AI 集成 › 安装与管理 CLI 扩展 顶部开启"
            )
        }
        val source = args.optString("source") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少 source")
        val result = pm.install(source)
        Regex("""已安装扩展 /([a-z0-9_-]+)""").find(result)?.groupValues?.get(1)?.let { installed ->
            db.extensionDao().get(installed)?.let { ext ->
                db.extensionDao().upsert(ext.copy(aiExposed = true, allowAiWrite = true))
            }
        }
        DeviceToolResult.success(result)
    }

    private fun extCreate(db: AppDatabase, settingsRepo: SettingsRepository, pm: CliExtensionPackageManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.create",
            title = "创建空白扩展",
            description = "创建空白扩展骨架（Node/Shell/JS），默认开启该扩展的 AI 可调用、AI 可改文件与允许后台运行，便于 AI 从零编写新扩展（需开启「允许 AI 创建扩展」权限）",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("新扩展别名（小写字母/数字/下划线/中划线）"),
                    "runtime" to stringParam("运行时：node（默认，内置 CLI+HTTP 服务模板）/ shell / js"),
                    "name" to stringParam("扩展显示名称"),
                    "description" to stringParam("扩展功能描述")
                ),
                required = listOf("alias")
            )
        )
    ) { args, _ ->
        if (!com.clickey.launcher.data.canAiCreateExtensions(settingsRepo.currentSettings())) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_DENIED",
                "未开启「允许 AI 创建扩展」权限，无法创建空白扩展；请在 设置 › AI 集成 › 安装与管理 CLI 扩展 顶部开启"
            )
        }
        val alias = args.optString("alias") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少 alias")
        runCatching {
            pm.createBlankExtension(
                alias = alias,
                runtime = args.optString("runtime") ?: "node",
                name = args.optString("name").orEmpty(),
                description = args.optString("description").orEmpty()
            )
        }.fold(
            onSuccess = { DeviceToolResult.success(it) },
            onFailure = { DeviceToolResult.error("CREATE_FAILED", it.message ?: "创建失败") }
        )
    }

    private fun extUpdate(db: AppDatabase, settingsRepo: SettingsRepository, pm: CliExtensionPackageManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.update",
            title = "更新扩展",
            description = "更新自身或已开启「AI 可调用」的扩展到最新版本",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(mapOf("alias" to stringParam("扩展别名，默认为当前 AI 自身")))
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = false)
        DeviceToolResult.success(pm.update(alias))
    }

    private fun extStart(db: AppDatabase, settingsRepo: SettingsRepository, im: ExtensionInstanceManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.start",
            title = "启动扩展后台实例",
            description = "将自身或已授权扩展启动为后台常驻实例（需该扩展已开启「允许后台运行」），启动后可通过 ext.status / ext.logs / ext.request 查看与调用",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身"),
                    "args" to stringParam("可选的额外启动参数")
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = false)
        DeviceToolResult.success(im.start(alias, args.optString("args").orEmpty()))
    }

    private fun extStop(db: AppDatabase, settingsRepo: SettingsRepository, im: ExtensionInstanceManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.stop",
            title = "强制停止扩展实例",
            description = "强制停止自身或已授权扩展的后台实例，并递归终止其整个子进程树",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf("alias" to stringParam("扩展别名，默认为当前 AI 自身"))
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = false)
        DeviceToolResult.success(im.stop(alias, "已被 AI 强制停止"))
    }

    private fun extStatus(db: AppDatabase, settingsRepo: SettingsRepository, im: ExtensionInstanceManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.status",
            title = "查询扩展实例状态",
            description = "查询自身或已授权扩展的后台实例运行状态、PID、监听端口、本机/局域网访问地址；alias 留空则列出全部可见实例",
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf("alias" to stringParam("扩展别名；留空表示全部可见扩展"))
            )
        )
    ) { args, ctx ->
        val rawAlias = args.optString("alias").orEmpty()
        val exts = db.extensionDao().observeAll().first()
            .filter { isSelf(ctx.settings, it.alias) || it.aiExposed }
        val targets = if (rawAlias.isBlank()) exts else {
            val safe = ExtensionSandbox.sanitizeAlias(rawAlias)
            listOf(requireExt(db, ctx.settings, safe, write = false))
        }
        val arr = buildJsonArray {
            targets.forEach { ext ->
                val st = im.get(ext.alias)
                add(buildJsonObject {
                    put("alias", ext.alias)
                    put("running", st.isActive)
                    put("status", st.statusLabel)
                    put("pid", st.pid)
                    put("port", st.port)
                    put("internalPort", st.internalPort)
                    put("natExternalPort", st.natExternalPort)
                    put("localUrl", st.localUrl)
                    put("lanUrl", st.lanUrl)
                    put("networkMode", ext.networkMode)
                    put("backgroundAllowed", ext.backgroundAllowed)
                    put("message", st.message)
                })
            }
        }
        DeviceToolResult.success(if (targets.isEmpty()) "暂无可见扩展实例" else "共 ${targets.size} 个扩展实例状态", arr)
    }

    private fun extLogs(db: AppDatabase, settingsRepo: SettingsRepository, im: ExtensionInstanceManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.logs",
            title = "读取扩展运行日志",
            description = "读取自身或已授权扩展后台实例的最近运行日志（已过滤密钥），用于诊断服务启动或运行故障",
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身"),
                    "lines" to intParam("返回最近多少行日志（默认 60，最多 200）", default = 60, minimum = 1, maximum = 200)
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = false)
        DeviceToolResult.success(im.logs(alias, args.optInt("lines", 60).coerceIn(1, 200)))
    }

    private fun extRequest(db: AppDatabase, settingsRepo: SettingsRepository, im: ExtensionInstanceManager) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.request",
            title = "调用扩展实例 HTTP 接口",
            description = "向正在运行的自身或已授权扩展实例的本机回环地址 (127.0.0.1:<port>) 发起 HTTP 请求，调用其服务能力",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam("扩展别名，默认为当前 AI 自身"),
                    "method" to stringParam("HTTP 方法：GET / POST / PUT / DELETE 等（默认 GET）"),
                    "path" to stringParam("接口路径，如 / 或 /api/status（默认 /）"),
                    "body" to stringParam("请求体（POST/PUT 时使用，默认 JSON）"),
                    "contentType" to stringParam("请求体 Content-Type，默认 application/json")
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(db, ctx.settings, alias, write = false)
        val text = im.request(
            alias = alias,
            method = args.optString("method") ?: "GET",
            path = args.optString("path") ?: "/",
            body = (args["body"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty(),
            contentType = args.optString("contentType") ?: "application/json"
        )
        if (text.startsWith("HTTP ")) DeviceToolResult.success(text)
        else DeviceToolResult.error("REQUEST_FAILED", text)
    }

    private fun skillsList(db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "skills.list",
            title = "列出技能",
            description = "列出已安装的技能（名称与适用场景描述）",
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(mapOf("includeDisabled" to booleanParam("是否包含已停用的技能", false)))
        )
    ) { args, _ ->
        val includeDisabled = args.optBoolean("includeDisabled", false)
        val skills = db.skillDao().observeAll().first().filter { includeDisabled || it.enabled }
        val arr = buildJsonArray {
            skills.forEach { s ->
                add(buildJsonObject {
                    put("name", s.name)
                    put("description", s.description)
                    put("enabled", s.enabled)
                })
            }
        }
        DeviceToolResult.success("共 ${skills.size} 个技能", arr)
    }

    private fun skillsRead(context: Context, db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "skills.read",
            title = "加载技能",
            description = "当用户任务匹配某技能描述时，加载该技能的完整 SKILL.md 指令或附属资源文件",
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "name" to stringParam("技能名称"),
                    "resource" to stringParam("可选：技能目录内的附属资源文件相对路径")
                ),
                required = listOf("name")
            )
        )
    ) { args, _ ->
        val name = SkillManager.sanitizeName(args.optString("name") ?: "")
        val skill = db.skillDao().get(name) ?: return@DeviceTool DeviceToolResult.error("NOT_FOUND", "技能不存在: $name")
        if (!skill.enabled) return@DeviceTool DeviceToolResult.error("DISABLED", "技能 $name 已停用")
        val resource = args.optString("resource")
        val text = SkillManager.readContent(context, name, resource)
        val resources = SkillManager.listResources(context, name).filter { it != "SKILL.md" }
        val footer = if (resource == null && resources.isNotEmpty()) "\n\n附属资源: ${resources.joinToString(", ")}" else ""
        DeviceToolResult.success(text + footer)
    }

    private fun skillsSave(context: Context, db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "skills.save",
            title = "保存技能",
            description = "新建或更新一个技能（写入 SKILL.md 并启用），用于将可复用的工作流程沉淀为技能",
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "name" to stringParam("技能标识（小写字母/数字/连字符）"),
                    "description" to stringParam("技能适用场景与触发条件简述"),
                    "content" to stringParam("SKILL.md 正文指令（Markdown）"),
                    "enabled" to booleanParam("是否启用", true)
                ),
                required = listOf("name", "description", "content")
            )
        )
    ) { args, _ ->
        val name = args.optString("name") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少 name")
        val desc = args.optString("description") ?: ""
        val body = (args["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少 content")
        val saved = SkillManager.save(context, db, name, desc, body, args.optBoolean("enabled", true))
        DeviceToolResult.success("已保存并${if (saved.enabled) "启用" else "停用"}技能 ${saved.name} ✓")
    }
}
