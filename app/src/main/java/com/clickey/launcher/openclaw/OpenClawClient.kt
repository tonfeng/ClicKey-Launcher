package com.clickey.launcher.openclaw

import android.content.Context
import androidx.annotation.StringRes
import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

data class OcChatMessage(
    val role: String,
    val text: String,
    val timestamp: Long,
    val id: String? = null,
    val toolName: String? = null,
    val pending: Boolean = false,
    val failed: Boolean = false
)

data class OcThinkingLevel(
    val id: String,
    val label: String
)

data class OcModelOption(
    val id: String,
    val name: String,
    val provider: String = "",
    val available: Boolean? = null,
    val unavailableReason: String? = null,
    val thinkingLevels: List<OcThinkingLevel>? = null,
    val thinkingDefault: String? = null,
    val manualSelectionAllowed: Boolean? = null
) {
    val ref: String
        get() = if (provider.isBlank() || id.startsWith("$provider/")) id else "$provider/$id"
}

data class OcSession(
    val key: String,
    val label: String,
    val totalTokens: Long,
    val updatedAt: Long,
    val contextTokens: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0,
    val model: String? = null,
    val modelProvider: String? = null,
    val thinkingLevel: String? = null,
    val thinkingLevels: List<OcThinkingLevel>? = null,
    val thinkingDefault: String? = null,
    val modelSelectionLocked: Boolean? = null,
    val summary: String? = null,
    val summaryState: String? = null,
    val summaryUpdatedAt: Long = 0L,
    val summaryCanEnsure: Boolean? = null,
    val lastMessagePreview: String? = null,
    val agentId: String? = null,
    val permissionMode: String? = null,
    val status: String? = null,
    val createdActorType: String? = null,
    val createdVia: String? = null,
    val rawLabel: String? = null,
    val rawDisplayName: String? = null,
    val subject: String? = null,
    val hasActiveRun: Boolean? = null,
    val activeRunIds: List<String>? = null
)

/**
 * 服务器返回的活动总结（会话列表里的「总结：…」）。
 * state: current 最新 / stale 过期 / updating 生成中 / unavailable 不可用。
 */
data class OcActivitySummary(
    val text: String?,
    val state: String?,
    val updatedAt: Long
)

/**
 * 会话是否正在运行。与官方 Android 节点一致：状态为 queued/running 时视为运行中，
 * 没有 status 时以 hasActiveRun 为准。自动化/心跳轮不会产生 chat 事件，只能靠这份元数据感知。
 */
fun OcSession.isRunActive(): Boolean = when (status?.trim()?.lowercase()) {
    null, "" -> hasActiveRun == true
    "queued", "running" -> hasActiveRun ?: true
    else -> false
}

private val ocCronSessionKeyRegex = Regex("^(?:cron:|agent::*[^:]+:+cron:+[^:])")

fun isOcAutomationSession(session: OcSession): Boolean {
    val key = session.key.trim().lowercase()
    if (ocCronSessionKeyRegex.containsMatchIn(key)) return true
    return (session.createdVia == "run" || session.createdVia == "internal") &&
        session.createdActorType != "human" &&
        session.rawLabel.isNullOrBlank() &&
        session.rawDisplayName.isNullOrBlank() &&
        session.subject.isNullOrBlank()
}

fun isOcSystemSession(session: OcSession): Boolean = session.createdActorType == "system"

fun isOcDefaultMutedSession(session: OcSession): Boolean =
    isOcSystemSession(session) || isOcAutomationSession(session)

fun ocKeyLooksAutomation(key: String): Boolean =
    ocCronSessionKeyRegex.containsMatchIn(key.trim().lowercase())

fun inferOcSessionModelRef(session: OcSession?): String? {
    val model = session?.model?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val provider = session.modelProvider?.trim().orEmpty()
    return if (provider.isNotEmpty() && !model.startsWith("$provider/")) "$provider/$model" else model
}

fun ocThinkingOptions(session: OcSession?, selectedModel: OcModelOption?): List<OcThinkingLevel> =
    session?.thinkingLevels?.takeIf { it.isNotEmpty() }
        ?: selectedModel?.thinkingLevels.orEmpty()

fun resolveOcThinkingLevel(session: OcSession?, selectedModel: OcModelOption?): String {
    session?.thinkingLevel?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    selectedModel?.thinkingDefault?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    session?.thinkingDefault?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return "off"
}

/** 思考等级的字符串资源；未知等级返回 null，由调用方回退到服务端名称 */
@StringRes
fun ocThinkingDisplayLabelRes(id: String): Int? =
    when (id.trim().lowercase()) {
        "off" -> R.string.label_thinking_off
        "minimal" -> R.string.label_thinking_minimal
        "low" -> R.string.label_thinking_low
        "medium" -> R.string.label_thinking_medium
        "high" -> R.string.label_thinking_high
        "xhigh" -> R.string.label_thinking_xhigh
        "adaptive" -> R.string.label_thinking_adaptive
        "max" -> R.string.label_thinking_max
        else -> null
    }

fun ocThinkingDisplayLabel(id: String, serverLabel: String = ""): String =
    when (id.trim().lowercase()) {
        "off" -> rtText(R.string.label_thinking_off, "关闭")
        "minimal" -> rtText(R.string.label_thinking_minimal, "极低")
        "low" -> rtText(R.string.label_thinking_low, "低")
        "medium" -> rtText(R.string.label_thinking_medium, "中")
        "high" -> rtText(R.string.label_thinking_high, "高")
        "xhigh" -> rtText(R.string.label_thinking_xhigh, "极高")
        "adaptive" -> rtText(R.string.label_thinking_adaptive, "自适应")
        "max" -> rtText(R.string.label_thinking_max, "最大")
        else -> serverLabel.trim().ifBlank { id }
    }

fun inferOcSessionModelName(session: OcSession?, models: List<OcModelOption>): String {
    val ref = session?.model?.trim().orEmpty()
    if (ref.isEmpty()) return rtText(R.string.openclaw_follow_default, "跟随默认")
    val model = models.firstOrNull { it.ref == ref || it.id == ref }
    return model?.name?.takeIf { it.isNotBlank() } ?: ref
}

