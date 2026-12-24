package com.clickey.launcher

import com.clickey.launcher.cli.ExtensionDeletionApprover
import com.clickey.launcher.cli.ExtensionInstanceState
import com.clickey.launcher.cli.ExtensionNatRelay
import com.clickey.launcher.cli.ExtensionNetGuard
import com.clickey.launcher.cli.ExtensionNetworkMode
import com.clickey.launcher.cli.InstanceStatus
import com.clickey.launcher.cli.PendingExtensionDeletion
import com.clickey.launcher.cli.ProcessTree
import com.clickey.launcher.cli.ServiceEndpointProbe
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.canAiCreateExtensions
import com.clickey.launcher.data.defaultCapabilityLevels
import com.clickey.launcher.tool.containsAliasRef
import com.clickey.launcher.ui.activeServicesStatus
import com.clickey.launcher.ui.CliHintAction
import com.clickey.launcher.ui.cliHintActions
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExtensionBackgroundTest {
    @Test
    fun `endpoint probe extracts listening port from common server outputs`() {
        assertEquals(3000, ServiceEndpointProbe.detectPort("Server listening on http://0.0.0.0:3000"))
        assertEquals(8080, ServiceEndpointProbe.detectPort("listening on http://[::]:8080"))
        assertEquals(5173, ServiceEndpointProbe.detectPort("  ➜  Local:   http://127.0.0.1:5173/"))
        assertEquals(4000, ServiceEndpointProbe.detectPort("HTTP server listening on port 4000"))
        assertEquals(9090, ServiceEndpointProbe.detectPort("PORT=9090"))
        assertEquals(8081, ServiceEndpointProbe.detectPort("Ready! API at localhost:8081"))
        assertNull(ServiceEndpointProbe.detectPort("version 1.2.3 starting"))
        assertNull(ServiceEndpointProbe.detectPort("invalid port 99999"))
    }

    @Test
    fun `instance state exposes accurate status labels`() {
        assertEquals("○ 已停止", ExtensionInstanceState("demo").statusLabel)
        assertEquals("◌ 启动中…", ExtensionInstanceState("demo", status = InstanceStatus.STARTING).statusLabel)
        assertEquals(
            "● 运行中 · :3000",
            ExtensionInstanceState("demo", status = InstanceStatus.RUNNING, pid = 123, port = 3000).statusLabel
        )
        assertEquals(
            "✕ 异常退出 (1)",
            ExtensionInstanceState("demo", status = InstanceStatus.EXITED, exitCode = 1).statusLabel
        )
    }

    @Test
    fun `net guard merges NODE_OPTIONS without duplicating require flag`() {
        val guard = File("/tmp/guard/clickey_net_guard.cjs")
        val env = mutableMapOf("NODE_OPTIONS" to "--max-old-space-size=256")
        ExtensionNetGuard.applyTo(env, guard, networkExposed = false)
        assertEquals("0", env[ExtensionNetGuard.ENV_NETWORK_EXPOSED])
        assertTrue(env["NODE_OPTIONS"]!!.startsWith("--max-old-space-size=256 "))
        assertTrue(env["NODE_OPTIONS"]!!.contains("--require=/tmp/guard/clickey_net_guard.cjs"))

        ExtensionNetGuard.applyTo(env, guard, networkExposed = true)
        assertEquals("1", env[ExtensionNetGuard.ENV_NETWORK_EXPOSED])
        assertEquals(1, Regex("clickey_net_guard\\.cjs").findAll(env["NODE_OPTIONS"]!!).count())
    }

    @Test
    fun `net guard clamps wildcard listen to loopback unless network exposed`() {
        val node = findHostNode() ?: return
        val tmp = File(System.getProperty("java.io.tmpdir"), "clickey_guard_test_${System.nanoTime()}.cjs")
        tmp.writeText(ExtensionNetGuard.script())
        try {
            val probeJs = """
                require('http').createServer((q, s) => s.end('ok')).listen(0, '0.0.0.0', function () {
                  console.log('BOUND:' + this.address().address);
                  this.close();
                });
            """.trimIndent()

            val blocked = runNode(node, tmp, probeJs, exposed = false)
            assertTrue("expected clamp log in: $blocked", blocked.contains("[clickey-net-guard]"))
            assertTrue("expected loopback bind in: $blocked", blocked.contains("BOUND:127.0.0.1"))

            val allowed = runNode(node, tmp, probeJs, exposed = true)
            assertFalse(allowed.contains("[clickey-net-guard]"))
            assertTrue("expected wildcard bind in: $allowed", allowed.contains("BOUND:0.0.0.0"))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `process tree collects and kills shell with child processes`() {
        val pidFile = File(System.getProperty("java.io.tmpdir"), "clickey_tree_test_${System.nanoTime()}.pid")
        val shell = if (File("/system/bin/sh").canExecute()) "/system/bin/sh" else "/bin/sh"
        val cmd = listOf(
            shell, "-c",
            "pidfile=\"${'$'}1\"; shift; echo ${'$'}$ > \"${'$'}pidfile\"; exec \"${'$'}@\"",
            "clickey-test", pidFile.absolutePath,
            shell, "-c", "sleep 30 & sleep 30 & wait"
        )
        val proc = ProcessBuilder(cmd).start()
        try {
            var rootPid = -1
            repeat(50) {
                rootPid = runCatching { pidFile.readText().trim().toInt() }.getOrDefault(-1)
                if (rootPid > 0) return@repeat
                Thread.sleep(20)
            }
            assertTrue("pid file should be written", rootPid > 0)
            Thread.sleep(150)
            val tree = ProcessTree.collectTree(rootPid)
            assertTrue("expected shell + 2 sleeps, got $tree", tree.size >= 3)

            ProcessTree.killTree(rootPid) { p: Int ->
                ProcessBuilder(listOf("/bin/kill", "-9", p.toString())).start().waitFor()
            }
            assertTrue(proc.waitFor(3, TimeUnit.SECONDS))
            Thread.sleep(300)
            val survivors = tree.filter { p -> !isProcessTerminated(p) }
            assertEquals("no child processes should survive force stop: $survivors", emptyList<Int>(), survivors)
        } finally {
            runCatching { proc.destroyForcibly() }
            pidFile.delete()
        }
    }

    @Test
    fun `network mode parses aliases and falls back to loopback`() {
        assertEquals(ExtensionNetworkMode.LOOPBACK, ExtensionNetworkMode.from("loopback"))
        assertEquals(ExtensionNetworkMode.NAT, ExtensionNetworkMode.from("NAT"))
        assertEquals(ExtensionNetworkMode.PASSTHROUGH, ExtensionNetworkMode.from("passthrough"))
        assertEquals(ExtensionNetworkMode.LOOPBACK, ExtensionNetworkMode.from("unknown"))
        assertEquals(ExtensionNetworkMode.LOOPBACK, ExtensionNetworkMode.from(null))
    }

    @Test
    fun `nat relay forwards tcp traffic and follows internal port updates`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val echo1 = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val echo2 = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val echoJob1 = scope.launch(Dispatchers.IO) { serveEcho(scope, echo1, "ONE") }
        val echoJob2 = scope.launch(Dispatchers.IO) { serveEcho(scope, echo2, "TWO") }
        val externalPort = ServerSocket(0).use { it.localPort }
        val relay = ExtensionNatRelay("demo", externalPort, echo1.localPort, scope) {}
        try {
            relay.start()
            assertEquals("ONE:hello", roundTrip(externalPort, "hello"))

            relay.updateInternalPort(echo2.localPort)
            assertEquals("TWO:world", roundTrip(externalPort, "world"))
        } finally {
            relay.stop()
            echo1.close()
            echo2.close()
            echoJob1.cancel()
            echoJob2.cancel()
            scope.cancel()
        }
        assertTrue(runCatching { Socket("127.0.0.1", externalPort).close() }.isFailure)
    }

    private suspend fun serveEcho(scope: CoroutineScope, server: ServerSocket, tag: String) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: java.io.IOException) {
                null
            } ?: break
            scope.launch(Dispatchers.IO) {
                client.use { s ->
                    val line = s.inputStream.bufferedReader().readLine() ?: return@use
                    s.outputStream.write("$tag:$line\n".toByteArray())
                    s.outputStream.flush()
                }
            }
        }
    }

    private fun roundTrip(port: Int, msg: String): String =
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            s.outputStream.write("$msg\n".toByteArray())
            s.outputStream.flush()
            s.inputStream.bufferedReader().readLine()
        }

    @Test
    fun `bottom status bar summarizes active background services`() {
        assertEquals(null, activeServicesStatus(listOf(ExtensionInstanceState("idle"))))
        val nat = ExtensionInstanceState(
            "clickey_srv_demo", status = InstanceStatus.RUNNING, pid = 100,
            port = 41888, internalPort = 42569, natExternalPort = 41888,
            networkMode = ExtensionNetworkMode.NAT
        )
        assertEquals("● 服务 clickey_srv_demo :41888", activeServicesStatus(listOf(nat)))
        val second = ExtensionInstanceState("api", status = InstanceStatus.RUNNING, pid = 101, port = 8080)
        assertEquals("● 服务 api :8080 等 2 个", activeServicesStatus(listOf(nat, second)))
    }

    @Test
    fun `ai create extensions requires both plugins exposure and explicit create toggle`() {
        val exposed = defaultCapabilityLevels() + (AiCapability.PLUGINS to AiPermissionLevel.AI)
        val localOnly = defaultCapabilityLevels() + (AiCapability.PLUGINS to AiPermissionLevel.LOCAL)
        assertFalse(canAiCreateExtensions(LauncherSettings(localMode = false, capabilityLevels = exposed, allowAiCreateExtensions = false)))
        assertFalse(canAiCreateExtensions(LauncherSettings(localMode = false, capabilityLevels = localOnly, allowAiCreateExtensions = true)))
        assertFalse(canAiCreateExtensions(LauncherSettings(localMode = true, capabilityLevels = exposed, allowAiCreateExtensions = true)))
        assertTrue(canAiCreateExtensions(LauncherSettings(localMode = false, capabilityLevels = exposed, allowAiCreateExtensions = true)))
    }

    @Test
    fun `hint actions fill symbols on blank input and subcommands on slash input`() {
        fun fillFor(input: String, prefix: String): String? =
            cliHintActions(input).firstOrNull { it.label.startsWith(prefix) }?.fillText
                ?: error("no action '$prefix' for '$input': ${cliHintActions(input)}")

        val blank = cliHintActions("")
        assertEquals(listOf("@", "#", "!", "*", "+", "-"), blank.map { it.fillText })
        assertEquals("/msg list", fillFor("/msg", "list"))
        assertEquals("/ext list", fillFor("/ex", "list"))
        assertEquals("/msg ", cliHintActions("/ms").first().fillText)
        assertEquals(listOf("/todo ", "/timer "), cliHintActions("/t").map { it.fillText })
        assertEquals("@list", fillFor("@li", "list"))
        assertEquals("/ext start ", cliHintActions("/ext st").first().fillText)
        assertEquals("/ext list", cliHintActions("/ext ").first().fillText)
        assertEquals("/ext net demo nat", fillFor("/ext net demo ", "nat"))
        assertEquals("/ext bg demo off", fillFor("/ext bg demo ", "off"))
        assertEquals("@list", fillFor("@", "list"))

        assertTrue(cliHintActions("/msg").first { it.label.startsWith("list") }.autoSubmit)
        assertTrue(cliHintActions("!list").first { it.label.startsWith("list") }.autoSubmit)
        assertTrue(cliHintActions("/ext net demo ").first { it.label.startsWith("loopback") }.autoSubmit)
        assertFalse(cliHintActions("/ms").first().autoSubmit)
        assertFalse(cliHintActions("/ext start ").first().autoSubmit)
        assertFalse(cliHintActions("!").first().autoSubmit)
    }

    @Test
    fun `full width symbol prefixes suggest half width equivalents`() {
        assertEquals("/help", cliHintActions("／help").first().fillText)
        assertEquals("/help", cliHintActions("、help").first().fillText)
        assertEquals("!note", cliHintActions("！note").first().fillText)
        assertEquals("-todo", cliHintActions("—todo").first().fillText)
        assertEquals(":10086", cliHintActions("：10086").first().fillText)
        // 已是半角时不给出切换建议
        assertFalse(cliHintActions("/help").first().label.startsWith("切换为"))
        assertFalse(cliHintActions("!note").first().label.startsWith("切换为"))
    }

    @Test
    fun `multi level hints cover second level subcommands and third level ext aliases`() {
        fun fillFor(input: String, prefix: String, aliases: List<String> = emptyList()): CliHintAction =
            cliHintActions(input, aliases).firstOrNull { it.label.startsWith(prefix) }
                ?: error("no action '$prefix' for '$input': ${cliHintActions(input, aliases)}")

        assertEquals("/todo list", fillFor("/todo ", "list").fillText)
        assertTrue(fillFor("/todo ", "list").autoSubmit)
        assertEquals("/todo list", fillFor("/todo l", "list").fillText)
        assertEquals("/todo done ", fillFor("/todo ", "done").fillText)
        assertEquals("/msg list", fillFor("/msg ", "list").fillText)
        assertEquals("/note list", fillFor("/note ", "list").fillText)
        assertEquals("/dial log", fillFor("/dial ", "log").fillText)
        assertEquals("/weather off", fillFor("/weather ", "off").fillText)

        val aliases = listOf("mmx-cli", "demo")
        assertEquals("/ext start mmx-cli", fillFor("/ext start ", "mmx-cli", aliases).fillText)
        assertTrue(fillFor("/ext start ", "mmx-cli", aliases).autoSubmit)
        assertEquals("/ext net demo ", fillFor("/ext net ", "demo", aliases).fillText)
        assertEquals("/ext stop all", fillFor("/ext stop ", "all", aliases).fillText)
        assertEquals("/ext stop demo", fillFor("/ext stop ", "demo", aliases).fillText)
        assertEquals("/ext net demo nat", fillFor("/ext net demo ", "nat", aliases).fillText)
        assertEquals("/ext bg demo on", fillFor("/ext bg demo ", "on", aliases).fillText)

        assertEquals(com.clickey.launcher.data.AiPermissionLevel.AI, com.clickey.launcher.data.AiCapability.APPS.defaultLevel)
        assertTrue("device.openApp" in com.clickey.launcher.data.AiCapability.APPS.nodeCommands)
    }

    @Test
    fun `deletion approver suspends until user resolves and alias matcher respects boundaries`() = runBlocking {
        val approver = ExtensionDeletionApprover(timeoutMs = 5_000)
        val req = PendingExtensionDeletion("ai_hello", "AI Hello", "1 file")
        val waiting = async { approver.requestApproval(req) }
        while (approver.pending.value == null) kotlinx.coroutines.yield()
        assertEquals(req, approver.pending.first())
        approver.resolve(true)
        assertTrue(waiting.await())
        assertEquals(null, approver.pending.first())

        assertTrue(containsAliasRef("call /ai_hello now", "ai_hello"))
        assertTrue(containsAliasRef("\"alias\": \"ai_hello\"", "ai_hello"))
        assertFalse(containsAliasRef("call /ai_hello_v2 now", "ai_hello"))
        assertFalse(containsAliasRef("my_ai_hello", "ai_hello"))
    }

    @Test
    fun `plugins capability declares all background and network tool commands`() {
        val cmds = AiCapability.PLUGINS.nodeCommands
        listOf("ext.start", "ext.stop", "ext.status", "ext.logs", "ext.request", "ext.configure", "ext.create").forEach {
            assertTrue("missing $it in PLUGINS.nodeCommands", it in cmds)
        }
        assertNotNull(cmds)
    }

    @Test
    fun `timer finished flag persists until acknowledged or reset`() {
        val state = com.clickey.launcher.service.TimerState
        try {
            state.update(3L, 3L, true, "tea")
            assertTrue(state.running.value)
            assertFalse(state.finished.value)

            state.markFinished("tea")
            assertFalse(state.running.value)
            assertEquals(0L, state.remainingSeconds.value)
            assertEquals("tea", state.label.value)
            assertTrue(state.finished.value)

            state.acknowledgeFinished()
            assertFalse(state.finished.value)

            state.markFinished("tea")
            state.update(10L, 10L, true, "new")
            assertFalse(state.finished.value)

            state.markFinished("tea")
            state.update(0L, 0L, false, "")
            assertFalse(state.finished.value)
        } finally {
            state.update(0L, 0L, false, "")
        }
    }

    private fun isProcessTerminated(pid: Int): Boolean {
        val p = ProcessBuilder("/bin/ps", "-o", "stat=", "-p", pid.toString()).redirectErrorStream(true).start()
        val stat = p.inputStream.bufferedReader().use { it.readText() }.trim()
        p.waitFor()
        return stat.isEmpty() || stat.startsWith("Z")
    }

    private fun findHostNode(): String? {
        val pathEnv = System.getenv("PATH").orEmpty()
        return pathEnv.split(File.pathSeparator)
            .map { File(it, "node") }
            .firstOrNull { it.canExecute() }
            ?.absolutePath
            ?: listOf("/opt/homebrew/bin/node", "/usr/local/bin/node").firstOrNull { File(it).canExecute() }
    }

    private fun runNode(node: String, guard: File, script: String, exposed: Boolean): String {
        val pb = ProcessBuilder(node, "--require=${guard.absolutePath}", "-e", script)
            .redirectErrorStream(true)
        ExtensionNetGuard.applyTo(pb.environment(), guard, exposed)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        assertTrue(proc.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, proc.exitValue())
        return out
    }
}
