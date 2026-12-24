package com.clickey.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class ShiftState { OFF, ONESHOT, CAPS }

private fun kbIcon(name: String, pathData: String): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = PathParser().parsePathString(pathData).toNodes(), fill = SolidColor(Color.Black))
        .build()

private val IconShift = kbIcon("shift", "M12,5 L4.5,12.5 L8.5,12.5 L8.5,18.5 L15.5,18.5 L15.5,12.5 L19.5,12.5 Z")
private val IconCaps = kbIcon("caps", "M12,4 L4.5,11.5 L8.5,11.5 L8.5,16.5 L15.5,16.5 L15.5,11.5 L19.5,11.5 Z M8.5,18.5 L15.5,18.5 L15.5,20.5 L8.5,20.5 Z")
private val IconHome = kbIcon("home", "M12,3.5 L2.5,11.5 L5,11.5 L5,20 L10,20 L10,14.5 L14,14.5 L14,20 L19,20 L19,11.5 L21.5,11.5 Z")
private val IconBack = kbIcon("back", "M20,11 L7.8,11 L13.4,5.4 L12,4 L4,12 L12,20 L13.4,18.6 L7.8,13 L20,13 Z")
private val IconNotify = kbIcon("notify", "M12,22 C13.1,22 14,21.1 14,20 L10,20 C10,21.1 10.9,22 12,22 Z M18,16 L18,10 C18,6.9 16.1,4.4 13.5,3.7 L13.5,3 C13.5,2.2 12.8,1.5 12,1.5 C11.2,1.5 10.5,2.2 10.5,3 L10.5,3.7 C7.9,4.4 6,6.9 6,10 L6,16 L4,18 L4,19 L20,19 L20,18 Z M16,17 L8,17 L8,10 C8,7.8 9.8,6 12,6 C14.2,6 16,7.8 16,10 Z")
private val IconBackspace = kbIcon("backspace", "M22,3 L7,3 C6.3,3 5.7,3.4 5.3,3.9 L0,12 L5.3,20.1 C5.7,20.6 6.3,21 7,21 L22,21 C23.1,21 24,20.1 24,19 L24,5 C24,3.9 23.1,3 22,3 Z M22,19 L7.1,19 L2.5,12 L7.1,5 L22,5 Z M17.6,8 L15,10.6 L12.4,8 L11,9.4 L13.6,12 L11,14.6 L12.4,16 L15,13.4 L17.6,16 L19,14.6 L16.4,12 L19,9.4 Z")
private val IconEnter = kbIcon("enter", "M19,7 L19,13 L6.8,13 L11.4,8.4 L10,7 L3,14 L10,21 L11.4,19.6 L6.8,15 L21,15 L21,7 Z")
private val IconKeyboard = kbIcon("keyboard", "M20,5 L4,5 C2.9,5 2,5.9 2,7 L2,17 C2,18.1 2.9,19 4,19 L20,19 C21.1,19 22,18.1 22,17 L22,7 C22,5.9 21.1,5 20,5 Z M20,17 L4,17 L4,7 L20,7 L20,17 Z M5,8 L7,8 L7,10 L5,10 Z M8,8 L10,8 L10,10 L8,10 Z M11,8 L13,8 L13,10 L11,10 Z M14,8 L16,8 L16,10 L14,10 Z M17,8 L19,8 L19,10 L17,10 Z M5,11 L7,11 L7,13 L5,13 Z M8,11 L10,11 L10,13 L8,13 Z M11,11 L13,11 L13,13 L11,13 Z M14,11 L16,11 L16,13 L14,13 Z M17,11 L19,11 L19,13 L17,13 Z M7,14 L17,14 L17,16 L7,16 Z")
private val IconDialpad = kbIcon("dialpad", "M6,3 C4.9,3 4,3.9 4,5 C4,6.1 4.9,7 6,7 C7.1,7 8,6.1 8,5 C8,3.9 7.1,3 6,3 Z M12,3 C10.9,3 10,3.9 10,5 C10,6.1 10.9,7 12,7 C13.1,7 14,6.1 14,5 C14,3.9 13.1,3 12,3 Z M18,3 C16.9,3 16,3.9 16,5 C16,6.1 16.9,7 18,7 C19.1,7 20,6.1 20,5 C20,3.9 19.1,3 18,3 Z M6,9 C4.9,9 4,9.9 4,11 C4,12.1 4.9,13 6,13 C7.1,13 8,12.1 8,11 C8,9.9 7.1,9 6,9 Z M12,9 C10.9,9 10,9.9 10,11 C10,12.1 10.9,13 12,13 C13.1,13 14,12.1 14,11 C14,9.9 13.1,9 12,9 Z M18,9 C16.9,9 16,9.9 16,11 C16,12.1 16.9,13 18,13 C19.1,13 20,12.1 20,11 C20,9.9 19.1,9 18,9 Z M6,15 C4.9,15 4,15.9 4,17 C4,18.1 4.9,19 6,19 C7.1,19 8,18.1 8,17 C8,15.9 7.1,15 6,15 Z M12,15 C10.9,15 10,15.9 10,17 C10,18.1 10.9,19 12,19 C13.1,19 14,18.1 14,17 C14,15.9 13.1,15 12,15 Z M18,15 C16.9,15 16,15.9 16,17 C16,18.1 16.9,19 18,19 C19.1,19 20,18.1 20,17 C20,15.9 19.1,15 18,15 Z")

