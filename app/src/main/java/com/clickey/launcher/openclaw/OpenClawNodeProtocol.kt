package com.clickey.launcher.openclaw

import com.clickey.launcher.R
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.capabilityLevel
import com.clickey.launcher.tool.rtText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class NodeInvokeRequest(
    val id: String,
    val nodeId: String?,
    val command: String,
    val params: JsonObject
)

data class NodeInvokeResult(
    val ok: Boolean,
    val payload: JsonObject = JsonObject(emptyMap()),
    val errorCode: String? = null,
    val errorMessage: String? = null
) {
    companion object {
        fun success(payload: JsonObject = JsonObject(emptyMap())) = NodeInvokeResult(ok = true, payload = payload)
        fun failure(code: String, message: String) = NodeInvokeResult(ok = false, errorCode = code, errorMessage = message)
    }
}

fun interface NodeCommandHandler {
    suspend fun invoke(command: String, params: JsonObject): NodeInvokeResult
}

object OpenClawNodeProtocol {
    const val ERR_PERMISSION_REQUIRED = "PERMISSION_REQUIRED"
    const val ERR_AI_EXPOSURE_DISABLED = "AI_EXPOSURE_DISABLED"
    const val ERR_CAPABILITY_DISABLED = "CAPABILITY_DISABLED"
    const val ERR_UNKNOWN_COMMAND = "UNKNOWN_COMMAND"
    const val ERR_BACKGROUND_UNAVAILABLE = "NODE_BACKGROUND_UNAVAILABLE"

    fun buildNodeConnectParams(
        deviceName: String,
        token: String,
        nonce: String?,
        exposedCommands: List<String>,
        permissionFlags: Map<String, Boolean> = emptyMap(),
        deviceId: String? = null
    ): JsonObject = buildJsonObject {
        put("minProtocol", 3)
        put("maxProtocol", 3)
        put("client", buildJsonObject {
            put("id", "openclaw-android-node")
            put("displayName", deviceName)
            put("version", "0.1.0")
            put("platform", "android")
            put("mode", "node")
        })
        put("role", "node")
        put("scopes", JsonArray(listOf(JsonPrimitive("node.invoke"), JsonPrimitive("node.read"))))
        put("commands", JsonArray(exposedCommands.distinct().map { JsonPrimitive(it) }))
        put("permissions", buildJsonObject {
            permissionFlags.forEach { (key, granted) -> put(key, granted) }
        })
        if (!deviceId.isNullOrBlank()) put("deviceId", deviceId)
        if (!nonce.isNullOrBlank()) put("nonce", nonce)
        if (token.isNotBlank()) put("auth", buildJsonObject { put("token", token) })
    }

    fun parseInvoke(frame: JsonObject): NodeInvokeRequest? {
        if (frame["type"]?.jsonPrimitive?.contentOrNull != "event") return null
        val event = frame["event"]?.jsonPrimitive?.contentOrNull ?: return null
        if (event != "node.invoke" && event != "node.invoke.request") return null
        val payload = frame["payload"] as? JsonObject ?: return null
        val id = payload["id"]?.jsonPrimitive?.contentOrNull
            ?: payload["requestId"]?.jsonPrimitive?.contentOrNull ?: return null
        val command = payload["command"]?.jsonPrimitive?.contentOrNull ?: return null
        val params = parseInvokeParams(payload)
        val nodeId = payload["nodeId"]?.jsonPrimitive?.contentOrNull
        return NodeInvokeRequest(id, nodeId, command, params)
    }

