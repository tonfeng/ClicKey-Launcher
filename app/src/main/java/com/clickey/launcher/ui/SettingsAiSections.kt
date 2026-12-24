package com.clickey.launcher.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.R
import com.clickey.launcher.cli.CliAuthMode
import com.clickey.launcher.cli.CliAuthStatus
import com.clickey.launcher.cli.ExtensionInstanceState
import com.clickey.launcher.cli.ExtensionNetworkMode
import com.clickey.launcher.cli.InstanceStatus
import com.clickey.launcher.cli.CliExtensionAuth
import com.clickey.launcher.cli.AiContextPolicy
import com.clickey.launcher.cli.AiSessionMemory
import com.clickey.launcher.cli.CliExtensionRuntime
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.AiRuntimeMode
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.SafFileAccess
import com.clickey.launcher.data.SafRoot
import com.clickey.launcher.data.capabilityLevel
import com.clickey.launcher.data.exposedNodeCommands
import com.clickey.launcher.data.hasSystemGrant
import com.clickey.launcher.service.NotificationMonitorService
import com.clickey.launcher.tool.LocationPluginClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun AiIntegrationSettings(
    state: LauncherUiState,
    extensions: List<ExtensionEntity>,
    onLocalModeChange: (Boolean) -> Unit,
    onAiRuntimeModeChange: (AiRuntimeMode) -> Unit,
    onSaveOc: (String, String, String) -> Unit,
    onPairCode: (String) -> Unit = {},
    onDisconnectOc: (Boolean) -> Unit = {},
    onActiveCliChange: (String) -> Unit,
    onContextWindowChange: (Int) -> Unit,
    onOpenCliSettings: () -> Unit,
    onOpenSkillSettings: () -> Unit = {},
    onSetDefaultOcSession: (String) -> Unit = {},
    onSetReminderOcSession: (String) -> Unit = {},
    onSetNotificationOcSession: (String) -> Unit = {},
    onRefreshOcSessions: () -> Unit = {}
) {
    val settings = state.settings
    val local = settings.localMode
    val aiCliExts = remember(extensions) { CliExtensionRuntime.aiCapableExtensions(extensions) }
    val selectedCli = aiCliExts.firstOrNull { it.alias == settings.activeCliAlias } ?: aiCliExts.firstOrNull()

    SectionLabel(stringResource(R.string.settings_ai_integration))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MinimalButton(stringResource(R.string.settings_local_mode), { onLocalModeChange(true) }, outlined = !local, modifier = Modifier.weight(1f))
        MinimalButton(stringResource(R.string.settings_ai_integration_mode), { onLocalModeChange(false) }, outlined = local, modifier = Modifier.weight(1f))
    }
    SettingsCaption(
        if (local) stringResource(R.string.settings_local_mode_hint)
        else stringResource(R.string.settings_ai_mode_hint),
        modifier = Modifier.padding(top = 6.dp)
    )

    if (!local) {
        Spacer(Modifier.height(16.dp))
        SettingsItemTitle(stringResource(R.string.settings_ai_source))
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(
                "OpenClaw",
                { onAiRuntimeModeChange(AiRuntimeMode.OPENCLAW) },
                outlined = settings.aiRuntimeMode != AiRuntimeMode.OPENCLAW,
                modifier = Modifier.weight(1f)
            )
            MinimalButton(
                "CLI",
                { onAiRuntimeModeChange(AiRuntimeMode.CLI) },
                outlined = settings.aiRuntimeMode != AiRuntimeMode.CLI,
                enabled = aiCliExts.isNotEmpty(),
                modifier = Modifier.weight(1f)
            )
        }

        if (settings.aiRuntimeMode == AiRuntimeMode.OPENCLAW) {
            var showOcDetail by rememberSaveable { mutableStateOf(false) }
            var showScanner by remember { mutableStateOf(false) }
            if (showScanner) {
                androidx.compose.ui.window.Dialog(
                    onDismissRequest = { showScanner = false },
                    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    com.clickey.launcher.openclaw.QrScannerOverlay(
                        onDismiss = { showScanner = false },
                        onScanned = { code ->
                            showScanner = false
                            onPairCode(code)
                        }
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            if (!showOcDetail) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED) "● " else "○ ",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = stringResource(R.string.settings_connection_status, state.ocStatusText),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        color = if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED)
                            MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (settings.openClawUrl.isNotBlank()) {
                    SettingsCaption(
                        stringResource(
                            R.string.settings_oc_url_session,
                            settings.openClawUrl,
                            settings.openClawSession.ifBlank { "main" }
                        ),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    if (settings.openClawDefaultSession.isNotBlank() || settings.openClawReminderSession.isNotBlank()) {
                        val mainSessionLabel = stringResource(R.string.settings_oc_main_session)
                        val defaultChatLabel = if (settings.openClawDefaultSession.isNotBlank()) {
                            stringResource(R.string.settings_oc_default_chat, settings.openClawDefaultSession)
                        } else null
                        val reminderLabel = if (settings.openClawReminderSession.isNotBlank()) {
                            stringResource(R.string.settings_oc_reminder, settings.openClawReminderSession)
                        } else null
                        val notificationLabel = stringResource(
                            R.string.settings_oc_notification_delivery,
                            settings.openClawNotificationSession.ifBlank { mainSessionLabel }
                        )
                        SettingsCaption(
                            listOfNotNull(defaultChatLabel, reminderLabel, notificationLabel).joinToString(" · "),
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                } else {
                    SettingsCaption(stringResource(R.string.settings_oc_not_connected_hint), modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (settings.openClawUrl.isBlank()) {
                        MinimalButton(stringResource(R.string.settings_scan_to_pair), { showScanner = true }, modifier = Modifier.weight(1f))
                    } else {
                        // 已配对就不再提供扫码入口，这个位置给「重新连接 / 断开连接」
                        MinimalButton(
                            if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED)
                                stringResource(R.string.settings_disconnect)
                            else stringResource(R.string.settings_reconnect),
                            { onDisconnectOc(false) },
                            outlined = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    MinimalButton(stringResource(R.string.settings_connection_settings), { showOcDetail = true }, outlined = true, modifier = Modifier.weight(1f))
                }
                if (state.ocError != null) {
                    Text(
                        text = stringResource(R.string.settings_connection_notice, state.ocError),
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.08f))
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.settings_back),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { showOcDetail = false }.padding(vertical = 4.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.settings_openclaw_connection_settings), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.settings_connection_status, state.ocStatusText),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED)
                        MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant
                )
                var url by rememberSaveable(settings.openClawUrl) { mutableStateOf(settings.openClawUrl) }
                var token by rememberSaveable(settings.openClawToken) { mutableStateOf(settings.openClawToken) }
                var session by rememberSaveable(settings.openClawSession) { mutableStateOf(settings.openClawSession) }
                // 已配对后锁定连接配置，避免误触覆盖 bootstrap/password/TLS 指纹
                val paired = settings.openClawUrl.isNotBlank()
                SettingsField(stringResource(R.string.settings_gateway_address_pairing_code)) {
                    MinimalInput(url, { url = it }, "ws://192.168.x.x:18789", enabled = !paired)
                }
                SettingsField("Gateway Token") {
                    MinimalInput(token, { token = it }, stringResource(R.string.settings_gateway_token_hint), password = true, enabled = !paired)
                }
                SettingsField(stringResource(R.string.settings_default_session_key)) {
                    MinimalInput(session, { session = it }, stringResource(R.string.settings_default_session_key_hint), enabled = !paired)
                }
                if (paired) {
                    SettingsCaption(
                        stringResource(R.string.settings_paired_locked_hint),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Spacer(Modifier.height(6.dp))
                LaunchedEffect(showOcDetail, state.ocState) {
                    if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED &&
                        state.ocSessions.isEmpty()
                    ) onRefreshOcSessions()
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SettingsCaption(stringResource(R.string.settings_special_sessions), modifier = Modifier.weight(1f))
                    Text(
                        stringResource(R.string.settings_refresh_sessions),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clickable { onRefreshOcSessions() }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
                OcSpecialSessionSelector(
                    label = stringResource(R.string.settings_default_chat_session),
                    selectedKey = settings.openClawDefaultSession,
                    sessions = state.ocSessions,
                    onSelect = onSetDefaultOcSession
                )
                OcSpecialSessionSelector(
                    label = stringResource(R.string.settings_reminder_session),
                    selectedKey = settings.openClawReminderSession,
                    sessions = state.ocSessions,
                    onSelect = onSetReminderOcSession
                )
                OcSpecialSessionSelector(
                    label = stringResource(R.string.settings_notification_session),
                    selectedKey = settings.openClawNotificationSession,
                    sessions = state.ocSessions,
                    emptyLabel = stringResource(R.string.settings_main_session_default),
                    onSelect = onSetNotificationOcSession
                )
                Spacer(Modifier.height(10.dp))
                if (!paired) {
                    MinimalButton(stringResource(R.string.settings_connect), { onSaveOc(url, token, session) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    MinimalButton(
                        if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED)
                            stringResource(R.string.settings_disconnect)
                        else stringResource(R.string.settings_reconnect),
                        { onDisconnectOc(false) },
                        outlined = true,
                        modifier = Modifier.weight(1f),
                        enabled = paired
                    )
                    MinimalButton(stringResource(R.string.settings_unpair), { onDisconnectOc(true) }, outlined = true, modifier = Modifier.weight(1f), enabled = paired)
                }
                val context = LocalContext.current
                val nodeCmds = exposedNodeCommands(settings.capabilityLevels, localMode = false) { cap ->
                    hasSystemGrant(context, cap)
                }
                SettingsCaption(
                    pluralStringResource(R.plurals.settings_node_commands_desc, nodeCmds.size, nodeCmds.size),
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        } else {
            Spacer(Modifier.height(14.dp))
            SettingsItemTitle(stringResource(R.string.settings_ai_chat_source))
            Spacer(Modifier.height(8.dp))
            if (aiCliExts.isEmpty()) {
                SettingsCaption(stringResource(R.string.settings_no_ai_cli_ext_hint))
            } else {
                CliExtensionSelector(
                    options = aiCliExts,
                    selected = selectedCli,
                    onSelect = { onActiveCliChange(it.alias) }
                )
                selectedCli?.let { ext ->
                    val auth = settings.cliAuths[ext.alias] ?: CliExtensionAuth()
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenCliSettings)
                            .padding(vertical = 4.dp)
                    ) {
                        Text(
                            text = if (auth.isReady) "● ${auth.statusLabel}" else "○ ${auth.statusLabel}",
                            fontSize = 12.sp,
                            color = if (auth.isReady) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.settings_configure),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (settings.aiRuntimeMode == AiRuntimeMode.CLI) {
                Spacer(Modifier.height(10.dp))
                var ctxInput by rememberSaveable(settings.aiContextWindowTokens) {
                    mutableStateOf(if (settings.aiContextWindowTokens > 0) settings.aiContextWindowTokens.toString() else "")
                }
                val autoWindow = remember(selectedCli?.alias, selectedCli?.target) {
                    AiContextPolicy.inferContextWindowTokens(
                        selectedCli?.let { "${it.alias} ${it.target}" }.orEmpty()
                    )
                }
                SettingsField(stringResource(R.string.settings_context_window)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            MinimalInput(
                                ctxInput,
                                { v -> ctxInput = v.filter { it.isDigit() }.take(8) },
                                stringResource(
                                    R.string.settings_context_window_auto,
                                    AiSessionMemory.formatTokenCount(autoWindow)
                                )
                            )
                        }
                        MinimalButton(
                            stringResource(R.string.settings_save),
                            { onContextWindowChange(ctxInput.toIntOrNull() ?: 0) },
                            outlined = true
                        )
                    }
                }
                SettingsCaption(
                    stringResource(R.string.settings_context_window_hint),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            val cliExtCount = extensions.count { it.type == "cli" || CliExtensionRuntime.isAiCapable(it) }
            SettingsNavRow(
                title = stringResource(R.string.settings_install_manage_cli_ext),
                subtitle = pluralStringResource(R.plurals.settings_cli_ext_count_subtitle, cliExtCount, cliExtCount),
                onClick = onOpenCliSettings
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)
            SettingsNavRow(
                title = stringResource(R.string.settings_skill_management),
                subtitle = stringResource(R.string.settings_skill_management_desc),
                onClick = onOpenSkillSettings
            )
        }
    }
}

@Composable
internal fun CliExtensionsSettingsScreen(
    state: LauncherUiState,
    extensions: List<ExtensionEntity>,
    onBack: () -> Unit,
    onSaveCliAuth: (String, CliExtensionAuth, (Boolean, String) -> Unit) -> Unit,
    onOpenAdvanced: (String) -> Unit,
    onInstallExt: (String, (String) -> Unit) -> Unit,
    onSetExtFlags: (String, Boolean?, Boolean?, String?, Boolean?, Int?, Int?) -> Unit = { _, _, _, _, _, _, _ -> },
    extensionInstances: Map<String, ExtensionInstanceState> = emptyMap(),
    onStartExt: (String, (String) -> Unit) -> Unit = { _, _ -> },
    onStopExt: (String, (String) -> Unit) -> Unit = { _, _ -> },
    onSetAllowAiCreate: (Boolean) -> Unit = {}
) {
    val cliExts = remember(extensions) {
        extensions.filter { it.type == "cli" || CliExtensionRuntime.isAiCapable(it) }
    }
    val settings = state.settings
    ModuleScaffold(title = stringResource(R.string.settings_cli_extensions_title), onBack = onBack) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item {
                SectionLabel(stringResource(R.string.settings_ai_create_permission))
                MinimalButton(
                    text = if (settings.allowAiCreateExtensions) stringResource(R.string.settings_allow_ai_create_on)
                    else stringResource(R.string.settings_allow_ai_create_off),
                    onClick = { onSetAllowAiCreate(!settings.allowAiCreateExtensions) },
                    outlined = !settings.allowAiCreateExtensions,
                    compact = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsCaption(
                    stringResource(R.string.settings_allow_ai_create_desc),
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), thickness = 0.5.dp)
                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(R.string.settings_install_extension))
                InstallExtensionCard(onInstall = onInstallExt)
            }
            item {
                Spacer(Modifier.height(20.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), thickness = 0.5.dp)
                Spacer(Modifier.height(16.dp))
                SectionLabel(stringResource(R.string.settings_extension_config_count, cliExts.size))
                SettingsCaption(stringResource(R.string.settings_extension_config_desc))
                Spacer(Modifier.height(8.dp))
            }
            if (cliExts.isEmpty()) {
                item {
                    SettingsCaption(stringResource(R.string.settings_no_cli_ext_hint))
                }
            }
            items(cliExts.size, key = { cliExts[it].alias }) { index ->
                val ext = cliExts[index]
                val auth = settings.cliAuths[ext.alias] ?: CliExtensionAuth()
                val isActive = settings.aiRuntimeMode == AiRuntimeMode.CLI && ext.alias == settings.activeCliAlias
                val inst = extensionInstances[ext.alias] ?: ExtensionInstanceState(ext.alias)
                var expanded by rememberSaveable(ext.alias) { mutableStateOf(isActive && !auth.isReady) }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = !expanded }
                            .padding(vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "/${ext.alias}",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                if (isActive) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.settings_current_ai), fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (inst.status != InstanceStatus.STOPPED || ext.backgroundAllowed) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        inst.statusLabel,
                                        fontSize = 10.5.sp,
                                        color = when (inst.status) {
                                            InstanceStatus.RUNNING -> MaterialTheme.colorScheme.primary
                                            InstanceStatus.EXITED -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                auth.statusLabel,
                                fontSize = 11.5.sp,
                                color = if (auth.isReady) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onBackground
                            )
                        }
                        Text(
                            if (expanded) "▾" else "▸",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                    if (expanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MinimalButton(
                                    text = if (ext.aiExposed) stringResource(R.string.settings_ai_callable_on)
                                    else stringResource(R.string.settings_ai_callable_off),
                                    onClick = { onSetExtFlags(ext.alias, !ext.aiExposed, null, null, null, null, null) },
                                    outlined = !ext.aiExposed,
                                    compact = true,
                                    modifier = Modifier.weight(1f)
                                )
                                MinimalButton(
                                    text = if (ext.allowAiWrite) stringResource(R.string.settings_ai_write_files_on)
                                    else stringResource(R.string.settings_ai_write_files_off),
                                    onClick = { onSetExtFlags(ext.alias, ext.aiExposed, !ext.allowAiWrite, null, null, null, null) },
                                    outlined = !ext.allowAiWrite,
                                    compact = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            val currentNetMode = ExtensionNetworkMode.from(ext.networkMode)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ExtensionNetworkMode.entries.forEach { mode ->
                                    val selected = currentNetMode == mode
                                    MinimalButton(
                                        text = stringResource(mode.labelRes()),
                                        onClick = { onSetExtFlags(ext.alias, null, null, mode.name.lowercase(), null, null, null) },
                                        outlined = !selected,
                                        compact = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            MinimalButton(
                                text = if (ext.backgroundAllowed) stringResource(R.string.settings_allow_background_on)
                                else stringResource(R.string.settings_allow_background_off),
                                onClick = { onSetExtFlags(ext.alias, null, null, null, !ext.backgroundAllowed, null, null) },
                                outlined = !ext.backgroundAllowed,
                                compact = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            SettingsCaption(
                                stringResource(R.string.settings_network_mode_desc),
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            if (ext.backgroundAllowed || inst.status != InstanceStatus.STOPPED) {
                                Spacer(Modifier.height(8.dp))
                                ExtensionInstancePanel(
                                    ext = ext,
                                    inst = inst,
                                    onSetPorts = { internal, external -> onSetExtFlags(ext.alias, null, null, null, null, internal, external) },
                                    onStart = onStartExt,
                                    onStop = onStopExt
                                )
                            }
                        }
                        CliKeyConfigCard(
                            ext = ext,
                            auth = auth,
                            onSave = { next, cb -> onSaveCliAuth(ext.alias, next, cb) },
                            onOpenAdvanced = { onOpenAdvanced(ext.alias) }
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)
                }
            }
            item {
                Spacer(Modifier.height(20.dp))
                SectionLabel(stringResource(R.string.settings_management_commands_title))
                SettingsCaption(stringResource(R.string.settings_management_commands))
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ExtensionInstancePanel(
    ext: ExtensionEntity,
    inst: ExtensionInstanceState,
    onSetPorts: (Int, Int) -> Unit,
    onStart: (String, (String) -> Unit) -> Unit,
    onStop: (String, (String) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val isNat = ExtensionNetworkMode.from(ext.networkMode) == ExtensionNetworkMode.NAT
    var portText by remember(ext.alias, ext.servicePort) {
        mutableStateOf(if (ext.servicePort > 0) ext.servicePort.toString() else "")
    }
    var natPortText by remember(ext.alias, ext.natExternalPort) {
        mutableStateOf(if (ext.natExternalPort > 0) ext.natExternalPort.toString() else "")
    }
    var busy by remember(ext.alias) { mutableStateOf(false) }
    var showLogs by remember(ext.alias) { mutableStateOf(false) }
    var feedback by remember(ext.alias) { mutableStateOf("") }

    fun savePorts() {
        val p = portText.toIntOrNull() ?: 0
        val np = natPortText.toIntOrNull() ?: 0
        if ((p != 0 && p !in 1..65535) || (np != 0 && np !in 1..65535)) {
            feedback = context.getString(R.string.settings_port_range_error)
            return
        }
        if (isNat && np != 0 && np == p) {
            feedback = context.getString(R.string.settings_port_conflict_error)
            return
        }
        onSetPorts(p, np)
        feedback = context.getString(R.string.settings_port_saved)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                inst.statusLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = when (inst.status) {
                    InstanceStatus.RUNNING -> MaterialTheme.colorScheme.primary
                    InstanceStatus.EXITED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.weight(1f)
            )
            if (inst.pid > 0 && inst.isActive) {
                Text("PID ${inst.pid}", fontFamily = JetBrainsMono, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (inst.isActive && inst.localUrl.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_loopback_address, inst.localUrl),
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (inst.lanUrl.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(R.string.settings_lan_address, inst.lanUrl),
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(inst.lanUrl))) }
                    }
                )
            }
        }
        if (inst.message.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            SettingsCaption(inst.message)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MinimalInput(
                value = portText,
                onChange = { portText = it.filter(Char::isDigit).take(5) },
                placeholder = if (isNat) stringResource(R.string.settings_internal_port_auto)
                else stringResource(R.string.settings_fixed_port_auto),
                modifier = Modifier.weight(1f),
                onSubmit = { savePorts() }
            )
            if (isNat) {
                MinimalInput(
                    value = natPortText,
                    onChange = { natPortText = it.filter(Char::isDigit).take(5) },
                    placeholder = stringResource(R.string.settings_nat_external_port_auto),
                    modifier = Modifier.weight(1f),
                    onSubmit = { savePorts() }
                )
            }
            MinimalButton(
                text = stringResource(R.string.settings_save),
                onClick = { savePorts() },
                outlined = true,
                compact = true
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!inst.isActive) {
                MinimalButton(
                    text = if (busy) stringResource(R.string.settings_starting) else stringResource(R.string.settings_start_instance),
                    onClick = {
                        if (busy) return@MinimalButton
                        busy = true
                        onStart(ext.alias) { msg -> feedback = msg; busy = false }
                    },
                    enabled = !busy,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            } else {
                MinimalButton(
                    text = stringResource(R.string.settings_force_stop),
                    onClick = {
                        onStop(ext.alias) { msg -> feedback = msg }
                    },
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            }
            MinimalButton(
                text = if (showLogs) stringResource(R.string.settings_hide_logs) else stringResource(R.string.settings_view_logs),
                onClick = { showLogs = !showLogs },
                outlined = true,
                compact = true,
                modifier = Modifier.weight(1f)
            )
        }
        if (feedback.isNotBlank()) {
            SettingsCaption(feedback, modifier = Modifier.padding(top = 6.dp))
        }
        if (showLogs) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = inst.logs.takeLast(60).joinToString("\n").ifBlank { stringResource(R.string.settings_no_logs) },
                fontFamily = JetBrainsMono,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .background(MaterialTheme.colorScheme.background)
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp)
            )
        }
    }
}

@Composable
private fun InstallExtensionCard(onInstall: (String, (String) -> Unit) -> Unit) {
    var source by rememberSaveable { mutableStateOf("") }
    var installing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            installing = true
            onInstall(uri.toString()) { msg ->
                result = msg
                installing = false
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(12.dp)
    ) {
        SettingsCaption(stringResource(R.string.settings_install_ext_desc))
        Spacer(Modifier.height(8.dp))
        MinimalInput(source, { source = it }, stringResource(R.string.settings_install_ext_placeholder))
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(
                text = if (installing) stringResource(R.string.settings_installing)
                else stringResource(R.string.settings_install_extension),
                onClick = {
                    if (source.isBlank() || installing) return@MinimalButton
                    installing = true
                    onInstall(source.trim()) { msg ->
                        result = msg
                        installing = false
                        if (msg.startsWith("已安装扩展")) source = ""
                    }
                },
                enabled = !installing && source.isNotBlank(),
                compact = true,
                modifier = Modifier.weight(1f)
            )
            MinimalButton(
                text = stringResource(R.string.settings_choose_local_file),
                onClick = { filePicker.launch(arrayOf("application/zip", "application/gzip", "application/json", "application/javascript", "text/*", "*/*")) },
                outlined = true,
                enabled = !installing,
                compact = true,
                modifier = Modifier.weight(1f)
            )
        }
        if (result.isNotBlank()) {
            SettingsCaption(result, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun CliExtensionSelector(
    options: List<ExtensionEntity>,
    selected: ExtensionEntity?,
    onSelect: (ExtensionEntity) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        MinimalButton(
            text = if (selected != null) "/${selected.alias}  ▾" else stringResource(R.string.settings_select_cli_ext_placeholder),
            onClick = { expanded = true },
            outlined = true,
            modifier = Modifier.fillMaxWidth()
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(MaterialTheme.colorScheme.surface)
        ) {
            options.forEach { ext ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("/${ext.alias}", fontFamily = JetBrainsMono, fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground)
                            Text(ext.target, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(ext)
                    }
                )
            }
        }
    }
}

@Composable
private fun CliKeyConfigCard(
    ext: ExtensionEntity,
    auth: CliExtensionAuth,
    onSave: (CliExtensionAuth, (Boolean, String) -> Unit) -> Unit,
    onOpenAdvanced: () -> Unit
) {
    var apiKey by remember(ext.alias, auth.apiKey) { mutableStateOf(auth.apiKey) }
    var saving by remember(ext.alias) { mutableStateOf(false) }
    var feedback by remember(ext.alias) { mutableStateOf<String?>(null) }
    var feedbackOk by remember(ext.alias) { mutableStateOf(false) }
    val dirty = apiKey.trim() != auth.apiKey

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = auth.statusLabel,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (auth.isReady) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (auth.mode == CliAuthMode.OAUTH) {
            SettingsCaption(stringResource(R.string.settings_oauth_login_hint), modifier = Modifier.padding(top = 4.dp))
        } else {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.settings_api_key), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            MinimalInput(
                apiKey,
                { apiKey = it; feedback = null },
                if (auth.apiKey.isNotBlank()) stringResource(R.string.settings_api_key_saved_hint)
                else stringResource(R.string.settings_api_key_input_hint),
                password = true
            )
            Spacer(Modifier.height(10.dp))
            MinimalButton(
                text = if (saving) stringResource(R.string.settings_saving_login)
                else stringResource(R.string.settings_save_key),
                onClick = {
                    if (saving) return@MinimalButton
                    saving = true
                    feedback = null
                    onSave(auth.copy(mode = CliAuthMode.API_KEY, apiKey = apiKey.trim())) { ok, msg ->
                        saving = false
                        feedbackOk = ok
                        feedback = msg
                    }
                },
                enabled = !saving && (dirty || auth.apiKey.isNotBlank()),
                compact = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (feedback != null) {
                Text(
                    text = feedback.orEmpty(),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = if (feedbackOk) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SettingsNavRow(
            title = stringResource(R.string.settings_advanced_options),
            subtitle = stringResource(R.string.settings_advanced_options_desc),
            onClick = onOpenAdvanced
        )
    }
}

@Composable
internal fun CliExtensionAdvancedScreen(
    state: LauncherUiState,
    extensions: List<ExtensionEntity>,
    onBack: () -> Unit,
    onSaveCliAuth: (String, CliExtensionAuth, (Boolean, String) -> Unit) -> Unit,
    onDeleteExt: (String) -> Unit
) {
    val ext = extensions.firstOrNull { it.alias == state.editingCliAlias }
    if (ext == null) {
        ModuleScaffold(title = stringResource(R.string.settings_ext_advanced_title), onBack = onBack) {
            SettingsCaption(stringResource(R.string.settings_ext_not_found))
        }
        return
    }
    val auth = state.settings.cliAuths[ext.alias] ?: CliExtensionAuth()
    var feedback by remember(ext.alias) { mutableStateOf<String?>(null) }
    var saving by remember(ext.alias) { mutableStateOf(false) }
    ModuleScaffold(title = stringResource(R.string.settings_ext_advanced_with_alias, ext.alias), onBack = onBack) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item {
                CliAuthEditor(
                    ext = ext,
                    auth = auth,
                    saving = saving,
                    onSave = { next, cb ->
                        saving = true
                        feedback = null
                        onSaveCliAuth(ext.alias, next) { ok, msg ->
                            saving = false
                            feedback = msg
                            cb(ok, msg)
                        }
                    },
                    onDelete = { onDeleteExt(ext.alias) }
                )
                if (feedback != null) {
                    SettingsCaption(feedback.orEmpty(), modifier = Modifier.padding(top = 10.dp))
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun CliAuthEditor(
    ext: ExtensionEntity,
    auth: CliExtensionAuth,
    saving: Boolean,
    onSave: (CliExtensionAuth, (Boolean, String) -> Unit) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    var mode by remember(ext.alias, auth.mode) { mutableStateOf(auth.mode) }
    var bridgeUrl by remember(ext.alias, auth.bridgeUrl) { mutableStateOf(auth.bridgeUrl) }
    var modelName by remember(ext.alias, auth.modelName) { mutableStateOf(auth.modelName) }
    var aiTemplate by remember(ext.alias, auth.aiTemplate) { mutableStateOf(auth.aiTemplate) }
    var envKey by remember(ext.alias, auth.envKey) { mutableStateOf(auth.envKey) }
    var loginCommand by remember(ext.alias, auth.loginCommand) { mutableStateOf(auth.loginCommand) }
    var outputPath by remember(ext.alias, auth.outputPath) { mutableStateOf(auth.outputPath) }
    var tokenInput by remember(ext.alias) { mutableStateOf("") }
    var hint by remember(ext.alias) { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(12.dp)
    ) {
        Text(stringResource(R.string.settings_target, ext.target), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        SettingsItemTitle(stringResource(R.string.settings_auth_method))
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CliAuthMode.entries.forEach { m ->
                MinimalButton(
                    stringResource(m.labelRes()),
                    { mode = m },
                    outlined = mode != m,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        when (mode) {
            CliAuthMode.API_KEY -> {
                SettingsCaption(
                    stringResource(R.string.settings_api_key_in_parent, auth.statusLabel),
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            CliAuthMode.OAUTH -> {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(
                        stringResource(R.string.settings_start_oauth),
                        {
                            val start = CliExtensionRuntime.startOAuthLogin(ext, auth.copy(mode = CliAuthMode.OAUTH, bridgeUrl = bridgeUrl))
                            hint = start.instructions
                            onSave(
                                auth.copy(
                                    mode = CliAuthMode.OAUTH,
                                    bridgeUrl = bridgeUrl,
                                    oauthStatus = CliAuthStatus.OAUTH_PENDING,
                                    oauthAuthUrl = start.authUrl
                                )
                            ) { _, _ -> }
                            if (start.authUrl.isNotBlank()) {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(start.authUrl)))
                                }
                            }
                        },
                        outlined = true,
                        compact = true,
                        modifier = Modifier.weight(1f)
                    )
                    MinimalButton(
                        stringResource(R.string.settings_sign_out),
                        {
                            tokenInput = ""
                            onSave(CliExtensionAuth(mode = CliAuthMode.OAUTH, bridgeUrl = bridgeUrl)) { _, _ -> }
                        },
                        outlined = true,
                        compact = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                SettingsField(stringResource(R.string.settings_auth_code_token)) {
                    MinimalInput(tokenInput, { tokenInput = it }, stringResource(R.string.settings_auth_code_hint), password = true)
                }
            }
            CliAuthMode.NONE -> Unit
        }
        SettingsField(stringResource(R.string.settings_model_name)) {
            MinimalInput(modelName, { modelName = it }, stringResource(R.string.settings_model_name_hint))
        }
        SettingsField(stringResource(R.string.settings_bridge_url)) {
            MinimalInput(bridgeUrl, { bridgeUrl = it }, stringResource(R.string.settings_bridge_url_hint))
        }
        SettingsField(stringResource(R.string.settings_env_key)) {
            MinimalInput(envKey, { envKey = it }, stringResource(R.string.settings_env_key_hint))
        }
        SettingsField(stringResource(R.string.settings_login_command)) {
            MinimalInput(loginCommand, { loginCommand = it }, stringResource(R.string.settings_login_command_hint))
        }
        if (CliExtensionRuntime.isAiCapable(ext)) {
            SettingsField(stringResource(R.string.settings_ai_template)) {
                MinimalInput(aiTemplate, { aiTemplate = it }, stringResource(R.string.settings_ai_template_hint))
            }
        }
        SettingsField(stringResource(R.string.settings_output_path)) {
            MinimalInput(outputPath, { outputPath = it }, stringResource(R.string.settings_output_path_hint))
        }
        if (hint.isNotBlank()) {
            SettingsCaption(hint, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(
                text = stringResource(R.string.settings_delete_extension),
                onClick = onDelete,
                outlined = true,
                compact = true,
                modifier = Modifier.weight(1f)
            )
            MinimalButton(
                text = if (saving) stringResource(R.string.settings_saving)
                else stringResource(R.string.settings_save_advanced),
                onClick = {
                    val next = when (mode) {
                        CliAuthMode.NONE -> auth.copy(mode = CliAuthMode.NONE, bridgeUrl = bridgeUrl.trim(), modelName = modelName.trim(), aiTemplate = aiTemplate.trim(), envKey = envKey.trim(), loginCommand = loginCommand.trim(), outputPath = outputPath.trim())
                        CliAuthMode.API_KEY -> auth.copy(
                            mode = CliAuthMode.API_KEY,
                            bridgeUrl = bridgeUrl.trim(),
                            modelName = modelName.trim(),
                            aiTemplate = aiTemplate.trim(),
                            envKey = envKey.trim(),
                            loginCommand = loginCommand.trim(),
                            outputPath = outputPath.trim()
                        )
                        CliAuthMode.OAUTH -> auth.copy(
                            mode = CliAuthMode.OAUTH,
                            apiKey = tokenInput.trim().ifBlank { auth.apiKey },
                            bridgeUrl = bridgeUrl.trim(),
                            modelName = modelName.trim(),
                            aiTemplate = aiTemplate.trim(),
                            envKey = envKey.trim(),
                            loginCommand = loginCommand.trim(),
                            outputPath = outputPath.trim(),
                            oauthStatus = if (tokenInput.isNotBlank() || auth.apiKey.isNotBlank()) CliAuthStatus.OAUTH_AUTHENTICATED else auth.oauthStatus
                        )
                    }
                    hint = ""
                    onSave(next) { _, _ -> }
                },
                enabled = !saving,
                compact = true,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
internal fun CapabilityPermissionsSettings(
    state: LauncherUiState,
    onCapabilityLevelChange: (AiCapability, AiPermissionLevel) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onSetOcNotificationForwarding: (Boolean) -> Unit = {},
    onSetLocationServiceEnabled: (Boolean) -> Unit = {},
    onSetLocationPlugin: (String, String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    var permVersion by remember { mutableIntStateOf(0) }
    var pendingCap by remember { mutableStateOf<AiCapability?>(null) }
    var pendingLevel by remember { mutableStateOf(AiPermissionLevel.OFF) }
    var pendingFolderLevel by remember { mutableStateOf<AiPermissionLevel?>(null) }
    var pendingForwardAfterSettings by remember { mutableStateOf(false) }
    var pendingForwardAfterPermission by remember { mutableStateOf(false) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val cap = pendingCap
        val target = pendingLevel
        pendingCap = null
        permVersion++
        if (cap != null) {
            val granted = cap.runtimePermissions(android.os.Build.VERSION.SDK_INT).all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
            onCapabilityLevelChange(cap, if (granted) target else AiPermissionLevel.OFF)
        }
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = pendingFolderLevel
        pendingFolderLevel = null
        permVersion++
        if (uri != null) {
            SafFileAccess.addRoot(context, uri).onSuccess {
                if (target != null) onCapabilityLevelChange(AiCapability.FILES, target)
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permVersion++
        if (pendingForwardAfterSettings) {
            if (NotificationMonitorService.isEnabled(context)) {
                pendingForwardAfterSettings = false
                onSetOcNotificationForwarding(true)
            }
        }
        val pending = pendingCap
        when {
            pending != null && pending != AiCapability.FILES &&
                pending.runtimePermissions(android.os.Build.VERSION.SDK_INT).isEmpty() -> {
                pendingCap = null
                onCapabilityLevelChange(pending, if (hasSystemGrant(context, pending)) pendingLevel else AiPermissionLevel.OFF)
            }
            pending == null -> {
                AiCapability.entries.forEach { cap ->
                    val current = capabilityLevel(state.settings.capabilityLevels, cap)
                    if (current != AiPermissionLevel.OFF && !hasSystemGrant(context, cap)) {
                        onCapabilityLevelChange(cap, AiPermissionLevel.OFF)
                    }
                }
            }
        }
    }
    val sdkInt = android.os.Build.VERSION.SDK_INT
    val listenerEnabled = remember(permVersion, state.notificationListenerConnected) {
        NotificationMonitorService.isEnabled(context)
    }
    val notifPushGranted = remember(permVersion, sdkInt) {
        sdkInt < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val notifPushLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permVersion++
        if (pendingForwardAfterPermission) {
            pendingForwardAfterPermission = false
            if (granted) onSetOcNotificationForwarding(true)
        }
    }

    SectionLabel(stringResource(R.string.settings_capability_permissions))
    SettingsCaption(
        stringResource(R.string.settings_capability_permissions_desc),
        modifier = Modifier.padding(bottom = 6.dp)
    )
    AiCapability.entries.forEach { cap ->
        val level = capabilityLevel(state.settings.capabilityLevels, cap)
        val perms = remember(sdkInt) { cap.runtimePermissions(sdkInt) }
        val systemGranted = remember(permVersion, perms, cap) { hasSystemGrant(context, cap) }
        val safRoots = if (cap == AiCapability.FILES) {
            remember(permVersion) { SafFileAccess.roots(context) }
        } else emptyList()
        CapabilityPermissionRow(
            capability = cap,
            level = level,
            resetKey = permVersion,
            systemGranted = systemGranted,
            listenerEnabled = listenerEnabled,
            safRoots = safRoots,
            onLevelChange = { next ->
                if (next == AiPermissionLevel.OFF || hasSystemGrant(context, cap)) {
                    onCapabilityLevelChange(cap, next)
                } else if (cap == AiCapability.FILES) {
                    pendingFolderLevel = next
                    folderLauncher.launch(null)
                } else {
                    pendingCap = cap
                    pendingLevel = next
                    if (perms.isNotEmpty() && !systemGranted) {
                        permLauncher.launch(perms.toTypedArray())
                    } else {
                        onOpenNotificationSettings()
                    }
                }
            },
            onRequestPermission = {
                if (cap == AiCapability.FILES) {
                    pendingFolderLevel = if (level == AiPermissionLevel.OFF) AiPermissionLevel.LOCAL else null
                    folderLauncher.launch(null)
                } else if (perms.isNotEmpty() && !systemGranted) {
                    pendingCap = cap
                    pendingLevel = if (level == AiPermissionLevel.OFF) AiPermissionLevel.LOCAL else level
                    permLauncher.launch(perms.toTypedArray())
                }
            },
            onOpenNotificationSettings = onOpenNotificationSettings,
            onRemoveFolder = { root ->
                SafFileAccess.removeRoot(context, root.uri)
                permVersion++
                if (SafFileAccess.roots(context).isEmpty()) {
                    onCapabilityLevelChange(AiCapability.FILES, AiPermissionLevel.OFF)
                }
            }
        )
        if (cap == AiCapability.NOTIFICATIONS) {
            val ocMode = !state.settings.localMode &&
                state.settings.aiRuntimeMode == AiRuntimeMode.OPENCLAW
            val forwarding = ocMode && state.settings.openClawNotificationForwarding
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_forward_ai),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (ocMode) 1f else 0.4f)
                    )
                    SettingsCaption(
                        when {
                            !ocMode -> stringResource(R.string.settings_forward_ai_oc_only)
                            !listenerEnabled -> stringResource(R.string.settings_forward_ai_need_listener)
                            forwarding -> stringResource(R.string.settings_forward_ai_on)
                            else -> stringResource(R.string.settings_forward_ai_desc)
                        },
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                MinimalButton(
                    text = if (forwarding) stringResource(R.string.settings_disable) else stringResource(R.string.settings_enable),
                    onClick = {
                        if (!ocMode) return@MinimalButton
                        if (forwarding) {
                            onSetOcNotificationForwarding(false)
                        } else if (!listenerEnabled) {
                            pendingForwardAfterSettings = true
                            onOpenNotificationSettings()
                        } else if (sdkInt >= 33 && !notifPushGranted) {
                            pendingForwardAfterPermission = true
                            notifPushLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            onSetOcNotificationForwarding(true)
                        }
                    },
                    outlined = !forwarding,
                    compact = true,
                    enabled = ocMode
                )
            }
        }
        if (cap == AiCapability.LOCATION) {
            val serviceEnabled = state.settings.locationServiceEnabled
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_background_location),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    SettingsCaption(
                        when {
                            !systemGranted -> stringResource(R.string.settings_background_location_need_perm)
                            serviceEnabled -> stringResource(R.string.settings_background_location_on)
                            else -> stringResource(R.string.settings_background_location_off)
                        },
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                MinimalButton(
                    text = if (serviceEnabled) stringResource(R.string.settings_disable) else stringResource(R.string.settings_enable),
                    onClick = { onSetLocationServiceEnabled(!serviceEnabled) },
                    outlined = !serviceEnabled,
                    compact = true,
                    enabled = systemGranted
                )
            }

            val pluginPkg = state.settings.locationPluginPackage
            val pluginSig = state.settings.locationPluginSignature
            var showPluginList by remember { mutableStateOf(false) }
            var pluginLiveStatus by remember { mutableStateOf("") }
            // 插件是否就绪只能问插件自己（隐私同意 + 定位权限都在插件侧），放到 IO 线程调用
            LaunchedEffect(pluginPkg, pluginSig, permVersion) {
                pluginLiveStatus = if (pluginPkg.isBlank()) "" else withContext(Dispatchers.IO) {
                    runCatching {
                        if (!LocationPluginClient.isInstalled(context, pluginPkg)) {
                            context.getString(R.string.settings_plugin_not_installed)
                        } else {
                            context.getString(
                                R.string.settings_plugin_status,
                                LocationPluginClient.status(context, pluginPkg, pluginSig).message
                            )
                        }
                    }.getOrDefault(context.getString(R.string.settings_plugin_no_response))
                }
            }
            val pluginStateText = remember(permVersion, pluginPkg, pluginSig) {
                when {
                    pluginPkg.isBlank() -> context.getString(R.string.settings_location_plugin_unconfigured)
                    !LocationPluginClient.isInstalled(context, pluginPkg) ->
                        context.getString(R.string.settings_location_plugin_not_installed, pluginPkg)
                    pluginSig.isNotBlank() &&
                        LocationPluginClient.signatureOf(context, pluginPkg) != pluginSig ->
                        context.getString(R.string.settings_location_plugin_signature_mismatch)
                    else -> context.getString(R.string.settings_location_plugin_enabled, pluginPkg)
                }
            }
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.settings_location_plugin),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        SettingsCaption(pluginStateText, modifier = Modifier.padding(top = 2.dp))
                        if (pluginLiveStatus.isNotBlank()) {
                            SettingsCaption(pluginLiveStatus, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    MinimalButton(
                        text = if (showPluginList) stringResource(R.string.settings_collapse) else stringResource(R.string.settings_select),
                        onClick = { showPluginList = !showPluginList },
                        outlined = !showPluginList,
                        compact = true
                    )
                }
                if (pluginPkg.isNotBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        if (LocationPluginClient.isInstalled(context, pluginPkg)) {
                            MinimalButton(
                                text = stringResource(R.string.settings_open_plugin),
                                onClick = {
                                    runCatching {
                                        context.packageManager.getLaunchIntentForPackage(pluginPkg)
                                    }.getOrNull()?.let { intent ->
                                        runCatching { context.startActivity(intent) }
                                    }
                                },
                                outlined = true,
                                compact = true
                            )
                        }
                        MinimalButton(
                            text = stringResource(R.string.settings_do_not_use),
                            onClick = { onSetLocationPlugin("", "") },
                            outlined = true,
                            compact = true
                        )
                    }
                }
                if (showPluginList) {
                    val plugins = remember(showPluginList, permVersion) {
                        runCatching { LocationPluginClient.availablePlugins(context) }.getOrDefault(emptyList())
                    }
                    if (plugins.isEmpty()) {
                        SettingsCaption(
                            stringResource(R.string.settings_no_location_plugin_hint),
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    } else {
                        plugins.forEach { plugin ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        plugin.label,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                    SettingsCaption(plugin.packageName, modifier = Modifier.padding(top = 2.dp))
                                }
                                MinimalButton(
                                    text = if (plugin.packageName == pluginPkg) stringResource(R.string.settings_selected)
                                    else stringResource(R.string.settings_enable_plugin),
                                    onClick = {
                                        if (plugin.packageName != pluginPkg) {
                                            onSetLocationPlugin(plugin.packageName, plugin.signature)
                                        }
                                        showPluginList = false
                                    },
                                    outlined = plugin.packageName != pluginPkg,
                                    compact = true
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)
    }

    Text(stringResource(R.string.settings_system_permissions), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(top = 14.dp))
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_self_notification_push), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text(
                if (notifPushGranted) stringResource(R.string.settings_granted) else stringResource(R.string.settings_not_granted),
                fontSize = 12.sp,
                color = if (notifPushGranted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            stringResource(R.string.settings_self_notification_push_desc),
            modifier = Modifier.padding(top = 4.dp)
        )
        if (!notifPushGranted) {
            Text(
                stringResource(R.string.settings_grant_notification_permission),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 4.dp).clickable {
                    if (sdkInt >= 33) notifPushLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            )
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        // 麦克风只有授权开关：仅用于录音发送给 AI，不涉及本地语音识别
        val micGranted = remember(permVersion) {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }
        val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permVersion++
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_microphone), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text(
                if (micGranted) stringResource(R.string.settings_granted) else stringResource(R.string.settings_not_granted),
                fontSize = 12.sp,
                color = if (micGranted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            stringResource(R.string.settings_microphone_desc),
            modifier = Modifier.padding(top = 4.dp)
        )
        if (!micGranted) {
            Text(
                stringResource(R.string.settings_grant_microphone_permission),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 4.dp).clickable {
                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)

    // Func1 悬浮窗权限
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_func1_overlay), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            val overlayGranted = android.provider.Settings.canDrawOverlays(context)
            Text(
                if (overlayGranted) stringResource(R.string.settings_granted) else stringResource(R.string.settings_not_granted),
                fontSize = 12.sp,
                color = if (overlayGranted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            stringResource(R.string.settings_func1_overlay_desc),
            modifier = Modifier.padding(top = 4.dp)
        )
        if (!android.provider.Settings.canDrawOverlays(context)) {
            Text(
                stringResource(R.string.settings_grant_overlay_permission),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 4.dp).clickable {
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                }
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)
}

@Composable
private fun CapabilityPermissionRow(
    capability: AiCapability,
    level: AiPermissionLevel,
    resetKey: Int,
    systemGranted: Boolean,
    listenerEnabled: Boolean,
    safRoots: List<SafRoot> = emptyList(),
    onLevelChange: (AiPermissionLevel) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRemoveFolder: (SafRoot) -> Unit = {}
) {
    val tiers = if (capability.supportsWriteGranularity) {
        AiPermissionLevel.FOUR_TIER
    } else {
        AiPermissionLevel.THREE_TIER
    }
    val shown = tiers.getOrElse(tiers.indexOf(level).coerceAtLeast(0)) { tiers.first() }
    var dragIndex by remember(level, resetKey) { mutableFloatStateOf(tiers.indexOf(level).coerceAtLeast(0).toFloat()) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(capability.titleRes()), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            if (capability.dangerous) {
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_sensitive), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))
            Text(
                stringResource(shown.displayLabelRes(capability)),
                fontSize = 12.sp,
                color = if (shown == AiPermissionLevel.OFF) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            stringResource(com.clickey.launcher.data.capabilityDescriptionRes(capability)),
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
        )
        ThreeTierSegmentedSlider(
            selected = shown,
            tiers = tiers,
            onSelect = { tier ->
                dragIndex = tiers.indexOf(tier).toFloat()
                onLevelChange(tier)
            },
            onDragTo = { dragIndex = it },
            onDragFinished = {
                val idx = dragIndex.roundToInt().coerceIn(0, tiers.size - 1)
                onLevelChange(tiers[idx])
            },
            modifier = Modifier.fillMaxWidth(),
            capability = capability
        )
        val needsAction = when {
            capability.needsNotificationListener -> !listenerEnabled
            capability == AiCapability.FILES -> !systemGranted
            capability.runtimePermissions().isEmpty() -> false
            else -> !systemGranted
        }
        if (needsAction || level != AiPermissionLevel.OFF) {
            val statusText = when {
                capability.needsNotificationListener ->
                    if (listenerEnabled) stringResource(R.string.settings_notification_listener_on)
                    else stringResource(R.string.settings_notification_listener_off)
                capability == AiCapability.FILES ->
                    if (systemGranted) pluralStringResource(
                        R.plurals.settings_folders_granted,
                        safRoots.size,
                        safRoots.size
                    )
                    else stringResource(R.string.settings_folders_not_granted)
                capability.runtimePermissions().isEmpty() -> stringResource(R.string.settings_no_extra_permission)
                systemGranted -> stringResource(R.string.settings_system_permission_granted)
                else -> stringResource(R.string.settings_system_permission_not_granted)
            }
            Text(
                statusText,
                fontSize = 11.sp,
                color = if (needsAction) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clickable {
                        if (capability.needsNotificationListener) onOpenNotificationSettings()
                        else onRequestPermission()
                    }
            )
        }
        if (capability == AiCapability.FILES && safRoots.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            safRoots.forEach { root ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                ) {
                    Text(
                        root.name,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        stringResource(R.string.settings_remove),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { onRemoveFolder(root) }.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreeTierSegmentedSlider(
    selected: AiPermissionLevel,
    tiers: List<AiPermissionLevel>,
    onSelect: (AiPermissionLevel) -> Unit,
    onDragTo: (Float) -> Unit,
    onDragFinished: () -> Unit,
    modifier: Modifier = Modifier,
    capability: AiCapability
) {
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f)
    val offThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val activeThumbColor = MaterialTheme.colorScheme.onBackground
    val tierCount = tiers.size
    val selectedIndex = tiers.indexOf(selected).coerceAtLeast(0)
    val targetThumbColor = if (selected == AiPermissionLevel.OFF) offThumbColor else activeThumbColor
    val thumbColor by animateColorAsState(
        targetValue = targetThumbColor,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "permission_thumb_color"
    )
    BoxWithConstraints(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(trackColor)
            .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { onDragFinished() },
                    onDragCancel = { onDragFinished() }
                ) { change, _ ->
                    change.consume()
                    val tier = ((change.position.x / size.width) * tierCount - 0.5f).roundToInt().coerceIn(0, tierCount - 1)
                    onDragTo(tier.toFloat())
                }
            }
    ) {
        val segmentWidth = maxWidth / tierCount
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex,
            animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
            label = "permission_thumb"
        )
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .padding(3.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(thumbColor)
        )
        Row(modifier = Modifier.fillMaxSize()) {
            tiers.forEach { tier ->
                val isSelected = tier == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable { onSelect(tier) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(tier.displayLabelRes(capability)),
                        fontSize = 11.sp,
                        maxLines = 1,
                        fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                        color = when {
                            !isSelected -> MaterialTheme.colorScheme.onSurfaceVariant
                            tier == AiPermissionLevel.OFF -> MaterialTheme.colorScheme.onBackground
                            else -> MaterialTheme.colorScheme.background
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsItemTitle(text: String) {
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
}

@Composable
private fun SettingsCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

@Composable
private fun SettingsField(label: String, content: @Composable () -> Unit) {
    Spacer(Modifier.height(10.dp))
    Text(
        text = label,
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp)
    )
    content()
}

@Composable
private fun SettingsNavRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 11.5.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SkillSettingsScreen(
    skills: List<com.clickey.launcher.data.SkillEntity>,
    onBack: () -> Unit,
    onReadBody: (String) -> String,
    onToggle: (String, Boolean) -> Unit,
    onSave: (String, String, String, Boolean, (String) -> Unit) -> Unit,
    onImport: (Uri, (String) -> Unit) -> Unit,
    onDelete: (String) -> Unit
) {
    var editingName by rememberSaveable { mutableStateOf<String?>(null) }
    var showEditor by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var desc by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var enabled by rememberSaveable { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            onImport(uri) { msg ->
                importing = false
                message = msg
            }
        }
    }

    ModuleScaffold(title = stringResource(R.string.settings_skill_settings_title), onBack = onBack) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item {
                SectionLabel(stringResource(R.string.settings_install_and_create))
                SettingsCaption(stringResource(R.string.settings_skill_desc))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(
                        text = if (showEditor && editingName == null) stringResource(R.string.settings_collapse)
                        else stringResource(R.string.settings_new_skill),
                        onClick = {
                            if (!showEditor || editingName != null) {
                                editingName = null; name = ""; desc = ""; body = ""; enabled = true; showEditor = true
                            } else showEditor = false
                        },
                        outlined = true,
                        compact = true,
                        modifier = Modifier.weight(1f)
                    )
                    MinimalButton(
                        text = if (importing) stringResource(R.string.settings_importing)
                        else stringResource(R.string.settings_import_md_zip),
                        onClick = { importer.launch(arrayOf("text/*", "application/zip", "application/octet-stream")) },
                        enabled = !importing,
                        outlined = true,
                        compact = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                message?.let {
                    Spacer(Modifier.height(6.dp))
                    SettingsCaption(it)
                }
            }
            if (showEditor) {
                item {
                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(12.dp)
                    ) {
                        Text(
                            if (editingName == null) stringResource(R.string.settings_new_skill)
                            else stringResource(R.string.settings_edit_skill, editingName.orEmpty()),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(8.dp))
                        MinimalInput(name, { name = it }, stringResource(R.string.settings_skill_name_hint))
                        Spacer(Modifier.height(8.dp))
                        MinimalInput(desc, { desc = it }, stringResource(R.string.settings_skill_desc_hint))
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.settings_skill_body), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        androidx.compose.foundation.text.BasicTextField(
                            value = body,
                            onValueChange = { body = it },
                            textStyle = androidx.compose.ui.text.TextStyle(
                                fontFamily = JetBrainsMono,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onBackground
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 140.dp)
                                .background(MaterialTheme.colorScheme.background)
                                .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
                                .padding(8.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MinimalButton(
                                text = if (enabled) stringResource(R.string.settings_save_and_enable)
                                else stringResource(R.string.settings_save_disabled),
                                onClick = {
                                    if (name.isBlank()) {
                                        message = context.getString(R.string.settings_skill_name_required)
                                        return@MinimalButton
                                    }
                                    onSave(name, desc, body, enabled) { msg -> message = msg; if (msg.contains("✓")) showEditor = false }
                                },
                                compact = true,
                                modifier = Modifier.weight(1f)
                            )
                            MinimalButton(
                                text = stringResource(R.string.settings_cancel),
                                onClick = { showEditor = false },
                                outlined = true,
                                compact = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(18.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), thickness = 0.5.dp)
                Spacer(Modifier.height(14.dp))
                SectionLabel(stringResource(R.string.settings_installed_skills_count, skills.size))
                Spacer(Modifier.height(6.dp))
            }
            if (skills.isEmpty()) {
                item { SettingsCaption(stringResource(R.string.settings_no_skills_hint)) }
            }
            items(skills.size, key = { skills[it].name }) { idx ->
                val skill = skills[idx]
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                editingName = skill.name
                                name = skill.name
                                desc = skill.description
                                body = onReadBody(skill.name)
                                enabled = skill.enabled
                                showEditor = true
                            }
                            .padding(vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(skill.name, fontFamily = JetBrainsMono, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(2.dp))
                            Text(skill.description, fontSize = 11.5.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        MinimalButton(
                            text = if (skill.enabled) stringResource(R.string.settings_enabled)
                            else stringResource(R.string.settings_disabled),
                            onClick = { onToggle(skill.name, !skill.enabled) },
                            outlined = !skill.enabled,
                            compact = true
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun OcSpecialSessionSelector(
    label: String,
    selectedKey: String,
    sessions: List<com.clickey.launcher.openclaw.OcSession>,
    allowUnspecified: Boolean = true,
    emptyLabel: String? = null,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val emptyText = emptyLabel ?: stringResource(R.string.settings_unspecified)
    val selected = sessions.firstOrNull { it.key == selectedKey }
    val display = when {
        selectedKey.isBlank() -> emptyText
        selected != null && selected.label.isNotBlank() && selected.label != selected.key -> "${selected.label} · $selectedKey"
        else -> selectedKey
    }
    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        SettingsCaption(label)
        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                    .clickable { expanded = true }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    text = display,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selectedKey.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                Text("▾", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (allowUnspecified) {
                    DropdownMenuItem(
                        text = { Text(emptyText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = {
                            expanded = false
                            onSelect("")
                        }
                    )
                }
                if (sessions.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_no_sessions_hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = { expanded = false }
                    )
                }
                sessions.forEach { s ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(s.label.ifBlank { s.key }, fontSize = 12.sp)
                                if (s.key.isNotBlank() && s.label.isNotBlank() && s.label != s.key) {
                                    Text(s.key, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        },
                        onClick = {
                            expanded = false
                            onSelect(s.key)
                        }
                    )
                }
            }
        }
    }
}
