package com.clickey.launcher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.OcSessionNotice
import com.clickey.launcher.data.CalEvent
import com.clickey.launcher.data.TodoEntity
import com.clickey.launcher.service.ActiveNotification
import com.clickey.launcher.service.TimerService
import com.clickey.launcher.service.TimerState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NotificationsScreen(
    state: LauncherUiState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onReplySend: (String, String) -> Unit,
    onReplyingChange: (String?) -> Unit,
    onOpenSettings: () -> Unit
) {
    val notifications = state.notifications
    ModuleScaffold(title = "Notifications (${notifications.size})", onBack = onBack) {
        when {
            !state.notificationAccessGranted -> {
                Column(modifier = Modifier.fillMaxSize().padding(top = 24.dp)) {
                    Text("尚未开启通知监听权限", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    MinimalButton("去开启通知监听", onOpenSettings)
                }
            }
            notifications.isEmpty() -> {
                Text(
                    text = "当前没有活动通知",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp)
                )
            }
            else -> {
                val groupedNotifications = remember(notifications) {
                    notifications.groupBy { it.packageName }.values.flatten()
                }
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(groupedNotifications, key = { _, it -> it.key }) { index, notif ->
                        val sameAppNext = groupedNotifications.getOrNull(index + 1)?.packageName == notif.packageName
                        NotificationCard(
                            notif = notif,
                            replying = state.replyingNotificationKey == notif.key,
                            showContext = true,
                            bottomSpacing = if (sameAppNext) 0.dp else 10.dp,
                            onOpen = { onOpen(notif.key) },
                            onReplyClick = { onReplyingChange(notif.key) },
                            onReplySend = { text -> onReplySend(notif.key, text) },
                            onDismiss = { onDismiss(notif.key) }
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }
}

sealed interface DrawerItem {
    val id: String

    data class Notif(
        val notif: ActiveNotification,
        val groupTotalCount: Int,
        val groupSize: Int
    ) : DrawerItem {
        override val id: String get() = "notif_${notif.key}"
    }

    data class OcUpdate(
        val notice: OcSessionNotice,
        val groupSize: Int = 1
    ) : DrawerItem {
        override val id: String get() = "oc_update_${notice.sessionKey}"
    }

    data class Timer(val seconds: Long, val label: String) : DrawerItem {
        override val id: String get() = "timer"
    }

    data class Event(val event: CalEvent) : DrawerItem {
        override val id: String get() = "event_${event.id}"
    }

    data class Todo(val todo: TodoEntity) : DrawerItem {
        override val id: String get() = "todo_${todo.id}"
    }
}

fun buildDrawerItems(
    notifications: List<ActiveNotification>,
    timerRunning: Boolean,
    timerSeconds: Long,
    timerLabel: String,
    upcomingEvents: List<CalEvent>,
    todos: List<TodoEntity>,
    ocNotices: List<OcSessionNotice> = emptyList()
): Pair<DrawerItem?, List<DrawerItem>> {
    val appGroups = notifications.groupBy { it.packageName }.values.toList()
    val notifItems = appGroups.map { group ->
        DrawerItem.Notif(group.first(), group.sumOf { it.count }, group.size)
    }
    val ocItems = ocNotices.map { DrawerItem.OcUpdate(it) }
    val pendingTodos = todos.filter { !it.done }
    val main: DrawerItem = when {
        notifItems.isNotEmpty() -> notifItems.first()
        ocItems.isNotEmpty() -> ocItems.first().copy(groupSize = ocItems.size)
        timerRunning -> DrawerItem.Timer(timerSeconds, timerLabel)
        upcomingEvents.isNotEmpty() -> DrawerItem.Event(upcomingEvents.first())
        pendingTodos.isNotEmpty() -> DrawerItem.Todo(pendingTodos.first())
        else -> return null to emptyList()
    }
    val secondary = buildList {
        if (main is DrawerItem.Notif) {
            addAll(notifItems.filter { it.notif.packageName != main.notif.packageName })
        } else {
            addAll(notifItems)
        }
        addAll(ocItems.filter { it.id != main.id })
        addAll(upcomingEvents.map { DrawerItem.Event(it) }.filter { it != main })
        addAll(pendingTodos.map { DrawerItem.Todo(it) }.filter { it != main })
    }
    return main to secondary
}

fun buildCollapsedDrawerSummary(secondary: List<DrawerItem>): Pair<List<DrawerItem>, String> {
    val ocItems = secondary.filterIsInstance<DrawerItem.OcUpdate>()
    val firstOc = ocItems.firstOrNull()
    val groupedOc = firstOc?.copy(groupSize = ocItems.sumOf { it.groupSize.coerceAtLeast(1) })
    val collapsed = secondary.mapNotNull { item ->
        when {
            item !is DrawerItem.OcUpdate -> item
            item.id == firstOc?.id -> groupedOc
            else -> null
        }
    }
    // 按自然优先级取前两条（通知 > OpenClaw > 日历 > 待办）；
    // 若日历没能进入这两条，则用第二条替换为日历，保证日历可见
    val compactRows = collapsed.take(2).toMutableList()
    if (compactRows.none { it is DrawerItem.Event }) {
        collapsed.firstOrNull { it is DrawerItem.Event }?.let { firstEvent ->
            if (compactRows.size >= 2) compactRows[1] = firstEvent else compactRows.add(firstEvent)
        }
    }
    val folded = collapsed.filter { item -> compactRows.none { it.id == item.id } }
    val todoCount = folded.count { it is DrawerItem.Todo }
    val otherCount = folded.size - todoCount
    val footer = if (folded.isEmpty()) {
        "共 ${collapsed.size + 1} 项 · 上滑展开"
    } else {
        buildString {
            append("还有 ")
            if (otherCount > 0) {
                append(otherCount).append(" 项")
                if (todoCount > 0) append("和 ")
            }
            if (todoCount > 0) append(todoCount).append(" 条待办")
            append(" · 上滑展开")
        }
    }
    return compactRows to footer
}

private fun formatEventDayTime(ts: Long): String {
    val now = java.util.Calendar.getInstance()
    val target = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val dayLabel = when (target.get(java.util.Calendar.DAY_OF_YEAR) - now.get(java.util.Calendar.DAY_OF_YEAR)) {
        0 -> "今天"
        1 -> "明天"
        else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(ts))
    }
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
    return "$dayLabel $time"
}

@Composable
fun DrawerItemCard(
    item: DrawerItem,
    expanded: Boolean,
    replying: Boolean,
    onOpenNotification: (String) -> Unit,
    onReplyingChange: (String?) -> Unit,
    onReplySend: (String, String) -> Unit,
    onDismissNotification: (String) -> Unit,
    onDismissAppNotifications: (String) -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenTodos: () -> Unit,
    onToggleTodo: (Long, Boolean) -> Unit,
    onStopTimer: () -> Unit,
    onOpenOcSession: (String) -> Unit = {},
    onDismissOcSession: (String?) -> Unit = {},
    onSendOcMessage: (String, String) -> Unit = { _, _ -> },
    replyingOcSessionKey: String? = null,
    onReplyingOcChange: (String?) -> Unit = {},
    modifier: Modifier = Modifier,
    bottomSpacing: Dp = if (expanded) 10.dp else 0.dp,
    tightNext: Boolean = false,
    tightPrev: Boolean = false,
    onExpandDrawer: (() -> Unit)? = null
) {
    when (item) {
        is DrawerItem.Notif -> NotificationCard(
            notif = if (expanded) item.notif else item.notif.copy(count = item.groupTotalCount),
            replying = replying,
            showContext = expanded,
            bottomSpacing = bottomSpacing,
            onExpandGroup = if (!expanded && item.groupSize > 1) onExpandDrawer else null,
            onExpandDrawer = if (!expanded) onExpandDrawer else null,
            onOpen = { onOpenNotification(item.notif.key) },
            onReplyClick = { onReplyingChange(item.notif.key) },
            onReplySend = { text -> onReplySend(item.notif.key, text) },
            onDismiss = if (!expanded && item.groupSize > 1) ({ onDismissAppNotifications(item.notif.packageName) })
                else ({ onDismissNotification(item.notif.key) }),
            onDismissAll = if (item.groupSize > 1 && !tightNext) {
                { onDismissAppNotifications(item.notif.packageName) }
            } else null,
            modifier = modifier
        )
        is DrawerItem.OcUpdate -> {
            // 系统提示类消息本地化：模型回退 / 技能自学习
            val localizedText = item.notice.text
                .replace(Regex("↪️\\s*Model\\s*Fallback:"), "模型回退:")
                .replace(Regex("💾\\s*Learned:"), "已学习:")
                .replace(Regex("Model switched\\s+from.*", RegexOption.IGNORE_CASE), "模型回退")
                .replace(Regex("Model Fallback\\s+cleared:.*", RegexOption.IGNORE_CASE), "模型已恢复")
            val isReplying = replyingOcSessionKey == item.notice.sessionKey
            InfoDrawerCard(
            header = if (!expanded && item.groupSize > 1) {
                "OpenClaw · ${item.groupSize} 条会话更新"
            } else {
                "OpenClaw · 会话更新"
            },
            showHeader = !tightPrev,
            title = item.notice.title,
            subtitle = localizedText,
            titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
            titleFontSize = 12.sp,
            subtitleColor = if (item.notice.isUserMessage) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onBackground,
            subtitleFontSize = 13.sp,
            subtitleMaxLines = 2,
            titleTrailing = if (item.notice.modelFallback) {
                {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "模型回退",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            } else null,
            actions = buildList {
                if (!tightNext && !isReplying) add("打开会话" to { onOpenOcSession(item.notice.sessionKey) })
                if (!isReplying) add("快捷回复" to { onReplyingOcChange(item.notice.sessionKey) })
            },
            endActions = buildList {
                if (!isReplying) {
                    val groupClear = !expanded && item.groupSize > 1
                    add(
                        (if (groupClear) "全部清除" else "清除") to {
                            onDismissOcSession(if (groupClear) null else item.notice.sessionKey)
                        }
                    )
                }
            },
            bottomContent = if (isReplying) {
                {
                    OcQuickReplyInput(
                        sessionKey = item.notice.sessionKey,
                        onSend = { text ->
                            onSendOcMessage(item.notice.sessionKey, text)
                            onReplyingOcChange(null)
                        },
                        onDismiss = { onReplyingOcChange(null) }
                    )
                }
            } else null,
            onClick = { if (!isReplying) onOpenOcSession(item.notice.sessionKey) },
            bottomSpacing = bottomSpacing,
            modifier = modifier
            )
        }
        is DrawerItem.Timer -> InfoDrawerCard(
            header = "计时器",
            title = TimerState.format(item.seconds),
            subtitle = item.label.ifBlank { "正在计时" },
            actions = listOf("停止" to onStopTimer),
            onClick = onStopTimer,
            bottomSpacing = bottomSpacing,
            modifier = modifier
        )
        is DrawerItem.Event -> InfoDrawerCard(
            header = "日历 · ${formatEventDayTime(item.event.start)}",
            title = item.event.title.ifBlank { "(无标题日程)" },
            subtitle = null,
            actions = listOf("打开日历" to onOpenCalendar),
            onClick = onOpenCalendar,
            bottomSpacing = bottomSpacing,
            modifier = modifier
        )
        is DrawerItem.Todo -> InfoDrawerCard(
            header = "待办 #${item.todo.id}",
            title = item.todo.text,
            subtitle = null,
            actions = buildList {
                add("完成" to { onToggleTodo(item.todo.id, true) })
                if (!tightNext) add("全部待办" to onOpenTodos)
            },
            onClick = onOpenTodos,
            bottomSpacing = bottomSpacing,
            modifier = modifier
        )
    }
}

@Composable
private fun InfoDrawerCard(
    header: String,
    title: String,
    subtitle: String?,
    actions: List<Pair<String, () -> Unit>>,
    onClick: () -> Unit,
    bottomSpacing: Dp,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    titleColor: Color = MaterialTheme.colorScheme.onBackground,
    titleFontSize: TextUnit = 13.sp,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    subtitleFontSize: TextUnit = 12.sp,
    subtitleMaxLines: Int = 1,
    actionsEndAligned: Boolean = false,
    endActions: List<Pair<String, () -> Unit>> = emptyList(),
    bottomContent: @Composable (() -> Unit)? = null,
    titleTrailing: @Composable (() -> Unit)? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.fillMaxWidth().padding(bottom = bottomSpacing)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = if (showHeader) 6.dp else 4.dp)) {
            Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
                if (showHeader) {
                    Text(header, fontSize = 11.sp, lineHeight = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(1.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        fontSize = titleFontSize,
                        lineHeight = (titleFontSize.value + 3).sp,
                        fontWeight = FontWeight.Medium,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    titleTrailing?.invoke()
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        fontSize = subtitleFontSize,
                        lineHeight = (subtitleFontSize.value + 4).sp,
                        color = subtitleColor,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(1.dp))
            if (actions.isNotEmpty() || endActions.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    actions.forEachIndexed { index, (label, action) ->
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clickable(onClick = action)
                                .padding(end = if (index < actions.lastIndex) 16.dp else 0.dp, top = 2.dp, bottom = 2.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    endActions.forEachIndexed { index, (label, action) ->
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clickable(onClick = action)
                                .padding(start = if (index == 0 && actions.isNotEmpty()) 16.dp else 0.dp, top = 2.dp, bottom = 2.dp)
                        )
                    }
                }
            }
            bottomContent?.invoke()
        }
    }
}

@Composable
private fun OcQuickReplyInput(
    sessionKey: String,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(50)
        runCatching { focusRequester.requestFocus() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 1.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
            placeholder = { Text("回复…", fontSize = 11.sp) },
            textStyle = TextStyle(fontSize = 12.sp),
            singleLine = true,
            shape = RoundedCornerShape(0.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = { if (text.isNotBlank()) onSend(text.trim()) }
            )
        )
        Text(
            text = "发送",
            fontSize = 11.sp,
            color = if (text.isNotBlank()) MaterialTheme.colorScheme.onBackground
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier
                .clickable(enabled = text.isNotBlank()) { onSend(text.trim()) }
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun CompactDrawerItemRow(
    item: DrawerItem,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    when (item) {
        is DrawerItem.Notif -> CompactNotificationRow(
            notif = item.notif.copy(count = item.groupTotalCount),
            onClick = onClick,
            modifier = modifier
        )
        is DrawerItem.Event -> CompactSummaryRow(
            summary = "日历 · ${formatEventDayTime(item.event.start)} · ${item.event.title}",
            modifier = modifier.then(clickModifier)
        )
        is DrawerItem.Todo -> CompactSummaryRow(
            summary = "待办 #${item.todo.id} · ${item.todo.text}",
            modifier = modifier.then(clickModifier)
        )
        is DrawerItem.OcUpdate -> CompactSummaryRow(
            summary = if (item.groupSize > 1) {
                "OpenClaw · ${item.groupSize} 条会话更新 · ${item.notice.title}: ${item.notice.text}"
            } else {
                "OpenClaw · ${item.notice.title}: ${item.notice.text}"
            },
            modifier = modifier.then(clickModifier)
        )
        is DrawerItem.Timer -> CompactSummaryRow(
            summary = "计时器 · ${TimerState.format(item.seconds)} ${item.label}",
            modifier = modifier.then(clickModifier)
        )
    }
}

@Composable
private fun CompactSummaryRow(
    summary: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = summary,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun CompactNotificationRow(
    notif: ActiveNotification,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val timeText = remember(notif.postTime) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(notif.postTime))
    }
    val summary = buildString {
        append(notif.appLabel)
        if (notif.count > 1) append(" (${notif.count})")
        if (notif.title.isNotBlank()) append(" · ").append(notif.title)
        if (notif.text.isNotBlank()) append(": ").append(notif.text)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = summary,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = timeText,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun NotificationPermissionCard(
    onEnable: () -> Unit,
    onIgnore: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = "ClicKey · 系统通知",
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "开启通知授权",
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "允许 ClicKey 读取通知，用于在首页聚合短信、应用提醒与未读状态；也可直接在 CLI 输入 /notify。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                MinimalButton(
                    text = "忽略",
                    onClick = onIgnore,
                    outlined = true,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
                MinimalButton(
                    text = "开启",
                    onClick = onEnable,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun NotificationCard(
    notif: ActiveNotification,
    replying: Boolean,
    onOpen: () -> Unit,
    onReplyClick: () -> Unit,
    onReplySend: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    showContext: Boolean = false,
    bottomSpacing: Dp = 10.dp,
    onDismissAll: (() -> Unit)? = null,
    onExpandGroup: (() -> Unit)? = null,
    onExpandDrawer: (() -> Unit)? = null
) {
    var replyText by rememberSaveable(notif.key) { mutableStateOf("") }
    var contentExpanded by rememberSaveable(notif.key) { mutableStateOf(false) }
    var truncatedTitle by remember(notif.key) { mutableStateOf(false) }
    var truncatedLatest by remember(notif.key) { mutableStateOf(false) }
    var truncatedEarlier by remember(notif.key) { mutableStateOf(false) }
    val replyFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val timeText = remember(notif.postTime) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(notif.postTime))
    }

    LaunchedEffect(showContext) {
        if (!showContext) contentExpanded = false
    }

    val visibleMessages = remember(notif.messages, contentExpanded) {
        if (contentExpanded) notif.messages else notif.messages.takeLast(4)
    }
    val earlier = visibleMessages.dropLast(1)
    val latestLine = visibleMessages.lastOrNull() ?: notif.text
    val hasHiddenMessages = notif.messages.size > visibleMessages.size || (!showContext && earlier.isNotEmpty())
    val needsExpand = !contentExpanded &&
        (hasHiddenMessages || truncatedTitle || truncatedLatest || truncatedEarlier)

    LaunchedEffect(replying) {
        if (replying) {
            runCatching { replyFocus.requestFocus() }
            keyboard?.show()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(220, easing = FastOutSlowInEasing))
            .padding(bottom = bottomSpacing)
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = 10.dp,
                vertical = if (showContext) 8.dp else 6.dp
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        when {
                            onExpandGroup != null -> onExpandGroup()
                            needsExpand && onExpandDrawer != null -> onExpandDrawer()
                            needsExpand -> contentExpanded = true
                            else -> onOpen()
                        }
                    }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = notif.appLabel,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (notif.count > 1) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${notif.count} 条",
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = timeText,
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(1.dp))
                if (notif.title.isNotBlank()) {
                    Text(
                        text = notif.title,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = if (contentExpanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result ->
                            if (!contentExpanded) truncatedTitle = result.hasVisualOverflow
                        }
                    )
                }
                if (earlier.isNotEmpty()) {
                    AnimatedVisibility(
                        visible = showContext || contentExpanded,
                        enter = expandVertically(
                            animationSpec = tween(220, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(180)),
                        exit = shrinkVertically(
                            animationSpec = tween(180, easing = FastOutSlowInEasing)
                        ) + fadeOut(animationSpec = tween(120))
                    ) {
                        Column {
                            earlier.forEach { msg ->
                                Text(
                                    text = msg,
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (contentExpanded) Int.MAX_VALUE else 1,
                                    overflow = TextOverflow.Ellipsis,
                                    onTextLayout = { result ->
                                        if (!contentExpanded && result.hasVisualOverflow) truncatedEarlier = true
                                    },
                                    modifier = Modifier.padding(vertical = 1.dp)
                                )
                            }
                        }
                    }
                }
                if (latestLine.isNotBlank()) {
                    Text(
                        text = latestLine,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = if ((showContext || contentExpanded) && visibleMessages.isNotEmpty()) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (contentExpanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result ->
                            if (!contentExpanded) truncatedLatest = result.hasVisualOverflow
                        }
                    )
                }
            }
            Spacer(Modifier.height(if (showContext) 2.dp else 1.dp))
            if (replying) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = replyText,
                        onValueChange = { replyText = it },
                        modifier = Modifier.weight(1f).focusRequester(replyFocus),
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (replyText.isNotBlank()) {
                                    onReplySend(replyText)
                                    replyText = ""
                                    keyboard?.hide()
                                }
                            }
                        )
                    )
                    Text(
                        text = "发送",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .clickable {
                                if (replyText.isNotBlank()) {
                                    onReplySend(replyText)
                                    replyText = ""
                                    keyboard?.hide()
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "打开",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable(onClick = onOpen).padding(end = 16.dp, top = 2.dp, bottom = 2.dp)
                    )
                    if (notif.canReply) {
                        Text(
                            text = "快捷回复",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable(onClick = onReplyClick).padding(end = 16.dp, top = 2.dp, bottom = 2.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "清除",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable(onClick = onDismiss).padding(start = 8.dp, top = 2.dp, bottom = 2.dp)
                    )
                    if (onDismissAll != null) {
                        Text(
                            text = "全部清除",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable(onClick = onDismissAll).padding(start = 14.dp, top = 2.dp, bottom = 2.dp)
                        )
                    }
                }
            }
        }
    }
}
