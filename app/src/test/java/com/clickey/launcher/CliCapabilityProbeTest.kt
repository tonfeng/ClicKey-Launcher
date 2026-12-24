package com.clickey.launcher.cli

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 能力探测解析器测试。
 *
 * 用例数据取自 mmx-cli@1.0.31 的真实输出：
 * - `config export-schema` → Anthropic tool schema 数组
 * - 顶层 `--help` → Resources + Global Flags
 * - 资源级 `--help` → Commands
 * - 子命令 `--help` → Usage
 */
class CliCapabilityProbeTest {

    private val schemaJson = """
        [
          {
            "name": "mmx_text_chat",
            "description": "Send a chat completion (MiniMax Messages API)",
            "input_schema": {
              "type": "object",
              "properties": {
                "model": { "type": "string", "description": "Model name" },
                "message": { "type": "array", "description": "Message text" },
                "messagesFile": { "type": "string", "description": "Read messages from file" },
                "maxTokens": { "type": "number", "description": "Max tokens" },
                "topP": { "type": "number", "description": "Nucleus sampling" }
              },
              "required": ["message"]
            }
          },
          {
            "name": "mmx_vision_describe",
            "description": "Describe an image with a vision model",
            "input_schema": {
              "type": "object",
              "properties": {
                "image": { "type": "string", "description": "Local image path or URL" },
                "fileId": { "type": "string", "description": "Pre-uploaded file ID" },
                "prompt": { "type": "string", "description": "Question about the image" }
              }
            }
          },
          {
            "name": "mmx_speech_transcribe",
            "description": "Transcribe an audio file",
            "input_schema": {
              "type": "object",
              "properties": {
                "file": { "type": "string", "description": "Audio file path" },
                "language": { "type": "string", "description": "Language hint" }
              },
              "required": ["file"]
            }
          }
        ]
    """.trimIndent()

    private val topHelp = """
        ███╗   ███╗███╗   ███╗██╗  ██╗

        Usage: mmx <resource> <command> [flags]

        Resources:
          auth       Authentication (login, status, refresh, logout)
          text       Text generation (chat)
          speech     Speech synthesis and transcription (synthesize, voices, transcribe)
          image      Image generation and editing (generate)
          video      Video generation (generate, task get, download)
          search     Web search (query)
          vision     Image understanding (describe)
          quota      Usage quotas (show)
          config     CLI configuration (show, set, export-schema)
          agent      External coding agent integration (setup)
          file       File storage (upload, list, delete)
          update     Update mmx to a newer version

        Global Flags:
          --api-key <key>        API key (overrides all other auth)
          --region <region>      API region: global (default), cn
          --output <format>      Output format: text, json
          --quiet                Suppress non-essential output
          --no-color             Disable ANSI colors and spinners
          --dry-run              Show what would happen without executing
          --non-interactive      Disable interactive prompts (CI/agent mode)
    """.trimIndent()

    private val resourceHelp = """
        Usage: mmx config <command> [flags]

        Commands:
          config show           Display current configuration
          config set            Set a config value
          config export-schema  Export all (or one) CLI command(s) as Anthropic/OpenAI-compatible JSON tool schemas
    """.trimIndent()

    private val visionUsage = """
        Usage: mmx vision describe (--image <path-or-url> | --file-id <id>) [--prompt <text>]

        Options:
          --image <path-or-url>   Local image path or URL (base64 encoded automatically)
          --file-id <id>          Pre-uploaded file ID (skips base64 conversion)
          --prompt <text>         Question about the image (default: "Describe the image.")
    """.trimIndent()

    @Test
    fun `tool schema parses into normalized capabilities`() {
        val caps = CliCapabilityProbe.parseToolSchema(schemaJson)
        assertEquals(3, caps.size)
        val chat = caps.first { it.id == "text_chat" }
        assertEquals("text chat", chat.command)
        assertEquals("chat", chat.kind)
        assertEquals("schema", chat.source)
        assertTrue(chat.description.contains("chat completion"))
    }

    @Test
    fun `schema params map to kebab-case flags`() {
        val caps = CliCapabilityProbe.parseToolSchema(schemaJson)
        val chat = caps.first { it.id == "text_chat" }
        val flags = chat.params.associate { it.name to it.flag }
        assertEquals("--messages-file", flags["messagesFile"])
        assertEquals("--max-tokens", flags["maxTokens"])
        assertEquals("--top-p", flags["topP"])
        assertEquals("--message", flags["message"])
    }

    @Test
    fun `schema required fields are marked`() {
        val caps = CliCapabilityProbe.parseToolSchema(schemaJson)
        val chat = caps.first { it.id == "text_chat" }
        assertTrue(chat.params.first { it.name == "message" }.required)
        assertFalse(chat.params.first { it.name == "model" }.required)
        val transcribe = caps.first { it.id == "speech_transcribe" }
        assertTrue(transcribe.params.first { it.name == "file" }.required)
    }