private data class LetterKey(val label: String, val fly: Char)

private val ROW_1 = listOf(
    LetterKey("Q", '0'), LetterKey("W", '1'), LetterKey("E", '2'), LetterKey("R", '3'),
    LetterKey("T", '('), LetterKey("Y", ')'), LetterKey("U", '_'), LetterKey("I", '-'),
    LetterKey("O", '+'), LetterKey("P", '@')
)

private val ROW_2 = listOf(
    LetterKey("A", '*'), LetterKey("S", '4'), LetterKey("D", '5'), LetterKey("F", '6'),
    LetterKey("G", '/'), LetterKey("H", ':'), LetterKey("J", '#'), LetterKey("K", '\''),
    LetterKey("L", '"')
)

private val ROW_3 = listOf(
    LetterKey("Z", '7'), LetterKey("X", '8'), LetterKey("C", '9'), LetterKey("V", '?'),
    LetterKey("B", '!'), LetterKey("N", ','), LetterKey("M", '.')
)

@Composable
fun EmbeddedKeyboard(
    rowHeight: Dp = 42.dp,
    shiftState: ShiftState,
    onShiftClick: () -> Unit,
    onChar: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClearInput: () -> Unit = {},
    onEnter: () -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onNotifications: () -> Unit,
    onSwitchToSystemIme: () -> Unit,
    onQuickPeriod: () -> Unit,
    onDialPad: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uppercase = shiftState != ShiftState.OFF
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val flySlopPx = with(density) { 14.dp.toPx() }
    val cancelSlopPx = with(density) { 56.dp.toPx() }

    val keyColor = MaterialTheme.colorScheme.surfaceVariant
    val keyPressedColor = MaterialTheme.colorScheme.outlineVariant
    val borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    val activeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val contentColor = MaterialTheme.colorScheme.onBackground
    val subColor = MaterialTheme.colorScheme.onSurfaceVariant

    fun letterInput(c: Char): Char =
        if (uppercase) c.uppercaseChar() else c.lowercaseChar()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Row 1: QWERTYUIOP (10 keys)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            ROW_1.forEach { key ->
                KbKey(
                    rowHeight = rowHeight,
                    label = if (uppercase) key.label else key.label.lowercase(),
                    flyLabel = key.fly.toString(),
                    weight = 1f,
                    keyColor = keyColor,
                    pressedColor = keyPressedColor,
                    activeColor = keyColor,
                    borderColor = borderColor,
                    contentColor = contentColor,
                    subColor = subColor,
                    haptic = haptic,
                    flySlopPx = flySlopPx,
                    cancelSlopPx = cancelSlopPx,
                    modifier = Modifier.weight(1f)
                ) { flown ->
                    onChar(if (flown) key.fly else letterInput(key.label.first()))
                }
            }
        }

        // Row 2: ASDFGHJKL + Backspace (10 keys)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            ROW_2.forEach { key ->
                KbKey(
                    rowHeight = rowHeight,
                    label = if (uppercase) key.label else key.label.lowercase(),
                    flyLabel = key.fly.toString(),
                    weight = 1f,
                    keyColor = keyColor,
                    pressedColor = keyPressedColor,
                    activeColor = keyColor,
                    borderColor = borderColor,
                    contentColor = contentColor,
                    subColor = subColor,
                    haptic = haptic,
                    flySlopPx = flySlopPx,
                    cancelSlopPx = cancelSlopPx,
                    modifier = Modifier.weight(1f)
                ) { flown ->
                    onChar(if (flown) key.fly else letterInput(key.label.first()))
                }
            }
            KbActionKey(
                rowHeight = rowHeight,
                icon = IconBackspace,
                iconSize = 19.dp,
                weight = 1.2f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = keyColor,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                repeatOnLongPress = true,
                onLongAction = onClearInput,
                onAction = onBackspace,
                modifier = Modifier.weight(1.2f)
            )
        }

        // Row 3: alt + ZXCVBNM + [system IME] + Enter (11 keys)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            KbActionKey(
                rowHeight = rowHeight,
                label = "alt",
                weight = 1.25f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = keyColor,
                borderColor = borderColor,
                contentColor = subColor,
                haptic = haptic,
                onAction = onBack,
                modifier = Modifier.weight(1.25f)
            )
            ROW_3.forEach { key ->
                KbKey(
                    rowHeight = rowHeight,
                    label = if (uppercase) key.label else key.label.lowercase(),
                    flyLabel = key.fly.toString(),
                    weight = 1f,
                    keyColor = keyColor,
                    pressedColor = keyPressedColor,
                    activeColor = keyColor,
                    borderColor = borderColor,
                    contentColor = contentColor,
                    subColor = subColor,
                    haptic = haptic,
                    flySlopPx = flySlopPx,
                    cancelSlopPx = cancelSlopPx,
                    modifier = Modifier.weight(1f)
                ) { flown ->
                    onChar(if (flown) key.fly else letterInput(key.label.first()))
                }
            }
            KbActionKey(
                rowHeight = rowHeight,
                icon = IconKeyboard,
                iconSize = 20.dp,
                contentDescription = stringResource(R.string.ui_kb_switch_to_system_ime),
                weight = 1.25f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = activeColor,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                onAction = onSwitchToSystemIme,
                modifier = Modifier.weight(1.25f)
            )
            KbActionKey(
                rowHeight = rowHeight,
                icon = IconEnter,
                iconSize = 18.dp,
                weight = 1.25f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = keyColor,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                onAction = onEnter,
                modifier = Modifier.weight(1.25f)
            )
        }

        // Row 4: Shift, Home, Back, Space, Notifications
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            KbActionKey(
                rowHeight = rowHeight,
                icon = if (shiftState == ShiftState.CAPS) IconCaps else IconShift,
                iconSize = 19.dp,
                weight = 1.25f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = activeColor,
                isActive = shiftState != ShiftState.OFF,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                onAction = onShiftClick,
                modifier = Modifier.weight(1.25f)
            )
            KbActionKey(
                rowHeight = rowHeight,
                icon = IconHome,
                iconSize = 17.dp,
                weight = 1f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = keyColor,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                onAction = onHome,
                modifier = Modifier.weight(1f)
            )
            KbActionKey(
                rowHeight = rowHeight,
                icon = IconBack,
                iconSize = 18.dp,
                weight = 1f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = keyColor,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                onAction = onBack,
                modifier = Modifier.weight(1f)
            )
            if (onDialPad != null) {
                KbActionKey(
                    rowHeight = rowHeight,
                    icon = IconDialpad,
                    iconSize = 22.dp,
                    weight = 3.6f,
                    keyColor = keyColor,
                    pressedColor = keyPressedColor,
                    activeColor = keyColor,
                    borderColor = borderColor,
                    contentColor = contentColor,
                    haptic = haptic,
                    contentDescription = stringResource(R.string.ui_kb_open_dialer),
                    onAction = onDialPad,
                    modifier = Modifier.weight(3.6f)
                )
            } else {
                SpaceKey(
                    rowHeight = rowHeight,
                    weight = 3.6f,
                    keyColor = keyColor,
                    pressedColor = keyPressedColor,
                    borderColor = borderColor,
                    contentColor = contentColor,
                    haptic = haptic,
                    onSpace = { onChar(' ') },
                    onQuickPeriod = onQuickPeriod,
                    modifier = Modifier.weight(3.6f)
                )
            }
            KbActionKey(
                rowHeight = rowHeight,
                icon = IconNotify,
                iconSize = 18.dp,
                weight = 1.25f,
                keyColor = keyColor,
                pressedColor = keyPressedColor,
                activeColor = keyColor,
                borderColor = borderColor,
                contentColor = contentColor,
                haptic = haptic,
                onAction = onNotifications,
                modifier = Modifier.weight(1.25f)
            )
        }
    }
}

