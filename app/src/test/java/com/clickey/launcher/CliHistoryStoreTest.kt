package com.clickey.launcher

import com.clickey.launcher.cli.CliCommandResult
import com.clickey.launcher.cli.CliHistoryEntry
import com.clickey.launcher.cli.CliHistoryStore
import com.clickey.launcher.cli.nextHistoryPageSize
import com.clickey.launcher.cli.trimHistoryToBudget
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CliHistoryStoreTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `history entries survive json round trip`() {
        val entries = listOf(
            CliHistoryEntry.Text("输入 /help 查看指令"),
            CliHistoryEntry.Command(
                id = 7L,
                command = "/ai 你好",
                lines = listOf("你好，有什么可以帮你？"),
                result = CliCommandResult(durationMs = 1234L),
                rawLines = listOf("<raw>你好</raw>"),
                isAiReply = true,
                thinking = "用户在打招呼",
                contextTokens = 42L,
                collapsible = true
            )
        )
        val decoded = json.decodeFromString<List<CliHistoryEntry>>(json.encodeToString(entries))
        assertEquals(entries, decoded)
        assertEquals(42L, (decoded[1] as CliHistoryEntry.Command).contextTokens)
    }

    @Test
    fun `persisted payload respects entry count and character budget`() {
        val entries = (1..800).map { CliHistoryEntry.Command(it.toLong(), "cmd$it", listOf("line$it")) }
        val encoded = CliHistoryStore.trimToSize(entries, maxEntries = 500, maxChars = 256_000) { json.encodeToString(it) }
        val decoded = json.decodeFromString<List<CliHistoryEntry>>(encoded)
        assertEquals(500, decoded.size)
        assertEquals(301L, (decoded.first() as CliHistoryEntry.Command).id)

        val huge = (1..20).map { CliHistoryEntry.Command(it.toLong(), "cmd$it", listOf("x".repeat(10_000))) }
        val trimmed = CliHistoryStore.trimToSize(huge, maxEntries = 500, maxChars = 35_000) { json.encodeToString(it) }
        val trimmedDecoded = json.decodeFromString<List<CliHistoryEntry>>(trimmed)
        assertTrue(trimmedDecoded.size in 2..3)
        assertEquals(20L, (trimmedDecoded.last() as CliHistoryEntry.Command).id)
    }

    @Test
    fun `in memory trim drops oldest entries when over char budget`() {
        val entries = (1..10).map { CliHistoryEntry.Text("x".repeat(100) + it) }
        val kept = trimHistoryToBudget(entries, maxEntries = 10, maxChars = 350)
        assertEquals(3, kept.size)
        assertEquals("x".repeat(100) + 10, (kept.last() as CliHistoryEntry.Text).text)
    }

    @Test
    fun `screen page size is bounded by both entry count and char budget`() {
        val short = (1..250).map { CliHistoryEntry.Text("line $it") }
        assertEquals(100, nextHistoryPageSize(short, alreadyLoaded = 0))
        assertEquals(100, nextHistoryPageSize(short, alreadyLoaded = 100))
        assertEquals(50, nextHistoryPageSize(short, alreadyLoaded = 200))

        val long = (1..50).map { CliHistoryEntry.Command(it.toLong(), "ai $it", listOf("y".repeat(5000))) }
        val firstPage = nextHistoryPageSize(long, alreadyLoaded = 0)
        assertEquals(4, firstPage)
        assertEquals(4, nextHistoryPageSize(long, alreadyLoaded = firstPage))

        val oversized = listOf(CliHistoryEntry.Text("z".repeat(50_000)))
        assertEquals(1, nextHistoryPageSize(oversized, alreadyLoaded = 0))
    }
}
