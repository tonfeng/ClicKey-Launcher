package com.clickey.launcher.ui

import android.content.Context
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clickey.launcher.LauncherUiState
import com.clickey.launcher.R
import com.clickey.launcher.cli.ExtensionInstanceState
import com.clickey.launcher.cli.ExtensionNetworkMode
import com.clickey.launcher.cli.InstanceStatus
import com.clickey.launcher.data.isKeyboardSpaceInsufficient
import com.clickey.launcher.service.TimerState
import kotlin.math.roundToInt

internal data class CliHintAction(
    val label: String,
    val fillText: String? = null,
    val autoSubmit: Boolean = false,
    /** 非空时点击后跳转到 PhoneScreen 并带入该号码（用于「添加到联系人」交互） */
    val navigateToPhone: String? = null
)

/**
 * 将输入框提示语拆分为可点击项：点击后用 fillText 自动填充输入框；fillText 为 null 时仅聚焦输入框。
 */
internal fun cliHintActions(context: Context, rawInput: String, extAliases: List<String> = emptyList()): List<CliHintAction> {
    if (rawInput.isBlank()) {
        return listOf(
            CliHintAction("@ msg", "@"),
            CliHintAction("# dail", "#"),
            CliHintAction("! note", "!"),
            CliHintAction("* cal", "*"),
            CliHintAction("+ timer", "+"),
            CliHintAction("- todo", "-")
        )
    }
    val t = com.clickey.launcher.data.PhoneInput.normalizeSymbols(rawInput).trimStart()
    fun leaf(label: String, command: String) = CliHintAction(label, command, autoSubmit = true)
    fun arg(base: String, label: String, suffix: String = "") =
        if (suffix.isEmpty()) CliHintAction(label, "$base ")
        else leaf(label, "$base $suffix")
    if (t.startsWith("/")) {
        val cmdPart = t.drop(1)
        val rawCmd = cmdPart.substringBefore(" ").lowercase()
        if (!cmdPart.contains(" ")) {
            if (rawCmd.isEmpty()) return listOf(leaf(context.getString(R.string.clibottom_hint_help_all), "/help"))
            val allCommands = listOf("help", "msg", "dial", "note", "todo", "timer", "weather", "fav", "ext", "settings")
            val matches = when {
                rawCmd == "sms" -> listOf("msg")
                rawCmd == "config" -> listOf("settings")
                rawCmd in allCommands -> listOf(rawCmd)
                else -> allCommands.filter { it.startsWith(rawCmd) }
            }
            if (matches.isEmpty()) return listOf(CliHintAction(cliHint(context, rawInput), null))
            if (matches.size > 1) {
                return matches.map { CliHintAction("/$it", "/$it ") }
            }
            val base = "/${matches.first()}"
            return when (matches.first()) {
                "help" -> listOf(leaf(context.getString(R.string.clibottom_hint_help_all), "/help"))
                "settings" -> listOf(leaf(context.getString(R.string.clibottom_hint_open_settings), "/settings"))
                "msg" -> listOf(arg(base, context.getString(R.string.clibottom_hint_sms_args)), arg(base, context.getString(R.string.clibottom_hint_list_inbox), "list"))
                "dial" -> listOf(arg(base, context.getString(R.string.clibottom_hint_dial_args)), arg(base, context.getString(R.string.clibottom_hint_log_calls), "log"))
                "note" -> listOf(arg(base, context.getString(R.string.clibottom_hint_note_args)), arg(base, context.getString(R.string.clibottom_hint_list_view), "list"), CliHintAction("del <id>", "$base del "))
                "todo" -> listOf(arg(base, context.getString(R.string.clibottom_hint_todo_args)), arg(base, context.getString(R.string.clibottom_hint_list_view), "list"), CliHintAction("done <id>", "$base done "))
                "timer" -> listOf(leaf(context.getString(R.string.clibottom_hint_timer_example), "$base 10m"), leaf(context.getString(R.string.clibottom_hint_stop), "$base stop"))
                "weather" -> listOf(arg(base, context.getString(R.string.clibottom_hint_city)), CliHintAction(context.getString(R.string.clibottom_hint_set_city), "$base set "), leaf(context.getString(R.string.clibottom_hint_off), "$base off"))
                "fav" -> listOf(arg(base, context.getString(R.string.clibottom_hint_fav_args)))
                "ext" -> listOf(
                    leaf(context.getString(R.string.clibottom_hint_list_all), "$base list"),
                    CliHintAction(context.getString(R.string.clibottom_hint_install), "$base install "),
                    CliHintAction(context.getString(R.string.clibottom_hint_start), "$base start "),
                    CliHintAction(context.getString(R.string.clibottom_hint_stop), "$base stop "),
                    leaf(context.getString(R.string.clibottom_hint_status), "$base status"),
                    CliHintAction(context.getString(R.string.clibottom_hint_logs), "$base logs "),
                    CliHintAction(context.getString(R.string.clibottom_hint_net), "$base net "),
                    CliHintAction(context.getString(R.string.clibottom_hint_bg), "$base bg "),
                    CliHintAction(context.getString(R.string.clibottom_hint_new), "$base new "),
                    CliHintAction(context.getString(R.string.clibottom_hint_del), "$base del ")
                )
                else -> listOf(CliHintAction(cliHint(context, rawInput), null))
            }
        }
        val canonicalCmd = when (rawCmd) {
            "sms" -> "msg"
            "dail" -> "dial"
            "config" -> "settings"
            else -> rawCmd
        }
        val base = "/$canonicalCmd"
        val rest = cmdPart.substringAfter(" ", "").trimStart()
        val subCmd = rest.substringBefore(" ").lowercase()
        fun aliasHints(sub: String, needMore: Boolean, includeAll: Boolean = false): List<CliHintAction> {
            val prefix = rest.substringAfter(" ", "").substringBefore(" ").trim()
            val pool = buildList {
                if (includeAll) add("all")
                extAliases.forEach { add(it) }
            }.filter { it.startsWith(prefix, ignoreCase = true) }
            if (pool.isEmpty()) {
                return listOf(CliHintAction(if (sub == "stop") context.getString(R.string.clibottom_hint_enter_ext_alias_or_all) else context.getString(R.string.clibottom_hint_enter_ext_alias), null))
            }
            return pool.map { alias ->
                if (needMore) CliHintAction(alias, "$base $sub $alias ")
                else leaf(alias, "$base $sub $alias")
            }
        }
        if (canonicalCmd == "ext") {
            if (!rest.contains(" ")) {
                return listOf(
                    leaf("list", "$base list"),
                    CliHintAction(context.getString(R.string.clibottom_hint_install_source), "$base install "),
                    CliHintAction(context.getString(R.string.clibottom_hint_start_alias), "$base start "),
                    CliHintAction(context.getString(R.string.clibottom_hint_stop_alias_all), "$base stop "),
                    leaf(context.getString(R.string.clibottom_hint_status_alias), "$base status"),
                    CliHintAction(context.getString(R.string.clibottom_hint_logs_alias), "$base logs "),
                    CliHintAction(context.getString(R.string.clibottom_hint_net_alias_mode), "$base net "),
                    CliHintAction(context.getString(R.string.clibottom_hint_bg_alias), "$base bg "),
                    CliHintAction(context.getString(R.string.clibottom_hint_new_alias), "$base new "),
                    CliHintAction(context.getString(R.string.clibottom_hint_del_alias), "$base del ")
                ).filter { subCmd.isEmpty() || it.label.substringBefore(" ").startsWith(subCmd) }
            }
            val afterSub = rest.substringAfter(" ", "").trimStart()
            val target = afterSub.substringBefore(" ").trim()
            val hasThirdArg = afterSub.substringAfter(" ", "").trim().isNotEmpty()
            if (target.isBlank()) {
                return when (subCmd) {
                    "start", "logs", "del" -> aliasHints(subCmd, needMore = false)
                    "stop" -> aliasHints(subCmd, needMore = false, includeAll = true)
                    "status", "net", "bg", "parser" -> aliasHints(subCmd, needMore = true)
                    else -> listOf(CliHintAction(cliHint(context, rawInput), null))
                }
            }
            if (!hasThirdArg) {
                when (subCmd) {
                    "net" -> return listOf(
                        leaf(context.getString(R.string.clibottom_hint_loopback), "$base net $target loopback"),
                        leaf(context.getString(R.string.clibottom_hint_nat), "$base net $target nat"),
                        leaf(context.getString(R.string.clibottom_hint_passthrough), "$base net $target passthrough")
                    )
                    "bg" -> return listOf(
                        leaf(context.getString(R.string.clibottom_hint_on), "$base bg $target on"),
                        leaf(context.getString(R.string.clibottom_hint_off), "$base bg $target off")
                    )
                    "parser" -> return listOf(
                        leaf(context.getString(R.string.clibottom_hint_auto), "$base parser $target auto"),
                        leaf(context.getString(R.string.clibottom_hint_raw), "$base parser $target raw"),
                        CliHintAction(context.getString(R.string.clibottom_hint_json_path), "$base parser $target ")
                    )
                }
            }
            val thirdArg = afterSub.substringAfter(" ", "").substringBefore(" ").trim()
            if (subCmd == "net" && thirdArg == "nat" && afterSub.substringAfter(" ", "").endsWith(" ")) {
                return listOf(
                    leaf(context.getString(R.string.clibottom_hint_enter_auto_port), "$base net $target nat"),
                    CliHintAction(context.getString(R.string.clibottom_hint_enter_external_port), null)
                )
            }
            return listOf(CliHintAction(cliHint(context, rawInput), null))
        }
        return when (canonicalCmd) {
            "msg" -> when {
                rest.isEmpty() -> listOf(arg(base, context.getString(R.string.clibottom_hint_sms_args)), arg(base, context.getString(R.string.clibottom_hint_list_inbox), "list"))
                "list".startsWith(subCmd) -> listOf(arg(base, context.getString(R.string.clibottom_hint_list_inbox), "list"))
                else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_send_sms), null))
            }
            "dial" -> when {
                rest.isEmpty() -> listOf(
                    arg(base, context.getString(R.string.clibottom_hint_dial_args)),
                    arg(base, context.getString(R.string.clibottom_hint_log_calls), "log")
                )
                "log".startsWith(subCmd) -> listOf(arg(base, context.getString(R.string.clibottom_hint_log_calls), "log"))
                com.clickey.launcher.data.PhoneInput.isDialableNumber(rest) -> listOf(
                    CliHintAction(context.getString(R.string.clibottom_hint_enter_call), null),
                    CliHintAction(context.getString(R.string.clibottom_hint_add_contact), null, navigateToPhone = rest)
                )
                else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_call), null))
            }
            "note" -> when {
                rest.isEmpty() -> listOf(
                    arg(base, context.getString(R.string.clibottom_hint_note_args)), arg(base, context.getString(R.string.clibottom_hint_list_view), "list"), CliHintAction("del <id>", "$base del ")
                )
                subCmd == "del" && rest.contains(" ") -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_note_id), null))
                "list".startsWith(subCmd) -> listOf(arg(base, context.getString(R.string.clibottom_hint_list_view), "list"))
                "del".startsWith(subCmd) -> listOf(CliHintAction("del <id>", "$base del "))
                else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_save_note), null))
            }
            "todo" -> when {
                rest.isEmpty() -> listOf(
                    arg(base, context.getString(R.string.clibottom_hint_todo_args)), arg(base, context.getString(R.string.clibottom_hint_list_view), "list"), CliHintAction("done <id>", "$base done ")
                )
                subCmd == "done" && rest.contains(" ") -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_todo_id), null))
                "list".startsWith(subCmd) -> listOf(arg(base, context.getString(R.string.clibottom_hint_list_view), "list"))
                "done".startsWith(subCmd) -> listOf(CliHintAction("done <id>", "$base done "))
                else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_add_todo), null))
            }
            "timer" -> when {
                rest.isEmpty() -> listOf(leaf(context.getString(R.string.clibottom_hint_timer_example), "$base 10m"), leaf(context.getString(R.string.clibottom_hint_stop), "$base stop"))
                "stop".startsWith(subCmd) -> listOf(leaf(context.getString(R.string.clibottom_hint_stop), "$base stop"))
                else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_start_timer), null))
            }
            "weather" -> when {
                rest.isEmpty() -> listOf(
                    arg(base, context.getString(R.string.clibottom_hint_city)), CliHintAction(context.getString(R.string.clibottom_hint_set_city), "$base set "), leaf(context.getString(R.string.clibottom_hint_off), "$base off")
                )
                subCmd == "set" && rest.contains(" ") -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_city), null))
                "set".startsWith(subCmd) -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_set_city), "$base set "))
                "off".startsWith(subCmd) -> listOf(leaf(context.getString(R.string.clibottom_hint_off), "$base off"))
                else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_query_weather), null))
            }
            "fav" -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_toggle_favorite), null))
            "help" -> listOf(leaf(context.getString(R.string.clibottom_hint_enter_show_help), "/help"))
            "settings" -> listOf(leaf(context.getString(R.string.clibottom_hint_enter_open_settings), "/settings"))
            else -> listOf(CliHintAction(cliHint(context, rawInput), null))
        }
    }
    val symPrefix = t.take(1)
    val symArg = t.drop(1).trimStart().lowercase()
    // 中文输入法输出的全角符号：给出半角补全建议，方便快速切换
    fullWidthSymbolSuggestion(context, rawInput)?.let { return listOf(it) }
    return when (t.first()) {
        '@' -> when {
            symArg.isEmpty() -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_sms_prefix), "@"), leaf(context.getString(R.string.clibottom_hint_list_inbox), "@list"))
            "list".startsWith(symArg) -> listOf(leaf(context.getString(R.string.clibottom_hint_list_inbox), "@list"))
            else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_send_sms), null))
        }
        '#', ':' -> when {
            symArg.isEmpty() -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_dial_prefix), symPrefix), leaf(context.getString(R.string.clibottom_hint_log), "${symPrefix}log"))
            "log".startsWith(symArg) -> listOf(leaf(context.getString(R.string.clibottom_hint_log), "${symPrefix}log"))
            com.clickey.launcher.data.PhoneInput.isDialableNumber(symArg) -> listOf(
                CliHintAction(context.getString(R.string.clibottom_hint_enter_call), null),
                CliHintAction(context.getString(R.string.clibottom_hint_add_contact), null, navigateToPhone = symArg)
            )
            else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_call), null))
        }
        '!' -> when {
            symArg.isEmpty() -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_note_prefix), "!"), leaf(context.getString(R.string.clibottom_hint_list_view), "!list"))
            "list".startsWith(symArg) -> listOf(leaf(context.getString(R.string.clibottom_hint_list_view), "!list"))
            else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_save_note), null))
        }
        '+' -> when {
            symArg.isEmpty() -> listOf(leaf(context.getString(R.string.clibottom_hint_timer_example), "+10m"), leaf(context.getString(R.string.clibottom_hint_stop), "+stop"))
            "stop".startsWith(symArg) -> listOf(leaf(context.getString(R.string.clibottom_hint_stop), "+stop"))
            else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_start_timer), null))
        }
        '-' -> when {
            symArg.isEmpty() -> listOf(
                CliHintAction(context.getString(R.string.clibottom_hint_todo_prefix), "-"),
                leaf(context.getString(R.string.clibottom_hint_list_view), "-list"),
                CliHintAction("done <id>", "-done ")
            )
            "list".startsWith(symArg) -> listOf(leaf(context.getString(R.string.clibottom_hint_list_view), "-list"))
            "done".startsWith(symArg) -> listOf(CliHintAction("done <id>", "-done "))
            else -> listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_add_todo), null))
        }
        '*' -> if (symArg.isEmpty()) {
            listOf(CliHintAction(context.getString(R.string.clibottom_hint_open_calendar), "*"), CliHintAction(context.getString(R.string.clibottom_hint_quick_add), "*"))
        } else {
            listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_quick_add_event), null))
        }
        else -> if (com.clickey.launcher.cli.CliParser.isPlainAiCandidate(rawInput)) {
            listOf(
                CliHintAction(context.getString(R.string.clibottom_hint_enter_send_ai), null),
                CliHintAction(context.getString(R.string.clibottom_hint_convert_to_ai), "/ai $rawInput")
            )
        } else {
            listOf(CliHintAction(context.getString(R.string.clibottom_hint_enter_open_app_search), null))
        }
    }
}

