package com.clickey.launcher

import com.clickey.launcher.cli.CliAuthMode
import com.clickey.launcher.cli.CliAuthStatus
import com.clickey.launcher.cli.CliExtensionAuth
import com.clickey.launcher.cli.CliExtensionRuntime
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.canExposeCapabilityToAi
import com.clickey.launcher.data.canUseCapabilityLocally
import com.clickey.launcher.data.defaultCapabilityLevels
import com.clickey.launcher.data.exposedNodeCommands
import com.clickey.launcher.data.parseCapabilityLevels
import com.clickey.launcher.data.serializeCapabilityLevels
import com.clickey.launcher.openclaw.OpenClawNodeProtocol
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiFoundationTest {
    @Test
    fun `top right indicator follows priority and state rules`() {
        fun resolve(
            local: Boolean = false,
            mode: com.clickey.launcher.data.AiRuntimeMode = com.clickey.launcher.data.AiRuntimeMode.CLI,
            ocConfigured: Boolean = true,
            ocState: com.clickey.launcher.openclaw.OcConnectionState = com.clickey.launcher.openclaw.OcConnectionState.CONNECTED,
            approvals: Int = 0,
            cliSelected: Boolean = true,
            cliReady: Boolean = true,
            executing: Boolean = false,
            failed: Boolean = false
        ) = com.clickey.launcher.cli.resolveAiIndicator(
            local, mode, ocConfigured, ocState, approvals, cliSelected, cliReady, executing, failed
        )
        val cli = com.clickey.launcher.data.AiRuntimeMode.CLI
        val oc = com.clickey.launcher.data.AiRuntimeMode.OPENCLAW

        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.GREEN, resolve(mode = cli))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_GREEN, resolve(mode = cli, executing = true))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.RED, resolve(mode = cli, cliReady = false, executing = true))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.RED, resolve(mode = cli, failed = true))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_GREEN, resolve(mode = cli, failed = true, executing = true))
        assertEquals(
            com.clickey.launcher.cli.AiIndicatorLevel.YELLOW,
            com.clickey.launcher.cli.resolveAiIndicator(
                localMode = false,
                aiMode = cli,
                ocConfigured = false,
                ocState = com.clickey.launcher.openclaw.OcConnectionState.DISCONNECTED,
                ocPendingApprovals = 0,
                cliSelected = true,
                cliAuthReady = true,
                executing = false,
                lastSessionFailed = true,
                awaitingPrompt = true
            )
        )
        assertEquals(
            com.clickey.launcher.cli.AiIndicatorLevel.YELLOW,
            com.clickey.launcher.cli.resolveAiIndicator(
                localMode = false,
                aiMode = cli,
                ocConfigured = false,
                ocState = com.clickey.launcher.openclaw.OcConnectionState.DISCONNECTED,
                ocPendingApprovals = 0,
                cliSelected = true,
                cliAuthReady = true,
                executing = true,
                lastSessionFailed = false,
                awaitingPrompt = true
            )
        )
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.GRAY, resolve(mode = cli, cliSelected = false))

        assertFalse(com.clickey.launcher.cli.isLastHistoryEntryError(emptyList()))
        assertFalse(com.clickey.launcher.cli.isLastHistoryEntryError(listOf(com.clickey.launcher.cli.CliHistoryEntry.Text("ok"))))
        assertTrue(
            com.clickey.launcher.cli.isLastHistoryEntryError(
                listOf(
                    com.clickey.launcher.cli.CliHistoryEntry.Command(1, "a", listOf("ok"), com.clickey.launcher.cli.CliCommandResult(exitCode = 0)),
                    com.clickey.launcher.cli.CliHistoryEntry.Command(2, "b", listOf("err"), com.clickey.launcher.cli.CliCommandResult(failed = true))
                )
            )
        )
        assertTrue(
            com.clickey.launcher.cli.isLastHistoryEntryError(
                listOf(com.clickey.launcher.cli.CliHistoryEntry.Command(3, "c", listOf("err"), com.clickey.launcher.cli.CliCommandResult(exitCode = 1)))
            )
        )
        assertFalse(
            com.clickey.launcher.cli.isLastHistoryEntryError(
                listOf(
                    com.clickey.launcher.cli.CliHistoryEntry.Command(2, "b", listOf("err"), com.clickey.launcher.cli.CliCommandResult(failed = true)),
                    com.clickey.launcher.cli.CliHistoryEntry.Command(3, "c", listOf("ok"), com.clickey.launcher.cli.CliCommandResult(exitCode = 0))
                )
            )
        )

        assertTrue(
            com.clickey.launcher.cli.CliEngine.BUILTIN_COMMANDS.containsAll(
                listOf("weather", "w", "todo", "compact", "ai", "ask", "ext", "clear", "dial")
            )
        )
        assertFalse(com.clickey.launcher.cli.CliEngine.BUILTIN_COMMANDS.contains("call"))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.GREEN, resolve(mode = oc, ocState = com.clickey.launcher.openclaw.OcConnectionState.CONNECTED))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.GRAY, resolve(mode = oc, ocState = com.clickey.launcher.openclaw.OcConnectionState.DISCONNECTED, approvals = 0))
        assertEquals(com.clickey.launcher.cli.AiIndicatorLevel.RED, resolve(mode = oc, ocState = com.clickey.launcher.openclaw.OcConnectionState.ERROR))
        assertEquals(
            com.clickey.launcher.cli.AiIndicatorLevel.YELLOW,
            resolve(mode = oc, ocState = com.clickey.launcher.openclaw.OcConnectionState.ERROR, approvals = 1, executing = true)
        )
    }

    @Test
    fun `adapter catalog fills blank ai template without overriding custom values`() {
        val specs = com.clickey.launcher.cli.CliAdapterCatalog.parseSpecs(
            """
            {
              "mmx-cli": {
                "aiEntry": "text chat --message \"{prompt}\" --output json --non-interactive",
                "auth": {
                  "mode": "api_key",
                  "env": "MINIMAX_API_KEY",
                  "loginArgs": "auth login --api-key {key} --non-interactive"
                }
              }
            }
            """.trimIndent()
        )
        val blank = com.clickey.launcher.cli.CliExtManifest(
            id = "mmx-cli",
            runtime = "node",
            entry = "dist/index.js {args}"
        )
        val enriched = com.clickey.launcher.cli.CliAdapterCatalog.applyTo(blank, "mmx-cli", specs)
        assertEquals("text chat --message \"{prompt}\" --output json --non-interactive", enriched.aiEntry)
        assertEquals("MINIMAX_API_KEY", enriched.auth.env)
        assertEquals("auth login --api-key {key} --non-interactive", enriched.auth.loginArgs)

        val custom = blank.copy(aiEntry = "-p \"{prompt}\"", auth = com.clickey.launcher.cli.CliExtAuthSpec(env = "MY_KEY"))
        val kept = com.clickey.launcher.cli.CliAdapterCatalog.applyTo(custom, "mmx-cli", specs)
        assertEquals("-p \"{prompt}\"", kept.aiEntry)
        assertEquals("MY_KEY", kept.auth.env)
    }

    @Test
    fun `bundled cli_adapters json parses and matches mmx-cli`() {
        val file = java.io.File("src/main/assets/cli_adapters.json")
        val specs = com.clickey.launcher.cli.CliAdapterCatalog.parseSpecs(file.readText())
        assertTrue("bundled specs should not be empty", specs.isNotEmpty())
        assertNotNull(specs["mmx-cli"])
        val enriched = com.clickey.launcher.cli.CliAdapterCatalog.applyTo(
            com.clickey.launcher.cli.CliExtManifest(id = "mmx-cli", entry = "dist/mmx.mjs {args}"),
            "mmx-cli",
            specs
        )
        assertTrue(enriched.aiEntry.contains("text chat"))
    }

    @Test
    fun `bundled mmx adapter declares media entries at top level`() {
        val file = java.io.File("src/main/assets/cli_adapters.json")
        val specs = com.clickey.launcher.cli.CliAdapterCatalog.parseSpecs(file.readText())
        val spec = specs.getValue("mmx-cli")
        // visionEntry/transcribeEntry 必须位于 spec 顶层，嵌套在 auth 内会被静默丢弃
        assertTrue(spec.visionEntry.contains("vision describe --image"))
        assertTrue(spec.transcribeEntry.contains("speech transcribe --file"))
        assertTrue(spec.auth?.loginArgs?.contains("auth login --api-key {key}") == true)
        // region 不再硬编码，由 CLI 自行探测（global/cn 双区域自适应）
        assertFalse(spec.auth?.loginArgs?.contains("--region") == true)
    }

    @Test
    fun `capability merge prefers manifest over adapter over probe`() {
        val probed = com.clickey.launcher.cli.CliExtCapability(
            id = "text_chat", kind = "chat", command = "text chat",
            params = listOf(com.clickey.launcher.cli.CliExtCapabilityParam("message", "--message", required = true))
        )
        val adapterSpec = com.clickey.launcher.cli.CliAdapterCatalog.CliAdapterSpec(
            capabilities = listOf(
                com.clickey.launcher.cli.CliExtCapability(
                    id = "text_chat", kind = "chat", command = "text chat", title = "适配表标题"
                )
            )
        )
        val specs = mapOf("mmx-cli" to adapterSpec)
        val base = com.clickey.launcher.cli.CliExtManifest(id = "mmx-cli", entry = "dist/mmx.mjs {args}")

        val withProbe = com.clickey.launcher.cli.CliAdapterCatalog.applyTo(base, "mmx-cli", specs, listOf(probed))
        assertEquals(1, withProbe.capabilities.size)
        assertEquals("适配表标题", withProbe.capabilities.first().title)
        assertEquals("--message", withProbe.capabilities.first().params.first().flag)

        val withManifest = com.clickey.launcher.cli.CliAdapterCatalog.applyTo(
            base.copy(capabilities = listOf(
                com.clickey.launcher.cli.CliExtCapability(id = "text_chat", title = "作者标题")
            )),
            "mmx-cli", specs, listOf(probed)
        )
        assertEquals("作者标题", withManifest.capabilities.first().title)
    }

    @Test
    fun `capability defaults preserve local features and keep sensitive sensors off`() {
        val defaults = defaultCapabilityLevels()
        assertEquals(AiPermissionLevel.LOCAL, defaults[AiCapability.SMS])
        assertEquals(AiPermissionLevel.LOCAL, defaults[AiCapability.CONTACTS])
        assertEquals(AiPermissionLevel.LOCAL, defaults[AiCapability.CALENDAR])
        assertEquals(AiPermissionLevel.OFF, defaults[AiCapability.LOCATION])
        assertEquals(AiPermissionLevel.OFF, defaults[AiCapability.CAMERA])
        assertEquals(AiPermissionLevel.OFF, defaults[AiCapability.SCREEN])
    }

    @Test
    fun `capability levels serialize and gate local versus ai access`() {
        val levels = defaultCapabilityLevels().toMutableMap()
        levels[AiCapability.SMS] = AiPermissionLevel.OFF
        levels[AiCapability.CONTACTS] = AiPermissionLevel.LOCAL
        levels[AiCapability.CALENDAR] = AiPermissionLevel.AI
        levels[AiCapability.APPS] = AiPermissionLevel.LOCAL

        val restored = parseCapabilityLevels(serializeCapabilityLevels(levels))
        // PERSONAL 非四档能力，AI_READ 在迁移中被提升为 AI
        levels[AiCapability.PERSONAL] = AiPermissionLevel.AI
        assertEquals(levels, restored)

        assertFalse(canUseCapabilityLocally(levels, AiCapability.SMS))
        assertTrue(canUseCapabilityLocally(levels, AiCapability.CONTACTS))
        assertTrue(canUseCapabilityLocally(levels, AiCapability.CALENDAR))

        // Local mode never exposes data to AI even when level is AI
        assertFalse(canExposeCapabilityToAi(levels, AiCapability.CALENDAR, localMode = true))
        assertTrue(exposedNodeCommands(levels, localMode = true).isEmpty())

        // AI integration mode exposes only AI-level capabilities
        assertFalse(canExposeCapabilityToAi(levels, AiCapability.CONTACTS, localMode = false))
        val exposed = exposedNodeCommands(levels, localMode = false)
        assertEquals(listOf("calendar.events", "calendar.add", "personal.items"), exposed)
    }

    @Test
    fun `capability parser tolerates unknown entries`() {
        val parsed = parseCapabilityLevels("SMS=3,UNKNOWN=1,CAMERA=99")
        assertEquals(AiPermissionLevel.AI, parsed[AiCapability.SMS])
        assertEquals(AiPermissionLevel.OFF, parsed[AiCapability.CAMERA])
        assertEquals(AiCapability.entries.size, parsed.size)
    }

    @Test
    fun `legacy v1 settings migrate implicit APPS local to AI while v2 preserves explicit choice`() {
        // 四档枚举：0=OFF, 1=LOCAL, 2=AI_READ, 3=AI；v1 旧数据用旧 ordinal，迁移时按档语义调整
        val legacy = "DEVICE=1,APPS=1,NOTIFICATIONS=2,CONTACTS=0,CALENDAR=0,CALLS=0,SMS=0,LOCATION=0,CAMERA=0,PHOTOS=0,SCREEN=0,MOTION=0,FILES=2,PLUGINS=2"
        val migrated = parseCapabilityLevels(legacy)
        assertEquals(AiPermissionLevel.AI, migrated[AiCapability.APPS])
        assertEquals(AiPermissionLevel.LOCAL, migrated[AiCapability.DEVICE])
        assertEquals(AiPermissionLevel.AI, migrated[AiCapability.NOTIFICATIONS])

        val explicitLocal = parseCapabilityLevels(serializeCapabilityLevels(migrated + (AiCapability.APPS to AiPermissionLevel.LOCAL)))
        assertEquals(AiPermissionLevel.LOCAL, explicitLocal[AiCapability.APPS])
    }

    @Test
    fun `only sms supports write granularity and ai_read is normalized away for three-tier capabilities`() {
        // 仅 SMS 支持四档；NOTIFICATIONS 存 AI_READ 时应被归一化为 AI
        assertEquals(true, AiCapability.SMS.supportsWriteGranularity)
        assertEquals(false, AiCapability.NOTIFICATIONS.supportsWriteGranularity)
        val parsed = parseCapabilityLevels("v=2,SMS=2,NOTIFICATIONS=2")
        assertEquals(AiPermissionLevel.AI_READ, parsed[AiCapability.SMS])
        assertEquals(AiPermissionLevel.AI, parsed[AiCapability.NOTIFICATIONS])
    }

    @Test
    fun `ai capable cli extensions are detected and other cli tools remain usable`() {
        val kimi = ExtensionEntity("kimi", "cli", "kimi -p {args}")
        val claudeCmd = ExtensionEntity("claude", "cmd", "claude -p {args}")
        val weather = ExtensionEntity("weather", "cmd", "/system/bin/sh weather.sh {args}")
        val bridge = ExtensionEntity("remote-kimi", "http", "http://192.168.1.8:8787/kimi?q={args}")

        assertTrue(CliExtensionRuntime.isAiCapable(kimi))
        assertTrue(CliExtensionRuntime.isAiCapable(claudeCmd))
        assertTrue(CliExtensionRuntime.isAiCapable(bridge))
        assertFalse(CliExtensionRuntime.isAiCapable(weather))

        val options = CliExtensionRuntime.aiCapableExtensions(listOf(kimi, claudeCmd, weather, bridge))
        assertEquals(listOf("kimi", "claude", "remote-kimi"), options.map { it.alias })
    }

    @Test
    fun `active cli alias falls back to first ai extension without overriding valid choice`() {
        val mmx = ExtensionEntity("mmx-cli", "cli", "node mmx.mjs {args}")
        val kimi = ExtensionEntity("kimi", "cli", "kimi -p {args}")
        val weather = ExtensionEntity("weather", "cmd", "/system/bin/sh weather.sh {args}")
        val exts = listOf(weather, mmx, kimi)

        assertEquals("mmx-cli", CliExtensionRuntime.resolveActiveAlias("", exts))
        assertEquals("mmx-cli", CliExtensionRuntime.resolveActiveAlias("deleted-ext", exts))
        assertEquals("kimi", CliExtensionRuntime.resolveActiveAlias("kimi", exts))
        assertEquals("", CliExtensionRuntime.resolveActiveAlias("", listOf(weather)))
    }

    @Test
    fun `cli auth readiness and request building inject bearer token`() {
        val none = CliExtensionAuth(mode = CliAuthMode.NONE)
        assertTrue(none.isReady)

        val missingKey = CliExtensionAuth(mode = CliAuthMode.API_KEY)
        assertFalse(missingKey.isReady)

        val withKey = CliExtensionAuth(mode = CliAuthMode.API_KEY, apiKey = "sk-test-123")
        assertTrue(withKey.isReady)
        assertEquals(withKey, CliExtensionRuntime.parseAuths(CliExtensionRuntime.serializeAuths(mapOf("kimi" to withKey)))["kimi"])

        val ext = ExtensionEntity("kimi", "cli", "http://127.0.0.1:8787/kimi?q={args}")
        val url = CliExtensionRuntime.resolveHttpUrl(ext, "你好 world", withKey)!!
        val req = CliExtensionRuntime.buildRequest(url, "你好 world", withKey)
        assertEquals("Bearer sk-test-123", req.header("Authorization"))
        assertTrue(req.url.toString().contains("%E4%BD%A0%E5%A5%BD+world"))

        val oauthPending = CliExtensionAuth(mode = CliAuthMode.OAUTH, oauthStatus = CliAuthStatus.OAUTH_PENDING)
        assertFalse(oauthPending.isReady)
        val oauthDone = oauthPending.copy(oauthStatus = CliAuthStatus.OAUTH_AUTHENTICATED)
        assertTrue(oauthDone.isReady)
    }

    @Test
    fun `node runtime command line tokenizer respects quotes and escapes`() {
        assertEquals(
            listOf("text", "chat", "--message", "你好 world", "--output", "json"),
            com.clickey.launcher.cli.NodeRuntime.splitCommandLine("text chat --message \"你好 world\" --output json")
        )
        assertEquals(
            listOf("--system", "it's fine", "a b"),
            com.clickey.launcher.cli.NodeRuntime.splitCommandLine("--system 'it'\\''s fine' a\\ b")
        )
        assertEquals(emptyList<String>(), com.clickey.launcher.cli.NodeRuntime.splitCommandLine("   "))
    }

    @Test
    fun `openclaw node handshake and invoke gate follow ai exposure settings`() {
        val params = OpenClawNodeProtocol.buildNodeConnectParams(
            deviceName = "PHN110",
            token = "gw-token",
            nonce = "abc",
            exposedCommands = listOf("device.info", "calendar.events"),
            permissionFlags = mapOf("calendar" to true)
        )
        assertEquals("node", params["role"]?.jsonPrimitive?.content)
        assertEquals("node", params["client"]?.jsonObject?.get("mode")?.jsonPrimitive?.content)
        assertEquals(2, params["commands"]?.jsonArray?.size)
        assertEquals("gw-token", params["auth"]?.jsonObject?.get("token")?.jsonPrimitive?.content)

        val levels = defaultCapabilityLevels().toMutableMap()
        levels[AiCapability.CALENDAR] = AiPermissionLevel.AI
        levels[AiCapability.CONTACTS] = AiPermissionLevel.LOCAL
        levels[AiCapability.SMS] = AiPermissionLevel.OFF
        levels[AiCapability.APPS] = AiPermissionLevel.LOCAL

        assertNotNull(OpenClawNodeProtocol.isCommandAllowed("calendar.events", levels, localMode = true))
        assertNull(OpenClawNodeProtocol.isCommandAllowed("calendar.events", levels, localMode = false))
        assertEquals(
            OpenClawNodeProtocol.ERR_AI_EXPOSURE_DISABLED,
            OpenClawNodeProtocol.isCommandAllowed("contacts.search", levels, localMode = false)?.errorCode
        )
        assertEquals(
            OpenClawNodeProtocol.ERR_CAPABILITY_DISABLED,
            OpenClawNodeProtocol.isCommandAllowed("sms.search", levels, localMode = false)?.errorCode
        )
        assertEquals(
            OpenClawNodeProtocol.ERR_UNKNOWN_COMMAND,
            OpenClawNodeProtocol.isCommandAllowed("system.run", levels, localMode = false)?.errorCode
        )
        assertEquals(
            OpenClawNodeProtocol.ERR_PERMISSION_REQUIRED,
            OpenClawNodeProtocol.isCommandAllowed("calendar.events", levels, localMode = false) { false }?.errorCode
        )

        val aiCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(levels, localMode = false, isAiInvocation = true)
        assertEquals(listOf(AiCapability.CALENDAR, AiCapability.PERSONAL), aiCaps)
        val localCaps = com.clickey.launcher.data.exposedCapabilitiesForExtension(levels, localMode = false, isAiInvocation = false)
        assertTrue(localCaps.contains(AiCapability.CONTACTS))
        assertFalse(localCaps.contains(AiCapability.SMS))
        assertTrue(com.clickey.launcher.data.exposedCapabilitiesForExtension(levels, localMode = true, isAiInvocation = true).isEmpty())

        val frame = JsonObject(
            mapOf(
                "type" to kotlinx.serialization.json.JsonPrimitive("event"),
                "event" to kotlinx.serialization.json.JsonPrimitive("node.invoke"),
                "payload" to JsonObject(
                    mapOf(
                        "id" to kotlinx.serialization.json.JsonPrimitive("req-1"),
                        "command" to kotlinx.serialization.json.JsonPrimitive("calendar.events"),
                        "params" to JsonObject(mapOf("limit" to kotlinx.serialization.json.JsonPrimitive(5)))
                    )
                )
            )
        )
        val invoke = OpenClawNodeProtocol.parseInvoke(frame)
        assertEquals("req-1", invoke?.id)
        assertEquals("calendar.events", invoke?.command)
    }

    @Test
    fun `command badge collapses long output and surfaces exit status`() {
        assertNull(com.clickey.launcher.cli.cliCommandBadge(null, 4))
        val longPlain = com.clickey.launcher.cli.cliCommandBadge(null, 20)!!
        assertTrue(longPlain.collapsible)
        assertFalse(longPlain.defaultExpanded)
        assertNull(com.clickey.launcher.cli.cliCommandBadge(null, 20, allowCollapse = false))

        val okShort = com.clickey.launcher.cli.cliCommandBadge(
            com.clickey.launcher.cli.CliCommandResult(exitCode = 0, durationMs = 850), 2
        )!!
        assertEquals("✓", okShort.icon)
        assertEquals("850ms", okShort.label)
        assertFalse(okShort.isError)
        assertTrue(okShort.defaultExpanded)

        val okAi = com.clickey.launcher.cli.cliCommandBadge(
            com.clickey.launcher.cli.CliCommandResult(exitCode = 0, durationMs = 2800), 1,
            isAiReply = true, contextTokens = 1820
        )!!
        assertEquals("2.8s · 上下文 1.8k", okAi.label)

        val failLong = com.clickey.launcher.cli.cliCommandBadge(
            com.clickey.launcher.cli.CliCommandResult(exitCode = 127, durationMs = 1250), 45
        )!!
        assertEquals("✗", failLong.icon)
        assertEquals("退出码 127 · 1.3s", failLong.label)
        assertTrue(failLong.isError)
        assertTrue(failLong.collapsible)
        assertFalse(failLong.defaultExpanded)

        val timeout = com.clickey.launcher.cli.cliCommandBadge(
            com.clickey.launcher.cli.CliCommandResult(timedOut = true, durationMs = 45000), 0
        )!!
        assertTrue(timeout.isError)
        assertFalse(timeout.collapsible)

        val cancelled = com.clickey.launcher.cli.cliCommandBadge(
            com.clickey.launcher.cli.CliCommandResult(cancelled = true, durationMs = 300), 3
        )!!
        assertEquals("⊘", cancelled.icon)
        assertFalse(cancelled.isError)
    }

    @Test
    fun `output parser extracts ai replies custom paths and error messages`() {
        val parser = com.clickey.launcher.cli.CliOutputParser
        val auto = com.clickey.launcher.cli.CliExtOutputSpec(mode = "auto")

        val anthropic = """{"id":"msg_1","role":"assistant","content":[{"type":"text","text":"你好，我是 MiniMax"}]}"""
        assertEquals("你好，我是 MiniMax", parser.formatSuccess(anthropic, auto))

        val openAi = """{"choices":[{"message":{"role":"assistant","content":"Hello from GPT"}}]}"""
        assertEquals("Hello from GPT", parser.formatSuccess(openAi, auto))

        val noisy = "npm warn deprecated foo\n{\"data\":{\"reply\":\"路径 {a} 测试\"}}\nDone!"
        val custom = com.clickey.launcher.cli.CliExtOutputSpec(mode = "json", textPath = "data.reply")
        assertEquals("路径 {a} 测试", parser.formatSuccess(noisy, custom))

        val errJson = """{"error":{"code":3,"message":"No credentials found.","hint":"run login"}}"""
        assertEquals("No credentials found.", parser.extractError("退出码 3: $errJson"))

        val mmxErr = """{"base_resp":{"status_code":1004,"status_msg":"invalid api key"}}"""
        assertEquals("invalid api key", parser.extractError(mmxErr))

        val rawSpec = com.clickey.launcher.cli.CliExtOutputSpec(mode = "raw")
        assertEquals(anthropic, parser.formatSuccess(anthropic, rawSpec))

        val regexSpec = com.clickey.launcher.cli.CliExtOutputSpec(mode = "regex", regex = "Answer:\\s*(.+)")
        assertEquals("42", parser.formatSuccess("Thinking...\nAnswer: 42\n", regexSpec))
    }

    @Test
    fun `output parser separates thinking blocks and extracts token usage`() {
        val parser = com.clickey.launcher.cli.CliOutputParser
        val auto = com.clickey.launcher.cli.CliExtOutputSpec(mode = "auto")

        val claudeThinking = """{"content":[{"type":"thinking","thinking":"17*24 = 17*(20+4) = 340+68"},{"type":"text","text":"408"}],"usage":{"input_tokens":1820,"output_tokens":45}}"""
        val r1 = parser.parseReply(claudeThinking, auto)
        assertEquals("408", r1.text)
        assertEquals("17*24 = 17*(20+4) = 340+68", r1.thinking)
        assertEquals(1820L, r1.usage?.inputTokens)
        assertEquals(1865L, r1.usage?.effectiveTotal)

        val deepSeek = """{"choices":[{"message":{"reasoning_content":"step by step","content":"答案"}}],"usage":{"prompt_tokens":900,"completion_tokens":100}}"""
        val r2 = parser.parseReply(deepSeek, auto)
        assertEquals("答案", r2.text)
        assertEquals("step by step", r2.thinking)
        assertEquals(1000L, r2.usage?.totalTokens)

        val inlineThink = """{"content":[{"type":"text","text":"<think>hidden</think>Visible answer"}]}"""
        val r3 = parser.parseReply(inlineThink, auto)
        assertEquals("Visible answer", r3.text)
        assertEquals("hidden", r3.thinking)
    }

    @Test
    fun `live thinking extraction handles partial json think tags and sse deltas`() {
        val parser = com.clickey.launcher.cli.CliOutputParser

        val partialJson = listOf("{", "  \"content\": [", "    {", "      \"thinking\": \"先计算 17 乘以 20，再加上\\n68")
        assertEquals("先计算 17 乘以 20，再加上\n68", parser.extractLiveThinking(partialJson))

        val tags = listOf("<think>", "正在逐步推理", "还没有闭合")
        assertEquals("正在逐步推理\n还没有闭合", parser.extractLiveThinking(tags))

        val sse = listOf(
            """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"Hello "}}""",
            """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"world"}}"""
        )
        assertEquals("Hello world", parser.extractLiveThinking(sse))

        assertNull(parser.extractLiveThinking(listOf("{\n  \"id\": \"msg_1\"")))
    }

    @Test
    fun `ai session memory builds multi turn prompt and compacts history`() {
        val session = com.clickey.launcher.cli.AiSessionMemory(maxTurns = 2, maxChars = 100, keepRecentTurns = 1)
        session.append("我叫小明", "你好小明", com.clickey.launcher.cli.CliTokenUsage(120, 10, 130))
        val prompt = session.buildPrompt("我叫什么名字？")
        assertTrue(prompt.contains("User: 我叫小明"))
        assertTrue(prompt.endsWith("User: 我叫什么名字？"))
        assertEquals(120L, session.contextTokens())
        assertFalse(session.needsCompaction())

        session.append("第二问", "第二答", null)
        session.append("第三问", "第三答", null)
        assertTrue(session.needsCompaction())
        val src = session.compactionSource()
        assertTrue(src.contains("我叫小明"))
        assertFalse(src.contains("第三问"))

        session.applySummary("用户名叫小明", includeAll = false)
        assertFalse(session.needsCompaction())
        val compacted = session.formatContext()
        assertTrue(compacted.contains("此前对话摘要"))
        assertTrue(compacted.contains("用户名叫小明"))
        assertFalse(compacted.contains("我叫小明"))
        assertTrue(compacted.contains("第三问"))

        session.clear()
        assertEquals(0, session.turnCount())
        assertFalse(session.hasSummary())
        assertEquals("新问题", session.buildPrompt("新问题"))
    }

    @Test
    fun `plain text without prefix or digits is candidate for ai fallback`() {
        val parser = com.clickey.launcher.cli.CliParser
        assertTrue(parser.isPlainAiCandidate("hello world"))
        assertTrue(parser.isPlainAiCandidate("帮我想一个名字"))
        assertFalse(parser.isPlainAiCandidate(""))
        assertFalse(parser.isPlainAiCandidate("/ai hello"))
        assertFalse(parser.isPlainAiCandidate("@ 10086 hi"))
        assertFalse(parser.isPlainAiCandidate("# 13800138000"))
        assertFalse(parser.isPlainAiCandidate("10086"))
    }
}