@Composable
private fun KbKey(
    rowHeight: Dp,
    label: String,
    flyLabel: String?,
    weight: Float,
    keyColor: Color,
    pressedColor: Color,
    activeColor: Color,
    borderColor: Color,
    contentColor: Color,
    subColor: Color,
    haptic: androidx.compose.ui.hapticfeedback.HapticFeedback,
    flySlopPx: Float,
    cancelSlopPx: Float,
    modifier: Modifier = Modifier,
    onTrigger: (flown: Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    var showFlyHint by remember { mutableStateOf(false) }
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    val currentHaptic by rememberUpdatedState(haptic)

    Box(
        modifier = modifier
            .height(rowHeight)
            .clip(RoundedCornerShape(5.dp))
            .background(if (pressed) pressedColor else keyColor)
            .border(0.5.dp, borderColor, RoundedCornerShape(5.dp))
            .pointerInput(flyLabel, flySlopPx, cancelSlopPx) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        pressed = true
                        showFlyHint = false
                        val startY = down.position.y
                        val startX = down.position.x
                        var flown = false
                        var cancelled = false

                        val longPressJob = if (flyLabel != null) {
                            launch {
                                delay(380)
                                if (pressed && !flown && !cancelled) {
                                    flown = true
                                    showFlyHint = true
                                    currentHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentOnTrigger(true)
                                }
                            }
                        } else null

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val dy = change.position.y - startY
                            val dx = change.position.x - startX
                            if (!flown && flyLabel != null && dy < -flySlopPx && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.2f) {
                                flown = true
                                longPressJob?.cancel()
                                currentHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                currentOnTrigger(true)
                                change.consume()
                            }
                            if (!flown && (kotlin.math.abs(dx) > cancelSlopPx || dy > cancelSlopPx)) {
                                cancelled = true
                                longPressJob?.cancel()
                            }
                        }
                        longPressJob?.cancel()
                        if (!flown && !cancelled) {
                            currentHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnTrigger(false)
                        }
                        pressed = false
                        showFlyHint = false
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontFamily = JetBrainsMono,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            modifier = Modifier.padding(top = if (flyLabel != null) 5.dp else 0.dp)
        )
        if (flyLabel != null) {
            Text(
                text = flyLabel,
                fontSize = if (showFlyHint) 11.sp else 9.sp,
                fontFamily = JetBrainsMono,
                color = if (showFlyHint) contentColor else subColor,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = 4.dp)
            )
        }
    }
}