private fun parseOcThinkingLevels(element: JsonElement?): List<OcThinkingLevel>? {
    val arr = element as? JsonArray ?: return null
    return arr.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val id = obj["id"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val label = obj["label"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: id
        OcThinkingLevel(id = id, label = label)
    }.distinctBy { it.id }
}

internal fun parseOcModels(response: JsonObject): List<OcModelOption> {
    val arr = response.arr("models") ?: return emptyList()
    return arr.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val id = obj["id"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val name = obj["name"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: id
        OcModelOption(
            id = id,
            name = name,
            provider = obj["provider"].str()?.trim().orEmpty(),
            available = obj["available"].bool(),
            unavailableReason = obj["unavailableReason"].str(),
            thinkingLevels = parseOcThinkingLevels(obj["thinkingLevels"]),
            thinkingDefault = obj["thinkingDefault"].str(),
            manualSelectionAllowed = obj["manualSelectionAllowed"].bool()
        )
    }
}

data class OcEvent(
    val sessionKey: String,
    val state: String,
    val text: String,
    val thinking: String = "",
    val error: String? = null,
    val runId: String? = null,
    val replace: Boolean = false,
    val phase: String? = null,
    val totalTokens: Long? = null,
    val contextTokens: Long? = null
)

data class OcChatReply(
    val text: String,
    val thinking: String = "",
    val processLines: List<String> = emptyList(),
    val aborted: Boolean = false
)

data class OcToolEvent(
    val sessionKey: String,
    val runId: String?,
    val phase: String,
    val toolName: String,
    val summary: String
)

/**
 * 服务器侧会话更新。用于在 CLI 界面追加显示默认会话在服务端发生的变化。
 * kind 取值：message（新的会话内容）/ compact（已压缩）/ reset（已清除或重置）/ error（会话错误）
 */
data class OcSessionUpdate(
    val sessionKey: String,
    val kind: String,
    val text: String = "",
    val detail: String = "",
    val messageId: String? = null,
    val runId: String? = null
)

data class OcApproval(
    val id: String,
    val kind: String,
    val title: String,
    val detail: String,
    val command: String,
    val cwd: String?,
    val sessionKey: String?,
    val agentId: String?,
    val host: String?,
    val createdAtMs: Long,
    val expiresAtMs: Long?,
    val allowAlwaysAvailable: Boolean
)

class OpenClawClient(
    context: Context? = null,
    private val deviceStore: OpenClawDeviceStore = OpenClawDeviceStore(
        requireNotNull(context) { "Context required" }.applicationContext
    )
) {
    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OpenClawSocket.defaultHttpClient()
    private val appContext: Context =
        requireNotNull(context) { "Context required" }.applicationContext

    internal fun str(resId: Int, vararg args: Any?): String = appContext.getString(resId, *args)

    var nodeCommandHandler: NodeCommandHandler? = null
    var nodeCommandsProvider: (() -> List<String>)? = null
    var nodeCapsProvider: (() -> List<String>)? = null
    var nodePermissionsProvider: (() -> Map<String, Boolean>)? = null
    var onBootstrapConsumed: (suspend (OpenClawPairing) -> Unit)? = null

    /** 能力清单变化提示（由上层订阅，用于在 CLI 显示） */
    private val _nodeCapabilityChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val nodeCapabilityChanged: SharedFlow<Unit> = _nodeCapabilityChanged

    /** 上一次上报给服务端的能力指纹，用于检测能力变化 */
    @Volatile
    private var lastAdvertisedCapabilityFingerprint: String? = null

    private val operatorSocket = OpenClawSocket(deviceStore, appContext, http)
    private val nodeSocket = OpenClawSocket(deviceStore, appContext, http)

    private val connectMutex = Mutex()
    @Volatile
    private var activePairing: OpenClawPairing? = null

    // 聚合连接状态：operator + node 两条通道都 CONNECTED 才算在线
    private val _aggregatedState = MutableStateFlow(OcConnectionState.DISCONNECTED)
    val state: StateFlow<OcConnectionState> = _aggregatedState
    val statusText: StateFlow<String> = operatorSocket.statusText
    val lastError: StateFlow<String?> = operatorSocket.lastError
    val nodeState: StateFlow<OcConnectionState> = nodeSocket.state
    val nodeStatusText: StateFlow<String> = nodeSocket.statusText
    val nodeLastError: StateFlow<String?> = nodeSocket.lastError
    val hello: StateFlow<OcHelloInfo?> = operatorSocket.hello
    val nodeHello: StateFlow<OcHelloInfo?> = nodeSocket.hello

    private val _health = MutableStateFlow<JsonObject?>(null)
    val health: StateFlow<JsonObject?> = _health

    private val _usage = MutableStateFlow<JsonObject?>(null)
    val usage: StateFlow<JsonObject?> = _usage

    private val _events = MutableSharedFlow<OcEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<OcEvent> = _events

    private val _toolEvents = MutableSharedFlow<OcToolEvent>(extraBufferCapacity = 64)
    val toolEvents: SharedFlow<OcToolEvent> = _toolEvents

    private val _sessionUpdates = MutableSharedFlow<OcSessionUpdate>(extraBufferCapacity = 64)
    val sessionUpdates: SharedFlow<OcSessionUpdate> = _sessionUpdates

    private val _gatewayEvents = MutableSharedFlow<Pair<String, JsonObject>>(extraBufferCapacity = 128)
    val gatewayEvents: SharedFlow<Pair<String, JsonObject>> = _gatewayEvents

    private val _approvals = MutableStateFlow<List<OcApproval>>(emptyList())
    val approvals: StateFlow<List<OcApproval>> = _approvals

    val pendingApprovals: StateFlow<Int> = MutableStateFlow(0).also { flow ->
        clientScope.launch {
            _approvals.collect { flow.value = it.size }
        }
    }

    val isReady: Boolean get() = state.value == OcConnectionState.CONNECTED

    private val handoffContinuationBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        clientScope.launch {
            // 聚合 state：operator + node 两条通道状态
            // 两个都 CONNECTED → CONNECTED（绿）
            // 掉一个 → ERROR（红，表示部分故障）
            // 两个都掉 → DISCONNECTED（灰）
            combine(operatorSocket.state, nodeSocket.state) { op, node ->
                val opOk = op == OcConnectionState.CONNECTED
                val nodeOk = node == OcConnectionState.CONNECTED
                when {
                    opOk && nodeOk -> OcConnectionState.CONNECTED
                    opOk || nodeOk -> OcConnectionState.ERROR
                    else -> OcConnectionState.DISCONNECTED
                }
            }.collect { _aggregatedState.value = it }
        }
        clientScope.launch {
            // node 通道断开时，如果 operator 还在，主动触发 node 重连
            nodeSocket.state.collect { nodeState ->
                if (nodeState == OcConnectionState.CONNECTED) continueBootstrapHandoffIfReady()
                if (nodeState != OcConnectionState.CONNECTED &&
                    operatorSocket.state.value == OcConnectionState.CONNECTED
                ) {
                    nodeSocket.reconnectIfNeeded()
                }
            }
        }
        clientScope.launch {
            operatorSocket.events.collect { (event, payload) ->
                handleOperatorEvent(event, payload)
            }
        }
        clientScope.launch {
            nodeSocket.events.collect { (event, payload) ->
                _gatewayEvents.tryEmit(event to payload)
                if (event == "node.invoke" || event == "node.invoke.request") {
                    handleNodeInvoke(payload, viaNode = true)
                }
            }
        }
        clientScope.launch {
            operatorSocket.hello.collect { info ->
                if (info != null) {
                    refreshApprovals()
                    refreshHealth()
                    // 服务端记录的设备名不会随 connect 自动更新，需要显式改名
                    runCatching { syncDeviceLabel() }
                }
            }
        }
    }

    fun normalizeUrl(raw: String): String = com.clickey.launcher.cli.CliParser.normalizeGatewayUrl(raw)

    companion object {
        private val OPERATOR_SCOPES = listOf(
            "operator.admin",
            "operator.approvals",
            "operator.questions",
            "operator.read",
            "operator.talk.secrets",
            "operator.write"
        )

        /**
         * 与官方 buildOperatorConnectOptions 一致。服务端依据 caps 决定推送哪些数据，
         * 缺失会导致 health / presence / usage 等事件不下发。
         */
        private val OPERATOR_CAPS = listOf(
            "agent-kind",
            "usage-refreshing",
            "model-selection-policy",
            "presence-deltas",
            "health-summary",
            "question-form-message",
            "personal-session-pins"
        )
    }

    fun applyPairing(pairing: OpenClawPairing) {
        activePairing = pairing
    }

    suspend fun ensureConnected(url: String, token: String): Boolean {
        val normalized = normalizeUrl(url)
        if (normalized.isBlank()) {
            disconnect()
            _statusReset()
            return false
        }
        val existing = activePairing?.takeIf { normalizeUrl(it.url) == normalized }
        return ensureConnected(
            OpenClawPairing(
                url = normalized,
                token = token.trim(),
                bootstrapToken = existing?.bootstrapToken.orEmpty(),
                password = existing?.password.orEmpty(),
                tlsFingerprint = existing?.tlsFingerprint.orEmpty()
            )
        )
    }

    /**
     * 供仅持有 url/token 的调用方补齐配对信息（bootstrap/password/TLS 指纹）。
     * 进程重启后 activePairing 为空，TLS 指纹会丢失，导致 wss:// 自签证书握手失败。
     */
    suspend fun ensureConnected(
        url: String,
        token: String,
        bootstrapToken: String = "",
        password: String = "",
        tlsFingerprint: String = ""
    ): Boolean {
        val normalized = normalizeUrl(url)
        if (normalized.isBlank()) {
            disconnect()
            _statusReset()
            return false
        }
        val existing = activePairing?.takeIf { normalizeUrl(it.url) == normalized }
        return ensureConnected(
            OpenClawPairing(
                url = normalized,
                token = token.trim(),
                bootstrapToken = bootstrapToken.trim().ifEmpty { existing?.bootstrapToken.orEmpty() },
                password = password.trim().ifEmpty { existing?.password.orEmpty() },
                tlsFingerprint = tlsFingerprint.trim().ifEmpty { existing?.tlsFingerprint.orEmpty() }
            )
        )
    }

    suspend fun ensureConnected(pairing: OpenClawPairing): Boolean {
        val normalized = normalizeUrl(pairing.url)
        if (normalized.isBlank()) {
            disconnect()
            _statusReset()
            return false
        }
        val effective = pairing.copy(url = normalized)
        val current = state.value
        if (activePairing == effective && current != OcConnectionState.DISCONNECTED) {
            return current == OcConnectionState.CONNECTED
        }
        return connectPairing(effective)
    }

    suspend fun connectPairing(pairing: OpenClawPairing): Boolean = connectMutex.withLock {
        val normalized = normalizeUrl(pairing.url)
        if (normalized.isBlank()) return false
        val effective = pairing.copy(url = normalized)
        val unchanged = activePairing == effective &&
            state.value == OcConnectionState.CONNECTED
        if (unchanged) return true

        activePairing = effective
        nodeSocket.disconnect()
        val bootstrapOnly = effective.token.isBlank() &&
            effective.password.isBlank() &&
            effective.bootstrapToken.isNotBlank()
        if (bootstrapOnly) {
            val hasNodeToken = !deviceStore.storedDeviceToken(normalized, "node")?.first.isNullOrBlank()
            val hasOperatorToken = !deviceStore.storedDeviceToken(normalized, "operator")?.first.isNullOrBlank()
            if (!hasNodeToken || !hasOperatorToken) {
                // Official handoff: the node session redeems the bootstrap token and hello
                // returns role-specific device tokens for both node and operator.
                val bootstrapCfg = nodeSocketConfig(normalized, effective, bootstrapOnly = true)
                if (!nodeSocket.connect(bootstrapCfg)) return false
            }
            val opPairing = effective.copy(token = "", bootstrapToken = "", password = "")
            val opOk = operatorSocket.connect(
                OcSocketConfig(
                    url = normalized,
                    role = "operator",
                    token = "",
                    bootstrapToken = "",
                    password = "",
                    tlsFingerprint = effective.tlsFingerprint,
                    scopes = OPERATOR_SCOPES,
                    caps = OPERATOR_CAPS
                )
            )
            if (opOk) {
                val bothStored = !deviceStore.storedDeviceToken(normalized, "node")?.first.isNullOrBlank() &&
                    !deviceStore.storedDeviceToken(normalized, "operator")?.first.isNullOrBlank()
                if (bothStored) {
                    val retired = effective.copy(bootstrapToken = "")
                    activePairing = retired
                    onBootstrapConsumed?.invoke(retired)
                    // Replace the spent bootstrap config with the stored node device token.
                    nodeSocket.disconnect()
                    launchNodeConnect(opPairing)
                }
            }
            return opOk
        }
        val opOk = operatorSocket.connect(
            OcSocketConfig(
                url = normalized,
                role = "operator",
                token = effective.token,
                bootstrapToken = effective.bootstrapToken,
                password = effective.password,
                tlsFingerprint = effective.tlsFingerprint,
                scopes = OPERATOR_SCOPES,
                caps = OPERATOR_CAPS
            )
        )
        if (opOk) {
            launchNodeConnect(effective)
        }
        return opOk
    }

    private fun continueBootstrapHandoffIfReady() {
        val pairing = activePairing ?: return
        if (pairing.bootstrapToken.isBlank() || pairing.token.isNotBlank() || pairing.password.isNotBlank()) return
        if (!handoffContinuationBusy.compareAndSet(false, true)) return
        clientScope.launch {
            try {
                connectMutex.withLock {
                    val current = activePairing ?: return@withLock
                    if (current.bootstrapToken.isBlank() || current.token.isNotBlank() || current.password.isNotBlank()) {
                        return@withLock
                    }
                    val normalized = normalizeUrl(current.url)
                    val nodeToken = deviceStore.storedDeviceToken(normalized, "node")?.first?.takeIf { it.isNotBlank() }
                    val opToken = deviceStore.storedDeviceToken(normalized, "operator")?.first?.takeIf { it.isNotBlank() }
                    if (nodeToken == null || opToken == null) return@withLock
                    if (state.value == OcConnectionState.CONNECTED) return@withLock
                    val opOk = operatorSocket.connect(
                        OcSocketConfig(
                            url = normalized,
                            role = "operator",
                            token = "",
                            bootstrapToken = "",
                            password = "",
                            tlsFingerprint = current.tlsFingerprint,
                            scopes = OPERATOR_SCOPES,
                            caps = OPERATOR_CAPS
                        )
                    )
                    if (opOk) {
                        val retired = current.copy(bootstrapToken = "")
                        activePairing = retired
                        onBootstrapConsumed?.invoke(retired)
                        nodeSocket.disconnect()
                        launchNodeConnect(retired.copy(token = "", password = ""))
                    }
                }
            } finally {
                handoffContinuationBusy.set(false)
            }
        }
    }

    private fun nodeSocketConfig(
        normalizedUrl: String,
        pairing: OpenClawPairing,
        bootstrapOnly: Boolean
    ): OcSocketConfig = OcSocketConfig(
        url = normalizedUrl,
        role = "node",
        token = if (bootstrapOnly) "" else pairing.token,
        bootstrapToken = pairing.bootstrapToken,
        password = if (bootstrapOnly) "" else pairing.password,
        tlsFingerprint = pairing.tlsFingerprint,
        scopes = emptyList(),
        caps = nodeCapsProvider?.invoke().orEmpty(),
        commandsProvider = { nodeCommandsProvider?.invoke().orEmpty() },
        permissionsProvider = { nodePermissionsProvider?.invoke().orEmpty() }
    )

    /** 当前能力清单的指纹，用于检测手机能力是否发生变化 */
    private fun currentCapabilityFingerprint(): String {
        val cmds = nodeCommandsProvider?.invoke().orEmpty().sorted()
        val caps = nodeCapsProvider?.invoke().orEmpty().sorted()
        val perms = nodePermissionsProvider?.invoke().orEmpty().toSortedMap().map { "${it.key}=${it.value}" }
        return "c:${cmds.joinToString(",")}|p:${caps.joinToString(",")}|m:${perms.joinToString(",")}"
    }

    private fun launchNodeConnect(pairing: OpenClawPairing) {
        clientScope.launch {
            val cmds = nodeCommandsProvider?.invoke().orEmpty().distinct()
            if (cmds.isEmpty()) return@launch
            lastAdvertisedCapabilityFingerprint = currentCapabilityFingerprint()
            nodeSocket.connect(nodeSocketConfig(normalizeUrl(pairing.url), pairing, bootstrapOnly = false))
        }
    }

    /**
     * 检查能力清单是否变化。手机能力（如新授予权限）变化后，
     * 服务端看到的能力清单仍是上次连接时的快照，必须重连 node 才能更新。
     */
    suspend fun refreshNodeCapabilitiesIfChanged() {
        val pairing = activePairing ?: return
        if (nodeSocket.state.value != OcConnectionState.CONNECTED) return
        val fingerprint = currentCapabilityFingerprint()
        if (fingerprint == lastAdvertisedCapabilityFingerprint) return
        nodeSocket.disconnect()
        lastAdvertisedCapabilityFingerprint = fingerprint
        nodeSocket.connect(nodeSocketConfig(normalizeUrl(pairing.url), pairing, bootstrapOnly = false))
        _nodeCapabilityChanged.tryEmit(Unit)
    }

    suspend fun reconnectNode() {
        val pairing = activePairing ?: return
        nodeSocket.disconnect()
        launchNodeConnect(pairing)
    }

    suspend fun rpc(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long = OpenClawSocket.DEFAULT_RPC_TIMEOUT_MS
    ): JsonObject = operatorSocket.rpc(method, params, timeoutMs)

    suspend fun rpcLong(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long): JsonObject =
        operatorSocket.rpc(method, params, timeoutMs)

    suspend fun nodeEvent(event: String, payload: JsonObject) {
        if (nodeSocket.state.value != OcConnectionState.CONNECTED) return
        runCatching {
            nodeSocket.rpc("node.event", buildJsonObject {
                put("event", event)
                put("payload", payload)
            })
        }
    }

    private suspend fun handleOperatorEvent(event: String, payload: JsonObject) {
        _gatewayEvents.tryEmit(event to payload)
        when (event) {
            "chat" -> {
                val sessionKey = payload["sessionKey"].str() ?: "main"
                val chatState = payload["state"].str().orEmpty()
                val error = payload["errorMessage"].str() ?: payload["error"].str()
                val deltaText = payload["deltaText"].str()
                val replace = payload["replace"].bool() == true
                val payloadPhase = payload["phase"].str()
                val parsed = payload.obj("message")?.let { parseOcMessageParts(it, payloadPhase) }
                val phase = parsed?.phase ?: payloadPhase
                val text: String
                val thinking: String
                if (chatState == "delta") {
                    if (phase == "commentary") {
                        text = ""
                        thinking = deltaText ?: parsed?.thinking.orEmpty()
                    } else {
                        text = deltaText ?: parsed?.text.orEmpty()
                        thinking = parsed?.thinking.orEmpty()
                    }
                } else {
                    val parsedText = parsed?.text.orEmpty()
                    text = when {
                        parsed != null && phase == "commentary" -> ""
                        parsedText.isNotBlank() -> parsedText
                        deltaText != null -> deltaText
                        parsed == null -> extractOcText(payload["message"])
                        else -> ""
                    }
                    thinking = parsed?.thinking.orEmpty().ifBlank {
                        if (phase == "commentary") deltaText.orEmpty() else ""
                    }
                }
                val usage = payload.obj("usage")
                _events.tryEmit(
                    OcEvent(
                        sessionKey = sessionKey,
                        state = chatState,
                        text = text,
                        thinking = thinking,
                        error = error,
                        runId = payload["runId"].str(),
                        replace = replace,
                        phase = phase,
                        totalTokens = usage?.get("totalTokens").long(),
                        contextTokens = usage?.get("contextTokens").long()
                    )
                )
            }
            "agent" -> {
                val stream = payload["stream"].str().orEmpty()
                if (stream == "tool" || payload["toolName"].str() != null || payload.obj("data")?.get("toolName").str() != null) {
                    val data = payload.obj("data")
                    _toolEvents.tryEmit(
                        OcToolEvent(
                            sessionKey = payload["sessionKey"].str().orEmpty(),
                            runId = payload["runId"].str(),
                            phase = data?.get("phase").str() ?: stream,
                            toolName = data?.get("toolName").str() ?: data?.get("name").str().orEmpty(),
                            summary = data?.get("summary").str() ?: data?.get("status").str().orEmpty()
                        )
                    )
                }
            }
            "health" -> _health.value = payload
            "tick" -> Unit
            "sessions.changed" -> emitSessionUpdate(payload)
            "exec.approval.requested", "plugin.approval.requested", "openclaw.approval.requested" -> {
                upsertApproval(event, payload)
            }
            "exec.approval.resolved", "plugin.approval.resolved", "openclaw.approval.resolved" -> {
                val id = payload["id"].str() ?: payload["requestId"].str()
                if (id != null) {
                    _approvals.value = _approvals.value.filterNot { it.id == id }
                } else {
                    refreshApprovals()
                }
            }
            "node.invoke", "node.invoke.request" -> {
                if (nodeSocket.state.value != OcConnectionState.CONNECTED) {
                    handleNodeInvoke(payload, viaNode = false)
                }
            }
        }
    }

    /**
     * 解析服务端的 sessions.changed 事件，产出可追加到 CLI 的会话更新。
     * payload 既可能是嵌套的 session 对象，也可能是扁平投影，取值需容错。
     */
    private fun emitSessionUpdate(payload: JsonObject) {
        val session = payload.obj("session")
        val sessionKey = payload["sessionKey"].str()
            ?: session?.get("key").str()
            ?: session?.get("sessionKey").str()
            ?: return
        val reason = payload["reason"].str().orEmpty()
        val phase = payload["phase"].str().orEmpty()
        val runId = payload["runId"].str()
        val message = payload.obj("message")
        val messageId = payload["messageId"].str()
            ?: message?.get("id").str()
            ?: message?.get("messageId").str()

        // 已压缩
        if (reason == "compact" || payload["compacted"]?.bool() == true) {
            val total = payload["totalTokens"].long()
                ?: session?.get("totalTokens").long()
            val context = payload["contextTokens"].long()
                ?: session?.get("contextTokens").long()
            val detail = buildString {
                if (total != null) append(str(R.string.core_oc_tokens_total, total))
                if (context != null) {
                    if (isNotEmpty()) append(" / ")
                    append(str(R.string.core_oc_tokens_context, context))
                }
            }
            _sessionUpdates.tryEmit(
                OcSessionUpdate(
                    sessionKey = sessionKey,
                    kind = "compact",
                    text = str(R.string.core_oc_session_compacted),
                    detail = detail,
                    runId = runId
                )
            )
            return
        }

        // 已清除 / 重置
        if (reason == "reset" || phase == "reset") {
            _sessionUpdates.tryEmit(
                OcSessionUpdate(
                    sessionKey = sessionKey,
                    kind = "reset",
                    text = str(R.string.core_oc_session_cleared_by_server),
                    runId = runId
                )
            )
            return
        }

        // 会话错误：状态或 lastRunError 表明上一次运行失败
        val status = session?.get("status").str()
            ?: payload["status"].str()
        val lastRunError = session?.get("lastRunError").str()
            ?: payload["lastRunError"].str()
        val suppress = session?.get("suppressErrorNotice").bool()
            ?: payload["suppressErrorNotice"].bool()
        val failedStatuses = setOf("failed", "timeout", "killed", "error")
        if (suppress != true && (lastRunError != null || status?.lowercase() in failedStatuses)) {
            _sessionUpdates.tryEmit(
                OcSessionUpdate(
                    sessionKey = sessionKey,
                    kind = "error",
                    text = lastRunError?.takeIf { it.isNotBlank() }
                        ?: status?.let { str(R.string.core_oc_session_run_failed_status, it) }
                        ?: str(R.string.core_oc_session_run_failed),
                    runId = runId
                )
            )
            return
        }

        // 新的会话内容
        if (phase == "message" || message != null) {
            val text = message?.let { extractOcText(it["content"]) ?: extractOcText(it) }
                ?: session?.get("lastMessagePreview").str()
                ?: payload["lastMessagePreview"].str()
                ?: ""
            if (text.isBlank()) return
            _sessionUpdates.tryEmit(
                OcSessionUpdate(
                    sessionKey = sessionKey,
                    kind = "message",
                    text = text.take(4000),
                    messageId = messageId,
                    runId = runId
                )
            )
        }
    }

    private fun upsertApproval(event: String, payload: JsonObject) {
        val id = payload["id"].str() ?: payload["requestId"].str() ?: return
        val kind = when {
            event.startsWith("exec.") -> "exec"
            event.startsWith("plugin.") -> "plugin"
            else -> payload["kind"].str() ?: "approval"
        }
        val command = payload["command"].str()
            ?: payload.obj("systemRunPlan")?.get("commandText").str()
            ?: payload.arr("commandArgv")?.joinToString(" ") { it.str().orEmpty() }
            ?: ""
        val unavailable = payload.arr("unavailableDecisions")?.mapNotNull { it.str() }.orEmpty()
        val approval = OcApproval(
            id = id,
            kind = kind,
            title = payload["title"].str() ?: when (kind) {
                "exec" -> str(R.string.core_oc_approval_exec_title)
                "plugin" -> str(R.string.core_oc_approval_plugin_title)
                else -> str(R.string.core_oc_approval_operation_title)
            },
            detail = payload["description"].str() ?: payload["warningText"].str().orEmpty(),
            command = command,
            cwd = payload["cwd"].str(),
            sessionKey = payload["sessionKey"].str(),
            agentId = payload["agentId"].str(),
            host = payload["host"].str(),
            createdAtMs = payload["createdAtMs"].long() ?: System.currentTimeMillis(),
            expiresAtMs = payload["expiresAtMs"].long(),
            allowAlwaysAvailable = !unavailable.contains("allow-always")
        )
        _approvals.value = (_approvals.value.filterNot { it.id == id } + approval)
            .sortedBy { it.createdAtMs }
    }

    private fun handleNodeInvoke(payload: JsonObject, viaNode: Boolean) {
        val handler = nodeCommandHandler ?: return
        val id = payload["id"].str() ?: return
        val command = payload["command"].str() ?: return
        val nodeId = payload["nodeId"].str()
            ?: runCatching { deviceStore.deviceId() }.getOrNull()
            ?: return
        val params = OpenClawNodeProtocol.parseInvokeParams(payload)
        clientScope.launch {
            val result = runCatching { handler.invoke(command, params) }.getOrElse {
                NodeInvokeResult.failure("EXECUTION_FAILED", it.message ?: str(R.string.core_oc_node_command_exception))
            }
            val resParams = buildJsonObject {
                put("id", id)
                put("nodeId", nodeId)
                put("ok", result.ok)
                if (result.ok) {
                    put("payload", result.payload)
                } else {
                    put("error", buildJsonObject {
                        put("code", result.errorCode ?: "EXECUTION_FAILED")
                        put("message", result.errorMessage ?: str(R.string.core_oc_execution_failed))
                    })
                }
            }
            runCatching {
                if (viaNode) nodeSocket.rpc("node.invoke.result", resParams)
                else operatorSocket.rpc("node.invoke.result", resParams)
            }
        }
    }

    suspend fun refreshApprovals() {
        if (!isReady) return
        runCatching {
            val res = rpc("approval.list")
            val arr = res.arr("approvals") ?: res.arr("items") ?: res.arr("requests") ?: return@runCatching
            val parsed = arr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val id = obj["id"].str() ?: obj["requestId"].str() ?: return@mapNotNull null
                val kind = obj["kind"].str() ?: "exec"
                val unavailable = obj.arr("unavailableDecisions")?.mapNotNull { it.str() }.orEmpty()
                OcApproval(
                    id = id,
                    kind = kind,
                    title = obj["title"].str()
                        ?: if (kind == "plugin") {
                            str(R.string.core_oc_approval_plugin_title)
                        } else {
                            str(R.string.core_oc_approval_exec_title)
                        },
                    detail = obj["description"].str() ?: obj["warningText"].str().orEmpty(),
                    command = obj["command"].str() ?: obj.arr("commandArgv")?.joinToString(" ") { it.str().orEmpty() }.orEmpty(),
                    cwd = obj["cwd"].str(),
                    sessionKey = obj["sessionKey"].str(),
                    agentId = obj["agentId"].str(),
                    host = obj["host"].str(),
                    createdAtMs = obj["createdAtMs"].long() ?: System.currentTimeMillis(),
                    expiresAtMs = obj["expiresAtMs"].long(),
                    allowAlwaysAvailable = !unavailable.contains("allow-always")
                )
            }
            _approvals.value = parsed.sortedBy { it.createdAtMs }
        }
    }

    suspend fun resolveApproval(id: String, decision: String, kind: String = "exec") {
        val method = when (kind) {
            "plugin" -> "plugin.approval.resolve"
            "exec" -> "exec.approval.resolve"
            else -> "approval.resolve"
        }
        rpc(method, buildJsonObject {
            put("id", id)
            put("decision", decision)
        })
        _approvals.value = _approvals.value.filterNot { it.id == id }
    }

    suspend fun refreshHealth() {
        if (!isReady) return
        runCatching { _health.value = rpc("health") }
    }

    suspend fun refreshUsage() {
        if (!isReady) return
        runCatching { _usage.value = rpc("usage.status") }
    }

    suspend fun chat(sessionKey: String, message: String): String =
        chatDetailed(sessionKey, message).text

    suspend fun chatDetailed(
        sessionKey: String,
        message: String,
        attachments: JsonArray? = null,
        onLive: ((String) -> Unit)? = null,
        onProgress: ((String) -> Unit)? = null,
        onCommentaryDelta: ((delta: String, replace: Boolean) -> Unit)? = null,
        onCommentaryFinal: ((text: String) -> Unit)? = null
    ): OcChatReply {
        val idempotency = UUID.randomUUID().toString()
        return coroutineScope {
            val eventChannel = Channel<OcEvent>(Channel.UNLIMITED)
            val processLines = mutableListOf<String>()
            var lastProgress = ""
            var lastLiveText = ""
            var lastLiveAt = 0L
            fun reportProgress(raw: String) {
                raw.lines().forEach { rawLine ->
                    val cleaned = rawLine.trimEnd()
                    if (cleaned.isBlank() || cleaned == lastProgress) return@forEach
                    lastProgress = cleaned
                    processLines.add(cleaned)
                    onProgress?.invoke(cleaned)
                }
            }
            fun reportLive(raw: String) {
                if (raw == lastLiveText) return
                val now = System.currentTimeMillis()
                if (raw.isNotEmpty() && now - lastLiveAt < 120L) return
                lastLiveText = raw
                lastLiveAt = now
                onLive?.invoke(raw)
            }
            // commentary 是多轮中间回复：delta 期间 live 预览，final 时完整写入累积行（白色正文）
            var commentaryRoundText = ""
            // 先订阅再发送，避免共享流无 replay 时漏掉首包/结束事件
            val eventsJob = launch(start = CoroutineStart.UNDISPATCHED) {
                _events.collect { ev ->
                    if (ev.sessionKey == sessionKey) eventChannel.trySend(ev)
                }
            }
            val toolsJob = launch(start = CoroutineStart.UNDISPATCHED) {
                _toolEvents.collect { ev ->
                    if (ev.sessionKey.isEmpty() || ev.sessionKey == sessionKey) {
                        val name = ev.toolName.ifBlank { str(R.string.core_oc_tool_call) }
                        val summary = ev.summary.trim().replace(Regex("\\s+"), " ").take(200)
                        val prefix = when (ev.phase.lowercase()) {
                            "end", "finish", "finished", "done", "complete", "completed", "result" -> "✓"
                            "error", "failed", "fail" -> "✗"
                            else -> "⚙"
                        }
                        reportProgress(if (summary.isBlank()) "$prefix $name" else "$prefix $name · $summary")
                    }
                }
            }
            try {
                val send = rpc(
                    "chat.send",
                    buildJsonObject {
                        put("sessionKey", sessionKey)
                        put("message", message)
                        put("idempotencyKey", idempotency)
                        if (attachments != null && attachments.isNotEmpty()) put("attachments", attachments)
                    },
                    timeoutMs = 30_000L
                )
                val runId = send["runId"].str() ?: send.obj("run")?.get("id").str()
                var accText = ""
                var replyNoticed = false
                while (true) {
                    val ev = eventChannel.receive()
                    if (runId != null && ev.runId != null && ev.runId != runId) continue
                    when (ev.state) {
                        "delta" -> {
                            if (ev.phase == "commentary") {
                                // commentary 是多轮中间回复：delta 增量片段直接落盘，不用 liveLine 预览
                                // accText 不累加 commentary，避免 final_answer 时重复输出 commentary 文本
                                if (!replyNoticed && commentaryRoundText.isBlank()) {
                                    replyNoticed = true
                                    reportProgress(str(R.string.core_oc_received_server_response, cliTimestamp()))
                                }
                                commentaryRoundText = if (ev.replace) ev.text else commentaryRoundText + ev.text
                                if (ev.text.isNotBlank()) {
                                    onCommentaryDelta?.invoke(ev.text, ev.replace)
                                }
                            } else {
                                accText = if (ev.replace) ev.text else accText + ev.text
                                if (!replyNoticed && accText.isNotBlank()) {
                                    replyNoticed = true
                                    reportProgress(str(R.string.core_oc_received_server_response, cliTimestamp()))
                                }
                                if (accText.isNotBlank()) reportLive(accText.trim())
                            }
                        }
                        "error" -> {
                            throw IllegalStateException(ev.error ?: str(R.string.core_oc_agent_error))
                        }
                        "aborted" -> {
                            reportLive("")
                            // commentary 已通过 onCommentaryFinal 写入历史，不再重复返回文本
                            // 返回空 text 让 CLI Engine 显示中止状态行
                            return@coroutineScope OcChatReply(
                                text = "",
                                thinking = "",
                                processLines = processLines.toList(),
                                aborted = true
                            )
                        }
                        "final" -> {
                            if (ev.phase == "commentary") {
                                // commentary final：文本已通过 onCommentaryDelta 逐片段落盘，不再重复追加
                                commentaryRoundText = ""
                                continue
                            }
                            reportLive("")
                            val finalText = ev.text.ifBlank { accText }
                            return@coroutineScope OcChatReply(
                                text = finalText,
                                thinking = "",
                                processLines = processLines.toList()
                            )
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                OcChatReply("")
            } finally {
                eventsJob.cancel()
                toolsJob.cancel()
                eventChannel.close()
            }
        }
    }

    suspend fun sendChat(
        sessionKey: String,
        message: String,
        attachments: JsonArray? = null,
        idempotencyKey: String = UUID.randomUUID().toString(),
        thinking: String = "off"
    ): JsonObject =
        rpc(
            "chat.send",
            buildJsonObject {
                put("sessionKey", sessionKey)
                put("message", message)
                put("idempotencyKey", idempotencyKey)
                put("thinking", thinking.ifBlank { "off" })
                if (attachments != null && attachments.isNotEmpty()) put("attachments", attachments)
            },
            timeoutMs = 30_000L
        )

    suspend fun abortChat(sessionKey: String, runId: String? = null) {
        rpc("chat.abort", buildJsonObject {
            put("sessionKey", sessionKey)
            if (runId != null) put("runId", runId)
        })
    }

    suspend fun history(sessionKey: String, limit: Int = 30): List<OcChatMessage> {
        val res = rpc("chat.history", buildJsonObject {
            put("sessionKey", sessionKey)
            put("limit", limit)
        })
        val arr = res.arr("messages") ?: res.arr("items") ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val role = obj["role"].str() ?: "assistant"
            val normalizedRole = role.lowercase().replace("_", "").replace("-", "")
            // system / 工具消息不当作普通会话正文展示，避免把 toolResult 原始 JSON 塞进对话
            if (normalizedRole == "system" || normalizedRole == "tool" || normalizedRole == "toolresult") {
                return@mapNotNull null
            }
            val parsed = parseOcMessageParts(obj)
            val text = parsed.text
            if (text.isBlank()) return@mapNotNull null
            val ts = obj["timestamp"].long() ?: obj["ts"].long() ?: 0L
            OcChatMessage(
                role = role,
                text = text,
                timestamp = ts,
                id = obj["id"].str(),
                toolName = obj["toolName"].str()
            )
        }
    }

    /**
     * 把服务端记录的设备名同步为当前应用名。
     * connect 帧里的 client.displayName 只在首次配对时生效，
     * 已配对设备需要在服务端显式改名，否则仍显示旧名称。
     */
    suspend fun syncDeviceLabel(label: String = OpenClawSocket.CLIENT_DISPLAY_NAME) {
        val target = label.trim().take(64)
        if (target.isEmpty()) return
        runCatching {
            val list = rpc("device.pair.list", buildJsonObject { })
            val arr = list.arr("devices") ?: list.arr("items") ?: return@runCatching
            val selfId = deviceStore.deviceId()
            arr.forEach { item ->
                val obj = item as? JsonObject ?: return@forEach
                val deviceId = obj["deviceId"].str() ?: obj["id"].str() ?: return@forEach
                val current = obj["label"].str() ?: obj["displayName"].str() ?: obj["name"].str()
                if (current == target) return@forEach
                // 只改自己这台设备，避免误改其他已配对设备
                if (deviceId != selfId) return@forEach
                runCatching {
                    rpc(
                        "device.pair.rename",
                        buildJsonObject {
                            put("deviceId", deviceId)
                            put("label", target)
                        }
                    )
                }
            }
        }
    }

    suspend fun sessions(): List<OcSession> {
        val res = rpc(
            "sessions.list",
            buildJsonObject {
                put("limit", 100)
                put("includeActivitySummary", true)
                put("includeLastMessage", true)
                put("includeDerivedTitles", true)
            }
        )
        val arr = res.arr("sessions") ?: res.arr("items") ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val key = obj["key"].str() ?: return@mapNotNull null
            val label = obj["displayName"].str() ?: obj["label"].str()
                ?: obj["derivedTitle"].str() ?: key
            val total = obj["totalTokens"].long()
                ?: ((obj["inputTokens"].long() ?: 0L) + (obj["outputTokens"].long() ?: 0L))
            val activity = obj.obj("activitySummary")
            OcSession(
                key = key,
                label = label,
                totalTokens = total,
                updatedAt = obj["updatedAt"].long() ?: obj["updatedAtMs"].long() ?: 0L,
                contextTokens = obj["contextTokens"].long() ?: 0L,
                inputTokens = obj["inputTokens"].long() ?: 0L,
                outputTokens = obj["outputTokens"].long() ?: 0L,
                estimatedCostUsd = obj["estimatedCostUsd"].double() ?: 0.0,
                model = obj["model"].str(),
                modelProvider = obj["modelProvider"].str(),
                thinkingLevel = obj["thinkingLevel"].str(),
                thinkingLevels = parseOcThinkingLevels(obj["thinkingLevels"]),
                thinkingDefault = obj["thinkingDefault"].str(),
                modelSelectionLocked = obj["modelSelectionLocked"].bool(),
                summary = activity?.get("text")?.str()?.trim()?.takeIf { it.isNotEmpty() },
                summaryState = activity?.get("state")?.str(),
                summaryUpdatedAt = activity?.get("updatedAt")?.long() ?: 0L,
                summaryCanEnsure = activity?.get("canEnsure")?.bool(),
                lastMessagePreview = obj["lastMessagePreview"].str(),
                agentId = obj["agentId"].str(),
                permissionMode = obj["permissionMode"].str() ?: obj["mode"].str(),
                status = obj["status"].str(),
                createdActorType = obj.obj("createdActor")?.get("type")?.str(),
                createdVia = obj["createdVia"].str(),
                rawLabel = obj["label"].str(),
                rawDisplayName = obj["displayName"].str(),
                subject = obj["subject"].str(),
                hasActiveRun = obj["hasActiveRun"].bool(),
                activeRunIds = (obj["activeRunIds"] as? JsonArray)
                    ?.mapNotNull { it.str()?.trim()?.takeIf(String::isNotEmpty) }
            )
        }
    }

    /**
     * 让服务器重算过期的活动总结（会话列表里的「总结：…」）。
     * 服务器对未变化的 transcript 不会重复推理，最多 20 个会话一批。
     */
    suspend fun ensureActivitySummaries(sessions: List<OcSession>): Map<String, OcActivitySummary> {
        if (sessions.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, OcActivitySummary>()
        sessions.chunked(20).forEach { batch ->
            val res = runCatching {
                rpc("sessions.activitySummary.ensure", buildJsonObject {
                    put("sessions", buildJsonArray {
                        batch.forEach { s ->
                            add(buildJsonObject {
                                put("key", s.key)
                                s.agentId?.takeIf { it.isNotBlank() }?.let { put("agentId", it) }
                            })
                        }
                    })
                })
            }.getOrNull() ?: return@forEach
            res.arr("sessions")?.forEach { item ->
                val obj = item as? JsonObject ?: return@forEach
                val key = obj["key"].str() ?: return@forEach
                val activity = obj.obj("activitySummary")
                result[key] = OcActivitySummary(
                    text = activity?.get("text")?.str()?.trim()?.takeIf { it.isNotEmpty() },
                    state = activity?.get("state")?.str(),
                    updatedAt = activity?.get("updatedAt")?.long() ?: 0L
                )
            }
        }
        return result
    }

    suspend fun createSession(key: String? = null, agentId: String? = null, label: String? = null): JsonObject =
        rpc("sessions.create", buildJsonObject {
            if (!key.isNullOrBlank()) put("key", key)
            if (!agentId.isNullOrBlank()) put("agentId", agentId)
            if (!label.isNullOrBlank()) put("label", label)
        })

    suspend fun patchSession(key: String, patch: JsonObject): JsonObject =
        rpc("sessions.patch", buildJsonObject {
            put("key", key)
            patch.forEach { (name, value) ->
                if (name != "key") put(name, value)
            }
        })

    suspend fun setSessionPermissionMode(key: String, mode: String) {
        patchSession(key, buildJsonObject { put("permissionMode", mode) })
    }

    suspend fun setSessionModel(key: String, modelRef: String?) {
        patchSession(
            key,
            buildJsonObject {
                if (modelRef.isNullOrBlank()) {
                    put("model", kotlinx.serialization.json.JsonNull)
                } else {
                    put("model", modelRef)
                }
            }
        )
    }

    suspend fun setSessionThinking(key: String, level: String) {
        patchSession(key, buildJsonObject { put("thinkingLevel", level) })
    }

    suspend fun deleteSession(key: String) {
        rpc("sessions.delete", buildJsonObject {
            put("key", key)
            put("deleteTranscript", true)
        })
    }

    suspend fun compactSession(key: String) {
        rpc("sessions.compact", buildJsonObject { put("key", key) })
    }

    suspend fun resetSession(key: String, reason: String = "reset") {
        rpc("sessions.reset", buildJsonObject {
            put("key", key)
            put("reason", reason)
        })
    }

    suspend fun modelsList(sessionKey: String? = null): JsonObject =
        rpc(
            "models.list",
            buildJsonObject {
                if (!sessionKey.isNullOrBlank()) put("sessionKey", sessionKey)
                put("view", "configured")
                put("includeDetails", true)
            }
        )
    suspend fun agentsList(): JsonObject = rpc("agents.list")
    suspend fun gatewayStatus(): JsonObject = rpc("status")

    fun disconnect() {
        activePairing = null
        operatorSocket.disconnect()
        nodeSocket.disconnect()
        _health.value = null
        _usage.value = null
        _approvals.value = emptyList()
    }

    fun unpair() {
        val url = activePairing?.url
        if (url != null) deviceStore.clearDeviceTokens(url) else deviceStore.clearDeviceTokens("")
        disconnect()
    }

    private fun _statusReset() {
        disconnect()
    }
}
