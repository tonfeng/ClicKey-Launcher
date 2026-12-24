package com.clickey.launcher.ui

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.R
import com.clickey.launcher.assistant.AssistantRole
import com.clickey.launcher.cli.CliExtensionAuth
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.AiRuntimeMode
import com.clickey.launcher.data.CallItem
import com.clickey.launcher.data.CalEvent
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.data.MAX_KEYBOARD_ROW_DP
import com.clickey.launcher.data.MIN_KEYBOARD_ROW_DP
import com.clickey.launcher.data.NoteEntity
import com.clickey.launcher.data.SystemDataSource
import com.clickey.launcher.data.TodoEntity
import com.clickey.launcher.data.isKeyboardSpaceInsufficient
import com.clickey.launcher.data.keyboardRowHeightForTotalDp
import com.clickey.launcher.data.keyboardTotalHeightDp
import com.clickey.launcher.service.TimerService
import com.clickey.launcher.service.TimerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ModuleScaffold(
    title: String,
    onBack: () -> Unit,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "‹ Back",
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = onBack).padding(vertical = 1.dp, horizontal = 2.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            trailing?.invoke()
        }
        Spacer(Modifier.height(2.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
        Spacer(Modifier.height(2.dp))
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                content()
            }
        }
    }
}

@Composable
fun MinimalInput(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Done,
    onSubmit: (() -> Unit)? = null,
    password: Boolean = false,
    enabled: Boolean = true
) {
    BasicTextField(
        value = value,
        onValueChange = { if (enabled) onChange(it) },
        modifier = modifier
            .fillMaxWidth()
            .background(
                if (enabled) MaterialTheme.colorScheme.surface
                else MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)
            )
            .padding(horizontal = 10.dp, vertical = 10.dp),
        singleLine = true,
        textStyle = TextStyle(
            color = if (enabled) MaterialTheme.colorScheme.onBackground
            else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
        enabled = enabled,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onDone = { onSubmit?.invoke() },
            onSend = { onSubmit?.invoke() },
            onGo = { onSubmit?.invoke() }
        ),
        decorationBox = { inner ->
            if (value.isEmpty()) {
                Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
            inner()
        }
    )
}

@Composable
fun MinimalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
    compact: Boolean = false,
    enabled: Boolean = true
) {
    val padding = if (compact) PaddingValues(horizontal = 2.dp, vertical = 8.dp)
        else PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    if (outlined) {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = MaterialTheme.shapes.small,
            contentPadding = padding
        ) {
            Text(
                text,
                fontSize = if (compact) 12.sp else 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (enabled) 1f else 0.35f),
                maxLines = if (compact) 1 else Int.MAX_VALUE,
                softWrap = !compact
            )
        }
    } else {
        Button(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.onBackground,
                contentColor = MaterialTheme.colorScheme.background,
                disabledContainerColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.35f),
                disabledContentColor = MaterialTheme.colorScheme.background
            ),
            shape = MaterialTheme.shapes.small,
            contentPadding = if (compact) padding else PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                text,
                fontSize = if (compact) 12.sp else 13.sp,
                maxLines = if (compact) 1 else Int.MAX_VALUE,
                softWrap = !compact
            )
        }
    }
}

@Composable
internal fun ProgressBarSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val trackWidth = 230.dp
    val trackHeight = 10.dp
    val thumbSize = 10.dp
    val density = androidx.compose.ui.platform.LocalDensity.current
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnFinished by rememberUpdatedState(onValueChangeFinished)
    var trackWidthPx by remember { mutableFloatStateOf(with(density) { trackWidth.toPx() }) }
    val fraction = value.coerceIn(0f, 1f)

    fun updateFromX(x: Float) {
        currentOnChange((x / trackWidthPx).coerceIn(0f, 1f))
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(trackWidthPx) {
                detectTapGestures(
                    onPress = { offset ->
                        updateFromX(offset.x)
                        if (tryAwaitRelease()) currentOnFinished()
                    }
                )
            }
            .pointerInput(trackWidthPx) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> updateFromX(offset.x) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        updateFromX(change.position.x)
                    },
                    onDragEnd = { currentOnFinished() }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                .onSizeChanged { trackWidthPx = it.width.toFloat() }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f))
            )
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(((trackWidthPx - thumbSize.toPx()) * fraction).roundToInt(), 0)
                    }
                    .size(thumbSize)
                    .background(MaterialTheme.colorScheme.onBackground)
            )
        }
    }
}

