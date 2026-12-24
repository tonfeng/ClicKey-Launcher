package com.clickey.launcher

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.clickey.launcher.cli.Screen
import com.clickey.launcher.data.SharedFileReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.clickey.launcher.ui.ClicKeyTheme
import com.clickey.launcher.ui.CalendarScreen
import com.clickey.launcher.ui.HomeScreen
import com.clickey.launcher.ui.NotesScreen
import com.clickey.launcher.ui.NotificationsScreen
import com.clickey.launcher.ui.OpenClawScreen
import com.clickey.launcher.ui.PhoneScreen
import com.clickey.launcher.ui.SettingsScreen
import com.clickey.launcher.ui.TimerScreen
import com.clickey.launcher.ui.TodosScreen

class MainActivity : ComponentActivity() {
    private val vm: LauncherViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by vm.ui.collectAsStateWithLifecycle()
            val density = LocalDensity.current
            val scaledDensity = remember(density, state.settings.fontScale) {
                Density(density.density, density.fontScale * state.settings.fontScale)
            }
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                ClicKeyTheme(lightTheme = state.settings.lightTheme) {
                    LaunchedEffect(state.settings.lightTheme) {
                        val controller = WindowCompat.getInsetsController(window, window.decorView)
                        controller.isAppearanceLightStatusBars = state.settings.lightTheme
                        controller.isAppearanceLightNavigationBars = state.settings.lightTheme
                    }
                    BackHandler(enabled = true) {
                        if (!vm.goBack()) {
                            vm.navigate(Screen.HOME)
                        }
                    }
                    LauncherRoot(vm, state)
                }
            }
        }
        if (savedInstanceState == null && isShareIntent(intent) && hasSharePayload(intent) && !isStaleShareReplay(intent)) {
            handleShareIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isShareIntent(intent)) {
            if (hasSharePayload(intent)) {
                markShareConsumed(intent)
                handleShareIntent(intent)
            }
        } else {
            com.clickey.launcher.service.TimerState.acknowledgeFinished()
            vm.goBack()
            vm.navigate(Screen.HOME)
            vm.refreshSummary()
        }
    }

    private fun isShareIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND ||
            intent?.action == Intent.ACTION_SEND_MULTIPLE ||
            intent?.action == Intent.ACTION_VIEW

    private fun hasSharePayload(intent: Intent): Boolean =
        SharedFileReader.collectShareUris(intent).isNotEmpty() ||
            !intent.getStringExtra(Intent.EXTRA_TEXT).isNullOrBlank()

    private fun shareFingerprint(intent: Intent): String = SharedFileReader.buildShareFingerprint(
        intent.action,
        SharedFileReader.collectShareUris(intent).map { it.toString() },
        intent.getStringExtra(Intent.EXTRA_TEXT)
    )

    private fun isStaleShareReplay(intent: Intent): Boolean {
        val prefs = getSharedPreferences("clickey_share_guard", MODE_PRIVATE)
        val fp = shareFingerprint(intent)
        val recent = prefs.getString("last_fp", null) == fp &&
            System.currentTimeMillis() - prefs.getLong("last_at", 0L) < 120_000L
        if (!recent) markShareConsumed(intent)
        return recent
    }

    private fun markShareConsumed(intent: Intent) {
        getSharedPreferences("clickey_share_guard", MODE_PRIVATE).edit()
            .putString("last_fp", shareFingerprint(intent))
            .putLong("last_at", System.currentTimeMillis())
            .apply()
    }

    private fun handleShareIntent(intent: Intent) {
        lifecycleScope.launch {
            val content = withContext(Dispatchers.IO) { SharedFileReader.read(applicationContext, intent) }
            setIntent(Intent(this@MainActivity, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            vm.handleSharedContent(content)
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshApps()
        vm.refreshContacts()
        vm.refreshSummary()
        vm.refreshNotificationAccess()
        vm.refreshWeather()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            com.clickey.launcher.service.TimerState.acknowledgeFinished()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            com.clickey.launcher.service.TimerState.acknowledgeFinished()
        }
        val state = vm.ui.value
        if (state.screen == Screen.HOME && !state.cliTouchMode && state.replyingNotificationKey == null && !event.isSystem) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (isHomeHandledKey(event)) return true
            } else if (event.action == KeyEvent.ACTION_DOWN) {
                if (handleHomeKey(event)) return true
            }
        } else if (state.screen == Screen.PHONE && event.action == KeyEvent.ACTION_DOWN) {
            // PhoneScreen 实体键盘：DEL 退格，ENTER 提交，ESC 返回（addContact 模式下先取消模式）
            when (event.keyCode) {
                KeyEvent.KEYCODE_DEL -> { vm.deleteLastPhoneChar(); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { vm.submitPhoneQuery(); return true }
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (state.addContactPendingNumber != null) vm.cancelAddContact()
                    else vm.goBack()
                    return true
                }
            }
        } else if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (state.screen != Screen.HOME || state.replyingNotificationKey != null) {
                if (vm.goBack()) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isHomeHandledKey(event: KeyEvent): Boolean {
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DEL -> true
            else -> event.unicodeChar > 0 && !event.unicodeChar.toChar().isISOControl()
        }
    }

    private fun handleHomeKey(event: KeyEvent): Boolean {
        val state = vm.ui.value
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (state.filteredApps.isNotEmpty() || state.filteredContacts.isNotEmpty()) vm.moveSelection(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (state.filteredApps.isNotEmpty() || state.filteredContacts.isNotEmpty()) vm.moveSelection(1)
                return true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                vm.submitCli()
                return true
            }
            KeyEvent.KEYCODE_ESCAPE -> {
                vm.goBack()
                return true
            }
            KeyEvent.KEYCODE_DEL -> {
                if (event.isAltPressed || event.isCtrlPressed || event.isShiftPressed || event.repeatCount >= 5) {
                    if (state.cliText.isNotEmpty()) vm.onCliTextChange("")
                } else if (state.cliText.isNotEmpty()) {
                    vm.deleteLastCliChar()
                }
                return true
            }
        }
        val uc = event.unicodeChar
        if (uc > 0) {
            val ch = uc.toChar()
            if (!ch.isISOControl()) {
                vm.appendCliChar(ch)
                return true
            }
        }
        return false
    }
}

