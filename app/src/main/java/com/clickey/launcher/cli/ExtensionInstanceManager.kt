package com.clickey.launcher.cli

import android.content.Context
import android.content.Intent
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.SettingsRepository
import com.clickey.launcher.service.ExtensionHostService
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

    val statusLabel: String
        get() = when (status) {
            InstanceStatus.STARTING -> "◌ 启动中…"
            InstanceStatus.RUNNING -> when {
                networkMode == ExtensionNetworkMode.NAT && natExternalPort > 0 && natExternalPort != internalPort ->
                    "● 运行中 · :$natExternalPort→:$internalPort"
                port > 0 -> "● 运行中 · :$port"
                else -> "● 运行中 · PID $pid"
            }
            InstanceStatus.STOPPED -> "○ 已停止"
            InstanceStatus.EXITED -> "✕ 异常退出 (${exitCode ?: -1})"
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
        val ext = db.extensionDao().get(safe) ?: return@withContext "未找到扩展 /$safe"
        if (!ext.backgroundAllowed) {
            return@withContext "扩展 /$safe 未开启「允许后台运行」，请先在 设置 › CLI 扩展 › /$safe 中开启"
        }
        synchronized(lock) {
            val existing = processes[safe]
            if (existing != null && existing.isAlive) {
                val st = get(safe)
                return@withContext "扩展 /$safe 已在后台运行（${st.statusLabel}）"
            }
        }

        val manifest = packageManager.readManifest(safe)
        if (manifest == null && ext.type == "http") {
            return@withContext "HTTP 类型扩展 /$safe 无本地常驻进程，可直接用 ext.invoke 调用"
        }
        val auth = settingsRepo.currentSettings().cliAuths[safe] ?: CliExtensionAuth()
        val netMode = ExtensionNetworkMode.from(ext.networkMode)
        val internalPort = ext.servicePort.takeIf { it in 1..65535 } ?: findFreePort()
        val externalPort = when (netMode) {
            ExtensionNetworkMode.NAT -> {
                if (ext.natExternalPort == internalPort && ext.natExternalPort in 1..65535) {
                    return@withContext "NAT 外部端口 ($internalPort) 不能与内部回环端口相同，请将固定端口或 NAT 外部端口设为 0 自动分配"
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
        }.getOrElse { return@withContext "启动失败: ${it.message}" }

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
                cur.copy(status = InstanceStatus.EXITED, exitCode = -1, message = "启动失败: ${it.message}", networkMode = netMode)
            }
            return@withContext "启动失败: ${it.message}"
        }

        var relay: ExtensionNatRelay? = null
        if (netMode == ExtensionNetworkMode.NAT) {
            val candidate = ExtensionNatRelay(safe, externalPort, internalPort, scope) { line -> appendLog(safe, line) }
            runCatching { candidate.start() }.onFailure { e ->
                ProcessTree.killTree(readChildPid(pidFile))
                runCatching { proc.destroyForcibly() }
                updateState(safe) { cur ->
                    cur.copy(
                        status = InstanceStatus.EXITED, exitCode = -1, networkMode = netMode,
                        message = "NAT 外部端口 $externalPort 绑定失败: ${e.message}"
                    )
                }
                return@withContext "NAT 外部端口 $externalPort 绑定失败（可能被占用）: ${e.message}"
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
            ExtensionNetworkMode.LOOPBACK -> "内部回环 (127.0.0.1:$internalPort)"
            ExtensionNetworkMode.NAT -> "NAT 映射 (0.0.0.0:$externalPort → 127.0.0.1:$internalPort)"
            ExtensionNetworkMode.PASSTHROUGH -> "全接口透传 ($host:$internalPort)"
        }
        appendLog(safe, "── 实例启动 PID=$pid · $netDesc ──")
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
                    "http://${ExtensionNetGuard.localLanIpv4() ?: "<局域网IP>"}:$externalPort"
                } else "",
                message = "进程已启动，等待就绪…",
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
                            message = "运行中（未输出监听地址时使用预分配端口 ${cur.internalPort}）"
                        )
                    } else cur
                }
            }
        }
        "已启动扩展实例 /$safe (PID $pid, $netDesc)"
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
                                    "http://${ExtensionNetGuard.localLanIpv4() ?: "<局域网IP>"}:$extPort"
                                } else "",
                                message = "服务已就绪"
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
        appendLog(alias, "── 进程退出 code=$code ──")
        updateState(alias) { cur ->
            if (pid > 0 && cur.pid != pid) cur
            else cur.copy(
                status = if (expectedStop || code == 0) InstanceStatus.STOPPED else InstanceStatus.EXITED,
                exitCode = code,
                message = if (expectedStop) "已手动停止" else if (code == 0) "已正常退出" else "进程异常退出 (code=$code)"
            )
        }
        syncHostService()
    }

    fun stop(alias: String, reason: String = "已强制停止"): String {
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
            return "扩展 /$safe 当前未在后台运行"
        }
        val pid = trackedPid?.takeIf { it > 0 } ?: get(safe).pid
        if (pid > 0) ProcessTree.killTree(pid)
        runCatching { proc.destroyForcibly() }
        appendLog(safe, "── $reason (PID $pid 及子进程树已终止) ──")
        updateState(safe) { cur ->
            cur.copy(status = InstanceStatus.STOPPED, exitCode = null, message = reason)
        }
        syncHostService()
        return "已强制停止扩展实例 /$safe (PID $pid)"
    }

    fun stopAll(): String {
        val aliases = synchronized(lock) { (processes.keys + natRelays.keys).toList() }
        aliases.forEach { stop(it, "全部强制停止") }
        runCatching {
            context.stopService(Intent(context, ExtensionHostService::class.java))
        }
        return if (aliases.isEmpty()) "当前没有运行中的扩展实例" else "已强制停止 ${aliases.size} 个扩展实例: ${aliases.joinToString(", ") { "/$it" }}"
    }

    fun logs(alias: String, maxLines: Int = 80): String {
        val st = get(alias)
        val tail = st.logs.takeLast(maxLines)
        if (tail.isEmpty()) return "扩展 /${st.alias} 暂无运行日志（${st.statusLabel}）"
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
        if (!st.isActive) return@withContext "扩展 /${st.alias} 未在运行（${st.statusLabel}），请先用 ext.start 启动实例"
        val targetPort = st.internalPort.takeIf { it in 1..65535 } ?: st.port
        if (targetPort !in 1..65535) return@withContext "扩展 /${st.alias} 尚未监听 HTTP 端口，无法发起本机请求"
        val rel = path.trim().ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
        val url = "http://127.0.0.1:$targetPort$rel"
        val m = method.uppercase().ifBlank { "GET" }
        val reqBody = when {
            m in listOf("GET", "HEAD") -> null
            body.isEmpty() -> "".toRequestBody(contentType.toMediaType())
            else -> body.toRequestBody(contentType.toMediaType())
        }
        val req = runCatching { Request.Builder().url(url).method(m, reqBody).build() }
            .getOrElse { return@withContext "请求参数无效: ${it.message}" }
        runCatching {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val clipped = if (text.length > 12_000) text.take(12_000) + "\n...（响应已截断）" else text
                "HTTP ${resp.code} $url\n$clipped"
            }
        }.getOrElse { "请求 $url 失败: ${it.message}" }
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