    fun parseInvokeParams(payload: JsonObject): JsonObject {
        val rawJson = (payload["paramsJSON"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (!rawJson.isNullOrEmpty()) {
            runCatching {
                return Json.parseToJsonElement(rawJson) as? JsonObject ?: JsonObject(emptyMap())
            }
            return JsonObject(emptyMap())
        }
        (payload["params"] as? JsonObject)?.let { return it }
        val rawParams = (payload["params"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (!rawParams.isNullOrEmpty()) {
            runCatching {
                return Json.parseToJsonElement(rawParams) as? JsonObject ?: JsonObject(emptyMap())
            }
        }
        return JsonObject(emptyMap())
    }

    fun isCommandAllowed(
        command: String,
        levels: Map<AiCapability, AiPermissionLevel>,
        localMode: Boolean,
        isSystemGranted: (AiCapability) -> Boolean = { true }
    ): NodeInvokeResult? {
        if (localMode) {
            return NodeInvokeResult.failure(
                ERR_AI_EXPOSURE_DISABLED,
                rtText(
                    R.string.label_node_local_mode,
                    "本地模式已开启，节点能力未向 AI 开放；请引导用户在设置中关闭「本地模式」，不要编造已执行结果"
                )
            )
        }
        val capability = AiCapability.entries.firstOrNull { command in it.nodeCommands }
            ?: return NodeInvokeResult.failure(
                ERR_UNKNOWN_COMMAND,
                rtText(R.string.label_node_unknown_command, "未适配的节点指令: $command", command)
            )
        if (!isSystemGranted(capability)) {
            return NodeInvokeResult.failure(
                ERR_PERMISSION_REQUIRED,
                rtText(
                    R.string.label_node_permission_required,
                    "「${capability.title}」未获得系统授权；请引导用户在系统设置中为 ClicKey 授权，不要编造已执行结果",
                    capability.title
                )
            )
        }
        val level = capabilityLevel(levels, capability)
        val isWrite = com.clickey.launcher.data.WRITE_NODE_COMMANDS.contains(command)
        val exposed = if (isWrite) level.canExposeWriteToAi else level.canExposeReadToAi
        if (exposed) return null
        return when (level) {
            AiPermissionLevel.AI_READ -> NodeInvokeResult.failure(
                ERR_AI_EXPOSURE_DISABLED,
                if (isWrite) {
                    rtText(
                        R.string.label_node_level_ai_read_write,
                        "「${capability.title}」当前为「AI 读取」，AI 只能读取不能发送或修改；请引导用户在 设置 › 系统与权限 › 能力权限 中切换为「${AiPermissionLevel.AI.displayLabel(capability)}」，不要编造已执行结果",
                        capability.title, AiPermissionLevel.AI.displayLabel(capability)
                    )
                } else {
                    rtText(
                        R.string.label_node_level_ai_read_blocked,
                        "「${capability.title}」当前为「AI 读取」，无法执行该操作；请引导用户在 设置 › 系统与权限 › 能力权限 中切换为「${AiPermissionLevel.AI.displayLabel(capability)}」，不要编造已执行结果",
                        capability.title, AiPermissionLevel.AI.displayLabel(capability)
                    )
                }
            )
            AiPermissionLevel.LOCAL -> NodeInvokeResult.failure(
                ERR_AI_EXPOSURE_DISABLED,
                rtText(
                    R.string.label_node_level_local,
                    "「${capability.title}」当前为「本地读写」，仅本机可用，未向 AI 开放；请引导用户在 设置 › 系统与权限 › 能力权限 中切换为「AI 读取」或「${AiPermissionLevel.AI.displayLabel(capability)}」，不要编造已执行结果",
                    capability.title, AiPermissionLevel.AI.displayLabel(capability)
                )
            )
            AiPermissionLevel.OFF -> NodeInvokeResult.failure(
                ERR_CAPABILITY_DISABLED,
                rtText(
                    R.string.label_node_level_off,
                    "「${capability.title}」当前已关闭；请引导用户在 设置 › 系统与权限 › 能力权限 中开启，不要编造已执行结果",
                    capability.title
                )
            )
            else -> NodeInvokeResult.failure(
                ERR_AI_EXPOSURE_DISABLED,
                rtText(
                    R.string.label_node_level_other,
                    "「${capability.title}」当前档位不允许该操作；请引导用户在 设置 › 系统与权限 › 能力权限 中调整",
                    capability.title
                )
            )
        }
    }

    fun permissionFlagsFromSystem(
        grantedRuntime: Map<AiCapability, Boolean>,
        notificationListener: Boolean
    ): Map<String, Boolean> = buildMap<String, Boolean> {
        put("notifications", notificationListener && (grantedRuntime[AiCapability.NOTIFICATIONS] ?: true))
        put("contacts", grantedRuntime[AiCapability.CONTACTS] == true)
        put("calendar", grantedRuntime[AiCapability.CALENDAR] == true)
        put("callLog", grantedRuntime[AiCapability.CALLS] == true)
        put("sms", grantedRuntime[AiCapability.SMS] == true)
        put("location", grantedRuntime[AiCapability.LOCATION] == true)
        put("camera", grantedRuntime[AiCapability.CAMERA] == true)
        put("photos", grantedRuntime[AiCapability.PHOTOS] == true)
        put("motion", grantedRuntime[AiCapability.MOTION] == true)
        put("accessibility", false)
        put("screenRecording", false)
    }

    fun parsePermissionMap(payload: JsonObject): Map<String, Boolean> =
        (payload["permissions"] as? JsonObject)?.mapNotNull { (k, v) ->
            v.jsonPrimitive.booleanOrNull?.let { k to it }
        }.orEmpty().toMap()
}
