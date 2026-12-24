package com.clickey.launcher

import com.clickey.launcher.cli.AiContextPolicy
import com.clickey.launcher.cli.AiSessionMemory
import com.clickey.launcher.cli.CliOutputParser
import com.clickey.launcher.tool.CliToolCall
import com.clickey.launcher.tool.DeviceToolResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiContextPolicyTest {
    @Test
    fun `context window matches model family and honors override`() {
        assertEquals(200_000L, AiContextPolicy.inferContextWindowTokens("MiniMax-M3.1-Flash"))
        assertEquals(200_000L, AiContextPolicy.inferContextWindowTokens("claude-sonnet-4"))
        assertEquals(128_000L, AiContextPolicy.inferContextWindowTokens("kimi-k2"))
        assertEquals(1_000_000L, AiContextPolicy.inferContextWindowTokens("gemini-2.5-pro"))
        assertEquals(64_000L, AiContextPolicy.inferContextWindowTokens("unknown-model"))
        assertEquals(32_000L, AiContextPolicy.inferContextWindowTokens("unknown-model", overrideTokens = 32_000))
        assertEquals(64_000L, AiContextPolicy.inferContextWindowTokens("unknown-model", overrideTokens = 1_000))
    }

    @Test
    fun `compaction triggers before window overflow when counting overhead and reserve`() {
        val window = 32_000L
        val reserve = AiContextPolicy.reserveTokens(window)
        assertEquals(6_400L, reserve)

        val session = AiSessionMemory()
        val bigText = "a".repeat(8_000)
        session.append(bigText, bigText, null)
        assertFalse(session.needsCompaction(windowTokens = window, overheadTokens = 1_000L))

        repeat(6) { session.append(bigText, bigText, null) }
        assertEquals(7, session.turnCount())
        assertTrue(session.historyTokens() + reserve + 1_000L > window)
        assertTrue(session.needsCompaction(windowTokens = window, overheadTokens = 1_000L))

        val cappedSource = session.compactionSource(includeAll = false, maxTokens = 3_000L)
        assertTrue(AiSessionMemory.estimateTokens(cappedSource) <= 3_500L)
    }

    @Test
    fun `formatContext trims oldest turns to fit token budget`() {
        val session = AiSessionMemory()
        session.append("first-question", "first-answer", null)
        session.append("second-question", "second-answer", null)
        session.append("third-question", "third-answer", null)
        val full = session.formatContext()
        val fitted = session.formatContext(maxTokens = 24L)
        assertTrue(AiSessionMemory.estimateTokens(fitted) < AiSessionMemory.estimateTokens(full))
        assertTrue(fitted.contains("third-question"))
        assertFalse(fitted.contains("first-question"))
    }

    @Test
    fun `tool exchanges fold old large results while keeping latest exchange`() {
        val huge = "x".repeat(20_000)
        fun call(name: String) = CliToolCall(name, buildJsonObject { put("path", "$name.txt") })
        val exchanges = listOf(
            listOf(call("files.write")) to listOf(DeviceToolResult.success("ok", buildJsonObject { put("content", huge) })),
            listOf(call("files.read")) to listOf(DeviceToolResult.success("ok", buildJsonObject { put("content", huge) })),
            listOf(call("files.list")) to listOf(DeviceToolResult.success("latest-result"))
        )
        val softened = AiContextPolicy.trimToolExchanges(exchanges, maxTokens = 500L)
        assertEquals(3, softened.size)
        assertEquals(null, softened[0].second.single().data)

        val trimmed = AiContextPolicy.trimToolExchanges(exchanges, maxTokens = 45L)
        assertEquals(2, trimmed.size)
        assertEquals("history", trimmed.first().first.single().name)
        assertEquals("latest-result", trimmed.last().second.single().text)
    }

    @Test
    fun `extractModelName reads model field from cli json`() {
        assertEquals("MiniMax-M3.1-Flash", CliOutputParser.extractModelName("""{"model":"MiniMax-M3.1-Flash","content":[]}"""))
        assertEquals(null, CliOutputParser.extractModelName("plain text"))
    }
}