@Composable
private fun LauncherRoot(vm: LauncherViewModel, state: LauncherUiState) {
    val keyboard = LocalSoftwareKeyboardController.current
    val app = (LocalContext.current.applicationContext as ClicKeyApp)
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.onPermissionRequestResult() }

    LaunchedEffect(Unit) {
        app.cliEngine.permissionRequester = { perms -> permLauncher.launch(perms) }
    }

    LaunchedEffect(state.screen) {
        if (state.screen != Screen.HOME) keyboard?.hide()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // 背景先铺满全屏（含状态栏区域），内容再避让状态栏，保持原位
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Box(modifier = Modifier.weight(1f)) {
            when (state.screen) {
                Screen.HOME -> {
                    val extensions = vm.extensions.collectAsStateWithLifecycle().value
                    val settings = state.settings
                    val aiLabel = when {
                        settings.localMode -> ""
                        settings.aiRuntimeMode == com.clickey.launcher.data.AiRuntimeMode.OPENCLAW -> "Claw"
                        else -> {
                            val selectedAlias = settings.activeCliAlias
                            val alias = if (selectedAlias.isBlank()) {
                                stringResource(R.string.core_not_selected)
                            } else {
                                selectedAlias
                            }
                            val model = settings.cliAuths[settings.activeCliAlias]?.modelName?.takeIf { it.isNotBlank() }
                            model ?: alias
                        }
                    }
                    val aiReady = settings.aiRuntimeMode == com.clickey.launcher.data.AiRuntimeMode.CLI &&
                        settings.cliAuths[settings.activeCliAlias]?.isReady == true
                    val locationRunning = com.clickey.launcher.tool.LocationToolState.active
                        .collectAsStateWithLifecycle().value
                    val indicatorLevel = com.clickey.launcher.cli.resolveAiIndicator(
                        localMode = settings.localMode,
                        aiMode = settings.aiRuntimeMode,
                        ocConfigured = settings.openClawUrl.isNotBlank(),
                        ocState = state.ocState,
                        ocPendingApprovals = state.ocPendingApprovals,
                        cliSelected = settings.activeCliAlias.isNotBlank() &&
                            settings.cliAuths.containsKey(settings.activeCliAlias),
                        cliAuthReady = aiReady,
                        executing = state.executing && state.executingIsAi,
                        lastSessionFailed = state.lastSessionFailed ||
                            (!state.executing && com.clickey.launcher.cli.isLastHistoryEntryError(state.history)),
                        awaitingPrompt = state.pendingSharedFile != null || state.pendingExtensionDeletion != null,
                        sessionRunning = state.ocHasRunningSession,
                        locationRunning = locationRunning
                    )
                    HomeScreen(
                    state = state,
                    aiLabel = aiLabel,
                    aiReady = aiReady,
                    indicatorLevel = indicatorLevel,
                    onOpenCliSettings = { vm.navigate(Screen.SETTINGS_CLI) },
                    onCancelPendingFile = vm::cancelPendingSharedFile,
                    onResolveExtensionDeletion = vm::resolveExtensionDeletion,
                    timerSeconds = vm.timerRemaining.collectAsStateWithLifecycle().value,
                    timerIsRunning = vm.timerRunning.collectAsStateWithLifecycle().value,
                    timerLabel = vm.timerLabel.collectAsStateWithLifecycle().value,
                    todos = vm.todos.collectAsStateWithLifecycle().value,
                    onToggleTodo = vm::toggleTodo,
                    onOpenCalendar = { vm.navigate(Screen.CALENDAR) },
                    onOpenTodos = { vm.navigate(Screen.TODOS) },
                    onStopTimer = { com.clickey.launcher.service.TimerService.stop(app) },
                    onCliChange = vm::onCliTextChange,
                    onAppendChar = vm::appendCliChar,
                    onDeleteChar = vm::deleteLastCliChar,
                    onQuickPeriod = vm::appendQuickPeriod,
                    onSubmit = vm::submitCli,
                    onBack = { vm.goBack() },
                    onHome = {
                        vm.onCliTextChange("")
                        vm.setReplyingNotification(null)
                        vm.setNotificationDrawer(NotificationDrawerState.COLLAPSED)
                        vm.navigate(Screen.HOME)
                    },
                    onMove = vm::moveSelection,
                    onLaunchApp = vm::launchApp,
                    onToggleFavorite = vm::toggleFavorite,
                    onCallContact = vm::callContact,
                    onRequestContactsPermission = vm::requestContactsPermission,
                    onOpenOc = { vm.navigate(Screen.OPENCLAW) },
                    onOpenSettings = { vm.navigate(Screen.SETTINGS) },
                    onRefreshWeather = { vm.refreshWeather(force = true, announce = true) },
                    onOpenNotification = vm::openNotification,
                    onDismissNotification = vm::dismissNotification,
                    onDismissAppNotification = vm::dismissAppNotifications,
                    onReplyNotification = vm::sendNotificationReply,
                    onReplyingNotificationChange = vm::setReplyingNotification,
                    onOpenNotificationSettings = vm::openNotificationSettings,
                    onRequestNotificationAccess = vm::requestNotificationAccess,
                    onDismissNotificationPrompt = vm::dismissNotificationPrompt,
                    onOpenNotifications = { vm.navigate(Screen.NOTIFICATIONS) },
                    onOpenMessages = { vm.openSmsApp() },
                    onOpenOcSession = vm::openOcSession,
                    onOpenLatestActiveOcSession = vm::openLatestActiveOcSession,
                    onDismissOcSession = vm::dismissOcSessionUpdate,
                    onSendOcMessage = vm::sendOcMessageToSession,
                    replyingOcSessionKey = state.replyingOcSessionKey,
                    onReplyingOcChange = vm::setReplyingOcSession,
                    onAbortDefaultOcSession = vm::abortOcChat,
                    onNavigateToAddContact = vm::navigateToAddContact,
                    onNotificationDrawerChange = vm::setNotificationDrawer,
                    touchMode = state.cliTouchMode,
                    onTouchModeChange = vm::setCliTouchMode
                    )
                }
                Screen.NOTIFICATIONS -> NotificationsScreen(
                    state = state,
                    onBack = { vm.navigate(Screen.HOME) },
                    onOpen = vm::openNotification,
                    onDismiss = vm::dismissNotification,
                    onReplySend = vm::sendNotificationReply,
                    onReplyingChange = vm::setReplyingNotification,
                    onOpenSettings = vm::openNotificationSettings
                )
                Screen.NOTES -> NotesScreen(
                    notes = vm.notes.collectAsStateWithLifecycle().value,
                    onBack = { vm.navigate(Screen.HOME) },
                    onAdd = vm::addNote,
                    onDelete = vm::deleteNote
                )
                Screen.TODOS -> TodosScreen(
                    todos = vm.todos.collectAsStateWithLifecycle().value,
                    onBack = { vm.navigate(Screen.HOME) },
                    onAdd = vm::addTodo,
                    onToggle = vm::toggleTodo,
                    onDelete = vm::deleteTodo
                )
                Screen.CALENDAR -> CalendarScreen(onBack = { vm.navigate(Screen.HOME) })
                Screen.PHONE -> PhoneScreen(
                    state = state,
                    timerSeconds = vm.timerRemaining.collectAsStateWithLifecycle().value,
                    timerIsRunning = vm.timerRunning.collectAsStateWithLifecycle().value,
                    onBack = { vm.goBack() },
                    onHome = {
                        vm.navigate(Screen.HOME)
                        vm.onCliTextChange("")
                    },
                    onQueryChange = vm::onPhoneQueryChange,
                    onAppendChar = vm::appendPhoneChar,
                    onDeleteChar = vm::deleteLastPhoneChar,
                    onSubmit = vm::submitPhoneQuery,
                    onCallContact = vm::callContact,
                    onRequestContactsPermission = vm::requestContactsPermission,
                    onStartAddContact = vm::startAddContact,
                    onCancelAddContact = vm::cancelAddContact,
                    onAppendToContact = vm::appendToContact,
                    onOpenDialer = vm::openDialer,
                    onOpenNotifications = { vm.navigate(Screen.NOTIFICATIONS) }
                )
                Screen.TIMER -> TimerScreen(onBack = { vm.navigate(Screen.HOME) })
                Screen.OPENCLAW -> if (!state.settings.localMode &&
                    state.settings.aiRuntimeMode == com.clickey.launcher.data.AiRuntimeMode.OPENCLAW
                ) OpenClawScreen(
                    state = state,
                    client = app.ocClient,
                    repo = app.openClawRepo,
                    onBack = { vm.navigate(Screen.SETTINGS) },
                    onSend = vm::sendOcMessage,
                    onRefresh = vm::loadOcHistory,
                    onRetryOutbox = vm::retryOcOutbox,
                    onPairCode = vm::pairOpenClawCode,
                    onSaveOc = vm::saveOpenClaw,
                    onSelectSession = vm::selectOcSession,
                    onCreateSession = vm::createOcSession,
                    onDeleteSession = vm::deleteOcSession,
                    onCompactSession = vm::compactOcSession,
                    onSetSessionMode = vm::setOcSessionMode,
                    onSetSessionModel = vm::setOcSessionModel,
                    onSetSessionThinking = vm::setOcSessionThinking,
                    onTogglePinSession = vm::toggleOcPinSession,
                    onToggleMuteSession = vm::toggleOcMuteSession,
                    onAbort = vm::abortOcChat,
                    onResolveApproval = vm::resolveOcApproval,
                    onRefreshApprovals = vm::refreshOcApprovals,
                    onRefreshHealth = vm::refreshOcHealth,
                    onRefreshUsage = vm::refreshOcUsage,
                    onRefreshSessions = vm::refreshOcSessions,
                    onOpenSessionList = vm::refreshOcSessionList,
                    onConsumeChatRequest = vm::consumeOcChatRequest,
                    onDisconnect = vm::disconnectOpenClaw
                )
                Screen.SETTINGS -> SettingsScreen(
                    state = state,
                    extensions = vm.extensions.collectAsStateWithLifecycle().value,
                    onBack = { vm.navigate(Screen.HOME) },
                    onSaveOc = vm::saveOpenClaw,
                    onPairCode = vm::pairOpenClawCode,
                    onDisconnectOc = vm::disconnectOpenClaw,
                    onThemeChange = vm::setLightTheme,
                    onEmbeddedKeyboardChange = vm::setEmbeddedKeyboard,
                    onKeyboardLayoutChange = vm::setKeyboardLayout,
                    onLocalModeChange = vm::setLocalMode,
                    onAiRuntimeModeChange = vm::setAiRuntimeMode,
                    onActiveCliChange = vm::setActiveCliAlias,
                    onContextWindowChange = vm::setAiContextWindowTokens,
                    onSaveCliAuth = vm::saveCliExtensionAuth,
                    onCapabilityLevelChange = vm::setCapabilityLevel,
                    onDeleteExt = vm::deleteExtension,
                    onInstallExt = vm::installExtension,
                    onOpenCliSettings = { vm.navigate(Screen.SETTINGS_CLI) },
                    onOpenSkillSettings = { vm.navigate(Screen.SETTINGS_SKILLS) },
                    onSaveWeatherCity = vm::saveWeatherCity,
                    onClearWeather = vm::clearWeather,
                    onDateStyleChange = vm::setDateStyle,
                    onFontScaleChange = vm::setFontScale,
                    onOpenNotificationSettings = vm::openNotificationSettings,
                    onSetDefaultOcSession = vm::setOcDefaultSession,
                    onSetReminderOcSession = vm::setOcReminderSession,
                    onSetNotificationOcSession = vm::setOcNotificationSession,
                    onRefreshOcSessions = vm::refreshOcSessions,
                    onSetOcNotificationForwarding = vm::setOpenClawNotificationForwarding,
                    onSetLocationServiceEnabled = vm::setLocationServiceEnabled,
                    onSetLocationPlugin = vm::setLocationPlugin
                )
                Screen.SETTINGS_CLI -> com.clickey.launcher.ui.CliExtensionsSettingsScreen(
                    state = state,
                    extensions = vm.extensions.collectAsStateWithLifecycle().value,
                    onBack = { vm.navigate(Screen.SETTINGS) },
                    onSaveCliAuth = vm::saveCliExtensionAuth,
                    onOpenAdvanced = vm::openCliAdvanced,
                    onInstallExt = vm::installExtension,
                    onSetExtFlags = vm::setExtensionFlags,
                    extensionInstances = vm.extensionInstances.collectAsStateWithLifecycle().value,
                    onStartExt = vm::startExtensionInstance,
                    onStopExt = vm::stopExtensionInstance,
                    onSetAllowAiCreate = vm::setAllowAiCreateExtensions
                )
                Screen.SETTINGS_SKILLS -> com.clickey.launcher.ui.SkillSettingsScreen(
                    skills = vm.skills.collectAsStateWithLifecycle().value,
                    onBack = { vm.navigate(Screen.SETTINGS) },
                    onReadBody = vm::readSkillBody,
                    onToggle = vm::setSkillEnabled,
                    onSave = vm::saveSkill,
                    onImport = vm::importSkill,
                    onDelete = vm::deleteSkill
                )
                Screen.SETTINGS_CLI_ADVANCED -> com.clickey.launcher.ui.CliExtensionAdvancedScreen(
                    state = state,
                    extensions = vm.extensions.collectAsStateWithLifecycle().value,
                    onBack = { vm.navigate(Screen.SETTINGS_CLI) },
                    onSaveCliAuth = vm::saveCliExtensionAuth,
                    onDeleteExt = {
                        vm.deleteExtension(it)
                        vm.navigate(Screen.SETTINGS_CLI)
                    }
                )
            }
        }
    }
}
