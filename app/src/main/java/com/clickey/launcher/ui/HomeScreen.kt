package com.clickey.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.NotificationDrawerState
import com.clickey.launcher.R
import com.clickey.launcher.data.isKeyboardSpaceInsufficient
import com.clickey.launcher.openclaw.OcConnectionState
import com.clickey.launcher.service.TimerState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

private val CN_MONTHS = listOf(
    "一月", "二月", "三月", "四月", "五月", "六月",
    "七月", "八月", "九月", "十月", "十一月", "十二月"
)
private val CN_WEEKDAY_CHARS = listOf('一', '二', '三', '四', '五', '六', '日')

internal fun formatDateLines(dateText: String, style: String): List<String> {
    val parts = dateText.split(", ").ifEmpty { listOf(dateText) }
    val weekday = parts.getOrNull(0).orEmpty()
    val dayMonth = parts.getOrNull(1).orEmpty().ifBlank { dateText }

    if (Locale.getDefault().language == Locale.CHINESE.language) {
        val monthNum = Regex("(\\d{1,2})月").find(dayMonth)?.groupValues?.get(1)?.toIntOrNull()
        val dayNum = Regex("月(\\d{1,2})日").find(dayMonth)?.groupValues?.get(1)
            ?: Regex("\\d{1,2}(?!月)").find(dayMonth)?.value.orEmpty()
        val shortWeekday = CN_WEEKDAY_CHARS.firstOrNull { weekday.endsWith(it) }
            ?.let { "周$it" } ?: weekday.take(2)
        val monthCn = monthNum?.let { CN_MONTHS.getOrNull(it - 1) }.orEmpty()
        return when (style) {
            "short_weekday" -> listOf(shortWeekday, dayMonth)
            "date_first" -> listOf(
                if (monthCn.isNotBlank() && dayNum.isNotBlank()) "$dayNum $monthCn" else dayMonth,
                weekday
            )
            "month_first" -> listOf(dayMonth, weekday)
            "compact" -> listOf("$shortWeekday, $dayMonth")
            "date_only" -> listOf(dayMonth)
            else -> listOf(weekday, dayMonth)
        }
    }

    val tokens = dayMonth.split(' ').filter { it.isNotBlank() }
    val day = Regex("\\d+").find(dayMonth)?.value.orEmpty()
    val month = tokens.firstOrNull { it.firstOrNull()?.isDigit() != true }.orEmpty()
    return when (style) {
        "short_weekday" -> listOf(weekday.take(3), dayMonth)
        "date_first" -> listOf(dayMonth, weekday)
        "month_first" -> listOf(if (month.isNotBlank()) "$month $day" else dayMonth, weekday)
        "compact" -> listOf(
            if (month.isNotBlank()) "${weekday.take(3)}, ${day} ${month.take(3)}"
            else "${weekday.take(3)}, $dayMonth"
        )
        "date_only" -> listOf(dayMonth)
        else -> listOf(weekday, dayMonth)
    }
}