    @Test
    fun `top level help parses resources with subcommands`() {
        val resources = CliCapabilityProbe.parseResources(topHelp)
        assertTrue(resources.isNotEmpty())
        val config = resources.first { it.name == "config" }
        assertEquals(listOf("show", "set", "export-schema"), config.subcommands)
        val vision = resources.first { it.name == "vision" }
        assertEquals(listOf("describe"), vision.subcommands)
    }

    @Test
    fun `global flags are parsed`() {
        val flags = CliCapabilityProbe.parseGlobalFlags(topHelp)
        val names = flags.map { it.flag }
        assertTrue("--output" in names)
        assertTrue("--non-interactive" in names)
        assertTrue("--no-color" in names)
        assertTrue("--api-key" in names)
        // flag 名不应带值占位符
        assertFalse(names.any { it.contains("<") })
        assertTrue(flags.first { it.flag == "--output" }.description.contains("json"))
    }

    @Test
    fun `resource help parses full command paths`() {
        val commands = CliCapabilityProbe.parseHelpCommands(resourceHelp)
        assertEquals(
            listOf("config show", "config set", "config export-schema"),
            commands
        )
    }

    @Test
    fun `usage line distinguishes required and optional flags`() {
        val cap = CliCapabilityProbe.parseCommandUsage("vision describe", visionUsage)
        val required = cap.params.filter { it.required }.map { it.flag }
        val optional = cap.params.filter { !it.required }.map { it.flag }
        assertTrue("--image" in required)
        assertTrue("--file-id" in required)
        assertTrue("--prompt" in optional)
        assertEquals("vision", cap.kind)
    }

    @Test
    fun `capability id normalizes to stable key`() {
        assertEquals("text_chat", CliCapabilityProbe.capabilityId("text chat"))
        assertEquals("config_export_schema", CliCapabilityProbe.capabilityId("config export-schema"))
    }

    @Test
    fun `merge lets later layer fill blank fields only`() {
        val probed = CliExtCapability(
            id = "text_chat",
            kind = "chat",
            command = "text chat",
            params = listOf(CliExtCapabilityParam(name = "message", flag = "--message", required = true))
        )
        val manual = CliExtCapability(
            id = "text_chat",
            title = "自定义",
            params = listOf(CliExtCapabilityParam(name = "message", flag = "", required = false, description = "手动描述"))
        )
        val merged = CliCapabilityProbe.mergeCapabilities(listOf(probed), listOf(manual))
        assertEquals(1, merged.size)
        assertEquals("自定义", merged.first().title)
        assertEquals("text chat", merged.first().command)
        val param = merged.first().params.first { it.name == "message" }
        assertEquals("--message", param.flag)
        assertEquals("手动描述", param.description)
        assertTrue("required 取并集", param.required)
    }

    @Test
    fun `derive chat entry uses prompt flag and available global flags`() {
        val caps = CliCapabilityProbe.parseToolSchema(schemaJson)
        val flags = CliCapabilityProbe.parseGlobalFlags(topHelp)
        val entry = CliCapabilityProbe.deriveChatEntry(caps, flags)
        assertEquals("text chat --message \"{prompt}\" --output json --non-interactive --no-color", entry)
    }

    @Test
    fun `derive vision entry uses file and prompt flags`() {
        val caps = CliCapabilityProbe.parseToolSchema(schemaJson)
        val flags = CliCapabilityProbe.parseGlobalFlags(topHelp)
        val entry = CliCapabilityProbe.deriveVisionEntry(caps, flags)
        assertEquals(
            "vision describe --image \"{file}\" --prompt \"{prompt}\" --output json --non-interactive --no-color",
            entry
        )
    }

    @Test
    fun `derive transcribe entry uses file flag`() {
        val caps = CliCapabilityProbe.parseToolSchema(schemaJson)
        val flags = CliCapabilityProbe.parseGlobalFlags(topHelp)
        val entry = CliCapabilityProbe.deriveTranscribeEntry(caps, flags)
        assertEquals(
            "speech transcribe --file \"{file}\" --output json --non-interactive --no-color",
            entry
        )
    }

    @Test
    fun `derivation returns empty when capability absent`() {
        assertEquals("", CliCapabilityProbe.deriveChatEntry(emptyList(), emptyList()))
        assertEquals("", CliCapabilityProbe.deriveVisionEntry(emptyList(), emptyList()))
        assertEquals("", CliCapabilityProbe.deriveTranscribeEntry(emptyList(), emptyList()))
    }

    @Test
    fun `schema candidates are derived from resource descriptions`() {
        val resources = CliCapabilityProbe.parseResources(topHelp)
        val candidates = CliCapabilityProbe.planSchemaCandidates(resources)
        assertTrue(candidates.contains(listOf("config", "export-schema")))
    }

    @Test
    fun `camel case converts to kebab case`() {
        assertEquals("messages-file", CliCapabilityProbe.camelToKebab("messagesFile"))
        assertEquals("max-tokens", CliCapabilityProbe.camelToKebab("maxTokens"))
        assertEquals("file-id", CliCapabilityProbe.camelToKebab("fileId"))
        assertEquals("message", CliCapabilityProbe.camelToKebab("message"))
    }
}
