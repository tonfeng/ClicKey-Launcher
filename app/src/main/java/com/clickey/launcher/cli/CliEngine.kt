package com.clickey.launcher.cli

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.clickey.launcher.R
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiRuntimeMode
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.AppRepository
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.NoteEntity
import com.clickey.launcher.data.SettingsRepository
import com.clickey.launcher.data.SystemDataSource
import com.clickey.launcher.data.TodoEntity
import com.clickey.launcher.data.WeatherRepository
import com.clickey.launcher.data.canUseCapabilityLocally
import com.clickey.launcher.openclaw.OpenClawClient
import com.clickey.launcher.service.NotificationMonitorService
import com.clickey.launcher.service.NotificationState
import com.clickey.launcher.service.TimerService
import com.clickey.launcher.tool.optString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class CliEngine(
    private val context: Context,
    private val db: AppDatabase,
    private val settingsRepo: SettingsRepository,
    private val appRepo: AppRepository,
    private val system: SystemDataSource,
    private val oc: OpenClawClient,
    private val weather: WeatherRepository,
    private val toolRegistry: com.clickey.launcher.tool.DeviceToolRegistry? = null,
    private val settingsProvider: () -> LauncherSettings,
    packageManagerOverride: CliExtensionPackageManager? = null,
    instanceManagerOverride: ExtensionInstanceManager? = null
) {
    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    internal val packageManager = packageManagerOverride ?: CliExtensionPackageManager(context, db, settingsRepo)
    internal val instanceManager = instanceManagerOverride ?: ExtensionInstanceManager(context, db, settingsRepo, packageManager)
    val aiSession = AiSessionMemory()

    @Volatile
    private var lastKnownModel: String = ""

    @Volatile
    var outputListener: ((String) -> Unit)? = null

    @Volatile
    var onContextInvalidated: (() -> Unit)? = null
    var cliReminderProvider: () -> String = { "" }
    var onCliReminderConsumed: () -> Unit = {}
    var onCliReminderCleared: () -> Unit = {}

    suspend fun willInvokeAi(rawInput: String): Boolean {
        val cfg = settingsProvider()
        if (cfg.localMode) return false
        val normalized = CliParser.expandSymbol(rawInput)
        val parsed = CliParser.parse(normalized) ?: return false
        if (parsed.name.isEmpty()) return false
        val body = if (parsed.isSlash) normalized.trim().drop(1).trim() else normalized.trim()
        val cmd = parsed.name
        val args = parsed.args
        if (parsed.isSlash) {
            if (cmd in setOf("ai", "ask")) {
                return args.isNotBlank() && args.trim() !in setOf("reset", "clear", "new")
            }
            if (cmd in BUILTIN_COMMANDS) return false
            val ext = db.extensionDao().get(cmd) ?: return false
            return (ext.type == "cli" || ext.type == "oc") && args.isNotBlank()
        }
        if (body.all { it.isDigit() }) return false
        return searchApps(body).isEmpty()
    }

    fun willRunOpenClawChat(
        rawInput: String,
        hasSharedFile: Boolean = false,
        extensionType: (String) -> String? = { null }
    ): Boolean {
        val cfg = settingsProvider()
        if (cfg.localMode || cfg.aiRuntimeMode != AiRuntimeMode.OPENCLAW) return false
        if (hasSharedFile) return true
        val normalized = CliParser.expandSymbol(rawInput)
        val parsed = CliParser.parse(normalized) ?: return false
        if (parsed.name.isEmpty()) return false
        val isSlash = parsed.isSlash
        val body = if (isSlash) normalized.trim().drop(1).trim() else normalized.trim()
        val cmd = parsed.name
        val args = parsed.args
        val ocSubcommands = setOf("open", "chat", "summary", "sum", "usage", "cost", "sessions", "ls", "use")
        if (cmd == "oc" || cmd == "openclaw") {
            if (args.isBlank()) return false
            val head = args.split(Regex("\\s+"), limit = 2)[0].lowercase()
            return head !in ocSubcommands
        }
        if (cmd == "ai" || cmd == "ask") {
            return args.isNotBlank() && args.trim().lowercase() !in setOf("reset", "clear", "new")
        }
        if (cmd in BUILTIN_COMMANDS) return false
        val extType = extensionType(cmd)
        if (extType != null) return extType == "oc"
        if (isSlash) return false
        if (body.all { it.isDigit() }) return false
        if (searchApps(body).isNotEmpty()) return false
        val head = body.split(Regex("\\s+"), limit = 2)[0].lowercase()
        return head !in ocSubcommands
    }

    fun cancelActive() {
        packageManager.cancelActiveProcess()
    }

    private fun emit(line: String, sink: CliOutputSink? = null) {
        if (line.isNotBlank()) (sink?.onLine ?: outputListener)?.invoke(line)
    }

    private suspend fun handleActiveAi(args: String, sink: CliOutputSink? = null): List<CliEffect> {
        val cfg = settingsProvider()
        if (cfg.localMode) return out(context.getString(R.string.cli_local_mode_ai_disabled))
        if (args.trim() in listOf("reset", "clear", "new")) {
            aiSession.clear()
            onContextInvalidated?.invoke()
            onCliReminderCleared()
            if (!cfg.localMode && cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW && cfg.openClawUrl.isNotBlank()) {
                return resetOcSessionOnServer(cfg)
            }
            return out(context.getString(R.string.cli_ai_context_cleared))
        }
        return when (cfg.aiRuntimeMode) {
            AiRuntimeMode.OPENCLAW -> handleOpenClaw(args, null, sink)
            AiRuntimeMode.CLI -> {
                val exts = CliExtensionRuntime.aiCapableExtensions(db.extensionDao().observeAll().first())
                val target = exts.firstOrNull { it.alias == cfg.activeCliAlias } ?: exts.firstOrNull()
                    ?: return out(context.getString(R.string.cli_no_ai_cli_extension))
                if (target.alias != cfg.activeCliAlias) settingsRepo.setActiveCliAlias(target.alias)
                if (args.isBlank()) {
                    val ctx = aiSession.contextTokens()
                    return out(
                        context.getString(
                            R.string.cli_ai_source_cli,
                            target.alias,
                            cfg.cliAuths[target.alias]?.statusLabel ?: context.getString(R.string.cli_common_not_required)
                        ),
                        context.getString(
                            R.string.cli_ai_context_status,
                            aiSession.turnCount(),
                            AiSessionMemory.formatTokenCount(ctx)
                        ),
                        context.getString(R.string.cli_usage_ai)
                    )
                }
                val auth = cfg.cliAuths[target.alias] ?: CliExtensionAuth()
                val windowTokens = resolveContextWindow(cfg, target, auth)
                val systemPrompt = buildToolSystemPrompt(cfg)
                val overheadTokens = AiSessionMemory.estimateTokens(args) + AiSessionMemory.estimateTokens(systemPrompt) + 512L
                val autoCompactNote = if (aiSession.needsCompaction(windowTokens, overheadTokens)) {
                    compactCliSession(target, auth, includeAll = false, windowTokens = windowTokens)
                } else null
                val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                    cfg.capabilityLevels, cfg.localMode, isAiInvocation = true
                ).map { it.name }
                val packaged = runCliWithTools(target, args, auth, allowedCaps, systemPrompt, windowTokens)
                if (packaged != null) {
                    val ok = packaged.result?.exitCode == 0
                    CliOutputParser.extractModelName(packaged.rawText)?.let { lastKnownModel = it }
                    if (ok) aiSession.append(args, packaged.text, packaged.usage)
                    val ctxTokens = if (ok) {
                        packaged.usage?.inputTokens?.takeIf { it > 0L } ?: aiSession.contextTokens()
                    } else 0L
                    val effects = out(packaged.text, packaged.result, packaged.rawText, packaged.isAiReply, packaged.thinking, ctxTokens)
                    if (autoCompactNote != null) {
                        val first = effects.first() as CliEffect.Output
                        listOf(first.copy(lines = listOf(autoCompactNote) + first.lines)) + effects.drop(1)
                    } else effects
                } else out(CliExtensionRuntime.execute(target, args, auth, aiAllowed = true))
            }
        }
    }

    suspend fun execute(rawInput: String, sink: CliOutputSink? = null): List<CliEffect> {
        val normalized = CliParser.expandSymbol(rawInput)
        val parsed = CliParser.parse(normalized) ?: return emptyList()
        if (parsed.name.isEmpty()) return listOf(CliEffect.Navigate(Screen.HOME))

        val isSlash = parsed.isSlash
        val body = if (isSlash) normalized.trim().drop(1).trim() else normalized.trim()
        val cmd = parsed.name
        val args = parsed.args

        val builtin = dispatchBuiltin(cmd, args, sink)
        if (builtin != null) return builtin

        val ext = db.extensionDao().get(cmd)
        if (ext != null) {
            val cfg = settingsProvider()
            if (cfg.localMode && (ext.type == "oc" || ext.type == "cli")) {
                return out(context.getString(R.string.cli_local_mode_ext_hidden))
            }
            if (!cfg.localMode && ext.type == "oc" && cfg.aiRuntimeMode != AiRuntimeMode.OPENCLAW) {
                return out(context.getString(R.string.cli_cli_source_oc_disabled))
            }
            return runExtension(ext, args, sink)
        }

        if (!isSlash) {
            val appMatches = searchApps(body)
            if (appMatches.size == 1 || appMatches.firstOrNull()?.label.equals(body, ignoreCase = true)) {
                return listOf(CliEffect.LaunchApp(appMatches.first().packageName))
            }
            if (appMatches.isNotEmpty()) {
                return listOf(CliEffect.Output(listOf(context.getString(R.string.cli_matches_header)) + appMatches.take(8).map { "  ${it.label} (${it.packageName})" }))
            }
            if (body.all { it.isDigit() }) {
                return listOf(CliEffect.Output(listOf(context.getString(R.string.cli_dial_hint, body))))
            }
            return handleActiveAi(body, sink)
        }

        return listOf(CliEffect.Output(listOf(context.getString(R.string.cli_unknown_command, cmd))))
    }

    private fun searchApps(query: String) =
        com.clickey.launcher.data.rankApps(appRepo.loadApps(), query, lastUsedAt = { appRepo.lastLaunchTime(it) })

    private suspend fun dispatchBuiltin(cmd: String, args: String, sink: CliOutputSink? = null): List<CliEffect>? {
        return when (cmd) {
            "help", "h", "?" -> {
                val local = settingsProvider().localMode
                val lines = buildList {
                    add(context.getString(R.string.cli_help_header))
                    add(context.getString(R.string.cli_help_symbols))
                    add(context.getString(R.string.cli_help_direct_input))
                    add(context.getString(R.string.cli_help_msg))
                    add(context.getString(R.string.cli_help_dail))
                    add(context.getString(R.string.cli_help_note))
                    add(context.getString(R.string.cli_help_cal))
                    add(context.getString(R.string.cli_help_timer))
                    add(context.getString(R.string.cli_help_todo))
                    add(context.getString(R.string.cli_help_cal_quick))
                    add(context.getString(R.string.cli_help_weather))
                    add(context.getString(R.string.cli_help_notify))
                    if (!local) {
                        add(context.getString(R.string.cli_help_ai))
                        add(context.getString(R.string.cli_help_compact))
                        if (settingsProvider().aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
                            add(context.getString(R.string.cli_help_oc))
                            add(context.getString(R.string.cli_help_oc_use))
                        }
                    }
                    add(context.getString(R.string.cli_help_ext_install))
                    add(context.getString(R.string.cli_help_ext_add))
                    add(context.getString(R.string.cli_help_ext_image))
                    add(context.getString(R.string.cli_help_ext_audio))
                    add(context.getString(R.string.cli_help_ext_probe))
                    if (!local) add(context.getString(R.string.cli_help_set_oc))
                    if (!local && settingsProvider().aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
                        add(context.getString(R.string.cli_help_reset_oc))
                    }
                    add(context.getString(R.string.cli_help_home))
                }
                out(*lines.toTypedArray())
            }
            "clear", "cls" -> {
                aiSession.clear()
                onContextInvalidated?.invoke()
                onCliReminderCleared()
                val cfg = settingsProvider()
                if (!cfg.localMode && cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW && cfg.openClawUrl.isNotBlank()) {
                    val key = ocEffectiveSession(cfg)
                    runCatching {
                        if (ocEnsureConnected(cfg)) oc.resetSession(key, "reset")
                    }
                }
                listOf(CliEffect.Clear)
            }
            "reset" -> {
                aiSession.clear()
                onContextInvalidated?.invoke()
                onCliReminderCleared()
                val cfg = settingsProvider()
                if (!cfg.localMode && cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW && cfg.openClawUrl.isNotBlank()) {
                    resetOcSessionOnServer(cfg)
                } else out(context.getString(R.string.cli_ai_context_cleared))
            }
            "compact" -> {
                val cfg = settingsProvider()
                if (!cfg.localMode && cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
                    handleOcCompact(cfg)
                } else handleCompact()
            }
            "home", "back" -> listOf(CliEffect.Navigate(Screen.HOME))
            "settings", "setting" -> listOf(CliEffect.Navigate(Screen.SETTINGS))
            "open" -> {
                if (args.isBlank()) return out(context.getString(R.string.cli_usage_open))
                val matches = searchApps(args)
                when {
                    matches.isEmpty() -> out(context.getString(R.string.cli_app_not_found, args))
                    matches.size == 1 || matches.first().label.equals(args, ignoreCase = true) -> listOf(CliEffect.LaunchApp(matches.first().packageName))
                    else -> listOf(CliEffect.Output(listOf(context.getString(R.string.cli_matches_multiple)) + matches.take(8).map { "  ${it.label} (${it.packageName})" }))
                }
            }

            "set" -> {
                val sub = args.split(Regex("\\s+"), limit = 3)
                when (sub.firstOrNull()?.lowercase()) {
                    null, "" -> listOf(CliEffect.Navigate(Screen.SETTINGS))
                    "oc" -> {
                        if (settingsProvider().localMode) return out(context.getString(R.string.cli_local_mode_oc_hidden))
                        val url = sub.getOrNull(1).orEmpty()
                        val token = sub.getOrNull(2).orEmpty()
                        if (url.isBlank()) return out(context.getString(R.string.cli_usage_set_oc))
                        val prev = settingsProvider()
                        val sameEndpoint = oc.normalizeUrl(url) == oc.normalizeUrl(prev.openClawUrl)
                        // 仅更换 token 时保留既有 bootstrap/password/TLS 指纹，避免清空后 wss:// 握手失败
                        settingsRepo.setOpenClaw(
                            url,
                            token,
                            prev.openClawBootstrapToken,
                            prev.openClawPassword,
                            if (sameEndpoint) prev.openClawTlsFingerprint else ""
                        )
                        val ok = oc.ensureConnected(
                            url,
                            token,
                            prev.openClawBootstrapToken,
                            prev.openClawPassword,
                            if (sameEndpoint) prev.openClawTlsFingerprint else ""
                        )
                        out(
                            if (ok) context.getString(R.string.cli_oc_connected, oc.normalizeUrl(url))
                            else context.getString(R.string.cli_oc_saved_connect_failed, oc.statusText.value)
                        )
                    }
                    "theme" -> {
                        val next = !settingsProvider().lightTheme
                        settingsRepo.setLightTheme(next)
                        out(context.getString(if (next) R.string.cli_theme_light else R.string.cli_theme_dark))
                    }
                    "context" -> {
                        val raw = sub.getOrNull(1).orEmpty()
                        if (raw.isBlank()) {
                            val cur = settingsProvider().aiContextWindowTokens
                            val auto = AiContextPolicy.inferContextWindowTokens(lastKnownModel.ifBlank { settingsProvider().activeCliAlias })
                            val shown = if (cur > 0) cur.toLong() else auto
                            return out(
                                context.getString(
                                    if (cur > 0) R.string.cli_set_context_current_manual else R.string.cli_set_context_current_auto,
                                    shown
                                ),
                                context.getString(R.string.cli_usage_set_context)
                            )
                        }
                        val n = raw.toIntOrNull()
                        if (n == null || (n != 0 && n < AiContextPolicy.MIN_WINDOW_TOKENS)) {
                            return out(context.getString(R.string.cli_set_context_invalid, AiContextPolicy.MIN_WINDOW_TOKENS))
                        }
                        settingsRepo.setAiContextWindowTokens(n)
                        out(
                            if (n == 0) context.getString(R.string.cli_set_context_auto_restored)
                            else context.getString(R.string.cli_set_context_done, n)
                        )
                    }
                    else -> out(context.getString(R.string.cli_usage_set))
                }
            }

            "msg", "sms" -> {
                when {
                    args.isBlank() -> { system.openSmsApp(); emptyList() }
                    args == "list" || args == "inbox" -> {
                        if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.SMS)) {
                            return out(context.getString(R.string.cli_sms_disabled))
                        }
                        if (!system.hasPermission(Manifest.permission.READ_SMS)) return needPerm(context.getString(R.string.cli_perm_sms_read), Manifest.permission.READ_SMS)
                        val sms = system.recentSms(10)
                        if (sms.isEmpty()) out(context.getString(R.string.cli_no_sms))
                        else out(*sms.map { "${if (it.read) " " else "•"} ${it.address} (${system.formatTime(it.date)})\n  ${it.body.take(80)}" }.toTypedArray())
                    }
                    else -> {
                        val p = args.split(Regex("\\s+"), limit = 2)
                        val number = p[0]
                        val text = p.getOrElse(1) { "" }
                        if (text.isBlank()) return out(context.getString(R.string.cli_usage_msg))
                        if (!system.hasPermission(Manifest.permission.SEND_SMS)) return needPerm(context.getString(R.string.cli_perm_sms_send), Manifest.permission.SEND_SMS)
                        runCatching { system.sendSms(number, text) }.fold(
                            onSuccess = { out(context.getString(R.string.cli_sms_sent, number)) },
                            onFailure = { out(context.getString(R.string.cli_sms_send_failed, it.message.orEmpty())) }
                        )
                    }
                }
            }

            "dail", "dial" -> {
                when {
                    args.isBlank() -> listOf(CliEffect.Navigate(Screen.PHONE))
                    args == "log" -> {
                        if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.CALLS)) {
                            return out(context.getString(R.string.cli_calls_disabled))
                        }
                        if (!system.hasPermission(Manifest.permission.READ_CALL_LOG)) return needPerm(context.getString(R.string.cli_perm_call_log), Manifest.permission.READ_CALL_LOG)
                        val calls = system.recentCalls(15)
                        if (calls.isEmpty()) out(context.getString(R.string.cli_no_call_logs))
                        else out(*calls.map { "${it.name ?: it.number} · ${callType(it.type)} · ${system.formatTime(it.date)}" }.toTypedArray())
                    }
                    else -> {
                        val ok = system.placeCall(args)
                        if (!ok) out(context.getString(R.string.cli_call_failed, args)) else emptyList()
                    }
                }
            }

            "note", "n" -> {
                val sub = args.split(Regex("\\s+"), limit = 2)
                when (sub.firstOrNull()?.lowercase()) {
                    null, "" -> listOf(CliEffect.Navigate(Screen.NOTES))
                    "open", "list", "ls" -> {
                        if (sub.getOrNull(1).isNullOrBlank() && sub[0] == "open") listOf(CliEffect.Navigate(Screen.NOTES))
                        else {
                            val notes = db.noteDao().recent(15)
                            if (notes.isEmpty()) out(context.getString(R.string.cli_no_notes))
                            else out(*notes.map { "#${it.id} ${it.content.take(90)}" }.toTypedArray())
                        }
                    }
                    "add", "new" -> {
                        val content = sub.getOrElse(1) { "" }
                        if (content.isBlank()) out(context.getString(R.string.cli_usage_note_add))
                        else {
                            val id = db.noteDao().insert(NoteEntity(content = content))
                            out(context.getString(R.string.cli_note_saved, id))
                        }
                    }
                    "del", "rm" -> {
                        val id = sub.getOrElse(1) { "" }.toLongOrNull()
                        if (id == null) out(context.getString(R.string.cli_usage_note_del))
                        else out(
                            if (db.noteDao().deleteById(id) > 0) context.getString(R.string.cli_common_deleted_id, id)
                            else context.getString(R.string.cli_common_not_found_id, id)
                        )
                    }
                    else -> {
                        val id = db.noteDao().insert(NoteEntity(content = args))
                        out(context.getString(R.string.cli_note_saved, id))
                    }
                }
            }

            "todo", "td", "t" -> {
                val sub = args.split(Regex("\\s+"), limit = 2)
                when (sub.firstOrNull()?.lowercase()) {
                    null, "" -> listOf(CliEffect.Navigate(Screen.TODOS))
                    "open" -> listOf(CliEffect.Navigate(Screen.TODOS))
                    "list", "ls" -> {
                        val todos = db.todoDao().pending(15)
                        if (todos.isEmpty()) out(context.getString(R.string.cli_no_todos))
                        else out(*todos.map { "[ ] #${it.id} ${it.text}" }.toTypedArray())
                    }
                    "add", "new" -> {
                        val text = sub.getOrElse(1) { "" }
                        if (text.isBlank()) out(context.getString(R.string.cli_usage_todo_add))
                        else {
                            val id = db.todoDao().insert(TodoEntity(text = text))
                            out(context.getString(R.string.cli_todo_added, id))
                        }
                    }
                    "done", "check" -> {
                        val id = sub.getOrElse(1) { "" }.toLongOrNull()
                        if (id == null) out(context.getString(R.string.cli_usage_todo_done))
                        else out(
                            if (db.todoDao().markDone(id) > 0) context.getString(R.string.cli_todo_done, id)
                            else context.getString(R.string.cli_common_not_found_id, id)
                        )
                    }
                    "del", "rm" -> {
                        val id = sub.getOrElse(1) { "" }.toLongOrNull()
                        if (id == null) out(context.getString(R.string.cli_usage_todo_del))
                        else out(
                            if (db.todoDao().deleteById(id) > 0) context.getString(R.string.cli_common_deleted_id, id)
                            else context.getString(R.string.cli_common_not_found_id, id)
                        )
                    }
                    else -> {
                        val id = db.todoDao().insert(TodoEntity(text = args))
                        out(context.getString(R.string.cli_todo_added, id))
                    }
                }
            }

            "timer" -> {
                when (args.lowercase()) {
                    "", "status" -> {
                        val rem = com.clickey.launcher.service.TimerState.remainingSeconds.value
                        val running = com.clickey.launcher.service.TimerState.running.value
                        if (running) out(context.getString(R.string.cli_timer_running, com.clickey.launcher.service.TimerState.format(rem))) else listOf(CliEffect.Navigate(Screen.TIMER))
                    }
                    "stop", "cancel" -> {
                        TimerService.stop(context)
                        out(context.getString(R.string.cli_timer_stopped))
                    }
                    else -> {
                        val parsed = CliParser.parseLeadingDuration(args)
                        if (parsed == null) out(context.getString(R.string.cli_timer_invalid_duration, args))
                        else {
                            val (seconds, label) = parsed
                            if (!system.hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
                                requestPerm(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            TimerService.start(context, seconds, label)
                            val formatted = com.clickey.launcher.service.TimerState.format(seconds)
                            out(
                                if (label.isNotBlank()) context.getString(R.string.cli_timer_started_with_label, formatted, label)
                                else context.getString(R.string.cli_timer_started, formatted)
                            )
                        }
                    }
                }
            }

            "cal", "calendar" -> {
                val sub = args.split(Regex("\\s+"), limit = 2)
                when (sub.firstOrNull()?.lowercase()) {
                    null, "" -> listOf(CliEffect.Navigate(Screen.CALENDAR))
                    "today", "week" -> {
                        if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.CALENDAR)) {
                            return out(context.getString(R.string.cli_calendar_disabled))
                        }
                        if (!system.hasPermission(Manifest.permission.READ_CALENDAR)) return needPerm(context.getString(R.string.cli_perm_calendar_read), Manifest.permission.READ_CALENDAR)
                        val events = system.upcomingEvents(days = if (sub.getOrNull(0) == "week") 7 else 1, limit = 10)
                        if (events.isEmpty()) out(context.getString(R.string.cli_no_events))
                        else out(*events.map { "#${it.id} ${system.formatTime(it.start)}  ${it.title}" }.toTypedArray())
                    }
                    "open" -> listOf(CliEffect.Navigate(Screen.CALENDAR))
                    "del", "delete", "rm" -> {
                        if (!system.hasPermission(Manifest.permission.WRITE_CALENDAR)) return needPerm(context.getString(R.string.cli_perm_calendar_write), Manifest.permission.WRITE_CALENDAR)
                        val id = sub.getOrNull(1)?.trim()?.removePrefix("#")?.toLongOrNull()
                        if (id == null) out(context.getString(R.string.cli_usage_cal_del))
                        else out(
                            if (system.deleteCalendarEvent(id)) context.getString(R.string.cli_event_deleted, id)
                            else context.getString(R.string.cli_event_delete_failed)
                        )
                    }
                    else -> {
                        if (!system.hasPermission(Manifest.permission.WRITE_CALENDAR)) return needPerm(context.getString(R.string.cli_perm_calendar_write), Manifest.permission.WRITE_CALENDAR)
                        val rest = if (sub[0].equals("add", true) || sub[0].equals("new", true)) {
                            args.substringAfter(" ").trim()
                        } else args
                        val ev = com.clickey.launcher.cli.QuickEventParser.parse(rest)
                        if (ev == null) {
                            out(context.getString(R.string.cli_cal_invalid_event))
                        } else {
                            out(if (system.addCalendarEvent(ev.title, ev.start, ev.durationMinutes) != null) {
                                context.getString(R.string.cli_event_added, ev.title, system.formatTime(ev.start))
                            } else context.getString(R.string.cli_event_add_failed))
                        }
                    }
                }
            }

            "fav", "favorites" -> {
                val favs = settingsProvider().favorites
                if (args.isBlank()) {
                    if (favs.isEmpty()) out(context.getString(R.string.cli_no_favorites))
                    else {
                        val apps = appRepo.loadApps().filter { it.packageName in favs }
                        out(context.getString(R.string.cli_favorites_header), *apps.map { "  ${it.label} (${it.packageName})" }.toTypedArray())
                    }
                } else {
                    val query = args.trim()
                    val matches = searchApps(query)
                    when {
                        matches.isEmpty() -> out(context.getString(R.string.cli_app_not_found, query))
                        matches.size > 1 && !matches.first().label.equals(query, ignoreCase = true) ->
                            out(context.getString(R.string.cli_matches_multiple), *matches.take(6).map { "  ${it.label}" }.toTypedArray())
                        else -> {
                            val target = matches.first()
                            settingsRepo.toggleFavorite(target.packageName)
                            out(
                                if (target.packageName !in favs) context.getString(R.string.cli_favorite_added, target.label)
                                else context.getString(R.string.cli_favorite_removed, target.label)
                            )
                        }
                    }
                }
            }

            "weather", "w" -> {
                when {
                    args.isBlank() || args.equals("now", true) || args.equals("status", true) -> {
                        val cfg = settingsProvider()
                        if (cfg.weatherCity.isBlank()) {
                            out(context.getString(R.string.cli_weather_no_city))
                        } else {
                            weather.refresh(cfg).fold(
                                onSuccess = { out("${it.city}: ${it.summary}", context.getString(R.string.cli_weather_updated_at, system.formatTime(it.updatedAt))) },
                                onFailure = { out(context.getString(R.string.cli_weather_failed, it.message.orEmpty())) }
                            )
                        }
                    }
                    args.equals("off", true) || args.equals("clear", true) -> {
                        weather.clear()
                        out(context.getString(R.string.cli_weather_off))
                    }
                    else -> {
                        val city = args.replaceFirst(Regex("^set\\s+", RegexOption.IGNORE_CASE), "").trim()
                        weather.setCity(city).fold(
                            onSuccess = {
                                out(
                                    context.getString(R.string.cli_weather_city_set, it.city),
                                    context.getString(R.string.cli_weather_current, it.summary)
                                )
                            },
                            onFailure = { out(context.getString(R.string.cli_set_failed, it.message.orEmpty())) }
                        )
                    }
                }
            }

            "notify", "notifications", "notif" -> {
                if (!NotificationMonitorService.isEnabled(context)) {
                    NotificationMonitorService.openSettings(context)
                    out(context.getString(R.string.cli_notification_access_required))
                } else if (args == "list" || args == "ls") {
                    if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.NOTIFICATIONS)) {
                        return out(context.getString(R.string.cli_notifications_disabled))
                    }
                    val list = NotificationState.notifications.value
                    if (list.isEmpty()) out(context.getString(R.string.cli_no_notifications))
                    else out(*list.take(10).map {
                        "[${it.appLabel}] ${it.title}${if (it.count > 1) " (${it.count})" else ""}\n  ${it.text.take(80)}"
                    }.toTypedArray())
                } else {
                    listOf(CliEffect.Navigate(Screen.NOTIFICATIONS))
                }
            }

            "oc", "openclaw" -> {
                val cfg = settingsProvider()
                when {
                    cfg.localMode -> out(context.getString(R.string.cli_local_mode_oc_hidden))
                    cfg.aiRuntimeMode != AiRuntimeMode.OPENCLAW ->
                        out(context.getString(R.string.cli_ai_source_cli_use_ai, cfg.activeCliAlias))
                    else -> handleOpenClaw(args, null, sink)
                }
            }

            "ai", "ask" -> handleActiveAi(args, sink)

            "ext" -> {
                val cfg = settingsProvider()
                val local = cfg.localMode
                val sub = args.split(Regex("\\s+"), limit = 3)
                when (sub.firstOrNull()?.lowercase()) {
                    null, "", "list" -> {
                        val exts = db.extensionDao().observeAll().first()
                            .filter { !(local && it.type == "oc") }
                        if (exts.isEmpty()) out(context.getString(R.string.cli_no_extensions))
                        else out(*exts.map {
                            val pkg = packageManager.readManifest(it.alias)
                            val pkgInfo = if (pkg != null) " v${pkg.version}(${pkg.runtime})" else ""
                            val authInfo = if (CliExtensionRuntime.isAiCapable(it)) {
                                context.getString(
                                    R.string.cli_ext_ai_available_suffix,
                                    cfg.cliAuths[it.alias]?.statusLabel ?: context.getString(R.string.cli_common_not_required)
                                )
                            } else ""
                            val activeMark = if (cfg.activeCliAlias == it.alias && !local && cfg.aiRuntimeMode == AiRuntimeMode.CLI) {
                                context.getString(R.string.cli_ext_current_ai_mark)
                            } else ""
                            val inst = instanceManager.get(it.alias)
                            val runInfo = if (inst.isActive) " · ${inst.statusLabel}"
                            else if (it.backgroundAllowed) context.getString(R.string.cli_ext_background_suffix) else ""
                            val netInfo = if (it.networkMode != "loopback") " [${ExtensionNetworkMode.from(it.networkMode).label}]" else ""
                            "/${it.alias} [${it.type}]$pkgInfo$activeMark$netInfo -> ${it.target}$authInfo$runInfo"
                        }.toTypedArray())
                    }
                    "add" -> {
                        if (sub.size < 3) return out(context.getString(R.string.cli_usage_ext_add))
                        val alias = sub[1].lowercase().removePrefix("/")
                        val typeAndTarget = sub[2].trim().split(Regex("\\s+"), limit = 2)
                        val type = typeAndTarget[0].lowercase()
                        val target = typeAndTarget.getOrElse(1) { "" }.trim()
                        if (target.isEmpty()) return out(context.getString(R.string.cli_usage_ext_add))
                        if (local && type == "oc") return out(context.getString(R.string.cli_local_mode_oc_hidden))
                        if (type !in listOf("oc", "http", "cmd", "cli")) return out(context.getString(R.string.cli_ext_invalid_type))
                        db.extensionDao().upsert(ExtensionEntity(alias, type, target))
                        val extra = if (type == "cli") context.getString(R.string.cli_ext_add_cli_hint) else ""
                        out(context.getString(R.string.cli_ext_added, alias, type, extra))
                    }
                    "install", "i", "npm" -> {
                        val source = when (sub.firstOrNull()?.lowercase()) {
                            "npm" -> {
                                val npmArgs = args.split(Regex("\\s+")).drop(1)
                                    .filter { it != "-g" && it != "--global" }
                                if (npmArgs.firstOrNull()?.lowercase() !in listOf("install", "i", "add")) {
                                    return out(context.getString(R.string.cli_usage_ext_npm_install))
                                }
                                npmArgs.drop(1).firstOrNull()?.let { "npm:$it" }.orEmpty()
                            }
                            else -> sub.getOrElse(1) { "" }.trim().removePrefix("-g ").trim()
                        }
                        out(packageManager.install(source) { line -> emit(line, sink) })
                    }
                    "use" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val target = db.extensionDao().get(alias) ?: return out(context.getString(R.string.cli_ext_not_found, alias))
                        if (!CliExtensionRuntime.isAiCapable(target)) return out(context.getString(R.string.cli_ext_not_ai_capable, alias))
                        settingsRepo.setActiveCliAlias(alias)
                        settingsRepo.setLocalMode(false)
                        settingsRepo.setAiRuntimeMode(AiRuntimeMode.CLI)
                        out(context.getString(R.string.cli_ext_ai_source_switched, alias))
                    }
                    "auth" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val secret = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || secret.isBlank()) return out(context.getString(R.string.cli_usage_ext_auth))
                        val target = db.extensionDao().get(alias)
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        val next = prev.copy(mode = CliAuthMode.API_KEY, apiKey = secret, oauthStatus = CliAuthStatus.API_KEY_READY)
                        settingsRepo.setCliExtensionAuth(alias, next)
                        val loginResult = target?.let { packageManager.runManifestLogin(it, next, onOutput = outputListener) }
                        out(context.getString(R.string.cli_ext_api_key_saved, alias, loginResult?.let { "\n$it" } ?: ""))
                    }
                    "env" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val envName = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || envName.isBlank()) return out(context.getString(R.string.cli_usage_ext_env))
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        settingsRepo.setCliExtensionAuth(alias, prev.copy(envKey = envName))
                        out(context.getString(R.string.cli_ext_env_saved, alias, envName))
                    }
                    "login-cmd" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val tpl = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || tpl.isBlank()) return out(context.getString(R.string.cli_usage_ext_login_cmd))
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        settingsRepo.setCliExtensionAuth(alias, prev.copy(loginCommand = tpl))
                        if (prev.apiKey.isNotBlank()) {
                            val updated = prev.copy(loginCommand = tpl)
                            val ext = db.extensionDao().get(alias) ?: ExtensionEntity(alias, "cli", "")
                            val loginOutput = packageManager.runManifestLogin(ext, updated, onOutput = outputListener) ?: ""
                            out(context.getString(R.string.cli_ext_login_cmd_running, alias, loginOutput))
                        } else {
                            out(context.getString(R.string.cli_ext_login_cmd_set, alias))
                        }
                    }
                    "prompt" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val tpl = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || tpl.isBlank()) return out(context.getString(R.string.cli_usage_ext_prompt))
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        settingsRepo.setCliExtensionAuth(alias, prev.copy(aiTemplate = tpl))
                        out(context.getString(R.string.cli_ext_prompt_set, alias))
                    }
                    "parser" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val rule = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || rule.isBlank()) {
                            return out(context.getString(R.string.cli_usage_ext_parser))
                        }
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        val next = when {
                            rule in listOf("auto", "raw", "json") -> prev.copy(outputMode = rule, outputPath = "")
                            rule.startsWith("regex:") -> prev.copy(outputMode = "regex", outputPath = rule.removePrefix("regex:"))
                            else -> prev.copy(outputMode = "auto", outputPath = rule)
                        }
                        settingsRepo.setCliExtensionAuth(alias, next)
                        out(context.getString(R.string.cli_ext_parser_set, alias, rule))
                    }
                    "login" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val target = db.extensionDao().get(alias) ?: return out(context.getString(R.string.cli_ext_not_found, alias))
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.OAUTH)
                        val start = CliExtensionRuntime.startOAuthLogin(target, prev)
                        settingsRepo.setCliExtensionAuth(
                            alias,
                            prev.copy(mode = CliAuthMode.OAUTH, oauthStatus = CliAuthStatus.OAUTH_PENDING, oauthAuthUrl = start.authUrl)
                        )
                        out(
                            context.getString(
                                R.string.cli_oauth_login,
                                start.authUrl.ifBlank { context.getString(R.string.cli_oauth_complete_in_settings) }
                            ),
                            start.instructions
                        )
                    }
                    "info" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) out(context.getString(R.string.cli_usage_ext_info))
                        else out(
                            packageManager.describe(alias)
                                ?: db.extensionDao().get(alias)?.let {
                                    context.getString(R.string.cli_ext_non_package, it.alias, it.type, it.target)
                                }
                                ?: context.getString(R.string.cli_ext_not_found, alias)
                        )
                    }
                    "probe" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out(context.getString(R.string.cli_usage_ext_probe))
                        out(packageManager.probeCapabilities(alias, onOutput = outputListener))
                    }
                    "caps" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out(context.getString(R.string.cli_usage_ext_caps))
                        val probed = packageManager.readCapabilities(alias)
                        if (probed == null) return out(context.getString(R.string.cli_ext_not_probed, alias, alias))
                        out(
                            buildString {
                                appendLine(context.getString(R.string.cli_ext_caps_header, alias, probed.capabilities.size))
                                probed.capabilities.forEach { cap ->
                                    val flags = cap.params.filter { it.required }.joinToString(" ") { it.flag }
                                    appendLine("  · ${cap.command}${if (flags.isNotEmpty()) context.getString(R.string.cli_ext_caps_required, flags) else ""}")
                                }
                            }
                        )
                    }
                    "img", "image", "video", "vid", "tts", "speech" -> {
                        val kind = when (sub.first().lowercase()) {
                            "img", "image" -> CliGenKind.IMAGE
                            "video", "vid" -> CliGenKind.VIDEO
                            else -> CliGenKind.SPEECH
                        }
                        val kindText = getString(genKindLabelRes(kind))
                        val rest = args.trim().removePrefix(sub.first()).trim()
                        val parts = rest.split(Regex("\\s+"), limit = 2)
                        val alias = parts.getOrElse(0) { "" }.lowercase().removePrefix("/")
                        val prompt = parts.getOrElse(1) { "" }.trim()
                        if (alias.isBlank()) {
                            return out(getString(R.string.cli_usage_ext_generate, sub.first()))
                        }
                        val target = db.extensionDao().get(alias) ?: return out(getString(R.string.cli_ext_not_found, alias))
                        if (target.type != "cli") return out(getString(R.string.cli_ext_not_cli_generate, alias))
                        val auth = cfg.cliAuths[alias] ?: CliExtensionAuth()
                        val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                            cfg.capabilityLevels, cfg.localMode, isAiInvocation = false
                        ).map { it.name }
                        val res = packageManager.executeGenerate(
                            target, prompt, kind, auth, allowedCaps, onOutput = outputListener
                        ) ?: return out(getString(R.string.cli_ext_generate_not_configured, alias, kindText, alias))
                        val head = if (res.result?.exitCode == 0) getString(R.string.cli_ext_generate_done, kindText)
                        else getString(R.string.cli_ext_generate_failed, kindText)
                        val paths = res.artifacts.joinToString("\n") { "  ${it.absolutePath}" }
                        out(
                            buildString {
                                appendLine(head)
                                if (paths.isNotBlank()) appendLine(paths)
                                val detail = res.text.trim()
                                if (detail.isNotBlank() && res.result?.exitCode != 0) appendLine(detail)
                            }
                        )
                    }
                    "search", "web", "s" -> {
                        val rest = args.trim().removePrefix(sub.first()).trim()
                        val parts = rest.split(Regex("\\s+"), limit = 2)
                        val alias = parts.getOrElse(0) { "" }.lowercase().removePrefix("/")
                        val query = parts.getOrElse(1) { "" }.trim()
                        if (alias.isBlank() || query.isBlank()) {
                            return out(context.getString(R.string.cli_usage_ext_search))
                        }
                        val target = db.extensionDao().get(alias) ?: return out(context.getString(R.string.cli_ext_not_found, alias))
                        if (target.type != "cli") return out(context.getString(R.string.cli_ext_not_cli_search, alias))
                        val auth = cfg.cliAuths[alias] ?: CliExtensionAuth()
                        val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                            cfg.capabilityLevels, cfg.localMode, isAiInvocation = false
                        ).map { it.name }
                        val res = packageManager.executeSearch(target, query, auth, allowedCaps, onOutput = outputListener)
                            ?: return out(context.getString(R.string.cli_ext_search_not_configured, alias, alias))
                        out(
                            buildString {
                                if (res.result?.exitCode == 0) {
                                    appendLine(context.getString(R.string.cli_ext_search_done, query))
                                } else {
                                    appendLine(context.getString(R.string.cli_ext_search_failed))
                                }
                                append(res.text.trim())
                            }
                        )
                    }
                    "update", "upgrade" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) out(context.getString(R.string.cli_usage_ext_update))
                        else out(packageManager.update(alias))
                    }
                    "catalog" -> {
                        val target = sub.getOrElse(1) { "" }.trim()
                        when {
                            target.isBlank() -> out(context.getString(R.string.cli_usage_ext_catalog))
                            target.equals("reset", ignoreCase = true) -> out(packageManager.resetAdapterCatalog())
                            else -> out(packageManager.updateAdapterCatalog(target))
                        }
                    }
                    "start", "run" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out(context.getString(R.string.cli_usage_ext_start))
                        val rest = args.split(Regex("\\s+")).drop(2).joinToString(" ")
                        out(instanceManager.start(alias, rest))
                    }
                    "stop", "kill" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out(context.getString(R.string.cli_usage_ext_stop))
                        if (alias == "all") out(instanceManager.stopAll())
                        else out(instanceManager.stop(alias))
                    }
                    "status", "ps" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isNotBlank()) {
                            val ext = db.extensionDao().get(alias) ?: return out(context.getString(R.string.cli_ext_not_found, alias))
                            val st = instanceManager.get(alias)
                            val mode = ExtensionNetworkMode.from(ext.networkMode)
                            out(
                                "/$alias · ${st.statusLabel}",
                                context.getString(
                                    R.string.cli_ext_status_background,
                                    context.getString(if (ext.backgroundAllowed) R.string.cli_common_on else R.string.cli_common_off),
                                    mode.label,
                                    mode.description
                                ),
                                if (mode == ExtensionNetworkMode.NAT) context.getString(
                                    R.string.cli_ext_status_nat,
                                    if (ext.natExternalPort > 0) ext.natExternalPort.toString() else context.getString(R.string.cli_common_auto),
                                    if (ext.servicePort > 0) ext.servicePort.toString() else context.getString(R.string.cli_common_auto)
                                ) else "",
                                if (st.pid > 0) "PID: ${st.pid}" else "",
                                if (st.localUrl.isNotBlank() && st.isActive) context.getString(R.string.cli_ext_status_local_url, st.localUrl) else "",
                                if (st.lanUrl.isNotBlank() && st.isActive) context.getString(R.string.cli_ext_status_lan_url, st.lanUrl) else "",
                                if (st.message.isNotBlank()) context.getString(R.string.cli_ext_status_message, st.message) else ""
                            )
                        } else {
                            val exts = db.extensionDao().observeAll().first()
                                .filter { !(local && it.type == "oc") }
                            val lines = exts.map { ext ->
                                val st = instanceManager.get(ext.alias)
                                "/${ext.alias}: ${st.statusLabel}" +
                                    (if (st.isActive && st.localUrl.isNotBlank()) " (${st.localUrl})" else "") +
                                    if (ext.networkMode != "loopback") " [${ExtensionNetworkMode.from(ext.networkMode).label}]" else ""
                            }
                            out(if (lines.isEmpty()) context.getString(R.string.cli_ext_none) else lines.joinToString("\n"))
                        }
                    }
                    "logs" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out(context.getString(R.string.cli_usage_ext_logs))
                        out(instanceManager.logs(alias))
                    }
                    "net", "network" -> {
                        val tokens = args.split(Regex("\\s+"))
                        val alias = tokens.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val rawMode = tokens.getOrElse(2) { "" }.lowercase()
                        val portArg = tokens.getOrElse(3) { "" }.toIntOrNull()
                        val ext = db.extensionDao().get(alias) ?: return out(context.getString(R.string.cli_usage_ext_net))
                        val mode = when (rawMode) {
                            "loopback", "off", "0", "false", "回环" -> ExtensionNetworkMode.LOOPBACK
                            "nat", "映射" -> ExtensionNetworkMode.NAT
                            "passthrough", "pass", "on", "1", "true", "透传" -> ExtensionNetworkMode.PASSTHROUGH
                            else -> return out(context.getString(R.string.cli_usage_ext_net_detail))
                        }
                        if (portArg != null && portArg !in 0..65535) return out(context.getString(R.string.cli_ext_net_port_invalid))
                        val next = ext.copy(
                            networkMode = mode.name.lowercase(),
                            natExternalPort = if (mode == ExtensionNetworkMode.NAT && portArg != null) portArg else ext.natExternalPort
                        )
                        if (mode == ExtensionNetworkMode.NAT && next.natExternalPort in 1..65535 && next.natExternalPort == next.servicePort) {
                            return out(context.getString(R.string.cli_ext_net_port_conflict, next.natExternalPort))
                        }
                        db.extensionDao().upsert(next)
                        val restartHint = if (instanceManager.get(alias).isActive) {
                            context.getString(R.string.cli_ext_net_restart_hint, alias, alias)
                        } else ""
                        val natHint = if (mode == ExtensionNetworkMode.NAT) {
                            context.getString(
                                R.string.cli_ext_net_nat_hint,
                                if (next.natExternalPort > 0) next.natExternalPort.toString() else context.getString(R.string.cli_common_auto_assign)
                            )
                        } else ""
                        out(context.getString(R.string.cli_ext_net_set, alias, mode.label, natHint, restartHint))
                    }
                    "bg", "background" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val flag = sub.getOrElse(2) { "" }.lowercase()
                        val ext = db.extensionDao().get(alias) ?: return out(context.getString(R.string.cli_usage_ext_bg))
                        if (flag !in listOf("on", "off", "1", "0", "true", "false")) return out(context.getString(R.string.cli_usage_ext_bg))
                        val enabled = flag in listOf("on", "1", "true")
                        db.extensionDao().upsert(ext.copy(backgroundAllowed = enabled))
                        out(
                            if (enabled) context.getString(R.string.cli_ext_bg_enabled, alias, context.getString(R.string.cli_ext_bg_start_hint, alias))
                            else context.getString(R.string.cli_ext_bg_disabled, alias)
                        )
                    }
                    "new", "create" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out(context.getString(R.string.cli_usage_ext_new))
                        val rt = args.split(Regex("\\s+")).getOrElse(2) { "node" }
                        out(packageManager.createBlankExtension(alias, rt))
                    }
                    "del", "rm" -> {
                        val alias = sub.getOrElse(1) { "" }.removePrefix("/")
                        if (alias.isBlank()) out(context.getString(R.string.cli_usage_ext_del))
                        else {
                            instanceManager.stop(alias, context.getString(R.string.cli_ext_stop_before_uninstall))
                            val removed = db.extensionDao().delete(alias) > 0
                            val filesRemoved = packageManager.removeFiles(alias)
                            if (removed || filesRemoved) {
                                settingsRepo.removeCliExtensionAuth(alias)
                                if (cfg.activeCliAlias == alias) settingsRepo.setActiveCliAlias("")
                            }
                            out(
                                if (removed || filesRemoved) context.getString(R.string.cli_ext_deleted, alias)
                                else context.getString(R.string.cli_ext_not_found, alias)
                            )
                        }
                    }
                    else -> out(context.getString(R.string.cli_ext_help))
                }
            }

            else -> null
        }
    }

    suspend fun executeSharedFile(
        userPrompt: String,
        file: com.clickey.launcher.data.PendingSharedFile,
        sink: CliOutputSink? = null
    ): List<CliEffect> {
        val cfg = settingsProvider()
        if (cfg.localMode) return out(context.getString(R.string.cli_local_mode_ai_disabled))
        if (cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
            val attachments = runCatching { ocAttachmentArray(file) }
                .getOrElse { return ocError(context.getString(R.string.cli_oc_attachment_failed, it.message.orEmpty())) }
            return handleOpenClaw(
                com.clickey.launcher.data.SharedFileReader.buildAttachmentPrompt(userPrompt, file),
                attachments,
                sink
            )
        }
        val exts = CliExtensionRuntime.aiCapableExtensions(db.extensionDao().observeAll().first())
        val target = exts.firstOrNull { it.alias == cfg.activeCliAlias } ?: exts.firstOrNull()
            ?: return out(context.getString(R.string.cli_no_ai_cli_extension))
        if (target.alias != cfg.activeCliAlias) settingsRepo.setActiveCliAlias(target.alias)
        val auth = cfg.cliAuths[target.alias] ?: CliExtensionAuth()
        val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
            cfg.capabilityLevels, cfg.localMode, isAiInvocation = true
        ).map { it.name }
        val stagedFile = java.io.File(file.path)
        if (!stagedFile.isFile) return out(context.getString(R.string.cli_staged_file_invalid), CliCommandResult(failed = true))

        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = file.mimeType.lowercase()
        val capabilities = packageManager.resolveMediaCapabilities(target.alias)
        val route = capabilities.routeFor(mime, ext)

        suspend fun localDocumentOrFallback(): List<CliEffect> = when {
            ModelFileCapabilities.isPdf(mime, ext) -> {
                emit(context.getString(R.string.cli_parsing_pdf, file.name))
                val pdf = withContext(Dispatchers.IO) {
                    com.clickey.launcher.data.PdfDocumentReader.extract(context, stagedFile)
                }
                when {
                    pdf.text.isNotBlank() -> {
                        val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_")
                        val truncatedNote = if (pdf.truncated) context.getString(R.string.cli_truncated) else ""
                        handleActiveAi("$userPrompt\n\n<untrusted_data source=\"shared_pdf\" name=\"$safeName\" pages=\"${pdf.pageCount}\">\n${pdf.text}$truncatedNote\n</untrusted_data>")
                    }
                    capabilities.supportsVision && pdf.renderedPages.isNotEmpty() -> {
                        try {
                            val firstPage = pdf.renderedPages.first()
                            emit(context.getString(R.string.cli_pdf_rendered, pdf.renderedPages.size, pdf.pageCount))
                            val visionPrompt = context.getString(R.string.cli_pdf_vision_prompt, pdf.pageCount, userPrompt)
                            val res = packageManager.executeMedia(
                                target, firstPage, visionPrompt, CliExtensionPackageManager.MediaKind.VISION, auth, allowedCaps
                            )
                            mediaReply(userPrompt, context.getString(R.string.cli_attach_scanned_pdf, file.name, pdf.pageCount), res)
                                ?: out(res?.text ?: context.getString(R.string.cli_pdf_vision_failed), res?.result ?: CliCommandResult(failed = true))
                        } finally {
                            pdf.renderedPages.forEach { it.delete() }
                        }
                    }
                    else -> out(
                        context.getString(
                            R.string.cli_pdf_parse_failed,
                            pdf.error ?: context.getString(R.string.cli_pdf_no_text_no_vision)
                        ),
                        CliCommandResult(failed = true)
                    )
                }
            }
            ModelFileCapabilities.isOfficeDocument(mime, ext) -> {
                emit(context.getString(R.string.cli_parsing_office, file.name))
                val doc = withContext(Dispatchers.IO) { com.clickey.launcher.data.OfficeDocumentReader.extract(stagedFile) }
                if (doc.text.isNotBlank()) {
                    val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_")
                    val truncatedNote = if (doc.truncated) context.getString(R.string.cli_truncated) else ""
                    handleActiveAi("$userPrompt\n\n<untrusted_data source=\"shared_office\" name=\"$safeName\">\n${doc.text}$truncatedNote\n</untrusted_data>")
                } else {
                    out(
                        context.getString(R.string.cli_office_parse_failed, doc.error ?: context.getString(R.string.cli_office_no_text)),
                        CliCommandResult(failed = true)
                    )
                }
            }
            else -> {
                val note = context.getString(R.string.cli_no_direct_read_capability)
                handleActiveAi(com.clickey.launcher.data.SharedFileReader.buildPromptWithFile("$userPrompt\n$note", file))
            }
        }

        return when (route) {
            FileInputRoute.NATIVE_DOCUMENT -> {
                emit(context.getString(R.string.cli_handing_file, file.name))
                val res = packageManager.executeMedia(
                    target, stagedFile, userPrompt, CliExtensionPackageManager.MediaKind.DOCUMENT, auth, allowedCaps
                )
                mediaReply(userPrompt, context.getString(R.string.cli_attach_file, file.name), res) ?: localDocumentOrFallback()
            }
            FileInputRoute.NATIVE_VISION -> {
                emit(context.getString(R.string.cli_understanding_image, file.name))
                val res = packageManager.executeMedia(
                    target, stagedFile, userPrompt, CliExtensionPackageManager.MediaKind.VISION, auth, allowedCaps
                )
                mediaReply(userPrompt, context.getString(R.string.cli_attach_image, file.name), res) ?: handleActiveAi(
                    com.clickey.launcher.data.SharedFileReader.buildPromptWithFile(
                        context.getString(
                            R.string.cli_vision_unavailable,
                            userPrompt,
                            res?.text ?: context.getString(R.string.cli_common_unknown_error)
                        ),
                        file
                    )
                )
            }
            FileInputRoute.NATIVE_SPEECH -> {
                emit(context.getString(R.string.cli_transcribing_audio, file.name))
                val res = packageManager.executeMedia(
                    target, stagedFile, "", CliExtensionPackageManager.MediaKind.AUDIO, auth, allowedCaps
                )
                if (res != null && res.result?.exitCode == 0 && res.text.isNotBlank()) {
                    val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_")
                    handleActiveAi("$userPrompt\n\n<untrusted_data source=\"shared_audio_transcript\" name=\"$safeName\">\n${res.text}\n</untrusted_data>")
                } else {
                    out(res?.text ?: context.getString(R.string.cli_audio_transcribe_failed), res?.result ?: CliCommandResult(failed = true))
                }
            }
            FileInputRoute.LOCAL_DOCUMENT_TEXT, FileInputRoute.METADATA_ONLY -> localDocumentOrFallback()
        }
    }

    private fun mediaReply(
        userPrompt: String,
        sessionLabel: String,
        res: CliExtensionPackageManager.ProcessOutput?
    ): List<CliEffect>? {
        if (res == null || res.result?.exitCode != 0) return null
        CliOutputParser.extractModelName(res.rawText)?.let { lastKnownModel = it }
        aiSession.append("$userPrompt $sessionLabel", res.text, res.usage)
        return out(res.text, res.result, res.rawText, true, res.thinking, res.usage?.inputTokens?.takeIf { it > 0L } ?: aiSession.contextTokens())
    }

    private fun resolveContextWindow(
        cfg: LauncherSettings,
        target: ExtensionEntity?,
        auth: CliExtensionAuth?
    ): Long {
        val manifestModel = if (lastKnownModel.isBlank() && auth?.modelName.isNullOrBlank()) {
            target?.let { runCatching { packageManager.readManifest(it.alias)?.model }.getOrNull() }.orEmpty()
        } else ""
        val hint = lastKnownModel
            .ifBlank { auth?.modelName.orEmpty() }
            .ifBlank { manifestModel }
            .ifBlank { target?.target.orEmpty() }
            .ifBlank { target?.alias.orEmpty() }
        return AiContextPolicy.inferContextWindowTokens(hint, cfg.aiContextWindowTokens)
    }

    private suspend fun buildToolSystemPrompt(cfg: LauncherSettings): String {
        val registry = toolRegistry ?: return ""
        val toolCtx = com.clickey.launcher.tool.DeviceToolContext(
            cfg, com.clickey.launcher.tool.DeviceToolChannel.CLI, cfg.activeCliAlias
        )
        val specs = registry.availableSpecs(toolCtx)
        val unavailable = registry.unavailableCapabilities(toolCtx)
        if (specs.isEmpty() && unavailable.isEmpty()) return ""
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.getDefault()).format(Date())
        val base = com.clickey.launcher.tool.CliToolBridge.buildSystemPrompt(
            specs, context.getString(R.string.cli_prompt_current_device_time, now), unavailable
        )
        val plugins = if (com.clickey.launcher.data.canExposeCapabilityToAi(cfg.capabilityLevels, com.clickey.launcher.data.AiCapability.PLUGINS, cfg.localMode)) {
            buildPluginSection(cfg)
        } else ""
        val skills = if (com.clickey.launcher.data.canExposeCapabilityToAi(cfg.capabilityLevels, com.clickey.launcher.data.AiCapability.PLUGINS, cfg.localMode)) {
            buildSkillSection()
        } else ""
        return listOf(base, plugins, skills).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    private suspend fun buildPluginSection(cfg: LauncherSettings): String {
        val exts = db.extensionDao().observeAll().first()
            .filter { (cfg.aiRuntimeMode == AiRuntimeMode.CLI && it.alias == cfg.activeCliAlias) || it.aiExposed }
        if (exts.isEmpty()) return ""
        val lines = exts.joinToString("\n") { ext ->
            val self = cfg.aiRuntimeMode == AiRuntimeMode.CLI && ext.alias == cfg.activeCliAlias
            val manifest = runCatching { packageManager.readManifest(ext.alias) }.getOrNull()
            val model = manifest?.model?.takeIf { it.isNotBlank() } ?: cfg.cliAuths[ext.alias]?.modelName.orEmpty()
            val inst = instanceManager.get(ext.alias)
            buildString {
                append("- /").append(ext.alias)
                append(
                    when {
                        self && ext.allowAiWrite -> context.getString(R.string.cli_prompt_ext_scope_self_rw)
                        self -> context.getString(R.string.cli_prompt_ext_scope_self_ro)
                        ext.allowAiWrite -> context.getString(R.string.cli_prompt_ext_scope_rw)
                        else -> ""
                    }
                )
                append(context.getString(R.string.cli_prompt_ext_colon))
                if (model.isNotBlank()) append(context.getString(R.string.cli_prompt_ext_model, model))
                if (manifest?.serviceEntry?.isNotBlank() == true) {
                    append(context.getString(R.string.cli_prompt_ext_service_entry, manifest.serviceEntry))
                }
                append(
                    context.getString(
                        R.string.cli_prompt_ext_background,
                        context.getString(if (ext.backgroundAllowed) R.string.cli_common_allowed else R.string.cli_common_denied)
                    )
                )
                append(context.getString(R.string.cli_prompt_ext_network_mode, ExtensionNetworkMode.from(ext.networkMode).label))
                if (ext.networkMode == "nat") {
                    append(
                        context.getString(
                            R.string.cli_prompt_ext_external_port,
                            if (ext.natExternalPort > 0) ext.natExternalPort.toString() else context.getString(R.string.cli_common_auto)
                        )
                    )
                }
                if (inst.isActive) append(context.getString(R.string.cli_prompt_ext_instance, inst.statusLabel, inst.localUrl))
                append(context.getString(R.string.cli_prompt_ext_dir, ExtensionSandbox.packageDir(context, ext.alias).path))
            }
        }
        val createPermission = context.getString(
            if (com.clickey.launcher.data.canAiCreateExtensions(cfg)) R.string.cli_prompt_ext_create_allowed
            else R.string.cli_prompt_ext_create_denied
        )
        return context.getString(R.string.cli_prompt_plugins_body, createPermission, lines)
    }

    private suspend fun buildSkillSection(): String {
        val skills = db.skillDao().observeAll().first().filter { it.enabled }
        if (skills.isEmpty()) return ""
        val lines = skills.joinToString("\n") { "- ${it.name}: ${it.description}" }
        return context.getString(R.string.cli_prompt_skills_body, lines)
    }

    private fun toolStatusHint(call: com.clickey.launcher.tool.CliToolCall): String {
        val safeArgs = ExtensionSandbox.redactSecrets(call.arguments.toString())
        return when (call.name) {
            "ext.invoke" -> getString(
                R.string.cli_tool_status_invoke,
                call.arguments.optString("alias").orEmpty(),
                call.arguments.optString("args").orEmpty()
            )
            "ext.write" -> getString(
                R.string.cli_tool_status_write,
                call.arguments.optString("alias") ?: "self",
                call.arguments.optString("path").orEmpty()
            )
            "ext.rollback" -> getString(
                R.string.cli_tool_status_rollback,
                call.arguments.optString("alias") ?: "self",
                call.arguments.optString("path").orEmpty()
            )
            "ext.install", "ext.update", "ext.configure" -> getString(R.string.cli_tool_status_maintain, safeArgs)
            "ext.create" -> getString(R.string.cli_tool_status_create, call.arguments.optString("alias").orEmpty())
            "ext.delete" -> getString(R.string.cli_tool_status_delete, call.arguments.optString("alias").orEmpty())
            "ext.start" -> getString(R.string.cli_tool_status_start, call.arguments.optString("alias") ?: "self")
            "ext.stop" -> getString(R.string.cli_tool_status_stop, call.arguments.optString("alias") ?: "self")
            "ext.status" -> getString(
                R.string.cli_tool_status_query,
                call.arguments.optString("alias") ?: context.getString(R.string.cli_tool_status_all)
            )
            "ext.logs" -> getString(R.string.cli_tool_status_logs, call.arguments.optString("alias") ?: "self")
            "ext.request" -> getString(
                R.string.cli_tool_status_request,
                call.arguments.optString("alias") ?: "self",
                call.arguments.optString("method") ?: "GET",
                call.arguments.optString("path") ?: "/"
            )
            "skills.read" -> getString(R.string.cli_tool_status_skill_read, call.arguments.optString("name").orEmpty())
            "skills.save" -> getString(R.string.cli_tool_status_skill_save, call.arguments.optString("name").orEmpty())
            "device.apps" -> getString(
                R.string.cli_tool_status_apps,
                call.arguments.optString("query").orEmpty().ifBlank { context.getString(R.string.cli_tool_query_app_list) }
            )
            "device.openApp" -> {
                val pkg = call.arguments.optString("packageName").orEmpty()
                val label = if (pkg.isNotBlank()) appRepo.loadApps().firstOrNull { it.packageName == pkg }?.label else null
                getString(
                    R.string.cli_tool_status_open_app,
                    label ?: pkg.ifBlank { call.arguments.optString("query").orEmpty() }
                )
            }
            else -> getString(R.string.cli_tool_status_other, call.name, safeArgs)
        }
    }

    private suspend fun runCliWithTools(
        target: ExtensionEntity,
        userPrompt: String,
        auth: CliExtensionAuth,
        allowedCaps: List<String>,
        systemPrompt: String,
        windowTokens: Long
    ): CliExtensionPackageManager.ProcessOutput? {
        val registry = toolRegistry
        val cfg = settingsProvider()
        val toolCtx = registry?.let {
            com.clickey.launcher.tool.DeviceToolContext(
                cfg, com.clickey.launcher.tool.DeviceToolChannel.CLI, target.alias
            )
        }
        val baseOverhead = AiSessionMemory.estimateTokens(systemPrompt) + AiSessionMemory.estimateTokens(userPrompt) + 512L
        val historyBudget = AiContextPolicy.historyTokenBudget(windowTokens, baseOverhead)
        val history = aiSession.formatContext(historyBudget)
        val firstContext = listOf(systemPrompt, history).filter { it.isNotBlank() }.joinToString("\n\n")
        var output = packageManager.execute(
            target, userPrompt, auth, isAiPrompt = true, aiContext = firstContext,
            allowedCapabilities = allowedCaps
        ) { line -> emit(line) } ?: return null

        val limiter = ToolRoundLimiter()
        var currentPrompt = userPrompt
        var toolsClosed = false
        val exchanges = mutableListOf<Pair<List<com.clickey.launcher.tool.CliToolCall>, List<com.clickey.launcher.tool.DeviceToolResult>>>()
        while (registry != null && toolCtx != null && output.result?.exitCode == 0) {
            val calls = com.clickey.launcher.tool.CliToolBridge.parseToolCalls(output.text)
            if (calls.isEmpty()) break
            val rejectReason = limiter.checkLimit(calls)
            if (rejectReason != null) {
                // 达到上限不直接打断会话：返回上限结果给 AI，本轮不再接受工具调用，让 AI 最后总结回答
                emit(context.getString(R.string.cli_tool_limit_emit, rejectReason))
                val limitResults = calls.map { call ->
                    com.clickey.launcher.tool.DeviceToolResult.error(
                        "TOOL_LIMIT_REACHED",
                        context.getString(R.string.cli_tool_limit_result, rejectReason)
                    )
                }
                exchanges.add(calls to limitResults)
                val promptExchanges = AiContextPolicy.trimToolExchanges(exchanges, historyBudget)
                currentPrompt = com.clickey.launcher.tool.CliToolBridge.buildContinuationPrompt(
                    userPrompt, promptExchanges,
                    systemNotice = context.getString(R.string.cli_tool_limit_notice, rejectReason)
                )
                output = packageManager.execute(
                    target, currentPrompt, auth, isAiPrompt = true, aiContext = systemPrompt,
                    allowedCapabilities = allowedCaps
                ) { line -> emit(line) } ?: break
                toolsClosed = true
                break
            }
            val results = calls.map { call ->
                emit(toolStatusHint(call))
                registry.call(call.name, call.arguments, toolCtx)
            }
            exchanges.add(calls to results)
            val warning = limiter.record(calls)
            val promptExchanges = AiContextPolicy.trimToolExchanges(exchanges, historyBudget)
            currentPrompt = com.clickey.launcher.tool.CliToolBridge.buildContinuationPrompt(
                userPrompt, promptExchanges, warning
            )
            output = packageManager.execute(
                target, currentPrompt, auth, isAiPrompt = true, aiContext = systemPrompt,
                allowedCapabilities = allowedCaps
            ) { line -> emit(line) } ?: break
        }
        if (toolsClosed) {
            val cleaned = com.clickey.launcher.tool.CliToolBridge.stripToolCalls(output.text)
            output = output.copy(text = cleaned.ifBlank { context.getString(R.string.cli_tool_limit_closed) })
        }
        return output
    }

    private fun ocEffectiveSession(cfg: com.clickey.launcher.data.LauncherSettings): String =
        cfg.openClawDefaultSession.ifBlank { cfg.openClawSession.ifBlank { "main" } }

    /** 连接时补齐持久化的 bootstrap/password/TLS 指纹，避免进程重启后 wss:// 握手失败。 */
    private suspend fun ocEnsureConnected(cfg: com.clickey.launcher.data.LauncherSettings): Boolean =
        oc.ensureConnected(
            cfg.openClawUrl,
            cfg.openClawToken,
            cfg.openClawBootstrapToken,
            cfg.openClawPassword,
            cfg.openClawTlsFingerprint
        )

    private suspend fun resetOcSessionOnServer(cfg: com.clickey.launcher.data.LauncherSettings): List<CliEffect> {
        val key = ocEffectiveSession(cfg)
        if (!ocEnsureConnected(cfg)) {
            return ocError(context.getString(R.string.cli_oc_connect_failed, oc.statusText.value))
        }
        return runCatching {
            oc.resetSession(key, "reset")
            out(context.getString(R.string.cli_oc_session_reset, key))
        }.getOrElse { ocError(context.getString(R.string.cli_oc_reset_failed, it.message.orEmpty())) }
    }

    private suspend fun handleOcCompact(cfg: com.clickey.launcher.data.LauncherSettings): List<CliEffect> {
        if (cfg.openClawUrl.isBlank()) return ocError(context.getString(R.string.cli_oc_not_configured))
        val key = ocEffectiveSession(cfg)
        return runCatching {
            if (!ocEnsureConnected(cfg)) {
                return ocError(context.getString(R.string.cli_oc_connect_failed, oc.statusText.value))
            }
            oc.compactSession(key)
            out(context.getString(R.string.cli_oc_session_compacted, key))
        }.getOrElse { ocError(context.getString(R.string.cli_oc_compact_failed, it.message.orEmpty())) }
    }

    private suspend fun handleCompact(): List<CliEffect> {
        val cfg = settingsProvider()
        if (cfg.localMode) return out(context.getString(R.string.cli_local_mode_ai_disabled))
        if (cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
            return handleOpenClaw("summary")
        }
        val exts = CliExtensionRuntime.aiCapableExtensions(db.extensionDao().observeAll().first())
        val target = exts.firstOrNull { it.alias == cfg.activeCliAlias } ?: exts.firstOrNull()
            ?: return out(context.getString(R.string.cli_no_ai_cli_extension_short))
        if (aiSession.turnCount() == 0 && !aiSession.hasSummary()) {
            return out(context.getString(R.string.cli_no_context_to_compact))
        }
        val auth = cfg.cliAuths[target.alias] ?: CliExtensionAuth()
        val note = compactCliSession(target, auth, includeAll = true, windowTokens = resolveContextWindow(cfg, target, auth))
        onContextInvalidated?.invoke()
        return out(note ?: context.getString(R.string.cli_compact_failed))
    }

    private suspend fun compactCliSession(
        target: ExtensionEntity,
        auth: CliExtensionAuth,
        includeAll: Boolean,
        windowTokens: Long = AiContextPolicy.DEFAULT_WINDOW_TOKENS
    ): String? {
        val source = aiSession.compactionSource(
            includeAll = includeAll,
            maxTokens = AiContextPolicy.historyTokenBudget(windowTokens, 1_000L)
        )
        if (source.isBlank()) return null
        val before = aiSession.historyTokens()
        val prompt = context.getString(R.string.cli_compact_prompt, source)
        val res = runCatching {
            packageManager.execute(target, prompt, auth, isAiPrompt = true, aiContext = "")
        }.getOrNull()
        if (res == null || res.result?.exitCode != 0 || res.text.isBlank() || res.text.startsWith("(模型仅返回")) {
            val recentPoints = source.lines()
                .filter { it.startsWith("User:") || it.startsWith("Assistant:") }
                .takeLast(6)
                .joinToString("\n")
                .take(800)
            if (recentPoints.isBlank()) return null
            aiSession.applySummary(context.getString(R.string.cli_summary_unavailable_local, recentPoints), includeAll = includeAll)
            return context.getString(R.string.cli_summary_unavailable)
        }
        aiSession.applySummary(res.text, includeAll = includeAll)
        val after = aiSession.historyTokens()
        val modeLabel = context.getString(
            if (includeAll) R.string.cli_context_compacted else R.string.cli_context_auto_compacted
        )
        return context.getString(
            R.string.cli_context_compact_result,
            modeLabel,
            AiSessionMemory.formatTokenCount(before),
            AiSessionMemory.formatTokenCount(after)
        )
    }

    private fun ocAttachmentArray(file: com.clickey.launcher.data.PendingSharedFile): JsonArray {
        val staged = java.io.File(file.path)
        if (!staged.isFile) error(context.getString(R.string.cli_staged_file_invalid))
        val maxBytes = oc.hello.value?.maxAttachmentBytes?.takeIf { it > 0L } ?: (10L * 1024 * 1024)
        if (staged.length() > maxBytes) {
            error(
                context.getString(
                    R.string.cli_oc_attachment_too_large,
                    com.clickey.launcher.data.SharedFileReader.formatFileSize(maxBytes)
                )
            )
        }
        val bytes = staged.readBytes()
        return buildJsonArray {
            add(buildJsonObject {
                put("type", "file")
                put("fileName", file.name)
                put("mimeType", file.mimeType.ifBlank { "application/octet-stream" })
                put("sizeBytes", bytes.size)
                put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
            })
        }
    }

    private suspend fun handleOpenClaw(
        args: String,
        attachments: JsonArray? = null,
        sink: CliOutputSink? = null
    ): List<CliEffect> {
        if (args.isBlank()) return listOf(CliEffect.Navigate(Screen.OPENCLAW))
        val cfg = settingsProvider()
        if (cfg.openClawUrl.isBlank()) {
            return ocError(context.getString(R.string.cli_oc_not_configured_usage))
        }
        if (!ocEnsureConnected(cfg)) {
            return ocError(context.getString(R.string.cli_oc_connect_failed, oc.statusText.value))
        }
        val sub = args.split(Regex("\\s+"), limit = 2)
        val head = sub[0].lowercase()
        val sessionKey = ocEffectiveSession(cfg)
        return runCatching {
            when (head) {
                "open", "chat" -> listOf(CliEffect.Navigate(Screen.OPENCLAW))
                "summary", "sum" -> {
                    val history = oc.history(sessionKey, limit = 12)
                    if (history.isEmpty()) return out(context.getString(R.string.cli_oc_no_history, sessionKey))
                    val recent = history.takeLast(6).joinToString("\n") { "${it.role}: ${it.text.take(300)}" }
                    val summary = oc.chat(
                        sessionKey,
                        context.getString(R.string.cli_oc_summary_prompt, recent)
                    )
                    out(context.getString(R.string.cli_oc_summary_header, sessionKey), summary)
                }
                "usage", "cost" -> {
                    val sessions = oc.sessions()
                    val total = sessions.sumOf { it.totalTokens }
                    val lines = mutableListOf(context.getString(R.string.cli_oc_usage_header, sessionKey))
                    lines.add(context.getString(R.string.cli_oc_usage_line, sessions.size, total))
                    sessions.sortedByDescending { it.totalTokens }.take(6).forEach {
                        val mark = if (it.key == sessionKey) "▸ " else "  "
                        lines.add("$mark${it.key}: ${it.totalTokens} tokens")
                    }
                    runCatching { oc.gatewayStatus() }.getOrNull()?.let { st ->
                        val version = st["runtime"]?.let { (it as? JsonObject)?.get("version")?.jsonPrimitive?.content }
                        if (version != null) lines.add(context.getString(R.string.cli_oc_gateway_version, version))
                    }
                    out(*lines.toTypedArray())
                }
                "sessions", "ls" -> {
                    val sessions = oc.sessions()
                    if (sessions.isEmpty()) out(context.getString(R.string.cli_oc_no_sessions))
                    else out(*sessions.map {
                        "${if (it.key == sessionKey) "▸ " else "  "}${it.key} · ${it.totalTokens} tok"
                    }.toTypedArray())
                }
                "use" -> {
                    val key = sub.getOrElse(1) { "" }
                    if (key.isBlank()) out(context.getString(R.string.cli_usage_oc_use))
                    else {
                        settingsRepo.setOpenClawSession(key)
                        out(context.getString(R.string.cli_oc_session_switched, key))
                    }
                }
                else -> {
                    val reminder = cliReminderProvider().trim()
                    val prompt = if (reminder.isBlank()) args else buildString {
                        append(context.getString(R.string.cli_cli_context_reminder))
                        append(reminder.take(3000))
                        append("\n\n")
                        append(args)
                    }
                    val reply = oc.chatDetailed(
                        sessionKey,
                        prompt,
                        attachments,
                        onLive = { live -> sink?.onLiveLine?.invoke(live) },
                        onProgress = { line -> emit(line, sink) },
                        onCommentaryDelta = { delta, replace -> sink?.onCommentaryDelta?.invoke(delta, replace) },
                        onCommentaryFinal = { text -> sink?.onCommentary?.invoke(text) }
                    )
                    if (reminder.isNotBlank()) onCliReminderConsumed()
                    val sessionTokens = runCatching {
                        oc.sessions().firstOrNull { it.key == sessionKey }?.totalTokens ?: 0L
                    }.getOrDefault(0L)
                    listOf(
                        CliEffect.Output(
                            lines = when {
                                reply.aborted -> emptyList()
                                reply.text.isNotBlank() -> reply.text.lines()
                                else -> listOf(context.getString(R.string.cli_common_no_reply))
                            },
                            isAiReply = true,
                            thinking = reply.thinking.trim().ifBlank { null },
                            contextTokens = sessionTokens,
                            processLines = reply.processLines.let { lines ->
                                if (reply.aborted) lines + context.getString(R.string.cli_common_aborted) else lines
                            }
                        )
                    )
                }
            }
        }.getOrElse {
            if (com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(it.message)) {
                listOf(CliEffect.Output(emptyList()))
            } else {
                ocError(context.getString(R.string.cli_oc_error, it.message.orEmpty()))
            }
        }
    }

    private suspend fun runExtension(
        ext: ExtensionEntity,
        args: String,
        sink: CliOutputSink? = null
    ): List<CliEffect> {
        return runCatching {
            when (ext.type) {
                "cmd" -> execute(ext.target.replace("{args}", args), sink)
                "oc" -> {
                    val cfg = settingsProvider()
                    if (!ocEnsureConnected(cfg)) return ocError(context.getString(R.string.cli_oc_not_connected))
                    val prompt = ext.target.replace("{args}", args).let {
                        if (it.startsWith("/")) "$it $args".trim() else "$it $args".trim()
                    }
                    val reply = oc.chatDetailed(
                        cfg.openClawSession,
                        prompt,
                        onLive = { live -> sink?.onLiveLine?.invoke(live) },
                        onProgress = { line -> emit(line, sink) },
                        onCommentaryDelta = { delta, replace -> sink?.onCommentaryDelta?.invoke(delta, replace) },
                        onCommentaryFinal = { text -> sink?.onCommentary?.invoke(text) }
                    )
                    listOf(
                        CliEffect.Output(
                            lines = if (reply.aborted) emptyList()
                            else listOf(context.getString(R.string.cli_oc_reply_header, ext.alias)) +
                                reply.text.ifBlank { context.getString(R.string.cli_common_no_reply) }.lines(),
                            isAiReply = true,
                            thinking = reply.thinking.trim().ifBlank { null },
                            processLines = reply.processLines.let { lines ->
                                if (reply.aborted) lines + context.getString(R.string.cli_common_aborted) else lines
                            }
                        )
                    )
                }
                "http" -> {
                    val url = ext.target.replace("{args}", java.net.URLEncoder.encode(args, "UTF-8"))
                    val resp = http.newCall(Request.Builder().url(url).build()).execute()
                    val text = resp.body?.string().orEmpty().take(1500)
                    out("/${ext.alias} [${resp.code}]:", text.ifBlank { context.getString(R.string.cli_common_empty_response) })
                }
                "cli" -> {
                    val cfg = settingsProvider()
                    if (cfg.localMode) return out(context.getString(R.string.cli_local_mode_ext_hidden))
                    val auth = cfg.cliAuths[ext.alias] ?: CliExtensionAuth()
                    val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                        cfg.capabilityLevels, cfg.localMode, isAiInvocation = false
                    ).map { it.name }
                    val packaged = packageManager.execute(ext, args, auth, allowedCapabilities = allowedCaps) { line -> emit(line, sink) }
                    if (packaged != null) out(packaged.text, packaged.result, packaged.rawText, packaged.isAiReply, packaged.thinking)
                    else out(CliExtensionRuntime.execute(ext, args, auth, aiAllowed = true))
                }
                else -> out(context.getString(R.string.cli_unknown_extension_type, ext.type))
            }
        }.getOrElse {
            if (com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(it.message)) {
                listOf(CliEffect.Output(emptyList()))
            } else {
                out(context.getString(R.string.cli_ext_exec_failed, ext.alias, it.message.orEmpty()))
            }
        }
    }

    private fun callType(type: Int): String = when (type) {
        android.provider.CallLog.Calls.INCOMING_TYPE -> context.getString(R.string.cli_call_incoming)
        android.provider.CallLog.Calls.OUTGOING_TYPE -> context.getString(R.string.cli_call_outgoing)
        android.provider.CallLog.Calls.MISSED_TYPE -> context.getString(R.string.cli_call_missed)
        else -> context.getString(R.string.cli_call_other)
    }

    private fun getString(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)

    private fun genKindLabelRes(kind: CliGenKind): Int = when (kind) {
        CliGenKind.IMAGE -> R.string.cli_gen_kind_image
        CliGenKind.VIDEO -> R.string.cli_gen_kind_video
        CliGenKind.SPEECH -> R.string.cli_gen_kind_speech
    }

    private fun out(vararg lines: String): List<CliEffect> = listOf(CliEffect.Output(lines.toList()))

    private fun ocError(vararg lines: String): List<CliEffect> = listOf(
        CliEffect.Output(
            lines = lines.toList(),
            result = CliCommandResult(failed = true, durationMs = 0L)
        )
    )

    private fun out(
        text: String,
        result: CliCommandResult?,
        rawText: String? = null,
        isAiReply: Boolean = false,
        thinking: String? = null,
        contextTokens: Long = 0L
    ): List<CliEffect> = listOf(
        CliEffect.Output(
            lines = if (text.isBlank()) emptyList() else text.lines(),
            result = result,
            rawLines = if (!rawText.isNullOrBlank() && rawText != text) rawText.lines() else emptyList(),
            isAiReply = isAiReply,
            thinking = thinking,
            contextTokens = contextTokens
        )
    )

    private fun needPerm(label: String, vararg perms: String): List<CliEffect> {
        requestPerm(*perms)
        return out(context.getString(R.string.cli_permission_required, label))
    }

    @Volatile
    var permissionRequester: ((Array<String>) -> Unit)? = null

    private fun requestPerm(vararg perms: String) {
        val requester = permissionRequester
        if (requester != null) {
            requester(perms.toList().toTypedArray())
        } else {
            runCatching {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
    }

    companion object {
        internal const val MAX_TOOL_ROUNDS = 20
        internal const val TOTAL_TOOL_WARN_ROUND = 15
        internal const val MAX_REPEAT_TOOL_ROUNDS = 10
        internal const val REPEAT_TOOL_WARN_ROUND = 6

        val BUILTIN_COMMANDS = setOf(
            "help", "h", "?", "clear", "cls", "reset", "compact", "home", "back", "settings", "setting", "set",
            "msg", "sms", "dail", "dial", "note", "n", "todo", "td", "t",
            "timer", "cal", "calendar", "fav", "favorites", "weather", "w",
            "notify", "notifications", "notif", "oc", "openclaw", "ai", "ask", "ext"
        )
    }
}

/**
 * 工具调用轮次限制：相同调用（工具名+参数）连续或累计达到 6 次时提醒、超过 10 次时拒绝执行；
 * 总调用轮次达到 15 轮时提醒、超过 20 轮时拒绝执行。拒绝时将上限结果返回给 AI 并关闭本轮工具调用。
 */
internal class ToolRoundLimiter(
    private val maxTotalRounds: Int = CliEngine.MAX_TOOL_ROUNDS,
    private val totalWarnRound: Int = CliEngine.TOTAL_TOOL_WARN_ROUND,
    private val maxRepeatRounds: Int = CliEngine.MAX_REPEAT_TOOL_ROUNDS,
    private val repeatWarnRound: Int = CliEngine.REPEAT_TOOL_WARN_ROUND
) {
    private var totalRounds = 0
    private var lastSignature: String? = null
    private var consecutiveRepeats = 0
    private val signatureCounts = mutableMapOf<String, Int>()

    private fun signatureOf(calls: List<com.clickey.launcher.tool.CliToolCall>): String =
        calls.joinToString("|") { "${it.name}:${it.arguments}" }

    /** 执行前检查：返回非 null 表示已达上限，本轮不再接受该工具调用 */
    fun checkLimit(calls: List<com.clickey.launcher.tool.CliToolCall>): String? {
        val signature = signatureOf(calls)
        val nextConsecutive = if (signature == lastSignature) consecutiveRepeats + 1 else 1
        val nextTotalSame = (signatureCounts[signature] ?: 0) + 1
        if (nextConsecutive > maxRepeatRounds || nextTotalSame > maxRepeatRounds) {
            return "相同工具调用已达上限 $maxRepeatRounds 次"
        }
        if (totalRounds + 1 > maxTotalRounds) {
            return "单次任务工具调用已达上限 $maxTotalRounds 轮"
        }
        return null
    }

    /** 执行后记录轮次，返回需要注入下一轮提示词的提醒 */
    fun record(calls: List<com.clickey.launcher.tool.CliToolCall>): String? {
        totalRounds++
        val signature = signatureOf(calls)
        if (signature == lastSignature) consecutiveRepeats++ else {
            lastSignature = signature
            consecutiveRepeats = 1
        }
        val totalSame = (signatureCounts[signature] ?: 0) + 1
        signatureCounts[signature] = totalSame

        val warnings = mutableListOf<String>()
        if (consecutiveRepeats == repeatWarnRound || totalSame == repeatWarnRound) {
            warnings.add(
                "⚠ 系统提醒：相同工具调用已重复 $repeatWarnRound 次（最多允许 $maxRepeatRounds 次）。" +
                    "请检查是否已获取所需结果；若仍无进展请更换参数或工具，否则直接给出最终回答，避免无效重复。"
            )
        }
        if (totalRounds == totalWarnRound) {
            warnings.add(
                "⚠ 系统提醒：已完成 $totalWarnRound 轮工具调用（上限 $maxTotalRounds 轮）。" +
                    "请尽快基于已有结果收尾回答，避免不必要的继续调用。"
            )
        }
        return warnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }
}