private val mdiWeatherSunny = mdiIcon(
    "weather-sunny",
    "M12,7A5,5 0 0,1 17,12A5,5 0 0,1 12,17A5,5 0 0,1 7,12A5,5 0 0,1 12,7M12,9A3,3 0 0,0 9,12A3,3 0 0,0 12,15A3,3 0 0,0 15,12A3,3 0 0,0 12,9M12,2L14.39,5.42C13.65,5.15 12.84,5 12,5C11.16,5 10.35,5.15 9.61,5.42L12,2M3.34,7L7.5,6.65C6.9,7.16 6.36,7.78 5.94,8.5C5.5,9.24 5.25,10 5.11,10.79L3.34,7M3.36,17L5.12,13.23C5.26,14 5.53,14.78 5.95,15.5C6.37,16.24 6.91,16.86 7.5,17.37L3.36,17M20.65,7L18.88,10.79C18.74,10 18.47,9.23 18.05,8.5C17.63,7.78 17.1,7.15 16.5,6.64L20.65,7M20.64,17L16.5,17.36C17.09,16.85 17.62,16.22 18.04,15.5C18.46,14.77 18.73,14 18.87,13.21L20.64,17M12,22L9.59,18.56C10.33,18.83 11.14,19 12,19C12.82,19 13.63,18.83 14.37,18.56L12,22Z"
)
private val mdiWeatherPartlyCloudy = mdiIcon(
    "weather-partly-cloudy",
    "M12.74,5.47C15.1,6.5 16.35,9.03 15.92,11.46C17.19,12.56 18,14.19 18,16V16.17C18.31,16.06 18.65,16 19,16A3,3 0 0,1 22,19A3,3 0 0,1 19,22H6A4,4 0 0,1 2,18A4,4 0 0,1 6,14H6.27C5,12.45 4.6,10.24 5.5,8.26C6.72,5.5 9.97,4.24 12.74,5.47M11.93,7.3C10.16,6.5 8.09,7.31 7.31,9.07C6.85,10.09 6.93,11.22 7.41,12.13C8.5,10.83 10.16,10 12,10C12.7,10 13.38,10.12 14,10.34C13.94,9.06 13.18,7.86 11.93,7.3M13.55,3.64C13,3.4 12.45,3.23 11.88,3.12L14.37,1.82L15.27,4.71C14.76,4.29 14.19,3.93 13.55,3.64M6.09,4.44C5.6,4.79 5.17,5.19 4.8,5.63L4.91,2.82L7.87,3.5C7.25,3.71 6.65,4.03 6.09,4.44M18,9.71C17.91,9.12 17.78,8.55 17.59,8L19.97,9.5L17.92,11.73C18.03,11.08 18.05,10.4 18,9.71M3.04,11.3C3.11,11.9 3.24,12.47 3.43,13L1.06,11.5L3.1,9.28C3,9.93 2.97,10.61 3.04,11.3M19,18H16V16A4,4 0 0,0 12,12A4,4 0 0,0 8,16H6A2,2 0 0,0 4,18A2,2 0 0,0 6,20H19A1,1 0 0,0 20,19A1,1 0 0,0 19,18Z"
)
private val mdiWeatherCloudy = mdiIcon(
    "weather-cloudy",
    "M6,19A5,5 0 0,1 1,14A5,5 0 0,1 6,9C7,6.65 9.3,5 12,5C15.43,5 18.24,7.66 18.5,11.03L19,11A4,4 0 0,1 23,15A4,4 0 0,1 19,19H6M19,13H17V12A5,5 0 0,0 12,7C9.5,7 7.45,8.82 7.06,11.19C6.73,11.07 6.37,11 6,11A3,3 0 0,0 3,14A3,3 0 0,0 6,17H19A2,2 0 0,0 21,15A2,2 0 0,0 19,13Z"
)
private val mdiWeatherRainy = mdiIcon(
    "weather-rainy",
    "M6,14.03A1,1 0 0,1 7,15.03C7,15.58 6.55,16.03 6,16.03C3.24,16.03 1,13.79 1,11.03C1,8.27 3.24,6.03 6,6.03C7,3.68 9.3,2.03 12,2.03C15.43,2.03 18.24,4.69 18.5,8.06L19,8.03A4,4 0 0,1 23,12.03C23,14.23 21.21,16.03 19,16.03H18C17.45,16.03 17,15.58 17,15.03C17,14.47 17.45,14.03 18,14.03H19A2,2 0 0,0 21,12.03A2,2 0 0,0 19,10.03H17V9.03C17,6.27 14.76,4.03 12,4.03C9.5,4.03 7.45,5.84 7.06,8.21C6.73,8.09 6.37,8.03 6,8.03A3,3 0 0,0 3,11.03A3,3 0 0,0 6,14.03M12,14.15C12.18,14.39 12.37,14.66 12.56,14.94C13,15.56 14,17.03 14,18C14,19.11 13.1,20 12,20A2,2 0 0,1 10,18C10,17.03 11,15.56 11.44,14.94C11.63,14.66 11.82,14.4 12,14.15M12,11.03L11.5,11.59C11.5,11.59 10.65,12.55 9.79,13.81C8.93,15.06 8,16.56 8,18A4,4 0 0,0 12,22A4,4 0 0,0 16,18C16,16.56 15.07,15.06 14.21,13.81C13.35,12.55 12.5,11.59 12.5,11.59"
)
private val mdiWeatherSnowy = mdiIcon(
    "weather-snowy",
    "M6,14A1,1 0 0,1 7,15A1,1 0 0,1 6,16A5,5 0 0,1 1,11A5,5 0 0,1 6,6C7,3.65 9.3,2 12,2C15.43,2 18.24,4.66 18.5,8.03L19,8A4,4 0 0,1 23,12A4,4 0 0,1 19,16H18A1,1 0 0,1 17,15A1,1 0 0,1 18,14H19A2,2 0 0,0 21,12A2,2 0 0,0 19,10H17V9A5,5 0 0,0 12,4C9.5,4 7.45,5.82 7.06,8.19C6.73,8.07 6.37,8 6,8A3,3 0 0,0 3,11A3,3 0 0,0 6,14M7.88,18.07L10.07,17.5L8.46,15.88C8.07,15.5 8.07,14.86 8.46,14.46C8.85,14.07 9.5,14.07 9.88,14.46L11.5,16.07L12.07,13.88C12.21,13.34 12.76,13.03 13.29,13.17C13.83,13.31 14.14,13.86 14,14.4L13.41,16.59L15.6,16C16.14,15.86 16.69,16.17 16.83,16.71C16.97,17.24 16.66,17.79 16.12,17.93L13.93,18.5L15.54,20.12C15.93,20.5 15.93,21.15 15.54,21.54C15.15,21.93 14.5,21.93 14.12,21.54L12.5,19.93L11.93,22.12C11.79,22.66 11.24,22.97 10.71,22.83C10.17,22.69 9.86,22.14 10,21.6L10.59,19.41L8.4,20C7.86,20.14 7.31,19.83 7.17,19.29C7.03,18.76 7.34,18.21 7.88,18.07Z"
)
private val mdiWeatherLightning = mdiIcon(
    "weather-lightning",
    "M6,16A5,5 0 0,1 1,11A5,5 0 0,1 6,6C7,3.65 9.3,2 12,2C15.43,2 18.24,4.66 18.5,8.03L19,8A4,4 0 0,1 23,12A4,4 0 0,1 19,16H18A1,1 0 0,1 17,15A1,1 0 0,1 18,14H19A2,2 0 0,0 21,12A2,2 0 0,0 19,10H17V9A5,5 0 0,0 12,4C9.5,4 7.45,5.82 7.06,8.19C6.73,8.07 6.37,8 6,8A3,3 0 0,0 3,11A3,3 0 0,0 6,14H7A1,1 0 0,1 8,15A1,1 0 0,1 7,16H6M12,11H15L13,15H15L11.25,22L12,17H9.5L12,11Z"
)
private val mdiWeatherFog = mdiIcon(
    "weather-fog",
    "M3,15H13A1,1 0 0,1 14,16A1,1 0 0,1 13,17H3A1,1 0 0,1 2,16A1,1 0 0,1 3,15M16,15H21A1,1 0 0,1 22,16A1,1 0 0,1 21,17H16A1,1 0 0,1 15,16A1,1 0 0,1 16,15M1,12A5,5 0 0,1 6,7C7,4.65 9.3,3 12,3C15.43,3 18.24,5.66 18.5,9.03L19,9C21.19,9 22.97,10.76 23,13H21A2,2 0 0,0 19,11H17V10A5,5 0 0,0 12,5C9.5,5 7.45,6.82 7.06,9.19C6.73,9.07 6.37,9 6,9A3,3 0 0,0 3,12C3,12.35 3.06,12.69 3.17,13H1.1L1,12M3,19H5A1,1 0 0,1 6,20A1,1 0 0,1 5,21H3A1,1 0 0,1 2,20A1,1 0 0,1 3,19M8,19H21A1,1 0 0,1 22,20A1,1 0 0,1 21,21H8A1,1 0 0,1 7,20A1,1 0 0,1 8,19Z"
)

