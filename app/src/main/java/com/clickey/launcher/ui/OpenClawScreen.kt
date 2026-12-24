package com.clickey.launcher.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.R
import com.clickey.launcher.openclaw.OcAgent
import com.clickey.launcher.openclaw.OcApproval
import com.clickey.launcher.openclaw.OcConnectionState
import com.clickey.launcher.openclaw.OcCronJob
import com.clickey.launcher.openclaw.OcCronRun
import com.clickey.launcher.openclaw.OcSession
import com.clickey.launcher.openclaw.OcSkill
import com.clickey.launcher.openclaw.OcSkillSearchResult
import com.clickey.launcher.openclaw.OcWorkspaceEntry
import com.clickey.launcher.openclaw.OcWorkspaceFile
import com.clickey.launcher.openclaw.OpenClawClient
import com.clickey.launcher.openclaw.OpenClawRepository
import com.clickey.launcher.openclaw.QrScannerOverlay
import com.clickey.launcher.openclaw.agentsListTyped
import com.clickey.launcher.openclaw.cronAdd
import com.clickey.launcher.openclaw.cronList
import com.clickey.launcher.openclaw.cronRemove
import com.clickey.launcher.openclaw.cronRun
import com.clickey.launcher.openclaw.cronRuns
import com.clickey.launcher.openclaw.cronSetEnabled
import com.clickey.launcher.openclaw.inferOcSessionModelName
import com.clickey.launcher.openclaw.isOcDefaultMutedSession
import com.clickey.launcher.openclaw.inferOcSessionModelRef
import com.clickey.launcher.openclaw.ocThinkingDisplayLabelRes
import com.clickey.launcher.openclaw.ocThinkingOptions
import com.clickey.launcher.openclaw.resolveOcThinkingLevel
import com.clickey.launcher.openclaw.skillsInstall
import com.clickey.launcher.openclaw.skillsSearch
import com.clickey.launcher.openclaw.skillsSetEnabled
import com.clickey.launcher.openclaw.skillsStatus
import com.clickey.launcher.openclaw.terminalClose
import com.clickey.launcher.openclaw.terminalInput
import com.clickey.launcher.openclaw.terminalOpen
import com.clickey.launcher.openclaw.workspaceGet
import com.clickey.launcher.openclaw.workspaceList
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ocTabs = listOf("聊天", "状态", "审批", "用量", "技能", "自动化", "文件", "终端", "语音")

/** 聊天长消息折叠后显示的行数 */
private const val OC_CHAT_COLLAPSED_LINES = 8
/** 生成中预览最多保留的行数（超出只显示尾部） */
private const val OC_STREAM_VISIBLE_LINES = 24
/** 自动化提示词在列表里折叠后显示的行数 */
private const val OC_CRON_PROMPT_COLLAPSED_LINES = 3

/** 标签页内部 key 为中文常量，展示时映射到本地化文案 */
@Composable
private fun ocTabLabel(tab: String): String = when (tab) {
    "聊天" -> stringResource(R.string.openclaw_tab_chat)
    "状态" -> stringResource(R.string.openclaw_tab_status)
    "审批" -> stringResource(R.string.openclaw_tab_approvals)
    "用量" -> stringResource(R.string.openclaw_tab_usage)
    "技能" -> stringResource(R.string.openclaw_tab_skills)
    "自动化" -> stringResource(R.string.openclaw_tab_automation)
    "文件" -> stringResource(R.string.openclaw_tab_files)
    "终端" -> stringResource(R.string.openclaw_tab_terminal)
    "语音" -> stringResource(R.string.openclaw_tab_voice)
    else -> tab
}

/** 思考等级：已知等级走本地化文案，未知等级回退到服务端名称 */
@Composable
private fun ocThinkingLabel(id: String, serverLabel: String): String =
    ocThinkingDisplayLabelRes(id)?.let { stringResource(it) } ?: serverLabel.trim().ifBlank { id }