/**
 * 输入区与提示语布局：提示语优先放在光标右侧；剩余宽度不足时整体换到下一行。
 */
@Composable
private fun InputWithHintLayout(
    cursorXPx: Float,
    modifier: Modifier = Modifier,
    inputContent: @Composable () -> Unit,
    hintContent: @Composable () -> Unit
) {
    val gapPx = with(LocalDensity.current) { 6.dp.roundToPx() }
    SubcomposeLayout(modifier = modifier) { constraints ->
        val inputPlaceable = subcompose("input") {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                inputContent()
            }
        }.first().measure(constraints)

        val cursor = cursorXPx.roundToInt().coerceIn(0, constraints.maxWidth)
        val naturalHint = subcompose("hint_inline") { hintContent() }
            .first()
            .measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = 8192))

        if (cursor + gapPx + naturalHint.width <= constraints.maxWidth) {
            val inputBaseline = inputPlaceable[FirstBaseline]
            val hintBaseline = naturalHint[FirstBaseline]
            val hintY = if (inputBaseline >= 0 && hintBaseline >= 0) {
                inputBaseline - hintBaseline
            } else {
                ((inputPlaceable.height - naturalHint.height) / 2).coerceAtLeast(0)
            }
            layout(constraints.maxWidth, inputPlaceable.height) {
                inputPlaceable.placeRelative(0, 0)
                naturalHint.placeRelative(cursor + gapPx, hintY)
            }
        } else {
            val wrappedHint = subcompose("hint_wrapped") { hintContent() }
                .first()
                .measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(constraints.maxWidth, inputPlaceable.height + wrappedHint.height) {
                inputPlaceable.placeRelative(0, 0)
                wrappedHint.placeRelative(0, inputPlaceable.height)
            }
        }
    }
}

