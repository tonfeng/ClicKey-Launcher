package com.clickey.launcher.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 传输无关的 MCP (Model Context Protocol) JSON-RPC 2.0 处理器。
 * 上层无论是 stdio、SSE 还是 Streamable HTTP，只需把收到的单条/批量 JSON 文本交给 [handleMessage]。
 */
class McpToolBridge(
    private val registry: DeviceToolRegistry,
    private val serverName: String = "clickey-device-tools",
    private val serverVersion: String = "1.0.0"
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun handleMessage(raw: String, ctx: DeviceToolContext): String? {
        val element = runCatching { json.parseToJsonElement(raw) }.getOrElse {
            return errorResponse(null, -32700, "Parse error").toString()
        }
        return when (element) {
            is JsonObject -> handleSingle(element, ctx)?.toString()
            is JsonArray -> {
                val responses = element.mapNotNull { item ->
                    (item as? JsonObject)?.let { handleSingle(it, ctx) }
                }
                if (responses.isEmpty()) null else JsonArray(responses).toString()
            }
            else -> errorResponse(null, -32600, "Invalid Request").toString()
        }
    }

    private suspend fun handleSingle(req: JsonObject, ctx: DeviceToolContext): JsonObject? {
        val id = req["id"]
        val method = (req["method"] as? JsonPrimitive)?.contentOrNull
            ?: return errorResponse(id, -32600, "Missing method")
        val params = req["params"] as? JsonObject ?: JsonObject(emptyMap())

        return when (method) {
            "initialize" -> successResponse(id, buildJsonObject {
                put("protocolVersion", params["protocolVersion"]?.jsonPrimitive?.contentOrNull ?: "2024-11-05")
                putJsonObject("capabilities") {
                    putJsonObject("tools") { put("listChanged", false) }
                }
                putJsonObject("serverInfo") {
                    put("name", serverName)
                    put("version", serverVersion)
                }
            })
            "ping" -> successResponse(id, JsonObject(emptyMap()))
            "notifications/initialized", "notifications/cancelled" -> null
            "tools/list" -> successResponse(id, buildJsonObject {
                putJsonArray("tools") {
                    registry.availableSpecs(ctx).forEach { spec ->
                        add(buildJsonObject {
                            put("name", spec.name)
                            put("description", "[${spec.title}] ${spec.description}")
                            put("inputSchema", spec.inputSchema)
                        })
                    }
                }
            })
            "tools/call" -> {
                val name = (params["name"] as? JsonPrimitive)?.contentOrNull
                    ?: return errorResponse(id, -32602, "Missing tool name")
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                val result = registry.call(name, args, ctx)
                successResponse(id, buildJsonObject {
                    putJsonArray("content") {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", result.toModelText(name))
                        })
                    }
                    put("isError", !result.ok)
                })
            }
            else -> if (id != null) errorResponse(id, -32601, "Method not found: $method") else null
        }
    }

    private fun successResponse(id: JsonElement?, result: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id) else put("id", JsonPrimitive(0))
        put("result", result)
    }

    private fun errorResponse(id: JsonElement?, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id) else put("id", JsonPrimitive(0))
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }
}