private fun mdiIcon(name: String, pathData: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).addPath(
        pathData = PathParser().parsePathString(pathData).toNodes(),
        fill = SolidColor(Color.Black)
    ).build()

internal fun weatherIcon(code: Int): ImageVector = when (code) {
    0 -> mdiWeatherSunny
    1, 2 -> mdiWeatherPartlyCloudy
    45, 48 -> mdiWeatherFog
    51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> mdiWeatherRainy
    71, 73, 75, 77, 85, 86 -> mdiWeatherSnowy
    95, 96, 99 -> mdiWeatherLightning
    else -> mdiWeatherCloudy
}

@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: LauncherUiState,
    aiLabel: String = "",
    aiReady: Boolean = false,
    indicatorLevel: com.clickey.launcher.cli.AiIndicatorLevel = com.clickey.launcher.cli.AiIndicatorLevel.GRAY,
    onOpenCliSettings: () -> Unit = {},
    onCancelPendingFile: () -> Unit = {},
    onResolveExtensionDeletion: (Boolean) -> Unit = {},
    timerSeconds: Long,
    timerIsRunning: Boolean,
    timerLabel: String,
    todos: List<com.clickey.launcher.data.TodoEntity>,
    onToggleTodo: (Long, Boolean) -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenTodos: () -> Unit,
    onStopTimer: () -> Unit,
    onCliChange: (String) -> Unit,
    onAppendChar: (Char) -> Unit,
    onDeleteChar: () -> Unit,
    onQuickPeriod: () -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onMove: (Int) -> Unit,
    onLaunchApp: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onCallContact: (com.clickey.launcher.data.ContactInfo) -> Unit,
    onMoveSelection: (Int) -> Unit = { _ -> },
    onRequestContactsPermission: () -> Unit,
    onOpenOc: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefreshWeather: () -> Unit,
    onOpenNotification: (String) -> Unit,
    onDismissNotification: (String) -> Unit,
    onDismissAppNotification: (String) -> Unit,
    onReplyNotification: (String, String) -> Unit,
    onReplyingNotificationChange: (String?) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onDismissNotificationPrompt: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenMessages: () -> Unit = {},
    onOpenOcSession: (String) -> Unit = {},
    onOpenLatestActiveOcSession: () -> Unit = {},
    onDismissOcSession: (String?) -> Unit = {},
    onSendOcMessage: (String, String) -> Unit = { _, _ -> },
    replyingOcSessionKey: String? = null,
    onReplyingOcChange: (String?) -> Unit = {},
    onAbortDefaultOcSession: () -> Unit = {},
    onNavigateToAddContact: (String) -> Unit = {},
    onNotificationDrawerChange: (NotificationDrawerState) -> Unit,
    touchMode: Boolean,
    onTouchModeChange: (Boolean) -> Unit
) {
    val historyListState = androidx.compose.foundation.lazy.rememberLazyListState()
    // 锁定在底部：默认锁定；用户滚到底部自动锁定；只有用户手指上滑才解锁（内容自动增长不解锁）
    var lockedStable by remember { mutableStateOf(true) }
    val canScrollForward = historyListState.canScrollForward
    val isScrollInProgress = historyListState.isScrollInProgress
    LaunchedEffect(canScrollForward, isScrollInProgress, state.notificationDrawer) {
        // 抽屉展开时暂停锁定逻辑，避免布局变化导致状态重置
        if (state.notificationDrawer != NotificationDrawerState.HIDDEN) return@LaunchedEffect
        if (isScrollInProgress) {
            // 用户主动滚动（无论上下）→ 解锁，让他自由浏览历史
            lockedStable = false
        } else if (!canScrollForward) {
            // 滚动停止且停在底部 → 自动锁定到底部
            lockedStable = true
        }
    }
    // 首次启动滚到底部
    LaunchedEffect(state.history.size) {
        if (state.history.isNotEmpty() && lockedStable) {
            withFrameNanos { }
            val total = historyListState.layoutInfo.totalItemsCount
            if (total > 0) {
                historyListState.scrollToItem(total - 1)
            }
        }
    }
    // 锁图标可见性：抽屉展开时隐藏，但不改变锁定状态本身
    val isLockedToBottom = lockedStable && state.notificationDrawer == NotificationDrawerState.HIDDEN
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        HomeDrawer(
            state = state,
            timerSeconds = timerSeconds,
            timerIsRunning = timerIsRunning,
            timerLabel = timerLabel,
            todos = todos,
            onLaunchApp = onLaunchApp,
            onToggleFavorite = onToggleFavorite,
            onCallContact = onCallContact,
            onMoveSelection = onMove,
            onRequestContactsPermission = onRequestContactsPermission,
            onOpenNotificationSettings = onOpenNotificationSettings,
            onOpenNotification = onOpenNotification,
            onDismissNotification = onDismissNotification,
            onDismissAppNotification = onDismissAppNotification,
            onReplyNotification = onReplyNotification,
            onReplyingNotificationChange = onReplyingNotificationChange,
            onOpenNotifications = onOpenNotifications,
            onNotificationDrawerChange = onNotificationDrawerChange,
            onTouchModeChange = onTouchModeChange,
            onToggleTodo = onToggleTodo,
            onOpenCalendar = onOpenCalendar,
            onOpenTodos = onOpenTodos,
            onStopTimer = onStopTimer,
            onOpenOcSession = onOpenOcSession,
            onDismissOcSession = onDismissOcSession,
            onSendOcMessage = onSendOcMessage,
            replyingOcSessionKey = replyingOcSessionKey,
            onReplyingOcChange = onReplyingOcChange,
            onRequestNotificationAccess = onRequestNotificationAccess,
            onDismissNotificationPrompt = onDismissNotificationPrompt,
            historyListState = historyListState,
            isLockedToBottom = lockedStable,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            header = {
                HomeHeader(
                    dateText = state.dateText,
                    dateStyle = state.settings.dateStyle,
                    weather = state.weather,
                    weatherLoading = state.weatherLoading,
                    localMode = state.settings.localMode,
                    ocState = state.ocState,
                    aiLabel = aiLabel,
                    indicatorLevel = indicatorLevel,
                    compact = state.notificationDrawer == NotificationDrawerState.HIDDEN,
                    onRefreshWeather = onRefreshWeather,
                    onOpenSettings = onOpenSettings,
                    onOpenOc = onOpenOc,
                    onOpenCliSettings = onOpenCliSettings,
                    onCliChange = onCliChange
                )
            }
        )

        CliBottomBar(
            state = state,
            timerSeconds = timerSeconds,
            timerIsRunning = timerIsRunning,
            timerLabel = timerLabel,
            onCliChange = onCliChange,
            onAppendChar = onAppendChar,
            onDeleteChar = onDeleteChar,
            onQuickPeriod = onQuickPeriod,
            onSubmit = onSubmit,
            onBack = onBack,
            onHome = onHome,
            onOpenNotifications = onOpenNotifications,
            onOpenMessages = onOpenMessages,
            onOpenCalendar = onOpenCalendar,
            touchMode = touchMode,
            onTouchModeChange = onTouchModeChange,
            onCancelPendingFile = onCancelPendingFile,
            onResolveExtensionDeletion = onResolveExtensionDeletion,
            onOpenReminderSession = {
                state.settings.openClawReminderSession.takeIf { it.isNotBlank() }?.let(onOpenOcSession)
            },
            onOpenLatestActiveOcSession = onOpenLatestActiveOcSession,
            aiTargetLabel = aiLabel,
            defaultSessionRunning = state.ocRunningSessions.contains(
                state.settings.openClawDefaultSession.ifBlank {
                    state.settings.openClawSession.ifBlank { "main" }
                }
            ),
            onAbortDefaultSession = onAbortDefaultOcSession,
            onNavigateToAddContact = onNavigateToAddContact,
            isLockedToBottom = isLockedToBottom
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeHeader(
    dateText: String,
    dateStyle: String,
    weather: com.clickey.launcher.data.WeatherInfo?,
    weatherLoading: Boolean,
    localMode: Boolean,
    ocState: OcConnectionState,
    aiLabel: String,
    indicatorLevel: com.clickey.launcher.cli.AiIndicatorLevel,
    compact: Boolean = false,
    onRefreshWeather: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenOc: () -> Unit,
    onOpenCliSettings: () -> Unit,
    onCliChange: (String) -> Unit
) {
    val animSpec = tween<Float>(durationMillis = 160, easing = FastOutSlowInEasing)
    val collapse by animateFloatAsState(
        targetValue = if (compact) 1f else 0f,
        animationSpec = animSpec,
        label = "headerCollapse"
    )
    val vPad by animateDpAsState(
        targetValue = if (compact) 4.dp else 8.dp,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "headerVPad"
    )
    val aiTopPad by animateDpAsState(
        targetValue = if (compact) 0.dp else 10.dp,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "aiTopPad"
    )
    val aiBottomPad by animateDpAsState(
        targetValue = if (compact) 0.dp else 4.dp,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "aiBottomPad"
    )
    // 「未选择」与 MainActivity 生成的 aiLabel 用同一个资源，避免按语言比较失败
    val notSelectedLabel = stringResource(R.string.core_not_selected)

    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(vPad))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            AnimatedDateWeather(
                dateText = dateText,
                dateStyle = dateStyle,
                collapse = collapse,
                modifier = Modifier.weight(1f),
                weatherContent = {
                    val weatherColor = MaterialTheme.colorScheme.onSurfaceVariant
                    val weatherTextStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp
                    )
                    when {
                        weather != null -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable(onClick = onRefreshWeather).padding(vertical = 1.dp)
                        ) {
                            Icon(
                                imageVector = weatherIcon(weather.code),
                                contentDescription = null,
                                tint = weatherColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "${weather.city} · ${weather.summary}",
                                style = weatherTextStyle,
                                color = weatherColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        weatherLoading -> Text(
                            text = stringResource(R.string.ui_weather_loading),
                            style = weatherTextStyle,
                            color = weatherColor,
                            maxLines = 1,
                            modifier = Modifier.padding(vertical = 1.dp)
                        )
                        else -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .combinedClickable(
                                    onClick = { onCliChange("/weather set ") },
                                    onLongClick = onOpenSettings
                                )
                                .padding(vertical = 1.dp)
                        ) {
                            Icon(
                                imageVector = weatherIcon(3),
                                contentDescription = null,
                                tint = weatherColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = stringResource(R.string.ui_weather_set_city),
                                style = weatherTextStyle,
                                color = weatherColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    }
                }
            )
            if (localMode) {
                Text(
                    text = stringResource(R.string.ui_settings),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 16.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable(onClick = onOpenSettings)
                        .padding(start = 8.dp, top = aiTopPad, bottom = aiBottomPad)
                        .graphicsLayer {
                            val s = 1f - 0.115f * collapse
                            scaleX = s
                            scaleY = s
                            transformOrigin = TransformOrigin(1f, 0f)
                        }
                )
            } else Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .combinedClickable(
                        onClick = {
                            if (aiLabel == "Claw") onOpenOc()
                            else if (aiLabel == notSelectedLabel) onOpenSettings()
                            else onOpenCliSettings()
                        },
                        onLongClick = onOpenSettings
                    )
                    .padding(start = 8.dp, top = aiTopPad, bottom = aiBottomPad)
                    .graphicsLayer {
                        val s = 1f - 0.115f * collapse
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(1f, 0f)
                    }
            ) {
                val dotColor = when (indicatorLevel) {
                    com.clickey.launcher.cli.AiIndicatorLevel.GRAY -> MaterialTheme.colorScheme.onSurfaceVariant
                    com.clickey.launcher.cli.AiIndicatorLevel.RED -> Color(0xFFFF5252)
                    com.clickey.launcher.cli.AiIndicatorLevel.GREEN,
                    com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_GREEN -> Color(0xFF4CAF50)
                    com.clickey.launcher.cli.AiIndicatorLevel.YELLOW,
                    com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_YELLOW -> Color(0xFFFFC107)
                    com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_BLUE -> Color(0xFF2196F3)
                }
                val isBlinking = indicatorLevel == com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_GREEN ||
                    indicatorLevel == com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_YELLOW ||
                    indicatorLevel == com.clickey.launcher.cli.AiIndicatorLevel.BLINKING_BLUE
                val blinkAlpha = if (isBlinking) {
                    val transition = rememberInfiniteTransition(label = "ai_blink")
                    val alpha by transition.animateFloat(
                        initialValue = 1f,
                        targetValue = 0.1f,
                        animationSpec = infiniteRepeatable(tween(360, easing = LinearEasing), RepeatMode.Reverse),
                        label = "ai_blink_alpha"
                    )
                    alpha
                } else 1f
                val dotSize by animateDpAsState(
                    targetValue = if (isBlinking) 11.dp else if (compact) 8.dp else 10.dp,
                    animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
                    label = "aiDotSize"
                )
                Box(
                    modifier = Modifier
                        .size(dotSize)
                        .graphicsLayer { alpha = blinkAlpha }
                        .background(dotColor)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = aiLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp)
                )
            }
        }

        Spacer(Modifier.height(vPad))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
    }
}

