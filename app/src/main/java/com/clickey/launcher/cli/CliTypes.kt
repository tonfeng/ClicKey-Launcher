package com.clickey.launcher.cli

import androidx.annotation.StringRes
import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import kotlinx.serialization.Serializable

const val CLI_MAX_HISTORY = 1500
const val CLI_MAX_HISTORY_CHARS = 1_500_000
const val CLI_MAX_PERSISTED = 500
const val CLI_PERSIST_FULL_DETAIL_COUNT = 100
const val CLI_MAX_PERSIST_CHARS = 256_000
const val CLI_HISTORY_PAGE = 100
const val CLI_HISTORY_PAGE_CHARS = 24_000

enum class Screen(
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [titleRes] */
    val title: String
) {
    HOME("Home"),
    NOTES("Note"),
    TODOS("Todo"),
    CALENDAR("Calendar"),
    PHONE("Phone"),
    TIMER("Timer"),
    OPENCLAW("OpenClaw"),
    NOTIFICATIONS("Notifications"),
    SETTINGS("Settings"),
    SETTINGS_CLI("CLI 扩展"),
    SETTINGS_CLI_ADVANCED("扩展高级配置"),
    SETTINGS_SKILLS("技能管理");

    /** 页面名称的字符串资源 */
    @StringRes
    fun titleRes(): Int = when (this) {
        HOME -> R.string.label_screen_home
        NOTES -> R.string.label_screen_notes
        TODOS -> R.string.label_screen_todos
        CALENDAR -> R.string.label_screen_calendar
        PHONE -> R.string.label_screen_phone
        TIMER -> R.string.label_screen_timer
        OPENCLAW -> R.string.label_screen_openclaw
        NOTIFICATIONS -> R.string.label_screen_notifications
        SETTINGS -> R.string.label_screen_settings
        SETTINGS_CLI -> R.string.label_screen_settings_cli
        SETTINGS_CLI_ADVANCED -> R.string.label_screen_settings_cli_advanced
        SETTINGS_SKILLS -> R.string.label_screen_settings_skills
    }
}

@Serializable
data class CliCommandResult(
    val exitCode: Int? = null,
    val timedOut: Boolean = false,
    val cancelled: Boolean = false,
    val failed: Boolean = false,
    val durationMs: Long = 0L
) {
    val isError: Boolean
        get() = failed || timedOut || cancelled || (exitCode != null && exitCode != 0)
}

@Serializable
sealed interface CliHistoryEntry {
    @Serializable
    data class Text(val text: String) : CliHistoryEntry

    @Serializable
    data class Command(
        val id: Long,
        val command: String,
        val lines: List<String>,
        val result: CliCommandResult? = null,
        val rawLines: List<String> = emptyList(),
        val isAiReply: Boolean = false,
        val thinking: String? = null,
        val contextTokens: Long = 0L,
        val collapsible: Boolean = true,
        val processLines: List<String> = emptyList()
    ) : CliHistoryEntry
}

fun CliHistoryEntry.displayChars(): Int = when (this) {
    is CliHistoryEntry.Text -> text.length + 1
    is CliHistoryEntry.Command ->
        command.length + 2 + lines.sumOf { it.length + 1 } +
            rawLines.sumOf { it.length + 1 } + processLines.sumOf { it.length + 1 } +
            (thinking?.length ?: 0)
}

fun trimHistoryToBudget(
    entries: List<CliHistoryEntry>,
    maxEntries: Int = CLI_MAX_HISTORY,
    maxChars: Int = CLI_MAX_HISTORY_CHARS
): List<CliHistoryEntry> {
    if (entries.isEmpty()) return entries
    var start = (entries.size - maxEntries).coerceAtLeast(0)
    var total = 0L
    for (i in entries.size - 1 downTo start) {
        total += entries[i].displayChars()
        if (total > maxChars && i < entries.size - 1) {
            start = i + 1
            break
        }
    }
    return if (start == 0) entries else entries.subList(start, entries.size)
}

