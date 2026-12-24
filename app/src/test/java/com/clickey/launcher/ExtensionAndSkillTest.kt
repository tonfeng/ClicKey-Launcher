package com.clickey.launcher

import com.clickey.launcher.cli.ExtensionSandbox
import com.clickey.launcher.cli.SkillManager
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.defaultCapabilityLevels
import com.clickey.launcher.tool.DeviceTool
import com.clickey.launcher.tool.DeviceToolContext
import com.clickey.launcher.tool.DeviceToolRegistry
import com.clickey.launcher.tool.DeviceToolResult
import com.clickey.launcher.tool.DeviceToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExtensionAndSkillTest {
    @Test
    fun `skill markdown frontmatter parses and round trips`() {
        val raw = """
            ---
            name: Weekly Report
            description: "汇总本周工作并生成周报"
            ---
            # 周报生成
            1. 收集日程
            2. 输出 Markdown
        """.trimIndent()
        val parsed = SkillManager.parseSkillMarkdown(raw)
        assertEquals("weekly-report", parsed.name)
        assertEquals("汇总本周工作并生成周报", parsed.description)
        assertTrue(parsed.body.startsWith("# 周报生成"))

        val formatted = SkillManager.formatSkillMarkdown(parsed.name, parsed.description, parsed.body)
        val again = SkillManager.parseSkillMarkdown(formatted)
        assertEquals(parsed.name, again.name)
        assertEquals(parsed.description, again.description)
        assertEquals(parsed.body, again.body)

        val fallback = SkillManager.parseSkillMarkdown("# 代码审查\n检查空指针", "my-check")
        assertEquals("my-check", fallback.name)
        assertEquals("代码审查", fallback.description)
    }

    @Test
    fun `sandbox blocks traversal absolute paths and secret files`() {
        val base = File("/tmp/ext_pkg")
        assertEquals(File(base.canonicalFile, "bin/cli.js").path, ExtensionSandbox.resolveInside(base, "bin/cli.js").path)
        assertThrows(IllegalArgumentException::class.java) {
            ExtensionSandbox.resolveInside(base, "../../settings.db")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExtensionSandbox.resolveInside(base, "/etc/hosts")
        }
        assertTrue(ExtensionSandbox.isSecretPath(File("/tmp/ext_pkg/.env")))
        assertTrue(ExtensionSandbox.isSecretPath(File("/tmp/ext_pkg/.mmx/config.json")))
        assertTrue(ExtensionSandbox.isSecretPath(File("/tmp/ext_pkg/auth/token.json")))
        assertFalse(ExtensionSandbox.isSecretPath(File("/tmp/ext_pkg/clickey-ext.json")))
    }

    @Test
    fun `sandbox redacts inline credentials before returning file text`() {
        val raw = """{ "apiKey": "sk-secret-123456", "model": "MiniMax-M3" }"""
        val redacted = ExtensionSandbox.redactSecrets(raw)
        assertFalse(redacted.contains("sk-secret-123456"))
        assertTrue(redacted.contains("***REDACTED***"))
        assertTrue(redacted.contains("MiniMax-M3"))
    }

    @Test
    fun `plugins capability gates ext tools behind AI level`() = runBlocking {
        val tool = DeviceTool(
            DeviceToolSpec("ext.list", "列出扩展", "列出扩展", AiCapability.PLUGINS)
        ) { _, _ -> DeviceToolResult.success("ok") }
        val reg = DeviceToolRegistry(listOf(tool))
        val localCtx = DeviceToolContext(LauncherSettings(localMode = false), com.clickey.launcher.tool.DeviceToolChannel.CLI)
        assertEquals("AI_EXPOSURE_DISABLED", reg.call("ext.list", JsonObject(emptyMap()), localCtx).errorCode)

        val aiLevels = defaultCapabilityLevels().toMutableMap().apply { put(AiCapability.PLUGINS, AiPermissionLevel.AI) }
        val aiCtx = DeviceToolContext(LauncherSettings(localMode = false, capabilityLevels = aiLevels), com.clickey.launcher.tool.DeviceToolChannel.CLI)
        assertTrue(reg.call("ext.list", JsonObject(emptyMap()), aiCtx).ok)
    }
}
