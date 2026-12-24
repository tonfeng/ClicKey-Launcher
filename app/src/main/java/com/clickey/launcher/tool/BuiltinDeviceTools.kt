package com.clickey.launcher.tool

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AppRepository
import com.clickey.launcher.data.SystemDataSource
import com.clickey.launcher.data.WeatherRepository
import com.clickey.launcher.service.NotificationState
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BuiltinDeviceTools {
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    private const val MAX_TEXT = 200

    fun create(
        context: Context,
        system: SystemDataSource,
        appRepo: AppRepository,
        weatherRepo: WeatherRepository,
        db: com.clickey.launcher.data.AppDatabase,
        settingsRepo: com.clickey.launcher.data.SettingsRepository,
        packageManager: com.clickey.launcher.cli.CliExtensionPackageManager,
        instanceManager: com.clickey.launcher.cli.ExtensionInstanceManager,
        deletionApprover: com.clickey.launcher.cli.ExtensionDeletionApprover
    ): List<DeviceTool> = listOf(
        deviceInfo(context),
        deviceApps(appRepo),
        deviceOpenApp(appRepo),
        calendarEvents(system),
        calendarAdd(system),
        calendarDelete(system),
        calendarUpdate(system),
        smsSearch(system),
        callLogSearch(system),
        contactsSearch(system),
        notificationsList(),
        weatherQuery(weatherRepo)
    ) + PermissionDeviceTools.create(context, system, db) + FileDeviceTools.create(context) + ExtensionDeviceTools.create(
        context, db, settingsRepo, packageManager, instanceManager, deletionApprover
    )

    private fun deviceInfo(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.info",
            title = "设备状态",
            description = "获取当前时间、时区、设备型号、Android 版本与电量状态",
            capability = AiCapability.DEVICE,
            inputSchema = emptyObjectSchema()
        )
    ) { _, _ ->
        val battery: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val now = System.currentTimeMillis()
        val data = buildJsonObject {
            put("time", timeFmt.format(Date(now)))
            put("timestamp", now)
            put("timezone", java.util.TimeZone.getDefault().id)
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("ClicKey Node", Build.VERSION.SDK_INT)
            if (pct >= 0) put("batteryPercent", pct)
        }
        DeviceToolResult.success("当前设备时间 ${data["time"]?.toString()?.trim('"')}", data)
    }

    private fun appCandidatesJson(candidates: List<com.clickey.launcher.data.AppCandidate>) = buildJsonArray {
        candidates.forEach {
            add(buildJsonObject {
                put("label", it.app.label)
                put("packageName", it.app.packageName)
                put("matchRank", it.rank)
                put("recentlyUsed", it.recentlyUsed)
            })
        }
    }

    private fun deviceApps(appRepo: AppRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.apps",
            title = "搜索已安装应用",
            description = "搜索手机应用并返回候选列表（支持中文、拼音、首字母、包名及浏览器/音乐等常见类别）。用户要求打开应用时，必须先调用本工具查询候选，由你判断目标后再调用 device.openApp(packageName=...) 打开",
            capability = AiCapability.APPS,
            inputSchema = objectSchema(
                mapOf(
                    "query" to stringParam("应用名称、拼音/首字母或包名关键词，如 微信、wx、weixin；留空返回最近/全部应用"),
                    "limit" to intParam("返回数量上限", default = 8, minimum = 1, maximum = 20)
                )
            )
        )
    ) { args, _ ->
        val query = args.optString("query").orEmpty()
        val limit = args.optInt("limit", 8).coerceIn(1, 20)
        val all = appRepo.loadApps()
        val arr = if (query.isBlank()) {
            val recent = all.sortedWith(
                compareByDescending<com.clickey.launcher.data.AppInfo> { appRepo.lastLaunchTime(it.packageName) }
                    .thenBy { it.label.lowercase() }
            ).take(limit)
            appCandidatesJson(recent.map {
                com.clickey.launcher.data.AppCandidate(
                    it, 0, recentlyUsed = appRepo.lastLaunchTime(it.packageName) > 0L
                )
            })
        } else {
            appCandidatesJson(
                com.clickey.launcher.data.searchAppCandidates(
                    all, query, lastUsedAt = { appRepo.lastLaunchTime(it) }, limit = limit
                )
            )
        }
        val count = arr.size
        val summary = when {
            query.isBlank() -> "返回 $count 个应用（按最近使用排序）。如需打开，请根据用户意图选择 packageName 调用 device.openApp(packageName=...)。"
            count == 0 -> "未找到匹配「$query」的应用。请尝试更短的关键词或拼音首字母重新调用 device.apps，或留空 query 查看应用列表；确认 packageName 后再调用 device.openApp。"
            else -> "找到 $count 个匹配「$query」的候选应用。请判断最符合用户意图的目标，再调用 device.openApp(packageName=...) 打开。"
        }
        DeviceToolResult.success(summary, arr)
    }

    private fun deviceOpenApp(appRepo: AppRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.openApp",
            title = "打开应用",
            description = "打开指定手机应用。必须先调用 device.apps 搜索候选，确认目标后传 packageName 调用本工具；若只传 query 且匹配到多个候选，将返回 NEED_DISAMBIGUATION 及候选列表而不打开，需你再按 packageName 调用。可选 url 参数：传入网址时通过 ACTION_VIEW 让目标应用打开该链接（如 Chrome 打开指定网页），不传则只启动应用主界面",
            capability = AiCapability.APPS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "packageName" to stringParam("从 device.apps 候选结果中选定的应用包名，如 com.tencent.mm"),
                    "query" to stringParam("应用名称关键词；仅在能唯一确定目标时使用，多候选时不会自动打开"),
                    "url" to stringParam("可选网址，如 https://example.com；传入后通过 ACTION_VIEW 让目标应用打开该链接，不传则只启动应用")
                )
            )
        )
    ) { args, _ ->
        val apps = appRepo.loadApps()
        val pkg = args.optString("packageName")?.trim().orEmpty()
        val query = args.optString("query")?.trim().orEmpty()
        val url = args.optString("url")?.trim().orEmpty()
        val resolution = com.clickey.launcher.data.resolveAppToOpen(
            apps, pkg.ifBlank { null }, query.ifBlank { null },
            lastUsedAt = { appRepo.lastLaunchTime(it) }
        )
        val target = when (resolution) {
            is com.clickey.launcher.data.AppOpenResolution.Single -> resolution.app
            is com.clickey.launcher.data.AppOpenResolution.Multiple -> {
                val brief = resolution.candidates.joinToString("、") { "${it.app.label}(${it.app.packageName})" }
                return@DeviceTool DeviceToolResult.error(
                    "NEED_DISAMBIGUATION",
                    "「${resolution.query}」匹配到多个候选应用，尚未打开：$brief。请判断用户指的是哪一个，再次调用 device.openApp(packageName=对应包名) 打开。",
                    appCandidatesJson(resolution.candidates)
                )
            }
            is com.clickey.launcher.data.AppOpenResolution.NotFound -> return@DeviceTool when {
                resolution.query.isBlank() -> DeviceToolResult.error(
                    "INVALID_ARGS", "请提供 packageName 或 query；建议先调用 device.apps 搜索候选应用"
                )
                pkg.isNotBlank() -> DeviceToolResult.error(
                    "APP_NOT_FOUND", "未找到包名为 ${resolution.query} 的可启动应用，请调用 device.apps 核对包名"
                )
                else -> DeviceToolResult.error(
                    "APP_NOT_FOUND", "未找到匹配「${resolution.query}」的可启动应用，未执行打开。请调用 device.apps 更换关键词或留空 query 查看应用列表后再试"
                )
            }
        }
        if (appRepo.launch(target.packageName, url = url.ifBlank { null })) {
            val action = if (url.isNotBlank()) "并打开链接" else ""
            DeviceToolResult.success(
                "已打开应用「${target.label}」(${target.packageName})$action",
                buildJsonObject {
                    put("label", target.label)
                    put("packageName", target.packageName)
                    if (url.isNotBlank()) put("url", url)
                }
            )
        } else {
            DeviceToolResult.error("LAUNCH_FAILED", "无法启动应用「${target.label}」(${target.packageName})")
        }
    }

    private fun calendarEvents(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.events",
            title = "查询日程",
            description = "查询今天起未来 N 天内的日历日程",
            capability = AiCapability.CALENDAR,
            inputSchema = objectSchema(
                mapOf(
                    "days" to intParam("查询未来天数（含今天）", default = 1, minimum = 1, maximum = 30),
                    "limit" to intParam("返回数量上限", default = 8, minimum = 1, maximum = 20)
                )
            )
        )
    ) { args, _ ->
        val days = args.optInt("days", 1).coerceIn(1, 30)
        val limit = args.optInt("limit", 8).coerceIn(1, 20)
        val events = system.upcomingEvents(days = days, limit = limit)
        val arr = buildJsonArray {
            events.forEach {
                add(buildJsonObject {
                    put("id", it.id)
                    put("title", it.title.take(MAX_TEXT))
                    put("start", timeFmt.format(Date(it.start)))
                    put("end", timeFmt.format(Date(it.end)))
                })
            }
        }
        DeviceToolResult.success("未来 $days 天共有 ${events.size} 条日程", arr)
    }

    private fun calendarAdd(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.add",
            title = "添加日程",
            description = "在系统日历中创建一条新日程（写操作）。start 必填，end 和 durationMinutes 二选一。",
            capability = AiCapability.CALENDAR,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "title" to stringParam("日程标题"),
                    "start" to stringParam("开始时间，格式 yyyy-MM-dd HH:mm:ss / yyyy-MM-dd HH:mm / HH:mm / 毫秒时间戳"),
                    "end" to stringParam("结束时间，格式同 start（与 durationMinutes 二选一，优先用 end）"),
                    "durationMinutes" to intParam("持续分钟数，默认 60", default = 60, minimum = 5, maximum = 1440)
                ),
                required = listOf("title", "start")
            )
        )
    ) { args, _ ->
        val title = args.optString("title") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少日程标题 title")
        val startText = args.optString("start") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少开始时间 start")
        val start = system.parseDateTime(startText)
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "无法解析时间: $startText")
        val endText = args.optString("end")
        val end = if (endText.isNullOrBlank()) {
            null
        } else {
            system.parseDateTime(endText)
                ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "无法解析结束时间: $endText")
        }
        val duration = args.optInt("durationMinutes", 60).coerceIn(5, 1440)
        val eventId = system.addCalendarEvent(title.take(MAX_TEXT), start, duration, end)
            ?: return@DeviceTool DeviceToolResult.error("WRITE_FAILED", "创建日程失败，请检查日历写权限或是否存在可用日历账户")
        val actualEnd = end ?: (start + duration * 60_000L)
        val payload = buildJsonObject {
            put("id", eventId)
            put("title", title.take(MAX_TEXT))
            put("start", timeFmt.format(Date(start)))
            put("end", timeFmt.format(Date(actualEnd)))
        }
        DeviceToolResult.success("已创建日程「$title」，ID=$eventId，${timeFmt.format(Date(start))} → ${timeFmt.format(Date(actualEnd))}", payload)
    }

    private fun calendarDelete(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.delete",
            title = "删除日程",
            description = "根据日程 ID 删除一条系统日历日程（写操作）",
            capability = AiCapability.CALENDAR,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "eventId" to intParam("要删除的日程 ID（来自 calendar.events 返回的 id）")
                ),
                required = listOf("eventId")
            )
        )
    ) { args, _ ->
        val eventId = args.optLong("eventId") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少日程 ID eventId")
        if (system.deleteCalendarEvent(eventId)) {
            DeviceToolResult.success("已删除日程 ID=$eventId")
        } else {
            DeviceToolResult.error("DELETE_FAILED", "删除日程失败，ID 可能不存在或无写权限")
        }
    }

    private fun calendarUpdate(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.update",
            title = "更新日程",
            description = "修改已存在的日程（写操作）。至少提供一个要改的字段：title/start/end。",
            capability = AiCapability.CALENDAR,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "eventId" to intParam("要修改的日程 ID（来自 calendar.events 返回的 id）"),
                    "title" to stringParam("新标题"),
                    "start" to stringParam("新开始时间，格式 yyyy-MM-dd HH:mm:ss / HH:mm / 毫秒时间戳"),
                    "end" to stringParam("新结束时间，格式同 start")
                ),
                required = listOf("eventId")
            )
        )
    ) { args, _ ->
        val eventId = args.optLong("eventId") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少日程 ID eventId")
        val title = args.optString("title")?.takeIf { it.isNotBlank() }
        val startText = args.optString("start")?.takeIf { it.isNotBlank() }
        val start = startText?.let {
            system.parseDateTime(it) ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "无法解析开始时间: $it")
        }
        val endText = args.optString("end")?.takeIf { it.isNotBlank() }
        val end = endText?.let {
            system.parseDateTime(it) ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "无法解析结束时间: $it")
        }
        if (title == null && start == null && end == null) {
            return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "至少提供一个要改的字段：title/start/end")
        }
        val ok = system.updateCalendarEvent(eventId, title, start, end)
        if (ok) {
            DeviceToolResult.success("已更新日程 ID=$eventId")
        } else {
            DeviceToolResult.error("UPDATE_FAILED", "更新日程失败，ID 可能不存在或无写权限")
        }
    }

    private fun smsSearch(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "sms.search",
            title = "查询短信",
            description = "读取最近的短信列表，可选择只看未读",
            capability = AiCapability.SMS,
            inputSchema = objectSchema(
                mapOf(
                    "limit" to intParam("返回数量上限", default = 5, minimum = 1, maximum = 20),
                    "unreadOnly" to booleanParam("是否只返回未读短信", default = false)
                )
            )
        )
    ) { args, _ ->
        val limit = args.optInt("limit", 5).coerceIn(1, 20)
        val unreadOnly = args.optBoolean("unreadOnly", false)
        val list = system.recentSms(if (unreadOnly) 50 else limit).filter { !unreadOnly || !it.read }.take(limit)
        val arr = buildJsonArray {
            list.forEach {
                add(buildJsonObject {
                    put("id", it.id)
                    put("from", it.address)
                    put("body", it.body.take(MAX_TEXT))
                    put("time", timeFmt.format(Date(it.date)))
                    put("read", it.read)
                })
            }
        }
        DeviceToolResult.success("返回 ${list.size} 条短信", arr)
    }

    private fun callLogSearch(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "callLog.search",
            title = "查询通话记录",
            description = "读取最近的通话记录",
            capability = AiCapability.CALLS,
            inputSchema = objectSchema(
                mapOf("limit" to intParam("返回数量上限", default = 5, minimum = 1, maximum = 20))
            )
        )
    ) { args, _ ->
        val limit = args.optInt("limit", 5).coerceIn(1, 20)
        val list = system.recentCalls(limit)
        val arr = buildJsonArray {
            list.forEach {
                add(buildJsonObject {
                    put("number", it.number)
                    if (!it.name.isNullOrBlank()) put("name", it.name.take(60))
                    put("type", it.type)
                    put("time", timeFmt.format(Date(it.date)))
                    put("durationSec", it.duration)
                })
            }
        }
        DeviceToolResult.success("返回 ${list.size} 条通话记录", arr)
    }

    private fun contactsSearch(system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "contacts.search",
            title = "搜索联系人",
            description = "按姓名或电话号码搜索通讯录联系人",
            capability = AiCapability.CONTACTS,
            inputSchema = objectSchema(
                mapOf(
                    "query" to stringParam("姓名或号码关键词"),
                    "limit" to intParam("返回数量上限", default = 5, minimum = 1, maximum = 20)
                ),
                required = listOf("query")
            )
        )
    ) { args, _ ->
        val query = args.optString("query") ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少搜索关键词 query")
        val limit = args.optInt("limit", 5).coerceIn(1, 20)
        val matches = system.loadContacts().filter {
            it.name.contains(query, ignoreCase = true) || it.phoneNumber.contains(query)
        }.distinctBy { "${it.name}|${it.phoneNumber}" }.take(limit)
        val arr = buildJsonArray {
            matches.forEach { add(buildJsonObject { put("name", it.name.take(60)); put("number", it.phoneNumber) }) }
        }
        DeviceToolResult.success("找到 ${matches.size} 个联系人", arr)
    }

    private fun notificationsList() = DeviceTool(
        spec = DeviceToolSpec(
            name = "notifications.list",
            title = "当前通知",
            description = "读取手机通知栏当前活跃的通知摘要",
            capability = AiCapability.NOTIFICATIONS,
            inputSchema = objectSchema(
                mapOf("limit" to intParam("返回数量上限", default = 8, minimum = 1, maximum = 20))
            )
        )
    ) { args, _ ->
        val limit = args.optInt("limit", 8).coerceIn(1, 20)
        val list = NotificationState.notifications.first().take(limit)
        val arr = buildJsonArray {
            list.forEach {
                add(buildJsonObject {
                    put("key", it.key)
                    put("packageName", it.packageName)
                    put("app", it.appLabel)
                    put("title", it.title.take(MAX_TEXT))
                    put("text", it.text.take(MAX_TEXT))
                    put("time", timeFmt.format(Date(it.postTime)))
                    put("postTimeMs", it.postTime)
                    put("canReply", it.canReply)
                })
            }
        }
        DeviceToolResult.success("当前共有 ${NotificationState.notifications.value.size} 条活跃通知，返回 ${list.size} 条", arr)
    }

    private fun weatherQuery(weatherRepo: WeatherRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "weather.query",
            title = "查询天气",
            description = "查询当前已设置城市的实时天气，或指定城市查询",
            capability = null,
            inputSchema = objectSchema(
                mapOf("city" to stringParam("可选：要查询的城市名，留空使用当前城市"))
            )
        )
    ) { args, _ ->
        val city = args.optString("city")
        val info = if (city != null) {
            weatherRepo.setCity(city).getOrElse { return@DeviceTool DeviceToolResult.error("WEATHER_FAILED", it.message ?: "天气查询失败") }
        } else {
            weatherRepo.weather.value ?: return@DeviceTool DeviceToolResult.error("NO_CITY", "尚未设置天气城市，请提供 city 参数")
        }
        DeviceToolResult.success(
            "${info.city}当前${info.summary}",
            buildJsonObject { put("city", info.city); put("weather", info.summary); put("tempC", info.tempC) }
        )
    }
}