internal fun cliHint(context: Context, input: String): String {
    if (input.isBlank()) return "@ msg  # dail  ! note  * cal  + timer  - todo"
    val t = com.clickey.launcher.data.PhoneInput.normalizeSymbols(input).trimStart()
    if (t.startsWith("/")) {
        val cmd = t.drop(1).trimStart().substringBefore(" ").lowercase()
        return when {
            cmd.isEmpty() || "help".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_all)
            "msg".startsWith(cmd) || "sms".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_msg)
            "dail".startsWith(cmd) || "dial".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_dial)
            "note".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_note)
            "todo".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_todo)
            "timer".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_timer)
            "weather".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_weather)
            "fav".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_fav)
            "notify".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_notify)
            "oc".startsWith(cmd) || "openclaw".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_oc)
            "cal".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_cal)
            "ext".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_ext)
            "setting".startsWith(cmd) -> context.getString(R.string.clibottom_hint_open_settings)
            "set".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_set)
            "open".startsWith(cmd) -> context.getString(R.string.clibottom_hint_help_open)
            else -> ""
        }
    }
    return when (t.first()) {
        '@' -> if (t.drop(1).isBlank()) context.getString(R.string.clibottom_hint_sym_sms) else ""
        '#', ':' -> if (t.drop(1).isBlank()) context.getString(R.string.clibottom_hint_sym_dial) else ""
        '!' -> if (t.drop(1).isBlank()) context.getString(R.string.clibottom_hint_sym_note) else ""
        '*' -> if (t.drop(1).isBlank()) context.getString(R.string.clibottom_hint_sym_cal) else ""
        '+' -> if (t.drop(1).isBlank()) context.getString(R.string.clibottom_hint_sym_timer) else ""
        '-' -> if (t.drop(1).isBlank()) context.getString(R.string.clibottom_hint_sym_todo) else ""
        else -> ""
    }
}

