package com.clickey.launcher.cli

import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

@Serializable
data class CliExtOutputSpec(
    val mode: String = "auto",
    val textPath: String = "",
    val errorPath: String = "",
    val thinkingPath: String = "",
    val regex: String = ""
)

data class CliParsedReply(
    val text: String,
    val thinking: String? = null,
    val usage: CliTokenUsage? = null
)

object CliOutputParser {
    private val json = Json { ignoreUnknownKeys = true }

    private val defaultTextPaths = listOf(
        "choices[0].message.content",
        "choices[0].text",
        "response",
        "reply",
        "answer",
        "text",
        "content",
        "message",
        "result",
        "output"
    )

    private val defaultThinkingPaths = listOf(
        "choices[0].message.reasoning_content",
        "choices[0].message.reasoning",
        "reasoning_content",
        "reasoning",
        "thinking"
    )

    private val defaultErrorPaths = listOf(
        "error.message",
        "base_resp.status_msg",
        "error",
        "message",
        "msg",
        "detail"
    )

    private val thinkTagRegex = Regex("<think>(.*?)</think>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun formatSuccess(raw: String, spec: CliExtOutputSpec): String = parseReply(raw, spec).text

    fun parseReply(raw: String, spec: CliExtOutputSpec): CliParsedReply {
        if (spec.mode == "raw") return extractThinkTags(raw)
        if (spec.regex.isNotBlank()) {
            val matched = runCatching {
                val m = Regex(spec.regex, RegexOption.DOT_MATCHES_ALL).find(raw) ?: return@runCatching null
                (m.groupValues.getOrNull(1) ?: m.value).trim()
            }.getOrNull()
            return CliParsedReply(matched ?: raw)
        }
        val root = findJson(raw) ?: return extractThinkTags(raw)
        val thinking = extractThinking(root, spec)
        val usage = extractUsage(root)
        val extracted = if (spec.textPath.isNotBlank()) {
            readPath(root, spec.textPath)?.let { asAnswerText(it) }
        } else {
            extractAnthropicText(root)
                ?: defaultTextPaths.firstNotNullOfOrNull { path -> readPath(root, path)?.let { asAnswerText(it) } }
        }
        if (!extracted.isNullOrBlank()) {
            val tagged = extractThinkTags(extracted)
            val mergedThinking = listOfNotNull(thinking, tagged.thinking).filter { it.isNotBlank() }
                .joinToString("\n\n").ifBlank { null }
            return CliParsedReply(tagged.text, mergedThinking, usage)
        }
        if (!thinking.isNullOrBlank()) {
            return CliParsedReply(
                rtText(R.string.rt_parse_thinking_only, "(模型仅返回了思考过程，未生成最终回复)"),
                thinking,
                usage
            )
        }
        return extractThinkTags(raw).copy(usage = usage)
    }

    fun extractText(raw: String, spec: CliExtOutputSpec): String? {
        if (spec.mode == "raw") return raw
        val parsed = parseReply(raw, spec)
        return if (parsed.text == raw && findJson(raw) == null && spec.regex.isBlank()) null else parsed.text
    }

    fun extractLiveThinking(lines: List<String>): String? {
        if (lines.isEmpty()) return null
        val joined = lines.joinToString("\n")
        val thinkStart = joined.indexOf("<think>", ignoreCase = true)
        if (thinkStart >= 0) {
            val rest = joined.substring(thinkStart + 7)
            val end = rest.indexOf("</think>", ignoreCase = true)
            val text = (if (end >= 0) rest.substring(0, end) else rest).trim()
            if (text.isNotEmpty()) return text
        }
        if (joined.contains("thinking_delta")) {
            val keyRegex = Regex("\"thinking\"\\s*:\\s*\"")
            val sb = StringBuilder()
            var searchFrom = 0
            while (true) {
                val m = keyRegex.find(joined, searchFrom) ?: break
                val (chunk, endIdx) = decodeJsonStringFragment(joined, m.range.last + 1)
                sb.append(chunk)
                searchFrom = (endIdx + 1).coerceAtMost(joined.length)
                if (endIdx >= joined.length) break
            }
            if (sb.isNotBlank()) return sb.toString().trim()
        }
        val fieldMatch = Regex("\"(thinking|reasoning_content)\"\\s*:\\s*\"").find(joined) ?: return null
        val (decoded, _) = decodeJsonStringFragment(joined, fieldMatch.range.last + 1)
        return decoded.trim().ifBlank { null }
    }

    private fun decodeJsonStringFragment(text: String, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = start
        var escaped = false
        while (i < text.length) {
            val c = text[i]
            if (escaped) {
                when (c) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    'u' -> {
                        if (i + 4 < text.length) {
                            val code = text.substring(i + 1, i + 5).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            } else sb.append('u')
                        }
                    }
                    else -> sb.append(c)
                }
                escaped = false
            } else when (c) {
                '\\' -> escaped = true
                '"' -> return sb.toString() to i
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString() to text.length
    }

    fun extractModelName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val root = findJson(raw) ?: return null
        return (readPath(root, "model") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    fun extractError(raw: String, errorPath: String = ""): String? {
        val root = findJson(raw) ?: return null
        val paths = if (errorPath.isNotBlank()) listOf(errorPath) + defaultErrorPaths else defaultErrorPaths
        for (path in paths) {
            val node = readPath(root, path) ?: continue
            val text = asText(node)
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun extractAnthropicText(root: JsonElement): String? {
        val content = readPath(root, "content") as? JsonArray ?: return null
        val parts = content.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull asText(item)
            if (obj["type"]?.let { asText(it) } == "thinking") return@mapNotNull null
            obj["text"]?.let { asText(it) } ?: asText(item)
        }.filter { it.isNotBlank() }
        return parts.joinToString("\n").ifBlank { null }
    }

    private fun extractThinking(root: JsonElement, spec: CliExtOutputSpec): String? {
        if (spec.thinkingPath.isNotBlank()) {
            readPath(root, spec.thinkingPath)?.let { asText(it) }?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val content = readPath(root, "content") as? JsonArray
        if (content != null) {
            val blocks = content.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                if (asText(obj["type"] ?: return@mapNotNull null) == "thinking") {
                    obj["thinking"]?.let { asText(it) }
                } else null
            }.filter { it.isNotBlank() }
            if (blocks.isNotEmpty()) return blocks.joinToString("\n\n")
        }
        val candidates = readPath(root, "candidates[0].content.parts") as? JsonArray
        if (candidates != null) {
            val thoughts = candidates.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val isThought = (obj["thought"] as? JsonPrimitive)?.booleanOrNull == true
                if (isThought) obj["text"]?.let { asText(it) } else null
            }.filter { it.isNotBlank() }
            if (thoughts.isNotEmpty()) return thoughts.joinToString("\n\n")
        }
        for (path in defaultThinkingPaths) {
            val value = readPath(root, path)?.let { asText(it) }
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun extractThinkTags(text: String): CliParsedReply {
        val matches = thinkTagRegex.findAll(text).toList()
        if (matches.isEmpty()) return CliParsedReply(text)
        val thinking = matches.joinToString("\n\n") { it.groupValues[1].trim() }.ifBlank { null }
        val stripped = text.replace(thinkTagRegex, "").trim()
        return CliParsedReply(
            stripped.ifBlank { rtText(R.string.rt_parse_thinking_only, "(模型仅返回了思考过程，未生成最终回复)") },
            thinking
        )
    }

    private fun asAnswerText(element: JsonElement): String? = when (element) {
        is JsonArray -> extractAnthropicText(JsonObject(mapOf("content" to element))) ?: asText(element)
        else -> asText(element)
    }

    private fun extractUsage(root: JsonElement): CliTokenUsage? {
        fun longAt(path: String): Long =
            (readPath(root, path) as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
        val input = longAt("usage.input_tokens").takeIf { it > 0 } ?: longAt("usage.prompt_tokens")
        val output = longAt("usage.output_tokens").takeIf { it > 0 } ?: longAt("usage.completion_tokens")
        var total = longAt("usage.total_tokens")
        if (input == 0L && output == 0L && total == 0L) {
            val gIn = longAt("usageMetadata.promptTokenCount")
            val gOut = longAt("usageMetadata.candidatesTokenCount")
            val gTotal = longAt("usageMetadata.totalTokenCount")
            if (gIn > 0 || gOut > 0 || gTotal > 0) return CliTokenUsage(gIn, gOut, gTotal)
            return null
        }
        if (total <= 0L) total = input + output
        return CliTokenUsage(input, output, total)
    }

    private fun asText(element: JsonElement?): String? = when (element) {
        null -> null
        is JsonPrimitive -> element.contentOrNull
        is JsonArray -> element.mapNotNull { item ->
            (item as? JsonObject)?.get("text")?.let { asText(it) } ?: asText(item)
        }.filter { it.isNotBlank() }.joinToString("\n").ifBlank { null }
        is JsonObject -> null
    }

    internal fun readPath(root: JsonElement, path: String): JsonElement? {
        val tokens = tokenizePath(path)
        var current: JsonElement = root
        for (token in tokens) {
            current = when (current) {
                is JsonObject -> current[token] ?: return null
                is JsonArray -> token.toIntOrNull()?.let { current.getOrNull(it) } ?: return null
                else -> return null
            }
        }
        return current
    }

    private fun tokenizePath(path: String): List<String> {
        val clean = path.trim().removePrefix("$").removePrefix(".")
        if (clean.isEmpty()) return emptyList()
        val tokens = mutableListOf<String>()
        val regex = Regex("([^.\\[\\]]+)|\\[(\\d+)\\]")
        regex.findAll(clean).forEach { m ->
            tokens.add(m.groupValues[1].ifEmpty { m.groupValues[2] })
        }
        return tokens
    }

    internal fun findJson(raw: String): JsonElement? {
        val trimmed = raw.trim()
        runCatching { return json.parseToJsonElement(trimmed) }
        var i = 0
        while (i < trimmed.length) {
            val ch = trimmed[i]
            if (ch == '{' || ch == '[') {
                val end = findBalancedEnd(trimmed, i)
                if (end > i) {
                    val candidate = trimmed.substring(i, end + 1)
                    runCatching { return json.parseToJsonElement(candidate) }
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return null
    }

    private fun findBalancedEnd(text: String, start: Int): Int {
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (idx in start until text.length) {
            val c = text[idx]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> stack.addLast(c)
                '}', ']' -> {
                    val open = stack.removeLastOrNull() ?: return -1
                    if ((open == '{' && c != '}') || (open == '[' && c != ']')) return -1
                    if (stack.isEmpty()) return idx
                }
            }
        }
        return -1
    }
}