@Composable
private fun KbActionKey(
    rowHeight: Dp,
    label: String? = null,
    icon: ImageVector? = null,
    iconSize: Dp = 18.dp,
    contentDescription: String? = label,
    weight: Float,
    keyColor: Color,
    pressedColor: Color,
    activeColor: Color,
    borderColor: Color,
    contentColor: Color,
    haptic: androidx.compose.ui.hapticfeedback.HapticFeedback,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    repeatOnLongPress: Boolean = false,
    onLongAction: (() -> Unit)? = null,
    onAction: () -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnLongAction by rememberUpdatedState(onLongAction)
    val currentHaptic by rememberUpdatedState(haptic)

    Box(
        modifier = modifier
            .height(rowHeight)
            .clip(RoundedCornerShape(5.dp))
            .background(if (pressed) pressedColor else if (isActive) activeColor else keyColor)
            .border(0.5.dp, borderColor, RoundedCornerShape(5.dp))
            .pointerInput(repeatOnLongPress) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        pressed = true
                        currentHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnAction()
                        var cancelled = false
                        val repeatJob = if (repeatOnLongPress) {
                            launch {
                                delay(400)
                                if (!pressed || cancelled) return@launch
                                val longAction = currentOnLongAction
                                if (longAction != null) {
                                    longAction()
                                    pressed = false
                                } else {
                                    while (pressed && !cancelled) {
                                        currentOnAction()
                                        delay(55)
                                    }
                                }
                            }
                        } else null

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (kotlin.math.abs(dx) > 60f * density || dy > 60f * density) {
                                cancelled = true
                                repeatJob?.cancel()
                            }
                        }
                        repeatJob?.cancel()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(iconSize)
            )
        } else if (label != null) {
            Text(
                text = label,
                fontSize = if (label.length > 1) 12.sp else 16.sp,
                fontFamily = JetBrainsMono,
                color = contentColor
            )
        }
    }
}

@Composable
private fun SpaceKey(
    rowHeight: Dp,
    weight: Float,
    keyColor: Color,
    pressedColor: Color,
    borderColor: Color,
    contentColor: Color,
    haptic: androidx.compose.ui.hapticfeedback.HapticFeedback,
    onSpace: () -> Unit,
    onQuickPeriod: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    val currentOnSpace by rememberUpdatedState(onSpace)
    val currentOnQuickPeriod by rememberUpdatedState(onQuickPeriod)
    val currentHaptic by rememberUpdatedState(haptic)

    Box(
        modifier = modifier
            .height(rowHeight)
            .clip(RoundedCornerShape(5.dp))
            .background(if (pressed) pressedColor else keyColor)
            .border(0.5.dp, borderColor, RoundedCornerShape(5.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pressed = true
                    currentHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        if (kotlin.math.abs(dx) > 80f || kotlin.math.abs(dy) > 80f) {
                            cancelled = true
                        }
                    }
                    pressed = false
                    if (cancelled) return@awaitEachGesture
                    val now = System.currentTimeMillis()
                    if (now - lastTapAt < 320L) {
                        lastTapAt = 0L
                        currentOnQuickPeriod()
                    } else {
                        lastTapAt = now
                        currentOnSpace()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.45f)
                    .height(2.dp)
                    .background(contentColor.copy(alpha = 0.55f))
            )
        }
    }
}
