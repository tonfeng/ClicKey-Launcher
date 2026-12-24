package com.clickey.launcher.tool

import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.capabilityLevel
import com.clickey.launcher.openclaw.NodeCommandHandler
import com.clickey.launcher.openclaw.NodeInvokeResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class OpenClawToolBridge(
    private val registry: DeviceToolRegistry,
    private val settingsProvider: () -> LauncherSettings
) : NodeCommandHandler {

    override suspend fun invoke(command: String, params: JsonObject): NodeInvokeResult {
        val ctx = DeviceToolContext(
            settings = settingsProvider(),
            channel = DeviceToolChannel.OPENCLAW,
            callerId = "openclaw-node"
        )
        val result = registry.call(command, params, ctx)
        return if (result.ok) {
            val payload = result.data as? JsonObject ?: buildJsonObject {
                put("text", result.text)
                if (result.data != null) put("data", result.data)
            }
            NodeInvokeResult.success(payload)
        } else {
            NodeInvokeResult.failure(result.errorCode ?: DeviceToolRegistry.ERR_EXECUTION_FAILED, result.toModelText(command))
        }
    }

    fun exposedCommands(): List<String> =
        registry.exposedCommandNames(
            DeviceToolContext(settingsProvider(), DeviceToolChannel.OPENCLAW, "openclaw-node")
        )

    fun exposedCapabilities(): List<String> {
        val ctx = DeviceToolContext(settingsProvider(), DeviceToolChannel.OPENCLAW, "openclaw-node")
        val caps = mutableSetOf("device", "notifications")
        val cmds = registry.exposedCommandNames(ctx)
        if (cmds.any { it.startsWith("camera.") }) caps.add("camera")
        if (cmds.any { it.startsWith("location.") }) caps.add("location")
        if (cmds.any { it.startsWith("sms.") }) caps.add("sms")
        if (cmds.any { it.startsWith("contacts.") }) caps.add("contacts")
        if (cmds.any { it.startsWith("calendar.") }) caps.add("calendar")
        if (cmds.any { it.startsWith("callLog.") }) caps.add("callLog")
        if (cmds.any { it.startsWith("personal.") }) caps.add("personal")
        return caps.toList()
    }

    /**
     * 与官方 AndroidPermissionSnapshot.gatewayPermissions() 的键名保持一致，
     * 服务端按官方键名解析权限，键名不匹配会被视为未授权。
     */
    fun exposedPermissionFlags(): Map<String, Boolean> {
        val ctx = DeviceToolContext(settingsProvider(), DeviceToolChannel.OPENCLAW, "openclaw-node")
        val cmds = registry.exposedCommandNames(ctx).toSet()
        val camera = cmds.any { it.startsWith("camera.") }
        val location = cmds.any { it.startsWith("location.") }
        val notifications = cmds.any { it.startsWith("notifications.") }
        val sms = cmds.any { it.startsWith("sms.") }
        val contacts = cmds.any { it.startsWith("contacts.") }
        val calendar = cmds.any { it.startsWith("calendar.") }
        val callLog = cmds.any { it.startsWith("callLog.") }
        val personal = cmds.any { it.startsWith("personal.") }
        val settings = settingsProvider()
        // 后台定位由 LocationService（location 类型前台服务）提供，开关关闭或能力关闭时为 false
        val locationBackground = location &&
            settings.locationServiceEnabled &&
            capabilityLevel(settings.capabilityLevels, AiCapability.LOCATION) != AiPermissionLevel.OFF
        return linkedMapOf(
            "camera" to camera,
            "microphone" to false,
            "location" to location,
            "locationPrecise" to location,
            "locationBackground" to locationBackground,
            "smsSend" to sms,
            "smsRead" to sms,
            "notificationListener" to notifications,
            "notifications" to notifications,
            "photos" to false,
            "contactsRead" to contacts,
            "contactsWrite" to contacts,
            "calendarRead" to calendar,
            "calendarWrite" to calendar,
            "callLog" to callLog,
            "motion" to false,
            "personal" to personal
        )
    }
}
