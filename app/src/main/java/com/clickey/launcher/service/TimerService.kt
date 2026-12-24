package com.clickey.launcher.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

object TimerState {
    private val _remainingSeconds = MutableStateFlow(0L)
    val remainingSeconds: StateFlow<Long> = _remainingSeconds

    private val _totalSeconds = MutableStateFlow(0L)
    val totalSeconds: StateFlow<Long> = _totalSeconds

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _label = MutableStateFlow("")
    val label: StateFlow<String> = _label

    private val _finished = MutableStateFlow(false)
    val finished: StateFlow<Boolean> = _finished

    internal fun update(remaining: Long, total: Long, isRunning: Boolean, label: String) {
        _remainingSeconds.value = remaining
        _totalSeconds.value = total
        _running.value = isRunning
        _label.value = label
        if (isRunning || total == 0L) _finished.value = false
    }

    internal fun markFinished(label: String) {
        _remainingSeconds.value = 0L
        _running.value = false
        _label.value = label
        _finished.value = true
    }

    fun acknowledgeFinished() {
        _finished.value = false
    }

    fun format(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s)
        else String.format(Locale.getDefault(), "%02d:%02d", m, s)
    }
}

class TimerService : Service() {
    private val scope = CoroutineScope(Dispatchers.Default)
    private var timerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val seconds = intent.getLongExtra(EXTRA_SECONDS, 60L).coerceAtLeast(1L)
                val label = intent.getStringExtra(EXTRA_LABEL).orEmpty()
                startForeground(NOTIF_ID, buildNotification(TimerState.format(seconds), label))
                startCountdown(seconds, label)
            }
            ACTION_STOP -> stopTimer()
        }
        return START_NOT_STICKY
    }

    private fun startCountdown(seconds: Long, label: String) {
        timerJob?.cancel()
        TimerState.update(seconds, seconds, true, label)
        val endAt = System.currentTimeMillis() + seconds * 1000L
        timerJob = scope.launch {
            while (true) {
                val remaining = ((endAt - System.currentTimeMillis()) + 999) / 1000
                if (remaining <= 0) break
                TimerState.update(remaining, seconds, true, label)
                runCatching {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(NOTIF_ID, buildNotification(TimerState.format(remaining), label))
                }
                delay(1000L)
            }
            TimerState.markFinished(label)
            notifyFinished(label)
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
            stopSelf()
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        TimerState.update(0L, 0L, false, "")
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        stopSelf()
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_TIMER, "Timer", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Timer alerts", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun buildNotification(timeText: String, label: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TimerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_TIMER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (label.isBlank()) "Timer $timeText" else "$label · $timeText")
            .setContentText("Countdown running")
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    private fun notifyFinished(label: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Timer finished")
            .setContentText(label.ifBlank { "Countdown complete" })
            .setContentIntent(openIntent)
            .setSound(sound)
            .setAutoCancel(true)
            .build()
        nm.notify(DONE_NOTIF_ID, notif)
        val vibrator = getSystemService(Vibrator::class.java)
        vibrator?.vibrate(VibrationEffect.createOneShot(500L, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun onDestroy() {
        timerJob?.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.clickey.launcher.timer.START"
        const val ACTION_STOP = "com.clickey.launcher.timer.STOP"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_LABEL = "label"
        private const val CHANNEL_TIMER = "timer"
        private const val CHANNEL_DONE = "timer_done"
        private const val NOTIF_ID = 1001
        private const val DONE_NOTIF_ID = 1002

        fun start(context: Context, seconds: Long, label: String = "") {
            val intent = Intent(context, TimerService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SECONDS, seconds)
                .putExtra(EXTRA_LABEL, label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TimerService::class.java).setAction(ACTION_STOP))
        }
    }
}
