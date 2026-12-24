package com.clickey.launcher.cli

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 单个 CLI 能力的声明。
 *
 * id 由命令路径归一化而来（`text chat` → `text_chat`），
 * 用于跨适配表与探测结果做稳定匹配。
 */
@Serializable
data class CliExtCapability(
    val id: String,
    val kind: String = "",
    val title: String = "",
    val command: String = "",
    val description: String = "",
    val params: List<CliExtCapabilityParam> = emptyList(),
    val source: String = ""
)

@Serializable
data class CliExtCapabilityParam(
    val name: String,
    val flag: String = "",
    val type: String = "",
    val required: Boolean = false,
    val description: String = ""
)

/** CLI 顶层全局 flag，探测得到后用于拼装调用模板。 */
@Serializable
data class CliExtGlobalFlag(
    val flag: String,
    val description: String = ""
)

/** 探测结果，落盘到扩展目录的 capabilities.json。 */
@Serializable
data class CliCapabilityProbeResult(
    val alias: String = "",
    val probedAt: Long = 0L,
    val capabilities: List<CliExtCapability> = emptyList(),
    val globalFlags: List<CliExtGlobalFlag> = emptyList(),
    val notes: List<String> = emptyList()
)

/**
 * 只读能力探测器：解析 CLI 自带的机器可读能力清单或帮助文本，
 * 归一化成 [CliExtCapability] 列表。
 *
 * 本对象只做解析与归一化，不执行任何子命令，可在无凭据环境下使用。
 */
object CliCapabilityProbe {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 顶层帮助里的资源分组。 */
    data class ResourceInfo(
        val name: String,
        val description: String = "",
        val subcommands: List<String> = emptyList()
    )

    /**
     * 解析 Anthropic 风格的 tool schema 数组（mmx 的 `config export-schema` 输出）。
     *
     * 实测 mmx-cli 17 条命令、93 个参数全部可解析。
     */
    fun parseToolSchema(raw: String, resources: List<String> = emptyList()): List<CliExtCapability> {
        val text = raw.trim()
        val start = text.indexOf('[')
        if (start < 0) return emptyList()
        val root = runCatching { json.parseToJsonElement(text.substring(start)) }.getOrNull() ?: return emptyList()
        val arr = root as? JsonArray ?: return emptyList()
        return arr.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNullSafe() ?: return@mapNotNull null
            val description = obj["description"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()
            val schema = obj["input_schema"] as? JsonObject
            val properties = schema?.get("properties") as? JsonObject
            val required = (schema?.get("required") as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive?.contentOrNullSafe() }
                ?.toSet()
                .orEmpty()
            val params = properties?.entries.orEmpty().map { (key, value) ->
                val prop = value as? JsonObject
                CliExtCapabilityParam(
                    name = key,
                    flag = "--" + camelToKebab(key),
                    type = prop?.get("type")?.jsonPrimitive?.contentOrNullSafe().orEmpty(),
                    required = key in required,
                    description = prop?.get("description")?.jsonPrimitive?.contentOrNullSafe().orEmpty()
                )
            }.sortedBy { it.name }
            val command = schemaCommand(name, resources)
            CliExtCapability(
                id = capabilityId(command),
                kind = kindOf(command),
                title = titleOf(command),
                command = command,
                description = description,
                params = params,
                source = "schema"
            )
        }
    }