fun nextHistoryPageSize(
    entries: List<CliHistoryEntry>,
    alreadyLoaded: Int,
    maxEntries: Int = CLI_HISTORY_PAGE,
    maxChars: Int = CLI_HISTORY_PAGE_CHARS
): Int {
    var index = entries.size - alreadyLoaded - 1
    var count = 0
    var chars = 0L
    while (index >= 0 && count < maxEntries) {
        val entryChars = entries[index].displayChars().toLong()
        if (count > 0 && chars + entryChars > maxChars) break
        chars += entryChars
        count++
        index--
    }
    return count
}

data class CliCommandBadge(
    val icon: String,
    val label: String,
    val isError: Boolean,
    val collapsible: Boolean,
    val defaultExpanded: Boolean
)

fun formatCommandDuration(durationMs: Long): String =
    if (durationMs < 1000L) "${durationMs}ms" else "%.1fs".format(durationMs / 1000.0)

fun cliCommandBadge(
    result: CliCommandResult?,
    outputLineCount: Int,
    isAiReply: Boolean = false,
    contextTokens: Long = 0L,
    allowCollapse: Boolean = true
): CliCommandBadge? {
    val expandedByDefault = !allowCollapse || outputLineCount <= 6
    if (result == null) {
        if (isAiReply) return null
        return if (allowCollapse && outputLineCount > 8) {
            CliCommandBadge("…", rtText(R.string.label_badge_long_output, "长输出"), isError = false, collapsible = true, defaultExpanded = false)
        } else null
    }
    val time = formatCommandDuration(result.durationMs)
    val (icon, label, isError) = when {
        result.cancelled -> Triple("⊘", rtText(R.string.label_badge_cancelled, "已取消 · $time", time), false)
        result.timedOut -> Triple("⏱", rtText(R.string.label_badge_timeout, "执行超时 · $time", time), true)
        result.failed -> Triple(
            "✗",
            if (result.durationMs <= 0L) rtText(R.string.label_badge_error, "错误")
            else rtText(R.string.label_badge_failed, "执行失败 · $time", time),
            true
        )
        result.exitCode != null && result.exitCode != 0 -> Triple(
            "✗",
            rtText(R.string.label_badge_exit_code, "退出码 ${result.exitCode} · $time", result.exitCode ?: 0, time),
            true
        )
        result.exitCode == 0 -> {
            val contextText = if (isAiReply && contextTokens > 0L) AiSessionMemory.formatTokenCount(contextTokens) else ""
            Triple(
                "✓",
                if (contextText.isNotEmpty()) {
                    rtText(R.string.label_badge_duration_context, "$time · 上下文 $contextText", time, contextText)
                } else time,
                false
            )
        }
        else -> Triple("✓", rtText(R.string.label_badge_done, "已完成 · $time", time), false)
    }
    return CliCommandBadge(
        icon = icon,
        label = label,
        isError = isError,
        collapsible = allowCollapse && outputLineCount > 0,
        defaultExpanded = expandedByDefault
    )
}

data class CliOutputSink(
    val onLine: (String) -> Unit,
    val onLiveLine: ((String) -> Unit)? = null,
    val onCommentaryDelta: ((delta: String, replace: Boolean) -> Unit)? = null,
    val onCommentary: ((text: String) -> Unit)? = null
)

sealed interface CliEffect {
    data class Output(
        val lines: List<String>,
        val result: CliCommandResult? = null,
        val rawLines: List<String> = emptyList(),
        val isAiReply: Boolean = false,
        val thinking: String? = null,
        val contextTokens: Long = 0L,
        val processLines: List<String> = emptyList()
    ) : CliEffect
    data class Navigate(val screen: Screen) : CliEffect
    data class LaunchApp(val packageName: String) : CliEffect
    data object Clear : CliEffect
}
