package com.clickey.launcher.cli

import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText

data class CliTokenUsage(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val totalTokens: Long = 0L
) {
    val effectiveTotal: Long
        get() = if (totalTokens > 0L) totalTokens else inputTokens + outputTokens
}

data class AiTurn(
    val user: String,
    val assistant: String,
    val usage: CliTokenUsage? = null
)

class AiSessionMemory(
    private val maxTurns: Int = AiContextPolicy.MAX_HISTORY_TURNS,
    private val maxChars: Int = 400_000,
    private val keepRecentTurns: Int = 2
) {
    private val turns = ArrayDeque<AiTurn>()
    private var summary: String = ""

    @Synchronized
    fun append(user: String, assistant: String, usage: CliTokenUsage?) {
        if (user.isBlank() || assistant.isBlank()) return
        turns.addLast(AiTurn(user, assistant, usage))
        val hardCapChars = maxChars * 2
        while (turns.size > maxTurns * 4 ||
            (turns.sumOf { it.user.length + it.assistant.length } > hardCapChars && turns.size > 1)
        ) {
            turns.removeFirst()
        }
    }

    @Synchronized
    fun historyTokens(): Long =
        estimateTokens(summary) + turns.sumOf { estimateTokens(it.user) + estimateTokens(it.assistant) }

    @Synchronized
    fun needsCompaction(
        windowTokens: Long = AiContextPolicy.DEFAULT_WINDOW_TOKENS,
        overheadTokens: Long = 0L
    ): Boolean =
        AiContextPolicy.needsCompaction(
            historyTokens = historyTokens(),
            historyChars = turns.sumOf { it.user.length + it.assistant.length },
            turnCount = turns.size,
            windowTokens = windowTokens,
            overheadTokens = overheadTokens,
            maxTurns = maxTurns,
            maxChars = maxChars
        )

    @Synchronized
    fun compactionSource(includeAll: Boolean = false, maxTokens: Long = 40_000L): String {
        val toCompress = (if (includeAll) turns.toList() else turns.dropLast(keepRecentTurns)).toMutableList()
        var omitted = 0
        fun render(): String = buildString {
            if (summary.isNotBlank()) {
                append(rtText(R.string.rt_ai_session_existing_summary, "已有摘要:\n")).append(summary).append("\n\n")
            }
            if (toCompress.isNotEmpty()) {
                append(rtText(R.string.rt_ai_session_to_compact, "待压缩对话:\n"))
                if (omitted > 0) {
                    append(rtText(R.string.rt_ai_session_omitted_turns, "（更早的 $omitted 轮对话已省略）\n", omitted))
                }
                append(toCompress.joinToString("\n\n") { "User: ${it.user}\nAssistant: ${it.assistant}" })
            }
        }
        var text = render()
        while (toCompress.size > 1 && estimateTokens(text) > maxTokens) {
            toCompress.removeAt(0)
            omitted++
            text = render()
        }
        if (toCompress.size == 1 && estimateTokens(text) > maxTokens) {
            val last = toCompress.first()
            val combined = "${last.user}\n${last.assistant}"
            val maxChars = (maxTokens * 3).coerceAtLeast(600L).toInt()
            if (combined.length > maxChars) {
                val tail = combined.takeLast(maxChars)
                toCompress[0] = AiTurn(
                    rtText(R.string.rt_ai_session_turn_truncated, "（单轮内容过长，已截断前文）…$tail", tail),
                    "",
                    null
                )
                text = render()
            }
        }
        return text
    }

    @Synchronized
    fun applySummary(newSummary: String, includeAll: Boolean = false) {
        summary = newSummary.trim()
        val keep = if (includeAll) emptyList() else turns.takeLast(keepRecentTurns)
        turns.clear()
        turns.addAll(keep)
    }

    @Synchronized
    fun turnCount(): Int = turns.size

    @Synchronized
    fun hasSummary(): Boolean = summary.isNotBlank()

    @Synchronized
    fun clear() {
        turns.clear()
        summary = ""
    }

    @Synchronized
    fun formatContext(maxTokens: Long = Long.MAX_VALUE): String {
        val parts = mutableListOf<String>()
        if (summary.isNotBlank()) {
            parts.add(rtText(R.string.rt_ai_session_prior_summary, "[此前对话摘要]\n$summary", summary))
        }
        if (turns.isNotEmpty()) {
            parts.add(turns.joinToString("\n\n") { "User: ${it.user}\nAssistant: ${it.assistant}" })
        }
        var text = parts.joinToString("\n\n")
        if (estimateTokens(text) <= maxTokens || turns.size <= 1) return text

        val kept = turns.toMutableList()
        var omitted = 0
        while (kept.size > 1) {
            kept.removeAt(0)
            omitted++
            val candidate = buildList {
                if (summary.isNotBlank()) {
                    add(rtText(R.string.rt_ai_session_prior_summary, "[此前对话摘要]\n$summary", summary))
                }
                add(
                    rtText(R.string.rt_ai_session_omitted_turns, "（更早的 $omitted 轮对话已省略）\n", omitted) +
                        kept.joinToString("\n\n") { "User: ${it.user}\nAssistant: ${it.assistant}" }
                )
            }.joinToString("\n\n")
            text = candidate
            if (estimateTokens(candidate) <= maxTokens) break
        }
        return text
    }

    @Synchronized
    fun buildPrompt(current: String): String {
        val ctx = formatContext()
        return if (ctx.isBlank()) current else "$ctx\n\nUser: $current"
    }

    @Synchronized
    fun contextTokens(): Long {
        val reported = turns.lastOrNull()?.usage?.inputTokens ?: 0L
        if (reported > 0L) return reported
        return estimateTokens(summary) + turns.sumOf { estimateTokens(it.user) + estimateTokens(it.assistant) }
    }

    companion object {
        fun estimateTokens(text: String): Long {
            var cjk = 0L
            var other = 0L
            for (c in text) {
                if (c.code in 0x2E80..0x9FFF || c.code in 0x3000..0x303F || c.code in 0xFF00..0xFFEF) cjk++
                else other++
            }
            return cjk + (other + 3L) / 4L
        }

        fun formatTokenCount(tokens: Long): String = when {
            tokens < 1000L -> tokens.toString()
            tokens < 10_000L -> "%.1fk".format(tokens / 1000.0)
            else -> "%.0fk".format(tokens / 1000.0)
        }
    }
}
