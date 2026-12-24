package com.clickey.launcher.cli

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class CliHistoryStore(context: Context) {
    private val file = File(context.filesDir, "cli_history.json")
    private val tmpFile = File(context.filesDir, "cli_history.json.tmp")
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<CliHistoryEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<CliHistoryEntry>>(file.readText())
        }.getOrDefault(emptyList())
    }

    fun save(entries: List<CliHistoryEntry>) {
        if (entries.isEmpty()) {
            clear()
            return
        }
        val detailStart = (entries.size - CLI_PERSIST_FULL_DETAIL_COUNT).coerceAtLeast(0)
        val prepared = entries.mapIndexed { index, entry ->
            if (index < detailStart && entry is CliHistoryEntry.Command) {
                entry.copy(rawLines = emptyList(), thinking = null, processLines = emptyList())
            } else entry
        }
        val payload = trimToSize(prepared, CLI_MAX_PERSISTED, CLI_MAX_PERSIST_CHARS) { batch ->
            json.encodeToString(batch)
        }
        if (payload.isEmpty()) return
        runCatching {
            tmpFile.writeText(payload)
            if (!tmpFile.renameTo(file)) {
                file.writeText(payload)
                tmpFile.delete()
            }
        }
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
        runCatching { if (tmpFile.exists()) tmpFile.delete() }
    }

    companion object {
        fun trimToSize(
            entries: List<CliHistoryEntry>,
            maxEntries: Int,
            maxChars: Int,
            encode: (List<CliHistoryEntry>) -> String
        ): String {
            var candidate = entries.takeLast(maxEntries)
            if (candidate.isEmpty()) return ""
            var encoded = encode(candidate)
            while (encoded.length > maxChars && candidate.size > 1) {
                val drop = (candidate.size / 2).coerceAtLeast(1)
                candidate = candidate.drop(drop)
                encoded = encode(candidate)
            }
            return if (encoded.length <= maxChars) encoded else ""
        }
    }
}
