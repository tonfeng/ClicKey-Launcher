package com.clickey.launcher.cli

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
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
        if (cfg.localMode) return out("本地模式下未启用 AI，可在设置中切换到 AI 集成模式")
        if (args.trim() in listOf("reset", "clear", "new")) {
            aiSession.clear()
            onContextInvalidated?.invoke()
            onCliReminderCleared()
            if (!cfg.localMode && cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW && cfg.openClawUrl.isNotBlank()) {
                return resetOcSessionOnServer(cfg)
            }
            return out("已清空 AI 会话上下文")
        }
        return when (cfg.aiRuntimeMode) {
            AiRuntimeMode.OPENCLAW -> handleOpenClaw(args, null, sink)
            AiRuntimeMode.CLI -> {
                val exts = CliExtensionRuntime.aiCapableExtensions(db.extensionDao().observeAll().first())
                val target = exts.firstOrNull { it.alias == cfg.activeCliAlias } ?: exts.firstOrNull()
                    ?: return out("没有可用的 AI CLI 扩展，请先用 /ext add <别名> cli <目标> 添加")
                if (target.alias != cfg.activeCliAlias) settingsRepo.setActiveCliAlias(target.alias)
                if (args.isBlank()) {
                    val ctx = aiSession.contextTokens()
                    return out(
                        "当前 AI 来源: CLI /${target.alias} (${cfg.cliAuths[target.alias]?.statusLabel ?: "无需验证"})",
                        "上下文: ${aiSession.turnCount()} 轮 · 约 ${AiSessionMemory.formatTokenCount(ctx)} tok",
                        "用法: /ai <内容> · /ai reset 清空上下文"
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
                return out("本地模式下已隐藏 AI 扩展功能")
            }
            if (!cfg.localMode && ext.type == "oc" && cfg.aiRuntimeMode != AiRuntimeMode.OPENCLAW) {
                return out("当前 AI 来源为 CLI，OpenClaw 扩展已停用")
            }
            return runExtension(ext, args, sink)
        }

        if (!isSlash) {
            val appMatches = searchApps(body)
            if (appMatches.size == 1 || appMatches.firstOrNull()?.label.equals(body, ignoreCase = true)) {
                return listOf(CliEffect.LaunchApp(appMatches.first().packageName))
            }
            if (appMatches.isNotEmpty()) {
                return listOf(CliEffect.Output(listOf("匹配应用:") + appMatches.take(8).map { "  ${it.label} (${it.packageName})" }))
            }
            if (body.all { it.isDigit() }) {
                return listOf(CliEffect.Output(listOf("直接拨打号码请用: /dail $body")))
            }
            return handleActiveAi(body, sink)
        }

        return listOf(CliEffect.Output(listOf("未识别: $cmd · 输入 /help 查看全部指令")))
    }

    private fun searchApps(query: String) =
        com.clickey.launcher.data.rankApps(appRepo.loadApps(), query, lastUsedAt = { appRepo.lastLaunchTime(it) })

    private suspend fun dispatchBuiltin(cmd: String, args: String, sink: CliOutputSink? = null): List<CliEffect>? {
        return when (cmd) {
            "help", "h", "?" -> {
                val local = settingsProvider().localMode
                val lines = buildList {
                    add("指令列表 (前缀 / 可省略):")
                    add("  符号快捷: @ 短信 · # 电话 · ! 笔记 · * 日历 · + 计时 · - 待办")
                    add("  直接输入文字      匹配应用则启动；无匹配且处于 AI 模式时直接对话")
                    add("  @ <号码> <内容>   发送短信 | @ list 收件箱 (@ 同 /msg)")
                    add("  # <号码>          拨打电话 | # log 通话记录 (# 同 /dail)")
                    add("  ! <内容>          快速记笔记 | ! list 笔记列表 (! 同 /note)")
                    add("  * [标题 时间]     打开日历快速处理 | * <标题> <时间> 快速添加 (* 同 /cal)")
                    add("  + <时长> [备注]   启动计时如 +10m | + stop 停止 (+ 同 /timer)")
                    add("  - <内容>          添加待办 | - list 待办列表 | - done <id> (- 同 /todo)")
                    add("  /cal [标题 时间]  日历快速处理 | /cal today | /cal del <id>")
                    add("  /weather [城市]   查询天气 | /weather set <城市> 设置 | /weather off 关闭")
                    add("  /notify           打开通知中心 | /notify list 文本列出通知")
                    if (!local) {
                        add("  /ai <内容>        向当前唯一 AI 来源提问（支持多轮上下文）| /ai reset 清空上下文")
                        add("  /compact          压缩总结当前 AI 会话上下文（超阈值会自动压缩）")
                        if (settingsProvider().aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
                            add("  /oc <内容>        与 OpenClaw 会话对话 | /oc summary | /oc usage")
                            add("  /oc use <key>     切换会话 | /oc open 打开对话界面")
                        }
                    }
                    add("  /ext install <npm:包|URL|路径> 安装扩展包（无需更新 APK）")
                    add("  /ext add <别名> <http|cmd|cli> <目标> | /ext use <别名> | /ext auth <别名> <密钥>")
                    add("  /ext img <别名> <提示词> 生成图片 | /ext video <别名> <提示词> 生成视频")
                    add("  /ext tts <别名> <文本> 合成语音 | /ext search <别名> <关键词> web 搜索")
                    add("  /ext probe <别名> 探测扩展能力")
                    if (!local) add("  /set oc <地址> <token> 配置 OpenClaw | /set theme 切换黑白主题")
                    if (!local && settingsProvider().aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
                        add("  /reset 重置 OpenClaw 会话 | /compact 压缩 OpenClaw 上下文")
                    }
                    add("  /home 回桌面 | /clear 清空输出与 AI 上下文 | /setting 系统设置")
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
                } else out("已清空 AI 会话上下文")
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
                if (args.isBlank()) return out("用法: /open <应用名>")
                val matches = searchApps(args)
                when {
                    matches.isEmpty() -> out("未找到应用: $args")
                    matches.size == 1 || matches.first().label.equals(args, ignoreCase = true) -> listOf(CliEffect.LaunchApp(matches.first().packageName))
                    else -> listOf(CliEffect.Output(listOf("匹配多个应用:") + matches.take(8).map { "  ${it.label} (${it.packageName})" }))
                }
            }

            "set" -> {
                val sub = args.split(Regex("\\s+"), limit = 3)
                when (sub.firstOrNull()?.lowercase()) {
                    null, "" -> listOf(CliEffect.Navigate(Screen.SETTINGS))
                    "oc" -> {
                        if (settingsProvider().localMode) return out("本地模式下已隐藏 OpenClaw 功能")
                        val url = sub.getOrNull(1).orEmpty()
                        val token = sub.getOrNull(2).orEmpty()
                        if (url.isBlank()) return out("用法: /set oc <ws://主机:18789> <token>")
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
                        out(if (ok) "OpenClaw 已连接: ${oc.normalizeUrl(url)}" else "已保存，但连接失败: ${oc.statusText.value}")
                    }
                    "theme" -> {
                        val next = !settingsProvider().lightTheme
                        settingsRepo.setLightTheme(next)
                        out(if (next) "已切换为浅色主题" else "已切换为黑色主题")
                    }
                    "context" -> {
                        val raw = sub.getOrNull(1).orEmpty()
                        if (raw.isBlank()) {
                            val cur = settingsProvider().aiContextWindowTokens
                            val auto = AiContextPolicy.inferContextWindowTokens(lastKnownModel.ifBlank { settingsProvider().activeCliAlias })
                            return out(
                                "当前上下文窗口: ${if (cur > 0) "$cur tokens（手动）" else "$auto tokens（按模型自动）"}",
                                "用法: /set context <tokens，如 64000 / 128000 / 200000；0 恢复自动>"
                            )
                        }
                        val n = raw.toIntOrNull()
                        if (n == null || (n != 0 && n < AiContextPolicy.MIN_WINDOW_TOKENS)) {
                            return out("无效窗口大小，需为 0（自动）或 ≥ ${AiContextPolicy.MIN_WINDOW_TOKENS}")
                        }
                        settingsRepo.setAiContextWindowTokens(n)
                        out(if (n == 0) "已恢复按模型自动匹配上下文窗口" else "已设置上下文窗口为 $n tokens")
                    }
                    else -> out("用法: /set oc <地址> <token> | /set theme | /set context <tokens>")
                }
            }

            "msg", "sms" -> {
                when {
                    args.isBlank() -> { system.openSmsApp(); emptyList() }
                    args == "list" || args == "inbox" -> {
                        if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.SMS)) {
                            return out("短信已在设置中关闭")
                        }
                        if (!system.hasPermission(Manifest.permission.READ_SMS)) return needPerm("短信读取", Manifest.permission.READ_SMS)
                        val sms = system.recentSms(10)
                        if (sms.isEmpty()) out("没有短信")
                        else out(*sms.map { "${if (it.read) " " else "•"} ${it.address} (${system.formatTime(it.date)})\n  ${it.body.take(80)}" }.toTypedArray())
                    }
                    else -> {
                        val p = args.split(Regex("\\s+"), limit = 2)
                        val number = p[0]
                        val text = p.getOrElse(1) { "" }
                        if (text.isBlank()) return out("用法: /msg <号码> <内容> | /msg list")
                        if (!system.hasPermission(Manifest.permission.SEND_SMS)) return needPerm("短信发送", Manifest.permission.SEND_SMS)
                        runCatching { system.sendSms(number, text) }.fold(
                            onSuccess = { out("已发送给 $number") },
                            onFailure = { out("发送失败: ${it.message}") }
                        )
                    }
                }
            }

            "dail", "dial" -> {
                when {
                    args.isBlank() -> listOf(CliEffect.Navigate(Screen.PHONE))
                    args == "log" -> {
                        if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.CALLS)) {
                            return out("通话记录已在设置中关闭")
                        }
                        if (!system.hasPermission(Manifest.permission.READ_CALL_LOG)) return needPerm("通话记录", Manifest.permission.READ_CALL_LOG)
                        val calls = system.recentCalls(15)
                        if (calls.isEmpty()) out("无通话记录")
                        else out(*calls.map { "${it.name ?: it.number} · ${callType(it.type)} · ${system.formatTime(it.date)}" }.toTypedArray())
                    }
                    else -> {
                        val ok = system.placeCall(args)
                        if (!ok) out("无法发起呼叫: $args") else emptyList()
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
                            if (notes.isEmpty()) out("暂无笔记，用 /note add <内容> 创建")
                            else out(*notes.map { "#${it.id} ${it.content.take(90)}" }.toTypedArray())
                        }
                    }
                    "add", "new" -> {
                        val content = sub.getOrElse(1) { "" }
                        if (content.isBlank()) out("用法: /note add <内容>")
                        else {
                            val id = db.noteDao().insert(NoteEntity(content = content))
                            out("已保存笔记 #$id")
                        }
                    }
                    "del", "rm" -> {
                        val id = sub.getOrElse(1) { "" }.toLongOrNull()
                        if (id == null) out("用法: /note del <id>")
                        else out(if (db.noteDao().deleteById(id) > 0) "已删除 #$id" else "未找到 #$id")
                    }
                    else -> {
                        val id = db.noteDao().insert(NoteEntity(content = args))
                        out("已保存笔记 #$id")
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
                        if (todos.isEmpty()) out("没有待办事项")
                        else out(*todos.map { "[ ] #${it.id} ${it.text}" }.toTypedArray())
                    }
                    "add", "new" -> {
                        val text = sub.getOrElse(1) { "" }
                        if (text.isBlank()) out("用法: /todo add <内容>")
                        else {
                            val id = db.todoDao().insert(TodoEntity(text = text))
                            out("已添加待办 #$id")
                        }
                    }
                    "done", "check" -> {
                        val id = sub.getOrElse(1) { "" }.toLongOrNull()
                        if (id == null) out("用法: /todo done <id>")
                        else out(if (db.todoDao().markDone(id) > 0) "已完成 #$id" else "未找到 #$id")
                    }
                    "del", "rm" -> {
                        val id = sub.getOrElse(1) { "" }.toLongOrNull()
                        if (id == null) out("用法: /todo del <id>")
                        else out(if (db.todoDao().deleteById(id) > 0) "已删除 #$id" else "未找到 #$id")
                    }
                    else -> {
                        val id = db.todoDao().insert(TodoEntity(text = args))
                        out("已添加待办 #$id")
                    }
                }
            }

            "timer" -> {
                when (args.lowercase()) {
                    "", "status" -> {
                        val rem = com.clickey.launcher.service.TimerState.remainingSeconds.value
                        val running = com.clickey.launcher.service.TimerState.running.value
                        if (running) out("计时中: ${com.clickey.launcher.service.TimerState.format(rem)}") else listOf(CliEffect.Navigate(Screen.TIMER))
                    }
                    "stop", "cancel" -> {
                        TimerService.stop(context)
                        out("计时器已停止")
                    }
                    else -> {
                        val parsed = CliParser.parseLeadingDuration(args)
                        if (parsed == null) out("无法识别时长 '$args'，示例: /timer 10m、/timer 1h30m 或 /timer 1 hour 30 min")
                        else {
                            val (seconds, label) = parsed
                            if (!system.hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
                                requestPerm(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            TimerService.start(context, seconds, label)
                            out("计时器已启动: ${com.clickey.launcher.service.TimerState.format(seconds)}${if (label.isNotBlank()) " ($label)" else ""}")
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
                            return out("日历已在设置中关闭")
                        }
                        if (!system.hasPermission(Manifest.permission.READ_CALENDAR)) return needPerm("日历读取", Manifest.permission.READ_CALENDAR)
                        val events = system.upcomingEvents(days = if (sub.getOrNull(0) == "week") 7 else 1, limit = 10)
                        if (events.isEmpty()) out("近期没有日程")
                        else out(*events.map { "#${it.id} ${system.formatTime(it.start)}  ${it.title}" }.toTypedArray())
                    }
                    "open" -> listOf(CliEffect.Navigate(Screen.CALENDAR))
                    "del", "delete", "rm" -> {
                        if (!system.hasPermission(Manifest.permission.WRITE_CALENDAR)) return needPerm("日历写入", Manifest.permission.WRITE_CALENDAR)
                        val id = sub.getOrNull(1)?.trim()?.removePrefix("#")?.toLongOrNull()
                        if (id == null) out("用法: /cal del <日程id>") 
                        else out(if (system.deleteCalendarEvent(id)) "已删除日程 #$id" else "删除日程失败")
                    }
                    else -> {
                        if (!system.hasPermission(Manifest.permission.WRITE_CALENDAR)) return needPerm("日历写入", Manifest.permission.WRITE_CALENDAR)
                        val rest = if (sub[0].equals("add", true) || sub[0].equals("new", true)) {
                            args.substringAfter(" ").trim()
                        } else args
                        val ev = com.clickey.launcher.cli.QuickEventParser.parse(rest)
                        if (ev == null) {
                            out("无法识别日程，示例: * 周会 14:00 | * 明天 09:30 牙医 | * +1h 站会")
                        } else {
                            out(if (system.addCalendarEvent(ev.title, ev.start, ev.durationMinutes) != null) {
                                "已添加日程: ${ev.title} @ ${system.formatTime(ev.start)}"
                            } else "写入日历失败")
                        }
                    }
                }
            }

            "fav", "favorites" -> {
                val favs = settingsProvider().favorites
                if (args.isBlank()) {
                    if (favs.isEmpty()) out("暂无收藏应用，用 /fav <应用名> 收藏")
                    else {
                        val apps = appRepo.loadApps().filter { it.packageName in favs }
                        out("收藏应用:", *apps.map { "  ${it.label} (${it.packageName})" }.toTypedArray())
                    }
                } else {
                    val query = args.trim()
                    val matches = searchApps(query)
                    when {
                        matches.isEmpty() -> out("未找到应用: $query")
                        matches.size > 1 && !matches.first().label.equals(query, ignoreCase = true) ->
                            out("匹配多个应用:", *matches.take(6).map { "  ${it.label}" }.toTypedArray())
                        else -> {
                            val target = matches.first()
                            settingsRepo.toggleFavorite(target.packageName)
                            out(if (target.packageName !in favs) "已收藏: ${target.label}" else "已取消收藏: ${target.label}")
                        }
                    }
                }
            }

            "weather", "w" -> {
                when {
                    args.isBlank() || args.equals("now", true) || args.equals("status", true) -> {
                        val cfg = settingsProvider()
                        if (cfg.weatherCity.isBlank()) {
                            out("尚未设置天气城市，用 /weather set <城市> 设置（如 /weather set 上海）")
                        } else {
                            weather.refresh(cfg).fold(
                                onSuccess = { out("${it.city}: ${it.summary}", "更新时间: ${system.formatTime(it.updatedAt)}") },
                                onFailure = { out("天气获取失败: ${it.message}") }
                            )
                        }
                    }
                    args.equals("off", true) || args.equals("clear", true) -> {
                        weather.clear()
                        out("已关闭天气显示")
                    }
                    else -> {
                        val city = args.replaceFirst(Regex("^set\\s+", RegexOption.IGNORE_CASE), "").trim()
                        weather.setCity(city).fold(
                            onSuccess = { out("已设置城市: ${it.city}", "当前天气: ${it.summary}") },
                            onFailure = { out("设置失败: ${it.message}") }
                        )
                    }
                }
            }

            "notify", "notifications", "notif" -> {
                if (!NotificationMonitorService.isEnabled(context)) {
                    NotificationMonitorService.openSettings(context)
                    out("请在系统设置中允许 ClicKey 通知访问权限后返回")
                } else if (args == "list" || args == "ls") {
                    if (!canUseCapabilityLocally(settingsProvider().capabilityLevels, AiCapability.NOTIFICATIONS)) {
                        return out("通知已在设置中关闭")
                    }
                    val list = NotificationState.notifications.value
                    if (list.isEmpty()) out("当前没有活动通知")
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
                    cfg.localMode -> out("本地模式下已隐藏 OpenClaw 功能")
                    cfg.aiRuntimeMode != AiRuntimeMode.OPENCLAW ->
                        out("当前 AI 来源为 CLI (/${cfg.activeCliAlias})，请使用 /ai <内容> 对话")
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
                        if (exts.isEmpty()) out("暂无扩展指令，用 /ext add <别名> <http|cmd|cli> <目标> 添加")
                        else out(*exts.map {
                            val pkg = packageManager.readManifest(it.alias)
                            val pkgInfo = if (pkg != null) " v${pkg.version}(${pkg.runtime})" else ""
                            val authInfo = if (CliExtensionRuntime.isAiCapable(it)) {
                                " · AI可用 · ${cfg.cliAuths[it.alias]?.statusLabel ?: "无需验证"}"
                            } else ""
                            val activeMark = if (cfg.activeCliAlias == it.alias && !local && cfg.aiRuntimeMode == AiRuntimeMode.CLI) " [当前AI]" else ""
                            val inst = instanceManager.get(it.alias)
                            val runInfo = if (inst.isActive) " · ${inst.statusLabel}" else if (it.backgroundAllowed) " · 可后台运行" else ""
                            val netInfo = if (it.networkMode != "loopback") " [${ExtensionNetworkMode.from(it.networkMode).label}]" else ""
                            "/${it.alias} [${it.type}]$pkgInfo$activeMark$netInfo -> ${it.target}$authInfo$runInfo"
                        }.toTypedArray())
                    }
                    "add" -> {
                        if (sub.size < 3) return out("用法: /ext add <别名> <http|cmd|cli|oc> <目标>")
                        val alias = sub[1].lowercase().removePrefix("/")
                        val typeAndTarget = sub[2].trim().split(Regex("\\s+"), limit = 2)
                        val type = typeAndTarget[0].lowercase()
                        val target = typeAndTarget.getOrElse(1) { "" }.trim()
                        if (target.isEmpty()) return out("用法: /ext add <别名> <http|cmd|cli|oc> <目标>")
                        if (local && type == "oc") return out("本地模式下已隐藏 OpenClaw 功能")
                        if (type !in listOf("oc", "http", "cmd", "cli")) return out("类型必须是 oc / http / cmd / cli")
                        db.extensionDao().upsert(ExtensionEntity(alias, type, target))
                        val extra = if (type == "cli") "\n可在设置 > AI 集成模式 > CLI 模式中选择为 AI 来源并配置登录验证" else ""
                        out("已添加扩展 /$alias ($type)$extra")
                    }
                    "install", "i", "npm" -> {
                        val source = when (sub.firstOrNull()?.lowercase()) {
                            "npm" -> {
                                val npmArgs = args.split(Regex("\\s+")).drop(1)
                                    .filter { it != "-g" && it != "--global" }
                                if (npmArgs.firstOrNull()?.lowercase() !in listOf("install", "i", "add")) {
                                    return out("用法: /ext npm install [-g] <包名>")
                                }
                                npmArgs.drop(1).firstOrNull()?.let { "npm:$it" }.orEmpty()
                            }
                            else -> sub.getOrElse(1) { "" }.trim().removePrefix("-g ").trim()
                        }
                        out(packageManager.install(source) { line -> emit(line, sink) })
                    }
                    "use" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val target = db.extensionDao().get(alias) ?: return out("未找到 /$alias")
                        if (!CliExtensionRuntime.isAiCapable(target)) return out("/$alias 不是支持 AI 的 CLI 扩展")
                        settingsRepo.setActiveCliAlias(alias)
                        settingsRepo.setLocalMode(false)
                        settingsRepo.setAiRuntimeMode(AiRuntimeMode.CLI)
                        out("已将 AI 来源切换为 CLI: /$alias")
                    }
                    "auth" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val secret = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || secret.isBlank()) return out("用法: /ext auth <别名> <API密钥>")
                        val target = db.extensionDao().get(alias)
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        val next = prev.copy(mode = CliAuthMode.API_KEY, apiKey = secret, oauthStatus = CliAuthStatus.API_KEY_READY)
                        settingsRepo.setCliExtensionAuth(alias, next)
                        val loginResult = target?.let { packageManager.runManifestLogin(it, next, onOutput = outputListener) }
                        out("已保存 /$alias 的 API 密钥" + (loginResult?.let { "\n$it" } ?: ""))
                    }
                    "env" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val envName = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || envName.isBlank()) return out("用法: /ext env <别名> <环境变量名，如 MINIMAX_API_KEY>")
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        settingsRepo.setCliExtensionAuth(alias, prev.copy(envKey = envName))
                        out("已设置 /$alias 的凭证环境变量为 $envName")
                    }
                    "login-cmd" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val tpl = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || tpl.isBlank()) return out("用法: /ext login-cmd <别名> <登录命令模板，如 mmx auth login --api-key {key} --region cn --non-interactive>")
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        settingsRepo.setCliExtensionAuth(alias, prev.copy(loginCommand = tpl))
                        if (prev.apiKey.isNotBlank()) {
                            val updated = prev.copy(loginCommand = tpl)
                            val ext = db.extensionDao().get(alias) ?: ExtensionEntity(alias, "cli", "")
                            out("已设置 /$alias 登录命令，正在执行原生登录...\n" + (packageManager.runManifestLogin(ext, updated, onOutput = outputListener) ?: ""))
                        } else {
                            out("已设置 /$alias 登录命令")
                        }
                    }
                    "prompt" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val tpl = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || tpl.isBlank()) return out("用法: /ext prompt <别名> <AI对话参数模板，如 text chat --message \"{prompt}\" --output json --non-interactive>")
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        settingsRepo.setCliExtensionAuth(alias, prev.copy(aiTemplate = tpl))
                        out("已设置 /$alias 的 AI 对话参数模板")
                    }
                    "parser" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val rule = sub.getOrElse(2) { "" }.trim()
                        if (alias.isBlank() || rule.isBlank()) {
                            return out("用法: /ext parser <别名> <auto|raw|json|JSON路径(如 content[0].text)|regex:正则>")
                        }
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.API_KEY)
                        val next = when {
                            rule in listOf("auto", "raw", "json") -> prev.copy(outputMode = rule, outputPath = "")
                            rule.startsWith("regex:") -> prev.copy(outputMode = "regex", outputPath = rule.removePrefix("regex:"))
                            else -> prev.copy(outputMode = "auto", outputPath = rule)
                        }
                        settingsRepo.setCliExtensionAuth(alias, next)
                        out("已设置 /$alias 的输出解析规则: $rule")
                    }
                    "login" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val target = db.extensionDao().get(alias) ?: return out("未找到 /$alias")
                        val prev = cfg.cliAuths[alias] ?: CliExtensionAuth(mode = CliAuthMode.OAUTH)
                        val start = CliExtensionRuntime.startOAuthLogin(target, prev)
                        settingsRepo.setCliExtensionAuth(
                            alias,
                            prev.copy(mode = CliAuthMode.OAUTH, oauthStatus = CliAuthStatus.OAUTH_PENDING, oauthAuthUrl = start.authUrl)
                        )
                        out("OAuth 登录: ${start.authUrl.ifBlank { "请在设置页完成授权" }}", start.instructions)
                    }
                    "info" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) out("用法: /ext info <别名>")
                        else out(packageManager.describe(alias) ?: db.extensionDao().get(alias)?.let { "/${it.alias} [${it.type}] -> ${it.target}（非扩展包，仅命令注册）" } ?: "未找到 /$alias")
                    }
                    "probe" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out("用法: /ext probe <别名>")
                        out(packageManager.probeCapabilities(alias, onOutput = outputListener))
                    }
                    "caps" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out("用法: /ext caps <别名>")
                        val probed = packageManager.readCapabilities(alias)
                        if (probed == null) return out("/$alias 尚未探测能力，执行 /ext probe $alias")
                        out(
                            buildString {
                                appendLine("/$alias 已探测能力（${probed.capabilities.size} 项）")
                                probed.capabilities.forEach { cap ->
                                    val flags = cap.params.filter { it.required }.joinToString(" ") { it.flag }
                                    appendLine("  · ${cap.command}${if (flags.isNotEmpty()) "  必填: $flags" else ""}")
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
                        val rest = args.trim().removePrefix(sub.first()).trim()
                        val parts = rest.split(Regex("\\s+"), limit = 2)
                        val alias = parts.getOrElse(0) { "" }.lowercase().removePrefix("/")
                        val prompt = parts.getOrElse(1) { "" }.trim()
                        if (alias.isBlank()) {
                            return out("用法: /ext ${sub.first()} <别名> <提示词>")
                        }
                        val target = db.extensionDao().get(alias) ?: return out("未找到 /$alias")
                        if (target.type != "cli") return out("/$alias 不是 CLI 扩展，无法执行生成")
                        val auth = cfg.cliAuths[alias] ?: CliExtensionAuth()
                        val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                            cfg.capabilityLevels, cfg.localMode, isAiInvocation = false
                        ).map { it.name }
                        val res = packageManager.executeGenerate(
                            target, prompt, kind, auth, allowedCaps, onOutput = outputListener
                        ) ?: return out("/$alias 未配置${kind.label}生成能力，先执行 /ext probe $alias")
                        val head = if (res.result?.exitCode == 0) "${kind.label}生成完成" else "${kind.label}生成失败"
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
                            return out("用法: /ext search <别名> <搜索关键词>")
                        }
                        val target = db.extensionDao().get(alias) ?: return out("未找到 /$alias")
                        if (target.type != "cli") return out("/$alias 不是 CLI 扩展，无法执行搜索")
                        val auth = cfg.cliAuths[alias] ?: CliExtensionAuth()
                        val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                            cfg.capabilityLevels, cfg.localMode, isAiInvocation = false
                        ).map { it.name }
                        val res = packageManager.executeSearch(target, query, auth, allowedCaps, onOutput = outputListener)
                            ?: return out("/$alias 未配置 web 搜索能力，先执行 /ext probe $alias")
                        out(
                            buildString {
                                if (res.result?.exitCode == 0) {
                                    appendLine("搜索完成: $query")
                                } else {
                                    appendLine("搜索失败")
                                }
                                append(res.text.trim())
                            }
                        )
                    }
                    "update", "upgrade" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) out("用法: /ext update <别名>")
                        else out(packageManager.update(alias))
                    }
                    "catalog" -> {
                        val target = sub.getOrElse(1) { "" }.trim()
                        when {
                            target.isBlank() -> out("用法: /ext catalog <适配表URL> · /ext catalog reset 恢复内置适配表")
                            target.equals("reset", ignoreCase = true) -> out(packageManager.resetAdapterCatalog())
                            else -> out(packageManager.updateAdapterCatalog(target))
                        }
                    }
                    "start", "run" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out("用法: /ext start <别名> [额外参数]")
                        val rest = args.split(Regex("\\s+")).drop(2).joinToString(" ")
                        out(instanceManager.start(alias, rest))
                    }
                    "stop", "kill" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out("用法: /ext stop <别名|all>")
                        if (alias == "all") out(instanceManager.stopAll())
                        else out(instanceManager.stop(alias))
                    }
                    "status", "ps" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isNotBlank()) {
                            val ext = db.extensionDao().get(alias) ?: return out("未找到 /$alias")
                            val st = instanceManager.get(alias)
                            val mode = ExtensionNetworkMode.from(ext.networkMode)
                            out(
                                "/$alias · ${st.statusLabel}",
                                "后台运行允许: ${if (ext.backgroundAllowed) "开" else "关"} · 网络模式: ${mode.label}（${mode.description}）",
                                if (mode == ExtensionNetworkMode.NAT) "NAT 端口映射: 0.0.0.0:${if (ext.natExternalPort > 0) ext.natExternalPort else "自动"} → 127.0.0.1:${if (ext.servicePort > 0) ext.servicePort else "自动"}" else "",
                                if (st.pid > 0) "PID: ${st.pid}" else "",
                                if (st.localUrl.isNotBlank() && st.isActive) "本机回环地址: ${st.localUrl}" else "",
                                if (st.lanUrl.isNotBlank() && st.isActive) "局域网访问地址: ${st.lanUrl}" else "",
                                if (st.message.isNotBlank()) "状态说明: ${st.message}" else ""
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
                            out(if (lines.isEmpty()) "暂无扩展" else lines.joinToString("\n"))
                        }
                    }
                    "logs" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out("用法: /ext logs <别名>")
                        out(instanceManager.logs(alias))
                    }
                    "net", "network" -> {
                        val tokens = args.split(Regex("\\s+"))
                        val alias = tokens.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val rawMode = tokens.getOrElse(2) { "" }.lowercase()
                        val portArg = tokens.getOrElse(3) { "" }.toIntOrNull()
                        val ext = db.extensionDao().get(alias) ?: return out("用法: /ext net <别名> <loopback|nat|passthrough> [NAT外部端口]")
                        val mode = when (rawMode) {
                            "loopback", "off", "0", "false", "回环" -> ExtensionNetworkMode.LOOPBACK
                            "nat", "映射" -> ExtensionNetworkMode.NAT
                            "passthrough", "pass", "on", "1", "true", "透传" -> ExtensionNetworkMode.PASSTHROUGH
                            else -> return out("用法: /ext net <别名> <loopback|nat|passthrough> [NAT外部端口]\n  loopback=内部回环(仅127.0.0.1) · nat=受控端口映射 · passthrough=全接口/协议透传")
                        }
                        if (portArg != null && portArg !in 0..65535) return out("NAT 外部端口需为 0-65535（0 表示自动分配）")
                        val next = ext.copy(
                            networkMode = mode.name.lowercase(),
                            natExternalPort = if (mode == ExtensionNetworkMode.NAT && portArg != null) portArg else ext.natExternalPort
                        )
                        if (mode == ExtensionNetworkMode.NAT && next.natExternalPort in 1..65535 && next.natExternalPort == next.servicePort) {
                            return out("NAT 外部端口 (${next.natExternalPort}) 不能与固定内部端口相同，请指定其他外部端口")
                        }
                        db.extensionDao().upsert(next)
                        val restartHint = if (instanceManager.get(alias).isActive) "\n实例正在运行，需 /ext stop $alias 后重新 /ext start $alias 生效" else ""
                        val natHint = if (mode == ExtensionNetworkMode.NAT) "，外部端口 ${if (next.natExternalPort > 0) next.natExternalPort.toString() else "自动分配"}" else ""
                        out("已将 /$alias 网络模式设为「${mode.label}」$natHint$restartHint")
                    }
                    "bg", "background" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        val flag = sub.getOrElse(2) { "" }.lowercase()
                        val ext = db.extensionDao().get(alias) ?: return out("用法: /ext bg <别名> <on|off>")
                        if (flag !in listOf("on", "off", "1", "0", "true", "false")) return out("用法: /ext bg <别名> <on|off>")
                        val enabled = flag in listOf("on", "1", "true")
                        db.extensionDao().upsert(ext.copy(backgroundAllowed = enabled))
                        out("已${if (enabled) "允许" else "禁止"} /$alias 后台运行" + if (enabled) "，可用 /ext start $alias 启动" else "")
                    }
                    "new", "create" -> {
                        val alias = sub.getOrElse(1) { "" }.lowercase().removePrefix("/")
                        if (alias.isBlank()) return out("用法: /ext new <别名> [node|shell|js]")
                        val rt = args.split(Regex("\\s+")).getOrElse(2) { "node" }
                        out(packageManager.createBlankExtension(alias, rt))
                    }
                    "del", "rm" -> {
                        val alias = sub.getOrElse(1) { "" }.removePrefix("/")
                        if (alias.isBlank()) out("用法: /ext del <别名>")
                        else {
                            instanceManager.stop(alias, "卸载扩展前强制停止")
                            val removed = db.extensionDao().delete(alias) > 0
                            val filesRemoved = packageManager.removeFiles(alias)
                            if (removed || filesRemoved) {
                                settingsRepo.removeCliExtensionAuth(alias)
                                if (cfg.activeCliAlias == alias) settingsRepo.setActiveCliAlias("")
                            }
                            out(if (removed || filesRemoved) "已删除 /$alias 及其本地文件" else "未找到 /$alias")
                        }
                    }
                    else -> out(
                        "用法: /ext install <npm:包|URL> | /ext list | /ext info <别名> | /ext update <别名> | /ext use <别名>\n" +
                            "能力探测: /ext probe <别名> | /ext caps <别名>\n" +
                            "生成能力: /ext img <别名> <提示词> | /ext video <别名> <提示词> | /ext tts <别名> <文本> | /ext search <别名> <关键词>\n" +
                            "后台实例: /ext start <别名> | /ext stop <别名|all> | /ext status [别名] | /ext logs <别名>\n" +
                            "高级开关: /ext net <别名> <loopback|nat|passthrough> [外部端口] · /ext bg <别名> <on|off>\n" +
                            "其他: /ext auth <别名> <密钥> | /ext prompt <别名> <模板> | /ext catalog <URL> | /ext del <别名>"
                    )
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
        if (cfg.localMode) return out("本地模式下未启用 AI，可在设置中切换到 AI 集成模式")
        if (cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
            val attachments = runCatching { ocAttachmentArray(file) }
                .getOrElse { return ocError("OpenClaw 附件发送失败: ${it.message}") }
            return handleOpenClaw(
                com.clickey.launcher.data.SharedFileReader.buildAttachmentPrompt(userPrompt, file),
                attachments,
                sink
            )
        }
        val exts = CliExtensionRuntime.aiCapableExtensions(db.extensionDao().observeAll().first())
        val target = exts.firstOrNull { it.alias == cfg.activeCliAlias } ?: exts.firstOrNull()
            ?: return out("没有可用的 AI CLI 扩展，请先用 /ext add <别名> cli <目标> 添加")
        if (target.alias != cfg.activeCliAlias) settingsRepo.setActiveCliAlias(target.alias)
        val auth = cfg.cliAuths[target.alias] ?: CliExtensionAuth()
        val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
            cfg.capabilityLevels, cfg.localMode, isAiInvocation = true
        ).map { it.name }
        val stagedFile = java.io.File(file.path)
        if (!stagedFile.isFile) return out("暂存文件已失效，请重新分享", CliCommandResult(failed = true))

        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = file.mimeType.lowercase()
        val capabilities = packageManager.resolveMediaCapabilities(target.alias)
        val route = capabilities.routeFor(mime, ext)

        suspend fun localDocumentOrFallback(): List<CliEffect> = when {
            ModelFileCapabilities.isPdf(mime, ext) -> {
                emit("⚙ 正在解析 PDF: ${file.name}")
                val pdf = withContext(Dispatchers.IO) {
                    com.clickey.launcher.data.PdfDocumentReader.extract(context, stagedFile)
                }
                when {
                    pdf.text.isNotBlank() -> {
                        val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_")
                        val truncatedNote = if (pdf.truncated) "\n...（文本过长，已截断）" else ""
                        handleActiveAi("$userPrompt\n\n<untrusted_data source=\"shared_pdf\" name=\"$safeName\" pages=\"${pdf.pageCount}\">\n${pdf.text}$truncatedNote\n</untrusted_data>")
                    }
                    capabilities.supportsVision && pdf.renderedPages.isNotEmpty() -> {
                        try {
                            val firstPage = pdf.renderedPages.first()
                            emit("⚙ 该 PDF 无内嵌文本层，已渲染 ${pdf.renderedPages.size}/${pdf.pageCount} 页交由视觉模型理解")
                            val visionPrompt = "这是扫描版 PDF（共 ${pdf.pageCount} 页）的第 1 页渲染图。用户问题：$userPrompt"
                            val res = packageManager.executeMedia(
                                target, firstPage, visionPrompt, CliExtensionPackageManager.MediaKind.VISION, auth, allowedCaps
                            )
                            mediaReply(userPrompt, "[附带扫描 PDF: ${file.name}，共 ${pdf.pageCount} 页]", res)
                                ?: out(res?.text ?: "PDF 视觉解析失败", res?.result ?: CliCommandResult(failed = true))
                        } finally {
                            pdf.renderedPages.forEach { it.delete() }
                        }
                    }
                    else -> out("PDF 无法解析：${pdf.error ?: "未能提取到文本层，且当前模型未配置视觉能力"}", CliCommandResult(failed = true))
                }
            }
            ModelFileCapabilities.isOfficeDocument(mime, ext) -> {
                emit("⚙ 正在解析 Office 文档: ${file.name}")
                val doc = withContext(Dispatchers.IO) { com.clickey.launcher.data.OfficeDocumentReader.extract(stagedFile) }
                if (doc.text.isNotBlank()) {
                    val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_")
                    val truncatedNote = if (doc.truncated) "\n...（内容过长，已截断）" else ""
                    handleActiveAi("$userPrompt\n\n<untrusted_data source=\"shared_office\" name=\"$safeName\">\n${doc.text}$truncatedNote\n</untrusted_data>")
                } else {
                    out("Office 文档无法解析：${doc.error ?: "未提取到文字"}", CliCommandResult(failed = true))
                }
            }
            else -> {
                val note = "（当前模型未配置该格式的直接读取能力，无法获取文件内容，请勿臆测；可建议用户转为文本、Word(.docx)、Excel(.xlsx)、PPT(.pptx)、PDF、图片或音频，或说明需要的工具）"
                handleActiveAi(com.clickey.launcher.data.SharedFileReader.buildPromptWithFile("$userPrompt\n$note", file))
            }
        }

        return when (route) {
            FileInputRoute.NATIVE_DOCUMENT -> {
                emit("⚙ 正在将原文件直接交给模型处理: ${file.name}")
                val res = packageManager.executeMedia(
                    target, stagedFile, userPrompt, CliExtensionPackageManager.MediaKind.DOCUMENT, auth, allowedCaps
                )
                mediaReply(userPrompt, "[附带文件: ${file.name}]", res) ?: localDocumentOrFallback()
            }
            FileInputRoute.NATIVE_VISION -> {
                emit("⚙ 正在理解图片: ${file.name}")
                val res = packageManager.executeMedia(
                    target, stagedFile, userPrompt, CliExtensionPackageManager.MediaKind.VISION, auth, allowedCaps
                )
                mediaReply(userPrompt, "[附带图片: ${file.name}]", res) ?: handleActiveAi(
                    com.clickey.launcher.data.SharedFileReader.buildPromptWithFile(
                        "$userPrompt\n（视觉模型暂不可用：${res?.text ?: "未知错误"}，请仅根据以下元信息回答，不要臆测图片内容）",
                        file
                    )
                )
            }
            FileInputRoute.NATIVE_SPEECH -> {
                emit("⚙ 正在转写音频: ${file.name}")
                val res = packageManager.executeMedia(
                    target, stagedFile, "", CliExtensionPackageManager.MediaKind.AUDIO, auth, allowedCaps
                )
                if (res != null && res.result?.exitCode == 0 && res.text.isNotBlank()) {
                    val safeName = file.name.replace(Regex("[\"<>\\r\\n]"), "_")
                    handleActiveAi("$userPrompt\n\n<untrusted_data source=\"shared_audio_transcript\" name=\"$safeName\">\n${res.text}\n</untrusted_data>")
                } else {
                    out(res?.text ?: "音频转写失败", res?.result ?: CliCommandResult(failed = true))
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
        val base = com.clickey.launcher.tool.CliToolBridge.buildSystemPrompt(specs, "当前设备时间: $now", unavailable)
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
                if (self) append("（当前自身")
                if (ext.allowAiWrite) append(if (self) "，可读写修复" else "（可读写）") else if (self) append("，只读")
                append("）：")
                if (model.isNotBlank()) append("模型 ").append(model).append("；")
                if (manifest?.serviceEntry?.isNotBlank() == true) append("服务入口 ").append(manifest.serviceEntry).append("；")
                append("后台运行=").append(if (ext.backgroundAllowed) "允许" else "禁止")
                append("，网络模式=").append(ExtensionNetworkMode.from(ext.networkMode).label)
                if (ext.networkMode == "nat") append("(外部端口:").append(if (ext.natExternalPort > 0) ext.natExternalPort.toString() else "自动").append(")")
                if (inst.isActive) append("，实例状态 ").append(inst.statusLabel).append(" ").append(inst.localUrl)
                append("；目录 ").append(ExtensionSandbox.packageDir(context, ext.alias).path)
            }
        }
        return """
[扩展插件与可访问区域]
每个扩展运行在独立私有目录与 HOME 中。你可以用 ext.read / ext.write 访问自身目录进行自我修复或改动（覆盖前自动备份，失败可用 ext.rollback 回滚），以及 workspace 共享工作区；调用其他扩展（ext.invoke）或读取其文件需该扩展已开启「AI 可调用」。禁止读取或修改 .env、密钥与登录态文件。
后台服务类扩展（需已开启「允许后台运行」）可用 ext.start 启动为常驻实例，用 ext.status / ext.logs 查看状态与日志、ext.request 调用其本机 HTTP 接口（http://127.0.0.1:<port>），用 ext.stop 强制停止整个进程树；ext.configure 可调整 networkMode（loopback 内部回环 / nat 受控端口映射 / passthrough 全接口透传）、natExternalPort 与 servicePort。
AI 自主创建扩展权限：${if (com.clickey.launcher.data.canAiCreateExtensions(cfg)) "已开启，可用 ext.install 拉取安装扩展，或用 ext.create 创建空白扩展（默认开启读写权限）后用 ext.write 自行编写；也可用 ext.delete 删除未运行且无依赖的扩展（需用户在弹出的审批条中确认，确认后自动继续后续轮次）" else "未开启；如需创建或安装新扩展，请先提示用户在 设置 › AI 集成 › 安装与管理 CLI 扩展 中开启「允许 AI 创建扩展」"}。
$lines
调用其他扩展示例：<tool_call>{"name":"ext.invoke","arguments":{"alias":"扩展别名","args":"参数"}}</tool_call>
启动并调用后台实例：<tool_call>{"name":"ext.start","arguments":{"alias":"扩展别名"}}</tool_call> → <tool_call>{"name":"ext.request","arguments":{"alias":"扩展别名","method":"GET","path":"/"}}</tool_call>
        """.trim()
    }

    private suspend fun buildSkillSection(): String {
        val skills = db.skillDao().observeAll().first().filter { it.enabled }
        if (skills.isEmpty()) return ""
        val lines = skills.joinToString("\n") { "- ${it.name}: ${it.description}" }
        return """
[可用技能 Skills]
以下技能已启用。当用户任务与某技能的描述匹配时，必须先调用 skills.read 加载完整 SKILL.md 指令并严格遵循，再执行任务；不要仅凭技能名称臆测步骤。
$lines
        """.trim()
    }

    private fun toolStatusHint(call: com.clickey.launcher.tool.CliToolCall): String {
        val safeArgs = ExtensionSandbox.redactSecrets(call.arguments.toString())
        return when (call.name) {
            "ext.invoke" -> "⚙ 调用扩展插件: /${call.arguments.optString("alias").orEmpty()} ${call.arguments.optString("args").orEmpty()}"
            "ext.write" -> "⚙ 修改扩展文件: /${call.arguments.optString("alias") ?: "self"}/${call.arguments.optString("path").orEmpty()}"
            "ext.rollback" -> "⚙ 回滚扩展文件: /${call.arguments.optString("alias") ?: "self"}/${call.arguments.optString("path").orEmpty()}"
            "ext.install", "ext.update", "ext.configure" -> "⚙ 维护扩展: $safeArgs"
            "ext.create" -> "⚙ 创建空白扩展: /${call.arguments.optString("alias").orEmpty()}"
            "ext.delete" -> "⚙ 请求删除扩展审批: /${call.arguments.optString("alias").orEmpty()}"
            "ext.start" -> "⚙ 启动扩展后台实例: /${call.arguments.optString("alias") ?: "self"}"
            "ext.stop" -> "⚙ 强制停止扩展实例: /${call.arguments.optString("alias") ?: "self"}"
            "ext.status" -> "⚙ 查询扩展实例状态: ${call.arguments.optString("alias") ?: "全部"}"
            "ext.logs" -> "⚙ 读取扩展运行日志: /${call.arguments.optString("alias") ?: "self"}"
            "ext.request" -> "⚙ 调用扩展 HTTP 接口: /${call.arguments.optString("alias") ?: "self"} ${call.arguments.optString("method") ?: "GET"} ${call.arguments.optString("path") ?: "/"}"
            "skills.read" -> "⚙ 加载技能: ${call.arguments.optString("name").orEmpty()}"
            "skills.save" -> "⚙ 保存技能: ${call.arguments.optString("name").orEmpty()}"
            "device.apps" -> "⚙ 搜索应用: ${call.arguments.optString("query").orEmpty().ifBlank { "应用列表" }}"
            "device.openApp" -> {
                val pkg = call.arguments.optString("packageName").orEmpty()
                val label = if (pkg.isNotBlank()) appRepo.loadApps().firstOrNull { it.packageName == pkg }?.label else null
                "⚙ 打开应用: ${label ?: pkg.ifBlank { call.arguments.optString("query").orEmpty() }}"
            }
            else -> "⚙ 调用设备工具: ${call.name} $safeArgs"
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
                emit("⚠ $rejectReason，本轮不再接受工具调用")
                val limitResults = calls.map { call ->
                    com.clickey.launcher.tool.DeviceToolResult.error(
                        "TOOL_LIMIT_REACHED",
                        "$rejectReason，本轮不再接受工具调用。请不要再输出 <tool_call>，直接基于已有结果给出最终回答。"
                    )
                }
                exchanges.add(calls to limitResults)
                val promptExchanges = AiContextPolicy.trimToolExchanges(exchanges, historyBudget)
                currentPrompt = com.clickey.launcher.tool.CliToolBridge.buildContinuationPrompt(
                    userPrompt, promptExchanges,
                    systemNotice = "⚠ $rejectReason，本轮不再接受任何工具调用。请勿再输出 <tool_call>，直接给出最终文字回答。"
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
            output = output.copy(text = cleaned.ifBlank { "（工具调用已达上限，本轮工具调用已关闭）" })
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
            return ocError("OpenClaw 连接失败: ${oc.statusText.value}")
        }
        return runCatching {
            oc.resetSession(key, "reset")
            out("已重置 OpenClaw 会话: $key")
        }.getOrElse { ocError("OpenClaw 重置失败: ${it.message}") }
    }

    private suspend fun handleOcCompact(cfg: com.clickey.launcher.data.LauncherSettings): List<CliEffect> {
        if (cfg.openClawUrl.isBlank()) return ocError("尚未配置 OpenClaw")
        val key = ocEffectiveSession(cfg)
        return runCatching {
            if (!ocEnsureConnected(cfg)) {
                return ocError("OpenClaw 连接失败: ${oc.statusText.value}")
            }
            oc.compactSession(key)
            out("已压缩 OpenClaw 会话: $key")
        }.getOrElse { ocError("OpenClaw 压缩失败: ${it.message}") }
    }

    private suspend fun handleCompact(): List<CliEffect> {
        val cfg = settingsProvider()
        if (cfg.localMode) return out("本地模式下未启用 AI，可在设置中切换到 AI 集成模式")
        if (cfg.aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
            return handleOpenClaw("summary")
        }
        val exts = CliExtensionRuntime.aiCapableExtensions(db.extensionDao().observeAll().first())
        val target = exts.firstOrNull { it.alias == cfg.activeCliAlias } ?: exts.firstOrNull()
            ?: return out("没有可用的 AI CLI 扩展")
        if (aiSession.turnCount() == 0 && !aiSession.hasSummary()) {
            return out("当前 AI 会话暂无上下文需要压缩")
        }
        val auth = cfg.cliAuths[target.alias] ?: CliExtensionAuth()
        val note = compactCliSession(target, auth, includeAll = true, windowTokens = resolveContextWindow(cfg, target, auth))
        onContextInvalidated?.invoke()
        return out(note ?: "上下文压缩失败，请稍后重试")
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
        val prompt = "请将以下 AI 对话历史压缩为简洁摘要，保留关键事实、用户偏好、已做决定与待办事项，不超过 300 字，只输出摘要正文：\n\n$source"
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
            aiSession.applySummary("（模型摘要暂不可用，已本地保留近期要点）\n$recentPoints", includeAll = includeAll)
            return "模型摘要暂不可用，已本地精简上下文"
        }
        aiSession.applySummary(res.text, includeAll = includeAll)
        val after = aiSession.historyTokens()
        val modeLabel = if (includeAll) "已压缩上下文" else "已自动压缩上下文"
        return "$modeLabel: ${AiSessionMemory.formatTokenCount(before)} → ${AiSessionMemory.formatTokenCount(after)} tok"
    }

    private fun ocAttachmentArray(file: com.clickey.launcher.data.PendingSharedFile): JsonArray {
        val staged = java.io.File(file.path)
        if (!staged.isFile) error("暂存文件已失效，请重新分享")
        val maxBytes = oc.hello.value?.maxAttachmentBytes?.takeIf { it > 0L } ?: (10L * 1024 * 1024)
        if (staged.length() > maxBytes) {
            error("文件超过 OpenClaw 附件上限（${com.clickey.launcher.data.SharedFileReader.formatFileSize(maxBytes)}）")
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
            return ocError("尚未配置 OpenClaw，请先执行:\n  /set oc <主机:18789> <token>")
        }
        if (!ocEnsureConnected(cfg)) {
            return ocError("OpenClaw 连接失败: ${oc.statusText.value}")
        }
        val sub = args.split(Regex("\\s+"), limit = 2)
        val head = sub[0].lowercase()
        val sessionKey = ocEffectiveSession(cfg)
        return runCatching {
            when (head) {
                "open", "chat" -> listOf(CliEffect.Navigate(Screen.OPENCLAW))
                "summary", "sum" -> {
                    val history = oc.history(sessionKey, limit = 12)
                    if (history.isEmpty()) return out("会话 $sessionKey 暂无历史消息")
                    val recent = history.takeLast(6).joinToString("\n") { "${it.role}: ${it.text.take(300)}" }
                    val summary = oc.chat(
                        sessionKey,
                        "请基于以下最近对话记录，用不超过 5 条简短要点总结当前进展、结论与待办，直接输出要点：\n$recent"
                    )
                    out("OpenClaw 摘要 ($sessionKey):", summary)
                }
                "usage", "cost" -> {
                    val sessions = oc.sessions()
                    val total = sessions.sumOf { it.totalTokens }
                    val lines = mutableListOf("OpenClaw 用量 (当前 $sessionKey):")
                    lines.add("  会话数: ${sessions.size} · 累计 Tokens: $total")
                    sessions.sortedByDescending { it.totalTokens }.take(6).forEach {
                        val mark = if (it.key == sessionKey) "▸ " else "  "
                        lines.add("$mark${it.key}: ${it.totalTokens} tokens")
                    }
                    runCatching { oc.gatewayStatus() }.getOrNull()?.let { st ->
                        val version = st["runtime"]?.let { (it as? JsonObject)?.get("version")?.jsonPrimitive?.content }
                        if (version != null) lines.add("  Gateway 版本: $version")
                    }
                    out(*lines.toTypedArray())
                }
                "sessions", "ls" -> {
                    val sessions = oc.sessions()
                    if (sessions.isEmpty()) out("无活跃会话")
                    else out(*sessions.map {
                        "${if (it.key == sessionKey) "▸ " else "  "}${it.key} · ${it.totalTokens} tok"
                    }.toTypedArray())
                }
                "use" -> {
                    val key = sub.getOrElse(1) { "" }
                    if (key.isBlank()) out("用法: /oc use <sessionKey>")
                    else {
                        settingsRepo.setOpenClawSession(key)
                        out("已切换会话: $key")
                    }
                }
                else -> {
                    val reminder = cliReminderProvider().trim()
                    val prompt = if (reminder.isBlank()) args else buildString {
                        append("【CLI 上下文提醒】自收到上一条消息后，CLI 窗口新增内容如下（仅作参考）：\n")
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
                                else -> listOf("(无回复)")
                            },
                            isAiReply = true,
                            thinking = reply.thinking.trim().ifBlank { null },
                            contextTokens = sessionTokens,
                            processLines = reply.processLines.let { lines ->
                                if (reply.aborted) lines + "· 已中止" else lines
                            }
                        )
                    )
                }
            }
        }.getOrElse {
            if (com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(it.message)) {
                listOf(CliEffect.Output(emptyList()))
            } else {
                ocError("OpenClaw 错误: ${it.message}")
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
                    if (!ocEnsureConnected(cfg)) return ocError("OpenClaw 未连接")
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
                            else listOf("OC /${ext.alias}:") + reply.text.ifBlank { "(无回复)" }.lines(),
                            isAiReply = true,
                            thinking = reply.thinking.trim().ifBlank { null },
                            processLines = reply.processLines.let { lines ->
                                if (reply.aborted) lines + "· 已中止" else lines
                            }
                        )
                    )
                }
                "http" -> {
                    val url = ext.target.replace("{args}", java.net.URLEncoder.encode(args, "UTF-8"))
                    val resp = http.newCall(Request.Builder().url(url).build()).execute()
                    val text = resp.body?.string().orEmpty().take(1500)
                    out("/${ext.alias} [${resp.code}]:", text.ifBlank { "(空响应)" })
                }
                "cli" -> {
                    val cfg = settingsProvider()
                    if (cfg.localMode) return out("本地模式下已隐藏 AI 扩展功能")
                    val auth = cfg.cliAuths[ext.alias] ?: CliExtensionAuth()
                    val allowedCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(
                        cfg.capabilityLevels, cfg.localMode, isAiInvocation = false
                    ).map { it.name }
                    val packaged = packageManager.execute(ext, args, auth, allowedCapabilities = allowedCaps) { line -> emit(line, sink) }
                    if (packaged != null) out(packaged.text, packaged.result, packaged.rawText, packaged.isAiReply, packaged.thinking)
                    else out(CliExtensionRuntime.execute(ext, args, auth, aiAllowed = true))
                }
                else -> out("未知扩展类型: ${ext.type}")
            }
        }.getOrElse {
            if (com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(it.message)) {
                listOf(CliEffect.Output(emptyList()))
            } else {
                out("扩展 /${ext.alias} 执行失败: ${it.message}")
            }
        }
    }

    private fun callType(type: Int): String = when (type) {
        android.provider.CallLog.Calls.INCOMING_TYPE -> "呼入"
        android.provider.CallLog.Calls.OUTGOING_TYPE -> "呼出"
        android.provider.CallLog.Calls.MISSED_TYPE -> "未接"
        else -> "其他"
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
        return out("需要${label}权限，请在弹窗中允许后重试")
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
