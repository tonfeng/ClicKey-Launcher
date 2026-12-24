package com.clickey.launcher.ui

import android.Manifest
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.R
import com.clickey.launcher.data.CallItem
import com.clickey.launcher.data.ContactInfo
import com.clickey.launcher.data.PhoneInput
import com.clickey.launcher.data.SystemDataSource
import com.clickey.launcher.data.isKeyboardSpaceInsufficient
import com.clickey.launcher.service.TimerState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneScreen(
    state: LauncherUiState,
    timerSeconds: Long,
    timerIsRunning: Boolean,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onQueryChange: (String) -> Unit,
    onAppendChar: (Char) -> Unit,
    onDeleteChar: () -> Unit,
    onSubmit: () -> Unit,
    onCallContact: (ContactInfo) -> Unit,
    onRequestContactsPermission: () -> Unit,
    onStartAddContact: () -> Unit,
    onCancelAddContact: () -> Unit,
    onAppendToContact: (ContactInfo) -> Unit,
    onOpenDialer: () -> Unit,
    onOpenNotifications: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val touchFocus = remember { FocusRequester() }
    var useSystemIme by rememberSaveable { mutableStateOf(false) }
    var shiftState by rememberSaveable { mutableStateOf(ShiftState.OFF) }

    val hasHardKeyboard = remember {
        com.clickey.launcher.data.detectHardKeyboard(context)
    }
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val keyboardMode = com.clickey.launcher.data.resolveInputKeyboardMode(
        embeddedKeyboardSetting = state.settings.embeddedKeyboard,
        hasHardKeyboard = hasHardKeyboard,
        screenHeightDp = screenHeightDp,
        rowHeightDp = state.settings.keyboardRowHeightDp,
        chinDp = state.settings.keyboardChinDp
    )
    val embeddedEnabled = keyboardMode == com.clickey.launcher.data.InputKeyboardMode.EMBEDDED
    val showEmbeddedKeyboard = embeddedEnabled && !useSystemIme
    // 内置键盘关闭时默认使用系统输入法；实体键盘下也允许主动调起系统输入法
    val systemImeActive = !showEmbeddedKeyboard

    val system = remember { SystemDataSource(context) }
    var calls by remember { mutableStateOf<List<CallItem>>(emptyList()) }
    var hasLogPerm by remember { mutableStateOf(system.hasPermission(Manifest.permission.READ_CALL_LOG)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasLogPerm = it
        if (it) calls = system.recentCalls(20)
    }
    val inAddContactMode = state.addContactPendingNumber != null
    val showCallLog = !inAddContactMode && (state.phoneQuery.isBlank() || state.phoneQuery.trim().equals("log", true))
    LaunchedEffect(Unit) { if (hasLogPerm) calls = system.recentCalls(20) }

    val chinDp = state.settings.keyboardChinDp.dp
    val kbRowHeight = state.settings.keyboardRowHeightDp.dp

    val imeVisible = WindowInsets.isImeVisible
    var systemImeWasShown by remember { mutableStateOf(false) }
    LaunchedEffect(useSystemIme, imeVisible) {
        if (!useSystemIme) {
            systemImeWasShown = false
        } else if (imeVisible) {
            systemImeWasShown = true
        } else if (systemImeWasShown) {
            systemImeWasShown = false
            useSystemIme = false
        }
    }
    LaunchedEffect(showEmbeddedKeyboard) {
        if (showEmbeddedKeyboard) keyboard?.hide()
    }
    LaunchedEffect(systemImeActive) {
        if (systemImeActive) {
            runCatching { touchFocus.requestFocus() }
            keyboard?.show()
        }
    }
    BackHandler(enabled = useSystemIme && embeddedEnabled) {
        useSystemIme = false
        keyboard?.hide()
    }
    // 「添加到联系人」模式下，系统返回键先取消模式、不离开屏幕
    BackHandler(enabled = inAddContactMode) {
        onCancelAddContact()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "‹ Back",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable {
                    if (inAddContactMode) onCancelAddContact() else onBack()
                }.padding(vertical = 6.dp, horizontal = 2.dp)
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = "Phone",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)

        Spacer(Modifier.height(10.dp))
        val q = state.phoneQuery.trim()
        val pendingNumber = state.addContactPendingNumber
        val hint = when {
            pendingNumber != null -> stringResource(R.string.ui_phone_hint_save_name, pendingNumber)
            q.isEmpty() -> stringResource(R.string.ui_phone_hint_idle)
            state.filteredContacts.isNotEmpty() -> stringResource(R.string.ui_phone_hint_contact)
            PhoneInput.isDialableNumber(q) -> stringResource(R.string.ui_phone_hint_dial)
            else -> stringResource(R.string.ui_phone_hint_no_match)
        }
        if (showEmbeddedKeyboard) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("# ", fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(state.phoneQuery, fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
                Text("▏", fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = hint,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        } else {
            BasicTextField(
                value = state.phoneQuery,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth().focusRequester(touchFocus),
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onBackground,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSubmit() }, onDone = { onSubmit() }),
                decorationBox = { inner ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("# ", fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box(modifier = Modifier.weight(1f)) {
                            if (state.phoneQuery.isEmpty()) {
                                Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            inner()
                        }
                    }
                }
            )
        }
        Spacer(Modifier.height(8.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.contactsPermissionNeeded && !showCallLog) {
                Text(
                    text = stringResource(R.string.ui_contacts_permission_hint),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onRequestContactsPermission).padding(horizontal = 8.dp, vertical = 10.dp)
                )
            } else if (state.filteredContacts.isNotEmpty()) {
                // 候选列表 + 底部「+ 添加到联系人」行（仅当输入是可拨号码且不在 addContact 模式时）
                val canAdd = !inAddContactMode && PhoneInput.isDialableNumber(q)
                LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
                    itemsIndexed(state.filteredContacts, key = { _, c -> "contact_${c.id}_${c.phoneNumber}" }) { index, contact ->
                        val selected = index == state.selectedIndex
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                                .clickable {
                                    if (inAddContactMode) onAppendToContact(contact)
                                    else onCallContact(contact)
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text(if (selected) "▸ " else "  ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            Text(
                                text = if (inAddContactMode) stringResource(R.string.ui_phone_append_to, contact.name) else contact.name,
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = contact.phoneNumber,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (canAdd) {
                        item(key = "add_contact_row") {
                            val selected = state.selectedIndex == state.filteredContacts.size
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable { onStartAddContact() }
                                    .padding(horizontal = 8.dp, vertical = 10.dp)
                            ) {
                                Text(if (selected) "▸ " else "  ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                Text(
                                    text = stringResource(R.string.ui_phone_add_contact),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = q,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            } else if (PhoneInput.isDialableNumber(q) && !showCallLog) {
                // 可拨号码但无匹配联系人：单独显示「+ 添加到联系人」行
                val isSelected = state.selectedIndex == 0
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) MaterialTheme.colorScheme.surface else Color.Transparent)
                        .clickable { onStartAddContact() }
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Text(if (isSelected) "▸ " else "  ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    Text(
                        text = stringResource(R.string.ui_phone_add_contact),
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = q,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (showCallLog) {
                when {
                    !hasLogPerm -> Text(
                        text = stringResource(R.string.ui_phone_call_log_permission),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                            .clickable { permLauncher.launch(Manifest.permission.READ_CALL_LOG) }
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                    calls.isEmpty() -> Text(
                        text = stringResource(R.string.ui_phone_no_calls),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                    else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(calls, key = { "${it.number}_${it.date}" }) { call ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { onQueryChange(call.number) }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(call.name ?: call.number, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground)
                                    Text(call.number, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(system.formatTime(call.date), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
        val statusParts = buildList {
            if (timerIsRunning) add(stringResource(R.string.status_timer, TimerState.format(timerSeconds)))
            if (state.upcomingEvents.isNotEmpty()) add(stringResource(R.string.status_upcoming_events, state.upcomingEvents.size))
        }
        if (statusParts.isNotEmpty()) {
            Text(
                text = statusParts.joinToString("  ·  "),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
            )
        }

        when {
            showEmbeddedKeyboard -> {
                EmbeddedKeyboard(
                    rowHeight = kbRowHeight,
                    shiftState = shiftState,
                    onShiftClick = {
                        shiftState = when (shiftState) {
                            ShiftState.OFF -> ShiftState.ONESHOT
                            ShiftState.ONESHOT -> ShiftState.CAPS
                            ShiftState.CAPS -> ShiftState.OFF
                        }
                    },
                    onChar = { ch ->
                        onAppendChar(ch)
                        if (shiftState == ShiftState.ONESHOT && ch.isLetter()) {
                            shiftState = ShiftState.OFF
                        }
                    },
                    onBackspace = onDeleteChar,
                    onEnter = {
                        onSubmit()
                        shiftState = ShiftState.OFF
                    },
                    onBack = onBack,
                    onHome = onHome,
                    onNotifications = onOpenNotifications,
                    onSwitchToSystemIme = { useSystemIme = true },
                    onQuickPeriod = {},
                    onDialPad = onOpenDialer
                )
                if (chinDp > 0.dp) {
                    Spacer(Modifier.height(chinDp))
                }
            }
            useSystemIme && embeddedEnabled -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.ui_phone_back_to_embedded_kb),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable {
                            keyboard?.hide()
                            useSystemIme = false
                        }.padding(vertical = 4.dp, horizontal = 4.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = stringResource(R.string.ui_phone_done),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.clickable {
                            onSubmit()
                            useSystemIme = false
                        }.padding(vertical = 4.dp, horizontal = 4.dp)
                    )
                }
            }
            else -> Spacer(Modifier.height(8.dp))
        }
    }
}
