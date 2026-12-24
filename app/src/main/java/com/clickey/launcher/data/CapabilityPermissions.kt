package com.clickey.launcher.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText

enum class AiRuntimeMode(val label: String) {
    OPENCLAW("OpenClaw"),
    CLI("CLI");

    companion object {
        fun fromName(raw: String?): AiRuntimeMode =
            entries.firstOrNull { it.name == raw } ?: OPENCLAW
    }
}

enum class AiPermissionLevel(
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [labelRes] / [displayLabelRes] */
    val label: String
) {
    OFF("关闭"),
    LOCAL("本地读写"),
    AI_READ("AI 读取"),
    AI("AI 读写");

    val canReadLocally: Boolean get() = this != OFF
    /** 是否向 AI 暴露读取类工具 */
    val canExposeReadToAi: Boolean get() = this == AI_READ || this == AI
    /** 是否向 AI 暴露写入类工具（仅「AI 读写」档放行写操作） */
    val canExposeWriteToAi: Boolean get() = this == AI
    val canExposeToAi: Boolean get() = this == AI

    /** 档位文案的字符串资源 */
    @StringRes
    fun labelRes(): Int = when (this) {
        OFF -> R.string.label_perm_off
        LOCAL -> R.string.label_perm_local
        AI_READ -> R.string.label_perm_ai_read
        AI -> R.string.label_perm_ai
    }

    /** 按能力是否支持写粒度返回档位显示文案（无 Context：优先读 Application 资源） */
    fun displayLabel(capability: AiCapability): String = when (this) {
        AI -> if (capability.supportsWriteGranularity) {
            rtText(R.string.label_perm_ai, "AI 读写")
        } else {
            rtText(R.string.label_perm_ai_exposed, "AI 暴露")
        }
        else -> rtText(labelRes(), label)
    }

    /** 与 [displayLabel] 对应的字符串资源，供 Compose 使用 */
    @StringRes
    fun displayLabelRes(capability: AiCapability): Int = when (this) {
        AI -> if (capability.supportsWriteGranularity) R.string.label_perm_ai else R.string.label_perm_ai_exposed
        else -> labelRes()
    }

    companion object {
        fun fromOrdinal(ordinal: Int): AiPermissionLevel =
            entries.getOrElse(ordinal) { OFF }

        /** 三档能力可用的档位列表（不含 AI_READ） */
        val THREE_TIER: List<AiPermissionLevel> = listOf(OFF, LOCAL, AI)

        /** 四档能力可用的档位列表 */
        val FOUR_TIER: List<AiPermissionLevel> = listOf(OFF, LOCAL, AI_READ, AI)
    }
}