/**
 * 日期头部动画：文字只测量一次，动画帧仅通过 GPU 图层分别缩放、平移星期与日期，避免重复排版掉帧。
 */
@Composable
private fun AnimatedDateWeather(
    dateText: String,
    dateStyle: String,
    collapse: Float,
    modifier: Modifier = Modifier,
    weatherContent: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val dateGapPx = with(density) { 6.dp.roundToPx() }
    val weatherGapYPx = with(density) { 2.dp.roundToPx() }
    val collapsedHeightPx = with(density) { 16.dp.toPx() }
    val collapsedBaselinePx = with(density) { 12.3.dp.toPx() }
    val weekdayEndScale = 14f / 36f
    val dateEndScale = 14f / 22.32f
    val weatherEndScale = 12f / 12.5f
    val lines = remember(dateText, dateStyle) { formatDateLines(dateText, dateStyle) }
    val weekday = lines.getOrNull(0).orEmpty()
    val dateLine = lines.getOrNull(1).orEmpty()
    val onBackground = MaterialTheme.colorScheme.onBackground
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    SubcomposeLayout(modifier = modifier) { constraints ->
        fun lerp(a: Float, b: Float) = a + (b - a) * collapse
        val zeroMin = constraints.copy(minWidth = 0, minHeight = 0)

        val weekdayPlaceable = subcompose("weekday") {
            Text(
                text = weekday,
                style = MaterialTheme.typography.displayMedium.copy(
                    fontSize = 36.sp,
                    lineHeight = 40.32.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Light,
                    letterSpacing = (-0.5).sp
                ),
                color = onBackground,
                maxLines = 1,
                softWrap = false
            )
        }.first().measure(zeroMin)

        val datePlaceable = if (dateLine.isNotBlank()) {
            subcompose("date") {
                Text(
                    text = dateLine,
                    style = MaterialTheme.typography.displayMedium.copy(
                        fontSize = 22.32.sp,
                        lineHeight = 28.08.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
                        letterSpacing = 0.sp
                    ),
                    color = onBackground.copy(alpha = 0.85f),
                    maxLines = 1,
                    softWrap = false
                )
            }.first().measure(zeroMin)
        } else null

        val sepPlaceable = subcompose("sep") {
            Text(
                text = "·",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = onSurfaceVariant,
                maxLines = 1
            )
        }.first().measure(zeroMin)

        val weekdayEndW = weekdayPlaceable.width * weekdayEndScale
        val dateEndW = (datePlaceable?.width ?: 0) * dateEndScale
        val reservedInlineW = kotlin.math.ceil(
            weekdayEndW + dateGapPx + dateEndW + dateGapPx + sepPlaceable.width + dateGapPx
        ).toInt()
        val weatherPlaceable = subcompose("weather") { weatherContent() }
            .first().measure(zeroMin.copy(maxWidth = (constraints.maxWidth - reservedInlineW).coerceAtLeast(0)))

        val weekdayBase = weekdayPlaceable[FirstBaseline].coerceAtLeast(0)
        val dateBase = datePlaceable?.get(FirstBaseline)?.coerceAtLeast(0) ?: 0
        val sepBase = sepPlaceable[FirstBaseline].coerceAtLeast(0)
        val weatherBase = weatherPlaceable[FirstBaseline].coerceAtLeast(0)

        val dateEndX = weekdayEndW + dateGapPx
        val dateEndY = collapsedBaselinePx - dateBase * dateEndScale
        val sepEndX = dateEndX + dateEndW + dateGapPx
        val sepEndY = collapsedBaselinePx - sepBase
        val weatherEndX = sepEndX + sepPlaceable.width + dateGapPx
        val weatherEndY = collapsedBaselinePx - weatherBase * weatherEndScale
        val weekdayEndY = collapsedBaselinePx - weekdayBase * weekdayEndScale

        val weatherStartY = weekdayPlaceable.height + (datePlaceable?.height ?: 0) + weatherGapYPx
        val startHeight = weatherStartY + weatherPlaceable.height
        val height = lerp(startHeight.toFloat(), collapsedHeightPx).roundToInt().coerceAtLeast(0)

        layout(constraints.maxWidth, height) {
            weekdayPlaceable.placeRelativeWithLayer(
                0,
                lerp(0f, weekdayEndY).roundToInt()
            ) {
                val s = lerp(1f, weekdayEndScale)
                scaleX = s
                scaleY = s
                transformOrigin = TransformOrigin(0f, 0f)
            }
            datePlaceable?.placeRelativeWithLayer(
                lerp(0f, dateEndX).roundToInt(),
                lerp(weekdayPlaceable.height.toFloat(), dateEndY).roundToInt()
            ) {
                val s = lerp(1f, dateEndScale)
                scaleX = s
                scaleY = s
                alpha = lerp(0.85f, 1f)
                transformOrigin = TransformOrigin(0f, 0f)
            }
            sepPlaceable.placeRelativeWithLayer(
                lerp(0f, sepEndX).roundToInt(),
                lerp(weatherStartY.toFloat(), sepEndY).roundToInt()
            ) {
                alpha = collapse
                transformOrigin = TransformOrigin(0f, 0f)
            }
            weatherPlaceable.placeRelativeWithLayer(
                lerp(0f, weatherEndX).roundToInt(),
                lerp(weatherStartY.toFloat(), weatherEndY).roundToInt()
            ) {
                val s = lerp(1f, weatherEndScale)
                scaleX = s
                scaleY = s
                transformOrigin = TransformOrigin(0f, 0f)
            }
        }
    }
}

