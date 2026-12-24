package com.clickey.launcher.cli

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import com.clickey.launcher.R
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.SettingsRepository
import com.clickey.launcher.service.ExtensionHostService
import com.clickey.launcher.tool.rtText
import java.io.File
import java.net.ServerSocket
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

enum class InstanceStatus { STOPPED, STARTING, RUNNING, EXITED }

data class ExtensionInstanceState(
    val alias: String,
    val status: InstanceStatus = InstanceStatus.STOPPED,
    val pid: Int = 0,
    val startedAt: Long = 0L,
    val port: Int = 0,
    val internalPort: Int = 0,
    val natExternalPort: Int = 0,
    val localUrl: String = "",
    val lanUrl: String = "",
    val exitCode: Int? = null,
    val message: String = "",
    val logs: List<String> = emptyList(),
    val networkMode: ExtensionNetworkMode = ExtensionNetworkMode.LOOPBACK
) {
    val isActive: Boolean get() = status == InstanceStatus.STARTING || status == InstanceStatus.RUNNING

    /** 实例状态文案的资源，供 Compose 使用；参数见 [statusLabelArgs] */
    @StringRes
    fun statusLabelRes(): Int = when (status) {
        InstanceStatus.STARTING -> R.string.label_instance_starting
        InstanceStatus.RUNNING -> when {
            networkMode == ExtensionNetworkMode.NAT && natExternalPort > 0 && natExternalPort != internalPort ->
                R.string.label_instance_running_nat
            port > 0 -> R.string.label_instance_running_port
            else -> R.string.label_instance_running_pid
        }
        InstanceStatus.STOPPED -> R.string.label_instance_stopped
        InstanceStatus.EXITED -> R.string.label_instance_exited
    }

    /** [statusLabelRes] 的格式化参数；多余的参数会被格式化器忽略 */
    fun statusLabelArgs(): Array<Any> = when (status) {
        InstanceStatus.RUNNING -> when {
            networkMode == ExtensionNetworkMode.NAT && natExternalPort > 0 && natExternalPort != internalPort ->
                arrayOf<Any>(natExternalPort, internalPort)
            port > 0 -> arrayOf<Any>(port)
            else -> arrayOf<Any>(pid)
        }
        InstanceStatus.EXITED -> arrayOf<Any>(exitCode ?: -1)
        else -> emptyArray()
    }

    /** 状态文案（无 Context：优先读 Application 资源，无上下文时回退中文原文） */
    val statusLabel: String
        get() = when (status) {
            InstanceStatus.STARTING -> rtText(R.string.label_instance_starting, "◌ 启动中…")
            InstanceStatus.RUNNING -> when {
                networkMode == ExtensionNetworkMode.NAT && natExternalPort > 0 && natExternalPort != internalPort ->
                    rtText(
                        R.string.label_instance_running_nat,
                        "● 运行中 · :$natExternalPort→:$internalPort",
                        natExternalPort, internalPort
                    )
                port > 0 -> rtText(R.string.label_instance_running_port, "● 运行中 · :$port", port)
                else -> rtText(R.string.label_instance_running_pid, "● 运行中 · PID $pid", pid)
            }
            InstanceStatus.STOPPED -> rtText(R.string.label_instance_stopped, "○ 已停止")
            InstanceStatus.EXITED -> rtText(R.string.label_instance_exited, "✕ 异常退出 (${exitCode ?: -1})", exitCode ?: -1)
        }
}

/** 从服务输出中识别监听端口。 */
internal object ServiceEndpointProbe {
    private val urlRegex = Regex("""https?://(?:\[[0-9a-fA-F:]+]|[a-zA-Z0-9._-]+):(\d{1,5})(?::|/|\s|$)""")
    private val listenRegex = Regex("""(?i)\blistening\b[^\d\n]{0,24}\b(\d{2,5})\b""")
    private val portRegex = Regex("""(?i)\bport(?:\(s\))?\s*[:=#]?\s*(\d{2,5})\b""")
    private val hostPortRegex = Regex("""\b(?:localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1?]):(\d{2,5})\b""")

