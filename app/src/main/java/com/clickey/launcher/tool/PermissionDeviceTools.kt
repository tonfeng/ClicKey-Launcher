package com.clickey.launcher.tool

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ExifInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.clickey.launcher.R
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.SettingsRepository
import com.clickey.launcher.data.SystemDataSource
import com.clickey.launcher.service.NotificationMonitorService
import com.clickey.launcher.service.NotificationState
import com.clickey.launcher.service.TimerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

object LocationToolState {
    /** 指示器最短可见时长：命中缓存等瞬时交互也要闪够这么久 */
    private const val MIN_VISIBLE_MS = 5_000L

    private var activeCount = 0
    private var lastBeginElapsed = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var hideJob: Job? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active

    @Synchronized
    fun begin() {
        activeCount += 1
        lastBeginElapsed = SystemClock.elapsedRealtime()
        hideJob?.cancel()
        hideJob = null
        _active.value = true
    }

    @Synchronized
    fun end() {
        activeCount = (activeCount - 1).coerceAtLeast(0)
        if (activeCount > 0) return
        val remaining = MIN_VISIBLE_MS - (SystemClock.elapsedRealtime() - lastBeginElapsed)
        if (remaining <= 0L) {
            _active.value = false
            return
        }
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(remaining)
            synchronized(this@LocationToolState) {
                if (activeCount == 0) _active.value = false
            }
        }
    }
}

object PermissionDeviceTools {
    private val cameraMutex = Mutex()
    private val locationRequestMutex = Mutex()
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

    fun create(
        context: Context,
        system: SystemDataSource,
        db: AppDatabase
    ): List<DeviceTool> = listOf(
        deviceStatus(context),
        deviceHealth(context),
        devicePermissions(context),
        contactsAdd(context),
        smsSearch(context, system),
        smsSend(context, system),
        locationGet(context),
        cameraList(context),
        cameraSnap(context),
        cameraClip(context),
        notificationsActions(context),
        systemNotify(context),
        photosLatest(context),
        personalItems(context, db)
    )

