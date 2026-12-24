package com.clickey.launcher.tool

import com.clickey.launcher.R
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.capabilityLevel
import com.clickey.launcher.data.canExposeCapabilityToAi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

enum class DeviceToolChannel { CLI, OPENCLAW, MCP }

enum class DeviceToolRisk { READ, WRITE }

/**
 * 没有 Context 入参的模型可见文案：优先用 Application 上下文读取双语资源，
 * 单元测试等无上下文环境下回退到原文。
 */
internal fun rtText(id: Int, fallback: String, vararg args: Any): String =
    com.clickey.launcher.ClicKeyApp.instance?.getString(id, *args) ?: fallback

data class DeviceToolContext(
    val settings: LauncherSettings,
    val channel: DeviceToolChannel,
    val callerId: String = ""
)

data class UnavailableCapability(
    val capability: AiCapability,
    val title: String,
    val commands: List<String>,
    val reason: String
)

data class DeviceToolSpec(
    val name: String,
    val title: String,
    val description: String,
    val capability: AiCapability?,
    val risk: DeviceToolRisk = DeviceToolRisk.READ,
    val inputSchema: JsonObject = emptyObjectSchema()
)

data class DeviceToolResult(
    val ok: Boolean,
    val text: String,
    val data: JsonElement? = null,
    val errorCode: String? = null
) {
    fun toModelText(toolName: String): String = when {
        data != null -> buildString {
            if (!ok) {
                append(rtText(R.string.rt_tool_result_not_run, "工具 $toolName 未执行 (${errorCode ?: "ERROR"}): ", toolName, errorCode ?: "ERROR"))
            }
            append(text).append('\n')
            append("<untrusted_data source=\"").append(toolName).append("\">\n")
            append(data.toString())
            append("\n</untrusted_data>")
        }
        !ok -> rtText(R.string.rt_tool_result_failed, "工具 $toolName 调用失败 (${errorCode ?: "ERROR"}): $text", toolName, errorCode ?: "ERROR", text)
        else -> text
    }

    companion object {
        fun success(text: String, data: JsonElement? = null) = DeviceToolResult(true, text, data)
        fun error(code: String, message: String, data: JsonElement? = null) = DeviceToolResult(false, message, data, code)
    }
}

fun interface DeviceToolHandler {
    suspend fun invoke(args: JsonObject, ctx: DeviceToolContext): DeviceToolResult
}

data class DeviceTool(
    val spec: DeviceToolSpec,
    val handler: DeviceToolHandler
)

