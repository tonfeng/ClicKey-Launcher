package com.clickey.launcher.openclaw

import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.OcCacheDao
import com.clickey.launcher.data.OcMessageEntity
import com.clickey.launcher.data.OcOutboxEntity
import com.clickey.launcher.data.OcSessionEntity
import com.clickey.launcher.data.SettingsRepository
import androidx.room.withTransaction
import com.clickey.launcher.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

class OpenClawRepository(
    private val appContext: android.content.Context,
    private val settingsRepo: SettingsRepository,
    private val db: AppDatabase,
    val client: OpenClawClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao: OcCacheDao get() = db.ocCacheDao()
    private val flushMutex = Mutex()

    private fun str(resId: Int, vararg args: Any?): String = appContext.getString(resId, *args)

    /** 活动总结主动刷新：每会话限流记录 + 同时只跑一批 */
    private val summaryEnsureAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val summaryEnsureInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var latestSettings: LauncherSettings? = null
    private val notifyBurstTimestamps = ArrayDeque<Long>()

    private val _streaming = MutableStateFlow<Map<String, String>>(emptyMap())
    val streaming: StateFlow<Map<String, String>> = _streaming

    private val _activeRuns = MutableStateFlow<Map<String, String>>(emptyMap())
    val activeRuns: StateFlow<Map<String, String>> = _activeRuns

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private val _pairingInProgress = MutableStateFlow(false)
    val pairingInProgress: StateFlow<Boolean> = _pairingInProgress

    private val _sessionMeta = MutableStateFlow<Map<String, OcSession>>(emptyMap())
    private val _models = MutableStateFlow<List<OcModelOption>>(emptyList())
    val models: StateFlow<List<OcModelOption>> = _models

    val sessions: Flow<List<OcSession>> = combine(dao.observeSessions(), _sessionMeta) { list, meta ->
        list.map { entity ->
            val base = entity.toDomain()
            val live = meta[base.key]
            if (live == null) {
                base
            } else {
                base.copy(
                    model = live.model ?: base.model,
                    modelProvider = live.modelProvider,
                    thinkingLevel = live.thinkingLevel,
                    thinkingLevels = live.thinkingLevels,
                    thinkingDefault = live.thinkingDefault,
                    modelSelectionLocked = live.modelSelectionLocked,
                    summary = live.summary,
                    summaryState = live.summaryState,
                    summaryUpdatedAt = live.summaryUpdatedAt,
                    lastMessagePreview = live.lastMessagePreview,
                    createdActorType = live.createdActorType,
                    createdVia = live.createdVia,
                    rawLabel = live.rawLabel,
                    rawDisplayName = live.rawDisplayName,
                    subject = live.subject
                )
            }
        }
    }

    val nodeStates = client.nodeState
    val operatorHello = client.hello
    val healthFlow = client.health
    val usageFlow = client.usage
    val approvalsFlow = client.approvals

    val outboxCount: Flow<Int> = kotlinx.coroutines.flow.flow {
        while (true) {
            emit(dao.pendingOutbox().size)
            kotlinx.coroutines.delay(2_000L)
        }
    }

    init {
        client.onBootstrapConsumed = { pairing ->
            settingsRepo.setOpenClaw(
                pairing.url,
                pairing.token,
                "",
                pairing.password,
                pairing.tlsFingerprint
            )
        }
        scope.launch {
            settingsRepo.settings.collect { settings -> latestSettings = settings }
        }
        scope.launch {
            settingsRepo.settings
                .map { settings ->
                    OpenClawPairing(
                        url = settings.openClawUrl,
                        token = settings.openClawToken,
                        bootstrapToken = settings.openClawBootstrapToken,
                        password = settings.openClawPassword,
                        tlsFingerprint = settings.openClawTlsFingerprint
                    )
                }
                .distinctUntilChanged()
                .collect { pairing ->
                    if (pairing.url.isNotBlank()) {
                        client.ensureConnected(pairing)
                    } else {
                        client.disconnect()
                    }
                }
        }
        scope.launch {
            client.state.collect { state ->
                if (state == OcConnectionState.CONNECTED) {
                    _lastError.value = null
                    refreshSessions()
                    refreshModelCatalog()
                    flushOutbox()
                } else if (state == OcConnectionState.DISCONNECTED || state == OcConnectionState.ERROR) {
                    _activeRuns.value = emptyMap()
                    _streaming.value = emptyMap()
                }
            }
        }
        scope.launch {
            client.events.collect { ev -> handleChatEvent(ev) }
        }
        scope.launch {
            val trackedRuns = mutableSetOf<String>()
            client.gatewayEvents.collect { (event, payload) ->
                when (event) {
                    "sessions.changed" -> refreshSessions()
                    // agent 流事件是自动化/心跳轮唯一的活动信号：run 首帧与 lifecycle 结束各刷新一次
                    "agent" -> {
                        val runId = payload["runId"].str()?.takeIf { it.isNotBlank() } ?: return@collect
                        val stream = payload["stream"].str().orEmpty()
                        val phase = payload.obj("data")?.get("phase").str().orEmpty()
                        val ended = stream == "lifecycle" && (phase == "end" || phase == "error")
                        if (ended) {
                            if (trackedRuns.remove(runId)) refreshSessions()
                        } else if (trackedRuns.add(runId)) {
                            if (trackedRuns.size > 200) trackedRuns.clear()
                            refreshSessions()
                        }
                    }
                }
            }
        }
        scope.launch {
            var previous = emptyMap<String, com.clickey.launcher.service.ActiveNotification>()
            com.clickey.launcher.service.NotificationState.notifications.collect { list ->
                val current = list.associateBy { it.key }
                val settings = latestSettings
                val allowed = settings != null && !settings.localMode &&
                    settings.aiRuntimeMode == com.clickey.launcher.data.AiRuntimeMode.OPENCLAW &&
                    settings.openClawNotificationForwarding &&
                    com.clickey.launcher.data.hasSystemGrant(appContext, com.clickey.launcher.data.AiCapability.NOTIFICATIONS)
                if (allowed && client.nodeState.value == OcConnectionState.CONNECTED) {
                    for (key in previous.keys - current.keys) {
                        previous[key]?.takeIf { forwardableNotification(it) }?.let { forwardNotification("removed", it) }
                    }
                    for ((key, n) in current) {
                        if (!forwardableNotification(n)) continue
                        val old = previous[key]
                        if (old == null || old.text != n.text || old.count != n.count) {
                            forwardNotification("posted", n)
                        }
                    }
                }
                previous = current
            }
        }
    }

    private fun forwardableNotification(n: com.clickey.launcher.service.ActiveNotification): Boolean {
        if (n.packageName == appContext.packageName) return false
        return n.packageName !in ocForwardExcludedPackages
    }

    private fun forwardNotification(change: String, n: com.clickey.launcher.service.ActiveNotification) {
        val now = System.currentTimeMillis()
        synchronized(notifyBurstTimestamps) {
            while (notifyBurstTimestamps.isNotEmpty() && now - notifyBurstTimestamps.first() > 60_000L) {
                notifyBurstTimestamps.removeFirst()
            }
            if (notifyBurstTimestamps.size >= 30) return
            notifyBurstTimestamps.addLast(now)
        }
        val key = n.keys.firstOrNull() ?: n.key
        val configuredSession = latestSettings?.openClawNotificationSession?.trim().orEmpty()
        val targetSession = configuredSession.ifEmpty {
            client.hello.value?.mainSessionKey?.trim().orEmpty().ifEmpty { "main" }
        }
        val payload = buildJsonObject {
            put("change", change)
            put("key", key)
            put("sessionKey", targetSession)
            put("packageName", n.packageName)
            put("postTimeMs", n.postTime)
            put("isOngoing", false)
            put("isClearable", true)
            if (n.title.isNotBlank()) put("title", n.title.take(512))
            if (n.text.isNotBlank()) put("text", n.text.take(512))
        }
        scope.launch { client.nodeEvent("notifications.changed", payload) }
    }

    companion object {
        /** 会话元数据只告诉我们在跑、没给 runId（自动化/心跳轮）时的占位值 */
        private const val MANUAL_RUN_MARKER = "running"

        /** 同一会话主动刷新活动总结的最小间隔 */
        private const val SUMMARY_ENSURE_INTERVAL_MS = 60_000L

        private val ocForwardExcludedPackages = setOf(
            "com.discord",
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.thunderdog.challegram",
            "org.thoughtcrime.securesms"
        )
    }

    fun observeMessages(sessionKey: String): Flow<List<OcMessageEntity>> = dao.observeMessages(sessionKey)

    fun observeLatestMessage(sessionKey: String): Flow<OcMessageEntity?> = dao.observeLatestMessage(sessionKey)

    suspend fun pairFromCode(rawCode: String): Result<OpenClawPairing> {
        val parsed = OpenClawPairingParser.parse(rawCode)
            ?: return Result.failure(
                IllegalArgumentException(str(R.string.core_oc_pairing_code_invalid))
            )
        _pairingInProgress.value = true
        return try {
            // 先保存地址与凭据，设备审批等待期间也能自动重连
            settingsRepo.setOpenClaw(
                parsed.url,
                parsed.token,
                parsed.bootstrapToken,
                parsed.password,
                parsed.tlsFingerprint
            )
            client.applyPairing(parsed)
            val ok = client.connectPairing(parsed)
            if (ok) {
                Result.success(parsed)
            } else {
                val detail = client.lastError.value
                    ?: client.nodeLastError.value
                    ?: client.statusText.value.takeIf {
                        it.isNotBlank() &&
                            it != str(R.string.core_oc_status_reconnecting) &&
                            it != str(R.string.core_oc_status_not_connected)
                    }
                    ?: str(R.string.core_oc_pairing_failed_hint)
                Result.failure(IllegalStateException(detail))
            }
        } finally {
            _pairingInProgress.value = false
        }
    }

    suspend fun savePairing(pairing: OpenClawPairing) {
        settingsRepo.setOpenClaw(
            pairing.url,
            pairing.token,
            pairing.bootstrapToken,
            pairing.password,
            pairing.tlsFingerprint
        )
        client.ensureConnected(pairing)
    }

    suspend fun disconnectAndClear() {
        client.unpair()
        settingsRepo.setOpenClaw("", "")
        settingsRepo.setOpenClawDefaultSession("")
        settingsRepo.setOpenClawReminderSession("")
        settingsRepo.setOpenClawNotificationSession("")
        settingsRepo.setOpenClawNotificationForwarding(false)
        _models.value = emptyList()
        _sessionMeta.value = emptyMap()
    }

    suspend fun refreshSessions() {
        runCatching {
            val list = client.sessions()
            _sessionMeta.value = list.associateBy { it.key }
            dao.upsertSessions(list.map { it.toEntity() })
            // 运行状态以网关会话元数据为准：自动化/心跳轮不发 chat 事件，只能从这里拿到
            val next = _activeRuns.value.toMutableMap()
            list.forEach { session ->
                if (session.isRunActive()) {
                    next[session.key] = session.activeRunIds?.firstOrNull() ?: MANUAL_RUN_MARKER
                } else {
                    next.remove(session.key)
                }
            }
            _activeRuns.value = next
        }.onFailure { e ->
            _lastError.value = e.message
        }
    }

    /**
     * 打开会话列表时用：拉最新会话元数据，顺带让服务器补算过期的活动总结。
     * 总结平时没人看，所以只在真正展开列表时请求，避免后台反复发起。
     */
    suspend fun refreshSessionsForList() {
        refreshSessions()
        ensureStaleSummaries(_sessionMeta.value.values.toList())
    }

    /**
     * 会话列表里的「总结」是服务器按 transcript 生成的活动回顾，state=stale 表示服务器手里那份已过期。
     * 服务器不会自己重算，要客户端调 sessions.activitySummary.ensure 才会重新生成，所以这里补上。
     * 同一会话 60 秒内最多主动要一次，避免频繁请求。
     */
    private fun ensureStaleSummaries(sessions: List<OcSession>) {
        val now = System.currentTimeMillis()
        val stale = sessions
            .filter { it.summaryState == "stale" && it.summaryCanEnsure != false }
            .filter { now - (summaryEnsureAt[it.key] ?: 0L) > SUMMARY_ENSURE_INTERVAL_MS }
            .sortedByDescending { it.updatedAt }
            .take(20)
        if (stale.isEmpty()) return
        if (!summaryEnsureInFlight.compareAndSet(false, true)) return
        stale.forEach { summaryEnsureAt[it.key] = now }
        scope.launch {
            try {
                val refreshed = client.ensureActivitySummaries(stale)
                if (refreshed.isNotEmpty()) {
                    _sessionMeta.value = _sessionMeta.value.mapValues { (key, session) ->
                        val activity = refreshed[key] ?: return@mapValues session
                        session.copy(
                            summary = activity.text ?: session.summary,
                            summaryState = activity.state ?: session.summaryState,
                            summaryUpdatedAt = activity.updatedAt.takeIf { it > 0L } ?: session.summaryUpdatedAt
                        )
                    }
                }
            } finally {
                summaryEnsureInFlight.set(false)
            }
        }
    }

    suspend fun refreshModelCatalog() {
        runCatching {
            val res = client.modelsList()
            _models.value = parseOcModels(res)
        }.onFailure { e ->
            _lastError.value = e.message
        }
    }

    /**
     * 拉服务器最新历史并整体替换本地缓存：本地缓存只用于离线时显示，
     * 只要这次拉取成功就以服务器为准，避免本地 final_* 与服务器历史各存一份。
     * 还在发送 / 发送失败的本地消息不动。
     */
    suspend fun loadHistory(sessionKey: String, limit: Int = 50) {
        runCatching {
            val remote = client.history(sessionKey, limit)
            val entities = remote.map { msg ->
                // 服务端没给 id 时用内容算稳定 id，保证多次刷新不会插出重复行
                val stableId = msg.id ?: "h_${msg.role}_${msg.timestamp}_${msg.text.hashCode()}"
                OcMessageEntity(
                    sessionKey = sessionKey,
                    localId = stableId,
                    remoteId = msg.id,
                    role = msg.role,
                    text = msg.text,
                    timestamp = if (msg.timestamp > 0) msg.timestamp else System.currentTimeMillis()
                )
            }
            db.withTransaction {
                dao.clearSyncedMessages(sessionKey)
                dao.upsertMessages(entities)
            }
        }
    }

    suspend fun sendMessage(
        sessionKey: String,
        text: String,
        attachmentsJson: String? = null,
        thinking: String = "off"
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachmentsJson.isNullOrBlank()) return false
        val idempotency = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        dao.upsertMessages(
            listOf(
                OcMessageEntity(
                    sessionKey = sessionKey,
                    localId = "user_$idempotency",
                    role = "user",
                    text = trimmed,
                    timestamp = now,
                    pending = true
                )
            )
        )
        if (!client.isReady) {
            dao.enqueueOutbox(OcOutboxEntity(idempotency, sessionKey, trimmed, attachmentsJson, now))
            _lastError.value = str(R.string.core_oc_offline_message_queued)
            return false
        }
        return try {
            val attachments = attachmentsJson?.let {
                runCatching { ocJson.parseToJsonElement(it) as? kotlinx.serialization.json.JsonArray }.getOrNull()
            }
            client.sendChat(sessionKey, trimmed, attachments, idempotency, thinking)
            dao.markMessageState(sessionKey, "user_$idempotency", failed = false)
            true
        } catch (e: Exception) {
            dao.markMessageState(sessionKey, "user_$idempotency", failed = true)
            dao.enqueueOutbox(OcOutboxEntity(idempotency, sessionKey, trimmed, attachmentsJson, now))
            _lastError.value = e.message
            false
        }
    }

    suspend fun retryMessage(sessionKey: String, localId: String) {
        val items = dao.pendingOutbox().filter { it.sessionKey == sessionKey }
        if (items.isEmpty()) {
            dao.markMessageState(sessionKey, localId, failed = false)
        }
        flushOutbox()
    }

    suspend fun flushOutbox() = flushMutex.withLock {
        if (!client.isReady) return@withLock
        val pending = dao.pendingOutbox()
        for (item in pending) {
            try {
                val attachments = item.attachmentsJson?.let {
                    runCatching { ocJson.parseToJsonElement(it) as? kotlinx.serialization.json.JsonArray }.getOrNull()
                }
                client.sendChat(item.sessionKey, item.message, attachments, item.idempotencyKey)
                dao.removeOutbox(item.idempotencyKey)
                dao.markMessageState(item.sessionKey, "user_${item.idempotencyKey}", failed = false)
            } catch (_: Exception) {
                dao.bumpOutboxAttempt(item.idempotencyKey)
                break
            }
        }
    }

    private fun handleChatEvent(ev: OcEvent) {
        when (ev.state) {
            "status" -> {
                val runId = ev.runId
                if (runId != null) {
                    _activeRuns.value = _activeRuns.value + (ev.sessionKey to runId)
                }
            }
            "delta" -> {
                val runId = ev.runId
                if (runId != null) _activeRuns.value = _activeRuns.value + (ev.sessionKey to runId)
                val current = _streaming.value[ev.sessionKey].orEmpty()
                val next = if (ev.replace) ev.text else current + ev.text
                _streaming.value = _streaming.value + (ev.sessionKey to next)
            }
            "final" -> {
                val finalText = if (ev.phase == "commentary") "" else ev.text.ifBlank { _streaming.value[ev.sessionKey].orEmpty() }
                if (finalText.isNotBlank()) {
                    scope.launch {
                        dao.upsertMessages(
                            listOf(
                                OcMessageEntity(
                                    sessionKey = ev.sessionKey,
                                    localId = "final_${ev.runId ?: System.currentTimeMillis()}",
                                    role = "assistant",
                                    text = finalText,
                                    timestamp = System.currentTimeMillis()
                                )
                            )
                        )
                    }
                }
                _streaming.value = _streaming.value - ev.sessionKey
                _activeRuns.value = _activeRuns.value - ev.sessionKey
                scope.launch { refreshSessions() }
            }
            "aborted", "error" -> {
                if (ev.state == "error") {
                    val err = ev.error
                    _lastError.value = err ?: str(R.string.core_oc_session_error)
                }
                _streaming.value = _streaming.value - ev.sessionKey
                _activeRuns.value = _activeRuns.value - ev.sessionKey
            }
        }
    }

    suspend fun shareFileToSession(sessionKey: String, fileName: String, mimeType: String, bytes: ByteArray, caption: String) {
        val maxBytes = client.hello.value?.maxAttachmentBytes ?: (10L * 1024 * 1024)
        require(bytes.size <= maxBytes) { str(R.string.core_oc_attachment_too_large) }
        val attachment = buildJsonObject {
            put("type", "file")
            put("fileName", fileName)
            put("mimeType", mimeType)
            put("sizeBytes", bytes.size)
            put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
        }
        val arr = kotlinx.serialization.json.JsonArray(listOf(attachment))
        val ok = sendMessage(sessionKey, caption.ifBlank { str(R.string.core_oc_attachment_prompt, fileName) }, arr.toString())
        if (!ok && client.isReady) error(client.lastErrorOrDefault())
    }

    private fun OpenClawClient.lastErrorOrDefault() =
        statusText.value.ifBlank { str(R.string.core_oc_send_failed) }

    private fun OcSessionEntity.toDomain() = OcSession(
        key = key,
        label = label,
        totalTokens = totalTokens,
        updatedAt = updatedAt,
        contextTokens = contextTokens,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        estimatedCostUsd = estimatedCostUsd,
        model = model,
        agentId = agentId,
        permissionMode = permissionMode
    )

    private fun OcSession.toEntity() = OcSessionEntity(
        key = key,
        label = label,
        totalTokens = totalTokens,
        contextTokens = contextTokens,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        estimatedCostUsd = estimatedCostUsd,
        model = model,
        agentId = agentId,
        permissionMode = permissionMode,
        updatedAt = updatedAt
    )
}