@Composable
fun OpenClawScreen(
    state: LauncherUiState,
    client: OpenClawClient,
    repo: OpenClawRepository,
    onBack: () -> Unit,
    onSend: (String) -> Unit,
    onRefresh: () -> Unit,
    onRetryOutbox: () -> Unit,
    onPairCode: (String) -> Unit,
    onSaveOc: (String, String, String) -> Unit,
    onSelectSession: (String) -> Unit,
    onCreateSession: (String?, String?, String?) -> Unit,
    onDeleteSession: (String) -> Unit,
    onCompactSession: (String) -> Unit,
    onSetSessionMode: (String, String) -> Unit,
    onSetSessionModel: (String, String?) -> Unit = { _, _ -> },
    onSetSessionThinking: (String, String) -> Unit = { _, _ -> },
    onTogglePinSession: (String) -> Unit = {},
    onToggleMuteSession: (String) -> Unit = {},
    onAbort: () -> Unit,
    onResolveApproval: (String, String, String) -> Unit,
    onRefreshApprovals: () -> Unit,
    onRefreshHealth: () -> Unit,
    onRefreshUsage: () -> Unit,
    onRefreshSessions: () -> Unit,
    onOpenSessionList: () -> Unit = {},
    onConsumeChatRequest: () -> Unit = {},
    onDisconnect: (Boolean) -> Unit
) {
    var tab by remember { mutableStateOf("状态") }
    // 从通知抽屉等入口「打开会话」时直接进聊天标签；消费掉请求后，普通入口仍落在状态页
    LaunchedEffect(state.ocChatRequestToken) {
        if (state.ocChatRequestToken > 0L) {
            tab = "聊天"
            onConsumeChatRequest()
        }
    }
    var showScanner by remember { mutableStateOf(false) }
    var showManualSetup by remember { mutableStateOf(false) }
    val sessionKey = state.settings.openClawSession.ifBlank { "main" }

    if (showScanner) {
        QrScannerOverlay(
            onDismiss = { showScanner = false },
            onScanned = { code ->
                showScanner = false
                onPairCode(code)
            }
        )
        return
    }

    LaunchedEffect(state.ocState, sessionKey) {
        if (state.ocState == OcConnectionState.CONNECTED) onRefresh()
    }

    ModuleScaffold(
        title = "OpenClaw",
        onBack = onBack,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(
                            color = if (state.ocState == OcConnectionState.CONNECTED) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            shape = androidx.compose.foundation.shape.CircleShape
                        )
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = state.ocStatusText,
                    fontSize = 10.sp,
                    color = if (state.ocState == OcConnectionState.CONNECTED) MaterialTheme.colorScheme.onBackground
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!state.ocConfigured) {
                OpenClawOnboarding(
                    state = state,
                    onScan = { showScanner = true },
                    onSave = onSaveOc
                )
                return@Column
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ocTabs.forEach { name ->
                    val selected = tab == name
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { tab = name }) {
                        Text(
                            text = if (name == "审批" && state.ocApprovals.isNotEmpty()) stringResource(R.string.openclaw_tab_with_count, ocTabLabel(name), state.ocApprovals.size) else ocTabLabel(name),
                            fontSize = 12.sp,
                            color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(1.dp))
                        Box(
                            modifier = Modifier
                                .width(if (selected) 16.dp else 0.dp)
                                .height(1.dp)
                                .background(MaterialTheme.colorScheme.onBackground)
                        )
                    }
                }
            }
            Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)))
            if (state.ocError != null) {
                Text(
                    text = state.ocError,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.08f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    "聊天" -> OpenClawChatTab(
                        state = state,
                        sessionKey = sessionKey,
                        onSend = onSend,
                        onAbort = onAbort,
                        onRefresh = onRefresh,
                        onRetryOutbox = onRetryOutbox,
                        onSelectSession = onSelectSession,
                        onCreateSession = onCreateSession,
                        onDeleteSession = onDeleteSession,
                        onCompactSession = onCompactSession,
                        onSetSessionMode = onSetSessionMode,
                        onSetSessionModel = onSetSessionModel,
                        onSetSessionThinking = onSetSessionThinking,
                        onTogglePinSession = onTogglePinSession,
                        onToggleMuteSession = onToggleMuteSession,
                        onRefreshSessions = onRefreshSessions,
                        onOpenSessionList = onOpenSessionList
                    )
                    "状态" -> OpenClawStatusTab(
                        state = state,
                        onRefreshHealth = onRefreshHealth,
                        onDisconnect = onDisconnect,
                        onReconfigure = { showManualSetup = true }
                    )
                    "审批" -> OpenClawApprovalsTab(state = state, onResolve = onResolveApproval, onRefresh = onRefreshApprovals)
                    "用量" -> OpenClawUsageTab(state = state, onRefresh = onRefreshUsage)
                    "技能" -> OpenClawSkillsTab(client = client, connected = state.ocState == OcConnectionState.CONNECTED)
                    "自动化" -> OpenClawCronTab(client = client, connected = state.ocState == OcConnectionState.CONNECTED)
                    "文件" -> OpenClawFilesTab(client = client, repo = repo, state = state, sessionKey = sessionKey)
                    "终端" -> OpenClawTerminalTab(client = client, connected = state.ocState == OcConnectionState.CONNECTED)
                    "语音" -> OpenClawVoiceTab(state = state, sessionKey = sessionKey, onSend = onSend)
                }
            }

            if (showManualSetup) {
                ManualOcSetupPanel(
                    initialUrl = state.settings.openClawUrl,
                    initialToken = state.settings.openClawToken,
                    initialSession = state.settings.openClawSession,
                    connected = state.ocState == OcConnectionState.CONNECTED,
                    onClose = { showManualSetup = false },
                    onDisconnect = { onDisconnect(false) },
                    onSave = { url, token, session ->
                        showManualSetup = false
                        onSaveOc(url, token, session)
                    }
                )
            }
        }
    }
}

@Composable
private fun RunningBlinkingDot() {
    val transition = rememberInfiniteTransition(label = "oc_running_dot")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "dot_alpha"
    )
    Box(
        modifier = Modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = alpha))
    )
}

@Composable
private fun SessionTag(text: String) {
    Text(
        text = text,
        fontSize = 9.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 4.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            .padding(horizontal = 3.dp, vertical = 1.dp)
    )
}

