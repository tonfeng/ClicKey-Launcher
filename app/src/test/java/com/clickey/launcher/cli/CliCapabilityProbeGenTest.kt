package com.clickey.launcher.cli

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生成型能力推导测试。
 *
 * 用例数据取自 mmx-cli@1.0.31 真实 `config export-schema` 输出。
 */
class CliCapabilityProbeGenTest {

    private val schemaText: String? = readResource("mmx/schema.json")
    private val helpText: String? = readResource("mmx/help.txt")

    private fun readResource(path: String): String? {
        val stream = javaClass.classLoader?.getResourceAsStream(path) ?: return null
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun `real schema exposes image video and speech generation commands`() {
        val raw = schemaText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        assertTrue(caps.any { it.id == "image_generate" && it.kind == "image" })
        assertTrue(caps.any { it.id == "video_generate" && it.kind == "video" })
        assertTrue(caps.any { it.id == "speech_synthesize" && it.kind == "speech" })
    }

    @Test
    fun `image entry uses prompt flag and out dir`() {
        val raw = schemaText ?: return
        val help = helpText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        val flags = CliCapabilityProbe.parseGlobalFlags(help)
        val entry = CliCapabilityProbe.deriveImageEntry(caps, flags)
        assertEquals(
            "image generate --prompt \"{prompt}\" --out-dir \"{outDir}\" --output json --non-interactive --no-color",
            entry
        )
    }

    @Test
    fun `video entry uses prompt flag and download path`() {
        val raw = schemaText ?: return
        val help = helpText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        val flags = CliCapabilityProbe.parseGlobalFlags(help)
        val entry = CliCapabilityProbe.deriveVideoEntry(caps, flags)
        assertEquals(
            "video generate --prompt \"{prompt}\" --download \"{outFile}\" --output json --non-interactive --no-color",
            entry
        )
    }

    @Test
    fun `speech entry uses text flag and out path`() {
        val raw = schemaText ?: return
        val help = helpText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        val flags = CliCapabilityProbe.parseGlobalFlags(help)
        val entry = CliCapabilityProbe.deriveSpeechEntry(caps, flags)
        assertEquals(
            "speech synthesize --text \"{prompt}\" --out \"{outFile}\" --output json --non-interactive --no-color",
            entry
        )
    }

    @Test
    fun `search entry uses q flag from real schema`() {
        val raw = schemaText ?: return
        val help = helpText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        val flags = CliCapabilityProbe.parseGlobalFlags(help)
        val entry = CliCapabilityProbe.deriveSearchEntry(caps, flags)
        assertEquals(
            "search query --q \"{prompt}\" --output json --non-interactive --no-color",
            entry
        )
    }

    @Test
    fun `search derivation returns empty when capability absent`() {
        assertEquals("", CliCapabilityProbe.deriveSearchEntry(emptyList(), emptyList()))
    }

    @Test
    fun `real schema exposes search capability`() {
        val raw = schemaText ?: return
        val caps = CliCapabilityProbe.parseToolSchema(raw)
        assertTrue(caps.any { it.kind == "search" })
    }
}
