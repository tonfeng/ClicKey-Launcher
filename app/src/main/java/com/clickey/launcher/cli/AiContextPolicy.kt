package com.clickey.launcher.cli

import com.clickey.launcher.R
import com.clickey.launcher.tool.CliToolCall
import com.clickey.launcher.tool.DeviceToolResult
import com.clickey.launcher.tool.rtText
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object AiContextPolicy {
    const val DEFAULT_WINDOW_TOKENS = 64_000L
    const val MIN_WINDOW_TOKENS = 8_000L
    const val MAX_HISTORY_TURNS = 40
    private const val MAX_HISTORY_CHARS = 400_000

    fun inferContextWindowTokens(modelHint: String, overrideTokens: Int = 0): Long {
        if (overrideTokens >= MIN_WINDOW_TOKENS) return overrideTokens.toLong()
        val hint = modelHint.lowercase()
        return when {
            "gemini" in hint -> 1_000_000L
            "minimax" in hint || "mmx" in hint || "abab" in hint -> 200_000L
            "claude" in hint || "anthropic" in hint -> 200_000L
            "gpt-4.1" in hint || "gpt-5" in hint -> 400_000L
            "gpt" in hint || "openai" in hint || "codex" in hint ||
                "o1" in hint || "o3" in hint || "o4" in hint -> 128_000L
            "kimi" in hint || "moonshot" in hint -> 128_000L
            "qwen" in hint || "dashscope" in hint || "glm" in hint || "zhipu" in hint -> 128_000L
            "doubao" in hint || "ark" in hint -> 128_000L
            "deepseek" in hint -> 64_000L
            "llama" in hint || "mistral" in hint || "local" in hint -> 32_000L
            else -> DEFAULT_WINDOW_TOKENS
        }
    }

    fun reserveTokens(windowTokens: Long): Long =
        (windowTokens * 0.20).toLong().coerceIn(4_000L, 32_000L)

    fun historyTokenBudget(windowTokens: Long, overheadTokens: Long): Long =
        (windowTokens - reserveTokens(windowTokens) - overheadTokens).coerceAtLeast(1_000L)

    fun needsCompaction(
        historyTokens: Long,
        historyChars: Int,
        turnCount: Int,
        windowTokens: Long,
        overheadTokens: Long,
        maxTurns: Int = MAX_HISTORY_TURNS,
        maxChars: Int = MAX_HISTORY_CHARS
    ): Boolean {
        if (turnCount <= 1) return false
        return turnCount > maxTurns ||
            historyChars > maxChars ||
            historyTokens + overheadTokens + reserveTokens(windowTokens) > windowTokens
    }

    fun trimToolExchanges(
        exchanges: List<Pair<List<CliToolCall>, List<DeviceToolResult>>>,
        maxTokens: Long
    ): List<Pair<List<CliToolCall>, List<DeviceToolResult>>> {
        if (exchanges.isEmpty()) return exchanges

        fun resultTokens(res: DeviceToolResult): Long =
            AiSessionMemory.estimateTokens(res.text) +
                (res.data?.toString()?.let { AiSessionMemory.estimateTokens(it) } ?: 0L)

        fun exchangeTokens(pair: Pair<List<CliToolCall>, List<DeviceToolResult>>): Long =
            pair.first.sumOf { AiSessionMemory.estimateTokens(it.name) + AiSessionMemory.estimateTokens(it.arguments.toString()) } +
                pair.second.sumOf { resultTokens(it) }

        if (exchanges.sumOf { exchangeTokens(it) } <= maxTokens) return exchanges

        val softened = exchanges.map { (calls, results) ->
            calls to results.map { res ->
                if (resultTokens(res) > 400L) {
                    val size = res.data?.toString()?.length ?: res.text.length
                    res.copy(
                        text = rtText(
                            R.string.rt_ai_ctx_folded_result,
                            "[较早的工具结果已折叠以节省上下文，原长度约 $size 字符]",
                            size
                        ),
                        data = null
                    )
                } else res
            }
        }

        var startIdx = 0
        var total = softened.sumOf { exchangeTokens(it) }
        while (total > maxTokens && startIdx < softened.size - 1) {
            total -= exchangeTokens(softened[startIdx])
            startIdx++
        }
        val kept = softened.drop(startIdx).toMutableList()
        if (startIdx > 0) {
            val omittedNames = exchanges.take(startIdx).flatMap { it.first }.joinToString(", ") { it.name }
            val markerCall = CliToolCall(
                "history",
                buildJsonObject {
                    put(
                        "note",
                        rtText(
                            R.string.rt_ai_ctx_folded_note,
                            "此前已调用 $omittedNames（较早 $startIdx 轮已折叠，已成功的写操作请勿重复执行）",
                            omittedNames, startIdx
                        )
                    )
                }
            )
            kept.add(
                0,
                listOf(markerCall) to listOf(
                    DeviceToolResult.success(
                        rtText(
                            R.string.rt_ai_ctx_folded_rounds,
                            "已折叠较早的 $startIdx 轮工具调用",
                            startIdx
                        )
                    )
                )
            )
        }
        return kept
    }
}
