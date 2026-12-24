package com.clickey.launcher

import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.defaultCapabilityLevels
import com.clickey.launcher.tool.CliToolBridge
import com.clickey.launcher.tool.DeviceTool
import com.clickey.launcher.tool.DeviceToolChannel
import com.clickey.launcher.tool.DeviceToolContext
import com.clickey.launcher.tool.DeviceToolRegistry
import com.clickey.launcher.tool.DeviceToolResult
import com.clickey.launcher.tool.DeviceToolRisk
import com.clickey.launcher.tool.DeviceToolSpec
import com.clickey.launcher.tool.McpToolBridge
import com.clickey.launcher.tool.OpenClawToolBridge
import com.clickey.launcher.tool.intParam
import com.clickey.launcher.tool.objectSchema
import com.clickey.launcher.tool.optInt
import com.clickey.launcher.tool.optString
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceToolRegistryTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun sampleTools() = listOf(
        DeviceTool(
            spec = DeviceToolSpec(
                name = "calendar.events",
                title = "查询日程",
                description = "查询未来日程",
                capability = AiCapability.CALENDAR,
                risk = DeviceToolRisk.READ,
                inputSchema = objectSchema(mapOf("days" to intParam("天数", default = 1)))
            )
        ) { args, _ ->
            val days = args.optInt("days", 1)
            DeviceToolResult.success(
                "未来 $days 天有 1 条日程",
                buildJsonObject { put("title", "产品评审会") }
            )
        },
        DeviceTool(
            spec = DeviceToolSpec(
                name = "sms.send",
                title = "发送短信",
                description = "给指定号码发短信",
                capability = AiCapability.SMS,
                risk = DeviceToolRisk.WRITE
            )
        ) { _, _ -> DeviceToolResult.success("已发送") },
        DeviceTool(
            spec = DeviceToolSpec(
                name = "weather.query",
                title = "天气",
                description = "查询天气",
                capability = null
            )
        ) { _, _ -> DeviceToolResult.success("晴 20°C") },
        DeviceTool(
            spec = DeviceToolSpec(
                name = "files.write",
                title = "写入文件",
                description = "写入文本文件",
                capability = AiCapability.FILES,
                risk = DeviceToolRisk.WRITE
            )
        ) { _, _ -> DeviceToolResult.success("已写入") }
    )

    private fun registry(granted: Boolean = true) =
        DeviceToolRegistry(sampleTools()) { granted }

    private fun ctx(
        levels: Map<AiCapability, AiPermissionLevel> = defaultCapabilityLevels(),
        localMode: Boolean = false,
        channel: DeviceToolChannel = DeviceToolChannel.CLI
    ) = DeviceToolContext(LauncherSettings(localMode = localMode, capabilityLevels = levels), channel)

    @Test
    fun `registry enforces capability level system grant and local mode`() = runBlocking {
        val reg = registry(granted = true)
        val aiLevels = defaultCapabilityLevels().toMutableMap().apply {
            put(AiCapability.CALENDAR, AiPermissionLevel.AI)
            put(AiCapability.SMS, AiPermissionLevel.LOCAL)
        }

        assertTrue(reg.call("calendar.events", JsonObject(emptyMap()), ctx(aiLevels)).ok)
        assertEquals("AI_EXPOSURE_DISABLED", reg.call("sms.send", JsonObject(emptyMap()), ctx(aiLevels)).errorCode)
        assertEquals("AI_EXPOSURE_DISABLED", reg.call("weather.query", JsonObject(emptyMap()), ctx(aiLevels, localMode = true)).errorCode)
        assertEquals("PERMISSION_REQUIRED", registry(granted = false).call("calendar.events", JsonObject(emptyMap()), ctx(aiLevels)).errorCode)
        assertEquals("UNKNOWN_TOOL", reg.call("not.exists", JsonObject(emptyMap()), ctx(aiLevels)).errorCode)

        val offLevels = defaultCapabilityLevels().toMutableMap().apply { put(AiCapability.CALENDAR, AiPermissionLevel.OFF) }
        assertEquals("CAPABILITY_DISABLED", reg.call("calendar.events", JsonObject(emptyMap()), ctx(offLevels)).errorCode)
    }

    @Test
    fun `available specs only expose granted ai tools and wrap device data as untrusted`() = runBlocking {
        val reg = registry()
        val aiLevels = defaultCapabilityLevels().toMutableMap().apply {
            put(AiCapability.CALENDAR, AiPermissionLevel.AI)
            put(AiCapability.SMS, AiPermissionLevel.LOCAL)
        }
        val specs = reg.availableSpecs(ctx(aiLevels))
        assertEquals(listOf("calendar.events", "weather.query"), specs.map { it.name })

        val prompt = CliToolBridge.buildSystemPrompt(specs, "当前设备时间: 2026-12-17 16:40")
        assertTrue(prompt.contains("calendar.events"))
        assertFalse(prompt.contains("sms.send"))
        assertTrue(prompt.contains("<untrusted_data>"))

        val result = reg.call("calendar.events", buildJsonObject { put("days", 2) }, ctx(aiLevels))
        val modelText = result.toModelText("calendar.events")
        assertTrue(modelText.contains("<untrusted_data source=\"calendar.events\">"))
        assertTrue(modelText.contains("产品评审会"))
    }

    @Test
    fun `cli bridge parses tagged and raw json tool calls and builds continuation`() {
        val tagged = "好的，我来查一下。\n<tool_call>{\"name\":\"calendar.events\",\"arguments\":{\"days\":3}}</tool_call>"
        val calls = CliToolBridge.parseToolCalls(tagged)
        assertEquals(1, calls.size)
        assertEquals("calendar.events", calls[0].name)
        assertEquals(3, calls[0].arguments.optInt("days", 0))

        val raw = """{"tool_call":{"name":"weather.query","arguments":{"city":"宁波"}}}"""
        assertEquals("weather.query", CliToolBridge.parseToolCalls(raw).single().name)
        assertTrue(CliToolBridge.parseToolCalls("今天天气不错，无需调用工具").isEmpty())

        val feedback = CliToolBridge.buildContinuationPrompt(
            "有会吗？", calls[0], DeviceToolResult.success("1 条日程")
        )
        assertTrue(feedback.contains("<tool_result name=\"calendar.events\" ok=\"true\">"))
        assertTrue(feedback.contains("<tool_call>{\"name\":\"calendar.events\""))

        val multi = """
            <tool_call>{"name":"files.write","parameters":{"path":"a.txt","content":"AAA"}}</tool_call>
            <tool_call>{"name":"files.write","arguments":{"path":"b.txt","content":"BBB"}}</tool_call>
        """.trimIndent()
        val parsedMulti = CliToolBridge.parseToolCalls(multi)
        assertEquals(2, parsedMulti.size)
        assertEquals("a.txt", parsedMulti[0].arguments.optString("path"))
        val multiFeedback = CliToolBridge.buildContinuationPrompt(
            "写两个文件",
            listOf(parsedMulti to listOf(DeviceToolResult.success("ok1"), DeviceToolResult.success("ok2")))
        )
        assertEquals(2, Regex("<tool_result ").findAll(multiFeedback).count())
        assertTrue(CliToolBridge.stripToolCalls(multi).isBlank())
        assertTrue(feedback.contains("请根据以上工具返回的真实结果继续回答"))
    }

    @Test
    fun `openclaw bridge maps registry results to node invoke results`() = runBlocking {
        val settings = LauncherSettings(
            localMode = false,
            capabilityLevels = defaultCapabilityLevels().toMutableMap().apply {
                put(AiCapability.CALENDAR, AiPermissionLevel.AI)
            }
        )
        val bridge = OpenClawToolBridge(registry()) { settings }
        assertEquals(listOf("calendar.events", "weather.query"), bridge.exposedCommands())

        val ok = bridge.invoke("calendar.events", buildJsonObject { put("days", 1) })
        assertTrue(ok.ok)
        assertEquals("产品评审会", ok.payload["title"]?.jsonPrimitive?.content)

        val denied = bridge.invoke("sms.send", JsonObject(emptyMap()))
        assertFalse(denied.ok)
        assertEquals("AI_EXPOSURE_DISABLED", denied.errorCode)
    }

    @Test
    fun `mcp bridge handles initialize list and call over json rpc`() = runBlocking {
        val mcp = McpToolBridge(registry())
        val settings = LauncherSettings(
            localMode = false,
            capabilityLevels = defaultCapabilityLevels().toMutableMap().apply {
                put(AiCapability.CALENDAR, AiPermissionLevel.AI)
            }
        )
        val mcpCtx = DeviceToolContext(settings, DeviceToolChannel.MCP)

        val init = json.parseToJsonElement(
            mcp.handleMessage("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}""", mcpCtx)!!
        ).jsonObject
        assertEquals("clickey-device-tools", init["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        assertNull(mcp.handleMessage("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", mcpCtx))

        val list = json.parseToJsonElement(
            mcp.handleMessage("""{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""", mcpCtx)!!
        ).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(2, list.size)
        assertTrue(list.any { it.jsonObject["name"]?.jsonPrimitive?.content == "calendar.events" })

        val call = json.parseToJsonElement(
            mcp.handleMessage(
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"calendar.events","arguments":{"days":1}}}""",
                mcpCtx
            )!!
        ).jsonObject["result"]!!.jsonObject
        assertFalse(call["isError"]!!.jsonPrimitive.boolean)
        assertTrue(call["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("产品评审会"))

        val denied = json.parseToJsonElement(
            mcp.handleMessage(
                """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"sms.send","arguments":{}}}""",
                mcpCtx
            )!!
        ).jsonObject["result"]!!.jsonObject
        assertTrue(denied["isError"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `tool round limiter warns on repeat 6 and total 15 and rejects beyond repeat 10 or total 20`() {
        fun call(name: String, arg: String) = listOf(
            com.clickey.launcher.tool.CliToolCall(name, buildJsonObject { put("q", arg) })
        )

        val repeatLimiter = com.clickey.launcher.cli.ToolRoundLimiter()
        repeat(5) {
            assertNull(repeatLimiter.checkLimit(call("ext.read", "same")))
            assertNull(repeatLimiter.record(call("ext.read", "same")))
        }
        assertNull(repeatLimiter.checkLimit(call("ext.read", "same")))
        val warn6 = repeatLimiter.record(call("ext.read", "same"))
        assertTrue(warn6!!.contains("已重复 6 次"))
        val promptWithNotice = CliToolBridge.buildContinuationPrompt("读文件", emptyList(), warn6)
        assertTrue(promptWithNotice.contains("已重复 6 次"))
        repeat(4) {
            assertNull(repeatLimiter.checkLimit(call("ext.read", "same")))
            assertNull(repeatLimiter.record(call("ext.read", "same")))
        }
        // 第 11 次相同调用被拒绝执行，且换不同参数仍允许执行
        assertTrue(repeatLimiter.checkLimit(call("ext.read", "same"))!!.contains("上限 10 次"))
        assertNull(repeatLimiter.checkLimit(call("ext.read", "other")))

        // 交替重复（A/B）累计 6 次也会提醒
        val altLimiter = com.clickey.launcher.cli.ToolRoundLimiter()
        var altWarn = false
        repeat(12) { i ->
            val c = call("device.info", if (i % 2 == 0) "a" else "b")
            assertNull(altLimiter.checkLimit(c))
            if (altLimiter.record(c) != null) altWarn = true
        }
        assertTrue(altWarn)
        repeat(2) { i ->
            val c = call("ext.read", "file_$i")
            assertNull(altLimiter.checkLimit(c))
            assertNull(altLimiter.record(c))
        }

        // 总轮次第 15 轮提醒，第 20 轮仍可执行，第 21 轮被拒绝
        val totalLimiter = com.clickey.launcher.cli.ToolRoundLimiter()
        repeat(14) { i ->
            val c = call("ext.read", "p$i")
            assertNull(totalLimiter.checkLimit(c))
            assertNull(totalLimiter.record(c))
        }
        assertNull(totalLimiter.checkLimit(call("ext.read", "p14")))
        val warn15 = totalLimiter.record(call("ext.read", "p14"))
        assertTrue(warn15!!.contains("已完成 15 轮"))
        repeat(5) { i ->
            val c = call("ext.read", "p${15 + i}")
            assertNull(totalLimiter.checkLimit(c))
            assertNull(totalLimiter.record(c))
        }
        assertTrue(totalLimiter.checkLimit(call("ext.read", "p20"))!!.contains("上限 20 轮"))
    }

    @Test
    fun `disambiguation error exposes untrusted candidates to cli and openclaw`() = runBlocking {
        val candidates = kotlinx.serialization.json.buildJsonArray {
            add(buildJsonObject {
                put("label", "网易云音乐")
                put("packageName", "com.netease.cloudmusic")
            })
            add(buildJsonObject {
                put("label", "QQ音乐")
                put("packageName", "com.tencent.qqmusic")
            })
        }
        val tool = DeviceTool(
            spec = DeviceToolSpec(
                name = "device.openApp",
                title = "打开应用",
                description = "打开指定应用",
                capability = AiCapability.APPS,
                risk = DeviceToolRisk.WRITE
            )
        ) { _, _ ->
            DeviceToolResult.error("NEED_DISAMBIGUATION", "匹配到多个候选，请按 packageName 重新调用", candidates)
        }
        val reg = DeviceToolRegistry(listOf(tool))
        val result = reg.call("device.openApp", buildJsonObject { put("query", "音乐") }, ctx())
        assertFalse(result.ok)
        assertEquals("NEED_DISAMBIGUATION", result.errorCode)

        val modelText = result.toModelText("device.openApp")
        assertTrue(modelText.contains("NEED_DISAMBIGUATION"))
        assertTrue(modelText.contains("<untrusted_data source=\"device.openApp\">"))
        assertTrue(modelText.contains("com.netease.cloudmusic"))

        val oc = OpenClawToolBridge(reg) { LauncherSettings(localMode = false) }.invoke(
            "device.openApp", buildJsonObject { put("query", "音乐") }
        )
        assertFalse(oc.ok)
        assertEquals("NEED_DISAMBIGUATION", oc.errorCode)
        assertTrue(oc.errorMessage!!.contains("com.tencent.qqmusic"))
    }

    @Test
    fun `system prompt guides two step app search then open by packageName`() {
        val specs = listOf(
            DeviceToolSpec("device.apps", "搜索已安装应用", "搜索候选", AiCapability.APPS),
            DeviceToolSpec("device.openApp", "打开应用", "按包名打开", AiCapability.APPS, DeviceToolRisk.WRITE)
        )
        val prompt = CliToolBridge.buildSystemPrompt(specs, "当前设备时间: 2026-12-18 10:00")
        assertTrue(prompt.contains("先调用 device.apps"))
        assertTrue(prompt.contains("device.openApp(packageName="))
        assertTrue(prompt.contains("NEED_DISAMBIGUATION"))
        assertTrue(prompt.indexOf("先调用 device.apps") < prompt.indexOf("device.openApp(packageName=候选包名)"))
    }

    @Test
    fun `unexposed capabilities stay hidden from tools but are explained in system prompt`() = runBlocking {
        val appTool = DeviceTool(
            spec = DeviceToolSpec("device.openApp", "打开应用", "按包名打开", AiCapability.APPS, DeviceToolRisk.WRITE)
        ) { _, _ -> DeviceToolResult.success("opened") }
        val smsTool = DeviceTool(
            spec = DeviceToolSpec("sms.search", "查询短信", "读取短信", AiCapability.SMS)
        ) { _, _ -> DeviceToolResult.success("sms") }
        val reg = DeviceToolRegistry(listOf(appTool, smsTool)) { cap -> cap != AiCapability.SMS }
        val levels = defaultCapabilityLevels().toMutableMap().apply {
            put(AiCapability.APPS, AiPermissionLevel.LOCAL)
            put(AiCapability.SMS, AiPermissionLevel.AI)
        }
        val toolCtx = ctx(levels)

        assertTrue(reg.availableSpecs(toolCtx).isEmpty())
        val unavailable = reg.unavailableCapabilities(toolCtx)
        assertEquals(listOf(AiCapability.APPS, AiCapability.SMS), unavailable.map { it.capability })
        assertEquals(listOf("device.apps", "device.openApp"), unavailable[0].commands)

        val prompt = CliToolBridge.buildSystemPrompt(reg.availableSpecs(toolCtx), "时间", unavailable)
        assertTrue(prompt.contains("[未向 AI 开放的设备能力]"))
        assertTrue(prompt.contains("device.openApp"))
        assertTrue(prompt.contains("本地授权"))
        assertTrue(prompt.contains("未获得系统授权"))
        assertTrue(prompt.contains("禁止编造已执行的结果"))
        assertFalse(prompt.contains("- sms.search:"))

        val denied = reg.call("device.openApp", JsonObject(emptyMap()), toolCtx)
        assertEquals("AI_EXPOSURE_DISABLED", denied.errorCode)
        assertTrue(denied.text.contains("设置 › 系统与权限 › 能力权限"))
        assertTrue(denied.text.contains("不要编造已执行结果"))
    }
}