    private class NodeCameraLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun start() {
            registry.currentState = Lifecycle.State.RESUMED
        }
        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private suspend fun awaitProvider(context: Context): ProcessCameraProvider =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener({
                    runCatching { future.get() }
                        .onSuccess { if (cont.isActive) cont.resume(it) }
                        .onFailure { if (cont.isActive) cont.resumeWithException(it) }
                }, ContextCompat.getMainExecutor(context))
            }
        }

    private fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun facingSelector(facing: String): CameraSelector =
        if (facing.equals("front", ignoreCase = true) || facing.equals("user", ignoreCase = true)) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

    private fun deviceStatus(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.status",
            title = context.getString(R.string.tool_device_status_title),
            description = context.getString(R.string.tool_device_status_desc),
            capability = AiCapability.DEVICE,
            inputSchema = emptyObjectSchema()
        )
    ) { _, _ ->
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val networkType = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        val data = buildJsonObject {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("ClicKey Node", Build.VERSION.SDK_INT)
            put("androidRelease", Build.VERSION.RELEASE)
            if (pct >= 0) put("batteryPercent", pct)
            put("networkType", networkType)
            put("uptimeMs", SystemClock.elapsedRealtime())
            put("time", timeFmt.format(Date()))
            put("timezone", java.util.TimeZone.getDefault().id)
        }
        DeviceToolResult.success(
            context.getString(
                R.string.tool_device_status_success,
                Build.MANUFACTURER,
                Build.MODEL,
                if (pct >= 0) "$pct%" else context.getString(R.string.tool_common_unknown),
                networkType
            ),
            data
        )
    }

    private fun deviceHealth(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.health",
            title = context.getString(R.string.tool_device_health_title),
            description = context.getString(R.string.tool_device_health_desc),
            capability = AiCapability.DEVICE,
            inputSchema = emptyObjectSchema()
        )
    ) { _, _ ->
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val tempTenths = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val health = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_HEALTH, -1) ?: -1
        val healthText = when (health) {
            android.os.BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            android.os.BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            android.os.BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            android.os.BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "overvoltage"
            android.os.BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            else -> "unknown"
        }
        val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mem = android.app.ActivityManager.MemoryInfo().also { activity.getMemoryInfo(it) }
        val dataDir = android.os.Environment.getDataDirectory()
        val stat = StatFs(dataDir.path)
        val freeStorage = stat.availableBytes
        val totalStorage = stat.totalBytes
        val data = buildJsonObject {
            if (tempTenths >= 0) put("batteryTempC", tempTenths / 10.0)
            put("batteryHealth", healthText)
            put("memoryFreeMb", mem.availMem / 1024 / 1024)
            put("memoryTotalMb", mem.totalMem / 1024 / 1024)
            put("lowMemory", mem.lowMemory)
            put("storageFreeMb", freeStorage / 1024 / 1024)
            put("storageTotalMb", totalStorage / 1024 / 1024)
        }
        DeviceToolResult.success(
            context.getString(R.string.tool_device_health_success, healthText, freeStorage / 1024 / 1024),
            data
        )
    }

    private fun devicePermissions(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "device.permissions",
            title = context.getString(R.string.tool_permissions_title),
            description = context.getString(R.string.tool_permissions_desc),
            capability = AiCapability.DEVICE,
            inputSchema = emptyObjectSchema()
        )
    ) { _, _ ->
        val perms = listOf(
            "camera" to Manifest.permission.CAMERA,
            "microphone" to Manifest.permission.RECORD_AUDIO,
            "fineLocation" to Manifest.permission.ACCESS_FINE_LOCATION,
            "coarseLocation" to Manifest.permission.ACCESS_COARSE_LOCATION,
            "notifications" to if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else Manifest.permission.INTERNET,
            "contacts" to Manifest.permission.READ_CONTACTS,
            "sms" to Manifest.permission.SEND_SMS,
            "calendar" to Manifest.permission.READ_CALENDAR,
            "callLog" to Manifest.permission.READ_CALL_LOG,
            "photos" to if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        )
        val data = buildJsonObject {
            perms.forEach { (name, perm) -> put(name, has(context, perm)) }
            put("notificationListener", NotificationMonitorService.isEnabled(context))
        }
        DeviceToolResult.success(context.getString(R.string.tool_permissions_success), data)
    }

    private fun contactsAdd(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "contacts.add",
            title = context.getString(R.string.tool_contacts_add_title),
            description = context.getString(R.string.tool_contacts_add_desc),
            capability = AiCapability.CONTACTS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "name" to stringParam(context.getString(R.string.tool_param_contact_name)),
                    "number" to stringParam(context.getString(R.string.tool_param_phone_number))
                ),
                required = listOf("name", "number")
            )
        )
    ) { args, _ ->
        val name = args.optString("name")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "name"))
        val number = args.optString("number")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "number"))
        if (!has(context, Manifest.permission.WRITE_CONTACTS)) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_REQUIRED",
                context.getString(R.string.tool_contacts_add_permission_required)
            )
        }
        runCatching {
            val raw = ContentValues().apply { put(ContactsContract.RawContacts.ACCOUNT_TYPE, null as String?); put(ContactsContract.RawContacts.ACCOUNT_NAME, null as String?) }
            val rawUri = context.contentResolver.insert(ContactsContract.RawContacts.CONTENT_URI, raw)
                ?: error(context.getString(R.string.tool_contacts_add_create_failed))
            val rawId = android.content.ContentUris.parseId(rawUri)
            val nameValues = ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            }
            context.contentResolver.insert(ContactsContract.Data.CONTENT_URI, nameValues)
            val phoneValues = ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                put(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                put(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            }
            context.contentResolver.insert(ContactsContract.Data.CONTENT_URI, phoneValues)
            buildJsonObject { put("name", name); put("number", number) }
        }.fold(
            onSuccess = { DeviceToolResult.success(context.getString(R.string.tool_contacts_add_success, name, number), it) },
            onFailure = {
                DeviceToolResult.error(
                    "CONTACT_ADD_FAILED",
                    it.message ?: context.getString(R.string.tool_contacts_add_failed)
                )
            }
        )
    }

    private fun smsSend(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "sms.send",
            title = context.getString(R.string.tool_sms_send_title),
            description = context.getString(R.string.tool_sms_send_desc),
            capability = AiCapability.SMS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "number" to stringParam(context.getString(R.string.tool_param_recipient_number)),
                    "message" to stringParam(context.getString(R.string.tool_param_sms_message))
                ),
                required = listOf("number", "message")
            )
        )
    ) { args, _ ->
        val number = args.optString("number")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "number"))
        val message = args.optString("message")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "message"))
        runCatching { system.sendSms(number, message) }.fold(
            onSuccess = {
                DeviceToolResult.success(
                    context.getString(R.string.tool_sms_send_success, number),
                    buildJsonObject { put("number", number); put("sent", true) }
                )
            },
            onFailure = {
                DeviceToolResult.error("SMS_FAILED", it.message ?: context.getString(R.string.tool_sms_send_failed))
            }
        )
    }

    private fun smsSearch(context: Context, system: SystemDataSource) = DeviceTool(
        spec = DeviceToolSpec(
            name = "sms.search",
            title = context.getString(R.string.tool_sms_search_title),
            description = context.getString(R.string.tool_sms_search_desc),
            capability = AiCapability.SMS,
            risk = DeviceToolRisk.READ,
            inputSchema = objectSchema(
                mapOf(
                    "address" to stringParam(context.getString(R.string.tool_param_filter_by_number)),
                    "keyword" to stringParam(context.getString(R.string.tool_param_filter_by_keyword)),
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit_20_50),
                        default = 20,
                        maximum = 50
                    )
                )
            )
        )
    ) { args, _ ->
        val address = args.optString("address")?.trim().orEmpty()
        val keyword = args.optString("keyword")?.trim().orEmpty()
        val limit = (args["limit"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()?.coerceIn(1, 50) ?: 20
        if (!system.hasPermission(Manifest.permission.READ_SMS)) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_REQUIRED",
                context.getString(R.string.tool_sms_search_permission_required)
            )
        }
        val items = system.recentSms(limit * 3)
            .filter { entry -> address.isEmpty() || entry.address.contains(address, ignoreCase = true) }
            .filter { entry -> keyword.isEmpty() || entry.body.contains(keyword, ignoreCase = true) }
            .take(limit)
        if (items.isEmpty()) {
            return@DeviceTool DeviceToolResult.success(
                context.getString(R.string.tool_sms_search_empty),
                buildJsonObject { put("items", buildJsonArray { }) }
            )
        }
        val text = items.joinToString("\n") { entry ->
            val dir = if (entry.type == android.provider.Telephony.Sms.MESSAGE_TYPE_INBOX) {
                context.getString(R.string.tool_sms_direction_inbox)
            } else {
                context.getString(R.string.tool_sms_direction_outbox)
            }
            val time = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(entry.date))
            "[$time] $dir ${entry.address}: ${entry.body}"
        }
        DeviceToolResult.success(
            context.getString(R.string.tool_sms_search_success, items.size, text),
            buildJsonObject {
                put("items", buildJsonArray {
                    items.forEach { entry ->
                        add(buildJsonObject {
                            put("id", entry.id)
                            put("address", entry.address)
                            put("body", entry.body)
                            put("date", entry.date)
                            put("read", entry.read)
                            put("type", entry.type)
                        })
                    }
                })
            }
        )
    }

    private fun locationGet(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "location.get",
            title = context.getString(R.string.tool_location_get_title),
            description = context.getString(R.string.tool_location_get_desc),
            capability = AiCapability.LOCATION,
            inputSchema = objectSchema(
                mapOf(
                    "desiredAccuracy" to stringParam(context.getString(R.string.tool_param_accuracy_options)),
                    "maxAgeMs" to intParam(
                        context.getString(R.string.tool_param_max_age_ms),
                        minimum = 0,
                        maximum = 600000
                    ),
                    "maxAge" to intParam(
                        context.getString(R.string.tool_param_max_age_alias),
                        minimum = 0,
                        maximum = 600000
                    ),
                    "precise" to buildJsonObject {
                        put("type", "boolean")
                        put("description", context.getString(R.string.tool_param_allow_precise))
                    },
                    "timeoutMs" to intParam(
                        context.getString(R.string.tool_param_timeout_ms),
                        default = 15000,
                        minimum = 1000,
                        maximum = 60000
                    )
                )
            )
        )
    ) { args, _ ->
        val fine = has(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = has(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        // 主 App 必须先自己有定位权限，才会去请求插件：插件只是数据源，不替代本机授权
        if (!fine && !coarse) {
            return@DeviceTool DeviceToolResult.error(
                "LOCATION_PERMISSION_REQUIRED",
                context.getString(R.string.tool_location_permission_required)
            )
        }
        LocationToolState.begin()
        try {
        val desiredAccuracy = args.optString("desiredAccuracy")?.trim()?.lowercase()
        val wantsPrecise = when (desiredAccuracy) {
            "coarse" -> false
            "precise", "balanced" -> true
            else -> args.optBoolean("precise", true)
        }
        val allowPrecise = wantsPrecise && fine
        val explicitMaxAgeMs = (args.optLong("maxAgeMs") ?: args.optLong("maxAge"))?.takeIf { it >= 0L }
        val effectiveMaxAgeMs = explicitMaxAgeMs ?: DEFAULT_LOCATION_CACHE_MAX_AGE_MS
        val timeoutMs = args.optInt("timeoutMs", 15_000).coerceIn(1_000, 60_000).toLong()
        val providerOrder = when {
            allowPrecise && desiredAccuracy != "balanced" -> listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            else -> listOf(
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
        }
        val location = try {
            withTimeout(timeoutMs) {
                locationRequestMutex.withLock {
                    captureLocation(context, timeoutMs, providerOrder, effectiveMaxAgeMs)
                }
            }
        } catch (e: TimeoutCancellationException) {
            // 即便是 maxAge=0，也把「秒内刚拿到的 provider 点」当结果返回，不硬报超时
            anyCachedLocation(context, providerOrder)?.takeIf { it.isAcceptableFix(explicitMaxAgeMs) }
                ?: return@DeviceTool DeviceToolResult.error(
                    "LOCATION_TIMEOUT",
                    context.getString(R.string.tool_location_timeout)
                )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            anyCachedLocation(context, providerOrder)?.takeIf { it.isAcceptableFix(explicitMaxAgeMs) }
                ?: return@DeviceTool DeviceToolResult.error(
                    "LOCATION_UNAVAILABLE",
                    e.message ?: context.getString(R.string.tool_location_unavailable)
                )
        }
        // 坐标精度按权限决定（没 FINE 就只能给公里级），是否算「精确定位」按实际精度判断
        val hasPrecisePermission = allowPrecise && fine
        val lat = if (hasPrecisePermission) location.latitude else (location.latitude * 100).roundToInt() / 100.0
        val lon = if (hasPrecisePermission) location.longitude else (location.longitude * 100).roundToInt() / 100.0
        val isPrecise = hasPrecisePermission && location.accuracy <= PRECISE_ACCURACY_METERS
        val ageMs = (System.currentTimeMillis() - location.time).coerceAtLeast(0L)
        val stale = ageMs > STALE_FIX_MAX_AGE_MS
        val data = buildJsonObject {
            put("lat", lat)
            put("lon", lon)
            put("accuracyMeters", if (hasPrecisePermission) location.accuracy.toDouble() else maxOf(location.accuracy.toDouble(), 1000.0))
            if (hasPrecisePermission && location.hasAltitude()) put("altitudeMeters", location.altitude)
            if (hasPrecisePermission && location.hasSpeed()) put("speedMps", location.speed.toDouble())
            if (hasPrecisePermission && location.hasBearing()) put("headingDeg", location.bearing.toDouble())
            put("timestamp", Instant.ofEpochMilli(location.time).toString())
            put("ageSeconds", ageMs / 1000)
            put("isStale", stale)
            put("isPrecise", isPrecise)
            put("source", location.provider ?: "unknown")
        }
        val staleTag = if (stale) context.getString(R.string.tool_location_stale_tag, ageMs / 1000) else ""
        DeviceToolResult.success(
            context.getString(
                R.string.tool_location_success,
                "%.4f".format(lat),
                "%.4f".format(lon),
                staleTag
            ),
            data
        )
        } finally {
            LocationToolState.end()
        }
    }

    private const val DEFAULT_LOCATION_CACHE_MAX_AGE_MS = 15L * 60 * 1000
    private const val STALE_FIX_MAX_AGE_MS = 2L * 60 * 1000
    private const val LOCATION_CACHE_PREFS = "clickey_location_cache"
    private const val REFRESH_MAX_AGE_MS = 15L * 60 * 1000
    // 网络定位要等服务端往返，给 5 秒窗口；仍不够时由插件链路补齐
    private const val NETWORK_SLICE_MS = 5_000L
    private const val PASSIVE_SLICE_MS = 2_000L
    // precise 时 GPS 首段的等待上限，超过就先去拿一个网络点
    private const val GPS_FIRST_SLICE_MS = 6_000L
    // 低于这个精度才对外宣称是精确定位（高德网络点通常 50-60m，不该被标成 precise）
    private const val PRECISE_ACCURACY_METERS = 50f
    // 插件调用预算：高德一次网络定位实测 5-10 秒，给到 9 秒，超时即回落系统链路
    private const val PLUGIN_TIMEOUT_MS = 9_000L
    // 主动请求得到的点允许的年龄下限：覆盖 getCurrentLocation 返回刚算出的点、以及服务端一次往返的耗时
    private const val ACTIVE_FIX_TOLERANCE_MS = 60_000L

    /**
     * 按 provider 特性分配等待时间：网络点失败时多半是几秒内就没有结果，
     * GPS 冷启动（尤其室内重定位）往往要十几到几十秒，所以把剩余预算主要留给 GPS，
     * 只为后面的 passive 预留很短一截。
     */
    private fun sliceFor(provider: String, remaining: Long, rest: Int): Long {
        if (rest <= 0) return remaining
        return when (provider) {
            LocationManager.NETWORK_PROVIDER -> minOf(remaining, NETWORK_SLICE_MS)
            // GPS 首段封顶 6 秒：室内等不到星，占满预算会把后面的网络兜底挤掉
            LocationManager.GPS_PROVIDER -> minOf(remaining - PASSIVE_SLICE_MS * rest, GPS_FIRST_SLICE_MS)
            else -> remaining / (rest + 1)
        }.coerceIn(1_000L, remaining)
    }

    private fun Location.isFreshFix(maxAgeMs: Long?): Boolean {
        val ageMs = System.currentTimeMillis() - time
        return ageMs >= 0 && (maxAgeMs == null || ageMs <= maxAgeMs)
    }

    /**
     * 主动请求返回的定位：只要不是明显过期的历史点就接受。
     * maxAgeMs = 0（要求强制重新定位）时，getCurrentLocation 返回的新点也带几百毫秒到数秒年龄，
     * 不能按 <= 0 卡死，否则必然超时；下限取 ACTIVE_FIX_TOLERANCE_MS，兼顾服务端往返延迟。
     */
    private fun Location.isAcceptableFix(maxAgeMs: Long?): Boolean {
        val ageMs = System.currentTimeMillis() - time
        val limit = if (maxAgeMs == null) Long.MAX_VALUE else maxOf(maxAgeMs, ACTIVE_FIX_TOLERANCE_MS)
        return ageMs in 0..limit
    }

    private fun saveCachedLocation(context: Context, location: Location) {
        runCatching {
            context.getSharedPreferences(LOCATION_CACHE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("lat", location.latitude.toString())
                .putString("lon", location.longitude.toString())
                .putFloat("accuracy", location.accuracy)
                .putLong("time", location.time)
                .putString("provider", location.provider ?: "unknown")
                .putBoolean("has_alt", location.hasAltitude())
                .putFloat("alt", if (location.hasAltitude()) location.altitude.toFloat() else 0f)
                .putBoolean("has_speed", location.hasSpeed())
                .putFloat("speed", if (location.hasSpeed()) location.speed else 0f)
                .putBoolean("has_bearing", location.hasBearing())
                .putFloat("bearing", if (location.hasBearing()) location.bearing else 0f)
                .apply()
        }
    }

    private fun cachedLocation(context: Context): Location? = runCatching {
        val p = context.getSharedPreferences(LOCATION_CACHE_PREFS, Context.MODE_PRIVATE)
        val time = p.getLong("time", 0L)
        if (time <= 0L) return null
        val lat = p.getString("lat", null)?.toDoubleOrNull() ?: return null
        val lon = p.getString("lon", null)?.toDoubleOrNull() ?: return null
        Location(p.getString("provider", "cached") ?: "cached").apply {
            latitude = lat
            longitude = lon
            accuracy = p.getFloat("accuracy", 0f)
            this.time = time
            if (p.getBoolean("has_alt", false)) altitude = p.getFloat("alt", 0f).toDouble()
            if (p.getBoolean("has_speed", false)) speed = p.getFloat("speed", 0f)
            if (p.getBoolean("has_bearing", false)) bearing = p.getFloat("bearing", 0f)
        }
    }.getOrNull()

    private fun anyCachedLocation(context: Context, providerOrder: List<String>): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val enabled = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val preferred = providerOrder.filter { it in enabled }.ifEmpty { enabled }.distinct()
        val all = preferred.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        } + listOfNotNull(cachedLocation(context))
        return all.maxByOrNull { it.time }
    }

    /**
     * 定位源插件（独立 APK）给出的点。未配置、未安装、签名不符或插件未就绪时一律返回 null，
     * 由调用方继续走系统链路或缓存，不打断任何既有行为。
     */
    private suspend fun pluginLocation(context: Context): Location? {
        val settings = runCatching { SettingsRepository(context).currentSettings() }.getOrNull() ?: return null
        val pkg = settings.locationPluginPackage
        if (pkg.isBlank()) return null
        val result = withContext(Dispatchers.IO) {
            LocationPluginClient.locate(context, pkg, settings.locationPluginSignature, PLUGIN_TIMEOUT_MS)
        }
        val fix = (result as? LocationPluginClient.LocateResult.Ok)?.fix ?: return null
        return LocationPluginClient.toLocation(fix, pkg)
    }

    suspend fun refreshLocationCache(context: Context, timeoutMs: Long = 20_000L): Location? {
        val fine = has(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = has(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        // 主 App 必须先自己有定位权限，才会向插件取位置
        if (!fine && !coarse) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val enabled = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val order = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).filter { it in enabled }.ifEmpty { enabled }
        if (order.isEmpty()) {
            return pluginLocation(context)?.also { saveCachedLocation(context, it) }
        }
        LocationToolState.begin()
        try {
            // 装了定位插件就优先用插件的网络定位（一次服务端往返，通常 1-3 秒），
            // 插件未配置/未就绪/失败时才回落到系统 provider 与缓存
            pluginLocation(context)?.let { fix ->
                saveCachedLocation(context, fix)
                return fix
            }
            val cached = anyCachedLocation(context, order)
            if (cached != null && cached.isFreshFix(REFRESH_MAX_AGE_MS)) {
                saveCachedLocation(context, cached)
                return cached
            }
            val fix = runCatching {
                withTimeout(timeoutMs) {
                    locationRequestMutex.withLock {
                        captureLocation(
                            context,
                            (timeoutMs - 5_000L).coerceAtLeast(8_000L),
                            order,
                            REFRESH_MAX_AGE_MS
                        )
                    }
                }
            }.getOrNull()
            val result = fix ?: cached
            result?.let { saveCachedLocation(context, it) }
            return result
        } finally {
            LocationToolState.end()
        }
    }

    private suspend fun captureLocation(
        context: Context,
        timeoutMs: Long,
        providerOrder: List<String>,
        maxAgeMs: Long?
    ): Location {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val enabled = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val preferred = providerOrder.filter { it in enabled }.ifEmpty { enabled }.distinct()
        if (preferred.isEmpty()) {
            throw IllegalStateException(
                "LOCATION_UNAVAILABLE: " + context.getString(R.string.tool_location_service_disabled)
            )
        }
        val cached = (
            preferred.mapNotNull { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() } +
                listOfNotNull(cachedLocation(context))
            )
            .filter { it.isFreshFix(maxAgeMs) }
            .maxByOrNull { it.time }
        if (cached != null) return cached

        // 插件优先：插件自己完成 GPS + 网络融合，失败再走系统 provider
        pluginLocation(context)?.let { fix ->
            saveCachedLocation(context, fix)
            return fix
        }

        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastError: Throwable? = null
        preferred.forEachIndexed { index, provider ->
            if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) return@forEachIndexed
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return@forEachIndexed
            val left = preferred.drop(index + 1).count {
                runCatching { lm.isProviderEnabled(it) }.getOrDefault(false)
            }
            val slice = sliceFor(provider, remaining, left)
            try {
                val fresh = requestCurrentLocation(context, lm, provider, slice, maxAgeMs)
                saveCachedLocation(context, fresh)
                return fresh
            } catch (e: TimeoutCancellationException) {
                lastError = e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        pluginLocation(context)?.let { fix ->
            saveCachedLocation(context, fix)
            return fix
        }
        throw lastError ?: IllegalStateException("LOCATION_UNAVAILABLE: no fix")
    }

    private suspend fun requestCurrentLocation(
        context: Context,
        lm: LocationManager,
        provider: String,
        timeoutMs: Long,
        maxAgeMs: Long?
    ): Location = withTimeout(timeoutMs.coerceAtLeast(1L)) {
        suspendCancellableCoroutine<Location> { cont ->
            var activeListener: LocationListener? = null
            var updatesStarted = false
            val signal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) CancellationSignal() else null
            fun cleanup() {
                activeListener?.let { listener ->
                    runCatching { lm.removeUpdates(listener) }
                    activeListener = null
                }
                signal?.let { runCatching { it.cancel() } }
            }
            fun startUpdates() {
                if (updatesStarted || !cont.isActive) return
                updatesStarted = true
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        if (!cont.isActive) return
                        if (!location.isAcceptableFix(maxAgeMs)) return
                        cleanup()
                        cont.resume(location)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                    override fun onProviderEnabled(provider: String) = Unit
                    override fun onProviderDisabled(provider: String) = Unit
                }
                activeListener = listener
                try {
                    lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
            cont.invokeOnCancellation { cleanup() }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && signal != null) {
                    lm.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { location ->
                        if (!cont.isActive) return@getCurrentLocation
                        if (location != null && location.isAcceptableFix(maxAgeMs)) {
                            cleanup()
                            cont.resume(location)
                        } else {
                            startUpdates()
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val last = runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                    if (last != null && last.isFreshFix(maxAgeMs)) {
                        cont.resume(last)
                    } else {
                        startUpdates()
                    }
                }
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    private fun cameraList(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "camera.list",
            title = context.getString(R.string.tool_camera_list_title),
            description = context.getString(R.string.tool_camera_list_desc),
            capability = AiCapability.CAMERA,
            inputSchema = emptyObjectSchema()
        )
    ) { _, _ ->
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val devices = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList()).mapNotNull { id ->
            val ch = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: return@mapNotNull null
            val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_FRONT -> "front"
                CameraCharacteristics.LENS_FACING_BACK -> "back"
                else -> "external"
            }
            buildJsonObject {
                put("id", id)
                put("facing", facing)
            }
        }
        val arr = JsonArray(devices)
        DeviceToolResult.success(
            context.getString(R.string.tool_camera_list_success, devices.size),
            buildJsonObject { put("devices", arr) }
        )
    }

    private fun cameraSnap(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "camera.snap",
            title = context.getString(R.string.tool_camera_snap_title),
            description = context.getString(R.string.tool_camera_snap_desc),
            capability = AiCapability.CAMERA,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "facing" to stringParam(context.getString(R.string.tool_param_facing)),
                    "maxWidth" to intParam(
                        context.getString(R.string.tool_param_max_width),
                        default = 1600,
                        minimum = 240,
                        maximum = 4096
                    ),
                    "quality" to intParam(
                        context.getString(R.string.tool_param_jpeg_quality),
                        default = 85,
                        minimum = 10,
                        maximum = 100
                    )
                )
            )
        )
    ) { args, _ ->
        if (!has(context, Manifest.permission.CAMERA)) {
            return@DeviceTool DeviceToolResult.error(
                "CAMERA_PERMISSION_REQUIRED",
                context.getString(R.string.tool_camera_permission_required)
            )
        }
        val facing = args.optString("facing") ?: "back"
        val maxWidth = args.optInt("maxWidth", 1600).coerceIn(240, 4096)
        val quality = args.optInt("quality", 85).coerceIn(10, 100)
        cameraMutex.withLock {
            val temp = File(context.cacheDir, "oc_snap_${System.currentTimeMillis()}.jpg")
            try {
                val outcome: DeviceToolResult = withTimeoutOrNull(30_000L) {
                    val provider = awaitProvider(context)
                    val owner = withContext(Dispatchers.Main) { NodeCameraLifecycleOwner().apply { start() } }
                    val selector = facingSelector(facing)
                    if (!provider.hasCamera(selector)) {
                        withContext(Dispatchers.Main) { owner.destroy() }
                        return@withTimeoutOrNull DeviceToolResult.error(
                            "CAMERA_NOT_FOUND",
                            context.getString(R.string.tool_camera_not_found)
                        )
                    }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                    val error = withContext(Dispatchers.Main) {
                        suspendCancellableCoroutine<String?> { cont ->
                            runCatching {
                                provider.unbindAll()
                                provider.bindToLifecycle(owner, selector, capture)
                            }.onFailure { err ->
                                if (cont.isActive) {
                                    cont.resume(err.message ?: context.getString(R.string.tool_camera_bind_failed))
                                }
                            }.onSuccess {
                                val options = ImageCapture.OutputFileOptions.Builder(temp).build()
                                capture.takePicture(options, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                    override fun onError(exception: ImageCaptureException) {
                                        if (cont.isActive) {
                                            cont.resume(exception.message ?: context.getString(R.string.tool_camera_snap_failed))
                                        }
                                    }
                                })
                            }
                        }
                    }
                    runCatching { withContext(Dispatchers.Main) { provider.unbindAll(); owner.destroy() } }
                    if (error != null) return@withTimeoutOrNull DeviceToolResult.error("CAMERA_SNAP_FAILED", error)
                    withContext(Dispatchers.Default) {
                        val decoded = BitmapFactory.decodeFile(temp.absolutePath)
                            ?: return@withContext DeviceToolResult.error(
                                "CAMERA_SNAP_FAILED",
                                context.getString(R.string.tool_camera_decode_failed)
                            )
                        val oriented = applyExifRotation(temp, decoded)
                        val scaled = if (oriented.width > maxWidth) {
                            val h = (oriented.height * (maxWidth.toFloat() / oriented.width)).roundToInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(oriented, maxWidth, h, true)
                        } else oriented
                        val baos = java.io.ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                        val bytes = baos.toByteArray()
                        val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        val w = scaled.width
                        val h = scaled.height
                        if (scaled !== oriented) scaled.recycle()
                        if (oriented !== decoded) oriented.recycle()
                        decoded.recycle()
                        DeviceToolResult.success(
                            context.getString(R.string.tool_camera_snap_success, w, h),
                            buildJsonObject {
                                put("format", "jpg")
                                put("base64", b64)
                                put("width", w)
                                put("height", h)
                            }
                        )
                    }
                } ?: DeviceToolResult.error("CAMERA_TIMEOUT", context.getString(R.string.tool_camera_snap_timeout))
                outcome
            } finally {
                temp.delete()
            }
        }
    }

    private fun applyExifRotation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching { ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    @SuppressLint("MissingPermission", "RestrictedApi")
    private fun cameraClip(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "camera.clip",
            title = context.getString(R.string.tool_camera_clip_title),
            description = context.getString(R.string.tool_camera_clip_desc),
            capability = AiCapability.CAMERA,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "facing" to stringParam(context.getString(R.string.tool_param_facing)),
                    "durationMs" to intParam(
                        context.getString(R.string.tool_param_record_duration_ms),
                        default = 3000,
                        minimum = 200,
                        maximum = 15000
                    ),
                    "includeAudio" to buildJsonObject {
                        put("type", "boolean")
                        put("description", context.getString(R.string.tool_param_include_audio))
                    }
                )
            )
        )
    ) { args, _ ->
        if (!has(context, Manifest.permission.CAMERA)) {
            return@DeviceTool DeviceToolResult.error(
                "CAMERA_PERMISSION_REQUIRED",
                context.getString(R.string.tool_camera_permission_required)
            )
        }
        val facing = args.optString("facing") ?: "back"
        val durationMs = args.optInt("durationMs", 3000).coerceIn(200, 15_000)
        val includeAudio = args.optBoolean("includeAudio", true) && has(context, Manifest.permission.RECORD_AUDIO)
        val result = cameraMutex.withLock {
            withTimeoutOrNull(durationMs + 15_000L) {
                val provider = awaitProvider(context)
                val owner = withContext(Dispatchers.Main) { NodeCameraLifecycleOwner().apply { start() } }
                val selector = facingSelector(facing)
                if (!provider.hasCamera(selector)) {
                    withContext(Dispatchers.Main) { owner.destroy() }
                    return@withTimeoutOrNull DeviceToolResult.error(
                        "CAMERA_NOT_FOUND",
                        context.getString(R.string.tool_camera_not_found)
                    )
                }
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.LOWEST, FallbackStrategy.lowerQualityOrHigherThan(Quality.LOWEST)))
                    .build()
                val videoCapture = VideoCapture.withOutput(recorder)
                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider { request ->
                        val texture = android.graphics.SurfaceTexture(0)
                        texture.setDefaultBufferSize(640, 480)
                        val surface = android.view.Surface(texture)
                        request.provideSurface(surface, ContextCompat.getMainExecutor(context)) {
                            surface.release()
                            texture.release()
                        }
                    }
                }
                val temp = File(context.cacheDir, "oc_clip_${System.currentTimeMillis()}.mp4")
                try {
                    withContext(Dispatchers.Main) {
                        provider.unbindAll()
                        provider.bindToLifecycle(owner, selector, preview, videoCapture)
                    }
                    val finalRes = withContext(Dispatchers.Main) {
                        suspendCancellableCoroutine<DeviceToolResult> { cont ->
                            val options = FileOutputOptions.Builder(temp).build()
                            var recording: Recording? = null
                            val pending = videoCapture.output.prepareRecording(context, options)
                            val prepared = if (includeAudio) pending.withAudioEnabled() else pending
                            recording = prepared.start(ContextCompat.getMainExecutor(context)) { event ->
                                if (event is VideoRecordEvent.Finalize) {
                                    if (!cont.isActive) return@start
                                    if (event.hasError()) {
                                        cont.resume(
                                            DeviceToolResult.error(
                                                "CAMERA_CLIP_FAILED",
                                                context.getString(R.string.tool_camera_clip_failed_code, event.error)
                                            )
                                        )
                                    } else {
                                        val bytes = runCatching { temp.readBytes() }.getOrNull()
                                        if (bytes == null || bytes.isEmpty()) {
                                            cont.resume(
                                                DeviceToolResult.error(
                                                    "CAMERA_CLIP_FAILED",
                                                    context.getString(R.string.tool_camera_clip_empty)
                                                )
                                            )
                                        } else if (bytes.size > 6 * 1024 * 1024) {
                                            cont.resume(
                                                DeviceToolResult.error(
                                                    "PAYLOAD_TOO_LARGE",
                                                    context.getString(R.string.tool_camera_clip_too_large)
                                                )
                                            )
                                        } else {
                                            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                            cont.resume(
                                                DeviceToolResult.success(
                                                    context.getString(R.string.tool_camera_clip_success, bytes.size / 1024),
                                                    buildJsonObject {
                                                        put("format", "mp4")
                                                        put("base64", b64)
                                                        put("durationMs", durationMs)
                                                        put("hasAudio", includeAudio)
                                                    }
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                            // 到时自动停止
                            Handler(Looper.getMainLooper()).postDelayed({
                                runCatching { recording?.stop() }
                            }, durationMs.toLong() + 200L)
                        }
                    }
                    finalRes
                } catch (e: Throwable) {
                    DeviceToolResult.error("CAMERA_CLIP_FAILED", e.message ?: context.getString(R.string.tool_camera_clip_failed))
                } finally {
                    runCatching { withContext(Dispatchers.Main) { provider.unbindAll(); owner.destroy() } }
                    temp.delete()
                }
            } ?: DeviceToolResult.error("CAMERA_TIMEOUT", context.getString(R.string.tool_camera_clip_timeout))
        }
        result
    }

    private fun notificationsActions(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "notifications.actions",
            title = context.getString(R.string.tool_notif_actions_title),
            description = context.getString(R.string.tool_notif_actions_desc),
            capability = AiCapability.NOTIFICATIONS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "key" to stringParam(context.getString(R.string.tool_param_notification_key)),
                    "action" to stringParam(context.getString(R.string.tool_param_notification_action)),
                    "replyText" to stringParam(context.getString(R.string.tool_param_reply_text))
                ),
                required = listOf("key", "action")
            )
        )
    ) { args, _ ->
        val key = args.optString("key")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "key"))
        val action = args.optString("action")?.lowercase()
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "action"))
        val ok = when (action) {
            "open" -> NotificationMonitorService.open(key)
            "dismiss" -> {
                NotificationMonitorService.dismiss(key)
                true
            }
            "reply" -> {
                val text = args.optString("replyText")
                    ?: return@DeviceTool DeviceToolResult.error(
                        "INVALID_ARGS",
                        context.getString(R.string.tool_notif_reply_text_required)
                    )
                NotificationMonitorService.reply(context, key, text)
            }
            else -> return@DeviceTool DeviceToolResult.error(
                "INVALID_ARGS",
                context.getString(R.string.tool_notif_invalid_action)
            )
        }
        if (!ok) {
            DeviceToolResult.error("NOTIFICATION_ACTION_FAILED", context.getString(R.string.tool_notif_action_failed))
        } else {
            DeviceToolResult.success(
                context.getString(R.string.tool_notif_action_success, action),
                buildJsonObject { put("ok", true); put("key", key); put("action", action) }
            )
        }
    }

    private fun systemNotify(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "system.notify",
            title = context.getString(R.string.tool_system_notify_title),
            description = context.getString(R.string.tool_system_notify_desc),
            capability = AiCapability.NOTIFICATIONS,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "title" to stringParam(context.getString(R.string.tool_param_notification_title)),
                    "body" to stringParam(context.getString(R.string.tool_param_notification_body)),
                    "text" to stringParam(context.getString(R.string.tool_param_notification_text))
                ),
                required = listOf("title")
            )
        )
    ) { args, _ ->
        val title = args.optString("title")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "title"))
        val text = args.optString("body") ?: args.optString("text")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.tool_error_missing_arg, "body"))
        if (Build.VERSION.SDK_INT >= 33 && !has(context, Manifest.permission.POST_NOTIFICATIONS)) {
            return@DeviceTool DeviceToolResult.error(
                "PERMISSION_REQUIRED",
                context.getString(R.string.tool_notify_permission_required)
            )
        }
        val channelId = "openclaw_node"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "OpenClaw", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
        }
        val id = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notif) }.fold(
            onSuccess = {
                DeviceToolResult.success(
                    context.getString(R.string.tool_system_notify_success),
                    buildJsonObject { put("id", id) }
                )
            },
            onFailure = {
                DeviceToolResult.error("NOTIFY_FAILED", it.message ?: context.getString(R.string.tool_system_notify_failed))
            }
        )
    }

    private fun photosLatest(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "photos.latest",
            title = context.getString(R.string.tool_photos_latest_title),
            description = context.getString(R.string.tool_photos_latest_desc),
            capability = AiCapability.PHOTOS,
            inputSchema = objectSchema(
                mapOf(
                    "limit" to intParam(
                        context.getString(R.string.tool_param_result_limit),
                        default = 10,
                        minimum = 1,
                        maximum = 50
                    )
                )
            )
        )
    ) { args, _ ->
        val limit = args.optInt("limit", 10).coerceIn(1, 50)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE
        )
        val items = buildJsonArray {
            runCatching {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${MediaStore.Images.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    var count = 0
                    while (cursor.moveToNext() && count < limit) {
                        val id = cursor.getLong(0)
                        add(buildJsonObject {
                            put("id", id)
                            put("name", cursor.getString(1) ?: "")
                            put("dateTakenMs", cursor.getLong(2))
                            put("dateAddedSec", cursor.getLong(3))
                            put("width", cursor.getInt(4))
                            put("height", cursor.getInt(5))
                            put("sizeBytes", cursor.getLong(6))
                        })
                        count++
                    }
                }
            }
        }
        DeviceToolResult.success(
            context.getString(R.string.tool_photos_latest_success, items.size),
            buildJsonObject { put("photos", items) }
        )
    }

    private fun personalItems(context: Context, db: AppDatabase) = DeviceTool(
        spec = DeviceToolSpec(
            name = "personal.items",
            title = context.getString(R.string.tool_personal_items_title),
            description = context.getString(R.string.tool_personal_items_desc),
            capability = AiCapability.PERSONAL,
            inputSchema = objectSchema(
                mapOf(
                    "type" to stringParam(context.getString(R.string.tool_param_personal_type)),
                    "limit" to intParam(
                        context.getString(R.string.tool_param_per_type_limit),
                        default = 20,
                        minimum = 1,
                        maximum = 100
                    )
                )
            )
        )
    ) { args, _ ->
        val type = args.optString("type")?.trim()?.lowercase() ?: "all"
        val limit = args.optInt("limit", 20).coerceIn(1, 100)
        withContext(Dispatchers.IO) {
            val todos = if (type == "all" || type == "todo") db.todoDao().pending(limit) else emptyList()
            val notes = if (type == "all" || type == "note") db.noteDao().recent(limit) else emptyList()
            val timerRunning = TimerState.running.value
            val timerRemaining = TimerState.remainingSeconds.value
            val timerLabel = TimerState.label.value
            val timerFinished = TimerState.finished.value

            val todoArr = buildJsonArray {
                todos.forEach { t ->
                    add(buildJsonObject {
                        put("id", t.id)
                        put("text", t.text)
                        put("done", t.done)
                        put("createdAt", t.createdAt)
                    })
                }
            }
            val noteArr = buildJsonArray {
                notes.forEach { n ->
                    add(buildJsonObject {
                        put("id", n.id)
                        put("content", n.content)
                        put("createdAt", n.createdAt)
                        put("updatedAt", n.updatedAt)
                    })
                }
            }
            val timerObj = buildJsonObject {
                put("running", timerRunning)
                put("remainingSeconds", timerRemaining)
                put("label", timerLabel)
                put("finished", timerFinished)
                if (timerRemaining > 0) put("formatted", TimerState.format(timerRemaining))
            }

            val summary = buildString {
                if (todos.isNotEmpty()) append(context.getString(R.string.tool_personal_summary_todos, todos.size))
                if (notes.isNotEmpty()) append(context.getString(R.string.tool_personal_summary_notes, notes.size))
                if (timerRunning) {
                    append(
                        context.getString(
                            R.string.tool_personal_summary_timer_running,
                            TimerState.format(timerRemaining),
                            timerLabel
                        )
                    )
                } else if (timerFinished) {
                    append(context.getString(R.string.tool_personal_summary_timer_done, timerLabel))
                }
                if (isEmpty()) append(context.getString(R.string.tool_personal_summary_empty))
            }
            DeviceToolResult.success(summary, buildJsonObject {
                if (todos.isNotEmpty()) put("todos", todoArr)
                if (notes.isNotEmpty()) put("notes", noteArr)
                if (type == "all" || type == "timer") put("timer", timerObj)
            })
        }
    }
}
