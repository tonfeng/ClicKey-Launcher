package com.clickey.launcher.cli

import java.util.Locale

data class ParsedCommand(
    val isSlash: Boolean,
    val name: String,
    val args: String
)

object CliParser {
    fun parse(rawInput: String): ParsedCommand? {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return null
        val isSlash = raw.startsWith("/")
        val body = if (isSlash) raw.drop(1).trim() else raw
        if (body.isEmpty()) return ParsedCommand(true, "", "")
        val parts = body.split(Regex("\\s+"), limit = 2)
        return ParsedCommand(
            isSlash = isSlash,
            name = parts[0].lowercase(Locale.getDefault()),
            args = parts.getOrElse(1) { "" }.trim()
        )
    }

    fun isPlainAiCandidate(rawInput: String): Boolean {
        val t = com.clickey.launcher.data.PhoneInput.normalizeSymbols(rawInput).trim()
        if (t.isEmpty() || t.startsWith("/")) return false
        if (t.first() in "@:#!*+-") return false
        if (t.all { it.isDigit() }) return false
        return true
    }

    fun expandSymbol(rawInput: String): String {
        val raw = com.clickey.launcher.data.PhoneInput.normalizeSymbols(rawInput).trim()
        if (raw.isEmpty() || raw.startsWith("/")) return raw
        val cmd = when (raw.first()) {
            '@' -> "msg"
            '#', ':' -> "dail"
            '!' -> "note"
            '*' -> "cal"
            '+' -> "timer"
            '-' -> "todo"
            else -> return raw
        }
        val rest = raw.drop(1).trimStart()
        if (rest.equals(cmd, ignoreCase = true) || rest.startsWith("$cmd ", ignoreCase = true)) {
            return rest
        }
        return if (rest.isEmpty()) cmd else "$cmd $rest"
    }

    private val durationPartRegex = Regex(
        """(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s|小时|分钟|秒)""",
        RegexOption.IGNORE_CASE
    )

    fun parseDurationSeconds(input: String): Long? {
        val parsed = parseLeadingDuration(input) ?: return null
        return if (parsed.second.isEmpty()) parsed.first else null
    }

    fun parseLeadingDuration(input: String): Pair<Long, String>? {
        val s = input.trim()
        if (s.isEmpty()) return null
        val plainMatch = Regex("""^(\d+)(?:\s+|$)(.*)$""").matchEntire(s)
        if (plainMatch != null) {
            val plain = plainMatch.groupValues[1].toLongOrNull()
            val rest = plainMatch.groupValues[2].trimStart()
            val nextWord = rest.substringBefore(' ').lowercase(Locale.ROOT)
            val unitWords = setOf(
                "h", "hr", "hrs", "hour", "hours",
                "m", "min", "mins", "minute", "minutes",
                "s", "sec", "secs", "second", "seconds",
                "小时", "分钟", "秒"
            )
            if (plain != null && plain in 1..1440 && nextWord !in unitWords) {
                return plain * 60L to rest
            }
        }
        var total = 0L
        var index = 0
        var matchedAny = false
        while (index < s.length) {
            while (index < s.length && s[index].isWhitespace()) index++
            if (index >= s.length) break
            val m = durationPartRegex.matchAt(s, index) ?: break
            val value = m.groupValues[1].toLongOrNull() ?: return null
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            val multiplier = when {
                unit.startsWith("h") || unit == "小时" -> 3600L
                unit.startsWith("m") || unit == "分钟" -> 60L
                else -> 1L
            }
            total += value * multiplier
            index = m.range.last + 1
            matchedAny = true
        }
        if (!matchedAny || total <= 0L) return null
        return total to s.substring(index).trimStart()
    }

    fun normalizeGatewayUrl(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (u.isBlank()) return u
        if (u.startsWith("http://")) u = "ws://" + u.removePrefix("http://")
        else if (u.startsWith("https://")) u = "wss://" + u.removePrefix("https://")
        else if (!u.startsWith("ws://") && !u.startsWith("wss://")) u = "ws://$u"
        val schemeEnd = u.indexOf("://") + 3
        val authority = u.substring(schemeEnd).substringBefore("/")
        val hasPort = if (authority.startsWith("[")) authority.substringAfter("]", "").startsWith(":")
                      else authority.contains(":")
        if (!hasPort) {
            val insertAt = schemeEnd + authority.length
            u = u.substring(0, insertAt) + ":18789" + u.substring(insertAt)
        }
        return u
    }
}
