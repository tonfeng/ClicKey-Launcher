package com.clickey.launcher.service

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ActiveNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val canReply: Boolean,
    val count: Int = 1,
    val messages: List<String> = emptyList(),
    val keys: List<String> = listOf(key)
)

object NotificationState {
    private val _notifications = MutableStateFlow<List<ActiveNotification>>(emptyList())
    val notifications: StateFlow<List<ActiveNotification>> = _notifications

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    internal fun update(list: List<ActiveNotification>) {
        _notifications.value = list
    }

    internal fun setConnected(value: Boolean) {
        _connected.value = value
    }
}

class NotificationMonitorService : NotificationListenerService() {

    private var refreshThread: HandlerThread? = null
    private var refreshHandler: Handler? = null
    private val appLabelCache = mutableMapOf<String, String>()

    override fun onCreate() {
        super.onCreate()
        val thread = HandlerThread("notif-refresh", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        refreshThread = thread
        refreshHandler = Handler(thread.looper) {
            if (it.what == MSG_REFRESH) {
                refresh()
                true
            } else false
        }
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        refreshHandler?.removeCallbacksAndMessages(null)
        refreshThread?.quitSafely()
        refreshHandler = null
        refreshThread = null
        NotificationState.setConnected(false)
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationState.setConnected(true)
        scheduleRefresh()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationState.setConnected(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        scheduleRefresh()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        scheduleRefresh()
    }

    private fun scheduleRefresh() {
        val handler = refreshHandler ?: return
        handler.removeMessages(MSG_REFRESH)
        handler.sendEmptyMessage(MSG_REFRESH)
    }

    private fun refresh() {
        val raw = runCatching { activeNotifications }.getOrNull().orEmpty()
            .filter { sbn ->
                sbn.packageName != packageName &&
                    !sbn.isOngoing &&
                    (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) == 0 &&
                    (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
            }
        val grouped = raw
            .groupBy { conversationKey(it) }
            .values
            .mapNotNull { group -> toActiveNotification(group.sortedByDescending { it.postTime }) }
            .sortedByDescending { it.postTime }
            .take(MAX_CACHED)
        NotificationState.update(grouped)
    }

    private fun appLabel(pkg: String): String = appLabelCache.getOrPut(pkg) {
        runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    private fun toActiveNotification(group: List<StatusBarNotification>): ActiveNotification? {
        val sbn = group.first()
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val styleMessages = group
            .sortedBy { it.postTime }
            .flatMap { item ->
                NotificationCompat.MessagingStyle
                    .extractMessagingStyleFromNotification(item.notification)
                    ?.messages
                    ?.mapNotNull { msg ->
                        val body = msg.text?.toString().orEmpty()
                        @Suppress("DEPRECATION")
                        val sender = msg.sender?.toString().orEmpty()
                        if (body.isBlank()) null else if (sender.isNotBlank() && sender != title) "$sender: $body" else body
                    }
                    .orEmpty()
            }
            .distinct()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: styleMessages.lastOrNull()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val appLabel = appLabel(sbn.packageName)
        val count = if (styleMessages.isNotEmpty()) maxOf(group.size, styleMessages.size) else group.size
        return ActiveNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            title = title,
            text = text,
            postTime = sbn.postTime,
            canReply = findReplyAction(sbn.notification) != null,
            count = count,
            messages = if (styleMessages.size > 1) styleMessages.takeLast(6) else emptyList(),
            keys = group.map { it.key }
        )
    }

    private fun findByKey(key: String): StatusBarNotification? {
        val service = instance ?: return null
        return runCatching {
            service.activeNotifications.firstOrNull { it.key == key }
        }.getOrNull()
    }

    companion object {
        private const val MAX_CACHED = 20
        private const val MSG_REFRESH = 1

        @Volatile
        private var instance: NotificationMonitorService? = null

        private fun conversationKey(sbn: StatusBarNotification): String {
            val notification = sbn.notification
            val shortcut = notification.shortcutId
            if (!shortcut.isNullOrBlank()) return "${sbn.packageName}|shortcut:$shortcut"
            if (sbn.isAppGroup) return "${sbn.packageName}|group:${sbn.groupKey}"
            val hasMessaging = runCatching {
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) != null
            }.getOrDefault(false)
            if (hasMessaging) {
                val convTitle = notification.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty()
                if (convTitle.isNotBlank()) return "${sbn.packageName}|conv:$convTitle"
            }
            return "${sbn.packageName}|key:${sbn.key}"
        }

        fun isEnabled(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        fun openSettings(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun open(key: String): Boolean {
            val service = instance ?: return false
            val sbn = service.findByKey(key) ?: return false
            val convKey = conversationKey(sbn)
            val candidates = runCatching {
                service.activeNotifications
                    .filter { conversationKey(it) == convKey }
                    .sortedByDescending { it.postTime }
            }.getOrDefault(listOf(sbn))

            for (candidate in candidates) {
                val pi = candidate.notification.contentIntent ?: continue
                val sent = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val options = android.app.ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                            .toBundle()
                        pi.send(service, 0, null, null, null, null, options)
                    } else {
                        pi.send()
                    }
                    true
                }.getOrDefault(false)
                if (sent) return true
            }
            val launchIntent = runCatching {
                service.packageManager.getLaunchIntentForPackage(sbn.packageName)
            }.getOrNull() ?: return false
            return runCatching {
                service.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }

        fun dismiss(key: String) {
            instance?.cancelNotification(key)
        }

        fun dismissKeys(keys: List<String>) {
            val service = instance ?: return
            keys.forEach { key -> runCatching { service.cancelNotification(key) } }
        }

        fun dismissSmsNotification(context: Context, address: String, body: String) {
            val defaultPkg = android.provider.Telephony.Sms.getDefaultSmsPackage(context) ?: return
            val digits = address.filter { it.isDigit() }.takeLast(8)
            val snippet = body.trim().take(15)
            val keys = NotificationState.notifications.value
                .asSequence()
                .filter { it.packageName == defaultPkg }
                .filter { n ->
                    (snippet.length >= 4 && n.text.contains(snippet)) ||
                        (digits.length >= 5 && n.title.filter { it.isDigit() }.takeLast(8) == digits)
                }
                .flatMap { it.keys }
                .toList()
            if (keys.isNotEmpty()) dismissKeys(keys)
        }

        fun dismissConversation(packageName: String, title: String) {
            val service = instance ?: return
            runCatching {
                service.activeNotifications
                    .filter {
                        it.packageName == packageName &&
                            it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty() == title
                    }
                    .forEach { service.cancelNotification(it.key) }
            }
        }

        fun reply(context: Context, key: String, message: String): Boolean {
            if (message.isBlank()) return false
            val sbn = instance?.findByKey(key) ?: return false
            val action = findReplyAction(sbn.notification) ?: return false
            val remoteInputs = action.remoteInputs ?: return false
            val results = Bundle()
            remoteInputs.forEach { results.putCharSequence(it.resultKey, message.trim()) }
            val replyIntent = Intent()
            android.app.RemoteInput.addResultsToIntent(remoteInputs, replyIntent, results)
            return runCatching {
                action.actionIntent.send(context, 0, replyIntent)
                true
            }.getOrDefault(false)
        }

        private fun findReplyAction(notification: Notification): Notification.Action? =
            notification.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
    }
}
