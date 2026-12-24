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

    SectionLabel("AI 集成")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MinimalButton("本地模式", { onLocalModeChange(true) }, outlined = !local, modifier = Modifier.weight(1f))
        MinimalButton("AI 集成模式", { onLocalModeChange(false) }, outlined = local, modifier = Modifier.weight(1f))
    }
    SettingsCaption(
        if (local) "仅使用本机桌面与本地工具，不连接任何 AI 来源"
        else "本地工具与唯一选定的 AI 来源（OpenClaw 或 CLI）协同工作",
        modifier = Modifier.padding(top = 6.dp)
    )

    if (!local) {
        Spacer(Modifier.height(16.dp))
        SettingsItemTitle("AI 来源")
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
                        text = "连接状态：${state.ocStatusText}",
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
                        "${settings.openClawUrl} · 会话 ${settings.openClawSession.ifBlank { "main" }}",
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    if (settings.openClawDefaultSession.isNotBlank() || settings.openClawReminderSession.isNotBlank()) {
                        SettingsCaption(
                            listOfNotNull(
                                settings.openClawDefaultSession.takeIf { it.isNotBlank() }?.let { "默认聊天 $it" },
                                settings.openClawReminderSession.takeIf { it.isNotBlank() }?.let { "提醒 $it" },
                                "投递通知 ${settings.openClawNotificationSession.ifBlank { "主会话" }}"
                            ).joinToString(" · "),
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                } else {
                    SettingsCaption("尚未连接 Gateway，扫码或手动填写地址即可开始配对", modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (settings.openClawUrl.isBlank()) {
                        MinimalButton("扫码配对", { showScanner = true }, modifier = Modifier.weight(1f))
                    } else {
                        // 已配对就不再提供扫码入口，这个位置给「重新连接 / 断开连接」
                        MinimalButton(
                            if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED) "断开连接" else "重新连接",
                            { onDisconnectOc(false) },
                            outlined = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    MinimalButton("连接设置 ›", { showOcDetail = true }, outlined = true, modifier = Modifier.weight(1f))
                }
                if (state.ocError != null) {
                    Text(
                        text = "连接提示：${state.ocError}",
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
                        "‹ 返回",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { showOcDetail = false }.padding(vertical = 4.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("OpenClaw 连接设置", fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "连接状态：${state.ocStatusText}",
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
                SettingsField("Gateway 地址 / 配对码") {
                    MinimalInput(url, { url = it }, "ws://192.168.x.x:18789", enabled = !paired)
                }
                SettingsField("Gateway Token") {
                    MinimalInput(token, { token = it }, "访问令牌（可留空）", password = true, enabled = !paired)
                }
                SettingsField("默认会话 Key") {
                    MinimalInput(session, { session = it }, "如 main", enabled = !paired)
                }
                if (paired) {
                    SettingsCaption(
                        "已配对，连接配置已锁定。如需修改 Gateway 地址或 Token，请先「解除配对」。",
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
                    SettingsCaption("特殊会话", modifier = Modifier.weight(1f))
                    Text(
                        "刷新会话列表",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clickable { onRefreshOcSessions() }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
                OcSpecialSessionSelector(
                    label = "默认聊天会话",
                    selectedKey = settings.openClawDefaultSession,
                    sessions = state.ocSessions,
                    onSelect = onSetDefaultOcSession
                )
                OcSpecialSessionSelector(
                    label = "提醒会话",
                    selectedKey = settings.openClawReminderSession,
                    sessions = state.ocSessions,
                    onSelect = onSetReminderOcSession
                )
                OcSpecialSessionSelector(
                    label = "投递通知会话（默认主会话）",
                    selectedKey = settings.openClawNotificationSession,
                    sessions = state.ocSessions,
                    emptyLabel = "主会话（默认）",
                    onSelect = onSetNotificationOcSession
                )
                Spacer(Modifier.height(10.dp))
                if (!paired) {
                    MinimalButton("连接", { onSaveOc(url, token, session) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    MinimalButton(
                        if (state.ocState == com.clickey.launcher.openclaw.OcConnectionState.CONNECTED) "断开连接" else "重新连接",
                        { onDisconnectOc(false) },
                        outlined = true,
                        modifier = Modifier.weight(1f),
                        enabled = paired
                    )
                    MinimalButton("解除配对", { onDisconnectOc(true) }, outlined = true, modifier = Modifier.weight(1f), enabled = paired)
                }
                val context = LocalContext.current
                val nodeCmds = exposedNodeCommands(settings.capabilityLevels, localMode = false) { cap ->
                    hasSystemGrant(context, cap)
                }
                SettingsCaption(
                    "Android 节点会按下方「能力权限」向 Gateway 声明 ${nodeCmds.size} 项设备指令；权限与共享能力可在「能力权限」中调整。",
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        } else {
            Spacer(Modifier.height(14.dp))
            SettingsItemTitle("AI 对话来源")
            Spacer(Modifier.height(8.dp))
            if (aiCliExts.isEmpty()) {
                SettingsCaption("暂无支持 AI 的 CLI 扩展，请先点击下方入口安装扩展。")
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
                            text = "配置 ›",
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
                SettingsField("上下文窗口 (tokens)") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            MinimalInput(
                                ctxInput,
                                { v -> ctxInput = v.filter { it.isDigit() }.take(8) },
                                "自动（参考 ${AiSessionMemory.formatTokenCount(autoWindow)}）"
                            )
                        }
                        MinimalButton(
                            "保存",
                            { onContextWindowChange(ctxInput.toIntOrNull() ?: 0) },
                            outlined = true
                        )
                    }
                }
                SettingsCaption(
                    "留空或填 0 按模型自动匹配（MiniMax/Claude 200k、Kimi/GPT 128k、Gemini 1M 等），预留 20% 输出余量，接近上限前自动压缩。",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            SettingsNavRow(
                title = "安装与管理 CLI 扩展",
                subtitle = "${extensions.count { it.type == "cli" || CliExtensionRuntime.isAiCapable(it) }} 个扩展 · 密钥、模型名称、登录命令与参数模板",
                onClick = onOpenCliSettings
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), thickness = 0.5.dp)
            SettingsNavRow(
                title = "技能管理 (Skills)",
                subtitle = "创建或导入 SKILL.md / ZIP，控制技能启停与渐进式加载",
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
    ModuleScaffold(title = "CLI 扩展", onBack = onBack) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item {
                SectionLabel("AI 创建权限")
                MinimalButton(
                    text = if (settings.allowAiCreateExtensions) "允许 AI 创建扩展: 开（点击关闭）" else "允许 AI 创建扩展: 关（点击开启）",
                    onClick = { onSetAllowAiCreate(!settings.allowAiCreateExtensions) },
                    outlined = !settings.allowAiCreateExtensions,
                    compact = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsCaption(
                    "默认关闭。开启后 AI 可通过 ext.install 拉取安装扩展，或通过 ext.create 创建空白扩展（默认开启该扩展读写权限）并自行编写代码；修改已有扩展配置仍需目标扩展开启「AI 可调用」。",
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), thickness = 0.5.dp)
                Spacer(Modifier.height(16.dp))
                SectionLabel("安装扩展")
                InstallExtensionCard(onInstall = onInstallExt)
            }
            item {
                Spacer(Modifier.height(20.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), thickness = 0.5.dp)
                Spacer(Modifier.height(16.dp))
                SectionLabel("扩展配置 (${cliExts.size})")
                SettingsCaption("点击扩展配置 API 密钥；模型、模板等附加项在「附加选项」中。带「当前 AI」标记的扩展用于 /ai 与纯文本对话。")
                Spacer(Modifier.height(8.dp))
            }
            if (cliExts.isEmpty()) {
                item {
                    SettingsCaption("暂无 CLI 扩展，可通过上方安装或使用 /ext add 添加。")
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
                                    Text("当前 AI", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                    text = if (ext.aiExposed) "AI 可调用: 开" else "AI 可调用: 关",
                                    onClick = { onSetExtFlags(ext.alias, !ext.aiExposed, null, null, null, null, null) },
                                    outlined = !ext.aiExposed,
                                    compact = true,
                                    modifier = Modifier.weight(1f)
                                )
                                MinimalButton(
                                    text = if (ext.allowAiWrite) "AI 可改文件: 开" else "AI 可改文件: 关",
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
                                        text = mode.label,
                                        onClick = { onSetExtFlags(ext.alias, null, null, mode.name.lowercase(), null, null, null) },
                                        outlined = !selected,
                                        compact = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            MinimalButton(
                                text = if (ext.backgroundAllowed) "允许后台运行: 开（点击关闭）" else "允许后台运行: 关（点击开启）",
                                onClick = { onSetExtFlags(ext.alias, null, null, null, !ext.backgroundAllowed, null, null) },
                                outlined = !ext.backgroundAllowed,
                                compact = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            SettingsCaption(
                                "网络模式：内部回环仅 127.0.0.1 本机可访问；NAT 映射仅将指定外部端口转发到局域网；透传不限制网卡/IPv6/广播。「允许后台运行」开启后可启动常驻实例。",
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
                SectionLabel("管理指令")
                SettingsCaption(
                    "/ext list 查看全部扩展\n" +
                        "/ext install <npm:包|URL> 安装扩展或服务类应用\n" +
                        "/ext start <别名> · /ext stop <别名|all> 启动/强制停止后台实例\n" +
                        "/ext status [别名] · /ext logs <别名> 查看实例状态与日志\n" +
                        "/ext net <别名> <loopback|nat|passthrough> [外部端口] 网络模式\n" +
                        "/ext bg <别名> <on|off> 允许后台运行\n" +
                        "/ext auth <别名> <密钥> 写入凭证并原生登录\n" +
                        "/ext parser <别名> <auto|raw|JSON路径> 配置输出解析\n" +
                        "/ext update <别名> 更新 · /ext del <别名> 卸载"
                )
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
            feedback = "端口范围需为 1-65535，或留空自动分配"
            return
        }
        if (isNat && np != 0 && np == p) {
            feedback = "NAT 外部端口不能与内部回环端口相同"
            return
        }
        onSetPorts(p, np)
        feedback = "已保存端口配置（重启实例后生效）"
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
                "回环地址: ${inst.localUrl}",
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (inst.lanUrl.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "局域网地址: ${inst.lanUrl}（点击打开）",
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
                placeholder = if (isNat) "内部回环端口(自动)" else "固定端口(留空自动)",
                modifier = Modifier.weight(1f),
                onSubmit = { savePorts() }
            )
            if (isNat) {
                MinimalInput(
                    value = natPortText,
                    onChange = { natPortText = it.filter(Char::isDigit).take(5) },
                    placeholder = "NAT外部端口(自动)",
                    modifier = Modifier.weight(1f),
                    onSubmit = { savePorts() }
                )
            }
            MinimalButton(
                text = "保存",
                onClick = { savePorts() },
                outlined = true,
                compact = true
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!inst.isActive) {
                MinimalButton(
                    text = if (busy) "启动中…" else "启动实例",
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
                    text = "强制停止",
                    onClick = {
                        onStop(ext.alias) { msg -> feedback = msg }
                    },
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            }
            MinimalButton(
                text = if (showLogs) "收起日志" else "查看日志",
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
                text = inst.logs.takeLast(60).joinToString("\n").ifBlank { "暂无运行日志" },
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
        SettingsCaption("支持 npm 包（如 npm:mmx-cli）、zip/tgz/js/sh/json 扩展 URL 或本地文件，无需更新 APK。")
        Spacer(Modifier.height(8.dp))
        MinimalInput(source, { source = it }, "npm:包名 / https://.../ext.zip / 本地路径")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(
                text = if (installing) "安装中…" else "安装扩展",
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
                text = "选择本地文件",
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
            text = if (selected != null) "/${selected.alias}  ▾" else "请选择 CLI 扩展  ▾",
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
            SettingsCaption("该扩展使用 OAuth 登录，请前往「附加选项」发起授权。", modifier = Modifier.padding(top = 4.dp))
        } else {
            Spacer(Modifier.height(10.dp))
            Text("API 密钥", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            MinimalInput(
                apiKey,
                { apiKey = it; feedback = null },
                if (auth.apiKey.isNotBlank()) "已加密保存，输入新密钥可覆盖" else "输入 API Key / Token",
                password = true
            )
            Spacer(Modifier.height(10.dp))
            MinimalButton(
                text = if (saving) "保存并写入登录态…" else "保存密钥",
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
            title = "附加选项",
            subtitle = "模型名称、登录命令、参数模板、环境变量与删除",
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
        ModuleScaffold(title = "扩展高级配置", onBack = onBack) {
            SettingsCaption("扩展不存在或已被删除。")
        }
        return
    }
    val auth = state.settings.cliAuths[ext.alias] ?: CliExtensionAuth()
    var feedback by remember(ext.alias) { mutableStateOf<String?>(null) }
    var saving by remember(ext.alias) { mutableStateOf(false) }
    ModuleScaffold(title = "/${ext.alias} 高级配置", onBack = onBack) {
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
        Text("目标：${ext.target}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        SettingsItemTitle("鉴权方式")
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CliAuthMode.entries.forEach { m ->
                MinimalButton(
                    m.label,
                    { mode = m },
                    outlined = mode != m,
                    compact = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        when (mode) {
            CliAuthMode.API_KEY -> {
                SettingsCaption("API 密钥在上一级页面配置；当前状态：${auth.statusLabel}", modifier = Modifier.padding(top = 6.dp))
            }
            CliAuthMode.OAUTH -> {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(
                        "发起 OAuth 登录",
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
                        "退出登录",
                        {
                            tokenInput = ""
                            onSave(CliExtensionAuth(mode = CliAuthMode.OAUTH, bridgeUrl = bridgeUrl)) { _, _ -> }
                        },
                        outlined = true,
                        compact = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                SettingsField("授权码 / 访问令牌") {
                    MinimalInput(tokenInput, { tokenInput = it }, "粘贴授权码以完成绑定", password = true)
                }
            }
            CliAuthMode.NONE -> Unit
        }
        SettingsField("模型名称") {
            MinimalInput(modelName, { modelName = it }, "可选，显示在首页右上角")
        }
        SettingsField("桥接地址") {
            MinimalInput(bridgeUrl, { bridgeUrl = it }, "可选，如 http://192.168.x.x:8787")
        }
        SettingsField("凭证环境变量名") {
            MinimalInput(envKey, { envKey = it }, "可选，如 MINIMAX_API_KEY / OPENAI_API_KEY")
        }
        SettingsField("原生登录命令") {
            MinimalInput(loginCommand, { loginCommand = it }, "可选，{key} 会被替换为密钥，如 mmx auth login --api-key {key}")
        }
        if (CliExtensionRuntime.isAiCapable(ext)) {
            SettingsField("AI 对话参数模板") {
                MinimalInput(aiTemplate, { aiTemplate = it }, "如 text chat --message \"{prompt}\" --output json")
            }
        }
        SettingsField("返回解析 JSON 路径") {
            MinimalInput(outputPath, { outputPath = it }, "留空自动识别，如 content[0].text")
        }
        if (hint.isNotBlank()) {
            SettingsCaption(hint, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MinimalButton(
                text = "删除扩展",
                onClick = onDelete,
                outlined = true,
                compact = true,
                modifier = Modifier.weight(1f)
            )
            MinimalButton(
                text = if (saving) "保存中…" else "保存高级配置",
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

    SectionLabel("能力权限")
    SettingsCaption(
        "关闭 = 禁用 · 本地读写 = 仅本机可用 · AI 读取 = 仅向 AI 开放读取 · AI 读写 = 同时开放写入（未获系统授权将自动回到关闭）",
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
                        "转发AI",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (ocMode) 1f else 0.4f)
                    )
                    SettingsCaption(
                        when {
                            !ocMode -> "仅在 OpenClaw 模式下可选择"
                            !listenerEnabled -> "需先开启通知监听权限"
                            forwarding -> "已开启：其他应用的通知将转发给 OpenClaw"
                            else -> "将其他应用的通知转发给 OpenClaw（参考官方 App 策略）"
                        },
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                MinimalButton(
                    text = if (forwarding) "关闭" else "开启",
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
                        "后台定位更新",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    SettingsCaption(
                        when {
                            !systemGranted -> "需先授予定位权限"
                            serviceEnabled -> "已开启：每 15 分钟在后台刷新一次定位缓存"
                            else -> "已关闭：仅在 AI 调用定位时临时获取"
                        },
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                MinimalButton(
                    text = if (serviceEnabled) "关闭" else "开启",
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
                            "插件未安装"
                        } else {
                            "插件状态：" + LocationPluginClient.status(context, pluginPkg, pluginSig).message
                        }
                    }.getOrDefault("插件无响应")
                }
            }
            val pluginStateText = remember(permVersion, pluginPkg, pluginSig) {
                when {
                    pluginPkg.isBlank() -> "未配置：仅使用系统定位与缓存"
                    !LocationPluginClient.isInstalled(context, pluginPkg) -> "已选插件未安装：$pluginPkg"
                    pluginSig.isNotBlank() &&
                        LocationPluginClient.signatureOf(context, pluginPkg) != pluginSig ->
                        "插件签名与记录不一致，请重新选择"
                    else -> "已启用：$pluginPkg"
                }
            }
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "定位源插件",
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
                        text = if (showPluginList) "收起" else "选择",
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
                                text = "打开插件",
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
                            text = "不使用",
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
                            "未检测到已安装的定位插件。可在扩展里安装定位插件扩展包，装完会自动出现在这里。",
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
                                    text = if (plugin.packageName == pluginPkg) "已选" else "启用",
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

    Text("系统权限", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(top = 14.dp))
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自身通知推送", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text(
                if (notifPushGranted) "已授权" else "未授权",
                fontSize = 12.sp,
                color = if (notifPushGranted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            "仅用于 ClicKey 自身提醒（计时器、提醒事项等），不向 AI 暴露，无暴露选项。",
            modifier = Modifier.padding(top = 4.dp)
        )
        if (!notifPushGranted) {
            Text(
                "点击授权通知权限",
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
            Text("麦克风", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text(
                if (micGranted) "已授权" else "未授权",
                fontSize = 12.sp,
                color = if (micGranted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            "仅用于语音录音并发送给 AI，不做本地语音识别，无暴露选项。",
            modifier = Modifier.padding(top = 4.dp)
        )
        if (!micGranted) {
            Text(
                "点击授权麦克风权限",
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
            Text("Func1 悬浮窗", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            val overlayGranted = android.provider.Settings.canDrawOverlays(context)
            Text(
                if (overlayGranted) "已授权" else "未授权",
                fontSize = 12.sp,
                color = if (overlayGranted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            "按住红键时在其他应用上方显示按压动画指示器。",
            modifier = Modifier.padding(top = 4.dp)
        )
        if (!android.provider.Settings.canDrawOverlays(context)) {
            Text(
                "点击授权悬浮窗权限",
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
            Text(capability.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
            if (capability.dangerous) {
                Spacer(Modifier.width(6.dp))
                Text("敏感", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))
            Text(
                shown.displayLabel(capability),
                fontSize = 12.sp,
                color = if (shown == AiPermissionLevel.OFF) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onBackground
            )
        }
        SettingsCaption(
            com.clickey.launcher.data.capabilityDescription(capability),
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
                    if (listenerEnabled) "通知监听已开启" else "通知监听未开启 · 点击前往开启"
                capability == AiCapability.FILES ->
                    if (systemGranted) "已授权 ${safRoots.size} 个文件夹 · 点击添加更多"
                    else "未选择授权文件夹 · 点击选择"
                capability.runtimePermissions().isEmpty() -> "无需额外系统权限"
                systemGranted -> "系统权限已授予"
                else -> "系统权限未授予 · 点击授权"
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
                        "移除",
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
                        text = tier.displayLabel(capability),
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

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            onImport(uri) { msg ->
                importing = false
                message = msg
            }
        }
    }

    ModuleScaffold(title = "技能管理", onBack = onBack) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item {
                SectionLabel("安装与创建")
                SettingsCaption("技能以 SKILL.md（YAML 头 + Markdown 指令）保存在私有目录，AI 命中描述时按需加载全文。")
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(
                        text = if (showEditor && editingName == null) "收起" else "新建技能",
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
                        text = if (importing) "导入中…" else "导入 .md / .zip",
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
                        Text(if (editingName == null) "新建技能" else "编辑技能: $editingName", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                        MinimalInput(name, { name = it }, "技能标识，如 weekly-report")
                        Spacer(Modifier.height(8.dp))
                        MinimalInput(desc, { desc = it }, "适用场景与触发条件描述（注入系统提示词）")
                        Spacer(Modifier.height(8.dp))
                        Text("SKILL.md 正文（Markdown 指令）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                text = if (enabled) "保存并启用" else "保存（停用）",
                                onClick = {
                                    if (name.isBlank()) { message = "请填写技能标识"; return@MinimalButton }
                                    onSave(name, desc, body, enabled) { msg -> message = msg; if (msg.contains("✓")) showEditor = false }
                                },
                                compact = true,
                                modifier = Modifier.weight(1f)
                            )
                            MinimalButton(
                                text = "取消",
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
                SectionLabel("已安装技能 (${skills.size})")
                Spacer(Modifier.height(6.dp))
            }
            if (skills.isEmpty()) {
                item { SettingsCaption("暂无技能。可点击上方新建，或导入包含 SKILL.md 的 ZIP 包。") }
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
                            text = if (skill.enabled) "已启用" else "已停用",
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
    emptyLabel: String = "未指定",
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = sessions.firstOrNull { it.key == selectedKey }
    val display = when {
        selectedKey.isBlank() -> emptyLabel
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
                        text = { Text(emptyLabel, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = {
                            expanded = false
                            onSelect("")
                        }
                    )
                }
                if (sessions.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("暂无可选会话，请先连接并刷新", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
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
