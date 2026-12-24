package com.clickey.launcher

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.clickey.launcher.cli.CliCommandResult
import com.clickey.launcher.cli.CliEffect
import com.clickey.launcher.cli.CliHistoryEntry
import com.clickey.launcher.cli.CliHistoryStore
import com.clickey.launcher.cli.CliOutputSink
import com.clickey.launcher.cli.trimHistoryToBudget
import com.clickey.launcher.cli.CliExtensionAuth
import com.clickey.launcher.cli.CliExtensionRuntime
import com.clickey.launcher.cli.Screen
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.AiRuntimeMode
import com.clickey.launcher.data.AppInfo
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.SharedContent
import com.clickey.launcher.data.WeatherInfo
import com.clickey.launcher.data.canUseCapabilityLocally
import com.clickey.launcher.openclaw.OcApproval
import com.clickey.launcher.openclaw.OcChatMessage
import com.clickey.launcher.openclaw.OcConnectionState
import com.clickey.launcher.openclaw.OpenClawPairingParser
import com.clickey.launcher.service.ActiveNotification
import com.clickey.launcher.service.NotificationMonitorService
import com.clickey.launcher.service.NotificationState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.NoteEntity
import com.clickey.launcher.data.TodoEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class NotificationDrawerState { COLLAPSED, EXPANDED, HIDDEN }

data class OcSessionNotice(
    val sessionKey: String,
    val title: String,
    val text: String,
    val timestamp: Long,
    val modelFallback: Boolean = false,
    val modelFallbackAt: Long = 0L,
    val isUserMessage: Boolean = false
)

internal fun firstSentenceOfOcMessage(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return ""
    var end = text.length
    for (i in text.indices) {
        val c = text[i]
        if (c == '\n' || c == '\r' || c in "。！？!?") {
            end = i + 1
            break
        }
        if (c == '.' && (i == text.lastIndex || text[i + 1].isWhitespace())) {
            end = i + 1
            break
        }
    }
    return text.substring(0, end).replace(Regex("\\s+"), " ").trim()
}

data class OcCliPending(
    val id: String,
    val command: String,
    val startedAt: Long,
    val lines: List<String> = emptyList(),
    val liveLine: String = ""
)

data class LauncherUiState(
    val screen: Screen = Screen.HOME,
    val editingCliAlias: String = "",
    val cliText: String = "",
    val history: List<CliHistoryEntry> = emptyList(),
    val allApps: List<AppInfo> = emptyList(),
    val filteredApps: List<AppInfo> = emptyList(),
    val selectedIndex: Int = 0,
    val clock: String = "",
    val dateText: String = "",
    val smsUnread: Int = 0,
    val nextEvent: String = "",
    val settings: LauncherSettings = LauncherSettings(),
    val ocState: OcConnectionState = OcConnectionState.DISCONNECTED,
    val ocStatusText: String = "",
    val executing: Boolean = false,
    val executingCommand: String = "",
    val executingIsAi: Boolean = false,
    val pendingSharedFile: com.clickey.launcher.data.PendingSharedFile? = null,
    val lastSessionFailed: Boolean = false,
    val ocPendingApprovals: Int = 0,
    val runningLines: List<String> = emptyList(),
    val ocCliPending: List<OcCliPending> = emptyList(),
    val ocMessages: List<OcChatMessage> = emptyList(),
    val ocLoading: Boolean = false,
    val ocSessions: List<com.clickey.launcher.openclaw.OcSession> = emptyList(),
    val ocModels: List<com.clickey.launcher.openclaw.OcModelOption> = emptyList(),
    val ocStreaming: Map<String, String> = emptyMap(),
    val ocOutboxCount: Int = 0,
    val ocHello: com.clickey.launcher.openclaw.OcHelloInfo? = null,
    val ocHealth: kotlinx.serialization.json.JsonObject? = null,
    val ocUsage: kotlinx.serialization.json.JsonObject? = null,
    val ocApprovals: List<OcApproval> = emptyList(),
    val ocNodeState: OcConnectionState = OcConnectionState.DISCONNECTED,
    val ocNodeStatusText: String = "",
    val ocError: String? = null,
    val ocConfigured: Boolean = false,
    val ocSessionUpdates: Int = 0,
    val ocSessionNotices: List<OcSessionNotice> = emptyList(),
    val ocReminderText: String? = null,
    val ocReminderAt: Long = 0L,
    val ocHasRunningSession: Boolean = false,
    val ocRunningSessions: Set<String> = emptySet(),
    /** 从外部「打开会话」时递增，OpenClaw 页据此直接落到聊天标签 */
    val ocChatRequestToken: Long = 0L,
    val cliTouchMode: Boolean = false,
    val weather: WeatherInfo? = null,
    val weatherLoading: Boolean = false,
    val notifications: List<ActiveNotification> = emptyList(),
    val notificationAccessGranted: Boolean = false,
    val notificationListenerConnected: Boolean = false,
    val replyingNotificationKey: String? = null,
    val replyingOcSessionKey: String? = null,
    val notificationDrawer: NotificationDrawerState = NotificationDrawerState.COLLAPSED,
    /** 递增以驱动抽屉列表回顶；展开由列表位置表示，不能只看上面的枚举状态 */
    val notificationDrawerCollapseRequest: Long = 0L,
    val upcomingEvents: List<com.clickey.launcher.data.CalEvent> = emptyList(),
    val filteredContacts: List<com.clickey.launcher.data.ContactInfo> = emptyList(),
    val contactsPermissionNeeded: Boolean = false,
    val phoneQuery: String = "",
    /** 非空时表示正处于「添加到联系人」模式：当前输入视为姓名，回车后写入此号码 */
    val addContactPendingNumber: String? = null,
    val extensionInstances: Map<String, com.clickey.launcher.cli.ExtensionInstanceState> = emptyMap(),
    val pendingExtensionDeletion: com.clickey.launcher.cli.PendingExtensionDeletion? = null
) {
    val outputLines: List<String>
        get() = history.flatMap { entry ->
            when (entry) {
                is CliHistoryEntry.Text -> listOf(entry.text)
                is CliHistoryEntry.Command -> listOf("> ${entry.command}") + entry.lines
            }
        }
}

class LauncherViewModel(app: Application) : AndroidViewModel(app) {
    private val clickey = app as ClicKeyApp
    private fun str(resId: Int, vararg args: Any?): String = clickey.getString(resId, *args)
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat(
        if (Locale.getDefault().language == Locale.CHINESE.language) "EEEE, M月d日" else "EEEE, MMM d",
        Locale.getDefault()
    )

    private val _ui = MutableStateFlow(
        LauncherUiState(
            history = listOf(CliHistoryEntry.Text(str(R.string.core_cli_home_hint))),
            ocStatusText = str(R.string.core_oc_status_not_configured)
        )
    )
    val ui: StateFlow<LauncherUiState> = _ui.asStateFlow()

    val timerRemaining = com.clickey.launcher.service.TimerState.remainingSeconds
    val timerRunning = com.clickey.launcher.service.TimerState.running
    val timerLabel = com.clickey.launcher.service.TimerState.label

    val notes: StateFlow<List<NoteEntity>> = clickey.db.noteDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val todos: StateFlow<List<TodoEntity>> = clickey.db.todoDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val extensions: StateFlow<List<ExtensionEntity>> = clickey.db.extensionDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val skills: StateFlow<List<com.clickey.launcher.data.SkillEntity>> = clickey.db.skillDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val extensionInstances: StateFlow<Map<String, com.clickey.launcher.cli.ExtensionInstanceState>> =
        clickey.extensionInstanceManager.instances

    private val builtinNames = com.clickey.launcher.cli.CliEngine.BUILTIN_COMMANDS

    private var allContacts: List<com.clickey.launcher.data.ContactInfo> = emptyList()
    private var executingJob: kotlinx.coroutines.Job? = null
    private val historyStore = CliHistoryStore(app)
    private val commandSeq = java.util.concurrent.atomic.AtomicLong(1L)
    private val historyVersion = java.util.concurrent.atomic.AtomicLong(0L)
    private val historyDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private var historySaveJob: kotlinx.coroutines.Job? = null

    fun cancelExecuting() {
        clickey.cliEngine.cancelActive()
        executingJob?.cancel()
    }

    private fun redactSensitiveCommand(input: String): String {
        val parts = input.trim().split(Regex("\\s+"), limit = 4)
        return if (parts.size >= 4 && parts[0].removePrefix("/") == "ext" &&
            parts[1].lowercase() in listOf("auth", "login")
        ) {
            "${parts[0]} ${parts[1]} ${parts[2]} ***"
        } else input
    }

    private val pendingCliReminder = mutableListOf<String>()
    @Volatile
    private var cliOcExecutionActive = false
    private val activeOcCliCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val ocCliPendingSeq = java.util.concurrent.atomic.AtomicLong(0)
    /** 本地 oc_N 块是否已被 server_default_run 接管（true 时 execute 返回不写 output.lines，避免重复） */
    @Volatile private var ocHandedOff = false
    private var lastObservedReminderSession: String? = null
    private var reminderMessagesJob: kotlinx.coroutines.Job? = null

    init {
        clickey.cliEngine.cliReminderProvider = { currentCliReminder() }
        clickey.cliEngine.onCliReminderConsumed = { clearCliReminder() }
        clickey.cliEngine.onCliReminderCleared = { clearCliReminder() }
        com.clickey.launcher.data.SharedFileReader.cleanupStaleInbox(app)
        restoreHistory()
        refreshApps()
        refreshContacts()
        observeSettings()
        startClock()
        startSummaryLoop()
        observeOc()
        observeNotifications()
        refreshWeather()
        viewModelScope.launch {
            clickey.extensionInstanceManager.instances.collect { map ->
                _ui.update { it.copy(extensionInstances = map) }
            }
        }
        viewModelScope.launch {
            clickey.extensionDeletionApprover.pending.collect { req ->
                _ui.update { it.copy(pendingExtensionDeletion = req) }
            }
        }
    }

    fun resolveExtensionDeletion(approved: Boolean) {
        clickey.extensionDeletionApprover.resolve(approved)
    }

    private var lastObservedWeatherCity: String? = null
    private var resolvingCliAlias = false

