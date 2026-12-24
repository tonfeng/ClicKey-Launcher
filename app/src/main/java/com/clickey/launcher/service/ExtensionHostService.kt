package com.clickey.launcher.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.clickey.launcher.ClicKeyApp
import com.clickey.launcher.R

/**
 * 扩展后台实例保活前台服务：仅在有扩展实例运行时驻留，通知栏提供强制停止入口。
 */
class ExtensionHostService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.core_ext_host_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.core_ext_host_channel_desc)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? ClicKeyApp
        when (intent?.action) {
            ACTION_STOP_ALL -> {
                app?.extensionInstanceManager?.stopAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_ONE -> {
                val alias = intent.getStringExtra(EXTRA_ALIAS).orEmpty()
                if (alias.isNotBlank()) {
                    app?.extensionInstanceManager?.stop(alias, getString(R.string.core_ext_stopped_from_notification))
                }
            }
        }
        val active = app?.extensionInstanceManager?.instances?.value
            ?.values?.filter { it.isActive }.orEmpty()
        val items = if (active.isEmpty()) {
            listOf("ext" to getString(R.string.core_stopping))
        } else {
            active.map { it.alias to it.statusLabel }
        }
        val notif = buildNotification(items, active.size)
        val fgStarted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.isSuccess
        if (!fgStarted || active.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(items: List<Pair<String, String>>, count: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopAllIntent = PendingIntent.getService(
            this, 10,
            Intent(this, ExtensionHostService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.core_ext_host_running_title, count))
            .setContentText(items.joinToString(" · ") { "/${it.first} ${it.second}" }.take(120))
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    items.joinToString("\n") { "/${it.first}  ${it.second}" }
                )
            )
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(0, getString(R.string.core_stop_all), stopAllIntent)
        if (count == 1) {
            val singleStop = PendingIntent.getService(
                this, 11,
                Intent(this, ExtensionHostService::class.java)
                    .setAction(ACTION_STOP_ONE)
                    .putExtra(EXTRA_ALIAS, items.first().first),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, getString(R.string.core_stop_one, items.first().first), singleStop)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "extension_host"
        private const val NOTIF_ID = 1003
        const val ACTION_SYNC = "com.clickey.launcher.ext.SYNC"
        const val ACTION_STOP_ALL = "com.clickey.launcher.ext.STOP_ALL"
        const val ACTION_STOP_ONE = "com.clickey.launcher.ext.STOP_ONE"
        const val EXTRA_ALIAS = "alias"

        fun sync(context: Context) {
            val intent = Intent(context, ExtensionHostService::class.java).setAction(ACTION_SYNC)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        /** 服务已驻留时仅刷新通知内容，避免重复 startForegroundService 竞态。 */
        fun updateIfRunning(context: Context) {
            runCatching {
                context.startService(Intent(context, ExtensionHostService::class.java).setAction(ACTION_SYNC))
            }
        }
    }
}
