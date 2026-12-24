package com.clickey.launcher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.cli.CliHistoryEntry
import com.clickey.launcher.cli.cliCommandBadge
import com.clickey.launcher.cli.nextHistoryPageSize
import com.clickey.launcher.NotificationDrawerState
import com.clickey.launcher.R
import com.clickey.launcher.data.AppInfo
import com.clickey.launcher.data.TodoEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset

@Composable
fun HomeDrawer(
    state: LauncherUiState,
    timerSeconds: Long,
    timerIsRunning: Boolean,
    timerLabel: String,
    todos: List<TodoEntity>,
    onLaunchApp: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onCallContact: (com.clickey.launcher.data.ContactInfo) -> Unit,
    onMoveSelection: (Int) -> Unit = { _ -> },
    onRequestContactsPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenNotification: (String) -> Unit,
    onDismissNotification: (String) -> Unit,
    onDismissAppNotification: (String) -> Unit,
    onReplyNotification: (String, String) -> Unit,
    onReplyingNotificationChange: (String?) -> Unit,
    onOpenNotifications: () -> Unit,
    onNotificationDrawerChange: (NotificationDrawerState) -> Unit,
    onTouchModeChange: (Boolean) -> Unit,
    onToggleTodo: (Long, Boolean) -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenTodos: () -> Unit,
    onStopTimer: () -> Unit,
    onOpenOcSession: (String) -> Unit = {},
    onDismissOcSession: (String?) -> Unit = {},
    onSendOcMessage: (String, String) -> Unit = { _, _ -> },
    replyingOcSessionKey: String? = null,
    onReplyingOcChange: (String?) -> Unit = {},
    onRequestNotificationAccess: () -> Unit,
    onDismissNotificationPrompt: () -> Unit,
    historyListState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    isLockedToBottom: Boolean = false,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val drawerListState = rememberLazyListState()
    val drawerOffset = remember { Animatable(0f) }
    val expandAnim = remember { Animatable(0f) }
    var collapsedCardHeightPx by remember { mutableIntStateOf(0) }
    var listTopInGesture by remember { mutableFloatStateOf(0f) }
    var listBottomInGesture by remember { mutableFloatStateOf(0f) }
    var preHiddenDrawer by rememberSaveable { mutableStateOf(NotificationDrawerState.COLLAPSED) }
    val collapseAtMs = remember { longArrayOf(0L) }

    val drawerState = state.notificationDrawer
    val cliHasContent = state.cliText.isNotEmpty()
    val effectiveDrawerState = if (cliHasContent && drawerState != NotificationDrawerState.HIDDEN)
        NotificationDrawerState.HIDDEN else drawerState
    val hidden = effectiveDrawerState == NotificationDrawerState.HIDDEN

    // expanded 由 list 滚动位置推导：item0 且 offset0（主卡在顶部）= 折叠；滚下去 = 展开
    val listAtTop by remember {
        derivedStateOf {
            drawerListState.firstVisibleItemIndex == 0 && drawerListState.firstVisibleItemScrollOffset == 0
        }
    }
    val expanded = !listAtTop && !hidden
    val hideAnim = remember { Animatable(if (hidden) 1f else 0f) }
    var drawerContentVisible by remember { mutableStateOf(!hidden) }
    val drawerRisePx = with(density) { 14.dp.toPx() }

    val expandDistancePx = with(density) { 96.dp.toPx() }
    val hideThresholdPx = with(density) { 110.dp.toPx() }
    val touchSlopPx = LocalViewConfiguration.current.touchSlop

    val (mainDrawerItem, secondaryDrawerItems) = remember(
        state.notifications, timerIsRunning, timerSeconds, timerLabel, state.upcomingEvents, todos, state.ocSessionNotices
    ) {
        buildDrawerItems(
            state.notifications, timerIsRunning, timerSeconds, timerLabel, state.upcomingEvents, todos, state.ocSessionNotices
        )
    }
    val showNotifPrompt = !state.notificationAccessGranted && !state.settings.notificationPromptDismissed
    val hasDrawerContent = mainDrawerItem != null || showNotifPrompt
    var autoHiddenEmpty by remember { mutableStateOf(false) }

    fun collapseToCard() {
        // 折叠由 list 回顶驱动
        scope.launch {
            drawerListState.animateScrollToItem(0)
        }
    }

    // 返回/主页键只改枚举还不够：expand 由列表位置推导，收到折叠请求后必须同步回顶
    LaunchedEffect(state.notificationDrawerCollapseRequest) {
        if (state.notificationDrawerCollapseRequest > 0L) {
            drawerListState.scrollToItem(0)
        }
    }

    LaunchedEffect(hasDrawerContent, state.notificationDrawer) {
        if (!hasDrawerContent) {
            autoHiddenEmpty = true
            if (state.notificationDrawer != NotificationDrawerState.HIDDEN) {
                onNotificationDrawerChange(NotificationDrawerState.HIDDEN)
            }
        } else if (autoHiddenEmpty && state.notificationDrawer == NotificationDrawerState.HIDDEN && state.cliText.isEmpty()) {
            autoHiddenEmpty = false
            onNotificationDrawerChange(NotificationDrawerState.COLLAPSED)
        } else if (state.notificationDrawer != NotificationDrawerState.HIDDEN) {
            autoHiddenEmpty = false
        }
    }

    LaunchedEffect(cliHasContent) {
        if (cliHasContent && state.notificationDrawer != NotificationDrawerState.HIDDEN) {
            preHiddenDrawer = NotificationDrawerState.COLLAPSED
            onNotificationDrawerChange(NotificationDrawerState.HIDDEN)
        }
    }

    LaunchedEffect(expanded) {
        if (expanded) {
            if (expandAnim.value < 1f) {
                expandAnim.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            }
        } else {
            // list 回顶（折叠）发生，记录时刻，供 HIDDEN 延迟判断
            collapseAtMs[0] = System.currentTimeMillis()
            if (drawerListState.firstVisibleItemIndex > 0 || drawerListState.firstVisibleItemScrollOffset > 0) {
                drawerListState.scrollToItem(0)
            }
            expandAnim.snapTo(0f)
        }
    }

    LaunchedEffect(effectiveDrawerState) {
        if (hidden) {
            // 下拉松手后直接在松开位置淡出，不再额外向下飞一段；淡出后移出组合，避免遮挡历史区点击
            hideAnim.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
            drawerContentVisible = false
        } else {
            drawerContentVisible = true
            launch { drawerOffset.animateTo(0f, tween(180, easing = FastOutSlowInEasing)) }
            launch { hideAnim.animateTo(0f, tween(180, easing = FastOutSlowInEasing)) }
        }
    }

    var historyVisibleCount by remember { mutableIntStateOf(nextHistoryPageSize(state.history, 0)) }
    var userExpandedHistory by remember { mutableStateOf(false) }
    val displayedHistory = remember(state.history, historyVisibleCount) {
        state.history
            .takeLast(historyVisibleCount.coerceAtMost(state.history.size))
            // 仅隐藏 notification-guard 提示，历史里已写入的旧行同样不再显示
            .filterNot { entry ->
                entry is CliHistoryEntry.Text &&
                    com.clickey.launcher.openclaw.isOpenClawGuardBlockedMessage(entry.text)
            }
    }
    val hiddenOlderCount = (state.history.size - displayedHistory.size).coerceAtLeast(0)

    LaunchedEffect(hidden) {
        if (hidden) {
            userExpandedHistory = false
            historyVisibleCount = nextHistoryPageSize(state.history, 0)
            // 抽屉收起时只有锁定在底部才自动滚到底部
            if (state.history.isNotEmpty() && isLockedToBottom) {
                withFrameNanos { }
                withFrameNanos { }
                val total = historyListState.layoutInfo.totalItemsCount
                if (total > 0) historyListState.scrollToItem(total - 1)
            }
        }
    }

    val lastEntryLineCount = (state.history.lastOrNull() as? CliHistoryEntry.Command)?.lines?.size ?: 0
    LaunchedEffect(state.history.size, lastEntryLineCount, state.executing) {
        if (state.history.isEmpty()) {
            userExpandedHistory = false
            historyVisibleCount = 0
            return@LaunchedEffect
        }
        if (!userExpandedHistory) {
            historyVisibleCount = nextHistoryPageSize(state.history, 0)
        }
        if (!historyListState.isScrollInProgress) {
            // 锁定在底部时等一帧让新内容布局完成，再用实际 item 总数定位最后一项
            if (isLockedToBottom && state.notificationDrawer == NotificationDrawerState.HIDDEN) {
                withFrameNanos { }
                val total = historyListState.layoutInfo.totalItemsCount
                if (total > 0) {
                    historyListState.scrollToItem(total - 1)
                }
            }
        }
    }

    val currentSearching by rememberUpdatedState(
        state.filteredApps.isNotEmpty() || state.filteredContacts.isNotEmpty() || state.contactsPermissionNeeded
    )
    val currentOnDrawerChange by rememberUpdatedState(onNotificationDrawerChange)

    val drawerPullConnection = remember {
        object : NestedScrollConnection {
            // list 自己滚动驱动折叠/展开，这里不拦截滚动
        }
    }

    // 手势读的状态：跟随 list 滚动位置（滚下去=EXPANDED，回顶=COLLAPSED），HIDDEN 优先级最高
    // 用 rememberUpdatedState 包装，手势 lambda 每次调用读最新值，避免捕获旧状态
    val hiddenUpdated by rememberUpdatedState(hidden)
    val listAtTopUpdated by rememberUpdatedState(listAtTop)
    val gestureDrawerState: () -> NotificationDrawerState = {
        if (hiddenUpdated) NotificationDrawerState.HIDDEN
        else if (!listAtTopUpdated) NotificationDrawerState.EXPANDED
        else NotificationDrawerState.COLLAPSED
    }

    val rootGestureCallbacks = remember(scope, touchSlopPx) {
        RootDrawerGestureCallbacks(
            drawerState = gestureDrawerState,
            listBounds = { listTopInGesture..listBottomInGesture },
            touchSlop = touchSlopPx,
            isSearching = { currentSearching },
            onDrawerChange = { currentOnDrawerChange(it) },
            onPreHiddenChange = { preHiddenDrawer = it },
            canHideAfterCollapse = {
                // 折叠（list 回顶）后 300ms 才允许下滑隐藏，避免折叠动作本身的滑动被误判
                System.currentTimeMillis() - collapseAtMs[0] > 300L
            }
        )
    }

    Column(
        modifier = modifier
            .nestedScroll(drawerPullConnection)
            .pointerInput(rootGestureCallbacks) {
                detectRootDrawerGestures(rootGestureCallbacks)
            }
    ) {
        header()

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onGloballyPositioned {
                    val bounds = it.boundsInParent()
                    listTopInGesture = bounds.top
                    listBottomInGesture = bounds.bottom
                }
                .then(
                    if (currentSearching) {
                        Modifier.pointerInput(state.filteredApps, state.filteredContacts) {
                            var accum = 0f
                            detectVerticalDragGestures(
                                onDragStart = { accum = 0f },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    accum += dragAmount
                                    val threshold = 60f
                                    while (accum <= -threshold) {
                                        onMoveSelection(-1)
                                        accum += threshold
                                    }
                                    while (accum >= threshold) {
                                        onMoveSelection(1)
                                        accum -= threshold
                                    }
                                }
                            )
                        }
                    } else Modifier
                )
        ) {
            if (state.filteredContacts.isNotEmpty() || state.contactsPermissionNeeded) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = false,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
                ) {
                    if (state.contactsPermissionNeeded) {
                        item(key = "contacts_perm") {
                            Text(
                                text = stringResource(R.string.ui_contacts_permission_hint),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onRequestContactsPermission)
                                    .padding(horizontal = 8.dp, vertical = 10.dp)
                            )
                        }
                    }
                    itemsIndexed(state.filteredContacts, key = { _, c -> "contact_${c.id}_${c.phoneNumber}" }) { index, contact ->
                        val selected = index == state.selectedIndex
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                                .clickable { onCallContact(contact) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (selected) "▸ " else "  ",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp
                            )
                            Text(
                                text = contact.name,
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = contact.phoneNumber,
                                fontFamily = JetBrainsMono,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else if (state.filteredApps.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = false,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
                ) {
                    items(state.filteredApps, key = { it.packageName }) { app: AppInfo ->
                        val selected = state.filteredApps.getOrNull(state.selectedIndex)?.packageName == app.packageName
                        val fav = state.settings.favorites.contains(app.packageName)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                                .clickable { onLaunchApp(app.packageName) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (selected) "▸ " else "  ",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp
                            )
                            Text(
                                text = app.label,
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (fav) {
                                Text("*", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else {
                if (!expanded) {
                    CliHistoryPane(
                        state = state,
                        hidden = hidden,
                        hideAnim = hideAnim,
                        drawerRisePx = drawerRisePx,
                        hasDrawerContent = hasDrawerContent,
                        secondaryCount = secondaryDrawerItems.size + (if (showNotifPrompt) 1 else 0),
                        historyListState = historyListState,
                        isLockedToBottom = isLockedToBottom,
                        displayedHistory = displayedHistory,
                        hiddenOlderCount = hiddenOlderCount,
                        onLoadEarlier = {
                            scope.launch {
                                val firstIdx = historyListState.firstVisibleItemIndex
                                val firstOffset = historyListState.firstVisibleItemScrollOffset
                                val oldTotal = historyListState.layoutInfo.totalItemsCount
                                val added = nextHistoryPageSize(state.history, historyVisibleCount)
                                if (added > 0) {
                                    userExpandedHistory = true
                                    historyVisibleCount += added
                                    snapshotFlow { historyListState.layoutInfo.totalItemsCount }
                                        .first { it >= oldTotal + added }
                                    historyListState.scrollToItem(firstIdx + added, firstOffset)
                                }
                            }
                        },
                        onOpenNotificationSettings = onOpenNotificationSettings,
                        onRestoreDrawer = { onNotificationDrawerChange(preHiddenDrawer) }
                    )
                }

                if (hasDrawerContent && (!hidden || drawerContentVisible)) {
                    val mainItem = mainDrawerItem
                    val expandedItems = remember(expanded, state.notifications, secondaryDrawerItems, timerIsRunning, timerSeconds, timerLabel, mainItem) {
                        buildList {
                            if (expanded) {
                                // 展开态把所有包的通知都拆成独立卡片，按包聚合顺序紧密排列
                                val mainNotifKey = (mainItem as? DrawerItem.Notif)?.notif?.key
                                state.notifications.groupBy { it.packageName }.values.forEach { group ->
                                    group.forEach { notif ->
                                        if (notif.key != mainNotifKey) add(DrawerItem.Notif(notif, notif.count, 1))
                                    }
                                }
                                addAll(secondaryDrawerItems.filterNot { it is DrawerItem.Notif })
                            } else {
                                addAll(secondaryDrawerItems)
                            }
                            if (timerIsRunning && mainItem !is DrawerItem.Timer) {
                                val timerIdx = indexOfFirst { it !is DrawerItem.Notif && it !is DrawerItem.OcUpdate }
                                    .let { if (it < 0) size else it }
                                add(timerIdx, DrawerItem.Timer(timerSeconds, timerLabel))
                            }
                        }
                    }

                    fun isTightPair(current: DrawerItem, next: DrawerItem?): Boolean {
                        if (!expanded || next == null) return false
                        return when {
                            current is DrawerItem.Notif && next is DrawerItem.Notif ->
                                current.notif.packageName == next.notif.packageName
                            current is DrawerItem.OcUpdate && next is DrawerItem.OcUpdate -> true
                            current is DrawerItem.Event && next is DrawerItem.Event -> true
                            current is DrawerItem.Todo && next is DrawerItem.Todo -> true
                            else -> false
                        }
                    }

                    // 摘要行：声明在 LazyColumn 之前（z-order 在下方），触摸优先给 LazyColumn
                    val collapsedSecondarySummary = if (mainItem is DrawerItem.OcUpdate) {
                        secondaryDrawerItems.filterNot { it is DrawerItem.OcUpdate }
                    } else {
                        secondaryDrawerItems
                    }
                    if (!expanded && collapsedSecondarySummary.isNotEmpty()) {
                        val (compactRows, collapsedFooter) = remember(collapsedSecondarySummary) {
                            buildCollapsedDrawerSummary(collapsedSecondarySummary)
                        }
                        val collapsedGapPx = with(density) { 6.dp.toPx() }
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .offset { IntOffset(0, collapsedCardHeightPx + collapsedGapPx.roundToInt()) }
                                .graphicsLayer {
                                    val p = expandAnim.value
                                    val ty = drawerOffset.value.coerceAtLeast(0f)
                                    translationY = ty + p * expandDistancePx
                                    val dragFade = 1f - (ty / hideThresholdPx).coerceIn(0f, 1f) * 0.45f
                                    alpha = ((1f - p * 1.6f) * dragFade * (1f - hideAnim.value)).coerceIn(0f, 1f)
                                }
                        ) {
                            compactRows.forEach { subItem ->
                                CompactDrawerItemRow(item = subItem)
                            }
                            Text(
                                text = collapsedFooter,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp, bottom = 3.dp)
                            )
                        }
                    }

                    LazyColumn(
                        state = drawerListState,
                        userScrollEnabled = true,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (expanded) MaterialTheme.colorScheme.background else Color.Transparent)
                            .graphicsLayer {
                                val ty = drawerOffset.value.coerceAtLeast(0f)
                                translationY = ty
                                val dragFade = 1f - (ty / hideThresholdPx).coerceIn(0f, 1f) * 0.45f
                                alpha = dragFade * (1f - hideAnim.value)
                            }
                    ) {
                        val mainTightNext = mainItem?.let { isTightPair(it, expandedItems.firstOrNull()) } ?: false
                        if (showNotifPrompt) {
                            item(key = "main_notif_permission") {
                                NotificationPermissionCard(
                                    onEnable = onRequestNotificationAccess,
                                    onIgnore = onDismissNotificationPrompt,
                                    modifier = if (!expanded) {
                                        Modifier.onSizeChanged { collapsedCardHeightPx = it.height }
                                    } else Modifier.padding(bottom = 10.dp)
                                )
                            }
                        }
                        if (mainItem != null) {
                            item(key = "main_${mainItem.id}") {
                                DrawerItemCard(
                                    item = mainItem,
                                    expanded = expanded,
                                    replying = (mainItem as? DrawerItem.Notif)?.notif?.key == state.replyingNotificationKey,
                                    onOpenNotification = onOpenNotification,
                                    onReplyingChange = {
                                        onTouchModeChange(false)
                                        onReplyingNotificationChange(it)
                                    },
                                    onReplySend = onReplyNotification,
                                    onDismissNotification = onDismissNotification,
                                    onDismissAppNotifications = onDismissAppNotification,
                                    onOpenCalendar = onOpenCalendar,
                                    onOpenTodos = onOpenTodos,
                                    onToggleTodo = onToggleTodo,
                                    onStopTimer = onStopTimer,
                                    onOpenOcSession = onOpenOcSession,
                                    onDismissOcSession = onDismissOcSession,
                                    onSendOcMessage = onSendOcMessage,
                                    replyingOcSessionKey = replyingOcSessionKey,
                                    onReplyingOcChange = onReplyingOcChange,
                                    bottomSpacing = if (expanded) (if (mainTightNext) 0.dp else 10.dp) else 0.dp,
                                    tightNext = mainTightNext,
                                    onExpandDrawer = { (mainItem as? DrawerItem.Notif)?.notif?.key?.let(onOpenNotification) },
                                    modifier = if (!expanded && !showNotifPrompt) {
                                        Modifier.onSizeChanged { collapsedCardHeightPx = it.height }
                                    } else Modifier
                                )
                            }
                        }

                        itemsIndexed(expandedItems, key = { _, it -> it.id }) { index, subItem ->
                            val tightNext = isTightPair(subItem, expandedItems.getOrNull(index + 1))
                            val prevItem = if (index == 0) mainItem else expandedItems.getOrNull(index - 1)
                            val tightPrev = expanded &&
                                prevItem is DrawerItem.OcUpdate && subItem is DrawerItem.OcUpdate
                            DrawerItemCard(
                                item = subItem,
                                expanded = expanded,
                                replying = (subItem as? DrawerItem.Notif)?.notif?.key == state.replyingNotificationKey,
                                onOpenNotification = onOpenNotification,
                                onReplyingChange = onReplyingNotificationChange,
                                onReplySend = onReplyNotification,
                                onDismissNotification = onDismissNotification,
                                onDismissAppNotifications = onDismissAppNotification,
                                onOpenCalendar = onOpenCalendar,
                                onOpenTodos = onOpenTodos,
                                onToggleTodo = onToggleTodo,
                                onStopTimer = onStopTimer,
                                onOpenOcSession = onOpenOcSession,
                                onDismissOcSession = onDismissOcSession,
                                onSendOcMessage = onSendOcMessage,
                                replyingOcSessionKey = replyingOcSessionKey,
                                onReplyingOcChange = onReplyingOcChange,
                                bottomSpacing = if (tightNext) 0.dp else 10.dp,
                                tightNext = tightNext,
                                tightPrev = tightPrev,
                                modifier = Modifier.graphicsLayer {
                                    // 折叠时子卡片隐藏（占位但透明），展开时显示
                                    alpha = if (expanded) 1f else 0f
                                }
                            )
                        }
                        if (expanded) {
                            item(key = "expanded_footer") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .graphicsLayer { alpha = if (expanded) 1f else expandAnim.value },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.ui_collapse),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .clickable(enabled = expanded) { collapseToCard() }
                                            .padding(end = 16.dp, top = 2.dp, bottom = 2.dp)
                                    )
                                    if (state.notifications.isNotEmpty()) {
                                        Text(
                                            text = stringResource(R.string.ui_view_all_notifications),
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .clickable(enabled = expanded, onClick = onOpenNotifications)
                                                .padding(top = 2.dp, bottom = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val IconTriangleUp = ImageVector.Builder(
    name = "triangle-up",
    defaultWidth = 10.dp,
    defaultHeight = 10.dp,
    viewportWidth = 24f,
    viewportHeight = 24f
).addPath(
    pathData = PathParser().parsePathString("M12,6 L22,19 L2,19 Z").toNodes(),
    fill = SolidColor(Color.Black)
).build()

@Composable
private fun RunningCommandBlock(
    command: String,
    lines: List<String>,
    isAi: Boolean = false,
    expanded: Boolean = false,
    onToggleExpand: () -> Unit = {}
) {
    val transition = rememberInfiniteTransition(label = "cli_cursor")
    val cursorAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.1f,
        animationSpec = infiniteRepeatable(animation = tween(500, easing = LinearEasing)),
        label = "cli_cursor_alpha"
    )
    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(command) {
        val start = System.currentTimeMillis()
        while (true) {
            elapsedMs = System.currentTimeMillis() - start
            delay(200L)
        }
    }
    val liveThinking = remember(lines) { com.clickey.launcher.cli.CliOutputParser.extractLiveThinking(lines) }
    val thinkingStyle = TextStyle(
        fontFamily = JetBrainsMono,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = (-0.35).sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            text = "> $command",
            style = TextStyle(
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                lineHeight = 14.5.sp,
                letterSpacing = (-0.35).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.padding(bottom = 2.dp)
        )
        if (isAi) {
            if (expanded) {
                when {
                    liveThinking != null -> liveThinking.lines().takeLast(40).forEach { line ->
                        Text(text = line, style = thinkingStyle, modifier = Modifier.padding(vertical = 1.dp))
                    }
                    lines.isNotEmpty() -> lines.takeLast(40).forEach { line ->
                        Text(text = line, style = thinkingStyle, modifier = Modifier.padding(vertical = 1.dp))
                    }
                    else -> Text(text = stringResource(R.string.ui_waiting_model_output), style = thinkingStyle)
                }
            } else if (liveThinking != null) {
                val preview = liveThinking.lines().lastOrNull { it.isNotBlank() }.orEmpty()
                Text(
                    text = stringResource(R.string.ui_thinking_preview, preview),
                    style = thinkingStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 1.dp)
                )
            } else if (lines.isNotEmpty()) {
                val preview = lines.lastOrNull { it.isNotBlank() }.orEmpty()
                if (preview.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.ui_progress_preview, preview),
                        style = thinkingStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 1.dp)
                    )
                }
            }
        } else {
            lines.takeLast(40).forEach { line ->
                Text(
                    text = line,
                    style = TextStyle(
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        lineHeight = 14.5.sp,
                        letterSpacing = (-0.35).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.padding(vertical = 1.dp)
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(top = 4.dp)
                .clip(RoundedCornerShape(3.dp))
                .clickable(enabled = isAi, onClick = onToggleExpand)
                .padding(horizontal = 2.dp, vertical = 1.dp)
        ) {
            Text(
                text = "▋",
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = cursorAlpha)
            )
            Spacer(Modifier.width(6.dp))
            val timeText = "%.1f".format(elapsedMs / 1000.0) + "s"
            val statusText = when {
                isAi && expanded && liveThinking != null -> stringResource(R.string.ui_status_thinking_expanded, liveThinking.length, timeText)
                isAi && expanded -> stringResource(R.string.ui_status_receiving, timeText)
                isAi && liveThinking != null -> stringResource(R.string.ui_status_thinking, timeText, liveThinking.length)
                isAi -> stringResource(R.string.ui_status_pending_ai, command.take(24), timeText)
                else -> stringResource(R.string.ui_status_running, command.take(28), timeText)
            }
            Text(
                text = statusText,
                fontFamily = JetBrainsMono,
                fontSize = 10.sp,
                letterSpacing = (-0.35).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private const val OC_CLI_WAIT_CAP_MS = 300_000L

@Composable
private fun OcWaitingCommandBlock(
    command: String,
    startedAt: Long,
    lines: List<String>,
    liveLine: String
) {
    val transition = rememberInfiniteTransition(label = "oc_cli_cursor")
    val cursorAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.1f,
        animationSpec = infiniteRepeatable(animation = tween(500, easing = LinearEasing)),
        label = "oc_cli_cursor_alpha"
    )
    var elapsedMs by remember(startedAt) {
        mutableLongStateOf((System.currentTimeMillis() - startedAt).coerceIn(0L, OC_CLI_WAIT_CAP_MS))
    }
    // handoffMode：startedAt=0 表示"已请求修改方向，等待云端响应"，不计时不显示时间戳
    val handoffMode = startedAt == 0L
    LaunchedEffect(startedAt) {
        if (handoffMode) return@LaunchedEffect
        while (true) {
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            elapsedMs = elapsed.coerceAtMost(OC_CLI_WAIT_CAP_MS)
            if (elapsed >= OC_CLI_WAIT_CAP_MS) break
            delay(200L)
        }
    }
    val waitingLong = elapsedMs >= OC_CLI_WAIT_CAP_MS
    // 过程行与命令使用同一种灰色
    val processStyle = TextStyle(
        fontFamily = JetBrainsMono,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = (-0.35).sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            text = "> $command",
            style = TextStyle(
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                lineHeight = 14.5.sp,
                letterSpacing = (-0.35).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.padding(bottom = 2.dp)
        )
        val shownLines = lines.takeLast(24)
        if (lines.size > shownLines.size) {
            Text(
                text = stringResource(R.string.ui_lines_omitted, lines.size - shownLines.size),
                style = processStyle,
                modifier = Modifier.padding(bottom = 1.dp)
            )
        }
        // 已产生的行：commentary 正文用白色，过程行（· / ⚙ / ✓ / ✗ 开头）用灰色
        val bodyStyle = TextStyle(
            fontFamily = JetBrainsMono,
            fontSize = 11.sp,
            lineHeight = 14.5.sp,
            letterSpacing = (-0.35).sp,
            color = MaterialTheme.colorScheme.onBackground
        )
        fun isProcessLine(line: String): Boolean {
            val t = line.trim()
            return t.startsWith("·") || t.startsWith("⚙") || t.startsWith("✓") || t.startsWith("✗")
        }
        shownLines.forEach { line ->
            Text(
                text = line,
                style = if (isProcessLine(line)) processStyle else bodyStyle,
                modifier = Modifier.padding(vertical = 0.5.dp)
            )
        }
        val liveClean = liveLine.trim()
        if (liveClean.isNotBlank()) {
            val liveTail = if (liveClean.length > 600) "…" + liveClean.takeLast(600) else liveClean
            liveTail.lines().takeLast(6).forEach { line ->
                Text(
                    text = line,
                    style = if (isProcessLine(line)) processStyle else bodyStyle,
                    modifier = Modifier.padding(vertical = 0.5.dp)
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(top = 4.dp)
                .padding(horizontal = 2.dp, vertical = 1.dp)
        ) {
            Text(
                text = "▋",
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = cursorAlpha)
            )
            Spacer(Modifier.width(6.dp))
            val statusText = when {
                handoffMode -> ""
                waitingLong -> stringResource(R.string.ui_waiting_gateway_long)
                else -> stringResource(R.string.ui_waiting_gateway, "%.1f".format(elapsedMs / 1000.0) + "s")
            }
            if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    letterSpacing = (-0.35).sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CommandHistoryBlock(entry: CliHistoryEntry.Command) {
    val isError = entry.result?.isError == true
    val hasRaw = entry.rawLines.isNotEmpty()
    val replyFirst = entry.isAiReply && !isError
    val badge = remember(entry.result, entry.lines.size, entry.isAiReply, entry.contextTokens, entry.collapsible) {
        cliCommandBadge(entry.result, entry.lines.size, entry.isAiReply, entry.contextTokens, entry.collapsible)
    }
    val defaultExpanded = when {
        isError -> entry.lines.size <= 6
        replyFirst -> true
        else -> badge?.defaultExpanded ?: true
    }
    var expanded by remember(entry.id) { mutableStateOf(defaultExpanded) }
    var showRaw by remember(entry.id) { mutableStateOf(false) }
    var showThinking by remember(entry.id) { mutableStateOf(false) }
    val fallbackPrefix = stringResource(R.string.ui_oc_model_fallback_prefix)
    val learnedPrefix = stringResource(R.string.ui_oc_learned_prefix)
    val fallbackLabel = stringResource(R.string.ui_oc_model_fallback)
    val restoredLabel = stringResource(R.string.ui_oc_model_restored)

    val thinkingBlock: @Composable () -> Unit = {
        val thinking = entry.thinking
        if (!thinking.isNullOrBlank()) {
            Text(
                text = if (showThinking) stringResource(R.string.ui_thinking_process_expanded) else stringResource(R.string.ui_thinking_process_collapsed, thinking.length),
                fontFamily = JetBrainsMono,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                letterSpacing = (-0.3).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(vertical = 1.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .clickable { showThinking = !showThinking }
                    .padding(horizontal = 2.dp, vertical = 1.dp)
            )
            if (showThinking) {
                thinking.lines().forEach { line ->
                    Text(
                        text = line,
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            letterSpacing = (-0.35).sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.padding(start = 8.dp, bottom = 2.dp)
                    )
                }
            }
        }
    }

    val processBlock: @Composable () -> Unit = {
        if (entry.processLines.isNotEmpty()) {
            entry.processLines.forEach { line ->
                Text(
                    text = line,
                    style = TextStyle(
                        fontFamily = JetBrainsMono,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        letterSpacing = (-0.35).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.padding(start = 2.dp, bottom = 1.dp)
                )
            }
        }
    }

    val outputLines: @Composable () -> Unit = {
        if (expanded) {
            val fullText = entry.lines.joinToString("\n")
            // 系统提示类消息（模型回退 / 技能自学习）渲染为灰色，不进 markdown
            val isFallbackNotice = entry.isAiReply && !isError &&
                (fullText.trimStart().startsWith("↪️") ||
                 fullText.trimStart().startsWith("Model switched") ||
                 fullText.trimStart().startsWith("Model Fallback") ||
                 fullText.contains("rate_limit", ignoreCase = true))
            val isLearnedNotice = entry.isAiReply && !isError &&
                (fullText.trimStart().startsWith("💾") ||
                 fullText.trimStart().startsWith("Learned:"))
            val isSystemNotice = isFallbackNotice || isLearnedNotice
            // 文案本地化替换（兼容空格变体，去掉 emoji 图标只留中文）
            fun localizeSystemNotice(text: String): String = text
                .replace(Regex("↪️\\s*Model\\s*Fallback:"), fallbackPrefix)
                .replace(Regex("💾\\s*Learned:"), learnedPrefix)
                .replace(Regex("Model switched\\s+from.*", RegexOption.IGNORE_CASE), fallbackLabel)
                .replace(Regex("Model Fallback\\s+cleared:.*", RegexOption.IGNORE_CASE), restoredLabel)
            if (entry.isAiReply && !isError && !isSystemNotice) {
                if (entry.lines.isNotEmpty()) {
                    CliMarkdownText(
                        text = fullText,
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                }
            } else {
                entry.lines.forEach { line ->
                    // 过程行（· / ⚙ / ✓ / ✗ 开头）渲染为灰色
                    val isProcessLine = line.trimStart().let { t ->
                        t.startsWith("·") || t.startsWith("⚙") || t.startsWith("✓") || t.startsWith("✗")
                    }
                    Text(
                        text = if (isSystemNotice) localizeSystemNotice(line) else line,
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            lineHeight = 14.5.sp,
                            letterSpacing = (-0.35).sp,
                            color = when {
                                isError -> MaterialTheme.colorScheme.error
                                isSystemNotice -> MaterialTheme.colorScheme.onSurfaceVariant
                                isProcessLine -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> MaterialTheme.colorScheme.onBackground
                            }
                        )
                    )
                }
            }
        }
        if (showRaw) {
            entry.rawLines.forEach { line ->
                Text(
                    text = line,
                    style = TextStyle(
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        lineHeight = 13.5.sp,
                        letterSpacing = (-0.35).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
    }

    val statusRow: @Composable () -> Unit = {
        if (badge != null || hasRaw) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 1.dp)
            ) {
                if (badge != null) {
                    val badgeColor = if (badge.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    val pillCollapsible = badge.collapsible && !replyFirst
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                if (badge.isError) MaterialTheme.colorScheme.error.copy(alpha = 0.10f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                            )
                            .clickable(enabled = pillCollapsible) { expanded = !expanded }
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(text = badge.icon, fontFamily = JetBrainsMono, fontSize = 9.5.sp, lineHeight = 13.sp, color = badgeColor)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = badge.label,
                            fontFamily = JetBrainsMono,
                            fontSize = 9.5.sp,
                            lineHeight = 13.sp,
                            letterSpacing = (-0.3).sp,
                            color = badgeColor
                        )
                        if (pillCollapsible) {
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (expanded) "▾" else "▸ " + stringResource(R.string.ui_lines_count, entry.lines.size),
                                fontFamily = JetBrainsMono,
                                fontSize = 9.5.sp,
                                lineHeight = 13.sp,
                                color = badgeColor
                            )
                        }
                    }
                }
                if (hasRaw) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (showRaw) stringResource(R.string.ui_raw_output_expanded) else stringResource(R.string.ui_raw_output_collapsed),
                        fontFamily = JetBrainsMono,
                        fontSize = 9.5.sp,
                        lineHeight = 13.sp,
                        letterSpacing = (-0.3).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .clickable { showRaw = !showRaw }
                            .padding(horizontal = 2.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 1.5.dp)) {
        Text(
            text = "> ${entry.command}",
            style = TextStyle(
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                lineHeight = 14.5.sp,
                letterSpacing = (-0.35).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
        if (replyFirst) {
            thinkingBlock()
            processBlock()
            outputLines()
            statusRow()
        } else {
            statusRow()
            thinkingBlock()
            processBlock()
            outputLines()
        }
    }
}

private fun mainItemCountForSummary(hasMain: Boolean, showPrompt: Boolean, secondaryCount: Int): Int =
    (if (hasMain) 1 else 0) + (if (showPrompt) 1 else 0) + secondaryCount

@Composable
private fun CliHistoryPane(
    state: LauncherUiState,
    hidden: Boolean,
    hideAnim: Animatable<Float, AnimationVector1D>,
    drawerRisePx: Float,
    hasDrawerContent: Boolean,
    secondaryCount: Int,
    historyListState: androidx.compose.foundation.lazy.LazyListState,
    isLockedToBottom: Boolean,
    displayedHistory: List<CliHistoryEntry>,
    hiddenOlderCount: Int,
    onLoadEarlier: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRestoreDrawer: () -> Unit
) {
    if (!state.notificationAccessGranted && state.history.isEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenNotificationSettings)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.ui_notif_listener_off),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = hideAnim.value
                    translationY = (1f - hideAnim.value) * drawerRisePx
                }
                .pointerInput(hidden) {
                    if (!hidden) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    }
                }
        ) {
            LazyColumn(
                state = historyListState,
                userScrollEnabled = hidden,
                modifier = Modifier.fillMaxSize()
            ) {
                if (hiddenOlderCount > 0) {
                    item(key = "load_earlier") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onLoadEarlier)
                                .padding(vertical = 8.dp),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = IconTriangleUp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(9.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = stringResource(R.string.ui_load_earlier, hiddenOlderCount),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (state.history.size > 1) {
                    item(key = "history_limit") {
                        Text(
                            text = stringResource(R.string.ui_history_start),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        )
                    }
                }
                itemsIndexed(
                    displayedHistory,
                    key = { index, entry ->
                        when (entry) {
                            is CliHistoryEntry.Command -> "cmd_${entry.id}"
                            is CliHistoryEntry.Text -> "log_${hiddenOlderCount + index}"
                        }
                    }
                ) { _, entry ->
                    when (entry) {
                        is CliHistoryEntry.Text -> Text(
                            text = entry.text,
                            style = TextStyle(
                                fontFamily = JetBrainsMono,
                                fontSize = 11.sp,
                                lineHeight = 14.5.sp,
                                letterSpacing = (-0.35).sp,
                                color = if (entry.text.startsWith(">")) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onBackground
                            ),
                            modifier = Modifier.padding(vertical = 1.5.dp)
                        )
                        is CliHistoryEntry.Command -> CommandHistoryBlock(entry)
                    }
                }
                if (state.executing) {
                    item(key = "running_command") {
                        var liveThinkingExpanded by remember(state.executingCommand) { mutableStateOf(false) }
                        RunningCommandBlock(
                            command = state.executingCommand,
                            lines = state.runningLines,
                            isAi = state.executingIsAi,
                            expanded = liveThinkingExpanded,
                            onToggleExpand = { liveThinkingExpanded = !liveThinkingExpanded }
                        )
                        LaunchedEffect(liveThinkingExpanded, state.runningLines.size) {
                            if (liveThinkingExpanded) {
                                val last = displayedHistory.size + (if (hiddenOlderCount > 0 || state.history.size >= 1000) 1 else 0) + 1
                                runCatching { historyListState.animateScrollToItem(last) }
                            }
                        }
                    }
                }
                items(state.ocCliPending, key = { "oc_pending_${it.id}" }) { pending ->
                    OcWaitingCommandBlock(
                        command = pending.command,
                        startedAt = pending.startedAt,
                        lines = pending.lines,
                        liveLine = pending.liveLine
                    )
                }
            }
            // 监听 pending 块内容变化（含文本内容，不只行数），锁定时立即滚到底部
            val pendingContent = state.ocCliPending.joinToString { it.lines.joinToString("\n") + it.liveLine }
            LaunchedEffect(state.runningLines.size, state.executing, state.ocCliPending.size, pendingContent) {
                if (isLockedToBottom && (state.executing || state.ocCliPending.isNotEmpty())) {
                    // 等一帧让新内容布局完成，再取实际 item 总数
                    withFrameNanos { }
                    val total = historyListState.layoutInfo.totalItemsCount
                    if (total > 0) {
                        runCatching { historyListState.scrollToItem(total - 1) }
                    }
                }
                // 回复结束时保底滚到底部（从有到无）
                if (isLockedToBottom && !state.executing && state.ocCliPending.isEmpty()) {
                    withFrameNanos { }
                    withFrameNanos { }
                    val total = historyListState.layoutInfo.totalItemsCount
                    if (total > 0) {
                        runCatching { historyListState.scrollToItem(total - 1) }
                    }
                }
            }
        }
        if (hasDrawerContent) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outline,
                thickness = 0.5.dp,
                modifier = Modifier.graphicsLayer { alpha = hideAnim.value }
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = hideAnim.value
                        translationY = (1f - hideAnim.value) * drawerRisePx
                    }
                    .pointerInput(hidden) {
                        if (!hidden) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                    .clickable(enabled = hidden, onClick = onRestoreDrawer)
                    .padding(vertical = 4.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = IconTriangleUp,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(9.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = stringResource(R.string.ui_view_info, secondaryCount + 1),
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private class RootDrawerGestureCallbacks(
    val drawerState: () -> NotificationDrawerState,
    val listBounds: () -> ClosedFloatingPointRange<Float>,
    val touchSlop: Float,
    val isSearching: () -> Boolean,
    val onDrawerChange: (NotificationDrawerState) -> Unit,
    val onPreHiddenChange: (NotificationDrawerState) -> Unit,
    val canHideAfterCollapse: () -> Boolean
)

@OptIn(ExperimentalFoundationApi::class)
private suspend fun PointerInputScope.detectRootDrawerGestures(cb: RootDrawerGestureCallbacks) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (cb.drawerState() == NotificationDrawerState.HIDDEN) return@awaitEachGesture
        val startX = down.position.x
        val startY = down.position.y
        val bounds = cb.listBounds()
        val startedInList = startY >= bounds.start && startY <= bounds.endInclusive
        var horizontal = false
        var verticalHandled = false
        var lastState = cb.drawerState()
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.none { it.pressed }) break
            // 检测到折叠发生（EXPANDED→COLLAPSED）：终止这次手势，避免同一轮触摸回弹误触发 HIDDEN
            val currentState = cb.drawerState()
            if (lastState == NotificationDrawerState.EXPANDED && currentState == NotificationDrawerState.COLLAPSED) {
                break
            }
            lastState = currentState
            if (cb.isSearching() && startedInList) continue
            val change = event.changes.first()
            val dx = change.position.x - startX
            val dy = change.position.y - startY
            if (!horizontal && !verticalHandled &&
                kotlin.math.abs(dx) > cb.touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy)
            ) {
                horizontal = true
            }
            if (horizontal) {
                event.changes.forEach { it.consume() }
                continue
            }
            // 垂直滑动：COLLAPSED 时处理 HIDDEN（展开由 list 滚动自然完成）
            if (!verticalHandled && kotlin.math.abs(dy) > cb.touchSlop) {
                when (currentState) {
                    NotificationDrawerState.COLLAPSED -> {
                        if (dy > 0f && cb.canHideAfterCollapse()) {
                            // 下滑 + 折叠已过 1 秒 → 隐藏
                            verticalHandled = true
                            cb.onPreHiddenChange(NotificationDrawerState.COLLAPSED)
                            cb.onDrawerChange(NotificationDrawerState.HIDDEN)
                            event.changes.forEach { it.consume() }
                            // 进 HIDDEN 后立即结束这次手势循环，把后续触摸交给历史列表滚动
                            break
                        }
                        // 上滑不手动展开，交给 list 滚动
                    }
                    else -> {}
                }
            }
        }
    }
}