    /**
     * 解析顶层 `--help` 的 Resources 分组与 Global Flags。
     *
     * 形如 `  config     CLI configuration (show, set, export-schema)`。
     */
    fun parseResources(raw: String): List<ResourceInfo> {
        val out = mutableListOf<ResourceInfo>()
        var inResources = false
        for (line in raw.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> Unit
                trimmed.startsWith("Resources:", ignoreCase = true) -> inResources = true
                trimmed.endsWith(":") -> inResources = false
                inResources -> {
                    val parts = trimmed.split(Regex("\\s{2,}"), limit = 2)
                    val name = parts.getOrNull(0)?.trim().orEmpty()
                    if (name.isEmpty() || !RESOURCE_TOKEN.matches(name)) continue
                    val description = parts.getOrNull(1)?.trim().orEmpty()
                    val subs = if ('(' in description && ')' in description) {
                        description.substringAfter('(').substringBefore(')').split(',')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                    } else {
                        emptyList()
                    }
                    out += ResourceInfo(name, description, subs)
                }
            }
        }
        return out
    }

    /** 解析顶层 `--help` 的 Global Flags 分组。 */
    fun parseGlobalFlags(raw: String): List<CliExtGlobalFlag> {
        val out = mutableListOf<CliExtGlobalFlag>()
        var inFlags = false
        for (line in raw.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> Unit
                trimmed.startsWith("Global Flags:", ignoreCase = true) -> inFlags = true
                trimmed.endsWith(":") -> inFlags = false
                inFlags -> {
                    val parts = trimmed.split(Regex("\\s{2,}"), limit = 2)
                    // 形如 `--output <format>   Output format: text, json`，只取 flag 名
                    val flag = parts.getOrNull(0)?.trim()?.substringBefore(' ')?.trim().orEmpty()
                    if (!flag.startsWith("--")) continue
                    val description = parts.getOrNull(1)?.trim().orEmpty()
                    out += CliExtGlobalFlag(flag, description)
                }
            }
        }
        return out
    }

    /**
     * 解析资源级 `--help` 的 Commands 分组，得到完整命令路径。
     *
     * 形如 `  config export-schema  Export all (or one) CLI command(s) ...`。
     */
    fun parseHelpCommands(raw: String): List<String> {
        val commands = LinkedHashSet<String>()
        var inCommands = false
        for (line in raw.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> Unit
                trimmed.startsWith("Commands:", ignoreCase = true) -> inCommands = true
                trimmed.endsWith(":") -> inCommands = false
                inCommands -> {
                    val name = trimmed.split(Regex("\\s{2,}"), limit = 2)
                        .getOrNull(0)?.trim().orEmpty()
                    if (name.isNotEmpty() && COMMAND_TOKEN.matches(name)) commands += name
                }
            }
        }
        return commands.toList()
    }

    /**
     * 解析子命令 `--help` 的 Usage 行，得到必填参数与全部 flag。
     *
     * Usage 形如 `mmx vision describe (--image <path-or-url> | --file-id <id>) [--prompt <text>]`，
     * 其中不带方括号的即为必填。
     */
    fun parseCommandUsage(command: String, raw: String): CliExtCapability {
        val usage = raw.lines()
            .firstOrNull { it.trimStart().startsWith("Usage:", ignoreCase = true) }
            ?.trim()
            ?.removePrefix("Usage:")
            ?.trim()
            .orEmpty()
        val requiredFlags = LinkedHashSet<String>()
        val optionalFlags = LinkedHashSet<String>()
        for (match in Regex("--[a-z0-9][a-z0-9-]*").findAll(usage)) {
            val flag = match.value
            val before = usage.substring(0, match.range.first)
            val inOptional = before.count { it == '[' } > before.count { it == ']' }
            if (inOptional) optionalFlags += flag else requiredFlags += flag
        }
        val described = Regex("(--[a-z0-9][a-z0-9-]*)\\s+<[^>]+>\\s{2,}(.+)").findAll(raw).associate {
            it.groupValues[1] to it.groupValues[2].trim()
        }
        val params = (requiredFlags + optionalFlags).map { flag ->
            CliExtCapabilityParam(
                name = flag.removePrefix("--"),
                flag = flag,
                required = flag in requiredFlags,
                description = described[flag].orEmpty()
            )
        }
        return CliExtCapability(
            id = capabilityId(command),
            kind = kindOf(command),
            title = titleOf(command),
            command = command,
            params = params,
            source = "usage"
        )
    }

    /**
     * 从资源清单推导「可能导出能力 schema」的候选命令。
     *
     * mmx 的 `config export-schema` 直接出现在顶层 Resources 描述的括号里，
     * 因此无需逐个资源试探即可定位候选。
     */
    fun planSchemaCandidates(resources: List<ResourceInfo>): List<List<String>> {
        val out = LinkedHashSet<List<String>>()
        for (r in resources) {
            for (sub in r.subcommands) {
                if (SCHEMA_HINT.containsMatchIn(sub)) out += listOf(r.name, sub)
            }
            if (SCHEMA_HINT.containsMatchIn(r.name)) out += listOf(r.name)
        }
        return out.toList()
    }

    /** mmx 的 tool 名形如 `mmx_text_chat`，还原为子命令路径。 */
    fun schemaCommand(toolName: String, resources: List<String> = emptyList()): String {
        val parts = toolName.trim().split('_').filter { it.isNotEmpty() }
        if (parts.size < 2) return toolName.trim()
        // 首个 token 为 CLI 自身名（mmx），其余为命令路径
        val rest = parts.drop(1)
        val known = resources.firstOrNull { it.isNotEmpty() && rest.firstOrNull()?.equals(it, true) == true }
        val tail = if (known != null) rest.drop(1) else rest
        return (listOfNotNull(known) + tail).joinToString(" ").ifBlank { toolName.trim() }
    }

    /** camelCase → kebab-case，实测对 mmx 93/93 参数 100% 命中真实 flag。 */
    fun camelToKebab(name: String): String {
        val sb = StringBuilder(name.length + 4)
        for ((i, ch) in name.withIndex()) {
            if (ch.isUpperCase() && i > 0) sb.append('-')
            sb.append(ch.lowercaseChar())
        }
        return sb.toString()
    }

    /** 能力 id 归一化：`Config Export-Schema` → `config_export_schema`。 */
    fun capabilityId(command: String): String = command.trim()
        .lowercase()
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')

    /** 按命令路径归类能力，供上层筛选（对话/视觉/语音/生成等）。 */
    fun kindOf(command: String): String {
        val c = command.lowercase()
        return when {
            c.contains("vision") || (c.contains("image") && c.contains("describe")) -> "vision"
            c.contains("transcribe") -> "transcribe"
            c.contains("synthesize") || c.contains("tts") -> "speech"
            c.contains("image") && c.contains("generate") -> "image"
            c.contains("video") && c.contains("generate") -> "video"
            c.contains("chat") || c.contains("completion") -> "chat"
            c.contains("search") -> "search"
            c.contains("quota") -> "quota"
            c.contains("file") -> "file"
            c.contains("auth") || c.contains("login") -> "auth"
            c.contains("config") -> "config"
            c.contains("agent") -> "agent"
            else -> "other"
        }
    }

    /**
     * 合并多来源的能力声明。
     *
     * 后加入的来源覆盖先前来源的非空字段，实现「人工配置覆盖自动探测」。
     * required 取并集：任一来源标为必填即视为必填。
     */
    fun mergeCapabilities(vararg layers: List<CliExtCapability>): List<CliExtCapability> {
        val byId = LinkedHashMap<String, CliExtCapability>()
        for (layer in layers) {
            for (cap in layer) {
                val prev = byId[cap.id]
                byId[cap.id] = if (prev == null) cap else prev.copy(
                    kind = cap.kind.ifBlank { prev.kind },
                    title = cap.title.ifBlank { prev.title },
                    command = cap.command.ifBlank { prev.command },
                    description = cap.description.ifBlank { prev.description },
                    source = cap.source.ifBlank { prev.source },
                    params = mergeParams(prev.params, cap.params)
                )
            }
        }
        return byId.values.toList()
    }

    /** 依据探测到的能力推导 AI 对话调用模板，取不到则返回空。 */
    fun deriveChatEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "chat" } ?: return ""
        val param = pickParam(cap, PROMPT_PARAMS) ?: return ""
        return "${cap.command} ${param.flag} \"{prompt}\"${outputSuffix(globalFlags)}".trim()
    }

    /** 依据探测到的能力推导图像理解调用模板。 */
    fun deriveVisionEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "vision" } ?: return ""
        val fileParam = pickParam(cap, FILE_PARAMS) ?: return ""
        val sb = StringBuilder("${cap.command} ${fileParam.flag} \"{file}\"")
        pickParam(cap, PROMPT_PARAMS)?.let { sb.append(" ${it.flag} \"{prompt}\"") }
        sb.append(outputSuffix(globalFlags))
        return sb.toString()
    }

    /** 依据探测到的能力推导语音转写调用模板。 */
    fun deriveTranscribeEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "transcribe" } ?: return ""
        val fileParam = pickParam(cap, FILE_PARAMS) ?: return ""
        return "${cap.command} ${fileParam.flag} \"{file}\"${outputSuffix(globalFlags)}".trim()
    }

    /**
     * 依据探测到的能力推导图片生成调用模板。
     *
     * 产物需落到指定目录，故使用 --out-dir 而非 --out（--out 仅支持单张）。
     */
    fun deriveImageEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "image" } ?: return ""
        val promptParam = pickParam(cap, PROMPT_PARAMS) ?: return ""
        val outFlag = cap.params.firstOrNull { it.name == "outDir" }?.flag ?: "--out-dir"
        return "${cap.command} ${promptParam.flag} \"{prompt}\" $outFlag \"{outDir}\"${outputSuffix(globalFlags)}".trim()
    }

    /** 依据探测到的能力推导视频生成调用模板，产物落到指定文件。 */
    fun deriveVideoEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "video" } ?: return ""
        val promptParam = pickParam(cap, PROMPT_PARAMS) ?: return ""
        val outFlag = cap.params.firstOrNull { it.name == "download" }?.flag ?: "--download"
        return "${cap.command} ${promptParam.flag} \"{prompt}\" $outFlag \"{outFile}\"${outputSuffix(globalFlags)}".trim()
    }

    /** 依据探测到的能力推导语音合成调用模板，产物落到指定文件。 */
    fun deriveSpeechEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "speech" } ?: return ""
        val textParam = pickParam(cap, listOf("text", "input", "content")) ?: return ""
        val outFlag = cap.params.firstOrNull { it.name == "out" }?.flag ?: "--out"
        return "${cap.command} ${textParam.flag} \"{prompt}\" $outFlag \"{outFile}\"${outputSuffix(globalFlags)}".trim()
    }

    /**
     * 依据探测到的能力推导 web 搜索调用模板（文本进、文本出，无产物文件）。
     * mmx 的 search query 参数名为 q。
     */
    fun deriveSearchEntry(caps: List<CliExtCapability>, globalFlags: List<CliExtGlobalFlag>): String {
        val cap = caps.firstOrNull { it.kind == "search" } ?: return ""
        val queryParam = pickParam(cap, listOf("q", "query", "search", "prompt", "text", "input")) ?: return ""
        return "${cap.command} ${queryParam.flag} \"{prompt}\"${outputSuffix(globalFlags)}".trim()
    }

    private fun pickParam(cap: CliExtCapability, candidates: List<String>): CliExtCapabilityParam? {
        val present = cap.params.filter { it.name in candidates }
        return present.firstOrNull { it.required } ?: present.firstOrNull()
    }

    /** 输出与无人值守相关的全局 flag，只在 CLI 确实声明时才追加。 */
    private fun outputSuffix(globalFlags: List<CliExtGlobalFlag>): String {
        val sb = StringBuilder()
        val output = globalFlags.firstOrNull { it.flag == "--output" }
        if (output != null && output.description.contains("json", ignoreCase = true)) {
            sb.append(" --output json")
        }
        if (globalFlags.any { it.flag == "--non-interactive" }) sb.append(" --non-interactive")
        if (globalFlags.any { it.flag == "--no-color" }) sb.append(" --no-color")
        return sb.toString()
    }

    private fun mergeParams(
        base: List<CliExtCapabilityParam>,
        over: List<CliExtCapabilityParam>
    ): List<CliExtCapabilityParam> {
        if (over.isEmpty()) return base
        if (base.isEmpty()) return over
        val out = base.map { it.copy() }.toMutableList()
        for (p in over) {
            val idx = out.indexOfFirst { it.name == p.name }
            if (idx < 0) {
                out += p
            } else {
                val old = out[idx]
                out[idx] = old.copy(
                    flag = p.flag.ifBlank { old.flag },
                    type = p.type.ifBlank { old.type },
                    required = old.required || p.required,
                    description = p.description.ifBlank { old.description }
                )
            }
        }
        return out
    }

    private fun titleOf(command: String): String = command
        .split(' ')
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercaseChar() } }

    private val COMMAND_TOKEN = Regex("^[a-z0-9][a-z0-9 _-]*$")
    private val RESOURCE_TOKEN = Regex("^[a-z0-9][a-z0-9-]*$")
    private val SCHEMA_HINT = Regex("schema|tool|spec", RegexOption.IGNORE_CASE)
    private val PROMPT_PARAMS = listOf("message", "messages", "prompt", "text", "query", "q", "input", "content")
    private val FILE_PARAMS = listOf("image", "file", "path", "audio", "media", "imagePath", "filePath", "url")

    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
        runCatching { this.content }.getOrNull()
}
