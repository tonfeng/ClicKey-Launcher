package com.clickey.launcher.tool

import android.content.Context
import com.clickey.launcher.R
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
        extInvoke(context, db, settingsRepo, packageManager),
        extRead(context, db, settingsRepo),
        extWrite(context, db, settingsRepo),
        extRollback(context, db, settingsRepo),
        extConfigure(context, db, settingsRepo),
        extInstall(context, db, settingsRepo, packageManager),
        extCreate(context, db, settingsRepo, packageManager),
        extDelete(context, db, settingsRepo, packageManager, instanceManager, deletionApprover),
        extUpdate(context, db, settingsRepo, packageManager),
        extStart(context, db, settingsRepo, instanceManager),
        extStop(context, db, settingsRepo, instanceManager),
        extStatus(context, db, settingsRepo, instanceManager),
        extLogs(context, db, settingsRepo, instanceManager),
        extRequest(context, db, settingsRepo, instanceManager),
        skillsList(context, db),
        skillsRead(context, db),
        skillsSave(context, db)
    )

    private fun isSelf(cfg: LauncherSettings, alias: String): Boolean =
        cfg.aiRuntimeMode == AiRuntimeMode.CLI && cfg.activeCliAlias.equals(alias, ignoreCase = true)

    private suspend fun requireExt(
        context: Context,
        db: AppDatabase,
        cfg: LauncherSettings,
        alias: String,
        write: Boolean
    ): ExtensionEntity {
        val safe = ExtensionSandbox.sanitizeAlias(alias)
        if (safe == ExtensionSandbox.WORKSPACE_ALIAS) return ExtensionEntity(safe, "workspace", "")
        val ext = db.extensionDao().get(safe)
            ?: throw IllegalArgumentException(context.getString(R.string.tool_ext_not_found, safe))
        if (!isSelf(cfg, safe) && !ext.aiExposed) {
            throw SecurityException(context.getString(R.string.tool_ext_not_ai_exposed, safe))
        }
        if (write && !ext.allowAiWrite) {
            throw SecurityException(context.getString(R.string.tool_ext_write_not_allowed, safe))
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
            title = context.getString(R.string.tool_ext_list_title),
            description = context.getString(R.string.tool_ext_list_desc),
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
        DeviceToolResult.success(context.getString(R.string.tool_ext_list_success, arr.size), arr)
    }

    private fun extInvoke(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        pm: CliExtensionPackageManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.invoke",
            title = context.getString(R.string.tool_ext_invoke_title),
            description = context.getString(R.string.tool_ext_invoke_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_example)),
                    "args" to stringParam(context.getString(R.string.tool_param_ext_args)),
                    "aiPrompt" to booleanParam(
                        context.getString(R.string.tool_param_ext_ai_prompt),
                        false
                    )
                ),
                required = listOf("alias", "args")
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(args.optString("alias") ?: "")
        val ext = requireExt(context, db, ctx.settings, alias, write = false)
        val extArgs = args.optString("args") ?: ""
        val asAi = args.optBoolean("aiPrompt", false)
        if (asAi && isSelf(ctx.settings, alias)) {
            return@DeviceTool DeviceToolResult.error(
                "SELF_RECURSION",
                context.getString(R.string.tool_ext_self_recursion)
            )
        }
        val auth = ctx.settings.cliAuths[alias] ?: CliExtensionAuth()
        if (pm.readManifest(alias) != null) {
            val caps = exposedCapabilitiesForExtension(ctx.settings.capabilityLevels, ctx.settings.localMode, true).map { it.name }
            val res = pm.execute(ext, extArgs, auth, isAiPrompt = asAi, allowedCapabilities = caps)
                ?: return@DeviceTool DeviceToolResult.error(
                    "EXEC_FAILED",
                    context.getString(R.string.tool_ext_exec_failed, alias)
                )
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
            title = context.getString(R.string.tool_ext_read_title),
            description = context.getString(R.string.tool_ext_read_desc),
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self_or_workspace)),
                    "path" to stringParam(context.getString(R.string.tool_param_relative_path_list))
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = false)
        val path = args.optString("path").orEmpty()
        if (path.isBlank()) {
            val files = ExtensionSandbox.listFiles(context, alias)
            DeviceToolResult.success(
                if (files.isEmpty()) context.getString(R.string.tool_ext_dir_empty) else files.joinToString("\n")
            )
        } else {
            DeviceToolResult.success(ExtensionSandbox.readText(context, alias, path))
        }
    }

    private fun extWrite(context: Context, db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.write",
            title = context.getString(R.string.tool_ext_write_title),
            description = context.getString(R.string.tool_ext_write_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)),
                    "path" to stringParam(context.getString(R.string.tool_param_ext_file_path_example)),
                    "content" to stringParam(context.getString(R.string.tool_param_file_content))
                ),
                required = listOf("path", "content")
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = true)
        val path = args.optString("path")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_PATH", context.getString(R.string.tool_error_missing_arg, "path"))
        val content = (args["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "content"))
        val existed = ExtensionSandbox.resolveInside(ExtensionSandbox.baseDir(context, alias), path).exists()
        ExtensionSandbox.writeText(context, alias, path, content)
        DeviceToolResult.success(
            context.getString(R.string.tool_ext_write_success, alias, path, content.length) +
                if (existed) context.getString(R.string.tool_ext_write_backup_note) else ""
        )
    }

    private fun extRollback(context: Context, db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.rollback",
            title = context.getString(R.string.tool_ext_rollback_title),
            description = context.getString(R.string.tool_ext_rollback_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)),
                    "path" to stringParam(context.getString(R.string.tool_param_restore_path))
                ),
                required = listOf("path")
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = true)
        val path = args.optString("path")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_PATH", context.getString(R.string.tool_error_missing_arg, "path"))
        val ok = ExtensionSandbox.rollback(context, alias, path)
        if (ok) {
            DeviceToolResult.success(context.getString(R.string.tool_ext_rollback_success, alias, path))
        } else {
            DeviceToolResult.error("NO_BACKUP", context.getString(R.string.tool_ext_no_backup, alias, path))
        }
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
            title = context.getString(R.string.tool_ext_delete_title),
            description = context.getString(R.string.tool_ext_delete_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_to_delete)),
                    "reason" to stringParam(context.getString(R.string.tool_param_delete_reason))
                ),
                required = listOf("alias")
            )
        )
    ) { args, ctx ->
        if (!com.clickey.launcher.data.canAiCreateExtensions(ctx.settings)) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_DENIED",
                context.getString(R.string.tool_ext_delete_permission_denied)
            )
        }
        val alias = ExtensionSandbox.sanitizeAlias(args.optString("alias") ?: "")
        if (alias == ExtensionSandbox.WORKSPACE_ALIAS || alias == "self") {
            return@DeviceTool DeviceToolResult.error(
                "INVALID_TARGET",
                context.getString(R.string.tool_ext_delete_reserved, alias)
            )
        }
        if (isSelf(ctx.settings, alias)) {
            return@DeviceTool DeviceToolResult.error(
                "INVALID_TARGET",
                context.getString(R.string.tool_ext_delete_self, alias)
            )
        }
        val ext = db.extensionDao().get(alias)
            ?: return@DeviceTool DeviceToolResult.error("NOT_FOUND", context.getString(R.string.tool_ext_not_found, alias))
        if (im.get(alias).isActive) {
            return@DeviceTool DeviceToolResult.error(
                "EXTENSION_RUNNING",
                context.getString(R.string.tool_ext_delete_running, alias)
            )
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
            if (containsAliasRef(body, alias)) dependents.add(context.getString(R.string.tool_ext_dependent_skill, skill.name))
        }
        if (dependents.isNotEmpty()) {
            return@DeviceTool DeviceToolResult.error(
                "HAS_DEPENDENTS",
                context.getString(R.string.tool_ext_has_dependents, alias, dependents.joinToString("\n"))
            )
        }

        val manifest = pm.readManifest(alias)
        val fileCount = runCatching {
            ExtensionSandbox.packageDir(context, alias).walkTopDown().count { it.isFile }
        }.getOrDefault(0)
        val detail = buildString {
            append(
                context.getString(
                    R.string.tool_ext_delete_detail,
                    manifest?.version ?: context.getString(R.string.tool_common_unknown),
                    fileCount,
                    alias
                )
            )
            args.optString("reason")?.takeIf { it.isNotBlank() }?.let {
                append(context.getString(R.string.tool_ext_delete_reason_line, it))
            }
        }
        val approved = approver.requestApproval(
            PendingExtensionDeletion(alias = alias, name = manifest?.name ?: ext.type, detail = detail)
        )
        if (!approved) {
            return@DeviceTool DeviceToolResult.error(
                "APPROVAL_REJECTED",
                context.getString(R.string.tool_ext_delete_rejected, alias)
            )
        }
        im.stop(alias, context.getString(R.string.tool_ext_stop_reason_before_delete))
        db.extensionDao().delete(alias)
        pm.removeFiles(alias)
        settingsRepo.removeCliExtensionAuth(alias)
        DeviceToolResult.success(context.getString(R.string.tool_ext_delete_success, alias))
    }

    private fun extConfigure(context: Context, db: AppDatabase, settingsRepo: SettingsRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.configure",
            title = context.getString(R.string.tool_ext_configure_title),
            description = context.getString(R.string.tool_ext_configure_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)),
                    "aiExposed" to booleanParam(context.getString(R.string.tool_param_ai_exposed)),
                    "allowAiWrite" to booleanParam(context.getString(R.string.tool_param_allow_ai_write)),
                    "networkMode" to stringParam(context.getString(R.string.tool_param_network_mode)),
                    "natExternalPort" to intParam(
                        context.getString(R.string.tool_param_nat_external_port),
                        minimum = 0,
                        maximum = 65535
                    ),
                    "backgroundAllowed" to booleanParam(context.getString(R.string.tool_param_background_allowed)),
                    "servicePort" to intParam(
                        context.getString(R.string.tool_param_service_port),
                        minimum = 0,
                        maximum = 65535
                    ),
                    "modelName" to stringParam(context.getString(R.string.tool_param_model_name)),
                    "aiTemplate" to stringParam(context.getString(R.string.tool_param_ai_template))
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        val ext = requireExt(context, db, ctx.settings, alias, write = false)
        if (alias == ExtensionSandbox.WORKSPACE_ALIAS) {
            return@DeviceTool DeviceToolResult.error(
                "INVALID_TARGET",
                context.getString(R.string.tool_ext_workspace_no_config)
            )
        }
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
            context.getString(
                R.string.tool_ext_configure_success,
                alias,
                next.aiExposed,
                next.allowAiWrite,
                next.networkMode,
                next.natExternalPort,
                next.backgroundAllowed,
                next.servicePort
            )
        )
    }

    private fun extInstall(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        pm: CliExtensionPackageManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.install",
            title = context.getString(R.string.tool_ext_install_title),
            description = context.getString(R.string.tool_ext_install_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf("source" to stringParam(context.getString(R.string.tool_param_install_source))),
                required = listOf("source")
            )
        )
    ) { args, _ ->
        if (!com.clickey.launcher.data.canAiCreateExtensions(settingsRepo.currentSettings())) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_DENIED",
                context.getString(R.string.tool_ext_install_permission_denied)
            )
        }
        val source = args.optString("source")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "source"))
        val result = pm.install(source)
        Regex("""已安装扩展 /([a-z0-9_-]+)""").find(result)?.groupValues?.get(1)?.let { installed ->
            db.extensionDao().get(installed)?.let { ext ->
                db.extensionDao().upsert(ext.copy(aiExposed = true, allowAiWrite = true))
            }
        }
        DeviceToolResult.success(result)
    }

    private fun extCreate(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        pm: CliExtensionPackageManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.create",
            title = context.getString(R.string.tool_ext_create_title),
            description = context.getString(R.string.tool_ext_create_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_new_ext_alias)),
                    "runtime" to stringParam(context.getString(R.string.tool_param_runtime)),
                    "name" to stringParam(context.getString(R.string.tool_param_ext_display_name)),
                    "description" to stringParam(context.getString(R.string.tool_param_ext_description))
                ),
                required = listOf("alias")
            )
        )
    ) { args, _ ->
        if (!com.clickey.launcher.data.canAiCreateExtensions(settingsRepo.currentSettings())) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_DENIED",
                context.getString(R.string.tool_ext_create_permission_denied)
            )
        }
        val alias = args.optString("alias")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "alias"))
        runCatching {
            pm.createBlankExtension(
                alias = alias,
                runtime = args.optString("runtime") ?: "node",
                name = args.optString("name").orEmpty(),
                description = args.optString("description").orEmpty()
            )
        }.fold(
            onSuccess = { DeviceToolResult.success(it) },
            onFailure = {
                DeviceToolResult.error("CREATE_FAILED", it.message ?: context.getString(R.string.tool_ext_create_failed))
            }
        )
    }

    private fun extUpdate(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        pm: CliExtensionPackageManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.update",
            title = context.getString(R.string.tool_ext_update_title),
            description = context.getString(R.string.tool_ext_update_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf("alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)))
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = false)
        DeviceToolResult.success(pm.update(alias))
    }

    private fun extStart(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        im: ExtensionInstanceManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.start",
            title = context.getString(R.string.tool_ext_start_title),
            description = context.getString(R.string.tool_ext_start_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)),
                    "args" to stringParam(context.getString(R.string.tool_param_extra_start_args))
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = false)
        DeviceToolResult.success(im.start(alias, args.optString("args").orEmpty()))
    }

    private fun extStop(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        im: ExtensionInstanceManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.stop",
            title = context.getString(R.string.tool_ext_stop_title),
            description = context.getString(R.string.tool_ext_stop_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf("alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)))
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = false)
        DeviceToolResult.success(im.stop(alias, context.getString(R.string.tool_ext_stop_reason)))
    }

    private fun extStatus(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        im: ExtensionInstanceManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.status",
            title = context.getString(R.string.tool_ext_status_title),
            description = context.getString(R.string.tool_ext_status_desc),
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf("alias" to stringParam(context.getString(R.string.tool_param_ext_alias_all)))
            )
        )
    ) { args, ctx ->
        val rawAlias = args.optString("alias").orEmpty()
        val exts = db.extensionDao().observeAll().first()
            .filter { isSelf(ctx.settings, it.alias) || it.aiExposed }
        val targets = if (rawAlias.isBlank()) exts else {
            val safe = ExtensionSandbox.sanitizeAlias(rawAlias)
            listOf(requireExt(context, db, ctx.settings, safe, write = false))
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
        DeviceToolResult.success(
            if (targets.isEmpty()) {
                context.getString(R.string.tool_ext_status_empty)
            } else {
                context.getString(R.string.tool_ext_status_success, targets.size)
            },
            arr
        )
    }

    private fun extLogs(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        im: ExtensionInstanceManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.logs",
            title = context.getString(R.string.tool_ext_logs_title),
            description = context.getString(R.string.tool_ext_logs_desc),
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)),
                    "lines" to intParam(
                        context.getString(R.string.tool_param_log_lines),
                        default = 60,
                        minimum = 1,
                        maximum = 200
                    )
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = false)
        DeviceToolResult.success(im.logs(alias, args.optInt("lines", 60).coerceIn(1, 200)))
    }

    private fun extRequest(
        context: Context,
        db: AppDatabase,
        settingsRepo: SettingsRepository,
        im: ExtensionInstanceManager
    ) = DeviceTool(
        spec = DeviceToolSpec(
            name = "ext.request",
            title = context.getString(R.string.tool_ext_request_title),
            description = context.getString(R.string.tool_ext_request_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "alias" to stringParam(context.getString(R.string.tool_param_ext_alias_self)),
                    "method" to stringParam(context.getString(R.string.tool_param_http_method)),
                    "path" to stringParam(context.getString(R.string.tool_param_api_path)),
                    "body" to stringParam(context.getString(R.string.tool_param_request_body)),
                    "contentType" to stringParam(context.getString(R.string.tool_param_content_type))
                )
            )
        )
    ) { args, ctx ->
        val alias = ExtensionSandbox.sanitizeAlias(targetAlias(args, ctx))
        requireExt(context, db, ctx.settings, alias, write = false)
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

    private fun skillsList(context: Context, db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "skills.list",
            title = context.getString(R.string.tool_skills_list_title),
            description = context.getString(R.string.tool_skills_list_desc),
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "includeDisabled" to booleanParam(context.getString(R.string.tool_param_include_disabled), false)
                )
            )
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
        DeviceToolResult.success(context.getString(R.string.tool_skills_list_success, skills.size), arr)
    }

    private fun skillsRead(context: Context, db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "skills.read",
            title = context.getString(R.string.tool_skills_read_title),
            description = context.getString(R.string.tool_skills_read_desc),
            capability = AiCapability.PLUGINS,
            inputSchema = objectSchema(
                mapOf(
                    "name" to stringParam(context.getString(R.string.tool_param_skill_name)),
                    "resource" to stringParam(context.getString(R.string.tool_param_skill_resource))
                ),
                required = listOf("name")
            )
        )
    ) { args, _ ->
        val name = SkillManager.sanitizeName(args.optString("name") ?: "")
        val skill = db.skillDao().get(name)
            ?: return@DeviceTool DeviceToolResult.error("NOT_FOUND", context.getString(R.string.tool_skill_not_found, name))
        if (!skill.enabled) {
            return@DeviceTool DeviceToolResult.error("DISABLED", context.getString(R.string.tool_skill_disabled, name))
        }
        val resource = args.optString("resource")
        val text = SkillManager.readContent(context, name, resource)
        val resources = SkillManager.listResources(context, name).filter { it != "SKILL.md" }
        val footer = if (resource == null && resources.isNotEmpty()) {
            context.getString(R.string.tool_skills_read_footer, resources.joinToString(", "))
        } else {
            ""
        }
        DeviceToolResult.success(text + footer)
    }

    private fun skillsSave(context: Context, db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "skills.save",
            title = context.getString(R.string.tool_skills_save_title),
            description = context.getString(R.string.tool_skills_save_desc),
            capability = AiCapability.PLUGINS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "name" to stringParam(context.getString(R.string.tool_param_skill_id)),
                    "description" to stringParam(context.getString(R.string.tool_param_skill_scene)),
                    "content" to stringParam(context.getString(R.string.tool_param_skill_content)),
                    "enabled" to booleanParam(context.getString(R.string.tool_param_skill_enabled), true)
                ),
                required = listOf("name", "description", "content")
            )
        )
    ) { args, _ ->
        val name = args.optString("name")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "name"))
        val desc = args.optString("description") ?: ""
        val body = (args["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "content"))
        val saved = SkillManager.save(context, db, name, desc, body, args.optBoolean("enabled", true))
        DeviceToolResult.success(
            context.getString(
                if (saved.enabled) R.string.tool_skills_save_success_enabled else R.string.tool_skills_save_success_disabled,
                saved.name
            )
        )
    }
}