@Composable
private fun OpenClawOnboarding(
    state: LauncherUiState,
    onScan: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var session by remember { mutableStateOf("main") }
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Spacer(Modifier.height(18.dp))
        Text(stringResource(R.string.openclaw_connect_gateway_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Text(
            stringResource(R.string.openclaw_connect_gateway_desc),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        MinimalButton(stringResource(R.string.openclaw_scan_to_pair), onScan, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.openclaw_manual_connect), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MinimalInput(url, { url = it }, stringResource(R.string.openclaw_gateway_url_hint))
        MinimalInput(token, { token = it }, stringResource(R.string.openclaw_gateway_token_hint), password = true)
        MinimalInput(session, { session = it }, stringResource(R.string.openclaw_default_session_hint))
        MinimalButton(stringResource(R.string.openclaw_save_and_connect), { onSave(url, token, session) }, modifier = Modifier.fillMaxWidth())
        if (state.ocError != null) {
            Text(
                state.ocError,
                color = MaterialTheme.colorScheme.error,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.error.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun ManualOcSetupPanel(
    initialUrl: String,
    initialToken: String,
    initialSession: String,
    connected: Boolean,
    onClose: () -> Unit,
    onDisconnect: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var token by remember(initialToken) { mutableStateOf(initialToken) }
    var session by remember(initialSession) { mutableStateOf(initialSession) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = 12.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.openclaw_back), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable(onClick = onClose).padding(vertical = 4.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.openclaw_connection_settings), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.height(10.dp))
        MinimalInput(url, { url = it }, stringResource(R.string.openclaw_gateway_url))
        Spacer(Modifier.height(8.dp))
        MinimalInput(token, { token = it }, stringResource(R.string.openclaw_gateway_token), password = true)
        Spacer(Modifier.height(8.dp))
        MinimalInput(session, { session = it }, stringResource(R.string.openclaw_default_session_key))
        Spacer(Modifier.height(12.dp))
        MinimalButton(stringResource(R.string.openclaw_save_and_connect), { onSave(url, token, session) }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        MinimalButton(
            if (connected) stringResource(R.string.openclaw_disconnect_gateway_node) else stringResource(R.string.openclaw_reconnect_gateway_node),
            onDisconnect,
            outlined = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun OpenClawChatTab(
    state: LauncherUiState,
    sessionKey: String,
    onSend: (String) -> Unit,
    onAbort: () -> Unit,
    onRefresh: () -> Unit,
    onRetryOutbox: () -> Unit,
    onSelectSession: (String) -> Unit,
    onCreateSession: (String?, String?, String?) -> Unit,
    onDeleteSession: (String) -> Unit,
    onCompactSession: (String) -> Unit,
    onSetSessionMode: (String, String) -> Unit,
    onSetSessionModel: (String, String?) -> Unit,
    onSetSessionThinking: (String, String) -> Unit,
    onTogglePinSession: (String) -> Unit,
    onToggleMuteSession: (String) -> Unit,
    onRefreshSessions: () -> Unit,
    onOpenSessionList: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    var showSessions by remember { mutableStateOf(false) }
    var showNewSession by remember { mutableStateOf(false) }
    var newKey by remember { mutableStateOf("") }
    var newAgent by remember { mutableStateOf("") }
    var newLabel by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val streaming = state.ocStreaming[sessionKey].orEmpty()

    LaunchedEffect(state.ocMessages.size, streaming.length) {
        val total = state.ocMessages.size + if (streaming.isNotEmpty()) 1 else 0
        if (total > 0) runCatching { listState.animateScrollToItem(total - 1) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        val sessionRunning = state.ocRunningSessions.contains(sessionKey) || state.ocStreaming.containsKey(sessionKey)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
            if (sessionRunning) {
                RunningBlinkingDot()
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = stringResource(R.string.openclaw_session_prefix, sessionKey),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable {
                    showSessions = !showSessions
                    // 列表里的「总结」来自服务器，只在真正要看列表时才请求刷新
                    if (showSessions) onOpenSessionList()
                }.padding(vertical = 1.dp)
            )
            Text(
                stringResource(R.string.openclaw_refresh),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = onRefresh).padding(horizontal = 4.dp, vertical = 1.dp)
            )
            Text(
                stringResource(R.string.openclaw_new),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable { showNewSession = !showNewSession }.padding(horizontal = 4.dp, vertical = 1.dp)
            )
            Text(
                stringResource(R.string.openclaw_list),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable {
                    showSessions = !showSessions
                    if (showSessions) onOpenSessionList()
                }.padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }

        val currentSession = state.ocSessions.firstOrNull { it.key == sessionKey }
        val modelLocked = currentSession?.modelSelectionLocked == true
        val modelRef = inferOcSessionModelRef(currentSession)
        val selectedModel = state.ocModels.firstOrNull { it.ref == modelRef }
        val thinkingOffLabel = stringResource(R.string.openclaw_thinking_off)
        val thinkingLowLabel = stringResource(R.string.openclaw_thinking_low)
        val thinkingMediumLabel = stringResource(R.string.openclaw_thinking_medium)
        val thinkingHighLabel = stringResource(R.string.openclaw_thinking_high)
        val thinkingOptions = ocThinkingOptions(currentSession, selectedModel).ifEmpty {
            listOf(
                com.clickey.launcher.openclaw.OcThinkingLevel("off", thinkingOffLabel),
                com.clickey.launcher.openclaw.OcThinkingLevel("low", thinkingLowLabel),
                com.clickey.launcher.openclaw.OcThinkingLevel("medium", thinkingMediumLabel),
                com.clickey.launcher.openclaw.OcThinkingLevel("high", thinkingHighLabel)
            )
        }
        val currentThinking = resolveOcThinkingLevel(currentSession, selectedModel)
        var showModelMenu by remember { mutableStateOf(false) }
        var showThinkingMenu by remember { mutableStateOf(false) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (modelLocked) stringResource(R.string.openclaw_model_locked) else stringResource(R.string.openclaw_model_label, inferOcSessionModelName(currentSession, state.ocModels)),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = if (modelLocked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                        .clickable(enabled = !modelLocked) { showModelMenu = true }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                DropdownMenu(expanded = showModelMenu, onDismissRequest = { showModelMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.openclaw_follow_default), fontSize = 12.sp) },
                        onClick = {
                            showModelMenu = false
                            onSetSessionModel(sessionKey, null)
                        }
                    )
                    state.ocModels.filter { it.available != false }.forEach { model ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(model.name, fontSize = 12.sp)
                                    val sub = listOfNotNull(model.provider.takeIf { it.isNotBlank() }, model.id.takeIf { it != model.name })
                                        .joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(sub, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            },
                            onClick = {
                                showModelMenu = false
                                onSetSessionModel(sessionKey, model.ref)
                            }
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.openclaw_thinking_label, ocThinkingLabel(currentThinking, thinkingOptions.firstOrNull { it.id == currentThinking }?.label.orEmpty())),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                        .clickable { showThinkingMenu = true }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                DropdownMenu(expanded = showThinkingMenu, onDismissRequest = { showThinkingMenu = false }) {
                    thinkingOptions.forEach { opt ->
                        DropdownMenuItem(
                            text = { Text(ocThinkingLabel(opt.id, opt.label), fontSize = 12.sp) },
                            onClick = {
                                showThinkingMenu = false
                                onSetSessionThinking(sessionKey, opt.id)
                            }
                        )
                    }
                }
            }
        }

        if (showSessions) {
            val sessions = state.ocSessions.ifEmpty {
                listOf(OcSession(sessionKey, sessionKey, 0, 0))
            }
            val pinnedSet = state.settings.openClawPinnedSessions
            val mutedSet = state.settings.openClawMutedSessions
            val unmutedSet = state.settings.openClawUnmutedSessions
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    .verticalScroll(rememberScrollState())
                    .padding(6.dp)
            ) {
                sessions.forEach { s ->
                    val active = s.key == sessionKey
                    val running = state.ocRunningSessions.contains(s.key) || state.ocStreaming.containsKey(s.key)
                    val pinned = pinnedSet.contains(s.key)
                    val reminderKey = state.settings.openClawReminderSession.trim()
                    val muted = !unmutedSet.contains(s.key) &&
                        (mutedSet.contains(s.key) ||
                            (reminderKey.isNotEmpty() && s.key == reminderKey) ||
                            isOcDefaultMutedSession(s))
                    val summary = s.summary?.trim().orEmpty()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).clickable {
                                showSessions = false
                                onSelectSession(s.key)
                            }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (running) {
                                    RunningBlinkingDot()
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text(
                                    s.label.ifBlank { s.key },
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    color = if (active) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (pinned) SessionTag(stringResource(R.string.openclaw_tag_pinned))
                                if (s.key == state.settings.openClawDefaultSession) SessionTag(stringResource(R.string.openclaw_tag_default))
                                if (s.key == state.settings.openClawReminderSession) SessionTag(stringResource(R.string.openclaw_tag_reminder))
                                if (muted) SessionTag(stringResource(R.string.openclaw_tag_muted))
                            }
                            if (summary.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.openclaw_session_summary, summary),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 1.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${s.totalTokens} tok",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            if (pinned) stringResource(R.string.openclaw_unpin) else stringResource(R.string.openclaw_pin),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { onTogglePinSession(s.key) }.padding(horizontal = 4.dp)
                        )
                        Text(
                            if (muted) stringResource(R.string.openclaw_unmute) else stringResource(R.string.openclaw_mute),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { onToggleMuteSession(s.key) }.padding(horizontal = 4.dp)
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(stringResource(R.string.openclaw_refresh_list), { onRefreshSessions() }, outlined = true, compact = true)
                    MinimalButton(stringResource(R.string.openclaw_compact_session), { onCompactSession(sessionKey) }, outlined = true, compact = true)
                    MinimalButton(stringResource(R.string.openclaw_delete_session), { onDeleteSession(sessionKey) }, outlined = true, compact = true)
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.openclaw_permission_mode), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(
                        "read-only" to stringResource(R.string.openclaw_permission_readonly),
                        "guarded" to stringResource(R.string.openclaw_permission_guarded),
                        "workspace" to stringResource(R.string.openclaw_permission_workspace),
                        "full" to stringResource(R.string.openclaw_permission_full)
                    ).forEach { (mode, label) ->
                        val current = state.ocSessions.firstOrNull { it.key == sessionKey }?.permissionMode
                        MinimalButton(
                            label,
                            { onSetSessionMode(sessionKey, mode) },
                            outlined = current != mode,
                            compact = true
                        )
                    }
                }
            }
        }

        if (showNewSession) {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MinimalInput(newKey, { newKey = it }, stringResource(R.string.openclaw_new_session_key_hint))
                MinimalInput(newAgent, { newAgent = it }, stringResource(R.string.openclaw_agent_id_optional))
                MinimalInput(newLabel, { newLabel = it }, stringResource(R.string.openclaw_display_name_optional))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(stringResource(R.string.openclaw_create_session), {
                        onCreateSession(newKey.takeIf { it.isNotBlank() }, newAgent.takeIf { it.isNotBlank() }, newLabel.takeIf { it.isNotBlank() })
                        newKey = ""; newAgent = ""; newLabel = ""
                        showNewSession = false
                    }, compact = true)
                    MinimalButton(stringResource(R.string.openclaw_cancel), { showNewSession = false }, outlined = true, compact = true)
                }
            }
        }

        if (state.ocOutboxCount > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(stringResource(R.string.openclaw_outbox_pending, state.ocOutboxCount), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.openclaw_resend), fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.clickable(onClick = onRetryOutbox).padding(4.dp))
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(state.ocMessages, key = { it.id ?: "${it.timestamp}_${it.text.hashCode()}" }) { msg ->
                val isUser = msg.role == "user"
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (isUser) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.background
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when {
                                isUser -> stringResource(R.string.openclaw_role_you)
                                msg.role == "assistant" -> "Agent"
                                else -> msg.role
                            },
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (msg.pending) {
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.openclaw_sending), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (msg.failed) {
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.openclaw_send_failed), fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Spacer(Modifier.height(1.dp))
                    // 长消息默认折叠，避免一条回复刷满整屏
                    CollapsibleText(
                        text = msg.text,
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            lineHeight = 14.5.sp,
                            letterSpacing = (-0.35).sp,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        collapsedLines = OC_CHAT_COLLAPSED_LINES
                    )
                }
            }
            if (streaming.isNotEmpty() || state.ocLoading) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.openclaw_agent_generating), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(3.dp))
                        val streamText = streaming.ifEmpty { "…" }
                        val streamLines = streamText.lines()
                        if (streamLines.size > OC_STREAM_VISIBLE_LINES) {
                            Text(
                                stringResource(R.string.openclaw_stream_more_lines, streamLines.size - OC_STREAM_VISIBLE_LINES),
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = streamLines.takeLast(OC_STREAM_VISIBLE_LINES).joinToString("\n"),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outline,
            thickness = 0.5.dp,
            modifier = Modifier.padding(top = 2.dp)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 4.dp)
        ) {
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                modifier = Modifier.weight(1f).heightIn(min = 20.dp),
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onBackground,
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    lineHeight = 14.5.sp,
                    letterSpacing = (-0.35).sp
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (input.isNotBlank() && !state.ocLoading) {
                        onSend(input)
                        input = ""
                    }
                })
            )
            if (state.ocLoading) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.openclaw_stop),
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable(onClick = onAbort)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun OpenClawStatusTab(
    state: LauncherUiState,
    onRefreshHealth: () -> Unit,
    onDisconnect: (Boolean) -> Unit,
    onReconfigure: () -> Unit
) {
    val scroll = rememberScrollState()
    Column(modifier = Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoLine("Gateway", state.ocStatusText)
        InfoLine(stringResource(R.string.openclaw_node), "${state.ocNodeStatusText} (${state.ocNodeState.name})")
        state.ocHello?.let { hello ->
            InfoLine(stringResource(R.string.openclaw_server_version), hello.serverVersion ?: "-")
            InfoLine(stringResource(R.string.openclaw_server_name), hello.serverName ?: "-")
            InfoLine(stringResource(R.string.openclaw_role_scopes), "${hello.role} · ${hello.scopes.joinToString(", ")}")
            InfoLine(stringResource(R.string.openclaw_available_methods), hello.methods.size.toString())
            InfoLine(stringResource(R.string.openclaw_capabilities), hello.capabilities.joinToString(", ").ifBlank { "-" })
            InfoLine(stringResource(R.string.openclaw_main_session), hello.mainSessionKey ?: "-")
            InfoLine(stringResource(R.string.openclaw_max_attachment), hello.maxAttachmentBytes?.let { "${it / 1024 / 1024} MB" } ?: "-")
        }
        state.ocHealth?.let { health ->
            Spacer(Modifier.height(4.dp))
            Text("Health", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = health.toString(),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            MinimalButton(stringResource(R.string.openclaw_refresh_health), onRefreshHealth, outlined = true, compact = true)
            MinimalButton(stringResource(R.string.openclaw_connection_settings), onReconfigure, outlined = true, compact = true)
            MinimalButton(stringResource(R.string.openclaw_disconnect), { onDisconnect(false) }, outlined = true, compact = true)
            MinimalButton(stringResource(R.string.openclaw_unpair), { onDisconnect(true) }, outlined = true, compact = true)
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(92.dp))
        Text(value, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun OpenClawApprovalsTab(
    state: LauncherUiState,
    onResolve: (String, String, String) -> Unit,
    onRefresh: () -> Unit
) {
    LaunchedEffect(Unit) { onRefresh() }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            Text(stringResource(R.string.openclaw_pending_approvals, state.ocApprovals.size), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.openclaw_refresh), fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.clickable(onClick = onRefresh).padding(4.dp))
        }
        if (state.ocApprovals.isEmpty()) {
            Text(stringResource(R.string.openclaw_no_approvals), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 20.dp))
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                items(state.ocApprovals) { item -> ApprovalCard(item, onResolve) }
            }
        }
    }
}

