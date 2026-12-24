package com.clickey.launcher.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.clickey.launcher.R
import com.clickey.launcher.tool.PermissionDeviceTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 后台定位刷新服务：以 location 类型前台服务常驻，每 15 分钟刷新一次定位缓存。
 * 前台通知为常驻通知，不会被自身的通知监听服务收集，因此不会转发到通知通道。
 */
class LocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null
    private var refreshJob: Job? = null
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.svc_location_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.svc_location_channel_desc)
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasLocationPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notif = buildNotification(getString(R.string.svc_location_state_fetching))
        val fgStarted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.isSuccess
        if (!fgStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (loopJob?.isActive != true) {
            loopJob = scope.launch { refreshLoop() }
        } else if (intent?.action == ACTION_FORCE_REFRESH) {
            refreshNow()
        }
        return START_STICKY
    }

    /** 通知上的「强制更新」：立即刷一次，正在刷新时不重复发起 */
    private fun refreshNow() {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch { refreshOnce() }
    }

    private suspend fun refreshLoop() {
        while (currentCoroutineContext().isActive) {
            if (!hasLocationPermission(this)) {
                stopSelf()
                return
            }
            refreshOnce()
            delay(INTERVAL_MS)
        }
    }

    private suspend fun refreshOnce() {
        updateNotification(getString(R.string.svc_location_state_fetching))
        val fix = runCatching {
            PermissionDeviceTools.refreshLocationCache(this, timeoutMs = REFRESH_BUDGET_MS)
        }.getOrNull()
        updateNotification(describe(fix))
    }

    /**
     * 刷新结果分三种：拿到新定位、只有旧缓存、完全拿不到。
     * 取不到新定位时刷新逻辑会回落到缓存，不能把缓存说成「已更新」，
     * 否则界面会长时间停在同一个旧时间上。
     */
    private fun describe(fix: android.location.Location?): String {
        if (fix == null) {
            return getString(R.string.svc_location_state_unavailable, timeFmt.format(Date()))
        }
        val ageMs = (System.currentTimeMillis() - fix.time).coerceAtLeast(0L)
        val at = timeFmt.format(Date(fix.time))
        val plugin = pluginLabel(fix.provider)
        return if (ageMs <= FRESH_FIX_MS) {
            if (plugin != null) {
                getString(R.string.svc_location_state_plugin_updated, plugin, at)
            } else {
                getString(R.string.svc_location_state_updated, at)
            }
        } else {
            val source = if (plugin != null) {
                getString(R.string.svc_location_cache_source_plugin, plugin)
            } else {
                getString(R.string.svc_location_cache_source)
            }
            getString(R.string.svc_location_state_cached, source, at, formatAge(ageMs))
        }
    }

    /** provider 形如 `plugin:<包名>` 时返回插件的显示名；系统定位返回 null。 */
    private fun pluginLabel(provider: String?): String? {
        if (provider?.startsWith(PROVIDER_PLUGIN_PREFIX) != true) return null
        val pkg = provider.removePrefix(PROVIDER_PLUGIN_PREFIX)
        return runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    private fun formatAge(ageMs: Long): String = when {
        ageMs < 60L * 60 * 1000 ->
            getString(R.string.svc_location_age_minutes, (ageMs / 60_000L).coerceAtLeast(1))
        ageMs < 24L * 60 * 60 * 1000 -> getString(R.string.svc_location_age_hours, ageMs / (60L * 60 * 1000))
        else -> getString(R.string.svc_location_age_days, ageMs / (24L * 60 * 60 * 1000))
    }

    private fun updateNotification(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val refreshIntent = PendingIntent.getService(
            this, 1,
            Intent(this, LocationService::class.java).setAction(ACTION_FORCE_REFRESH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_clickey)
            .setContentTitle(getString(R.string.svc_location_channel_name))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(0, getString(R.string.svc_location_action_force_refresh), refreshIntent)
            .build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "location_refresh"
        private const val NOTIF_ID = 1004
        /** 插件定位时 provider 记成 plugin:<包名>，通知里要显示具体是哪个插件 */
        private const val PROVIDER_PLUGIN_PREFIX = "plugin:"
        private const val INTERVAL_MS = 15L * 60 * 1000
        /** 超过这个年龄的点就不算这次刷新拿到的定位 */
        private const val FRESH_FIX_MS = 2L * 60 * 1000
        /** 后台刷新可以慢慢等（每 15 分钟一次），给 GPS 冷启动留足时间 */
        private const val REFRESH_BUDGET_MS = 45_000L
        private const val ACTION_FORCE_REFRESH = "com.clickey.launcher.action.LOCATION_FORCE_REFRESH"

        @Volatile
        private var running = false

        private fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** 根据定位能力开关与系统权限启动或停止服务；已处于目标状态时不做处理。 */
        fun sync(context: Context, enabled: Boolean) {
            if (enabled && hasLocationPermission(context)) {
                if (running) return
                runCatching {
                    val intent = Intent(context, LocationService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                }
            } else if (running) {
                context.stopService(Intent(context, LocationService::class.java))
            }
        }
    }
}