enum class AiCapability(
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [titleRes] 或 [title] */
    private val titleText: String,
    val nodeCommands: List<String>,
    val defaultLevel: AiPermissionLevel,
    val dangerous: Boolean = false,
    val needsNotificationListener: Boolean = false,
    val needsAccessibility: Boolean = false,
    /** 是否支持四档（关闭/本地读写/AI 读取/AI 读写）；其余能力为三档 */
    val supportsWriteGranularity: Boolean = false
) {
    DEVICE(
        titleText = "设备状态",
        nodeCommands = listOf("device.info", "device.status", "device.permissions", "device.health"),
        defaultLevel = AiPermissionLevel.LOCAL
    ),
    APPS(
        titleText = "已安装应用",
        nodeCommands = listOf("device.apps", "device.openApp"),
        defaultLevel = AiPermissionLevel.AI
    ),
    NOTIFICATIONS(
        titleText = "通知监听",
        nodeCommands = listOf("notifications.list", "notifications.actions", "system.notify"),
        defaultLevel = AiPermissionLevel.LOCAL,
        needsNotificationListener = true,
    ),
    CONTACTS(
        titleText = "通讯录",
        nodeCommands = listOf("contacts.search", "contacts.add"),
        defaultLevel = AiPermissionLevel.LOCAL,
        dangerous = true,
        supportsWriteGranularity = true
    ),
    CALENDAR(
        titleText = "日历",
        nodeCommands = listOf("calendar.events", "calendar.add", "calendar.update", "calendar.delete"),
        defaultLevel = AiPermissionLevel.LOCAL,
        dangerous = true,
        supportsWriteGranularity = true
    ),
    CALLS(
        titleText = "通话记录与拨号",
        nodeCommands = listOf("callLog.search"),
        defaultLevel = AiPermissionLevel.LOCAL
    ),
    SMS(
        titleText = "短信",
        nodeCommands = listOf("sms.search", "sms.send"),
        defaultLevel = AiPermissionLevel.LOCAL,
        dangerous = true,
        supportsWriteGranularity = true
    ),
    LOCATION(
        titleText = "位置",
        nodeCommands = listOf("location.get"),
        defaultLevel = AiPermissionLevel.OFF
    ),
    CAMERA(
        titleText = "相机",
        nodeCommands = listOf("camera.list", "camera.snap", "camera.clip"),
        defaultLevel = AiPermissionLevel.OFF,
        dangerous = true
    ),
    PHOTOS(
        titleText = "相册照片",
        nodeCommands = listOf("photos.latest"),
        defaultLevel = AiPermissionLevel.OFF
    ),
    SCREEN(
        titleText = "屏幕与界面控制",
        nodeCommands = listOf("screen.record", "mobile.ui.observe", "mobile.ui.act"),
        defaultLevel = AiPermissionLevel.OFF,
        dangerous = true,
        needsAccessibility = true
    ),
    MOTION(
        titleText = "运动与计步",
        nodeCommands = listOf("motion.activity", "motion.pedometer"),
        defaultLevel = AiPermissionLevel.OFF
    ),
    FILES(
        titleText = "文件访问",
        nodeCommands = listOf("files.list", "files.read", "files.write"),
        defaultLevel = AiPermissionLevel.OFF,
        dangerous = true
    ),
    PLUGINS(
        titleText = "扩展与技能",
        nodeCommands = listOf(
            "ext.list", "ext.invoke", "ext.read", "ext.write", "ext.rollback",
            "ext.configure", "ext.install", "ext.update", "ext.create", "ext.delete",
            "ext.start", "ext.stop", "ext.status", "ext.logs", "ext.request",
            "skills.list", "skills.read", "skills.save"
        ),
        defaultLevel = AiPermissionLevel.LOCAL,
        dangerous = true
    ),
    PERSONAL(
        titleText = "软件内部个人事务",
        nodeCommands = listOf("personal.items"),
        defaultLevel = AiPermissionLevel.AI_READ
    );

    /** 能力名称（无 Context：优先读 Application 资源，无上下文时回退中文原文） */
    val title: String get() = rtText(titleRes(), titleText)

    /** 能力名称的字符串资源 */
    @StringRes
    fun titleRes(): Int = when (this) {
        DEVICE -> R.string.label_cap_device
        APPS -> R.string.label_cap_apps
        NOTIFICATIONS -> R.string.label_cap_notifications
        CONTACTS -> R.string.label_cap_contacts
        CALENDAR -> R.string.label_cap_calendar
        CALLS -> R.string.label_cap_calls
        SMS -> R.string.label_cap_sms
        LOCATION -> R.string.label_cap_location
        CAMERA -> R.string.label_cap_camera
        PHOTOS -> R.string.label_cap_photos
        SCREEN -> R.string.label_cap_screen
        MOTION -> R.string.label_cap_motion
        FILES -> R.string.label_cap_files
        PLUGINS -> R.string.label_cap_plugins
        PERSONAL -> R.string.label_cap_personal
    }

    fun runtimePermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> = when (this) {
        DEVICE, APPS, SCREEN, FILES, PLUGINS, NOTIFICATIONS, PERSONAL -> emptyList()
        CONTACTS -> listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        CALENDAR -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        CALLS -> listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE)
        SMS -> listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
        LOCATION -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        CAMERA -> listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        PHOTOS -> if (sdkInt >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES)
            else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        MOTION -> if (sdkInt >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList()
    }

    companion object {
        fun fromName(raw: String?): AiCapability? = entries.firstOrNull { it.name == raw }
    }
}