/**
 * 中文输入法下输入的全角符号前缀，给出对应的半角补全建议。
 * 例如输入「／」「！」「—」时提示可切换为「/」「!」「-」。
 */
internal fun fullWidthSymbolSuggestion(context: Context, rawInput: String): CliHintAction? {
    val t = rawInput.trimStart()
    val first = t.firstOrNull() ?: return null
    val halfWidth = when (first) {
        '／', '、' -> "/"
        '！' -> "!"
        '－' -> "-"
        '：' -> ":"
        '＃' -> "#"
        '＊' -> "*"
        '＋' -> "+"
        '＠' -> "@"
        // 破折号现在转下划线_，不给出"切换为 - 待办"建议
        '—', '–', 'ー' -> return null
        else -> return null
    }
    val rest = t.drop(1)
    val label = when (halfWidth) {
        "/" -> context.getString(R.string.clibottom_switch_to_command, halfWidth)
        "!" -> context.getString(R.string.clibottom_switch_to_note, halfWidth)
        "-" -> context.getString(R.string.clibottom_switch_to_todo, halfWidth)
        ":" -> context.getString(R.string.clibottom_switch_to_dial, halfWidth)
        "#" -> context.getString(R.string.clibottom_switch_to_dial, halfWidth)
        "*" -> context.getString(R.string.clibottom_switch_to_calendar, halfWidth)
        "+" -> context.getString(R.string.clibottom_switch_to_timer, halfWidth)
        "@" -> context.getString(R.string.clibottom_switch_to_sms, halfWidth)
        else -> context.getString(R.string.clibottom_switch_to_symbol, halfWidth)
    }
    return CliHintAction(label, halfWidth + rest)
}