@Composable
private fun ApprovalCard(item: OcApproval, onResolve: (String, String, String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(item.kind, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.detail.isNotBlank()) Text(item.detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (item.command.isNotBlank()) {
            Text(item.command, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onBackground)
        }
        if (!item.cwd.isNullOrBlank()) InfoLine(stringResource(R.string.openclaw_working_dir), item.cwd)
        if (!item.sessionKey.isNullOrBlank()) InfoLine(stringResource(R.string.openclaw_session_label), item.sessionKey)
        if (!item.host.isNullOrBlank()) InfoLine(stringResource(R.string.openclaw_host), item.host)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            MinimalButton(stringResource(R.string.openclaw_allow_once), { onResolve(item.id, "allow-once", item.kind) }, compact = true)
            if (item.allowAlwaysAvailable) {
                MinimalButton(stringResource(R.string.openclaw_allow_always), { onResolve(item.id, "allow-always", item.kind) }, outlined = true, compact = true)
            }
            MinimalButton(stringResource(R.string.openclaw_deny), { onResolve(item.id, "deny", item.kind) }, outlined = true, compact = true)
        }
    }
}

@Composable
private fun OpenClawUsageTab(state: LauncherUiState, onRefresh: () -> Unit) {
    LaunchedEffect(Unit) { onRefresh() }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.openclaw_usage_overview), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.openclaw_refresh), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable(onClick = onRefresh).padding(4.dp))
        }
        val totalTokens = state.ocSessions.sumOf { it.totalTokens }
        val totalCost = state.ocSessions.sumOf { it.estimatedCostUsd }
        InfoLine(stringResource(R.string.openclaw_total_sessions), state.ocSessions.size.toString())
        InfoLine(stringResource(R.string.openclaw_total_tokens), totalTokens.toString())
        InfoLine(stringResource(R.string.openclaw_estimated_cost), "$" + String.format(Locale.US, "%.4f", totalCost))
        state.ocUsage?.let { usage ->
            Text(
                text = usage.toString(),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.openclaw_usage_per_session), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.ocSessions.forEach { s ->
            Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                Text(s.label.ifBlank { s.key }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    "total ${s.totalTokens} · in ${s.inputTokens} · out ${s.outputTokens} · ctx ${s.contextTokens} · $${String.format(Locale.US, "%.4f", s.estimatedCostUsd)}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OpenClawSkillsTab(client: OpenClawClient, connected: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var skills by remember { mutableStateOf<List<OcSkill>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<OcSkillSearchResult>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }

    fun reload() {
        if (!connected) { status = context.getString(R.string.openclaw_not_connected); return }
        loading = true
        scope.launch {
            runCatching { client.skillsStatus() }
                .onSuccess { skills = it; status = "" }
                .onFailure { status = it.message ?: context.getString(R.string.openclaw_load_skills_failed) }
            loading = false
        }
    }
    LaunchedEffect(connected) { if (connected) reload() }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Skills", fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(if (loading) stringResource(R.string.openclaw_loading) else stringResource(R.string.openclaw_refresh), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable { reload() }.padding(4.dp))
        }
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                MinimalInput(query, { query = it }, stringResource(R.string.openclaw_search_skills_hint))
            }
            Spacer(Modifier.width(8.dp))
            MinimalButton(stringResource(R.string.openclaw_search), {
                if (query.isBlank()) return@MinimalButton
                scope.launch {
                    runCatching { client.skillsSearch(query) }
                        .onSuccess { results = it; status = if (it.isEmpty()) context.getString(R.string.openclaw_no_skills_found) else "" }
                        .onFailure { status = it.message ?: context.getString(R.string.openclaw_search_failed) }
                }
            }, compact = true)
        }
        results.forEach { r ->
            Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.name} (${r.slug})", fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                    MinimalButton(stringResource(R.string.openclaw_install), {
                        scope.launch {
                            runCatching { client.skillsInstall(r.slug) }
                                .onSuccess { status = context.getString(R.string.openclaw_installed, r.slug); reload() }
                                .onFailure { status = it.message ?: context.getString(R.string.openclaw_install_failed) }
                        }
                    }, compact = true)
                }
                if (r.description.isNotBlank()) Text(r.description, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.openclaw_installed_skills), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (skills.isEmpty() && connected && !loading) {
            Text(stringResource(R.string.openclaw_no_skills_permission), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        skills.forEach { sk ->
            Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(sk.name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                    Text(
                        if (sk.enabled) stringResource(R.string.openclaw_enabled) else stringResource(R.string.openclaw_disabled),
                        fontSize = 11.sp,
                        color = if (sk.enabled) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable {
                            scope.launch {
                                runCatching { client.skillsSetEnabled(sk.key, !sk.enabled) }
                                    .onSuccess { reload() }
                                    .onFailure { status = it.message ?: context.getString(R.string.openclaw_update_failed) }
                            }
                        }.padding(4.dp)
                    )
                }
                if (sk.description.isNotBlank()) Text(sk.description, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sk.missing.isNotEmpty()) Text(stringResource(R.string.openclaw_missing_dependencies, sk.missing.joinToString(", ")), fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun OpenClawCronTab(client: OpenClawClient, connected: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var jobs by remember { mutableStateOf<List<OcCronJob>>(emptyList()) }
    var runs by remember { mutableStateOf<List<OcCronRun>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var expr by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    fun reload() {
        if (!connected) { status = context.getString(R.string.openclaw_not_connected); return }
        scope.launch {
            runCatching {
                jobs = client.cronList()
                runs = client.cronRuns(limit = 20)
                status = ""
            }.onFailure { status = it.message ?: context.getString(R.string.openclaw_load_automation_failed) }
        }
    }
    LaunchedEffect(connected) { if (connected) reload() }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.openclaw_automation_jobs), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.openclaw_refresh), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable { reload() }.padding(4.dp))
            Text(stringResource(R.string.openclaw_new), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable { showAdd = !showAdd }.padding(4.dp))
        }
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        if (showAdd) {
            Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MinimalInput(name, { name = it }, stringResource(R.string.openclaw_job_name))
                MinimalInput(expr, { expr = it }, stringResource(R.string.openclaw_cron_expr_hint))
                MinimalInput(message, { message = it }, stringResource(R.string.openclaw_cron_payload_hint))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(stringResource(R.string.openclaw_add), {
                        if (name.isBlank() || expr.isBlank() || message.isBlank()) {
                            status = context.getString(R.string.openclaw_fill_all_fields)
                        } else {
                            scope.launch {
                                runCatching { client.cronAdd(name, "cron", expr, message) }
                                    .onSuccess {
                                        status = context.getString(R.string.openclaw_job_added)
                                        name = ""; expr = ""; message = ""; showAdd = false
                                        reload()
                                    }
                                    .onFailure { status = it.message ?: context.getString(R.string.openclaw_add_failed) }
                            }
                        }
                    }, compact = true)
                    MinimalButton(stringResource(R.string.openclaw_cancel), { showAdd = false }, outlined = true, compact = true)
                }
            }
        }
        if (jobs.isEmpty() && connected) {
            Text(stringResource(R.string.openclaw_no_jobs), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        jobs.forEach { job ->
            Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(job.name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                    Text(
                        if (job.enabled) stringResource(R.string.openclaw_enable) else stringResource(R.string.openclaw_pause),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.clickable {
                            scope.launch {
                                runCatching { client.cronSetEnabled(job, !job.enabled) }
                                    .onSuccess { reload() }
                                    .onFailure { status = it.message ?: context.getString(R.string.openclaw_update_failed) }
                            }
                        }.padding(4.dp)
                    )
                }
                val nextRunAtMs = job.nextRunAtMs
                val nextRunSuffix = if (nextRunAtMs != null) {
                    " · " + stringResource(R.string.openclaw_next_run, fmt.format(Date(nextRunAtMs)))
                } else ""
                Text(
                    "${job.scheduleText} · ${job.sessionTarget.ifBlank { "-" }}$nextRunSuffix",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (job.payloadText.isNotBlank()) {
                    CollapsibleText(
                        text = job.payloadText,
                        style = TextStyle(
                            fontSize = 11.sp,
                            lineHeight = 14.5.sp,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        collapsedLines = OC_CRON_PROMPT_COLLAPSED_LINES
                    )
                }
                val lastRunStatus = job.lastRunStatus
                if (lastRunStatus != null) {
                    val lastRunText = stringResource(R.string.openclaw_last_run, lastRunStatus) +
                        job.lastRunError?.let { err -> " · $err" }.orEmpty()
                    Text(
                        lastRunText,
                        fontSize = 10.sp,
                        color = if (job.lastRunError.isNullOrBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    MinimalButton(stringResource(R.string.openclaw_run_now), {
                        scope.launch {
                            runCatching { client.cronRun(job.id) }
                                .onSuccess { status = context.getString(R.string.openclaw_triggered, job.name); reload() }
                                .onFailure { status = it.message ?: context.getString(R.string.openclaw_run_failed) }
                        }
                    }, outlined = true, compact = true)
                    MinimalButton(stringResource(R.string.openclaw_delete), {
                        scope.launch {
                            runCatching { client.cronRemove(job.id) }
                                .onSuccess { reload() }
                                .onFailure { status = it.message ?: context.getString(R.string.openclaw_delete_failed) }
                        }
                    }, outlined = true, compact = true)
                }
            }
        }
        if (runs.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.openclaw_recent_runs), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            runs.forEach { run ->
                Text(
                    "${fmt.format(Date(run.startedAtMs ?: 0L))} · ${run.status}${if (run.summary.isNotBlank()) " · ${run.summary}" else ""}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OpenClawFilesTab(client: OpenClawClient, repo: OpenClawRepository, state: LauncherUiState, sessionKey: String) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var agents by remember { mutableStateOf<List<OcAgent>>(emptyList()) }
    var agentId by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<OcWorkspaceEntry>>(emptyList()) }
    var file by remember { mutableStateOf<OcWorkspaceFile?>(null) }
    var status by remember { mutableStateOf("") }
    val connected = state.ocState == OcConnectionState.CONNECTED

    fun loadDir(agent: String, dir: String) {
        scope.launch {
            runCatching { client.workspaceList(agent, dir) }
                .onSuccess { entries = it; path = dir; file = null; status = "" }
                .onFailure { status = it.message ?: context.getString(R.string.openclaw_read_workspace_failed) }
        }
    }
    LaunchedEffect(connected) {
        if (!connected) { status = context.getString(R.string.openclaw_not_connected); return@LaunchedEffect }
        runCatching { client.agentsListTyped() }
            .onSuccess { list ->
                agents = list
                val first = list.firstOrNull()?.id ?: "main"
                agentId = first
                loadDir(first, "")
            }
            .onFailure { status = it.message ?: context.getString(R.string.openclaw_load_agent_failed) }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.openclaw_workspace_files_readonly), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.openclaw_refresh), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable {
                if (agentId.isNotBlank()) loadDir(agentId, path)
            }.padding(4.dp))
        }
        if (agents.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                agents.forEach { a ->
                    MinimalButton(a.name, {
                        agentId = a.id
                        loadDir(a.id, "")
                    }, outlined = a.id != agentId, compact = true)
                }
            }
        }
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        val currentFile = file
        if (currentFile != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.openclaw_back_to_dir), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable {
                    file = null
                }.padding(vertical = 4.dp))
                Spacer(Modifier.width(10.dp))
                Text(currentFile.path, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            }
            if (currentFile.truncated) {
                Text(stringResource(R.string.openclaw_file_truncated), fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
            }
            MinimalButton(stringResource(R.string.openclaw_share_to_session), {
                scope.launch {
                    runCatching {
                        repo.shareFileToSession(
                            sessionKey,
                            currentFile.path.substringAfterLast('/'),
                            "text/plain",
                            currentFile.content.toByteArray(),
                            context.getString(R.string.openclaw_shared_file_title, currentFile.path)
                        )
                    }.onSuccess { status = context.getString(R.string.openclaw_sent_to_session, sessionKey) }
                        .onFailure { status = it.message ?: context.getString(R.string.openclaw_send_failed) }
                }
            }, outlined = true, compact = true)
            Text(
                currentFile.content,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp)
            )
        } else {
            if (path.isNotBlank()) {
                Text(stringResource(R.string.openclaw_current_dir, path), fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            entries.forEach { entry ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (agentId.isBlank()) return@clickable
                        val full = if (path.isBlank()) entry.path else "$path/${entry.name}"
                        if (entry.isDirectory) {
                            loadDir(agentId, full)
                        } else {
                            scope.launch {
                                runCatching { client.workspaceGet(agentId, full) }
                                    .onSuccess { file = it; status = "" }
                                    .onFailure { status = it.message ?: context.getString(R.string.openclaw_read_file_failed) }
                            }
                        }
                    }.padding(vertical = 6.dp)
                ) {
                    Text(if (entry.isDirectory) "▸" else "·", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(18.dp))
                    Text(entry.name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                    entry.size?.let { Text("${it}B", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

@Composable
private fun OpenClawTerminalTab(client: OpenClawClient, connected: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var sessionId by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        client.gatewayEvents.collect { (event, payload) ->
            val sid = payload["sessionId"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: ""
            if (event == "terminal.data" && (sessionId.isBlank() || sid.isBlank() || sid == sessionId)) {
                val data = payload["data"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
                output = (output + data).takeLast(20_000)
            } else if (event == "terminal.exit" && (sessionId.isBlank() || sid == sessionId)) {
                val code = payload["exitCode"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: "0"
                output += context.getString(R.string.openclaw_process_exited, code)
                sessionId = ""
            }
        }
    }
    LaunchedEffect(output.length) { runCatching { scrollState.animateScrollTo(scrollState.maxValue) } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            Text(
                if (sessionId.isBlank()) stringResource(R.string.openclaw_terminal_closed) else stringResource(R.string.openclaw_terminal_session, sessionId),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (sessionId.isBlank()) {
                MinimalButton(stringResource(R.string.openclaw_open_terminal), {
                    if (!connected) { status = context.getString(R.string.openclaw_not_connected); return@MinimalButton }
                    scope.launch {
                        runCatching { client.terminalOpen() }
                            .onSuccess { res ->
                                val sid = listOf("sessionId", "id", "terminalId").firstNotNullOfOrNull { key ->
                                    res[key]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                                } ?: (res["session"] as? kotlinx.serialization.json.JsonObject)?.get("id")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                                if (sid.isNullOrBlank()) status = context.getString(R.string.openclaw_no_terminal_id) else {
                                    sessionId = sid
                                    status = ""
                                    output = ""
                                }
                            }
                            .onFailure { status = it.message ?: context.getString(R.string.openclaw_open_terminal_failed) }
                    }
                }, compact = true)
            } else {
                MinimalButton(stringResource(R.string.openclaw_close), {
                    scope.launch {
                        runCatching { client.terminalClose(sessionId) }
                        sessionId = ""
                    }
                }, outlined = true, compact = true)
            }
        }
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            text = if (output.isBlank()) stringResource(R.string.openclaw_terminal_placeholder) else output,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(8.dp)
                .verticalScroll(scrollState)
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Box(modifier = Modifier.weight(1f)) {
                MinimalInput(input, { input = it }, stringResource(R.string.openclaw_terminal_input_hint), onSubmit = {
                    if (sessionId.isBlank() || input.isBlank()) return@MinimalInput
                    val cmd = input
                    input = ""
                    scope.launch {
                        runCatching { client.terminalInput(sessionId, cmd + "\n") }
                            .onFailure { status = it.message ?: context.getString(R.string.openclaw_send_failed) }
                    }
                })
            }
            Spacer(Modifier.width(8.dp))
            MinimalButton(stringResource(R.string.openclaw_send), {
                if (sessionId.isBlank() || input.isBlank()) return@MinimalButton
                val cmd = input
                input = ""
                scope.launch {
                    runCatching { client.terminalInput(sessionId, cmd + "\n") }
                        .onFailure { status = it.message ?: context.getString(R.string.openclaw_send_failed) }
                }
            }, compact = true)
        }
    }
}

@Composable
private fun OpenClawVoiceTab(state: LauncherUiState, sessionKey: String, onSend: (String) -> Unit) {
    val context = LocalContext.current
    var listening by remember { mutableStateOf(false) }
    var recognized by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var autoSpeak by remember { mutableStateOf(false) }
    var ttsReady by remember { mutableStateOf(false) }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var lastSpokenCount by remember { mutableStateOf(-1) }

    DisposableEffect(Unit) {
        val engine = TextToSpeech(context) { code ->
            ttsReady = code == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.getDefault()
            }
        }
        tts = engine
        onDispose {
            runCatching { engine.stop(); engine.shutdown() }
            runCatching { recognizer?.destroy() }
        }
    }

    LaunchedEffect(autoSpeak, state.ocMessages.size) {
        if (!autoSpeak || !ttsReady || state.ocMessages.size == lastSpokenCount) return@LaunchedEffect
        val last = state.ocMessages.lastOrNull() ?: return@LaunchedEffect
        if (last.role == "assistant" && !last.pending) {
            lastSpokenCount = state.ocMessages.size
            tts?.speak(last.text, TextToSpeech.QUEUE_FLUSH, null, "oc_${last.timestamp}")
        }
    }

    fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = context.getString(R.string.openclaw_speech_unsupported)
            return
        }
        runCatching {
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
            r.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) { listening = true; status = context.getString(R.string.openclaw_listening_status) }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { listening = false }
                override fun onError(error: Int) {
                    listening = false
                    status = context.getString(R.string.openclaw_speech_failed, error)
                }
                override fun onResults(results: android.os.Bundle?) {
                    listening = false
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    recognized = text
                    status = if (text.isBlank()) context.getString(R.string.openclaw_no_speech_text) else context.getString(R.string.openclaw_speech_recognized)
                }
                override fun onPartialResults(partialResults: android.os.Bundle?) {
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) recognized = text
                }
                override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            r.startListening(intent)
        }.onFailure {
            listening = false
            status = context.getString(R.string.openclaw_speech_start_failed, it.message.orEmpty())
        }
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else status = context.getString(R.string.openclaw_mic_permission_denied)
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.openclaw_voice_title), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground)
        Text(stringResource(R.string.openclaw_voice_desc, sessionKey), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(if (listening) stringResource(R.string.openclaw_listening) else stringResource(R.string.openclaw_start_voice_input), {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    startListening()
                } else {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }, enabled = !listening)
            MinimalButton(if (autoSpeak) stringResource(R.string.openclaw_auto_speak_on) else stringResource(R.string.openclaw_auto_speak_off), { autoSpeak = !autoSpeak }, outlined = true)
        }
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MinimalInput(recognized, { recognized = it }, stringResource(R.string.openclaw_recognized_editable))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(stringResource(R.string.openclaw_send_to_session), {
                if (recognized.isBlank()) return@MinimalButton
                onSend(recognized.trim())
                recognized = ""
                status = context.getString(R.string.openclaw_sent)
            })
            MinimalButton(stringResource(R.string.openclaw_speak_last_reply), {
                val last = state.ocMessages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }
                if (last == null) status = context.getString(R.string.openclaw_no_reply_to_speak)
                else if (!ttsReady) status = context.getString(R.string.openclaw_tts_not_ready)
                else {
                    tts?.speak(last.text, TextToSpeech.QUEUE_FLUSH, null, "oc_manual")
                    status = context.getString(R.string.openclaw_speaking)
                }
            }, outlined = true)
        }
        Text(stringResource(R.string.openclaw_voice_wake_note), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 长文本默认折叠成 collapsedLines 行，行尾跟一个「展开 / 收起」开关。
 * 用文本实际布局结果判断是否溢出，纯段落（无换行）的长回复也能正确折叠。
 */
@Composable
private fun CollapsibleText(
    text: String,
    style: TextStyle,
    collapsedLines: Int,
    modifier: Modifier = Modifier
) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column(modifier = modifier) {
        Text(
            text = text,
            style = style,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout ->
                if (!expanded) overflows = layout.hasVisualOverflow
            }
        )
        if (overflows || expanded) {
            Text(
                text = if (expanded) stringResource(R.string.openclaw_collapse) else stringResource(R.string.openclaw_expand_with_count, text.length),
                fontFamily = JetBrainsMono,
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
                letterSpacing = (-0.3).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 2.dp, vertical = 1.dp)
            )
        }
    }
}