/** 能力说明的字符串资源，供 Compose 使用 */
@StringRes
fun capabilityDescriptionRes(capability: AiCapability): Int = when (capability) {
    AiCapability.DEVICE -> R.string.label_cap_desc_device
    AiCapability.APPS -> R.string.label_cap_desc_apps
    AiCapability.NOTIFICATIONS -> R.string.label_cap_desc_notifications
    AiCapability.CONTACTS -> R.string.label_cap_desc_contacts
    AiCapability.CALENDAR -> R.string.label_cap_desc_calendar
    AiCapability.CALLS -> R.string.label_cap_desc_calls
    AiCapability.SMS -> R.string.label_cap_desc_sms
    AiCapability.LOCATION -> R.string.label_cap_desc_location
    AiCapability.CAMERA -> R.string.label_cap_desc_camera
    AiCapability.PHOTOS -> R.string.label_cap_desc_photos
    AiCapability.SCREEN -> R.string.label_cap_desc_screen
    AiCapability.MOTION -> R.string.label_cap_desc_motion
    AiCapability.FILES -> R.string.label_cap_desc_files
    AiCapability.PLUGINS -> R.string.label_cap_desc_plugins
    AiCapability.PERSONAL -> R.string.label_cap_desc_personal
}

/** 能力说明（无 Context：优先读 Application 资源，无上下文时回退中文原文） */
fun capabilityDescription(capability: AiCapability): String = rtText(
    capabilityDescriptionRes(capability),
    when (capability) {
        AiCapability.DEVICE -> "读取设备型号、系统版本、电量、网络、存储与权限状态，供 AI 了解设备运行情况（device.status / device.health / device.permissions）"
        AiCapability.APPS -> "搜索已安装应用，并在允许时打开指定应用"
        AiCapability.NOTIFICATIONS -> "监听其他应用的通知，支持读取通知列表、执行打开/清除/快捷回复，以及由 AI 发送通知"
        AiCapability.CONTACTS -> "搜索或新增通讯录联系人"
        AiCapability.CALENDAR -> "读取或新增日历日程"
        AiCapability.CALLS -> "查询通话记录"
        AiCapability.SMS -> "搜索或发送短信"
        AiCapability.LOCATION -> "获取设备当前位置；可在调用时选择精确或模糊位置"
        AiCapability.CAMERA -> "使用相机拍照或录制短视频"
        AiCapability.PHOTOS -> "读取相册最近照片的元数据"
        AiCapability.SCREEN -> "录屏或控制界面（暂未开放）"
        AiCapability.MOTION -> "读取运动与计步数据（暂未开放）"
        AiCapability.FILES -> "读取或写入已授权的文件夹"
        AiCapability.PLUGINS -> "管理 CLI 扩展与技能"
        AiCapability.PERSONAL -> "读取 ClicKey 内记录的待办事项、笔记与计时器状态"
    }
)

fun defaultCapabilityLevels(): Map<AiCapability, AiPermissionLevel> =
    AiCapability.entries.associateWith { it.defaultLevel }

private const val CAPABILITY_FORMAT_VERSION = 3

fun parseCapabilityLevels(raw: String?): Map<AiCapability, AiPermissionLevel> {
    val levels = defaultCapabilityLevels().toMutableMap()
    if (raw.isNullOrBlank()) return levels
    var version = 1
    raw.split(",").forEach { entry ->
        val parts = entry.split("=")
        if (parts.size == 2) {
            if (parts[0].trim() == "v") {
                version = parts[1].trim().toIntOrNull() ?: 1
                return@forEach
            }
            val cap = AiCapability.fromName(parts[0].trim())
            val ordinal = parts[1].trim().toIntOrNull()
            if (cap != null && ordinal != null) {
                levels[cap] = AiPermissionLevel.fromOrdinal(ordinal)
            }
        }
    }
    // v1 时期 APPS 默认本地授权且随其他开关一并落盘；迁移为默认 AI 暴露，v2 起尊重用户显式选择
    if (version < 2 && levels[AiCapability.APPS] == AiPermissionLevel.LOCAL) {
        levels[AiCapability.APPS] = AiPermissionLevel.AI
    }
    // v1 旧数据使用三档 ordinal（0=OFF, 1=LOCAL, 2=AI）；四档枚举后 ordinal 2 变为 AI_READ，
    // 需把旧的「AI 暴露」语义（ordinal=2）提升为新的 AI（ordinal=3），避免误降到只读档
    if (version < 2) {
        AiCapability.entries.forEach { cap ->
            if (levels[cap] == AiPermissionLevel.AI_READ) {
                levels[cap] = AiPermissionLevel.AI
            }
        }
    }
    // 归一化：非四档能力（如通讯录、通知）不存在「AI 读取」语义，若存为 AI_READ 自动视为 AI
    AiCapability.entries.forEach { cap ->
        if (!cap.supportsWriteGranularity && levels[cap] == AiPermissionLevel.AI_READ) {
            levels[cap] = AiPermissionLevel.AI
        }
    }
    // v3：PERSONAL 初始为 LOCAL，迁移为 AI 以向服务端暴露待办/笔记/计时器读取
    if (version < 3 && levels[AiCapability.PERSONAL] == AiPermissionLevel.LOCAL) {
        levels[AiCapability.PERSONAL] = AiPermissionLevel.AI
    }
    return levels
}