    private fun observeReminderSession(sessionKey: String) {
        reminderMessagesJob?.cancel()
        reminderMessagesJob = null
        val key = sessionKey.trim()
        if (key.isEmpty()) {
            _ui.update { it.copy(ocReminderText = null, ocReminderAt = 0L) }
            return
        }
        _ui.update { it.copy(ocReminderText = null, ocReminderAt = 0L) }
        reminderMessagesJob = viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.observeLatestMessage(key).collect { msg ->
                val sentence = msg?.text?.let { firstSentenceOfOcMessage(it) }?.takeIf { it.isNotBlank() }
                val rawTs = msg?.timestamp ?: 0L
                val ts = if (rawTs in 1L..9_999_999_999L) rawTs * 1000L else rawTs
                _ui.update {
                    it.copy(
                        ocReminderText = sentence,
                        ocReminderAt = ts
                    )
                }
            }
        }
        if (clickey.ocClient.isReady) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { clickey.openClawRepo.loadHistory(key, 10) }
            }
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            clickey.weatherRepo.weather.collect { w ->
                _ui.update { it.copy(weather = w) }
            }
        }
        viewModelScope.launch {
            clickey.settingsRepo.settings.collect { s ->
                val previousCity = lastObservedWeatherCity
                lastObservedWeatherCity = s.weatherCity
                if (previousCity == null) {
                    clickey.weatherRepo.restoreFromCache(s)
                }
                _ui.update { st ->
                    st.copy(
                        settings = s,
                        ocSessions = sortOcSessions(st.ocSessions, s.openClawPinnedSessions)
                    )
                }
                if (s.openClawReminderSession != lastObservedReminderSession) {
                    lastObservedReminderSession = s.openClawReminderSession
                    observeReminderSession(s.openClawReminderSession)
                }
                if (!s.localMode && s.aiRuntimeMode == AiRuntimeMode.CLI && !resolvingCliAlias) {
                    resolvingCliAlias = true
                    try {
                        val resolved = CliExtensionRuntime.resolveActiveAlias(
                            s.activeCliAlias, clickey.db.extensionDao().observeAll().first()
                        )
                        if (resolved != s.activeCliAlias) {
                            clickey.settingsRepo.setActiveCliAlias(resolved)
                        }
                    } finally {
                        resolvingCliAlias = false
                    }
                }
                if (s.weatherCity.isBlank()) {
                    if (clickey.weatherRepo.weather.value != null) clickey.weatherRepo.clear()
                } else if (previousCity == null) {
                    refreshWeather(force = false)
                } else if (previousCity != s.weatherCity && clickey.weatherRepo.weather.value?.city != s.weatherCity) {
                    refreshWeather(force = true)
                }
                if (s.localMode || s.aiRuntimeMode != AiRuntimeMode.OPENCLAW) {
                    if (_ui.value.screen == Screen.OPENCLAW) {
                        _ui.update { it.copy(screen = Screen.HOME) }
                    }
                    if (clickey.ocClient.state.value != OcConnectionState.DISCONNECTED) {
                        clickey.ocClient.disconnect()
                    }
                } else if (s.openClawUrl.isNotBlank()) {
                    launch(Dispatchers.IO) { clickey.ocClient.ensureConnected(s.openClawUrl, s.openClawToken, s.openClawBootstrapToken, s.openClawPassword, s.openClawTlsFingerprint) }
                }
            }
        }
    }

    private fun observeNotifications() {
        viewModelScope.launch {
            NotificationState.notifications.collect { list ->
                _ui.update {
                    it.copy(
                        notifications = list,
                        notificationDrawer = if (list.isEmpty()) NotificationDrawerState.COLLAPSED else it.notificationDrawer
                    )
                }
            }
        }
        viewModelScope.launch {
            NotificationState.connected.collect { connected ->
                _ui.update { it.copy(notificationListenerConnected = connected) }
            }
        }
    }

    private var ocMessageJob: kotlinx.coroutines.Job? = null
    private var lastOcCliError: String? = null
    private var lastOcCliErrorAt: Long = 0L
    private val unreadOcSessions = mutableSetOf<String>()
    private var ocSessionUpdatedAt: Map<String, Long>? = null
    /** 服务端推送消息的去重键，避免同一消息重复追加到 CLI */
    private val ocServerMessageKeys = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    private fun sortOcSessions(
        list: List<com.clickey.launcher.openclaw.OcSession>,
        pinned: Set<String>
    ): List<com.clickey.launcher.openclaw.OcSession> =
        list.sortedWith(
            compareByDescending<com.clickey.launcher.openclaw.OcSession> { pinned.contains(it.key) }
                .thenByDescending { it.updatedAt }
        )

    private fun isOcSessionMuted(
        settings: LauncherSettings,
        sessionKey: String,
        session: com.clickey.launcher.openclaw.OcSession? = null
    ): Boolean {
        if (settings.openClawUnmutedSessions.contains(sessionKey)) return false
        if (settings.openClawMutedSessions.contains(sessionKey)) return true
        val reminderKey = settings.openClawReminderSession.trim()
        if (reminderKey.isNotEmpty() && sessionKey == reminderKey) return true
        val resolved = session ?: _ui.value.ocSessions.firstOrNull { it.key == sessionKey }
        if (resolved != null) return com.clickey.launcher.openclaw.isOcDefaultMutedSession(resolved)
        return com.clickey.launcher.openclaw.ocKeyLooksAutomation(sessionKey)
    }

    private fun markOcSessionUpdatedIfHidden(
        sessionKey: String,
        content: String = "",
        sessionHint: com.clickey.launcher.openclaw.OcSession? = null
    ) {
        val current = _ui.value
        val session = sessionHint ?: current.ocSessions.firstOrNull { it.key == sessionKey }
        if (isOcSessionMuted(current.settings, sessionKey, session)) return
        val viewing = current.screen == Screen.OPENCLAW &&
            current.settings.openClawSession.ifBlank { "main" } == sessionKey

        val cleaned = content.trim().replace(Regex("\\s+"), " ").take(160)
        val now = System.currentTimeMillis()
        val fallbackTimeoutMs = 5 * 60 * 60 * 1000L // 5 小时超时

        // 模型回退恢复消息：清除回退标记，不生成卡片
        val isFallbackCleared = cleaned.contains("fallback cleared", ignoreCase = true) ||
            cleaned.contains("model.*restored", ignoreCase = true)
        if (isFallbackCleared) {
            val existing = current.ocSessionNotices.firstOrNull { it.sessionKey == sessionKey }
            if (existing != null && existing.modelFallback) {
                val notices = current.ocSessionNotices.map {
                    if (it.sessionKey == sessionKey) it.copy(modelFallback = false, modelFallbackAt = 0L) else it
                }
                _ui.update { it.copy(ocSessionNotices = notices) }
            }
            return
        }

        val isModelFallback = cleaned.startsWith("↪️") || cleaned.startsWith("💾") ||
            cleaned.startsWith("Model Fallback") || cleaned.startsWith("Learned:") ||
            cleaned.startsWith("Model switched") ||
            cleaned.contains("rate_limit", ignoreCase = true) ||
            cleaned.contains("switched from", ignoreCase = true)
        if (isModelFallback) {
            val existing = current.ocSessionNotices.firstOrNull { it.sessionKey == sessionKey }
            if (existing != null) {
                val notices = current.ocSessionNotices.map {
                    if (it.sessionKey == sessionKey) it.copy(modelFallback = true, modelFallbackAt = now) else it
                }
                _ui.update { it.copy(ocSessionNotices = notices) }
            }
            return
        }

        // 正在查看该会话时：不生成新卡片
        if (viewing) return

        // 普通消息：正常增加未读数、生成或更新卡片
        // 回退标记由 cleared 消息或超时清除，不随新消息自动清除
        unreadOcSessions.add(sessionKey)
        val title = session?.label?.takeIf { it.isNotBlank() } ?: sessionKey
        val existing = current.ocSessionNotices.firstOrNull { it.sessionKey == sessionKey }
        // 超时自动清除回退标记
        val expiredFallback = existing != null && existing.modelFallback &&
            now - existing.modelFallbackAt > fallbackTimeoutMs
        val text = cleaned.ifBlank { existing?.text ?: str(R.string.core_oc_session_has_update) }
        val notice = OcSessionNotice(
            sessionKey = sessionKey,
            title = title,
            text = text,
            timestamp = now,
            modelFallback = if (expiredFallback) false else existing?.modelFallback ?: false,
            modelFallbackAt = if (expiredFallback) 0L else existing?.modelFallbackAt ?: 0L
        )
        val notices = (listOf(notice) + current.ocSessionNotices.filter { it.sessionKey != sessionKey })
            .take(6)
        _ui.update {
            it.copy(ocSessionUpdates = unreadOcSessions.size, ocSessionNotices = notices)
        }
    }

    private fun clearOcSessionUpdates(sessionKey: String? = null) {
        val before = _ui.value.ocSessionNotices
        val notices = if (sessionKey == null) emptyList() else before.filter { it.sessionKey != sessionKey }
        val changed = if (sessionKey == null) {
            unreadOcSessions.isNotEmpty().also { unreadOcSessions.clear() }
        } else {
            unreadOcSessions.remove(sessionKey)
        }
        if (changed || notices.size != before.size) {
            _ui.update {
                it.copy(
                    ocSessionUpdates = unreadOcSessions.size,
                    ocSessionNotices = notices
                )
            }
        }
    }

    private fun pushOcErrorToCli(source: String, message: String?) {
        val msg = message?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg)) return
        viewModelScope.launch(Dispatchers.Main) {
            val now = System.currentTimeMillis()
            if (msg == lastOcCliError && now - lastOcCliErrorAt < 15_000L) return@launch
            lastOcCliError = msg
            lastOcCliErrorAt = now
            appendOutput(str(R.string.core_oc_error_line, source, msg))
        }
    }

    private fun observeOc() {
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.state.collect { st ->
                _ui.update { it.copy(ocState = st) }
                if (st == OcConnectionState.CONNECTED) {
                    val reminderKey = _ui.value.settings.openClawReminderSession.trim()
                    if (reminderKey.isNotEmpty()) {
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { clickey.openClawRepo.loadHistory(reminderKey, 10) }
                        }
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.statusText.collect { text ->
                _ui.update { st ->
                    val status = if (!st.settings.localMode && st.settings.aiRuntimeMode == AiRuntimeMode.CLI) {
                        str(R.string.core_oc_cli_mode_disconnected)
                    } else text
                    st.copy(ocStatusText = status)
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.pendingApprovals.collect { count ->
                _ui.update { it.copy(ocPendingApprovals = count) }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.events.collect { ev ->
                if (ev.state == "final" || ev.state == "error" || ev.state == "aborted") {
                    _ui.update { it.copy(ocLoading = false) }
                    if (ev.state == "final") {
                        val rawText = ev.text.ifBlank { ev.thinking.ifBlank { _ui.value.ocStreaming[ev.sessionKey].orEmpty() } }
                        // 模型回退恢复消息：推送到 CLI 灰色，清除回退标记
                        val isFallbackCleared = rawText.contains("fallback cleared", ignoreCase = true) ||
                            rawText.contains("model.*restored", ignoreCase = true)
                        if (isFallbackCleared) {
                            pushOcDefaultSessionToCli(ev.sessionKey, rawText, "")
                            val existing = _ui.value.ocSessionNotices.firstOrNull { it.sessionKey == ev.sessionKey }
                            if (existing != null && existing.modelFallback) {
                                val notices = _ui.value.ocSessionNotices.map {
                                    if (it.sessionKey == ev.sessionKey) it.copy(modelFallback = false, modelFallbackAt = 0L) else it
                                }
                                _ui.update { it.copy(ocSessionNotices = notices) }
                            }
                        } else {
                            // 系统提示类消息（模型回退 / 已学习）：始终推送到 CLI（灰色），不生成卡片
                            val isSystemNotice = rawText.startsWith("↪️") || rawText.startsWith("💾") ||
                                rawText.startsWith("Model Fallback") || rawText.startsWith("Learned:") ||
                                rawText.startsWith("Model switched") ||
                                rawText.contains("rate_limit", ignoreCase = true) ||
                                rawText.contains("switched from", ignoreCase = true)

                            if (isSystemNotice) {
                                pushOcDefaultSessionToCli(ev.sessionKey, rawText, "")
                                val existing = _ui.value.ocSessionNotices.firstOrNull { it.sessionKey == ev.sessionKey }
                                if (existing != null) {
                                    val now = System.currentTimeMillis()
                                    val notices = _ui.value.ocSessionNotices.map {
                                        if (it.sessionKey == ev.sessionKey) it.copy(modelFallback = true, modelFallbackAt = now) else it
                                    }
                                    _ui.update { it.copy(ocSessionNotices = notices) }
                                }
                            } else if (ev.phase != "commentary") {
                            // 普通 final 回复：commentary final 是中间回复，已在 delta 中显示，不重复处理
                            val finalText = ev.text.ifBlank { _ui.value.ocStreaming[ev.sessionKey].orEmpty() }
                            if (finalText.isNotBlank()) {
                                markOcSessionUpdatedIfHidden(ev.sessionKey, finalText)
                                pushOcDefaultSessionToCli(ev.sessionKey, finalText, ev.thinking)
                            }
                        }
                    }
                    }
                    if (_ui.value.screen == Screen.OPENCLAW) clickey.openClawRepo.refreshSessions()
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.activeRuns.collect { runs ->
                val defaultSessionKey = _ui.value.settings.openClawDefaultSession.ifBlank {
                    _ui.value.settings.openClawSession.ifBlank { "main" }
                }
                val wasRunning = _ui.value.ocRunningSessions.contains(defaultSessionKey)
                val isRunning = runs.keys.contains(defaultSessionKey)
                _ui.update { it.copy(
                    ocHasRunningSession = runs.isNotEmpty(),
                    ocRunningSessions = runs.keys
                ) }
                // 服务器侧默认会话从无→有：移除本地 oc_N pending 块，插入云端 server_default_run 接管显示
                if (!wasRunning && isRunning) {
                    // handoff 时把本地块内容写入历史（>输入内容 + 计时等待 → 服务器已响应时间戳）
                    val localBlocks = _ui.value.ocCliPending.filter { it.id.startsWith("oc_") }
                    if (localBlocks.isNotEmpty()) {
                        ocHandedOff = true
                        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                        localBlocks.forEach { lb ->
                            appendCommand(
                                command = lb.command,
                                lines = lb.lines + listOf(str(R.string.core_oc_received_server_response, ts)),
                                result = null,
                                isAiReply = false,
                                collapsible = false
                            )
                        }
                    }
                    _ui.update { st ->
                        val existing = st.ocCliPending.firstOrNull { it.id == "server_default_run" }
                        val newList = st.ocCliPending.filterNot { it.id.startsWith("oc_") } +
                            if (existing == null) listOf(OcCliPending(
                                id = "server_default_run",
                                command = str(R.string.core_oc_console_running),
                                startedAt = System.currentTimeMillis()
                            )) else emptyList()
                        st.copy(ocCliPending = newList)
                    }
                }
                // 云端块已在且默认会话 running：本地 oc_N 块应退场（短暂并存后接管）
                if (isRunning && ocHandedOff && _ui.value.ocCliPending.any { it.id.startsWith("oc_") }) {
                    _ui.update { st ->
                        st.copy(ocCliPending = st.ocCliPending.filterNot { it.id.startsWith("oc_") })
                    }
                }
                // 服务器侧默认会话从有→无：移除 pending 块，并把已落盘的 commentary 文本写入历史
                if (wasRunning && !isRunning) {
                    val pendingLines = _ui.value.ocCliPending.firstOrNull { it.id == "server_default_run" }?.lines.orEmpty()
                    _ui.update { st -> st.copy(ocCliPending = st.ocCliPending.filterNot { it.id == "server_default_run" }) }
                    // 云端块退场：复位 handedOff 标志（已接管场景下由这里完成落盘）
                    ocHandedOff = false
                    if (pendingLines.isNotEmpty()) {
                        appendCommand(
                            command = "",
                            lines = pendingLines,
                            result = null,
                            isAiReply = true,
                            collapsible = false
                        )
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.sessionUpdates.collect { update ->
                pushOcSessionUpdateToCli(update)
                // compact/reset/error 类型的服务器侧更新也生成通知卡片
                // message 类型由 sessions 列表刷新驱动，不在此重复处理
                // 注意：error/compact/reset 与 CLI 共享同一去重集合，重复推送直接跳过
                if (update.kind != "message") {
                    val dedupKey = "${update.kind}#${update.sessionKey}#${update.text.take(80).hashCode()}"
                    if (!ocServerMessageKeys.contains(dedupKey)) return@collect
                    val cardText = when (update.kind) {
                        "compact" -> str(R.string.core_oc_session_compacted) +
                            (if (update.detail.isNotBlank()) " · ${update.detail}" else "")
                        "reset" -> str(R.string.core_oc_session_reset)
                        "error" -> update.text.ifBlank { str(R.string.core_oc_session_run_failed) }
                        else -> update.text
                    }
                    if (cardText.isNotBlank()) {
                        markOcSessionUpdatedIfHidden(update.sessionKey, cardText)
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.nodeCapabilityChanged.collect {
                appendCommand(
                    command = str(R.string.core_oc_console_node),
                    lines = listOf(str(R.string.core_oc_capabilities_updated)),
                    result = null,
                    isAiReply = false,
                    collapsible = false,
                    captureReminder = false
                )
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.approvalsFlow.collect { list ->
                _ui.update { it.copy(ocApprovals = list, ocPendingApprovals = list.size) }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.nodeState.collect { st ->
                _ui.update { it.copy(ocNodeState = st, ocNodeStatusText = clickey.ocClient.nodeStatusText.value) }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.nodeStatusText.collect { text ->
                _ui.update { it.copy(ocNodeStatusText = text) }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.operatorHello.collect { info ->
                _ui.update { it.copy(ocHello = info) }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.healthFlow.collect { h -> _ui.update { it.copy(ocHealth = h) } }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.usageFlow.collect { u -> _ui.update { it.copy(ocUsage = u) } }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.sessions.collect { list ->
                if (list.isNotEmpty()) {
                    val previous = ocSessionUpdatedAt
                    if (previous == null) {
                        ocSessionUpdatedAt = list.associate { it.key to it.updatedAt }
                    } else {
                        val changed = list.filter { s -> s.updatedAt > (previous[s.key] ?: 0L) }
                        val merged = previous.toMutableMap()
                        list.forEach { s -> merged[s.key] = maxOf(s.updatedAt, previous[s.key] ?: 0L) }
                        ocSessionUpdatedAt = merged
                        changed.forEach {
                            markOcSessionUpdatedIfHidden(it.key, it.lastMessagePreview.orEmpty(), it)
                        }
                        val reminderKey = _ui.value.settings.openClawReminderSession.trim()
                        if (reminderKey.isNotEmpty() && changed.any { it.key == reminderKey }) {
                            viewModelScope.launch(Dispatchers.IO) {
                                runCatching { clickey.openClawRepo.loadHistory(reminderKey, 5) }
                            }
                        }
                    }
                }
                _ui.update {
                    it.copy(ocSessions = sortOcSessions(list, it.settings.openClawPinnedSessions))
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.models.collect { list ->
                _ui.update { it.copy(ocModels = list) }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.streaming.collect { map ->
                val defaultSessionKey = _ui.value.settings.openClawDefaultSession.ifBlank {
                    _ui.value.settings.openClawSession.ifBlank { "main" }
                }
                val newStreamText = map[defaultSessionKey].orEmpty()
                val prevStreamText = _ui.value.ocStreaming[defaultSessionKey].orEmpty()
                val isReplace = newStreamText != prevStreamText && newStreamText.length <= prevStreamText.length
                _ui.update { st ->
                    // 把 streaming 文本直接写入 server_default_run 的 lines（白色正文）
                    // isReplace 时换行开始新一行，不清空之前内容
                    val newPending = if (st.ocRunningSessions.contains(defaultSessionKey)) {
                        st.ocCliPending.map { p ->
                            if (p.id != "server_default_run") return@map p
                            val currentLines = p.lines
                            val newLines = if (isReplace) {
                                // 新一轮开始：换行追加新文本
                                currentLines + newStreamText.lines()
                            } else if (newStreamText.length > prevStreamText.length) {
                                val delta = newStreamText.substring(prevStreamText.length)
                                if (currentLines.isEmpty()) {
                                    delta.lines()
                                } else {
                                    val merged = currentLines.last() + delta
                                    currentLines.dropLast(1) + merged.lines()
                                }
                            } else currentLines
                            p.copy(lines = newLines.takeLast(300), liveLine = "")
                        }
                    } else st.ocCliPending
                    st.copy(ocStreaming = map, ocCliPending = newPending)
                }
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.outboxCount.collect { count -> _ui.update { it.copy(ocOutboxCount = count) } }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.openClawRepo.lastError.collect { err ->
                if (com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(err)) return@collect
                _ui.update { it.copy(ocError = err) }
                if (err != null) pushOcErrorToCli(str(R.string.core_error), err)
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.lastError.collect { err ->
                if (err != null) pushOcErrorToCli(str(R.string.core_connection_failed), err)
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.ocClient.nodeLastError.collect { err ->
                if (err != null) pushOcErrorToCli(str(R.string.core_connection_failed), err)
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            clickey.settingsRepo.settings.collect { s ->
                _ui.update { it.copy(ocConfigured = s.openClawUrl.isNotBlank()) }
            }
        }
    }

    private fun startClock() {
        viewModelScope.launch {
            while (isActive) {
                val now = Date()
                _ui.update { it.copy(clock = clockFmt.format(now), dateText = dateFmt.format(now)) }
                delay(1000L - (System.currentTimeMillis() % 1000L))
            }
        }
    }

    private fun startSummaryLoop() {
        viewModelScope.launch {
            while (isActive) {
                refreshSummary()
                refreshWeather()
                delay(20_000L)
            }
        }
    }

    private var weatherRefreshJob: kotlinx.coroutines.Job? = null

    fun refreshWeather(force: Boolean = false, announce: Boolean = false) {
        val settings = _ui.value.settings
        if (settings.weatherCity.isBlank()) return
        val stale = System.currentTimeMillis() - settings.weatherUpdatedAt > WEATHER_REFRESH_MS
        if (!force && !stale && _ui.value.weather != null) return
        if (weatherRefreshJob?.isActive == true) {
            if (!force) return
            weatherRefreshJob?.cancel()
        }
        weatherRefreshJob = viewModelScope.launch {
            _ui.update { it.copy(weatherLoading = true) }
            val result = clickey.weatherRepo.refresh(settings)
            _ui.update { it.copy(weatherLoading = false) }
            if (force && announce) {
                result.fold(
                    onSuccess = { info -> appendOutput(str(R.string.core_weather_updated, info.city, info.summary)) },
                    onFailure = { err -> appendOutput(str(R.string.core_weather_update_failed, err.message)) }
                )
            }
        }
    }

    fun saveWeatherCity(city: String, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        if (city.isBlank()) return
        viewModelScope.launch {
            _ui.update { it.copy(weatherLoading = true) }
            val result = clickey.weatherRepo.setCity(city)
            _ui.update { it.copy(weather = clickey.weatherRepo.weather.value, weatherLoading = false) }
            result.fold(
                onSuccess = { onResult(true, str(R.string.core_weather_set, it.city, it.summary)) },
                onFailure = { onResult(false, it.message ?: str(R.string.core_set_failed)) }
            )
        }
    }

    fun clearWeather() {
        viewModelScope.launch {
            clickey.weatherRepo.clear()
            _ui.update { it.copy(weather = null) }
        }
    }

    fun setDateStyle(style: String) {
        viewModelScope.launch { clickey.settingsRepo.setDateStyle(style) }
    }

    fun setFontScale(scale: Float) {
        viewModelScope.launch { clickey.settingsRepo.setFontScale(scale) }
    }

    fun setEmbeddedKeyboard(enabled: Boolean) {
        viewModelScope.launch { clickey.settingsRepo.setEmbeddedKeyboard(enabled) }
    }

    fun setKeyboardLayout(rowHeightDp: Int, chinDp: Int) {
        viewModelScope.launch { clickey.settingsRepo.setKeyboardLayout(rowHeightDp, chinDp) }
    }

    fun setLocalMode(enabled: Boolean) {
        viewModelScope.launch { clickey.settingsRepo.setLocalMode(enabled) }
    }

    fun setAiRuntimeMode(mode: AiRuntimeMode) {
        viewModelScope.launch {
            if (mode == AiRuntimeMode.CLI) {
                val exts = clickey.db.extensionDao().observeAll().first()
                val aiExts = CliExtensionRuntime.aiCapableExtensions(exts)
                if (aiExts.isEmpty()) {
                    appendOutput(str(R.string.core_cli_mode_requires_ext))
                    return@launch
                }
                if (aiExts.none { it.alias == _ui.value.settings.activeCliAlias }) {
                    clickey.settingsRepo.setActiveCliAlias(aiExts.first().alias)
                }
            }
            clickey.settingsRepo.setAiRuntimeMode(mode)
        }
    }

    fun setActiveCliAlias(alias: String) {
        viewModelScope.launch { clickey.settingsRepo.setActiveCliAlias(alias) }
    }

    fun setAiContextWindowTokens(tokens: Int) {
        viewModelScope.launch { clickey.settingsRepo.setAiContextWindowTokens(tokens) }
    }

    fun setCapabilityLevel(capability: AiCapability, level: AiPermissionLevel) {
        val effective = if (level != AiPermissionLevel.OFF &&
            !com.clickey.launcher.data.hasSystemGrant(clickey, capability)
        ) AiPermissionLevel.OFF else level
        viewModelScope.launch { clickey.settingsRepo.setCapabilityLevel(capability, effective) }
    }

    fun openCliAdvanced(alias: String) {
        _ui.update { it.copy(editingCliAlias = alias, screen = Screen.SETTINGS_CLI_ADVANCED) }
    }

    fun saveCliExtensionAuth(
        alias: String,
        auth: CliExtensionAuth,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = clickey.settingsRepo.currentSettings()
            val resolvedAlias = CliExtensionRuntime.resolveActiveAlias(
                current.activeCliAlias, clickey.db.extensionDao().observeAll().first()
            )
            if (resolvedAlias != current.activeCliAlias) {
                clickey.settingsRepo.setActiveCliAlias(resolvedAlias)
            }
            val prevKey = current.cliAuths[alias]?.apiKey
            val loginTpl = auth.loginCommand.ifBlank {
                clickey.cliEngine.packageManager.readManifest(alias)?.auth?.loginArgs.orEmpty()
            }
            val needsSync = auth.apiKey.isNotBlank() && loginTpl.isNotBlank()
            val initial = if (auth.apiKey != prevKey) auth.copy(credentialSynced = false) else auth
            clickey.settingsRepo.setCliExtensionAuth(alias, initial)
            _ui.update { it.copy(lastSessionFailed = false) }
            if (needsSync) {
                val ext = clickey.db.extensionDao().get(alias)
                if (ext != null) {
                    val msg = clickey.cliEngine.packageManager.runManifestLogin(ext, initial)
                    val synced = clickey.settingsRepo.currentSettings().cliAuths[alias]?.credentialSynced == true
                    onResult(
                        synced,
                        if (synced) {
                            str(R.string.core_saved_cli_auth_synced)
                        } else {
                            msg ?: str(R.string.core_saved_auth_unconfirmed)
                        }
                    )
                    return@launch
                }
            }
            onResult(
                true,
                if (initial.apiKey.isNotBlank()) {
                    str(R.string.core_saved_to_encrypted_storage)
                } else {
                    str(R.string.core_saved)
                }
            )
        }
    }

    fun installExtension(source: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val result = clickey.cliEngine.execute("/ext install $source")
            onResult(result.filterIsInstance<CliEffect.Output>().joinToString("\n") { it.lines.joinToString("\n") })
        }
    }

    fun setExtensionFlags(
        alias: String,
        aiExposed: Boolean? = null,
        allowAiWrite: Boolean? = null,
        networkMode: String? = null,
        backgroundAllowed: Boolean? = null,
        servicePort: Int? = null,
        natExternalPort: Int? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val cur = clickey.db.extensionDao().get(alias) ?: return@launch
            clickey.db.extensionDao().upsert(
                cur.copy(
                    aiExposed = aiExposed ?: cur.aiExposed,
                    allowAiWrite = allowAiWrite ?: cur.allowAiWrite,
                    networkMode = networkMode?.let { com.clickey.launcher.cli.ExtensionNetworkMode.from(it).name.lowercase() }
                        ?: cur.networkMode,
                    backgroundAllowed = backgroundAllowed ?: cur.backgroundAllowed,
                    servicePort = servicePort?.coerceIn(0, 65535) ?: cur.servicePort,
                    natExternalPort = natExternalPort?.coerceIn(0, 65535) ?: cur.natExternalPort
                )
            )
        }
    }

    fun setAllowAiCreateExtensions(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            clickey.settingsRepo.setAllowAiCreateExtensions(enabled)
        }
    }

    fun startExtensionInstance(alias: String, onResult: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            onResult(clickey.extensionInstanceManager.start(alias))
        }
    }

    fun stopExtensionInstance(alias: String, onResult: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            onResult(clickey.extensionInstanceManager.stop(alias))
        }
    }

    fun setSkillEnabled(name: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            com.clickey.launcher.cli.SkillManager.setEnabled(clickey.db, name, enabled)
        }
    }

    fun readSkillBody(name: String): String = runCatching {
        com.clickey.launcher.cli.SkillManager.readContent(clickey, name)
    }.getOrDefault("")

    fun saveSkill(name: String, description: String, body: String, enabled: Boolean = true, onResult: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.clickey.launcher.cli.SkillManager.save(clickey, clickey.db, name, description, body, enabled)
            }.onSuccess { onResult(str(R.string.core_skill_saved, it.name)) }
                .onFailure { onResult(str(R.string.core_save_failed, it.message)) }
        }
    }

    fun importSkill(uri: android.net.Uri, onResult: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.clickey.launcher.cli.SkillManager.importUri(clickey, clickey.db, uri)
            }.onSuccess { onResult(it) }
                .onFailure { onResult(str(R.string.core_import_failed, it.message)) }
        }
    }

    fun deleteSkill(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            com.clickey.launcher.cli.SkillManager.delete(clickey, clickey.db, name)
        }
    }

    fun refreshNotificationAccess() {
        viewModelScope.launch(Dispatchers.IO) {
            val granted = NotificationMonitorService.isEnabled(getApplication())
            _ui.update { it.copy(notificationAccessGranted = granted) }
            // 权限/能力可能刚发生变化，检查是否需要同步给服务端
            clickey.ocClient.refreshNodeCapabilitiesIfChanged()
        }
    }

    fun openNotificationSettings() {
        NotificationMonitorService.openSettings(getApplication())
    }

    private var openNotifSettingsAfterPerm = false

    fun dismissNotificationPrompt() {
        viewModelScope.launch { clickey.settingsRepo.setNotificationPromptDismissed(true) }
    }

    fun requestNotificationAccess() {
        dismissNotificationPrompt()
        val needsRuntime = android.os.Build.VERSION.SDK_INT >= 33 &&
            !clickey.system.hasPermission(android.Manifest.permission.POST_NOTIFICATIONS)
        if (needsRuntime) {
            openNotifSettingsAfterPerm = true
            clickey.cliEngine.permissionRequester?.invoke(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS))
        } else {
            openNotificationSettings()
        }
    }

    fun onPermissionRequestResult() {
        if (openNotifSettingsAfterPerm) {
            openNotifSettingsAfterPerm = false
            openNotificationSettings()
        }
    }

    fun openNotification(key: String) {
        if (!NotificationMonitorService.open(key)) {
            appendOutput(str(R.string.core_notification_open_failed))
        }
    }

    fun dismissNotification(key: String) {
        val notif = _ui.value.notifications.firstOrNull { it.key == key }
        if (notif != null) {
            NotificationMonitorService.dismissKeys(notif.keys)
        } else {
            NotificationMonitorService.dismiss(key)
        }
        if (_ui.value.replyingNotificationKey == key) setReplyingNotification(null)
    }

    fun dismissAppNotifications(packageName: String) {
        val keys = _ui.value.notifications
            .filter { it.packageName == packageName }
            .flatMap { it.keys }
        NotificationMonitorService.dismissKeys(keys)
        if (_ui.value.replyingNotificationKey != null) setReplyingNotification(null)
    }

    fun setReplyingNotification(key: String?) {
        _ui.update { it.copy(replyingNotificationKey = key) }
    }

    fun setReplyingOcSession(key: String?) {
        _ui.update { it.copy(replyingOcSessionKey = key) }
    }

    fun setNotificationDrawer(drawer: NotificationDrawerState) {
        _ui.update {
            it.copy(
                notificationDrawer = drawer,
                notificationDrawerCollapseRequest = if (drawer == NotificationDrawerState.COLLAPSED) {
                    it.notificationDrawerCollapseRequest + 1
                } else {
                    it.notificationDrawerCollapseRequest
                }
            )
        }
    }

    fun sendNotificationReply(key: String, text: String) {
        if (text.isBlank()) return
        val ok = NotificationMonitorService.reply(getApplication(), key, text)
        if (ok) {
            setReplyingNotification(null)
        } else {
            appendOutput(str(R.string.core_quick_reply_failed))
        }
    }

    private fun currentCliReminder(): String = synchronized(pendingCliReminder) {
        pendingCliReminder.takeLast(40).joinToString("\n").take(3000)
    }

    private fun clearCliReminder() {
        synchronized(pendingCliReminder) { pendingCliReminder.clear() }
    }

    private fun captureCliReminder(line: String) {
        val text = line.trim()
        if (text.isEmpty()) return
        synchronized(pendingCliReminder) {
            pendingCliReminder.add(text)
            while (pendingCliReminder.size > 60) pendingCliReminder.removeAt(0)
        }
    }

    private fun appendOutput(line: String) {
        captureCliReminder(line)
        _ui.update { it.copy(history = trimHistoryToBudget(it.history + CliHistoryEntry.Text(line))) }
        scheduleHistorySave()
    }

    private fun pushOcDefaultSessionToCli(sessionKey: String, text: String, thinking: String = "") {
        val cfg = _ui.value.settings
        val defaultKey = cfg.openClawDefaultSession.trim()
        if (defaultKey.isEmpty() || defaultKey != sessionKey) return
        val content = text.trim()
        if (content.isEmpty()) return
        // 系统提示类消息（模型回退 / 已学习）始终显示在 CLI，不受本地执行状态拦截
        val isSystemNotice = content.startsWith("↪️") || content.startsWith("💾") ||
            content.startsWith("Model Fallback") || content.startsWith("Learned:") ||
            content.startsWith("Model switched") ||
            content.contains("rate_limit", ignoreCase = true) ||
            content.contains("switched from", ignoreCase = true)
        if (!isSystemNotice && (cliOcExecutionActive || activeOcCliCount.get() > 0)) return
        val session = _ui.value.ocSessions.firstOrNull { it.key == sessionKey }
        val label = session?.label?.takeIf { it.isNotBlank() && it != sessionKey } ?: sessionKey
        clearCliReminder()
        appendCommand(
            command = "OpenClaw · $label",
            lines = content.lines(),
            result = null,
            isAiReply = true,
            thinking = thinking.trim().ifBlank { null },
            captureReminder = false
        )
    }

    /** 服务器侧会话更新：去重后追加到 CLI 界面 */
    private fun pushOcSessionUpdateToCli(update: com.clickey.launcher.openclaw.OcSessionUpdate) {
        val cfg = _ui.value.settings
        val defaultKey = cfg.openClawDefaultSession.trim()
        if (defaultKey.isEmpty() || defaultKey != update.sessionKey) return

        // 系统提示类消息（模型回退 / 已学习 / 回退恢复）始终显示在 CLI，不受本地执行状态拦截
        val isFallbackCleared = update.kind == "message" && (
            update.text.contains("fallback cleared", ignoreCase = true) ||
            update.text.contains("model.*restored", ignoreCase = true)
        )
        val isSystemNotice = isFallbackCleared || (update.kind == "message" && (
            update.text.startsWith("↪️") || update.text.startsWith("💾") ||
            update.text.startsWith("Model Fallback") || update.text.startsWith("Learned:") ||
            update.text.startsWith("Model switched") ||
            update.text.contains("rate_limit", ignoreCase = true) ||
            update.text.contains("switched from", ignoreCase = true)
        ))

        // 本地正在发起对话时不重复显示服务端推送的内容（系统提示消息除外）
        if (update.kind == "message" && !isSystemNotice && (cliOcExecutionActive || activeOcCliCount.get() > 0)) return

        val session = _ui.value.ocSessions.firstOrNull { it.key == update.sessionKey }
        val label = session?.label?.takeIf { it.isNotBlank() && it != update.sessionKey } ?: update.sessionKey

        // 去重：同一消息只显示一次（message/compact/reset/error 均去重）
        val dedupKey = when {
            update.kind == "message" -> update.messageId?.takeIf { it.isNotBlank() }
                ?: update.runId?.takeIf { it.isNotBlank() }?.plus("#").plus(update.text.hashCode().toString())
            else -> "${update.kind}#${update.sessionKey}#${update.text.take(80).hashCode()}"
        }
        if (dedupKey != null) {
            if (!ocServerMessageKeys.add(dedupKey)) return
            if (ocServerMessageKeys.size > 200) {
                val drop = ocServerMessageKeys.first()
                ocServerMessageKeys.remove(drop)
            }
        }

        when (update.kind) {
            "message" -> {
                // 模型回退恢复消息：清除卡片回退标记
                if (isFallbackCleared) {
                    val existing = _ui.value.ocSessionNotices.firstOrNull { it.sessionKey == update.sessionKey }
                    if (existing != null && existing.modelFallback) {
                        val notices = _ui.value.ocSessionNotices.map {
                            if (it.sessionKey == update.sessionKey) it.copy(modelFallback = false, modelFallbackAt = 0L) else it
                        }
                        _ui.update { it.copy(ocSessionNotices = notices) }
                    }
                }
                appendCommand(
                    command = "OpenClaw · $label",
                    lines = update.text.lines(),
                    result = null,
                    isAiReply = true,
                    captureReminder = false
                )
            }
            "compact" -> appendCommand(
                command = "OpenClaw · $label",
                lines = emptyList(),
                result = null,
                isAiReply = false,
                collapsible = false,
                captureReminder = false,
                processLines = listOf(
                    str(R.string.core_oc_line_compacted) +
                        (if (update.detail.isNotBlank()) " · ${update.detail}" else "")
                )
            )
            "reset" -> appendCommand(
                command = "OpenClaw · $label",
                lines = emptyList(),
                result = null,
                isAiReply = false,
                collapsible = false,
                captureReminder = false,
                processLines = listOf(str(R.string.core_oc_line_reset))
            )
            "error" -> appendCommand(
                command = "OpenClaw · $label",
                lines = emptyList(),
                result = CliCommandResult(failed = true, durationMs = 0L),
                isAiReply = false,
                collapsible = false,
                captureReminder = false,
                processLines = listOf(
                    str(
                        R.string.core_line_prefixed,
                        update.text.ifBlank { str(R.string.core_oc_session_run_failed) }
                    )
                )
            )
        }
    }

    private fun restoreHistory() {
        val startVersion = historyVersion.get()
        viewModelScope.launch(Dispatchers.IO) {
            val saved = historyStore.load()
            val maxId = saved.filterIsInstance<CliHistoryEntry.Command>().maxOfOrNull { it.id } ?: 0L
            commandSeq.updateAndGet { maxOf(it, maxId) }
            if (saved.isEmpty()) return@launch
            _ui.update { state ->
                if (historyVersion.get() != startVersion) state else state.copy(history = saved)
            }
        }
    }

    private fun scheduleHistorySave() {
        historyVersion.incrementAndGet()
        historyDirty.set(true)
        historySaveJob?.cancel()
        historySaveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(250L)
            historyStore.save(_ui.value.history)
            historyDirty.set(false)
        }
    }

    override fun onCleared() {
        historySaveJob?.cancel()
        if (historyDirty.get()) {
            historyStore.save(_ui.value.history)
            historyDirty.set(false)
        }
        super.onCleared()
    }

    fun refreshSummary() {
        viewModelScope.launch(Dispatchers.IO) {
            val s = _ui.value.settings
            val unread = if (canUseCapabilityLocally(s.capabilityLevels, AiCapability.SMS) &&
                clickey.system.hasPermission(android.Manifest.permission.READ_SMS)
            ) {
                clickey.system.recentSms(100).count { !it.read }
            } else 0
            val events = if (canUseCapabilityLocally(s.capabilityLevels, AiCapability.CALENDAR)) {
                clickey.system.upcomingEvents(1, 8)
            } else emptyList()
            val evText = events.firstOrNull()?.let { "${clickey.system.formatTime(it.start)} ${it.title}" }.orEmpty()
            _ui.update { it.copy(smsUnread = unread, nextEvent = evText, upcomingEvents = events) }
        }
    }

    fun refreshApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val apps = clickey.appRepo.loadApps()
            _ui.update { state ->
                val filtered = filterApps(apps, state.cliText)
                state.copy(allApps = apps, filteredApps = filtered, selectedIndex = 0)
            }
        }
    }

    private fun filterApps(apps: List<AppInfo>, query: String): List<AppInfo> {
        val q = com.clickey.launcher.data.PhoneInput.normalizeSymbols(query).trim()
        if (q.isEmpty()) return emptyList()
        if (q.startsWith("/") || q.first() in "@:#!*+-" || q.contains(" ")) return emptyList()
        val first = q.lowercase()
        if (first in builtinNames) return emptyList()
        return com.clickey.launcher.data.rankApps(apps, first, lastUsedAt = { clickey.appRepo.lastLaunchTime(it) })
    }

    fun isPhoneQuery(query: String): Boolean =
        com.clickey.launcher.data.PhoneInput.isPhoneQuery(query)

    private fun filterContacts(query: String): Pair<List<com.clickey.launcher.data.ContactInfo>, Boolean> {
        if (!isPhoneQuery(query)) return emptyList<com.clickey.launcher.data.ContactInfo>() to false
        return searchContacts(query.trimStart().drop(1).trim())
    }

    private fun searchContacts(q: String): Pair<List<com.clickey.launcher.data.ContactInfo>, Boolean> {
        if (q.isEmpty() || q.equals("log", true)) {
            return emptyList<com.clickey.launcher.data.ContactInfo>() to false
        }
        if (!canUseCapabilityLocally(_ui.value.settings.capabilityLevels, AiCapability.CONTACTS)) {
            return emptyList<com.clickey.launcher.data.ContactInfo>() to false
        }
        if (!clickey.system.hasPermission(android.Manifest.permission.READ_CONTACTS)) {
            return emptyList<com.clickey.launcher.data.ContactInfo>() to true
        }
        if (allContacts.isEmpty()) refreshContacts()
        return com.clickey.launcher.data.ContactSearch.search(allContacts, q) to false
    }

    fun refreshContacts() {
        if (!canUseCapabilityLocally(_ui.value.settings.capabilityLevels, AiCapability.CONTACTS)) return
        if (!clickey.system.hasPermission(android.Manifest.permission.READ_CONTACTS)) {
            if (_ui.value.screen == Screen.PHONE) {
                _ui.update { it.copy(contactsPermissionNeeded = true) }
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            allContacts = clickey.system.loadContacts()
            val cur = _ui.value
            if (isPhoneQuery(cur.cliText)) {
                val (contacts, permNeeded) = filterContacts(cur.cliText)
                _ui.update { it.copy(filteredContacts = contacts, contactsPermissionNeeded = permNeeded) }
            } else if (cur.screen == Screen.PHONE) {
                val (contacts, permNeeded) = searchContacts(cur.phoneQuery)
                _ui.update { it.copy(filteredContacts = contacts, contactsPermissionNeeded = permNeeded) }
            }
        }
    }

    fun onPhoneQueryChange(text: String) {
        val normalized = com.clickey.launcher.data.PhoneInput.normalizeSymbols(text)
        // 「添加到联系人」模式下输入的是姓名，不做字母→数字转译，否则无法输入文字
        // 且强制只按姓名匹配（不按号码），避免出现数字串干扰的联想结果
        val inAddContact = _ui.value.addContactPendingNumber != null
        val converted = if (inAddContact) normalized
        else com.clickey.launcher.data.PhoneInput.lettersToDigits(normalized)
        val (contacts, permNeeded) = if (inAddContact) {
            searchContactsByNameOnly(converted.trim())
        } else {
            searchContacts(converted.trim())
        }
        _ui.update {
            it.copy(
                phoneQuery = converted,
                filteredContacts = contacts,
                contactsPermissionNeeded = permNeeded,
                selectedIndex = 0
            )
        }
    }

    /** 仅按姓名匹配联系人（addContact 模式下输入姓名时用），按 contactId 去重避免同一名片多号码重复出现 */
    private fun searchContactsByNameOnly(q: String): Pair<List<com.clickey.launcher.data.ContactInfo>, Boolean> {
        if (q.isEmpty()) return emptyList<com.clickey.launcher.data.ContactInfo>() to false
        if (!canUseCapabilityLocally(_ui.value.settings.capabilityLevels, AiCapability.CONTACTS)) {
            return emptyList<com.clickey.launcher.data.ContactInfo>() to false
        }
        if (!clickey.system.hasPermission(android.Manifest.permission.READ_CONTACTS)) {
            return emptyList<com.clickey.launcher.data.ContactInfo>() to true
        }
        if (allContacts.isEmpty()) refreshContacts()
        val matched = allContacts.mapNotNull { c ->
            val nameScore = com.clickey.launcher.data.ContactSearch.nameScoreFor(c, q)
            nameScore?.let { c to it }
        }.sortedBy { it.first.name.lowercase() }
            .distinctBy { it.first.id } // 同一 contactId 只保留首个（号码行）
            .take(6)
            .map { it.first }
        return matched to false
    }

    fun appendPhoneChar(char: Char) {
        if (_ui.value.screen != Screen.PHONE) return
        onPhoneQueryChange(_ui.value.phoneQuery + char)
    }

    /** 设置号码（来自系统发送短信入口）。 */
    fun setPhoneNumber(number: String) {
        if (number.isBlank()) return
        onPhoneQueryChange(number)
    }

    fun deleteLastPhoneChar() {
        val state = _ui.value
        val cur = state.phoneQuery
        // 「添加到联系人」模式下输入为空时，退格 = 取消该模式
        if (state.addContactPendingNumber != null && cur.isEmpty()) {
            cancelAddContact()
            return
        }
        if (cur.isNotEmpty()) onPhoneQueryChange(cur.dropLast(1))
    }

    fun submitPhoneQuery() {
        val state = _ui.value
        val q = state.phoneQuery.trim()
        if (q.isEmpty() || q.equals("log", true)) return
        // 「新增联系人」模式：把当前输入当作姓名，配合 addContactPendingNumber 写入
        val pendingNumber = state.addContactPendingNumber
        if (pendingNumber != null) {
            if (q.isBlank()) {
                cancelAddContact()
                return
            }
            // 若姓名匹配到已有联系人，把号码追加到该联系人；否则新建
            val matched = state.filteredContacts.firstOrNull { it.name.equals(q, ignoreCase = true) }
            _ui.update {
                it.copy(
                    phoneQuery = "",
                    filteredContacts = emptyList(),
                    selectedIndex = 0,
                    addContactPendingNumber = null
                )
            }
            viewModelScope.launch(Dispatchers.IO) {
                val msg = if (matched != null) {
                    val ok = clickey.system.addPhoneToContact(matched.id, pendingNumber)
                    if (ok) str(R.string.core_contact_appended, matched.name, pendingNumber)
                    else str(R.string.core_contact_append_failed)
                } else {
                    val ok = clickey.system.addContact(q, pendingNumber)
                    if (ok) str(R.string.core_contact_saved, q, pendingNumber)
                    else str(R.string.core_contact_save_failed)
                }
                appendOutput(msg)
            }
            return
        }
        if (com.clickey.launcher.data.PhoneInput.isDialableNumber(q)) {
            _ui.update { it.copy(phoneQuery = "", filteredContacts = emptyList(), selectedIndex = 0) }
            viewModelScope.launch(Dispatchers.IO) { clickey.system.placeCall(q) }
        } else {
            val contact = state.filteredContacts.getOrNull(state.selectedIndex) ?: state.filteredContacts.firstOrNull()
            if (contact != null) callContact(contact)
        }
    }

    /** 从 CLI 或 PhoneScreen 触发「添加到联系人」：跳转 PhoneScreen 并保存待写入号码 */
    fun navigateToAddContact(number: String) {
        if (number.isBlank()) return
        _ui.update {
            it.copy(
                addContactPendingNumber = number,
                phoneQuery = "",
                filteredContacts = emptyList(),
                selectedIndex = 0
            )
        }
        navigate(Screen.PHONE)
    }

    /** PhoneScreen 中点击候选列表底部「+ 添加到联系人」行 */
    fun startAddContact() {
        val q = _ui.value.phoneQuery.trim()
        val number = com.clickey.launcher.data.PhoneInput.parseNumberWithName(q)?.first
            ?: if (com.clickey.launcher.data.PhoneInput.isDialableNumber(q)) q else null
        if (number == null) return
        _ui.update {
            it.copy(
                addContactPendingNumber = number,
                phoneQuery = "",
                filteredContacts = emptyList(),
                selectedIndex = 0
            )
        }
    }

    fun cancelAddContact() {
        _ui.update {
            it.copy(
                addContactPendingNumber = null,
                phoneQuery = "",
                filteredContacts = emptyList(),
                selectedIndex = 0
            )
        }
    }

    /** addContact 模式下点按已有联系人：把待写入号码追加到该联系人；直接写失败时跳系统编辑页兜底 */
    fun appendToContact(contact: com.clickey.launcher.data.ContactInfo) {
        val pendingNumber = _ui.value.addContactPendingNumber ?: return
        _ui.update {
            it.copy(
                addContactPendingNumber = null,
                phoneQuery = "",
                filteredContacts = emptyList(),
                selectedIndex = 0
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = clickey.system.addPhoneToContact(contact.id, pendingNumber)
            val msg = if (ok) {
                str(R.string.core_contact_appended, contact.name, pendingNumber)
            } else {
                // 直接写失败（可能数据库损坏），跳系统编辑页让用户确认写入
                clickey.system.openEditContactToAddPhone(contact.id, pendingNumber)
                str(R.string.core_contact_write_failed_editor, pendingNumber)
            }
            appendOutput(msg)
        }
    }

    fun openDialer() {
        val q = _ui.value.phoneQuery.trim()
        clickey.system.openDialer(if (com.clickey.launcher.data.PhoneInput.isDialableNumber(q)) q else "")
    }

    fun openSmsApp() {
        clickey.system.openSmsApp()
    }

    fun requestContactsPermission() {
        clickey.cliEngine.permissionRequester?.invoke(arrayOf(android.Manifest.permission.READ_CONTACTS))
    }

    fun callContact(contact: com.clickey.launcher.data.ContactInfo) {
        _ui.update {
            it.copy(
                cliText = "",
                phoneQuery = "",
                filteredContacts = emptyList(),
                filteredApps = emptyList(),
                contactsPermissionNeeded = false,
                selectedIndex = 0
            )
        }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { clickey.system.placeCall(contact.phoneNumber) }
            appendOutput(
                if (ok) str(R.string.core_calling, contact.name, contact.phoneNumber)
                else str(R.string.core_call_failed, contact.phoneNumber)
            )
        }
    }

    fun setCliTouchMode(enabled: Boolean) {
        _ui.update { it.copy(cliTouchMode = enabled) }
    }

    fun appendCliChar(char: Char) {
        if (_ui.value.screen != Screen.HOME) return
        onCliTextChange(_ui.value.cliText + char)
    }

    fun deleteLastCliChar() {
        val cur = _ui.value.cliText
        if (cur.isNotEmpty()) onCliTextChange(cur.dropLast(1))
    }

    fun onCliTextChange(text: String) {
        val displayText = convertPhoneLetters(com.clickey.launcher.data.PhoneInput.normalizeSymbols(text))
        _ui.update { state ->
            val filtered = filterApps(state.allApps, displayText)
            val (contacts, permNeeded) = filterContacts(displayText)
            state.copy(
                cliText = displayText,
                filteredApps = filtered,
                filteredContacts = contacts,
                contactsPermissionNeeded = permNeeded,
                selectedIndex = 0
            )
        }
    }

    /**
     * 拨号上下文下把输入的字母按飞键映射转换为数字，
     * 使实体键盘与系统输入法输入字母后也能直接得到可拨号码。
     * 逐字符转换，保证增量输入时新追加的字母也能被转换；
     * 同时忽略输入法可能插入的空格，避免「z s」这类被打断的输入无法转换。
     */
    private fun convertPhoneLetters(text: String): String {
        val prefix = com.clickey.launcher.data.PhoneInput.normalizedPhonePrefix(text) ?: return text
        val leadingLen = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val leading = text.take(leadingLen)
        val body = text.trimStart().drop(1).filter { !it.isWhitespace() }
        if (body.isEmpty()) return text
        return leading + prefix + com.clickey.launcher.data.PhoneInput.lettersToDigits(body)
    }

    fun appendQuickPeriod() {
        if (_ui.value.screen != Screen.HOME) return
        _ui.update { state ->
            val cur = state.cliText
            val next = if (cur.endsWith(" ") && (cur.length < 2 || cur[cur.length - 2] != ' ')) {
                cur.dropLast(1) + ". "
            } else {
                cur + ". "
            }
            val filtered = filterApps(state.allApps, next)
            val (contacts, permNeeded) = filterContacts(next)
            state.copy(
                cliText = next,
                filteredApps = filtered,
                filteredContacts = contacts,
                contactsPermissionNeeded = permNeeded,
                selectedIndex = 0
            )
        }
    }

    fun moveSelection(delta: Int) {
        _ui.update { state ->
            val maxIndex = when {
                state.filteredApps.isNotEmpty() -> state.filteredApps.lastIndex
                state.filteredContacts.isNotEmpty() -> state.filteredContacts.lastIndex
                else -> return@update state
            }
            val next = (state.selectedIndex + delta).coerceIn(0, maxIndex)
            state.copy(selectedIndex = next)
        }
    }

    fun navigate(screen: Screen) {
        if (screen == Screen.OPENCLAW && _ui.value.settings.localMode) return
        _ui.update {
            it.copy(
                screen = screen,
                selectedIndex = 0,
                phoneQuery = if (screen == Screen.PHONE) "" else it.phoneQuery,
                filteredContacts = if (screen == Screen.PHONE) emptyList() else it.filteredContacts,
                contactsPermissionNeeded = if (screen == Screen.PHONE) {
                    !clickey.system.hasPermission(android.Manifest.permission.READ_CONTACTS)
                } else it.contactsPermissionNeeded
            )
        }
        if (screen == Screen.OPENCLAW) {
            clearOcSessionUpdates()
            loadOcHistory()
        }
    }

    fun goBack(): Boolean {
        val state = _ui.value
        return when {
            state.executing -> {
                cancelExecuting()
                true
            }
            state.replyingNotificationKey != null -> {
                setReplyingNotification(null)
                true
            }
            state.screen == Screen.SETTINGS_CLI_ADVANCED -> {
                _ui.update { it.copy(screen = Screen.SETTINGS_CLI) }
                true
            }
            state.screen == Screen.SETTINGS_CLI -> {
                _ui.update { it.copy(screen = Screen.SETTINGS) }
                true
            }
            state.screen == Screen.SETTINGS_SKILLS -> {
                _ui.update { it.copy(screen = Screen.SETTINGS) }
                true
            }
            state.screen == Screen.OPENCLAW -> {
                _ui.update { it.copy(screen = Screen.SETTINGS) }
                true
            }
            state.screen != Screen.HOME -> {
                _ui.update {
                    it.copy(
                        screen = Screen.HOME,
                        selectedIndex = 0,
                        phoneQuery = "",
                        filteredContacts = emptyList(),
                        contactsPermissionNeeded = false,
                        notificationDrawer = NotificationDrawerState.COLLAPSED
                    )
                }
                true
            }
            state.cliTouchMode -> {
                setCliTouchMode(false)
                true
            }
            state.cliText.isNotEmpty() -> {
                onCliTextChange("")
                true
            }
            state.notificationDrawer != NotificationDrawerState.COLLAPSED -> {
                setNotificationDrawer(NotificationDrawerState.COLLAPSED)
                true
            }
            else -> {
                // 展开态由列表滚动位置表示，此时枚举可能已是 COLLAPSED，仍要发出回顶请求
                setNotificationDrawer(NotificationDrawerState.COLLAPSED)
                false
            }
        }
    }

    fun submitCli() {
        val state = _ui.value
        val selected = state.filteredApps.getOrNull(state.selectedIndex)
        if (selected != null) {
            _ui.update { it.copy(cliText = "", filteredApps = emptyList(), selectedIndex = 0) }
            launchApp(selected.packageName)
            return
        }
        val input = state.cliText.trim()
        if (isPhoneQuery(input)) {
            val q = input.drop(1).trim()
            if (q.isNotEmpty() && !com.clickey.launcher.data.PhoneInput.isDialableNumber(q) && !q.equals("log", true)) {
                val contact = state.filteredContacts.getOrNull(state.selectedIndex) ?: state.filteredContacts.firstOrNull()
                if (contact != null) {
                    callContact(contact)
                    return
                }
            }
        }
        if (input.isEmpty()) {
            if (state.screen == Screen.HOME && state.notificationDrawer == NotificationDrawerState.COLLAPSED) {
                val firstNotif = state.notifications.firstOrNull()
                if (firstNotif != null) {
                    if (firstNotif.canReply) {
                        _ui.update { it.copy(cliTouchMode = false, replyingNotificationKey = firstNotif.key) }
                    } else {
                        openNotification(firstNotif.key)
                    }
                }
            }
            return
        }
        if (state.executing) return
        val pending = state.pendingSharedFile
        if (pending != null) {
            if (input.isBlank()) return
            _ui.update { it.copy(pendingSharedFile = null) }
            if (!java.io.File(pending.path).exists()) {
                _ui.update { it.copy(cliText = "") }
                appendCommand(
                    str(R.string.core_share_file),
                    listOf(str(R.string.core_staged_file_expired)),
                    CliCommandResult(failed = true)
                )
                return
            }
            if (state.settings.localMode) {
                _ui.update { it.copy(cliText = "") }
                com.clickey.launcher.data.SharedFileReader.deleteStaged(pending)
                return
            }
            val trimmed = input.trim()
            val isResetCmd = trimmed in setOf("/clear", "/cls", "/ai reset", "/ai clear", "/ai new")
            if (isResetCmd) {
                com.clickey.launcher.data.SharedFileReader.deleteStaged(pending)
                _ui.update { it.copy(cliText = "") }
                launchCliExecution(trimmed, trimmed, isAiSession = false)
            } else {
                launchCliExecution(
                    str(R.string.core_command_with_attachment, trimmed, pending.name),
                    trimmed,
                    isAiSession = true,
                    sharedFile = pending
                )
            }
            return
        }
        val displayInput = redactSensitiveCommand(input)
        val trimmedInput = input.trim()
        val isAiSession = !state.settings.localMode && (
            trimmedInput == "/ai" || trimmedInput.startsWith("/ai ") ||
                trimmedInput == "/ask" || trimmedInput.startsWith("/ask ") ||
                (!trimmedInput.startsWith("/") && com.clickey.launcher.cli.CliParser.isPlainAiCandidate(trimmedInput))
            )
        launchCliExecution(displayInput, input, isAiSession)
    }

    fun handleSharedContent(content: SharedContent) {
        _ui.value.pendingSharedFile?.let { old ->
            com.clickey.launcher.data.SharedFileReader.deleteStaged(old)
            _ui.update { it.copy(pendingSharedFile = null) }
        }
        navigate(Screen.HOME)
        setNotificationDrawer(NotificationDrawerState.HIDDEN)
        viewModelScope.launch {
            val settings = withContext(Dispatchers.IO) { clickey.settingsRepo.currentSettings() }
            if (_ui.value.executing) {
                content.stagedFiles.forEach { com.clickey.launcher.data.SharedFileReader.deleteStaged(it) }
                appendOutput(str(R.string.core_task_running_try_later))
                return@launch
            }
            if (settings.localMode) {
                content.stagedFiles.forEach { com.clickey.launcher.data.SharedFileReader.deleteStaged(it) }
                appendCommand(
                    str(R.string.core_share_prefix, content.displayLabel()),
                    listOf(str(R.string.core_local_mode_blocks_ai)),
                    CliCommandResult(failed = true)
                )
                return@launch
            }
            if (content.stagedFiles.isNotEmpty()) {
                val staged = content.stagedFiles.first()
                content.stagedFiles.drop(1).forEach { com.clickey.launcher.data.SharedFileReader.deleteStaged(it) }
                if (content.errors.isNotEmpty()) {
                    appendCommand(str(R.string.core_share_hint), content.errors, null)
                }
                _ui.update { it.copy(pendingSharedFile = staged, cliText = "") }
                val mimeLabel = staged.mimeType.ifBlank { str(R.string.core_unknown_type) }
                val sizeLabel = com.clickey.launcher.data.SharedFileReader.formatFileSize(staged.sizeBytes)
                appendCommand(
                    str(R.string.core_receive_file, staged.name),
                    listOf(
                        "$mimeLabel · $sizeLabel",
                        str(R.string.core_path, staged.path),
                        str(R.string.core_awaiting_instruction)
                    ),
                    null
                )
                return@launch
            }
            if (content.isEmpty) {
                appendCommand(
                    str(R.string.core_share_file),
                    content.errors.ifEmpty { listOf(str(R.string.core_no_processable_text)) },
                    CliCommandResult(failed = true)
                )
                return@launch
            }
            if (content.errors.isNotEmpty()) {
                appendCommand(str(R.string.core_share_hint), content.errors, null)
            }
            launchCliExecution(
                str(R.string.core_share_prefix, content.displayLabel()),
                "/ai ${content.buildAiPrompt()}",
                isAiSession = true
            )
        }
    }

    fun cancelPendingSharedFile() {
        val pending = _ui.value.pendingSharedFile ?: return
        com.clickey.launcher.data.SharedFileReader.deleteStaged(pending)
        _ui.update { it.copy(pendingSharedFile = null) }
    }

    private fun launchOcCliPending(
        displayInput: String,
        engineInput: String,
        sharedFile: com.clickey.launcher.data.PendingSharedFile?
    ) {
        // 若云端块已在且默认会话 running（重复发起/修正方向场景）：直接写历史，不创建 pending 块，但仍执行命令
        val defaultSessionKey = _ui.value.settings.openClawDefaultSession.ifBlank {
            _ui.value.settings.openClawSession.ifBlank { "main" }
        }
        val handoffMode = _ui.value.ocRunningSessions.contains(defaultSessionKey) &&
            _ui.value.ocCliPending.any { it.id == "server_default_run" }
        if (handoffMode) {
            ocHandedOff = true
            _ui.update {
                it.copy(
                    lastSessionFailed = false,
                    cliText = "",
                    filteredApps = emptyList(),
                    filteredContacts = emptyList(),
                    contactsPermissionNeeded = false
                )
            }
            // 写入两条历史：>我输入的内容 + 已请求修改方向
            appendCommand(
                command = displayInput,
                lines = emptyList(),
                result = null,
                isAiReply = false,
                collapsible = false
            )
            appendCommand(
                command = str(R.string.core_direction_change_requested),
                lines = emptyList(),
                result = null,
                isAiReply = false,
                collapsible = false
            )
        }
        val pendingId = if (handoffMode) "" else "oc_${ocCliPendingSeq.incrementAndGet()}"
        val startedAt = if (handoffMode) 0L else System.currentTimeMillis()
        if (!handoffMode) {
            _ui.update {
                it.copy(
                    lastSessionFailed = false,
                    cliText = "",
                    filteredApps = emptyList(),
                    filteredContacts = emptyList(),
                    contactsPermissionNeeded = false,
                    // 本地块创建：保留云端 server_default_run（短暂二者并存，等云端块更新接管）
                    ocCliPending = it.ocCliPending + OcCliPending(pendingId, displayInput, startedAt)
                )
            }
        }
        activeOcCliCount.incrementAndGet()
        viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            val sink = CliOutputSink(
                onLine = { line ->
                    _ui.update { s ->
                        s.copy(ocCliPending = s.ocCliPending.map { p ->
                            if (p.id == pendingId) p.copy(lines = (p.lines + line).takeLast(300), liveLine = "") else p
                        })
                    }
                },
                onLiveLine = { live ->
                    _ui.update { s ->
                        s.copy(ocCliPending = s.ocCliPending.map { p ->
                            if (p.id == pendingId) p.copy(liveLine = live) else p
                        })
                    }
                },
                onCommentaryDelta = { delta, replace ->
                    // commentary delta 增量片段直接落盘到 lines（白色正文），不经过 liveLine 预览
                    // 一律追加到最后一行（增量片段可能跨行，拆开追加）
                    _ui.update { s ->
                        s.copy(ocCliPending = s.ocCliPending.map { p ->
                            if (p.id != pendingId) return@map p
                            val mergedLines = if (p.lines.isEmpty()) {
                                delta.lines()
                            } else {
                                val merged = p.lines.last() + delta
                                p.lines.dropLast(1) + merged.lines()
                            }
                            p.copy(lines = mergedLines.takeLast(300))
                        })
                    }
                }
            )
            try {
                val effects = withContext(Dispatchers.IO) {
                    if (sharedFile != null) {
                        clickey.cliEngine.executeSharedFile(engineInput, sharedFile, sink)
                    } else {
                        clickey.cliEngine.execute(engineInput, sink)
                    }
                }
                val output = effects.filterIsInstance<CliEffect.Output>().lastOrNull()
                val failed = effects.filterIsInstance<CliEffect.Output>().any { it.result?.isError == true }
                val handedOff = ocHandedOff
                removeOcCliPending(pendingId)
                _ui.update { it.copy(lastSessionFailed = failed) }
                // 已被 server_default_run 接管：不写 output.lines（由云端块退场时统一落盘）
                if (!handedOff && output != null) {
                    appendCommand(
                        displayInput, output.lines, output.result, output.rawLines,
                        output.isAiReply, output.thinking, output.contextTokens,
                        collapsible = !isHelpCommand(engineInput),
                        processLines = output.processLines
                    )
                }
                effects.filterNot { it is CliEffect.Output }.forEach { handleEffects("", listOf(it)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                removeOcCliPending(pendingId)
                ocHandedOff = false
                throw e
            } catch (e: Exception) {
                removeOcCliPending(pendingId)
                ocHandedOff = false
                appendCommand(
                    displayInput,
                    listOf(str(R.string.core_execution_error, e.message)),
                    CliCommandResult(failed = true, durationMs = System.currentTimeMillis() - startMs)
                )
            } finally {
                // 未被接管时复位 handedOff；已接管时等 server_default_run 退场处理
                if (!ocHandedOff) ocHandedOff = false
                activeOcCliCount.decrementAndGet()
                refreshSummary()
            }
        }
    }

    private fun removeOcCliPending(id: String) {
        _ui.update { s -> s.copy(ocCliPending = s.ocCliPending.filterNot { it.id == id }) }
    }

    private fun launchCliExecution(
        displayInput: String,
        engineInput: String,
        isAiSession: Boolean,
        sharedFile: com.clickey.launcher.data.PendingSharedFile? = null
    ) {
        val extensionType: (String) -> String? = { alias ->
            extensions.value.firstOrNull { it.alias == alias }?.type
        }
        if (clickey.cliEngine.willRunOpenClawChat(engineInput, sharedFile != null, extensionType)) {
            launchOcCliPending(displayInput, engineInput, sharedFile)
            return
        }
        _ui.update {
            it.copy(
                executing = true,
                executingCommand = displayInput,
                executingIsAi = isAiSession,
                lastSessionFailed = false,
                runningLines = emptyList(),
                cliText = "",
                filteredApps = emptyList(),
                filteredContacts = emptyList(),
                contactsPermissionNeeded = false
            )
        }
        val startMs = System.currentTimeMillis()
        cliOcExecutionActive = true
        executingJob = viewModelScope.launch {
            try {
                clickey.cliEngine.outputListener = { line ->
                    _ui.update { s -> s.copy(runningLines = (s.runningLines + line).takeLast(200)) }
                }
                val effects = withContext(Dispatchers.IO) {
                    if (sharedFile != null) {
                        clickey.cliEngine.executeSharedFile(engineInput, sharedFile)
                    } else {
                        val invokesAi = clickey.cliEngine.willInvokeAi(engineInput)
                        if (invokesAi != isAiSession) _ui.update { it.copy(executingIsAi = invokesAi) }
                        clickey.cliEngine.execute(engineInput)
                    }
                }
                val failed = effects.filterIsInstance<CliEffect.Output>().any { it.result?.isError == true }
                if (isAiSession) _ui.update { it.copy(lastSessionFailed = failed) }
                val streamed = _ui.value.runningLines
                val aiOutput = if (isAiSession) effects.filterIsInstance<CliEffect.Output>().lastOrNull() else null
                if (aiOutput != null) {
                    appendCommand(
                        displayInput, aiOutput.lines, aiOutput.result, aiOutput.rawLines,
                        aiOutput.isAiReply, aiOutput.thinking, aiOutput.contextTokens,
                        collapsible = !isHelpCommand(engineInput),
                        processLines = aiOutput.processLines
                    )
                    effects.filterNot { it is CliEffect.Output }.forEach { handleEffects("", listOf(it)) }
                } else if (streamed.isNotEmpty()) {
                    var commandResult: CliCommandResult? = null
                    var parsedOutput: CliEffect.Output? = null
                    val remaining = effects.flatMap { eff ->
                        when (eff) {
                            is CliEffect.Output -> {
                                if (eff.result != null) commandResult = eff.result
                                if (eff.rawLines.isNotEmpty()) {
                                    parsedOutput = eff
                                    emptyList()
                                } else {
                                    val lines = eff.lines
                                    when {
                                        lines == streamed -> emptyList()
                                        lines.size >= streamed.size && lines.take(streamed.size) == streamed -> lines.drop(streamed.size)
                                        else -> lines
                                    }
                                }
                            }
                            else -> emptyList()
                        }
                    }
                    val parsed = parsedOutput
                    val allowCollapse = !isHelpCommand(engineInput)
                    if (parsed != null) {
                        appendCommand(displayInput, parsed.lines, commandResult, parsed.rawLines, parsed.isAiReply, parsed.thinking, parsed.contextTokens, collapsible = allowCollapse, processLines = parsed.processLines)
                    } else {
                        appendCommand(displayInput, streamed + remaining, commandResult, collapsible = allowCollapse)
                    }
                    effects.filterNot { it is CliEffect.Output }.forEach { handleEffects("", listOf(it)) }
                } else {
                    handleEffects(displayInput, effects)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                appendCommand(
                    displayInput,
                    _ui.value.runningLines,
                    CliCommandResult(cancelled = true, durationMs = System.currentTimeMillis() - startMs)
                )
                throw e
            } catch (e: Exception) {
                appendCommand(
                    displayInput,
                    _ui.value.runningLines + str(R.string.core_execution_error, e.message),
                    CliCommandResult(failed = true, durationMs = System.currentTimeMillis() - startMs)
                )
            } finally {
                clickey.cliEngine.outputListener = null
                cliOcExecutionActive = false
                _ui.update { it.copy(executing = false, executingCommand = "", executingIsAi = false, runningLines = emptyList()) }
            }
            refreshSummary()
        }
    }

    private fun appendCommand(
        command: String,
        lines: List<String>,
        result: CliCommandResult?,
        rawLines: List<String> = emptyList(),
        isAiReply: Boolean = false,
        thinking: String? = null,
        contextTokens: Long = 0L,
        collapsible: Boolean = true,
        captureReminder: Boolean = true,
        processLines: List<String> = emptyList()
    ) {
        if (command.isBlank() && lines.isEmpty() && result == null) return
        if (captureReminder && !isAiReply) {
            val normalizedCmd = command.trim().lowercase()
            if (normalizedCmd !in setOf("/reset", "/clear", "/cls", "/compact", "reset", "clear", "cls", "compact")) {
                if (command.isNotBlank()) captureCliReminder("> $command")
                lines.forEach { captureCliReminder(it) }
            }
        }
        val entry = if (command.isBlank()) {
            lines.map { CliHistoryEntry.Text(it) }
        } else {
            listOf(CliHistoryEntry.Command(commandSeq.incrementAndGet(), command, lines, result, rawLines, isAiReply, thinking, contextTokens, collapsible, processLines))
        }
        _ui.update { state ->
            state.copy(history = trimHistoryToBudget(state.history + entry))
        }
        scheduleHistorySave()
    }

    private suspend fun handleEffects(input: String, effects: List<CliEffect>) {
        val newLines = mutableListOf<String>()
        var rawLines = emptyList<String>()
        var isAiReply = false
        var thinking: String? = null
        var contextTokens = 0L
        var commandResult: CliCommandResult? = null
        var processLines = emptyList<String>()
        var clearFirst = false
        effects.forEach { effect ->
            when (effect) {
                is CliEffect.Output -> {
                    newLines.addAll(effect.lines)
                    if (effect.rawLines.isNotEmpty()) rawLines = effect.rawLines
                    if (effect.processLines.isNotEmpty()) processLines = effect.processLines
                    isAiReply = isAiReply || effect.isAiReply
                    if (effect.thinking != null) thinking = effect.thinking
                    if (effect.contextTokens > 0L) contextTokens = effect.contextTokens
                    if (effect.result != null) commandResult = effect.result
                }
                is CliEffect.Navigate -> navigate(effect.screen)
                is CliEffect.LaunchApp -> {
                    launchApp(effect.packageName)
                    newLines.clear()
                    rawLines = emptyList()
                    commandResult = null
                }
                CliEffect.Clear -> clearFirst = true
            }
        }
        if (clearFirst) {
            historySaveJob?.cancel()
            historyDirty.set(false)
            historyVersion.incrementAndGet()
            historyStore.clear()
            _ui.update { it.copy(history = emptyList()) }
        } else {
            appendCommand(input, newLines, commandResult, rawLines, isAiReply, thinking, contextTokens, collapsible = !isHelpCommand(input), processLines = processLines)
        }
    }

    private fun isHelpCommand(input: String): Boolean =
        input.trim().lowercase() in listOf("/help", "/h", "help")

    fun launchApp(packageName: String) {
        if (!clickey.appRepo.launch(packageName)) {
            appendOutput(str(R.string.core_launch_failed, packageName))
        }
    }

    fun toggleFavorite(packageName: String) {
        viewModelScope.launch {
            clickey.settingsRepo.toggleFavorite(packageName)
            refreshApps()
        }
    }

    fun openAppInfo(packageName: String) = clickey.appRepo.openAppInfo(packageName)

    fun addNote(content: String) {
        if (content.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { clickey.db.noteDao().insert(NoteEntity(content = content.trim())) }
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { clickey.db.noteDao().deleteById(id) }
    }

    fun addTodo(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { clickey.db.todoDao().insert(TodoEntity(text = text.trim())) }
    }

    fun toggleTodo(id: Long, done: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (done) clickey.db.todoDao().markDone(id) else clickey.db.todoDao().reopen(id)
        }
    }

    fun deleteTodo(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { clickey.db.todoDao().deleteById(id) }
    }

    fun saveOpenClaw(url: String, token: String, session: String) {
        // 网络检查：无网络时直接提示
        if (!clickey.hasNetworkConnection()) {
            val errMsg = str(R.string.core_no_network_for_pairing)
            _ui.update { it.copy(ocError = errMsg) }
            pushOcErrorToCli(str(R.string.core_pairing_failed), errMsg)
            return
        }
        viewModelScope.launch {
            val rawCode = url.trim()
            val parsed = if (rawCode.startsWith("oc-pair://") || rawCode.startsWith("{")) {
                com.clickey.launcher.openclaw.OpenClawPairingParser.parse(rawCode)
            } else null
            if (parsed != null) {
                clickey.settingsRepo.setOpenClawSession(session)
                val result = clickey.openClawRepo.pairFromCode(rawCode)
                val errMsg = result.exceptionOrNull()?.message
                _ui.update { it.copy(ocError = errMsg) }
                pushOcErrorToCli(str(R.string.core_pairing_failed), errMsg)
            } else {
                _ui.update { it.copy(ocError = null) }
                // 保留已持久化的 bootstrap/password/TLS 指纹，避免仅点「保存」就被覆盖为空
                val prev = _ui.value.settings
                clickey.settingsRepo.setOpenClaw(
                    url = url,
                    token = token,
                    bootstrapToken = prev.openClawBootstrapToken,
                    password = prev.openClawPassword,
                    tlsFingerprint = prev.openClawTlsFingerprint
                )
                clickey.settingsRepo.setOpenClawSession(session)
                if (url.isBlank()) {
                    clickey.ocClient.disconnect()
                } else {
                    clickey.ocClient.ensureConnected(
                        com.clickey.launcher.openclaw.OpenClawPairing(
                            url = url,
                            token = token,
                            bootstrapToken = prev.openClawBootstrapToken,
                            password = prev.openClawPassword,
                            tlsFingerprint = prev.openClawTlsFingerprint
                        )
                    )
                }
            }
            if (_ui.value.screen == Screen.OPENCLAW) loadOcHistory()
        }
    }

    fun pairOpenClawCode(raw: String) {
        if (raw.isBlank()) return
        // 网络检查：无网络时直接提示，不发起配对请求
        if (!clickey.hasNetworkConnection()) {
            val errMsg = str(R.string.core_no_network_for_pairing)
            _ui.update { it.copy(ocError = errMsg) }
            pushOcErrorToCli(str(R.string.core_pairing_failed), errMsg)
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(ocError = null) }
            val result = clickey.openClawRepo.pairFromCode(raw)
            if (result.isSuccess) {
                _ui.update { it.copy(ocError = null) }
                if (_ui.value.settings.openClawSession.isBlank()) {
                    clickey.settingsRepo.setOpenClawSession("main")
                }
                loadOcHistory()
            } else {
                val errMsg = result.exceptionOrNull()?.message ?: str(R.string.core_pairing_failed)
                _ui.update { it.copy(ocError = errMsg) }
                pushOcErrorToCli(str(R.string.core_pairing_failed), errMsg)
            }
        }
    }

    fun disconnectOpenClaw(clearConfig: Boolean = false) {
        viewModelScope.launch {
            if (clearConfig) {
                clickey.openClawRepo.disconnectAndClear()
            } else {
                // 已连接则断开；未连接则用已存配置重新连接
                if (clickey.ocClient.state.value == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED) {
                    clickey.ocClient.disconnect()
                } else {
                    val s = _ui.value.settings
                    if (s.openClawUrl.isNotBlank()) {
                        // 只有 node 掉线时聚合状态是 ERROR，ensureConnected 会判定「配置没变、又不是
                        // DISCONNECTED」直接返回，导致重连接钮没反应。这里先整体断开（Gateway + 节点），
                        // 再按已存配置把两条连接一起重新建立。
                        clickey.ocClient.disconnect()
                        clickey.ocClient.ensureConnected(
                            s.openClawUrl, s.openClawToken, s.openClawBootstrapToken,
                            s.openClawPassword, s.openClawTlsFingerprint
                        )
                    }
                }
            }
            clearOcSessionUpdates()
            _ui.update { it.copy(ocMessages = emptyList(), ocStreaming = emptyMap(), ocLoading = false) }
        }
    }

    fun selectOcSession(key: String) {
        clearOcSessionUpdates(key)
        viewModelScope.launch {
            clickey.settingsRepo.setOpenClawSession(key)
            loadOcHistory()
        }
    }

    fun dismissOcSessionUpdate(sessionKey: String? = null) {
        clearOcSessionUpdates(sessionKey)
    }

    fun openOcSession(key: String) {
        clearOcSessionUpdates(key)
        viewModelScope.launch {
            clickey.settingsRepo.setOpenClawSession(key)
            loadOcHistory()
        }
        // 让 OpenClaw 页直接切到聊天标签，而不是停在状态页
        _ui.update { it.copy(ocChatRequestToken = System.currentTimeMillis()) }
        navigate(Screen.OPENCLAW)
    }

    /** 状态栏「OC: N 活跃」点击：打开最近更新过的那个活跃会话 */
    fun openLatestActiveOcSession() {
        val st = _ui.value
        val running = st.ocRunningSessions
        if (running.isEmpty()) return
        val latest = st.ocSessions.filter { it.key in running }.maxByOrNull { it.updatedAt }?.key
            ?: running.first()
        openOcSession(latest)
    }

    /** OpenClaw 页消费掉「本次要直接进聊天」的请求，之后再从别的入口进来仍落到状态页 */
    fun consumeOcChatRequest() {
        _ui.update { it.copy(ocChatRequestToken = 0L) }
    }

    fun createOcSession(key: String? = null, agentId: String? = null, label: String? = null) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.createSession(key, agentId, label) }
                .onSuccess { res ->
                    clickey.openClawRepo.refreshSessions()
                    val newKey = res["key"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                        ?: res["session"]?.let { (it as? kotlinx.serialization.json.JsonObject)?.get("key")?.let { k -> (k as? kotlinx.serialization.json.JsonPrimitive)?.content } }
                    if (!newKey.isNullOrBlank()) clickey.settingsRepo.setOpenClawSession(newKey)
                    loadOcHistory()
                }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun deleteOcSession(key: String) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.deleteSession(key) }
                .onSuccess {
                    clickey.openClawRepo.refreshSessions()
                    val s = _ui.value.settings
                    if (s.openClawDefaultSession == key) clickey.settingsRepo.setOpenClawDefaultSession("")
                    if (s.openClawReminderSession == key) clickey.settingsRepo.setOpenClawReminderSession("")
                    if (s.openClawSession == key) {
                        val fallback = s.openClawDefaultSession.takeIf { it.isNotBlank() && it != key } ?: "main"
                        clickey.settingsRepo.setOpenClawSession(fallback)
                        loadOcHistory()
                    }
                }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun setOcDefaultSession(key: String) {
        viewModelScope.launch {
            clickey.settingsRepo.setOpenClawDefaultSession(key)
            if (key.isNotBlank()) {
                clearOcSessionUpdates(key)
                clickey.settingsRepo.setOpenClawSession(key)
                loadOcHistory()
            }
        }
    }

    fun setOcReminderSession(key: String) {
        val normalized = key.trim()
        viewModelScope.launch {
            clickey.settingsRepo.setOpenClawReminderSession(normalized)
            if (normalized.isNotEmpty()) {
                clearOcSessionUpdates(normalized)
                val current = _ui.value.settings.openClawUnmutedSessions
                if (current.contains(normalized)) {
                    clickey.settingsRepo.setOpenClawUnmutedSessions(LinkedHashSet(current).apply { remove(normalized) })
                }
            }
        }
    }

    fun setOcNotificationSession(key: String) {
        viewModelScope.launch { clickey.settingsRepo.setOpenClawNotificationSession(key) }
    }

    fun setOcSessionModel(key: String, modelRef: String?) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.setSessionModel(key, modelRef) }
                .onSuccess { clickey.openClawRepo.refreshSessions() }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun setOcSessionThinking(key: String, level: String) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.setSessionThinking(key, level) }
                .onSuccess { clickey.openClawRepo.refreshSessions() }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun setOpenClawNotificationForwarding(enabled: Boolean) {
        viewModelScope.launch { clickey.settingsRepo.setOpenClawNotificationForwarding(enabled) }
    }

    fun setLocationServiceEnabled(enabled: Boolean) {
        viewModelScope.launch { clickey.settingsRepo.setLocationServiceEnabled(enabled) }
    }

    fun setLocationPlugin(packageName: String, signature: String) {
        viewModelScope.launch { clickey.settingsRepo.setLocationPlugin(packageName, signature) }
    }

    fun toggleOcPinSession(key: String) {
        val current = _ui.value.settings.openClawPinnedSessions
        val next = LinkedHashSet(current)
        if (!next.remove(key)) next.add(key)
        viewModelScope.launch { clickey.settingsRepo.setOpenClawPinnedSessions(next) }
    }

    fun toggleOcMuteSession(key: String) {
        val state = _ui.value
        val session = state.ocSessions.firstOrNull { it.key == key }
        val reminderKey = state.settings.openClawReminderSession.trim()
        val defaultMuted = (reminderKey.isNotEmpty() && reminderKey == key) ||
            if (session != null) {
                com.clickey.launcher.openclaw.isOcDefaultMutedSession(session)
            } else {
                com.clickey.launcher.openclaw.ocKeyLooksAutomation(key)
            }
        val currentlyMuted = isOcSessionMuted(state.settings, key, session)
        val nextMuted = LinkedHashSet(state.settings.openClawMutedSessions)
        val nextUnmuted = LinkedHashSet(state.settings.openClawUnmutedSessions)
        if (currentlyMuted) {
            nextMuted.remove(key)
            if (defaultMuted) nextUnmuted.add(key) else nextUnmuted.remove(key)
            clearOcSessionUpdates(key)
        } else {
            nextMuted.add(key)
            nextUnmuted.remove(key)
        }
        viewModelScope.launch {
            clickey.settingsRepo.setOpenClawMutedSessions(nextMuted)
            clickey.settingsRepo.setOpenClawUnmutedSessions(nextUnmuted)
        }
    }

    fun compactOcSession(key: String) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.compactSession(key) }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun setOcSessionMode(key: String, mode: String) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.setSessionPermissionMode(key, mode) }
                .onSuccess { clickey.openClawRepo.refreshSessions() }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun abortOcChat() {
        viewModelScope.launch {
            val session = _ui.value.settings.openClawDefaultSession.ifBlank {
                _ui.value.settings.openClawSession.ifBlank { "main" }
            }
            runCatching { clickey.ocClient.abortChat(session) }
            _ui.update { it.copy(ocLoading = false) }
        }
    }

    fun resolveOcApproval(id: String, decision: String, kind: String) {
        viewModelScope.launch {
            runCatching { clickey.ocClient.resolveApproval(id, decision, kind) }
                .onSuccess { clickey.ocClient.refreshApprovals() }
                .onFailure { e -> _ui.update { it.copy(ocError = e.message?.takeUnless { msg -> com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg) }) } }
        }
    }

    fun refreshOcApprovals() {
        viewModelScope.launch { runCatching { clickey.ocClient.refreshApprovals() } }
    }

    fun refreshOcHealth() {
        viewModelScope.launch { runCatching { clickey.ocClient.refreshHealth() } }
    }

    fun refreshOcUsage() {
        viewModelScope.launch { runCatching { clickey.ocClient.refreshUsage() } }
    }

    fun refreshOcSessions() {
        viewModelScope.launch {
            runCatching { clickey.openClawRepo.refreshSessionsForList() }
            runCatching { clickey.openClawRepo.refreshModelCatalog() }
        }
    }

    /** 展开会话列表时调用：只有这时候才值得去动服务器上的活动总结 */
    fun refreshOcSessionList() {
        viewModelScope.launch {
            runCatching { clickey.openClawRepo.refreshSessionsForList() }
        }
    }

    fun setLightTheme(light: Boolean) {
        viewModelScope.launch { clickey.settingsRepo.setLightTheme(light) }
    }

    fun deleteExtension(alias: String) {
        viewModelScope.launch(Dispatchers.IO) {
            clickey.db.extensionDao().delete(alias)
            clickey.cliEngine.packageManager.removeFiles(alias)
            clickey.settingsRepo.removeCliExtensionAuth(alias)
            val s = _ui.value.settings
            if (s.activeCliAlias.equals(alias, ignoreCase = true)) {
                val remaining = CliExtensionRuntime.aiCapableExtensions(clickey.db.extensionDao().observeAll().first())
                clickey.settingsRepo.setActiveCliAlias(remaining.firstOrNull()?.alias.orEmpty())
                if (remaining.isEmpty() && s.aiRuntimeMode == AiRuntimeMode.CLI) {
                    clickey.settingsRepo.setAiRuntimeMode(AiRuntimeMode.OPENCLAW)
                }
            }
        }
    }

    fun loadOcHistory() {
        val cfg = _ui.value.settings
        if (cfg.openClawUrl.isBlank()) return
        val sessionKey = cfg.openClawSession.ifBlank { "main" }
        ocMessageJob?.cancel()
        ocMessageJob = viewModelScope.launch {
            clickey.openClawRepo.observeMessages(sessionKey).collect { list ->
                _ui.update { st ->
                    st.copy(
                        ocMessages = list.map { m ->
                            OcChatMessage(
                                role = m.role,
                                text = m.text,
                                timestamp = m.timestamp,
                                id = m.localId,
                                pending = m.pending,
                                failed = m.failed
                            )
                        }
                    )
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                clickey.ocClient.ensureConnected(cfg.openClawUrl, cfg.openClawToken, cfg.openClawBootstrapToken, cfg.openClawPassword, cfg.openClawTlsFingerprint)
                if (clickey.ocClient.isReady) {
                    clickey.openClawRepo.refreshSessions()
                    clickey.openClawRepo.refreshModelCatalog()
                    clickey.openClawRepo.loadHistory(sessionKey, 50)
                }
            }
        }
    }

    fun sendOcMessage(text: String) {
        if (text.isBlank() || _ui.value.settings.localMode ||
            _ui.value.settings.aiRuntimeMode != AiRuntimeMode.OPENCLAW
        ) return
        val cfg = _ui.value.settings
        val sessionKey = cfg.openClawSession.ifBlank { "main" }
        sendOcMessageToSession(sessionKey, text)
    }

    fun sendOcMessageToSession(sessionKey: String, text: String) {
        val st = _ui.value
        val session = st.ocSessions.firstOrNull { it.key == sessionKey }
        val selectedModel = st.ocModels.firstOrNull { it.ref == com.clickey.launcher.openclaw.inferOcSessionModelRef(session) }
        val thinking = com.clickey.launcher.openclaw.resolveOcThinkingLevel(session, selectedModel)

        // 更新抽屉卡片为用户消息（正文显示灰色）
        val title = session?.label?.takeIf { it.isNotBlank() } ?: sessionKey
        val existing = st.ocSessionNotices.firstOrNull { it.sessionKey == sessionKey }
        val notice = OcSessionNotice(
            sessionKey = sessionKey,
            title = title,
            text = text.take(160),
            timestamp = System.currentTimeMillis(),
            isUserMessage = true
        )
        val notices = (listOf(notice) + st.ocSessionNotices.filter { it.sessionKey != sessionKey }).take(6)

        // 回复默认会话时同时写入 CLI 界面，格式与直接输入一致（灰色命令行）
        val defaultKey = st.settings.openClawDefaultSession.trim().ifBlank { "main" }
        if (sessionKey == defaultKey) {
            appendCommand(
                command = text,
                lines = emptyList(),
                result = null,
                isAiReply = false,
                captureReminder = false
            )
        }

        _ui.update { it.copy(ocSessionNotices = notices) }

        viewModelScope.launch {
            _ui.update { it.copy(ocLoading = true, ocError = null) }
            val ok = clickey.openClawRepo.sendMessage(sessionKey, text, thinking = thinking)
            if (!ok) {
                _ui.update {
                    it.copy(
                        ocLoading = false,
                        ocError = clickey.openClawRepo.lastError.value?.takeUnless { msg ->
                            com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(msg)
                        }
                    )
                }
            }
        }
    }

    fun retryOcOutbox() {
        viewModelScope.launch { runCatching { clickey.openClawRepo.flushOutbox() } }
    }

    companion object {
        private const val WEATHER_REFRESH_MS = 15 * 60_000L
    }
}
