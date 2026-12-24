package com.clickey.launcher.openclaw

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal val ocJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

fun isOpenClawGuardBlockedMessage(raw: String?): Boolean =
    raw != null && raw.contains("blocked by notification-guard", ignoreCase = true)

/** CLI 过程行使用的时间戳（HH:mm:ss） */
internal fun cliTimestamp(at: Long = System.currentTimeMillis()): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(at))

internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.longOrNull
    ?: (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
internal fun JsonElement?.int(): Int? = long()?.toInt()
internal fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull
    ?: when ((this as? JsonPrimitive)?.contentOrNull?.lowercase()) {
        "true", "1", "yes" -> true
        "false", "0", "no" -> false
        else -> null
    }
internal fun JsonElement?.double(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    ?: (this as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()

internal fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
internal fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray

data class OcParsedMessageParts(
    val text: String,
    val thinking: String,
    val phase: String?
)

private fun normalizeOcContentType(raw: String?): String =
    raw.orEmpty().trim().lowercase().replace("-", "_")

private fun ocTextBlockPhase(block: JsonObject): String? {
    val signature = block["textSignature"].str() ?: return null
    val meta = runCatching { Json.parseToJsonElement(signature) as? JsonObject }.getOrNull() ?: return null
    if (meta["v"].int() != 1) return null
    return meta["phase"].str()?.takeIf { it == "commentary" || it == "final_answer" }
}

private fun joinOcTextBlocks(parts: List<String>): String {
    val builder = StringBuilder()
    for (raw in parts) {
        val part = raw.trim('\n')
        if (part.isBlank()) continue
        if (builder.isNotEmpty()) {
            if (!builder.endsWith("\n")) builder.append("\n\n")
        }
        builder.append(part)
    }
    return builder.toString().trim()
}

internal fun parseOcMessageParts(obj: JsonObject, fallbackPhase: String? = null): OcParsedMessageParts {
    val fallbackCommentary = obj.obj("openclawStreamFallback")?.get("itemId").str()?.isNotBlank() == true
    val declaredPhase = obj["phase"].str()?.takeIf { it == "commentary" || it == "final_answer" }
        ?: fallbackPhase?.takeIf { it == "commentary" || it == "final_answer" }
    val content = obj["content"]
    val textBlocks = mutableListOf<String>()
    val thinkingBlocks = mutableListOf<String>()
    val visibleBlockPhases = mutableListOf<String>()

    if (content is JsonArray) {
        for (part in content) {
            when (part) {
                is JsonPrimitive -> {
                    val value = part.contentOrNull.orEmpty()
                    if (value.isNotBlank()) {
                        if (declaredPhase == "commentary" || fallbackCommentary) thinkingBlocks.add(value)
                        else textBlocks.add(value)
                    }
                }
                is JsonObject -> {
                    val type = normalizeOcContentType(part["type"].str())
                    when {
                        type == "thinking" || type == "reasoning" || type == "reasoning_content" || type == "analysis" || type == "redacted_thinking" -> {
                            val value = part["thinking"].str()
                                ?: part["reasoning"].str()
                                ?: part["reasoning_content"].str()
                                ?: part["text"].str()
                                ?: part["content"].str()
                            if (!value.isNullOrBlank()) thinkingBlocks.add(value)
                        }
                        type.startsWith("tool") || type == "function_call" || type == "function_call_output" -> {
                            // 工具调用/结果不属于给用户阅读的正文，CLI 中不直接倾倒原始 JSON
                        }
                        type == "text" || type == "input_text" || type == "output_text" || type.isBlank() -> {
                            val value = part["text"].str()
                                ?: part["content"].let { it as? JsonPrimitive }?.contentOrNull
                            if (value.isNullOrBlank()) continue
                            val blockPhase = ocTextBlockPhase(part)
                                ?: declaredPhase
                                ?: if (fallbackCommentary) "commentary" else null
                            if (blockPhase == "commentary") {
                                thinkingBlocks.add(value)
                                visibleBlockPhases.add("commentary")
                            } else {
                                textBlocks.add(value)
                                if (blockPhase != null) visibleBlockPhases.add(blockPhase)
                            }
                        }
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }
    } else if (content is JsonPrimitive) {
        val value = content.contentOrNull.orEmpty()
        if (value.isNotBlank()) {
            if (declaredPhase == "commentary" || fallbackCommentary) thinkingBlocks.add(value) else textBlocks.add(value)
        }
    } else {
        val raw = obj["text"].str()
            ?: obj["delta"].str()
            ?: obj["output"].str()
            ?: ""
        val phase = declaredPhase ?: if (fallbackCommentary) "commentary" else null
        if (raw.isNotBlank()) {
            if (phase == "commentary") thinkingBlocks.add(raw) else textBlocks.add(raw)
        }
    }

    val topThinking = obj["thinking"].str() ?: obj["reasoning"].str() ?: obj["reasoning_content"].str()
    if (!topThinking.isNullOrBlank()) thinkingBlocks.add(topThinking)

    val phase = when {
        visibleBlockPhases.contains("final_answer") -> "final_answer"
        declaredPhase != null -> declaredPhase
        else -> visibleBlockPhases.distinct().singleOrNull()
            ?: if (fallbackCommentary) "commentary" else null
    }
    return OcParsedMessageParts(
        text = joinOcTextBlocks(textBlocks),
        thinking = joinOcTextBlocks(thinkingBlocks),
        phase = phase
    )
}

internal fun extractOcText(el: JsonElement?): String {
    if (el == null) return ""
    if (el is JsonPrimitive) return el.contentOrNull.orEmpty()
    if (el is JsonObject) {
        val content = el["content"]
        if (content is JsonArray) {
            return content.mapNotNull { part ->
                when (part) {
                    is JsonPrimitive -> part.contentOrNull
                    is JsonObject -> part["text"]?.str() ?: part["content"]?.str()
                    else -> null
                }
            }.joinToString("")
        }
        return el["text"]?.str()
            ?: el["delta"]?.str()
            ?: el["message"]?.let { extractOcText(it) }
            ?: el["output"]?.str()
            ?: ""
    }
    return ""
}