internal fun activeServicesStatus(context: Context, instances: Collection<ExtensionInstanceState>): String? {
    val active = instances.filter { it.isActive }.sortedBy { it.alias }
    if (active.isEmpty()) return null
    val first = active.first()
    val detail = when {
        first.status == InstanceStatus.STARTING -> context.getString(R.string.clibottom_service_starting)
        first.networkMode == ExtensionNetworkMode.NAT && first.natExternalPort > 0 -> ":${first.natExternalPort}"
        first.port > 0 -> ":${first.port}"
        else -> "PID ${first.pid}"
    }
    return if (active.size == 1) context.getString(R.string.clibottom_service_active, first.alias, detail)
    else context.getString(R.string.clibottom_service_active_more, first.alias, detail, active.size)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CliBottomBar(
    state: LauncherUiState,
    timerSeconds: Long,
    timerIsRunning: Boolean,
    timerLabel: String,
    onCliChange: (String) -> Unit,
    onAppendChar: (Char) -> Unit,
    onDeleteChar: () -> Unit,
    onQuickPeriod: () -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenMessages: () -> Unit = {},
    onOpenCalendar: () -> Unit = {},
    touchMode: Boolean,
    onTouchModeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focusTrigger: Int = 0,
    allowEmbeddedKeyboard: Boolean = true,
    hintOverride: ((String) -> String)? = null,
    onCancelPendingFile: () -> Unit = {},
    onResolveExtensionDeletion: (Boolean) -> Unit = {},
    onOpenReminderSession: () -> Unit = {},
    onOpenLatestActiveOcSession: () -> Unit = {},
    onNavigateToAddContact: (String) -> Unit = {},
    aiTargetLabel: String = "",
    defaultSessionRunning: Boolean = false,
    onAbortDefaultSession: () -> Unit = {},
    isLockedToBottom: Boolean = false
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val touchFocus = remember { FocusRequester() }
    var cursorXPx by remember { mutableFloatStateOf(0f) }
    var useSystemIme by rememberSaveable { mutableStateOf(false) }
    var shiftState by rememberSaveable { mutableStateOf(ShiftState.OFF) }
    // 内置键盘被关闭时，输入栏直接走系统输入法

    val hasHardKeyboard = remember {
        com.clickey.launcher.data.detectHardKeyboard(context)
    }
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val keyboardMode = com.clickey.launcher.data.resolveInputKeyboardMode(
        embeddedKeyboardSetting = state.settings.embeddedKeyboard,
        hasHardKeyboard = hasHardKeyboard,
        screenHeightDp = screenHeightDp,
        rowHeightDp = state.settings.keyboardRowHeightDp,
        chinDp = state.settings.keyboardChinDp,
        allowEmbeddedKeyboard = allowEmbeddedKeyboard
    )
    val embeddedEnabled = keyboardMode == com.clickey.launcher.data.InputKeyboardMode.EMBEDDED
    // 内置键盘关闭时输入栏默认使用系统输入法；实体键盘下也允许主动调起系统输入法
    val systemImeMode = !embeddedEnabled || useSystemIme
    val showEmbeddedKeyboard = embeddedEnabled && !useSystemIme && state.replyingNotificationKey == null && state.replyingOcSessionKey == null
    val cliImeActive = !showEmbeddedKeyboard && state.replyingNotificationKey == null && state.replyingOcSessionKey == null &&
        (systemImeMode || (hasHardKeyboard && touchMode))

    val imeVisible = WindowInsets.isImeVisible
    var systemImeWasShown by remember { mutableStateOf(false) }

    var hintFocusTrigger by remember { mutableIntStateOf(0) }
    LaunchedEffect(focusTrigger) {
        if (focusTrigger > 0) {
            if (embeddedEnabled) {
                useSystemIme = true
            } else {
                onTouchModeChange(true)
                runCatching { touchFocus.requestFocus() }
                keyboard?.show()
            }
        }
    }
    LaunchedEffect(hintFocusTrigger) {
        if (hintFocusTrigger > 0) {
            val keepImeVisible = imeVisible
            onTouchModeChange(true)
            kotlinx.coroutines.delay(30)
            runCatching { touchFocus.requestFocus() }
            if (keepImeVisible) keyboard?.show()
        }
    }

    LaunchedEffect(useSystemIme, imeVisible) {
        if (!useSystemIme) {
            systemImeWasShown = false
        } else if (imeVisible) {
            systemImeWasShown = true
        } else if (systemImeWasShown) {
            systemImeWasShown = false
            useSystemIme = false
            onTouchModeChange(false)
        }
    }

    BackHandler(enabled = useSystemIme && embeddedEnabled) {
        useSystemIme = false
        onTouchModeChange(false)
        keyboard?.hide()
    }

    LaunchedEffect(showEmbeddedKeyboard) {
        if (showEmbeddedKeyboard) keyboard?.hide()
    }

    LaunchedEffect(cliImeActive) {
        if (cliImeActive) {
            onTouchModeChange(true)
            runCatching { touchFocus.requestFocus() }
            keyboard?.show()
        }
    }

    val chinDp = state.settings.keyboardChinDp.dp
    val kbRowHeight = state.settings.keyboardRowHeightDp.dp

    Column(modifier = modifier.fillMaxWidth()) {
        val timerTotalSeconds by TimerState.totalSeconds.collectAsStateWithLifecycle()
        val timerFinished by TimerState.finished.collectAsStateWithLifecycle()
        val timerProgress = if (timerIsRunning && timerTotalSeconds > 0L) {
            (1f - timerSeconds.toFloat() / timerTotalSeconds.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val animatedTimerProgress by animateFloatAsState(
            targetValue = timerProgress,
            animationSpec = tween(durationMillis = 950, easing = LinearEasing),
            label = "timerProgress"
        )
        val timerBarActive = timerIsRunning || timerFinished
        val blinkAlpha by rememberInfiniteTransition(label = "timerFinishedBlink").animateFloat(
            initialValue = 1f,
            targetValue = 0.15f,
            animationSpec = infiniteRepeatable(animation = tween(durationMillis = 500, easing = LinearEasing)),
            label = "timerFinishedAlpha"
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (timerBarActive) 2.dp else 0.5.dp)
                .background(
                    if (timerBarActive) MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.outline
                )
        ) {
            if (timerFinished) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .graphicsLayer { alpha = blinkAlpha }
                        .background(MaterialTheme.colorScheme.onBackground)
                )
            } else if (timerIsRunning && animatedTimerProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedTimerProgress)
                        .height(2.dp)
                        .background(MaterialTheme.colorScheme.onBackground)
                )
            }
        }
        Spacer(Modifier.height(4.dp))

        val nowMs = remember(state.clock) { System.currentTimeMillis() }
        val reminderText = state.ocReminderText?.trim().orEmpty()
        val reminderVisible = reminderText.isNotEmpty() && state.ocReminderAt > 0L &&
            nowMs - state.ocReminderAt in 0..(60L * 60 * 1000)
        val statusParts = buildList {
            if (state.executing) add(context.getString(R.string.clibottom_status_running, state.executingCommand.take(20)))
            if (state.smsUnread > 0) add(stringResource(R.string.status_sms_unread, state.smsUnread))
            if (timerIsRunning) {
                val timeText = stringResource(R.string.status_timer, TimerState.format(timerSeconds))
                add(if (timerLabel.isNotBlank()) "$timeText ($timerLabel)" else timeText)
            } else if (timerFinished) {
                val doneText = stringResource(R.string.status_timer_finished)
                add(if (timerLabel.isNotBlank()) "$doneText ($timerLabel)" else doneText)
            }
            if (state.upcomingEvents.isNotEmpty()) {
                add(stringResource(R.string.status_upcoming_events, state.upcomingEvents.size))
            }
            if (!state.settings.localMode && state.ocRunningSessions.isNotEmpty()) {
                add(context.getString(R.string.clibottom_status_oc_active, state.ocRunningSessions.size))
            }
            activeServicesStatus(context, state.extensionInstances.values)?.let { add(it) }
        }
        if (statusParts.isNotEmpty() || reminderVisible) {
            val statusStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.5.sp, lineHeight = 15.sp)
            val statusColor = MaterialTheme.colorScheme.onSurfaceVariant
            // 各状态条目对应的跳转目标；null 表示纯展示不可点击
            val smsUnreadText = stringResource(R.string.status_sms_unread, state.smsUnread)
            val upcomingText = stringResource(R.string.status_upcoming_events, state.upcomingEvents.size)
            val ocActiveText = context.getString(R.string.clibottom_status_oc_active, state.ocRunningSessions.size)
            val statusClickable: List<Pair<String, (() -> Unit)?>> = buildList {
                if (state.executing) add(context.getString(R.string.clibottom_status_running, state.executingCommand.take(20)) to null)
                if (state.smsUnread > 0) add(smsUnreadText to onOpenMessages)
                if (timerIsRunning) {
                    val timeText = stringResource(R.string.status_timer, TimerState.format(timerSeconds))
                    add(if (timerLabel.isNotBlank()) "$timeText ($timerLabel)" to null else timeText to null)
                } else if (timerFinished) {
                    val doneText = stringResource(R.string.status_timer_finished)
                    add(if (timerLabel.isNotBlank()) "$doneText ($timerLabel)" to null else doneText to null)
                }
                if (state.upcomingEvents.isNotEmpty()) add(upcomingText to onOpenCalendar)
                if (!state.settings.localMode && state.ocRunningSessions.isNotEmpty()) add(ocActiveText to onOpenLatestActiveOcSession)
                activeServicesStatus(context, state.extensionInstances.values)?.let { add(it to null) }
            }
            fun AnnotatedString.Builder.appendStatus(parts: List<Pair<String, (() -> Unit)?>>) {
                parts.forEachIndexed { i, (text, onClick) ->
                    if (i > 0) append("  ·  ")
                    if (onClick != null) {
                        withLink(
                            LinkAnnotation.Clickable(
                                tag = "status_$i",
                                styles = TextLinkStyles(style = SpanStyle(color = statusColor)),
                                linkInteractionListener = { onClick() }
                            )
                        ) { append(text) }
                    } else {
                        append(text)
                    }
                }
            }
            val annotated = buildAnnotatedString {
                appendStatus(statusClickable)
                if (reminderVisible) {
                    if (statusClickable.isNotEmpty()) append("  ·  ")
                    withLink(
                        LinkAnnotation.Clickable(
                            tag = "oc_reminder_session",
                            styles = TextLinkStyles(style = SpanStyle(color = statusColor)),
                            linkInteractionListener = { onOpenReminderSession() }
                        )
                    ) {
                        append(reminderText)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = annotated,
                    style = statusStyle,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        // 锁定在底部提示行：始终渲染保留高度，避免布局高度变化导致抽搐
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(11.dp)
                .padding(bottom = 1.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = if (isLockedToBottom) context.getString(R.string.clibottom_locked_to_bottom) else null,
                tint = if (isLockedToBottom) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0f),
                modifier = Modifier
                    .size(9.dp)
                    .onGloballyPositioned { coords ->
                        val bounds = coords.boundsInWindow()
                        com.clickey.launcher.Func1State.setLockCenter(
                            ((bounds.left + bounds.right) / 2).toInt(),
                            ((bounds.top + bounds.bottom) / 2).toInt()
                        )
                    }
            )
        }

        state.pendingExtensionDeletion?.let { req ->
            val reason = req.detail.lineSequence()
                .firstOrNull { it.startsWith("原因:") }
                ?.removePrefix("原因:")?.trim().orEmpty()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1.dp)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = buildString {
                        append(context.getString(R.string.clibottom_delete_extension_confirm, req.alias))
                        if (reason.isNotBlank()) append(" ($reason)")
                    },
                    fontFamily = JetBrainsMono,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = context.getString(R.string.clibottom_approve_delete),
                    fontFamily = JetBrainsMono,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .clickable { onResolveExtensionDeletion(true) }
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
                Text(
                    text = context.getString(R.string.clibottom_deny),
                    fontFamily = JetBrainsMono,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .clickable { onResolveExtensionDeletion(false) }
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }

        val pendingHint = when {
            state.pendingExtensionDeletion != null -> context.getString(R.string.clibottom_waiting_deletion_approval, state.pendingExtensionDeletion.alias)
            state.pendingSharedFile != null -> context.getString(R.string.clibottom_append_prompt_hint, state.pendingSharedFile.name)
            else -> null
        }
        val baseHint = pendingHint ?: hintOverride?.invoke(state.cliText) ?: cliHint(context, state.cliText)
        val cliHint = if (baseHint.isEmpty() && aiTargetLabel.isNotBlank() &&
            state.filteredApps.isEmpty() && com.clickey.launcher.cli.CliParser.isPlainAiCandidate(state.cliText)
        ) {
            context.getString(R.string.clibottom_send_to_ai, aiTargetLabel)
        } else baseHint
        val extEntities by remember {
            (context.applicationContext as com.clickey.launcher.ClicKeyApp).db.extensionDao().observeAll()
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        val extAliases = remember(extEntities) { extEntities.map { it.alias } }
        val hintActions = if (pendingHint == null && hintOverride == null) {
            remember(state.cliText, extAliases, context) { cliHintActions(context, state.cliText, extAliases) }
        } else emptyList()
        val onHintActionClick: (CliHintAction) -> Unit = { action ->
            val phoneNav = action.navigateToPhone
            if (phoneNav != null) {
                onNavigateToAddContact(phoneNav)
                if (!showEmbeddedKeyboard && !hasHardKeyboard) keyboard?.hide()
            } else {
                val fill = action.fillText
                if (action.autoSubmit && fill != null && !state.executing) {
                    onCliChange(fill)
                    onSubmit()
                    if (!showEmbeddedKeyboard && !hasHardKeyboard) keyboard?.hide()
                } else {
                    fill?.let { onCliChange(it) }
                    if (!showEmbeddedKeyboard) hintFocusTrigger++
                }
            }
        }
        @Composable
        fun HintChips(modifier: Modifier = Modifier) {
            FlowRow(
                modifier = modifier,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.Center
            ) {
                hintActions.forEach { action ->
                    Text(
                        text = action.label,
                        fontFamily = JetBrainsMono,
                        fontSize = 9.5.sp,
                        lineHeight = 13.sp,
                        letterSpacing = (-0.5).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clickable { onHintActionClick(action) }
                            .padding(horizontal = 1.dp, vertical = 2.dp)
                    )
                }
            }
        }
        @Composable
        fun PlainHint(modifier: Modifier = Modifier) {
            if (cliHint.isNotEmpty()) {
                Text(
                    text = cliHint,
                    fontFamily = JetBrainsMono,
                    fontSize = 9.5.sp,
                    lineHeight = 13.sp,
                    letterSpacing = (-0.5).sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = modifier
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (state.executing) "…" else ">",
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.width(14.dp)
            )
            if (showEmbeddedKeyboard || (hasHardKeyboard && !touchMode && !systemImeMode)) {
                InputWithHintLayout(
                    cursorXPx = cursorXPx,
                    modifier = Modifier.weight(1f),
                    inputContent = {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = hasHardKeyboard) { onTouchModeChange(true) }
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.cliText,
                                fontFamily = JetBrainsMono,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                letterSpacing = (-0.35).sp,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                softWrap = false,
                                onTextLayout = { result ->
                                    cursorXPx = result.getHorizontalPosition(
                                        state.cliText.length.coerceIn(0, result.layoutInput.text.length),
                                        true
                                    )
                                }
                            )
                            Text(
                                text = "▏",
                                fontFamily = JetBrainsMono,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                letterSpacing = (-0.35).sp,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    },
                    hintContent = {
                        if (hintActions.isNotEmpty()) {
                            HintChips(modifier = Modifier.padding(vertical = 2.dp))
                        } else {
                            PlainHint(modifier = Modifier.padding(vertical = 5.dp))
                        }
                    }
                )
            } else {
                var fieldValue by remember {
                    mutableStateOf(TextFieldValue(state.cliText, TextRange(state.cliText.length)))
                }
                LaunchedEffect(state.cliText) {
                    if (state.cliText != fieldValue.text) {
                        fieldValue = TextFieldValue(state.cliText, TextRange(state.cliText.length))
                    }
                }
                InputWithHintLayout(
                    cursorXPx = cursorXPx,
                    modifier = Modifier.weight(1f),
                    inputContent = {
                        BasicTextField(
                            value = fieldValue,
                            onValueChange = { newValue ->
                                fieldValue = newValue
                                if (newValue.text != state.cliText) onCliChange(newValue.text)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(touchFocus),
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onBackground,
                                fontFamily = JetBrainsMono,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                letterSpacing = (-0.35).sp
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                            onTextLayout = { result ->
                                cursorXPx = result.getHorizontalPosition(
                                    fieldValue.selection.end.coerceIn(0, result.layoutInput.text.length),
                                    true
                                )
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    onSubmit()
                                    if (embeddedEnabled) useSystemIme = false else {
                                        keyboard?.hide()
                                        onTouchModeChange(false)
                                    }
                                },
                                onGo = { onSubmit() },
                                onSearch = { onSubmit() },
                                onSend = { onSubmit() }
                            )
                        )
                    },
                    hintContent = {
                        if (hintActions.isNotEmpty()) {
                            HintChips(modifier = Modifier.padding(vertical = 2.dp))
                        } else {
                            PlainHint()
                        }
                    }
                )
            }
            when {
                state.executing -> {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = context.getString(R.string.clibottom_stop),
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        letterSpacing = (-0.3).sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(onClick = onBack)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                defaultSessionRunning -> {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = context.getString(R.string.clibottom_stop),
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        letterSpacing = (-0.3).sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(onClick = onAbortDefaultSession)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                state.pendingSharedFile != null -> {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = context.getString(R.string.clibottom_cancel),
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        letterSpacing = (-0.3).sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(onClick = onCancelPendingFile)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (embeddedEnabled && useSystemIme) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.clibottom_builtin_keyboard),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable {
                            keyboard?.hide()
                            useSystemIme = false
                        }
                        .padding(vertical = 4.dp, horizontal = 4.dp)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = context.getString(R.string.clibottom_done),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .clickable {
                            onSubmit()
                            useSystemIme = false
                        }
                        .padding(vertical = 4.dp, horizontal = 4.dp)
                )
            }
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
                    onClearInput = { onCliChange("") },
                    onEnter = {
                        onSubmit()
                        shiftState = ShiftState.OFF
                    },
                    onBack = onBack,
                    onHome = onHome,
                    onNotifications = onOpenNotifications,
                    onSwitchToSystemIme = { useSystemIme = true },
                    onQuickPeriod = onQuickPeriod
                )
                if (chinDp > 0.dp) {
                    Spacer(Modifier.height(chinDp))
                }
            }
            !useSystemIme || !embeddedEnabled -> {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
