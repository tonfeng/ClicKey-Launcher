package com.clickey.launcher.cli

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class QuickEvent(
    val title: String,
    val start: Long,
    val durationMinutes: Int = 60
)

object QuickEventParser {
    private const val DAY_WORD = """(?:今天|明天|后天|today|tomorrow)"""
    private const val CN_PERIOD = """(?:凌晨|早上|早晨|上午|中午|下午|傍晚|晚上|夜里)"""
    private const val CN_NUM = """(?:\d{1,2}|[零〇一二两三四五六七八九十]{1,3})"""
    private const val CN_TIME = """$CN_PERIOD?\s*$CN_NUM\s*[点时](?:半|一刻|$CN_NUM\s*分?)?"""
    private const val EN_TIME = """\d{1,2}(?::\d{2})?\s*(?:am|pm)\b"""
    private const val H24_TIME = """\d{1,2}:\d{2}"""
    private const val DATE_TIME = """(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}-\d{1,2})\s+\d{1,2}:\d{2}"""

    private val timePattern = Regex(
        """($DATE_TIME|$DAY_WORD\s*(?:$CN_TIME|$EN_TIME|$H24_TIME)|$CN_TIME|$EN_TIME|$H24_TIME)""",
        RegexOption.IGNORE_CASE
    )
    private val standaloneDayPattern = Regex(
        """(^|\s)(今天|明天|后天|today|tomorrow)(?=\s|$)""",
        RegexOption.IGNORE_CASE
    )
    private val anyDayPattern = Regex(DAY_WORD, RegexOption.IGNORE_CASE)
    private val dayTokenPattern = Regex("""^(今天|明天|后天|today|tomorrow)\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val cnTimePattern = Regex(
        """^($CN_PERIOD)?\s*($CN_NUM)\s*[点时](半|一刻|$CN_NUM\s*分?)?$"""
    )
    private val enTimePattern = Regex("""^(\d{1,2})(?::(\d{2}))?\s*(am|pm)$""", RegexOption.IGNORE_CASE)

    fun parse(input: String, now: Long = System.currentTimeMillis()): QuickEvent? {
        val raw = input.trim()
        if (raw.isEmpty()) return null

        if (raw.startsWith("+")) {
            val parts = raw.drop(1).trimStart().split(Regex("\\s+"), limit = 2)
            val seconds = CliParser.parseDurationSeconds(parts[0]) ?: return null
            val title = parts.getOrElse(1) { "" }.trim()
            if (title.isEmpty()) return null
            return QuickEvent(title = title, start = now + seconds * 1000L)
        }

        val match = timePattern.find(raw)
        if (match == null) {
            val dayOnly = anyDayPattern.find(raw) ?: return null
            val title = raw.removeRange(dayOnly.range).trim('@', ',', '，', '-', '—', ' ')
            if (title.isEmpty()) return null
            val dayOffset = dayOffsetOf(dayOnly.value) ?: return null
            return QuickEvent(title = title, start = atTime(now, dayOffset, 9, 0, rollPast = false))
        }

        val timeToken = match.value.trim()
        var title = raw.removeRange(match.range).trim()
        var dayOffsetOverride: Int? = null
        val standaloneDay = standaloneDayPattern.find(title)
        if (standaloneDay != null) {
            dayOffsetOverride = dayOffsetOf(standaloneDay.groupValues[2])
            title = title.removeRange(standaloneDay.range).trim()
        }
        title = title.trim('@', ',', '，', '-', '—', ' ')
        if (title.isEmpty()) return null
        val start = parseTimeToken(timeToken, now, dayOffsetOverride) ?: return null
        return QuickEvent(title = title, start = start)
    }

    private fun dayOffsetOf(word: String): Int? = when (word.lowercase(Locale.ROOT)) {
        "今天", "today" -> 0
        "明天", "tomorrow" -> 1
        "后天" -> 2
        else -> null
    }

    private fun atTime(now: Long, dayOffset: Int?, hour: Int, minute: Int, rollPast: Boolean): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            if (dayOffset != null) add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (dayOffset == null && rollPast && timeInMillis < now - 60_000) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis

    private fun parseChineseNumber(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        val digits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2,
            '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        if (s == "十") return 10
        if ('十' in s) {
            val parts = s.split('十')
            if (parts.size != 2) return null
            val tens = parts[0]
            val ones = parts[1]
            if (tens.length > 1 || ones.length > 1) return null
            val t = if (tens.isEmpty()) 1 else digits[tens[0]] ?: return null
            val o = if (ones.isEmpty()) 0 else digits[ones[0]] ?: return null
            return t * 10 + o
        }
        return if (s.length == 1) digits[s[0]] else null
    }

    private fun parseChineseTime(token: String): Pair<Int, Int>? {
        val m = cnTimePattern.matchEntire(token) ?: return null
        val period = m.groupValues[1]
        val rawHour = parseChineseNumber(m.groupValues[2]) ?: return null
        if (rawHour !in 0..23) return null
        val minute = when (val minStr = m.groupValues[3].trim()) {
            "" -> 0
            "半" -> 30
            "一刻" -> 15
            else -> parseChineseNumber(minStr.removeSuffix("分").trim()) ?: return null
        }
        if (minute !in 0..59) return null
        val hour = when (period) {
            "下午", "傍晚", "中午" -> if (rawHour < 12) rawHour + 12 else rawHour
            "晚上", "夜里" -> if (rawHour == 12) 24 else if (rawHour < 12) rawHour + 12 else rawHour
            "凌晨" -> if (rawHour == 12) 0 else rawHour
            else -> rawHour
        }
        return hour to minute
    }

    private fun parseEnglishTime(token: String): Pair<Int, Int>? {
        val m = enTimePattern.matchEntire(token.replace(Regex("\\s+"), " ").trim()) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].ifEmpty { "0" }.toIntOrNull() ?: return null
        if (h !in 1..12 || min !in 0..59) return null
        val isPm = m.groupValues[3].equals("pm", ignoreCase = true)
        val hour = when {
            h == 12 && isPm -> 12
            h == 12 -> 0
            isPm -> h + 12
            else -> h
        }
        return hour to min
    }

    private fun parseTimeToken(token: String, now: Long, dayOffsetOverride: Int? = null): Long? {
        val dayMatch = dayTokenPattern.matchEntire(token)
        val dayOffset = dayMatch?.let { dayOffsetOf(it.groupValues[1]) } ?: dayOffsetOverride
        val timePart = (dayMatch?.groupValues?.get(2) ?: token).trim()

        if (Regex("""^\d{1,2}:\d{2}$""").matches(timePart)) {
            val (hour, minute) = parseHourMinute(timePart) ?: return null
            return atTime(now, dayOffset, hour, minute, rollPast = true)
        }
        parseEnglishTime(timePart)?.let { (hour, minute) ->
            return atTime(now, dayOffset, hour, minute, rollPast = true)
        }
        parseChineseTime(timePart)?.let { (hour, minute) ->
            return atTime(now, dayOffset, hour, minute, rollPast = true)
        }

        if (dayOffset != null) return null
        for (f in listOf("yyyy-MM-dd HH:mm", "MM-dd HH:mm")) {
            val parsed = runCatching {
                val sdf = SimpleDateFormat(f, Locale.getDefault())
                sdf.isLenient = false
                sdf.parse(timePart)
            }.getOrNull() ?: continue
            return Calendar.getInstance().apply {
                time = parsed
                if (f == "MM-dd HH:mm") {
                    val nowCal = Calendar.getInstance().apply { timeInMillis = now }
                    set(Calendar.YEAR, nowCal.get(Calendar.YEAR))
                    if (timeInMillis < now - 86_400_000L) add(Calendar.YEAR, 1)
                }
            }.timeInMillis
        }
        return null
    }

    private fun parseHourMinute(hm: String): Pair<Int, Int>? {
        val parts = hm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h to m else null
    }

    fun formatDayHeader(ts: Long, now: Long = System.currentTimeMillis()): String {
        val nowCal = Calendar.getInstance().apply { timeInMillis = now }
        val cal = Calendar.getInstance().apply { timeInMillis = ts }
        val dayDiff = (cal.get(Calendar.DAY_OF_YEAR) - nowCal.get(Calendar.DAY_OF_YEAR)) +
            (cal.get(Calendar.YEAR) - nowCal.get(Calendar.YEAR)) * 365
        val dateStr = SimpleDateFormat("M月d日 EEE", Locale.getDefault()).format(Date(ts))
        return when (dayDiff) {
            0 -> "今天 · $dateStr"
            1 -> "明天 · $dateStr"
            else -> dateStr
        }
    }

    fun formatClock(ts: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
}