@Composable
fun EmptyHint(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, fontFamily = JetBrainsMono)
    }
}

@Composable
fun NotesScreen(notes: List<NoteEntity>, onBack: () -> Unit, onAdd: (String) -> Unit, onDelete: (Long) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    ModuleScaffold(title = "Note (${notes.size})", onBack = onBack) {
        Column(modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(notes, key = { it.id }) { note ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text("#${note.id}", fontFamily = JetBrainsMono, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(34.dp))
                        Text(note.content, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.ui_delete_short), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { onDelete(note.id) }.padding(start = 8.dp))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                }
                if (notes.isEmpty()) item { Text(stringResource(R.string.ui_notes_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(vertical = 16.dp)) }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MinimalInput(input, { input = it }, stringResource(R.string.ui_note_new_hint), modifier = Modifier.weight(1f), onSubmit = {
                    if (input.isNotBlank()) { onAdd(input); input = "" }
                })
                Spacer(Modifier.width(8.dp))
                MinimalButton(stringResource(R.string.ui_save), { if (input.isNotBlank()) { onAdd(input); input = "" } })
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun TodosScreen(todos: List<TodoEntity>, onBack: () -> Unit, onAdd: (String) -> Unit, onToggle: (Long, Boolean) -> Unit, onDelete: (Long) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    ModuleScaffold(title = "Todo (${todos.count { !it.done }})", onBack = onBack) {
        Column(modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(todos, key = { it.id }) { todo ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onToggle(todo.id, !todo.done) }.padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(if (todo.done) "[x]" else "[ ]", fontFamily = JetBrainsMono, fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(32.dp))
                        Text(
                            "#${todo.id} ${todo.text}",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                textDecoration = if (todo.done) TextDecoration.LineThrough else TextDecoration.None,
                                color = if (todo.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Text(stringResource(R.string.ui_delete_short), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { onDelete(todo.id) }.padding(start = 8.dp))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MinimalInput(input, { input = it }, stringResource(R.string.ui_todo_new_hint), modifier = Modifier.weight(1f), onSubmit = {
                    if (input.isNotBlank()) { onAdd(input); input = "" }
                })
                Spacer(Modifier.width(8.dp))
                MinimalButton(stringResource(R.string.ui_add), { if (input.isNotBlank()) { onAdd(input); input = "" } })
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}


@Composable
fun TimerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val remaining by com.clickey.launcher.service.TimerState.remainingSeconds.collectAsStateSafe()
    val running by com.clickey.launcher.service.TimerState.running.collectAsStateSafe()
    val label by com.clickey.launcher.service.TimerState.label.collectAsStateSafe()
    var customMin by rememberSaveable { mutableStateOf("") }

    ModuleScaffold(title = "Timer", onBack = onBack) {
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            Text(
                text = if (running) TimerState.format(remaining) else "00:00",
                fontFamily = JetBrainsMono,
                fontSize = 56.sp,
                fontWeight = FontWeight.Light,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (label.isNotBlank()) Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1L to "1m", 5L to "5m", 10L to "10m", 25L to "25m").forEach { (min, txt) ->
                    MinimalButton(txt, { TimerService.start(context, min * 60L) }, outlined = true)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                MinimalInput(customMin, { customMin = it.filter { c -> c.isDigit() } }, stringResource(R.string.ui_timer_custom_minutes), modifier = Modifier.weight(1f), onSubmit = {
                    customMin.toLongOrNull()?.let { TimerService.start(context, it * 60L) }
                })
                Spacer(Modifier.width(8.dp))
                MinimalButton(stringResource(R.string.ui_start), { customMin.toLongOrNull()?.let { TimerService.start(context, it * 60L) } })
            }
            Spacer(Modifier.height(16.dp))
            if (running) {
                MinimalButton(stringResource(R.string.ui_timer_stop), { TimerService.stop(context) }, outlined = true, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
            Text("提示：桌面可直接输入 /timer 10m 启动计时", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private enum class LauncherRequestMethod { POPUP, SETTINGS }

private data class DefaultLauncherRequester(
    val isDefault: Boolean,
    val statusText: String?,
    val showRetryDialog: Boolean,
    val nextMethod: LauncherRequestMethod,
    val onRequest: () -> Unit,
    val onRetry: () -> Unit,
    val onDismissRetry: () -> Unit
)

private fun isDefaultLauncher(context: Context): Boolean {
    val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val resolved = context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
    if (resolved?.activityInfo?.packageName == context.packageName) return true
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
        }.getOrDefault(false)
    } else false
}

@Composable
private fun rememberDefaultLauncherRequester(): DefaultLauncherRequester {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isDefault by remember { mutableStateOf(isDefaultLauncher(context)) }
    var awaitingResult by rememberSaveable { mutableStateOf(false) }
    var nextMethod by rememberSaveable { mutableStateOf(LauncherRequestMethod.POPUP) }
    var showRetryDialog by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    val defaultDoneText = stringResource(R.string.ui_default_launcher_done)
    val defaultSettingsFailedText = stringResource(R.string.ui_default_launcher_settings_failed)
    val defaultRetryLaterText = stringResource(R.string.ui_default_launcher_retry_later)

    fun checkResult() {
        val nowDefault = isDefaultLauncher(context)
        isDefault = nowDefault
        if (nowDefault) {
            awaitingResult = false
            showRetryDialog = false
            statusText = defaultDoneText
        } else if (awaitingResult) {
            awaitingResult = false
            showRetryDialog = true
        }
    }

    fun openSettingsFallback(): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_HOME_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        scope.launch {
            delay(400)
            checkResult()
        }
    }

    fun launchRequest(method: LauncherRequestMethod) {
        showRetryDialog = false
        if (method == LauncherRequestMethod.POPUP && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val roleManager = context.getSystemService(RoleManager::class.java)
                if (roleManager != null &&
                    roleManager.isRoleAvailable(RoleManager.ROLE_HOME) &&
                    !roleManager.isRoleHeld(RoleManager.ROLE_HOME)
                ) {
                    awaitingResult = true
                    nextMethod = LauncherRequestMethod.SETTINGS
                    roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME))
                    return
                }
            } catch (_: Exception) {
            }
        }
        if (openSettingsFallback()) {
            awaitingResult = true
            nextMethod = LauncherRequestMethod.POPUP
        } else {
            awaitingResult = false
            statusText = defaultSettingsFailedText
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        checkResult()
    }

    return DefaultLauncherRequester(
        isDefault = isDefault,
        statusText = statusText,
        showRetryDialog = showRetryDialog,
        nextMethod = nextMethod,
        onRequest = {
            if (isDefaultLauncher(context)) {
                isDefault = true
                statusText = defaultDoneText
            } else {
                launchRequest(LauncherRequestMethod.POPUP)
            }
        },
        onRetry = { launchRequest(nextMethod) },
        onDismissRetry = {
            showRetryDialog = false
            awaitingResult = false
            statusText = defaultRetryLaterText
        }
    )
}

@Composable
fun SettingsScreen(
    state: LauncherUiState,
    extensions: List<ExtensionEntity>,
    onBack: () -> Unit,
    onSaveOc: (String, String, String) -> Unit,
    onPairCode: (String) -> Unit = {},
    onDisconnectOc: (Boolean) -> Unit = {},
    onThemeChange: (Boolean) -> Unit,
    onEmbeddedKeyboardChange: (Boolean) -> Unit,
    onKeyboardLayoutChange: (Int, Int) -> Unit,
    onLocalModeChange: (Boolean) -> Unit,
    onAiRuntimeModeChange: (AiRuntimeMode) -> Unit,
    onActiveCliChange: (String) -> Unit,
    onContextWindowChange: (Int) -> Unit,
    onSaveCliAuth: (String, CliExtensionAuth) -> Unit,
    onCapabilityLevelChange: (AiCapability, AiPermissionLevel) -> Unit,
    onDeleteExt: (String) -> Unit,
    onInstallExt: (String, (String) -> Unit) -> Unit,
    onOpenCliSettings: () -> Unit,
    onOpenSkillSettings: () -> Unit = {},
    onSaveWeatherCity: (String, (Boolean, String) -> Unit) -> Unit,
    onClearWeather: () -> Unit,
    onDateStyleChange: (String) -> Unit,
    onFontScaleChange: (Float) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onSetDefaultOcSession: (String) -> Unit = {},
    onSetReminderOcSession: (String) -> Unit = {},
    onSetNotificationOcSession: (String) -> Unit = {},
    onRefreshOcSessions: () -> Unit = {},
    onSetOcNotificationForwarding: (Boolean) -> Unit = {},
    onSetLocationServiceEnabled: (Boolean) -> Unit = {},
    onSetLocationPlugin: (String, String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val launcherRequester = rememberDefaultLauncherRequester()
    var weatherCity by rememberSaveable(state.settings.weatherCity) { mutableStateOf(state.settings.weatherCity) }
    var weatherMsg by remember { mutableStateOf("") }

    ModuleScaffold(title = "Settings", onBack = onBack) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item {
                MinimalButton(
                    text = stringResource(R.string.ui_open_system_settings),
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    outlined = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(16.dp))
            }
            item {
                var assistantHeld by remember { mutableStateOf(AssistantRole.isHeld(context)) }
                val assistantLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { assistantHeld = AssistantRole.isHeld(context) }
                val aiEnabled = !state.settings.localMode &&
                    state.settings.aiRuntimeMode == com.clickey.launcher.data.AiRuntimeMode.OPENCLAW
                SectionLabel(stringResource(R.string.ui_section_assistant))
                SubLabel(
                    when {
                        !aiEnabled -> stringResource(R.string.ui_assistant_hint_unavailable)
                        assistantHeld -> stringResource(R.string.ui_assistant_hint_held)
                        else -> stringResource(R.string.ui_assistant_hint_set)
                    }
                )
                Spacer(Modifier.height(6.dp))
                MinimalButton(
                    text = if (assistantHeld) stringResource(R.string.ui_assistant_held) else stringResource(R.string.ui_assistant_set_default),
                    onClick = {
                        AssistantRole.requestIntent(context)?.let { intent ->
                            runCatching { assistantLauncher.launch(intent) }
                        }
                    },
                    outlined = !assistantHeld,
                    enabled = aiEnabled,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(16.dp))
            }
            item {
                AiIntegrationSettings(
                    state = state,
                    extensions = extensions,
                    onLocalModeChange = onLocalModeChange,
                    onAiRuntimeModeChange = onAiRuntimeModeChange,
                    onSaveOc = onSaveOc,
                    onPairCode = onPairCode,
                    onDisconnectOc = onDisconnectOc,
                    onActiveCliChange = onActiveCliChange,
                    onContextWindowChange = onContextWindowChange,
                    onOpenCliSettings = onOpenCliSettings,
                    onOpenSkillSettings = onOpenSkillSettings,
                    onSetDefaultOcSession = onSetDefaultOcSession,
                    onSetReminderOcSession = onSetReminderOcSession,
                    onSetNotificationOcSession = onSetNotificationOcSession,
                    onRefreshOcSessions = onRefreshOcSessions
                )
            }
            item {
                SettingsSectionDivider()
                SectionLabel(stringResource(R.string.ui_section_appearance))
                SubLabel(stringResource(R.string.ui_theme))
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(stringResource(R.string.ui_theme_dark), { onThemeChange(false) }, outlined = state.settings.lightTheme, modifier = Modifier.weight(1f))
                    MinimalButton(stringResource(R.string.ui_theme_light), { onThemeChange(true) }, outlined = !state.settings.lightTheme, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(14.dp))
                SubLabel(stringResource(R.string.ui_font_size_global))
                Spacer(Modifier.height(6.dp))
                val fontScales = listOf(0.85f to "Small", 1.0f to "Default", 1.15f to "Large", 1.3f to "Extra")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fontScales.forEach { (value, label) ->
                        MinimalButton(
                            label,
                            { onFontScaleChange(value) },
                            outlined = kotlin.math.abs(state.settings.fontScale - value) > 0.01f,
                            compact = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                SubLabel(stringResource(R.string.ui_keyboard_embedded))
                Spacer(Modifier.height(6.dp))
                val screenHeightDp = LocalConfiguration.current.screenHeightDp
                val kbSpaceInsufficient = isKeyboardSpaceInsufficient(
                    screenHeightDp,
                    state.settings.keyboardRowHeightDp,
                    state.settings.keyboardChinDp
                )
                val keyboardActive = state.settings.embeddedKeyboard && !kbSpaceInsufficient
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(
                        stringResource(R.string.ui_enable),
                        { if (!kbSpaceInsufficient) onEmbeddedKeyboardChange(true) },
                        outlined = !keyboardActive,
                        enabled = !kbSpaceInsufficient,
                        modifier = Modifier.weight(1f)
                    )
                    MinimalButton(stringResource(R.string.ui_disable), { onEmbeddedKeyboardChange(false) }, outlined = keyboardActive, modifier = Modifier.weight(1f))
                }
                Text(
                    if (kbSpaceInsufficient) stringResource(R.string.ui_keyboard_space_insufficient)
                    else stringResource(R.string.ui_keyboard_enable_hint),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
                if (state.settings.embeddedKeyboard) {
                    Spacer(Modifier.height(14.dp))
                    SubLabel(stringResource(R.string.ui_keyboard_layout))
                    val kbHeight = state.settings.keyboardRowHeightDp
                    val kbChin = state.settings.keyboardChinDp
                    var heightDrag by remember(kbHeight, kbChin) {
                        mutableFloatStateOf(keyboardTotalHeightDp(kbHeight, kbChin).toFloat())
                    }
                    var chinDrag by remember(kbChin) { mutableFloatStateOf(kbChin.toFloat()) }
                    val minTotalDp = (MIN_KEYBOARD_ROW_DP * 4 + 18 + chinDrag.roundToInt()).toFloat()
                    val maxTotalDp = (MAX_KEYBOARD_ROW_DP * 4 + 18 + chinDrag.roundToInt()).toFloat()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.ui_key_row_height), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.width(68.dp))
                        ProgressBarSlider(
                            value = ((heightDrag - minTotalDp) / (maxTotalDp - minTotalDp)).coerceIn(0f, 1f),
                            onValueChange = {
                                heightDrag = minTotalDp + it * (maxTotalDp - minTotalDp)
                            },
                            onValueChangeFinished = {
                                val chin = chinDrag.roundToInt()
                                val row = keyboardRowHeightForTotalDp(heightDrag.roundToInt(), chin)
                                heightDrag = keyboardTotalHeightDp(row, chin).toFloat()
                                onKeyboardLayoutChange(row, chin)
                            },
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${keyboardTotalHeightDp(heightDrag.roundToInt(), chinDrag.roundToInt())} dp",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(64.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.ui_key_bottom_padding), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.width(68.dp))
                        ProgressBarSlider(
                            value = chinDrag / 140f,
                            onValueChange = {
                                val prevChin = chinDrag.roundToInt()
                                chinDrag = it * 140f
                                heightDrag += (chinDrag.roundToInt() - prevChin)
                            },
                            onValueChangeFinished = {
                                onKeyboardLayoutChange(
                                    keyboardRowHeightForTotalDp(heightDrag.roundToInt(), chinDrag.roundToInt()),
                                    chinDrag.roundToInt()
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (chinDrag < 2.5f) stringResource(R.string.ui_disable) else "${chinDrag.roundToInt()} dp",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(64.dp)
                        )
                    }
                }
            }
            item {
                SettingsSectionDivider()
                SectionLabel(stringResource(R.string.ui_section_date_style))
                val previewSize = 36
                Column(modifier = Modifier.padding(bottom = 10.dp)) {
                    formatDateLines(state.dateText, state.settings.dateStyle).forEachIndexed { index, line ->
                        val primary = index == 0
                        Text(
                            text = line,
                            fontSize = if (primary) previewSize.sp else (previewSize * 0.62f).sp,
                            lineHeight = if (primary) (previewSize * 1.12f).sp else (previewSize * 0.78f).sp,
                            fontWeight = if (primary) FontWeight.Light else FontWeight.Normal,
                            letterSpacing = if (primary) (-0.5).sp else 0.sp,
                            color = if (primary) MaterialTheme.colorScheme.onBackground
                            else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f)
                        )
                    }
                }
                val dateStyles = listOf(
                    "default" to stringResource(R.string.ui_date_style_default),
                    "short_weekday" to stringResource(R.string.ui_date_style_short_weekday),
                    "date_first" to stringResource(R.string.ui_date_style_date_first),
                    "month_first" to stringResource(R.string.ui_date_style_month_first),
                    "compact" to stringResource(R.string.ui_date_style_compact),
                    "date_only" to stringResource(R.string.ui_date_style_date_only)
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    dateStyles.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (key, label) ->
                                MinimalButton(
                                    label,
                                    { onDateStyleChange(key) },
                                    outlined = state.settings.dateStyle != key,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
            item {
                SettingsSectionDivider()
                SectionLabel(stringResource(R.string.ui_section_weather))
                MinimalInput(weatherCity, { weatherCity = it }, stringResource(R.string.ui_weather_city_hint))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MinimalButton(
                        if (state.weatherLoading) stringResource(R.string.ui_weather_fetching) else stringResource(R.string.ui_weather_save_refresh),
                        {
                            if (!state.weatherLoading) {
                                onSaveWeatherCity(weatherCity) { _, msg -> weatherMsg = msg }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MinimalButton(stringResource(R.string.ui_weather_disable), {
                        weatherCity = ""
                        weatherMsg = ""
                        onClearWeather()
                    }, outlined = true, modifier = Modifier.weight(1f))
                }
                val weatherStatus = state.weather?.let { "${it.city}: ${it.summary}" } ?: weatherMsg
                if (weatherStatus.isNotBlank()) {
                    Text(weatherStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                }
            }
            item {
                SettingsSectionDivider()
                SectionLabel(stringResource(R.string.ui_section_system_permissions))
                MinimalButton(
                    if (launcherRequester.isDefault) stringResource(R.string.ui_default_launcher_is_default) else stringResource(R.string.ui_default_launcher_set),
                    launcherRequester.onRequest,
                    outlined = !launcherRequester.isDefault,
                    modifier = Modifier.fillMaxWidth()
                )
                launcherRequester.statusText?.let { msg ->
                    Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                }
                Spacer(Modifier.height(16.dp))
                CapabilityPermissionsSettings(
                    state = state,
                    onCapabilityLevelChange = onCapabilityLevelChange,
                    onOpenNotificationSettings = onOpenNotificationSettings,
                    onSetOcNotificationForwarding = onSetOcNotificationForwarding,
                    onSetLocationServiceEnabled = onSetLocationServiceEnabled,
                    onSetLocationPlugin = onSetLocationPlugin
                )
                Spacer(Modifier.height(16.dp))
                var showLicenses by remember { mutableStateOf(false) }
                Text(
                    stringResource(R.string.ui_open_source_licenses),
                    fontSize = 13.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showLicenses = true }
                        .padding(vertical = 10.dp)
                )
                if (showLicenses) {
                    OpenSourceLicensesDialog(onDismiss = { showLicenses = false })
                }
            }
            val visibleExtensions = extensions.filter {
                !(state.settings.localMode && it.type == "oc") &&
                    !(state.settings.aiRuntimeMode == AiRuntimeMode.CLI && !state.settings.localMode && it.type == "oc") &&
                    !(state.settings.aiRuntimeMode == AiRuntimeMode.CLI && !state.settings.localMode &&
                        (it.type == "cli" || com.clickey.launcher.cli.CliExtensionRuntime.isAiCapable(it)))
            }
            item {
                SettingsSectionDivider()
                SectionLabel(stringResource(R.string.ui_extensions_title, visibleExtensions.size))
                if (visibleExtensions.isEmpty()) {
                    Text(
                        "桌面输入 /ext add <别名> <http|cmd|cli> <目标> 添加",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(visibleExtensions, key = { it.alias }) { ext ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("/${ext.alias} [${ext.type}]", fontFamily = JetBrainsMono, fontSize = 13.sp)
                        Text(ext.target, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(stringResource(R.string.ui_delete_short), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { onDeleteExt(ext.alias) }.padding(6.dp))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        if (launcherRequester.showRetryDialog) {
            AlertDialog(
                onDismissRequest = launcherRequester.onDismissRetry,
                title = { Text(stringResource(R.string.ui_launcher_dialog_title)) },
                text = {
                    Text(
                        if (launcherRequester.nextMethod == LauncherRequestMethod.SETTINGS)
                            stringResource(R.string.ui_launcher_dialog_settings_text)
                        else
                            stringResource(R.string.ui_launcher_dialog_popup_text)
                    )
                },
                confirmButton = {
                    TextButton(onClick = launcherRequester.onRetry) {
                        Text(if (launcherRequester.nextMethod == LauncherRequestMethod.SETTINGS) stringResource(R.string.ui_go_to_settings) else stringResource(R.string.ui_request_popup))
                    }
                },
                dismissButton = {
                    TextButton(onClick = launcherRequester.onDismissRetry) { Text(stringResource(R.string.ui_not_now)) }
                }
            )
        }
    }
}

@Composable
private fun SettingsSectionDivider() {
    Spacer(Modifier.height(18.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), thickness = 0.5.dp)
    Spacer(Modifier.height(16.dp))
}

@Composable
internal fun SubLabel(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.9f))
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
}

@Composable
internal fun PermissionPrompt(hint: String, action: String, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        MinimalButton(action, onClick)
    }
}

@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateSafe(): androidx.compose.runtime.State<T> =
    this.collectAsStateWithLifecycle()