    fun detectPort(line: String): Int? {
        val candidate = urlRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: listenRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: portRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: hostPortRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
        return candidate?.takeIf { it in 1..65535 }
    }
}

/** 读取 /proc 构建子进程树并强制终止，避免 sh -c 或 node 子进程残留。 */
internal object ProcessTree {
    fun childrenOf(pid: Int): List<Int> {
        if (File("/proc/$pid").exists()) {
            val direct = runCatching {
                File("/proc/$pid/task/$pid/children").readText().trim()
                    .split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
            }.getOrDefault(emptyList())
            if (direct.isNotEmpty()) return direct
            return runCatching {
                File("/proc").listFiles()?.mapNotNull { dir ->
                    val childPid = dir.name.toIntOrNull() ?: return@mapNotNull null
                    val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@mapNotNull null
                    val close = stat.lastIndexOf(')')
                    if (close < 0) return@mapNotNull null
                    val fields = stat.substring(close + 1).trim().split(Regex("\\s+"))
                    val ppid = fields.getOrNull(1)?.toIntOrNull()
                    if (ppid == pid) childPid else null
                }.orEmpty()
            }.getOrDefault(emptyList())
        }
        return runCatching {
            val p = ProcessBuilder("ps", "-A", "-o", "pid=,ppid=").start()
            val out = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor()
            out.lineSequence().mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                val child = parts.getOrNull(0)?.toIntOrNull()
                val ppid = parts.getOrNull(1)?.toIntOrNull()
                if (ppid == pid) child else null
            }.toList()
        }.getOrDefault(emptyList())
    }

    fun collectTree(rootPid: Int): List<Int> {
        if (rootPid <= 0) return emptyList()
        val out = mutableListOf<Int>()
        val queue = ArrayDeque<Int>()
        val seen = mutableSetOf<Int>()
        queue.add(rootPid)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            out.add(cur)
            childrenOf(cur).forEach { queue.add(it) }
        }
        return out
    }

    fun killTree(rootPid: Int, killer: (Int) -> Unit = { p -> runCatching { android.os.Process.killProcess(p) } }) {
        val tree = collectTree(rootPid)
        tree.forEach(killer)
        tree.asReversed().forEach(killer)
    }
}

