package com.clickey.launcher.cli

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用真实 mmx-cli 输出验证探测链路。
 *
 * 数据文件由本地 `mmx-cli@1.0.31` 采集并固化为测试资源：
 * - `mmx config export-schema` → mmx/schema.json
 * - `mmx --help` → mmx/help.txt（注意输出走 stderr）
 */
class CliCapabilityProbeRealDataTest {

    private val schemaText: String? = readResource("mmx/schema.json")
    private val helpText: String? = readResource("mmx/help.txt")

    private fun readResource(path: String): String? {
        val stream = javaClass.classLoader?.getResourceAsStream(path) ?: return null
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun `real schema parses every command and maps every flag`() {
        val raw = schemaText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        assertEquals(17, caps.size)

        val chat = caps.first { it.id == "text_chat" }
        assertEquals("text chat", chat.command)
        assertEquals("chat", chat.kind)
        assertTrue(chat.params.first { it.name == "message" }.required)

        val vision = caps.first { it.id == "vision_describe" }
        assertEquals("vision describe", vision.command)
        assertEquals("vision", vision.kind)

        val transcribe = caps.first { it.id == "speech_transcribe" }
        assertEquals("speech transcribe", transcribe.command)
        assertEquals("transcribe", transcribe.kind)

        // 93 个参数全部可映射到 kebab-case flag
        val totalParams = caps.sumOf { it.params.size }
        assertEquals(93, totalParams)
        assertTrue(caps.all { cap -> cap.params.all { it.flag.startsWith("--") } })
    }

    @Test
    fun `real help parses resources and global flags`() {
        val raw = helpText ?: return
        val resources = CliCapabilityProbe.parseResources(raw)
        assertTrue(resources.size >= 10)
        assertTrue(resources.any { it.name == "vision" && it.subcommands.contains("describe") })
        assertTrue(resources.any { it.name == "config" && it.subcommands.contains("export-schema") })

        val flags = CliCapabilityProbe.parseGlobalFlags(raw).map { it.flag }
        assertTrue("--output" in flags)
        assertTrue("--non-interactive" in flags)
        assertTrue("--no-color" in flags)
    }

    @Test
    fun `real help leads to the schema export command`() {
        val help = helpText ?: return
        val resources = CliCapabilityProbe.parseResources(help)
        val candidates = CliCapabilityProbe.planSchemaCandidates(resources)
        assertEquals(listOf(listOf("config", "export-schema")), candidates)
    }

    @Test
    fun `real data derives the same entries as the hand written adapter`() {
        val schema = schemaText ?: return
        val help = helpText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(schema)
        val flags = CliCapabilityProbe.parseGlobalFlags(help)

        val chat = CliCapabilityProbe.deriveChatEntry(caps, flags)
        val vision = CliCapabilityProbe.deriveVisionEntry(caps, flags)
        val transcribe = CliCapabilityProbe.deriveTranscribeEntry(caps, flags)

        assertEquals(
            "text chat --message \"{prompt}\" --output json --non-interactive --no-color",
            chat
        )
        assertEquals(
            "vision describe --image \"{file}\" --prompt \"{prompt}\" --output json --non-interactive --no-color",
            vision
        )
        assertEquals(
            "speech transcribe --file \"{file}\" --output json --non-interactive --no-color",
            transcribe
        )
    }
}