fun serializeCapabilityLevels(levels: Map<AiCapability, AiPermissionLevel>): String =
    AiCapability.entries.joinToString(",", postfix = ",v=$CAPABILITY_FORMAT_VERSION") {
        "${it.name}=${(levels[it] ?: it.defaultLevel).ordinal}"
    }

fun capabilityLevel(
    levels: Map<AiCapability, AiPermissionLevel>,
    capability: AiCapability
): AiPermissionLevel = levels[capability] ?: capability.defaultLevel

/** 写入类节点命令（仅「AI 读写」档向服务端暴露） */
val WRITE_NODE_COMMANDS = setOf(
    "sms.send",
    "contacts.add",
    "calendar.add",
    "calendar.update",
    "calendar.delete",
    "device.openApp",
    "notifications.actions",
    "system.notify"
)

fun canUseCapabilityLocally(
    levels: Map<AiCapability, AiPermissionLevel>,
    capability: AiCapability
): Boolean = capabilityLevel(levels, capability).canReadLocally

fun canExposeCapabilityToAi(
    levels: Map<AiCapability, AiPermissionLevel>,
    capability: AiCapability,
    localMode: Boolean
): Boolean {
    if (localMode) return false
    val level = capabilityLevel(levels, capability)
    // AI_READ 档也视为暴露（读命令已向 AI 开放），实际读写区分由 DeviceToolRegistry 按 risk 完成
    return level.canExposeReadToAi || level.canExposeWriteToAi
}

fun exposedNodeCommands(
    levels: Map<AiCapability, AiPermissionLevel>,
    localMode: Boolean,
    isSystemGranted: (AiCapability) -> Boolean = { true }
): List<String> =
    AiCapability.entries
        .filter { !localMode && isSystemGranted(it) }
        .flatMap { capability ->
            val level = capabilityLevel(levels, capability)
            capability.nodeCommands.filter { cmd ->
                // 写入类命令仅在「AI 读写」档上报；读取类命令在「AI 读取」或更高档上报
                if (WRITE_NODE_COMMANDS.contains(cmd)) level.canExposeWriteToAi
                else level.canExposeReadToAi
            }
        }

fun hasSystemGrant(context: Context, capability: AiCapability): Boolean {
    val runtimeOk = capability.runtimePermissions(Build.VERSION.SDK_INT).all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
    if (!runtimeOk) return false
    if (capability.needsNotificationListener &&
        !NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    ) return false
    if (capability == AiCapability.FILES && !SafFileAccess.isGranted(context)) return false
    return true
}

fun exposedCapabilitiesForExtension(
    levels: Map<AiCapability, AiPermissionLevel>,
    localMode: Boolean,
    isAiInvocation: Boolean
): List<AiCapability> =
    AiCapability.entries.filter { cap ->
        if (isAiInvocation) canExposeCapabilityToAi(levels, cap, localMode)
        else canUseCapabilityLocally(levels, cap)
    }

fun canAiCreateExtensions(settings: LauncherSettings): Boolean =
    !settings.localMode &&
        canExposeCapabilityToAi(settings.capabilityLevels, AiCapability.PLUGINS, localMode = false) &&
        settings.allowAiCreateExtensions