class ExtensionInstanceManager(
    private val context: Context,
    private val db: AppDatabase,
    private val settingsRepo: SettingsRepository,
    private val packageManager: CliExtensionPackageManager,
    private val maxLogLines: Int = 200
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val processes = mutableMapOf<String, Process>()
    private val processPids = mutableMapOf<String, Int>()
    private val natRelays = mutableMapOf<String, ExtensionNatRelay>()
    private val logBuffers = mutableMapOf<String, ArrayDeque<String>>()
    private val stopRequested = mutableSetOf<String>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _instances = MutableStateFlow<Map<String, ExtensionInstanceState>>(emptyMap())
    val instances: StateFlow<Map<String, ExtensionInstanceState>> = _instances.asStateFlow()

    init {
        scope.launch {
            _instances.collect { map ->
                val running = synchronized(lock) { processes.isNotEmpty() }
                if (running && map.values.any { it.isActive }) {
                    ExtensionHostService.updateIfRunning(context)
                }
            }
        }
    }

    fun get(alias: String): ExtensionInstanceState {
        val safe = ExtensionSandbox.sanitizeAlias(alias)
        return _instances.value[safe] ?: ExtensionInstanceState(safe)
    }

    suspend fun start(alias: String, extraArgs: String = ""): String = withContext(Dispatchers.IO) {
        val safe = ExtensionSandbox.sanitizeAlias(alias)
        val ext = db.extensionDao().get(safe) ?: return@withContext context.getString(R.string.rt_ext_not_found, safe)
        if (!ext.backgroundAllowed) {
            return@withContext context.getString(R.string.rt_ext_background_not_allowed, safe, safe)
        }
        synchronized(lock) {
            val existing = processes[safe]
            if (existing != null && existing.isAlive) {
                val st = get(safe)
                return@withContext context.getString(R.string.rt_ext_already_running, safe, st.statusLabel)
            }
        }

        val manifest = packageManager.readManifest(safe)
        if (manifest == null && ext.type == "http") {
            return@withContext context.getString(R.string.rt_ext_http_no_process, safe)
        }
        val auth = settingsRepo.currentSettings().cliAuths[safe] ?: CliExtensionAuth()
        val netMode = ExtensionNetworkMode.from(ext.networkMode)
        val internalPort = ext.servicePort.takeIf { it in 1..65535 } ?: findFreePort()
        val externalPort = when (netMode) {
            ExtensionNetworkMode.NAT -> {
                if (ext.natExternalPort == internalPort && ext.natExternalPort in 1..65535) {
                    return@withContext context.getString(R.string.rt_ext_nat_port_same, internalPort)
                }
                ext.natExternalPort.takeIf { it in 1..65535 } ?: findFreePort(exclude = internalPort)
            }
            else -> internalPort
        }
        val host = if (netMode == ExtensionNetworkMode.PASSTHROUGH) "0.0.0.0" else "127.0.0.1"

        val cmd = runCatching {
            if (manifest != null) {
                packageManager.buildBackgroundCommand(safe, manifest, extraArgs, internalPort)
            } else {
                listOf("/system/bin/sh", "-c", ext.target)
            }
        }.getOrElse { return@withContext context.getString(R.string.rt_ext_start_failed, it.message.orEmpty()) }

        val dir = packageManager.extensionDir(safe).takeIf { it.isDirectory }
            ?: ExtensionSandbox.workspaceDir(context)
        val pidFile = File(context.cacheDir, "ext_pids/$safe.pid").apply { parentFile?.mkdirs(); delete() }
        val launchCmd = listOf(
            "/system/bin/sh", "-c",
            "pidfile=\"${'$'}1\"; shift; echo ${'$'}$ > \"${'$'}pidfile\"; exec \"${'$'}@\"",
            "clickey-ext", pidFile.path
        ) + cmd
        val pb = ProcessBuilder(launchCmd).directory(dir).redirectErrorStream(true)
        pb.environment().putAll(NodeRuntime.prepare(context))
        pb.environment()["HOME"] = ExtensionSandbox.prepareHome(context, dir).path
        pb.environment()["TMPDIR"] = ExtensionSandbox.prepareTmp(context, safe).path
        val localBin = File(dir, "node_modules/.bin").path
        pb.environment()["PATH"] = "$localBin:${pb.environment()["PATH"].orEmpty()}"
        pb.environment()["CLICKEY_EXTENSION_DIR"] = dir.path
        pb.environment()["CLICKEY_WORKSPACE_DIR"] = ExtensionSandbox.workspaceDir(context).path
        pb.environment()["CLICKEY_ALIAS"] = safe
        pb.environment()["CLICKEY_BACKGROUND"] = "1"
        pb.environment()["PORT"] = internalPort.toString()
        pb.environment()["HOST"] = host
        pb.environment()["CLICKEY_PORT"] = internalPort.toString()
        pb.environment()["CLICKEY_HOST"] = host
        pb.environment()["CLICKEY_SERVICE_URL"] = "http://127.0.0.1:$internalPort"
        if (netMode == ExtensionNetworkMode.NAT) {
            pb.environment()["CLICKEY_NAT_EXTERNAL_PORT"] = externalPort.toString()
        }
        if (auth.apiKey.isNotBlank()) {
            pb.environment()["CLICKEY_API_KEY"] = auth.apiKey
            val targetEnv = auth.envKey.ifBlank { manifest?.auth?.env.orEmpty() }
            if (targetEnv.isNotBlank()) pb.environment()[targetEnv] = auth.apiKey
        }
        ExtensionNetGuard.applyMode(pb.environment(), ExtensionNetGuard.guardFile(context), netMode)

        val proc = runCatching { pb.start() }.getOrElse {
            updateState(safe) { cur ->
                cur.copy(
                    status = InstanceStatus.EXITED,
                    exitCode = -1,
                    message = context.getString(R.string.rt_ext_start_failed, it.message.orEmpty()),
                    networkMode = netMode
                )
            }
            return@withContext context.getString(R.string.rt_ext_start_failed, it.message.orEmpty())
        }

        var relay: ExtensionNatRelay? = null
        if (netMode == ExtensionNetworkMode.NAT) {
            val candidate = ExtensionNatRelay(context, safe, externalPort, internalPort, scope) { line -> appendLog(safe, line) }
            runCatching { candidate.start() }.onFailure { e ->
                ProcessTree.killTree(readChildPid(pidFile))
                runCatching { proc.destroyForcibly() }
                updateState(safe) { cur ->
                    cur.copy(
                        status = InstanceStatus.EXITED, exitCode = -1, networkMode = netMode,
                        message = context.getString(R.string.rt_ext_nat_bind_failed, externalPort, e.message.orEmpty())
                    )
                }
                return@withContext context.getString(R.string.rt_ext_nat_bind_in_use, externalPort, e.message.orEmpty())
            }
            relay = candidate
        }

        val pid = readChildPid(pidFile)
        synchronized(lock) {
            processes[safe] = proc
            if (pid > 0) processPids[safe] = pid else processPids.remove(safe)
            if (relay != null) natRelays[safe] = relay else natRelays.remove(safe)
            stopRequested.remove(safe)
        }
        val netDesc = when (netMode) {
            ExtensionNetworkMode.LOOPBACK -> context.getString(R.string.rt_ext_net_loopback, internalPort)
            ExtensionNetworkMode.NAT -> context.getString(R.string.rt_ext_net_nat, externalPort, internalPort)
            ExtensionNetworkMode.PASSTHROUGH -> context.getString(R.string.rt_ext_net_passthrough, host, internalPort)
        }
        appendLog(safe, context.getString(R.string.rt_ext_instance_started_log, pid, netDesc))
        updateState(safe) {
            ExtensionInstanceState(
                alias = safe,
                status = InstanceStatus.STARTING,
                pid = pid,
                startedAt = System.currentTimeMillis(),
                port = if (netMode == ExtensionNetworkMode.NAT) externalPort else internalPort,
                internalPort = internalPort,
                natExternalPort = if (netMode == ExtensionNetworkMode.NAT) externalPort else 0,
                localUrl = "http://127.0.0.1:$internalPort",
                lanUrl = if (netMode != ExtensionNetworkMode.LOOPBACK) {
                    "http://${ExtensionNetGuard.localLanIpv4() ?: context.getString(R.string.rt_ext_lan_ip_placeholder)}:$externalPort"
                } else "",
                message = context.getString(R.string.rt_ext_process_started_waiting),
                networkMode = netMode
            )
        }
        syncHostService()

        scope.launch { readOutput(safe, pid, proc, auth.apiKey) }
        scope.launch {
            val code = runCatching { proc.waitFor() }.getOrDefault(-1)
            onProcessExit(safe, pid, proc, code)
        }
        scope.launch {
            delay(1500)
            val stillRunning = synchronized(lock) { processes[safe] === proc && proc.isAlive }
            if (stillRunning) {
                updateState(safe) { cur ->
                    if (cur.status == InstanceStatus.STARTING) {
                        cur.copy(
                            status = InstanceStatus.RUNNING,
                            message = context.getString(R.string.rt_ext_running_prealloc_port, cur.internalPort)
                        )
                    } else cur
                }
            }
        }
        context.getString(R.string.rt_ext_instance_started, safe, pid, netDesc)
    }

    private fun readOutput(alias: String, pid: Int, proc: Process, apiKey: String) {
        val ansiRegex = Regex("\u001B\\[[0-9;?]*[a-zA-Z]")
        runCatching {
            proc.inputStream.bufferedReader().use { reader ->
                val lineBuf = StringBuilder()
                fun flushLine() {
                    if (lineBuf.isEmpty()) return
                    val raw = lineBuf.toString()
                    lineBuf.setLength(0)
                    val clean = ExtensionSandbox.redactSecrets(
                        com.clickey.launcher.data.SecretCipher.redact(raw, apiKey)
                    ).replace(ansiRegex, "").trimEnd()
                    if (clean.isBlank()) return
                    appendLog(alias, clean)
                    val detected = ServiceEndpointProbe.detectPort(clean) ?: return
                    val relay = synchronized(lock) { natRelays[alias] }
                    relay?.updateInternalPort(detected)
                    updateState(alias) { cur ->
                        if (pid > 0 && cur.pid != pid) cur
                        else {
                            val extPort = if (cur.networkMode == ExtensionNetworkMode.NAT) cur.natExternalPort else detected
                            cur.copy(
                                status = InstanceStatus.RUNNING,
                                port = extPort,
                                internalPort = detected,
                                localUrl = "http://127.0.0.1:$detected",
                                lanUrl = if (cur.networkMode != ExtensionNetworkMode.LOOPBACK) {
                                    "http://${ExtensionNetGuard.localLanIpv4() ?: context.getString(R.string.rt_ext_lan_ip_placeholder)}:$extPort"
                                } else "",
                                message = context.getString(R.string.rt_ext_service_ready)
                            )
                        }
                    }
                }
                while (true) {
                    val ch = reader.read()
                    if (ch < 0) break
                    when (ch.toChar()) {
                        '\n', '\r' -> flushLine()
                        else -> if (lineBuf.length < 8192) lineBuf.append(ch.toChar())
                    }
                }
                flushLine()
            }
        }
    }

    private fun onProcessExit(alias: String, pid: Int, proc: Process, code: Int) {
        val (relay, expectedStop) = synchronized(lock) {
            val removed = if (processes[alias] === proc) {
                processes.remove(alias)
                processPids.remove(alias)
                natRelays.remove(alias)
            } else null
            removed to stopRequested.remove(alias)
        }
        relay?.stop()
        appendLog(alias, context.getString(R.string.rt_ext_process_exit_log, code))
        updateState(alias) { cur ->
            if (pid > 0 && cur.pid != pid) cur
            else cur.copy(
                status = if (expectedStop || code == 0) InstanceStatus.STOPPED else InstanceStatus.EXITED,
                exitCode = code,
                message = when {
                    expectedStop -> context.getString(R.string.rt_ext_stopped_manually)
                    code == 0 -> context.getString(R.string.rt_ext_exited_normally)
                    else -> context.getString(R.string.rt_ext_exited_abnormally, code)
                }
            )
        }
        syncHostService()
    }

    fun stop(alias: String, reason: String = context.getString(R.string.rt_ext_stop_reason_forced)): String {
        val safe = ExtensionSandbox.sanitizeAlias(alias)
        val (proc, trackedPid, relay) = synchronized(lock) {
            stopRequested.add(safe)
            Triple(processes.remove(safe), processPids.remove(safe), natRelays.remove(safe))
        }
        relay?.stop()
        if (proc == null || !proc.isAlive) {
            updateState(safe) { cur ->
                if (cur.isActive) cur.copy(status = InstanceStatus.STOPPED, message = reason) else cur
            }
            return context.getString(R.string.rt_ext_not_running_background, safe)
        }
        val pid = trackedPid?.takeIf { it > 0 } ?: get(safe).pid
        if (pid > 0) ProcessTree.killTree(pid)
        runCatching { proc.destroyForcibly() }
        appendLog(safe, context.getString(R.string.rt_ext_stop_tree_log, reason, pid))
        updateState(safe) { cur ->
            cur.copy(status = InstanceStatus.STOPPED, exitCode = null, message = reason)
        }
        syncHostService()
        return context.getString(R.string.rt_ext_force_stopped_instance, safe, pid)
    }

    fun stopAll(): String {
        val aliases = synchronized(lock) { (processes.keys + natRelays.keys).toList() }
        aliases.forEach { stop(it, context.getString(R.string.rt_ext_stop_reason_all)) }
        runCatching {
            context.stopService(Intent(context, ExtensionHostService::class.java))
        }
        return if (aliases.isEmpty()) {
            context.getString(R.string.rt_ext_no_running_instance)
        } else {
            context.getString(R.string.rt_ext_force_stopped_instances, aliases.size, aliases.joinToString(", ") { "/$it" })
        }
    }

    fun logs(alias: String, maxLines: Int = 80): String {
        val st = get(alias)
        val tail = st.logs.takeLast(maxLines)
        if (tail.isEmpty()) return context.getString(R.string.rt_ext_no_logs, st.alias, st.statusLabel)
        return buildString {
            appendLine("/${st.alias} · ${st.statusLabel}${if (st.localUrl.isNotBlank() && st.isActive) " · ${st.localUrl}" else ""}")
            append(tail.joinToString("\n"))
        }
    }

    suspend fun request(
        alias: String,
        method: String,
        path: String,
        body: String = "",
        contentType: String = "application/json"
    ): String = withContext(Dispatchers.IO) {
        val st = get(alias)
        if (!st.isActive) {
            return@withContext context.getString(R.string.rt_ext_instance_not_running, st.alias, st.statusLabel)
        }
        val targetPort = st.internalPort.takeIf { it in 1..65535 } ?: st.port
        if (targetPort !in 1..65535) {
            return@withContext context.getString(R.string.rt_ext_no_http_port, st.alias)
        }
        val rel = path.trim().ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
        val url = "http://127.0.0.1:$targetPort$rel"
        val m = method.uppercase().ifBlank { "GET" }
        val reqBody = when {
            m in listOf("GET", "HEAD") -> null
            body.isEmpty() -> "".toRequestBody(contentType.toMediaType())
            else -> body.toRequestBody(contentType.toMediaType())
        }
        val req = runCatching { Request.Builder().url(url).method(m, reqBody).build() }
            .getOrElse { return@withContext context.getString(R.string.rt_ext_invalid_request, it.message.orEmpty()) }
        runCatching {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val clipped = if (text.length > 12_000) {
                    text.take(12_000) + context.getString(R.string.rt_ext_response_truncated)
                } else {
                    text
                }
                "HTTP ${resp.code} $url\n$clipped"
            }
        }.getOrElse { context.getString(R.string.rt_ext_request_failed, url, it.message.orEmpty()) }
    }

    private fun appendLog(alias: String, line: String) {
        synchronized(lock) {
            val buf = logBuffers.getOrPut(alias) { ArrayDeque() }
            buf.addLast(line)
            while (buf.size > maxLogLines) buf.removeFirst()
            updateStateLocked(alias) { it.copy(logs = buf.toList()) }
        }
    }

    private fun updateState(alias: String, transform: (ExtensionInstanceState) -> ExtensionInstanceState) {
        synchronized(lock) { updateStateLocked(alias, transform) }
    }

    private fun updateStateLocked(alias: String, transform: (ExtensionInstanceState) -> ExtensionInstanceState) {
        val cur = _instances.value
        val prev = cur[alias] ?: ExtensionInstanceState(alias)
        _instances.value = cur + (alias to transform(prev))
    }

    private fun syncHostService() {
        val hasRunning = synchronized(lock) { processes.values.any { it.isAlive } }
        runCatching {
            if (hasRunning) ExtensionHostService.sync(context)
            else context.stopService(Intent(context, ExtensionHostService::class.java))
        }
    }

    private fun readChildPid(pidFile: File): Int {
        repeat(15) {
            val pid = runCatching { pidFile.readText().trim().toIntOrNull() }.getOrNull()
            if (pid != null && pid > 0) return pid
            if (pidFile.exists()) return -1
            runCatching { Thread.sleep(20L) }
        }
        return -1
    }

    private fun findFreePort(exclude: Int = -1): Int = runCatching {
        repeat(20) {
            val p = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
            if (p != exclude) return p
        }
        0
    }.getOrDefault(0)
}