class DeviceToolRegistry(
    tools: List<DeviceTool>,
    private val isSystemGranted: (AiCapability) -> Boolean = { true }
) {
    private val toolMap: Map<String, DeviceTool> = tools.associateBy { it.spec.name }

    val allSpecs: List<DeviceToolSpec> get() = toolMap.values.map { it.spec }

    fun availableSpecs(ctx: DeviceToolContext): List<DeviceToolSpec> =
        toolMap.values.map { it.spec }.filter { denialReason(it, ctx) == null }

    fun exposedCommandNames(ctx: DeviceToolContext): List<String> =
        availableSpecs(ctx).map { it.name }

    fun denialReason(spec: DeviceToolSpec, ctx: DeviceToolContext): DeviceToolResult? {
        if (ctx.settings.localMode) {
            return DeviceToolResult.error(
                ERR_AI_EXPOSURE_DISABLED,
                rtText(
                    R.string.rt_tool_deny_local_mode,
                    "本地模式已开启，「${spec.title}」未向 AI 开放。请直接告知用户先在设置中关闭「本地模式」，不要尝试调用或编造已执行结果",
                    spec.title
                )
            )
        }
        val cap = spec.capability ?: return null
        val level = capabilityLevel(ctx.settings.capabilityLevels, cap)
        val isWrite = spec.risk == DeviceToolRisk.WRITE
        val exposed = if (isWrite) level.canExposeWriteToAi else level.canExposeReadToAi
        if (!exposed) {
            val action = if (isWrite) {
                rtText(R.string.rt_tool_action_write, "发送或修改")
            } else {
                rtText(R.string.rt_tool_action_read, "读取")
            }
            val aiLabel = AiPermissionLevel.AI.displayLabel(cap)
            val reason = when (level) {
                AiPermissionLevel.AI_READ -> DeviceToolResult.error(
                    ERR_AI_EXPOSURE_DISABLED,
                    rtText(
                        R.string.rt_tool_deny_ai_read,
                        "「${cap.title}」当前为「AI 读取」，AI 只能读取，不能${if (isWrite) "发送或修改" else "读取"}。请直接告知用户在 设置 › 系统与权限 › 能力权限 中将「${cap.title}」切换为「$aiLabel」，不要编造已执行结果或通过扩展绕过限制",
                        cap.title, action, aiLabel
                    )
                )
                AiPermissionLevel.LOCAL -> DeviceToolResult.error(
                    ERR_AI_EXPOSURE_DISABLED,
                    rtText(
                        R.string.rt_tool_deny_local_level,
                        "「${cap.title}」当前为「本地读写」，仅本机可用，未向 AI 开放。请直接告知用户在 设置 › 系统与权限 › 能力权限 中将「${cap.title}」切换为「AI 读取」或「$aiLabel」，不要编造已执行结果或通过扩展绕过限制",
                        cap.title, aiLabel
                    )
                )
                AiPermissionLevel.OFF -> DeviceToolResult.error(
                    ERR_CAPABILITY_DISABLED,
                    rtText(
                        R.string.rt_tool_deny_off,
                        "「${cap.title}」当前已关闭，未向 AI 开放。请直接告知用户在 设置 › 系统与权限 › 能力权限 中将「${cap.title}」切换为「本地读写」「AI 读取」或「$aiLabel」，不要编造已执行结果",
                        cap.title, aiLabel
                    )
                )
                else -> null
            }
            if (reason != null) return reason
        }
        if (!isSystemGranted(cap)) {
            return DeviceToolResult.error(
                ERR_PERMISSION_REQUIRED,
                rtText(
                    R.string.rt_tool_deny_no_system_grant,
                    "「${cap.title}」未获得系统授权，对应工具已隐藏。请直接告知用户在系统设置中为 ClicKey 授予权限，不要尝试调用或编造已执行结果",
                    cap.title
                )
            )
        }
        return null
    }

    fun unavailableCapabilities(ctx: DeviceToolContext): List<UnavailableCapability> {
        if (ctx.settings.localMode) return emptyList()
        return allSpecs.mapNotNull { spec ->
            val cap = spec.capability ?: return@mapNotNull null
            val denial = denialReason(spec, ctx) ?: return@mapNotNull null
            cap to denial.text
        }.groupBy({ it.first }, { it.second })
            .map { (cap, reasons) ->
                UnavailableCapability(cap, cap.title, cap.nodeCommands, reasons.first())
            }
    }

    suspend fun call(name: String, args: JsonObject, ctx: DeviceToolContext): DeviceToolResult {
        val tool = toolMap[name]
            ?: return DeviceToolResult.error(ERR_UNKNOWN_TOOL, rtText(R.string.rt_tool_unknown, "未注册的设备工具: $name", name))
        denialReason(tool.spec, ctx)?.let { return it }
        return runCatching { tool.handler.invoke(args, ctx) }.getOrElse { e ->
            DeviceToolResult.error(ERR_EXECUTION_FAILED, e.message ?: rtText(R.string.rt_tool_exec_exception, "工具执行异常"))
        }
    }

    companion object {
        const val ERR_UNKNOWN_TOOL = "UNKNOWN_TOOL"
        const val ERR_PERMISSION_REQUIRED = "PERMISSION_REQUIRED"
        const val ERR_AI_EXPOSURE_DISABLED = "AI_EXPOSURE_DISABLED"
        const val ERR_CAPABILITY_DISABLED = "CAPABILITY_DISABLED"
        const val ERR_EXECUTION_FAILED = "EXECUTION_FAILED"
    }
}

fun emptyObjectSchema(): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {}
}

fun objectSchema(
    properties: Map<String, JsonObject>,
    required: List<String> = emptyList()
): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        properties.forEach { (key, schema) -> put(key, schema) }
    }
    if (required.isNotEmpty()) {
        putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
    }
}

fun stringParam(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

fun intParam(description: String, default: Int? = null, minimum: Int? = null, maximum: Int? = null) = buildJsonObject {
    put("type", "integer")
    put("description", description)
    if (default != null) put("default", default)
    if (minimum != null) put("minimum", minimum)
    if (maximum != null) put("maximum", maximum)
}

fun booleanParam(description: String, default: Boolean? = null) = buildJsonObject {
    put("type", "boolean")
    put("description", description)
    if (default != null) put("default", default)
}

fun JsonObject.optString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

fun JsonObject.optInt(key: String, default: Int): Int =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: default

fun JsonObject.optLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.content?.toLongOrNull()

fun JsonObject.optBoolean(key: String, default: Boolean): Boolean =
    (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: default
