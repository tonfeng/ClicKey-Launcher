package com.clickey.launcher.tool

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import com.clickey.launcher.R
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
        deviceApps(context, appRepo),
        deviceOpenApp(context, appRepo),
        calendarEvents(context, system),
        calendarAdd(context, system),
        calendarDelete(context, system),
        calendarUpdate(context, system),
        smsSearch(context, system),
        callLogSearch(context, system),
        contactsSearch(context, system),
        notificationsList(context),
        weatherQuery(context, weatherRepo)
    ) + PermissionDeviceTools.create(context, system, db) + FileDeviceTools.create(context) + ExtensionDeviceTools.create(
        context, db, settingsRepo, packageManager, instanceManager, deletionApprover
    )

    private fun deviceInfo(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.info",
            title = context.getString(R.string.tool_device_status_title),
            description = context.getString(R.string.tool_device_info_desc),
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
        DeviceToolResult.success(
            context.getString(
                R.string.tool_device_info_success,
                data["time"]?.toString()?.trim('"').orEmpty()
            ),
            data
        )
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

    private fun deviceApps(context: Context, appRepo: AppRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.apps",
            title = context.getString(R.string.tool_device_apps_title),
            description = context.getString(R.string.tool_device_apps_desc),
            capability = AiCapability.APPS,
            inputSchema = objectSchema(
                mapOf(
                    "query" to stringParam(context.getString(R.string.tool_param_app_query)),
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 8,
                        minimum = 1,
                        maximum = 20
                    )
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
            query.isBlank() -> context.getString(R.string.tool_device_apps_recent, count)
            count == 0 -> context.getString(R.string.tool_device_apps_not_found, query)
            else -> context.getString(R.string.tool_device_apps_matches, count, query)
        }
        DeviceToolResult.success(summary, arr)
    }

    private fun deviceOpenApp(context: Context, appRepo: AppRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.openApp",
            title = context.getString(R.string.tool_device_open_app_title),
            description = context.getString(R.string.tool_device_open_app_desc),
            capability = AiCapability.APPS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "packageName" to stringParam(context.getString(R.string.tool_param_package_name)),
                    "query" to stringParam(context.getString(R.string.tool_param_app_query_keyword)),
                    "url" to stringParam(context.getString(R.string.tool_param_open_url))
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
                val brief = resolution.candidates.joinToString(
                    context.getString(R.string.tool_common_list_separator)
                ) { "${it.app.label}(${it.app.packageName})" }
                return@DeviceTool DeviceToolResult.error(
                    "NEED_DISAMBIGUATION",
                    context.getString(R.string.tool_open_app_need_disambiguation, resolution.query, brief),
                    appCandidatesJson(resolution.candidates)
                )
            }
            is com.clickey.launcher.data.AppOpenResolution.NotFound -> return@DeviceTool when {
                resolution.query.isBlank() -> DeviceToolResult.error(
                    "INVALID_ARGS", context.getString(R.string.tool_open_app_missing_args)
                )
                pkg.isNotBlank() -> DeviceToolResult.error(
                    "APP_NOT_FOUND", context.getString(R.string.tool_open_app_package_not_found, resolution.query)
                )
                else -> DeviceToolResult.error(
                    "APP_NOT_FOUND", context.getString(R.string.tool_open_app_not_found, resolution.query)
                )
            }
        }
        if (appRepo.launch(target.packageName, url = url.ifBlank { null })) {
            val action = if (url.isNotBlank()) context.getString(R.string.tool_open_app_action_with_url) else ""
            DeviceToolResult.success(
                context.getString(
                    R.string.tool_open_app_success,
                    target.label,
                    target.packageName,
                    action
                ),
                buildJsonObject {
                    put("label", target.label)
                    put("packageName", target.packageName)
                    if (url.isNotBlank()) put("url", url)
                }
            )
        } else {
            DeviceToolResult.error(
                "LAUNCH_FAILED",
                context.getString(R.string.tool_open_app_failed, target.label, target.packageName)
            )
        }
    }

    private fun calendarEvents(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.events",
            title = context.getString(R.string.tool_calendar_events_title),
            description = context.getString(R.string.tool_calendar_events_desc),
            capability = AiCapability.CALENDAR,
            inputSchema = objectSchema(
                mapOf(
                    "days" to intParam(
                        context.getString(R.string.tool_param_days),
                        default = 1,
                        minimum = 1,
                        maximum = 30
                    ),
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 8,
                        minimum = 1,
                        maximum = 20
                    )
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
        DeviceToolResult.success(
            context.getString(R.string.tool_calendar_events_success, events.size, days),
            arr
        )
    }

    private fun calendarAdd(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.add",
            title = context.getString(R.string.tool_calendar_add_title),
            description = context.getString(R.string.tool_calendar_add_desc),
            capability = AiCapability.CALENDAR,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "title" to stringParam(context.getString(R.string.tool_param_event_title)),
                    "start" to stringParam(context.getString(R.string.tool_param_start_time)),
                    "end" to stringParam(context.getString(R.string.tool_param_end_time)),
                    "durationMinutes" to intParam(
                        context.getString(R.string.tool_param_duration_minutes),
                        default = 60,
                        minimum = 5,
                        maximum = 1440
                    )
                ),
                required = listOf("title", "start")
            )
        )
    ) { args, _ ->
        val title = args.optString("title")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_calendar_missing_title))
        val startText = args.optString("start")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_calendar_missing_start))
        val start = system.parseDateTime(startText)
            ?: return@DeviceTool DeviceToolResult.error(
                "INVALID_ARGS",
                context.getString(R.string.tool_calendar_parse_time_failed, startText)
            )
        val endText = args.optString("end")
        val end = if (endText.isNullOrBlank()) {
            null
        } else {
            system.parseDateTime(endText)
                ?: return@DeviceTool DeviceToolResult.error(
                    "INVALID_ARGS",
                    context.getString(R.string.tool_calendar_parse_end_failed, endText)
                )
        }
        val duration = args.optInt("durationMinutes", 60).coerceIn(5, 1440)
        val eventId = system.addCalendarEvent(title.take(MAX_TEXT), start, duration, end)
            ?: return@DeviceTool DeviceToolResult.error(
                "WRITE_FAILED",
                context.getString(R.string.tool_calendar_add_failed)
            )
        val actualEnd = end ?: (start + duration * 60_000L)
        val payload = buildJsonObject {
            put("id", eventId)
            put("title", title.take(MAX_TEXT))
            put("start", timeFmt.format(Date(start)))
            put("end", timeFmt.format(Date(actualEnd)))
        }
        DeviceToolResult.success(
            context.getString(
                R.string.tool_calendar_add_success,
                title,
                eventId,
                timeFmt.format(Date(start)),
                timeFmt.format(Date(actualEnd))
            ),
            payload
        )
    }

    private fun calendarDelete(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.delete",
            title = context.getString(R.string.tool_calendar_delete_title),
            description = context.getString(R.string.tool_calendar_delete_desc),
            capability = AiCapability.CALENDAR,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "eventId" to intParam(context.getString(R.string.tool_param_event_id_delete))
                ),
                required = listOf("eventId")
            )
        )
    ) { args, _ ->
        val eventId = args.optLong("eventId")
            ?: return@DeviceTool DeviceToolResult.error(
                "INVALID_ARGS",
                context.getString(R.string.tool_calendar_missing_event_id)
            )
        if (system.deleteCalendarEvent(eventId)) {
            DeviceToolResult.success(context.getString(R.string.tool_calendar_delete_success, eventId))
        } else {
            DeviceToolResult.error("DELETE_FAILED", context.getString(R.string.tool_calendar_delete_failed))
        }
    }

    private fun calendarUpdate(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "calendar.update",
            title = context.getString(R.string.tool_calendar_update_title),
            description = context.getString(R.string.tool_calendar_update_desc),
            capability = AiCapability.CALENDAR,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "eventId" to intParam(context.getString(R.string.tool_param_event_id_update)),
                    "title" to stringParam(context.getString(R.string.tool_param_new_title)),
                    "start" to stringParam(context.getString(R.string.tool_param_new_start)),
                    "end" to stringParam(context.getString(R.string.tool_param_new_end))
                ),
                required = listOf("eventId")
            )
        )
    ) { args, _ ->
        val eventId = args.optLong("eventId")
            ?: return@DeviceTool DeviceToolResult.error(
                "INVALID_ARGS",
                context.getString(R.string.tool_calendar_missing_event_id)
            )
        val title = args.optString("title")?.takeIf { it.isNotBlank() }
        val startText = args.optString("start")?.takeIf { it.isNotBlank() }
        val start = startText?.let {
            system.parseDateTime(it)
                ?: return@DeviceTool DeviceToolResult.error(
                    "INVALID_ARGS",
                    context.getString(R.string.tool_calendar_parse_start_failed, it)
                )
        }
        val endText = args.optString("end")?.takeIf { it.isNotBlank() }
        val end = endText?.let {
            system.parseDateTime(it)
                ?: return@DeviceTool DeviceToolResult.error(
                    "INVALID_ARGS",
                    context.getString(R.string.tool_calendar_parse_end_failed, it)
                )
        }
        if (title == null && start == null && end == null) {
            return@DeviceTool DeviceToolResult.error(
                "INVALID_ARGS",
                context.getString(R.string.tool_calendar_update_no_fields)
            )
        }
        val ok = system.updateCalendarEvent(eventId, title, start, end)
        if (ok) {
            DeviceToolResult.success(context.getString(R.string.tool_calendar_update_success, eventId))
        } else {
            DeviceToolResult.error("UPDATE_FAILED", context.getString(R.string.tool_calendar_update_failed))
        }
    }

    private fun smsSearch(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "sms.search",
            title = context.getString(R.string.tool_sms_search_title),
            description = context.getString(R.string.tool_sms_list_desc),
            capability = AiCapability.SMS,
            inputSchema = objectSchema(
                mapOf(
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 5,
                        minimum = 1,
                        maximum = 20
                    ),
                    "unreadOnly" to booleanParam(context.getString(R.string.tool_param_unread_only), default = false)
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
        DeviceToolResult.success(context.getString(R.string.tool_sms_search_success_count, list.size), arr)
    }

    private fun callLogSearch(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "callLog.search",
            title = context.getString(R.string.tool_call_log_title),
            description = context.getString(R.string.tool_call_log_desc),
            capability = AiCapability.CALLS,
            inputSchema = objectSchema(
                mapOf(
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 5,
                        minimum = 1,
                        maximum = 20
                    )
                )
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
        DeviceToolResult.success(context.getString(R.string.tool_call_log_success, list.size), arr)
    }

    private fun contactsSearch(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "contacts.search",
            title = context.getString(R.string.tool_contacts_search_title),
            description = context.getString(R.string.tool_contacts_search_desc),
            capability = AiCapability.CONTACTS,
            inputSchema = objectSchema(
                mapOf(
                    "query" to stringParam(context.getString(R.string.tool_param_contact_query)),
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 5,
                        minimum = 1,
                        maximum = 20
                    )
                ),
                required = listOf("query")
            )
        )
    ) { args, _ ->
        val query = args.optString("query")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_contacts_missing_query))
        val limit = args.optInt("limit", 5).coerceIn(1, 20)
        val matches = system.loadContacts().filter {
            it.name.contains(query, ignoreCase = true) || it.phoneNumber.contains(query)
        }.distinctBy { "${it.name}|${it.phoneNumber}" }.take(limit)
        val arr = buildJsonArray {
            matches.forEach { add(buildJsonObject { put("name", it.name.take(60)); put("number", it.phoneNumber) }) }
        }
        DeviceToolResult.success(context.getString(R.string.tool_contacts_search_success, matches.size), arr)
    }

    private fun notificationsList(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "notifications.list",
            title = context.getString(R.string.tool_notifications_list_title),
            description = context.getString(R.string.tool_notifications_list_desc),
            capability = AiCapability.NOTIFICATIONS,
            inputSchema = objectSchema(
                mapOf(
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 8,
                        minimum = 1,
                        maximum = 20
                    )
                )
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
        DeviceToolResult.success(
            context.getString(
                R.string.tool_notifications_list_success,
                NotificationState.notifications.value.size,
                list.size
            ),
            arr
        )
    }

    private fun weatherQuery(context: Context, weatherRepo: WeatherRepository) = DeviceTool(
        spec = DeviceToolSpec(
            name = "weather.query",
            title = context.getString(R.string.tool_weather_query_title),
            description = context.getString(R.string.tool_weather_query_desc),
            capability = null,
            inputSchema = objectSchema(
                mapOf("city" to stringParam(context.getString(R.string.tool_param_city)))
            )
        )
    ) { args, _ ->
        val city = args.optString("city")
        val info = if (city != null) {
            weatherRepo.setCity(city).getOrElse {
                return@DeviceTool DeviceToolResult.error(
                    "WEATHER_FAILED",
                    it.message ?: context.getString(R.string.tool_weather_failed)
                )
            }
        } else {
            weatherRepo.weather.value
                ?: return@DeviceTool DeviceToolResult.error(
                    "NO_CITY",
                    context.getString(R.string.tool_weather_no_city)
                )
        }
        DeviceToolResult.success(
            context.getString(R.string.tool_weather_success, info.city, info.summary),
            buildJsonObject { put("city", info.city); put("weather", info.summary); put("tempC", info.tempC) }
        )
    }
}
