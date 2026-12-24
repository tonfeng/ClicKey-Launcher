package com.clickey.launcher.openclaw

import android.content.Context
import android.os.Build
import com.clickey.launcher.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.Locale
import javax.net.ssl.SSLException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class OcConnectionState { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

data class OcHelloInfo(
    val role: String,
    val serverVersion: String?,
    val serverName: String?,
    val mainSessionKey: String?,
    val scopes: List<String>,
    val methods: Set<String>,
    val capabilities: Set<String>,
    val maxAttachmentBytes: Long?,
    val attachmentMimeTypes: List<String>
)

data class OcGatewayError(
    val code: String,
    override val message: String,
    val canRetryWithDeviceToken: Boolean = false,
    val recommendedNextStep: String? = null,
    val reason: String? = null
) : IllegalStateException("$code: $message")

data class OcSocketConfig(
    val url: String,
    val role: String,
    val token: String = "",
    val bootstrapToken: String = "",
    val password: String = "",
    val tlsFingerprint: String = "",
    val scopes: List<String>,
    val caps: List<String> = emptyList(),
    val commandsProvider: () -> List<String> = { emptyList() },
    val permissionsProvider: () -> Map<String, Boolean> = { emptyMap() }
)

class OpenClawSocket(
    private val deviceStore: OpenClawDeviceStore,
    private val appContext: Context,
    private val baseHttp: OkHttpClient = defaultHttpClient()
) {
    private fun str(resId: Int, vararg args: Any?): String = appContext.getString(resId, *args)

    private var activeHttp: OkHttpClient = baseHttp
    private var activeHttpFingerprint: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val reconnectAttempt = AtomicLong(0)

    private var ws: WebSocket? = null
    private var config: OcSocketConfig? = null
    private var connectRequestId: String? = null
    private var challengeNonce: String? = null
    private var challengeTs: Long? = null
    private var challengeReceived = false
    private var connectDeferred = CompletableDeferred<Boolean>()
    private var connectRpcDeferred = CompletableDeferred<JsonObject>()
    private var reconnectJob: Job? = null
    private var manualClose = false
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()

    private val _state = MutableStateFlow(OcConnectionState.DISCONNECTED)
    val state: StateFlow<OcConnectionState> = _state

    private val _statusText = MutableStateFlow(str(R.string.core_oc_status_not_connected))
    val statusText: StateFlow<String> = _statusText

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private val _hello = MutableStateFlow<OcHelloInfo?>(null)
    val hello: StateFlow<OcHelloInfo?> = _hello

    private val _lastTickAt = MutableStateFlow(0L)
    val lastTickAt: StateFlow<Long> = _lastTickAt

    private val _events = MutableSharedFlow<Pair<String, JsonObject>>(extraBufferCapacity = 128)
    val events: SharedFlow<Pair<String, JsonObject>> = _events

    suspend fun connect(cfg: OcSocketConfig): Boolean = mutex.withLock {
        manualClose = false
        _lastError.value = null
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocket("reconfigure")
        config = cfg
        reconnectAttempt.set(0)
        return doConnect(cfg, isReconnect = false)
    }

    private suspend fun doConnect(cfg: OcSocketConfig, isReconnect: Boolean = false): Boolean {
        _state.value = OcConnectionState.CONNECTING
        if (!isReconnect) {
            _statusText.value = if (cfg.role == "node") {
                str(R.string.core_oc_status_node_connecting)
            } else {
                str(R.string.core_oc_status_connecting)
            }
        }
        connectDeferred = CompletableDeferred()
        connectRpcDeferred = CompletableDeferred()
        challengeNonce = null
        challengeTs = null
        challengeReceived = false

        scope.launch {
            val rpcResult = runCatching { connectRpcDeferred.await() }
            if (rpcResult.isSuccess) {
                if (!connectDeferred.isCompleted) connectDeferred.complete(true)
            } else {
                val err = rpcResult.exceptionOrNull()
                if (err != null && reconnectJob?.isActive != true) {
                    val msg = (err as? OcGatewayError)?.message?.take(60)
                        ?: err.message?.take(80)
                        ?: str(R.string.core_oc_status_handshake_failed)
                    _statusText.value = msg
                    _lastError.value = msg
                }
                if (!connectDeferred.isCompleted) connectDeferred.complete(false)
            }
        }
        val fingerprintRaw = cfg.tlsFingerprint.trim().takeIf { it.isNotEmpty() && cfg.url.startsWith("wss://", ignoreCase = true) }
        if (fingerprintRaw != null) {
            val normalizedFingerprint = OpenClawTls.normalizeFingerprint(fingerprintRaw)
            if (normalizedFingerprint == null) {
                val msg = str(R.string.core_oc_status_pairing_tls_invalid)
                _state.value = OcConnectionState.ERROR
                _statusText.value = msg
                _lastError.value = msg
                return false
            }
            if (activeHttpFingerprint != normalizedFingerprint) {
                val pinned = runCatching { OpenClawTls.pinnedClient(baseHttp, normalizedFingerprint) }.getOrElse { error ->
                    val msg = str(R.string.core_oc_status_tls_config_failed)
                    _state.value = OcConnectionState.ERROR
                    _statusText.value = msg
                    _lastError.value = error.message?.take(120) ?: msg
                    return false
                }
                activeHttp = pinned
                activeHttpFingerprint = normalizedFingerprint
            }
        } else if (activeHttpFingerprint != null) {
            activeHttp = baseHttp
            activeHttpFingerprint = null
        }
        val request = Request.Builder().url(cfg.url).build()
        ws = activeHttp.newWebSocket(request, listener)
        val ok = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connectDeferred.await() } ?: false
        if (!ok) {
            closeSocket("connect timeout")
            if (_state.value != OcConnectionState.CONNECTED) {
                _state.value = OcConnectionState.ERROR
                val connecting = str(R.string.core_oc_status_connecting)
                val nodeConnecting = str(R.string.core_oc_status_node_connecting)
                if (!isReconnect && (_statusText.value == connecting || _statusText.value == nodeConnecting)) {
                    _statusText.value = str(R.string.core_oc_status_gateway_unreachable)
                }
                if (!isReconnect) _lastError.value = str(R.string.core_oc_status_gateway_unreachable)
            }
        }
        return ok
    }

    fun disconnect() {
        manualClose = true
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocket("disconnect")
        _state.value = OcConnectionState.DISCONNECTED
        _statusText.value = str(R.string.core_oc_status_disconnected)
        _lastError.value = null
        _hello.value = null
    }

    private fun closeSocket(reason: String) {
        runCatching { ws?.close(1000, reason.take(120)) }
        ws = null
        connectRequestId = null
        challengeReceived = false
        if (!connectDeferred.isCompleted) connectDeferred.complete(false)
        failAllPending(str(R.string.core_oc_status_connection_closed))
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            // Wait briefly for connect.challenge; some gateways send it immediately.
            scope.launch {
                delay(CHALLENGE_WAIT_MS)
                if (!challengeReceived && _state.value == OcConnectionState.CONNECTING && ws === webSocket) {
                    // challenge 未到达时签名帧必然校验失败，放弃本次握手并进入退避重连
                    closeSocket("challenge timeout")
                    _state.value = OcConnectionState.ERROR
                    _lastError.value = str(R.string.core_oc_status_gateway_no_challenge)
                    scheduleReconnect()
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (ws !== webSocket) return
            val frame = runCatching { ocJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
            when (frame["type"].str()) {
                "event" -> handleEvent(webSocket, frame)
                "res" -> handleResponse(frame)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (ws !== webSocket) return
            val detail = friendlyFailure(t, response)
            _lastError.value = detail
            if (reconnectJob?.isActive != true) {
                _statusText.value = detail
            }
            if (_state.value != OcConnectionState.CONNECTED) {
                _state.value = OcConnectionState.ERROR
            }
            if (!connectDeferred.isCompleted) connectDeferred.complete(false)
            failAllPending(detail)
            scheduleReconnect()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (ws !== webSocket) return
            if (_state.value == OcConnectionState.CONNECTED) {
                _statusText.value = str(R.string.core_oc_status_connection_lost)
                _lastError.value = str(R.string.core_oc_status_connection_lost)
            }
            if (!connectDeferred.isCompleted) connectDeferred.complete(false)
            val closeDetail = if (reason.isNotBlank()) {
                str(R.string.core_oc_connection_closed_code_reason, code, reason)
            } else {
                str(R.string.core_oc_connection_closed_code, code)
            }
            failAllPending(closeDetail)
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (manualClose) {
            _state.value = OcConnectionState.DISCONNECTED
            return
        }
        val cfg = config ?: return
        if (_state.value == OcConnectionState.CONNECTED) {
            _state.value = OcConnectionState.CONNECTING
        }
        if (reconnectJob?.isActive == true) return
        _statusText.value = if (cfg.role == "node") {
            str(R.string.core_oc_status_node_reconnecting)
        } else {
            str(R.string.core_oc_status_reconnecting)
        }
        reconnectJob = scope.launch {
            while (isActive && !manualClose) {
                val attempt = reconnectAttempt.getAndIncrement().toInt().coerceAtMost(MAX_RECONNECT_ATTEMPT)
                delay(reconnectDelayMs(attempt))
                if (manualClose || !isActive) break
                closeSocket("reconnect")
                if (doConnect(cfg, isReconnect = true)) break
            }
        }
    }

    /** 外部主动触发重连（用于 node 通道掉了但 operator 还活着的场景） */
    fun reconnectIfNeeded() {
        if (manualClose) return
        if (_state.value == OcConnectionState.CONNECTED) return
        if (reconnectJob?.isActive == true) return
        if (config == null) return
        scheduleReconnect()
    }

    private fun friendlyFailure(t: Throwable, response: Response?): String = when {
        response?.code == 401 || response?.code == 403 ->
            str(R.string.core_oc_status_auth_failed, response.code)
        response != null -> str(R.string.core_oc_status_connect_failed_http, response.code)
        t is UnknownHostException -> str(R.string.core_oc_status_gateway_dns_failed)
        t is ConnectException || t is NoRouteToHostException || t is SocketTimeoutException ->
            str(R.string.core_oc_status_gateway_unreachable)
        else -> run {
            val chain = generateSequence<Throwable>(t) { it.cause }.toList()
            val messages = chain.mapNotNull { it.message }.joinToString(" ")
            val hasSsl = chain.any { it is CertificateException || it is SSLException }
            when {
                !hasSsl -> str(R.string.core_oc_status_network_failed)
                messages.contains("fingerprint", ignoreCase = true) || messages.contains("TLS 指纹", ignoreCase = true) ->
                    str(R.string.core_oc_status_tls_fingerprint_mismatch)
                chain.any { it is CertificateException } ||
                    listOf("certificate", "trust", "PKIX", "certpath").any { messages.contains(it, ignoreCase = true) } ->
                    str(R.string.core_oc_status_tls_cert_failed)
                else -> {
                    val detail = chain.lastOrNull()?.message?.take(50)
                    if (detail != null) {
                        str(R.string.core_oc_status_tls_handshake_failed_detail, detail)
                    } else {
                        str(R.string.core_oc_status_tls_handshake_failed)
                    }
                }
            }
        }
    }

    private fun handleEvent(webSocket: WebSocket, frame: JsonObject) {
        val event = frame["event"].str() ?: return
        val payload = frame["payload"] as? JsonObject ?: JsonObject(emptyMap())
        when (event) {
            "connect.challenge" -> {
                if (_state.value == OcConnectionState.CONNECTED) return
                challengeReceived = true
                challengeNonce = payload["nonce"].str()
                challengeTs = payload["ts"].long()
                sendSignedConnect(webSocket)
            }
            "tick" -> {
                _lastTickAt.value = payload["ts"].long() ?: System.currentTimeMillis()
            }
            "shutdown" -> {
                _statusText.value = payload["reason"].str() ?: str(R.string.core_oc_status_gateway_shutting_down)
            }
        }
        _events.tryEmit(event to payload)
    }

    private fun sendSignedConnect(webSocket: WebSocket) {
        val cfg = config ?: return
        connectRequestId?.let { pending.remove(it)?.cancel() }
        val id = UUID.randomUUID().toString()
        connectRequestId = id

        val stored = deviceStore.storedDeviceToken(cfg.url, cfg.role)
        val storedToken = stored?.first?.takeIf { it.isNotBlank() }
        val explicitToken = cfg.token.trim().takeIf { it.isNotEmpty() }
        val explicitBootstrap = cfg.bootstrapToken.trim().takeIf { it.isNotEmpty() }
        val explicitPassword = cfg.password.trim().takeIf { it.isNotEmpty() }
        // Matches official selectConnectAuth: explicit bootstrap/password suppress implicit stored tokens.
        val authToken = explicitToken ?: storedToken?.takeIf { explicitBootstrap == null && explicitPassword == null }
        val authBootstrap = if (authToken == null) explicitBootstrap else null
        val authPassword = if (authToken == null && authBootstrap == null) explicitPassword else null
        val usingBootstrap = authBootstrap != null
        val usingStoredDevice = explicitToken == null && authToken != null
        val scopes = when {
            usingBootstrap -> bootstrapScopes(cfg.role, cfg.scopes)
            usingStoredDevice && stored?.second?.isNotEmpty() == true -> stored.second
            else -> cfg.scopes
        }
        val nonce = challengeNonce.orEmpty()
        // 缺少 challenge nonce 时签名必然被服务端拒绝，直接放弃本次握手
        if (nonce.isEmpty()) {
            _lastError.value = str(R.string.core_oc_status_gateway_no_challenge)
            return
        }
        val signedAt = challengeTs ?: System.currentTimeMillis()

        val authJson = buildJsonObject {
            when {
                authToken != null -> put("token", authToken)
                authBootstrap != null -> put("bootstrapToken", authBootstrap)
                authPassword != null -> put("password", authPassword)
            }
        }

        val clientPlatform = "android"
        val clientDeviceFamily = "Android"
        val deviceJson = deviceStore.buildDeviceConnectJson(
            endpointKey = cfg.url,
            clientId = CLIENT_ID,
            clientMode = if (cfg.role == "node") "node" else "ui",
            role = cfg.role,
            scopes = scopes,
            signedAtMs = signedAt,
            nonce = nonce,
            token = authToken ?: authBootstrap,
            platform = clientPlatform,
            deviceFamily = clientDeviceFamily
        )

        val commands = cfg.commandsProvider().distinct().filter { it.isNotBlank() }
        val permissions = cfg.permissionsProvider()

        val params = buildJsonObject {
            put("minProtocol", MIN_PROTOCOL)
            put("maxProtocol", MAX_PROTOCOL)
            put("client", buildJsonObject {
                put("id", CLIENT_ID)
                put("displayName", CLIENT_DISPLAY_NAME)
                put("version", CLIENT_VERSION)
                put("platform", clientPlatform)
                put("mode", if (cfg.role == "node") "node" else "ui")
                // 与官方一致：用于区分同产品的多个连接实例，避免 operator/node 两条连接被服务端互相关闭
                put("instanceId", deviceStore.instanceId())
                put("deviceFamily", clientDeviceFamily)
                put("modelIdentifier", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            })
            if (cfg.caps.isNotEmpty()) {
                put("caps", JsonArray(cfg.caps.map { JsonPrimitive(it) }))
            }
            if (commands.isNotEmpty()) {
                put("commands", JsonArray(commands.map { JsonPrimitive(it) }))
            }
            if (permissions.isNotEmpty()) {
                put("permissions", buildJsonObject {
                    permissions.forEach { (k, v) -> put(k, v) }
                })
            }
            put("role", cfg.role)
            if (scopes.isNotEmpty()) {
                put("scopes", JsonArray(scopes.map { JsonPrimitive(it) }))
            }
            if (authJson.isNotEmpty()) put("auth", authJson)
            put("device", deviceJson)
            put("locale", Locale.getDefault().toLanguageTag())
            put("userAgent", userAgent())
        }

        val frame = buildJsonObject {
            put("type", "req")
            put("id", id)
            put("method", "connect")
            put("params", params)
        }
        pending[id] = connectRpcDeferred
        if (!webSocket.send(frame.toString())) {
            pending.remove(id)
        }
    }

    private fun handleResponse(frame: JsonObject) {
        val id = frame["id"].str() ?: return
        val ok = frame["ok"].bool() == true
        val deferred = pending.remove(id) ?: return
        val payload = frame["payload"] as? JsonObject ?: JsonObject(emptyMap())
        if (ok) {
            if (id == connectRequestId) {
                connectRequestId = null
                handleHello(payload)
            }
            deferred.complete(payload)
        } else {
            val errObj = frame["error"] as? JsonObject
            val details = errObj.obj("details")
            val err = OcGatewayError(
                code = errObj?.get("code").str() ?: "ERROR",
                message = errObj?.get("message").str() ?: str(R.string.core_oc_error_request_failed),
                canRetryWithDeviceToken = details?.get("canRetryWithDeviceToken").bool() == true,
                recommendedNextStep = details?.get("recommendedNextStep").str(),
                reason = details?.get("reason").str() ?: details?.get("authReason").str()
            )
            if (id == connectRequestId) {
                connectRequestId = null
                _statusText.value = err.message
                _lastError.value = err.message.take(120)
                _state.value = OcConnectionState.ERROR
            }
            deferred.completeExceptionally(err)
        }
    }

    private fun handleHello(payload: JsonObject) {
        val cfg = config ?: return
        val auth = payload.obj("auth")
        val authRole = auth?.get("role").str()?.trim()?.takeIf { it.isNotEmpty() } ?: cfg.role
        val deviceToken = auth?.get("deviceToken").str()
        if (!deviceToken.isNullOrBlank()) {
            val scopes = auth?.arr("scopes")?.mapNotNull { it.str() }?.takeIf { it.isNotEmpty() } ?: cfg.scopes
            deviceStore.saveDeviceToken(cfg.url, authRole, deviceToken, scopes)
        }
        // Bootstrap handoffs mint role-specific tokens for both node and operator in one hello.
        auth?.arr("deviceTokens")?.forEach { element ->
            val entry = element as? JsonObject ?: return@forEach
            val token = entry["deviceToken"].str()
            val role = entry["role"].str()?.trim()?.takeIf { it.isNotEmpty() }
            if (!token.isNullOrBlank() && role != null) {
                val scopes = entry.arr("scopes")?.mapNotNull { it.str() }.orEmpty()
                deviceStore.saveDeviceToken(cfg.url, role, token, scopes)
            }
        }
        val features = payload.obj("features")
        val methods = features?.arr("methods")?.mapNotNull { it.str() }?.toSet().orEmpty()
        val capabilities = features?.arr("capabilities")?.mapNotNull { it.str() }?.toSet().orEmpty()
        val server = payload.obj("server")
        val snapshot = payload.obj("snapshot")
        val policy = payload.obj("policy")?.obj("attachments")
        val maxBytes = policy?.get("maxBytes").long()
            ?: policy?.arr("image")?.firstOrNull()?.let { (it as? JsonObject)?.get("maxBytes")?.long() }

        _hello.value = OcHelloInfo(
            role = cfg.role,
            serverVersion = server?.get("version").str() ?: payload["version"].str(),
            serverName = server?.get("name").str(),
            mainSessionKey = snapshot?.get("mainSessionKey").str()
                ?: snapshot?.obj("sessionDefaults")?.get("mainSessionKey").str()
                ?: payload["mainSessionKey"].str(),
            scopes = auth?.arr("scopes")?.mapNotNull { it.str() } ?: emptyList(),
            methods = methods,
            capabilities = capabilities,
            maxAttachmentBytes = maxBytes,
            attachmentMimeTypes = policy?.arr("allowedMimeTypes")?.mapNotNull { it.str() }.orEmpty()
        )
        _lastTickAt.value = System.currentTimeMillis()
        _lastError.value = null
        _state.value = OcConnectionState.CONNECTED
        _statusText.value = if (cfg.role == "node") {
            str(R.string.core_oc_status_node_connected)
        } else {
            str(R.string.core_oc_status_connected)
        }
        // 与官方一致：仅在握手成功且连接稳定存活后才归零退避，
        // 避免服务端拒绝握手时退避停在最短间隔形成重连风暴
        scope.launch {
            delay(STABLE_CONNECTION_MS)
            if (_state.value == OcConnectionState.CONNECTED && ws != null) {
                reconnectAttempt.set(0)
            }
        }
        if (!connectDeferred.isCompleted) connectDeferred.complete(true)
    }

    suspend fun rpc(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS
    ): JsonObject {
        val socket = ws ?: throw IllegalStateException(str(R.string.core_oc_status_not_connected))
        if (_state.value != OcConnectionState.CONNECTED) {
            throw IllegalStateException(str(R.string.core_oc_error_gateway_not_ready))
        }
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        val frame = buildJsonObject {
            put("type", "req")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        if (!socket.send(frame.toString())) {
            pending.remove(id)
            throw IllegalStateException(str(R.string.core_oc_error_send_failed, method))
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: throw IllegalStateException(str(R.string.core_oc_error_request_timeout, method))
        } catch (e: CancellationException) {
            pending.remove(id)
            throw e
        }
    }

    fun sendEvent(method: String, params: JsonObject): Boolean {
        val socket = ws ?: return false
        if (_state.value != OcConnectionState.CONNECTED) return false
        val frame = buildJsonObject {
            put("type", "req")
            put("id", UUID.randomUUID().toString())
            put("method", method)
            put("params", params)
        }
        return socket.send(frame.toString())
    }

    private fun failAllPending(reason: String) {
        pending.values.forEach { it.completeExceptionally(IllegalStateException(reason)) }
        pending.clear()
    }

    private fun bootstrapScopes(role: String, requested: List<String>): List<String> =
        if (role == "node") {
            emptyList()
        } else {
            val allowed = setOf(
                "operator.admin",
                "operator.approvals",
                "operator.questions",
                "operator.read",
                "operator.talk.secrets",
                "operator.write"
            )
            requested.filter { it in allowed }.distinct().sorted()
        }

    companion object {
        const val CLIENT_ID = "openclaw-android"
        const val CLIENT_VERSION = "1.0.0"
        /** 应用在服务端显示的名称 */
        const val CLIENT_DISPLAY_NAME = "ClicKey Launcher"
        const val MIN_PROTOCOL = 3
        const val MAX_PROTOCOL = 4
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val CHALLENGE_WAIT_MS = 1_200L
        private const val MAX_RECONNECT_ATTEMPT = 10
        private const val STABLE_CONNECTION_MS = 10_000L
        const val DEFAULT_RPC_TIMEOUT_MS = 25_000L

        /** 与官方 buildUserAgent 同格式：OpenClawAndroid/<ver> (Android <rel>; SDK <n>) */
        fun userAgent(): String {
            val release = Build.VERSION.RELEASE?.trim().orEmpty().ifEmpty { "unknown" }
            return "OpenClawAndroid/$CLIENT_VERSION (Android $release; SDK ${Build.VERSION.SDK_INT})"
        }

        /**
         * 与官方 gatewayReconnectDelayMs 保持一致：350 × 1.7^n，
         * 前 6 次封顶 8s，之后进入 30–60s 随机长间隔档，避免长时间掉线时高频敲门。
         */
        internal fun reconnectDelayMs(attempt: Int): Long {
            val ceiling = if (attempt <= 6) 8_000L else 60_000L
            val delay = minOf(ceiling, (350.0 * Math.pow(1.7, attempt.toDouble())).toLong())
            return if (delay >= 60_000L) kotlin.random.Random.nextLong(30_000L, 60_001L) else delay
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .build()
    }
}
