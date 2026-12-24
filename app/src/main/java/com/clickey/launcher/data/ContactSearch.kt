package com.clickey.launcher.data

data class ContactInfo(
    val id: Long,
    val name: String,
    val phoneNumber: String
)

object PhoneInput {
    fun isDialableNumber(query: String): Boolean =
        query.isNotBlank() && query.all { it.isDigit() || it == '+' } && query.any { it.isDigit() }

    /**
     * 解析「<号码> <空格> <名字>」格式的输入：返回 (number, name)。
     * 仅当第一段是可拨号码、第二段（名字）非空时返回非 null。
     */
    fun parseNumberWithName(query: String): Pair<String, String>? {
        val parts = query.trim().split(Regex("\\s+"), limit = 2)
        if (parts.size < 2) return null
        val number = parts[0]
        val name = parts.getOrElse(1) { "" }.trim()
        if (!isDialableNumber(number)) return null
        if (name.isBlank()) return null
        return number to name
    }

    /**
     * 拨号前缀符号（半角/全角冒号与井号），系统输入法可能输出全角字符。
     */
    fun phonePrefix(query: String): Char? {
        val t = query.trimStart()
        val first = t.firstOrNull() ?: return null
        return when (first) {
            ':', '：', '#', '＃' -> first
            else -> null
        }
    }

    /**
     * 拨号前缀符号的归一化结果（统一为半角），非拨号前缀返回 null。
     */
    fun normalizedPhonePrefix(query: String): String? =
        when (phonePrefix(query)) {
            ':', '：' -> ":"
            '#', '＃' -> "#"
            else -> null
        }

    /** 是否处于拨号输入上下文 */
    fun isPhoneQuery(query: String): Boolean = phonePrefix(query) != null

    /**
     * 字母到数字的映射，与 ContactSearch 中数字到字母的飞键映射严格互逆，
     * 保证「字母 → 数字 → 字母」往返一致，联系人拼音联想不会失配。
     */
    private val letterToDigit = mapOf(
        'q' to '0', 'w' to '1', 'e' to '2', 'r' to '3', 's' to '4',
        'd' to '5', 'f' to '6', 'z' to '7', 'x' to '8', 'c' to '9'
    )

    /**
     * 将拨号输入中的字母按飞键映射转换为数字，数字与符号原样保留。
     * 不可映射的字母保持原样，便于继续输入拼音姓名。
     */
    fun lettersToDigits(query: String): String =
        query.map { ch ->
            when {
                ch.isDigit() || ch == '+' -> ch
                else -> letterToDigit[ch.lowercaseChar()] ?: ch
            }
        }.joinToString("")

    /**
     * 判断输入是否由全部可映射的飞键字母组成（可无损转换为数字）。
     */
    fun isMappableLetters(query: String): Boolean =
        query.isNotEmpty() && query.all { it.isLetter() && letterToDigit.containsKey(it.lowercaseChar()) }

    /**
     * 把中英文符号统一为英文半角，便于命令前缀快速输入。
     * 支持全角/中文标点与常见变体。
     */
    fun normalizeSymbols(text: String): String {
        // 中文输入法常连输两个破折号「——」，合并为单个下划线（不影响用户故意输入的连续下划线 _）
        val collapsed = text.replace(Regex("[—–ー]{2,}"), "_")
        return collapsed.map { ch ->
            when (ch) {
                '：' -> ':'
                '＃' -> '#'
                '！' -> '!'
                '～' -> '~'
                '＠' -> '@'
                '＋' -> '+'
                '－' -> '-'
                // 单个破折号也转下划线
                '—', '–', 'ー' -> '_'
                '＿' -> '_'
                '＝' -> '='
                '％' -> '%'
                '＆' -> '&'
                '＊' -> '*'
                '（' -> '('
                '）' -> ')'
                '［' -> '['
                '］' -> ']'
                '｛' -> '{'
                '｝' -> '}'
                // 中文顿号「、」在中文输入法下常被用作斜杠替代，统一为 /
                '／', '、' -> '/'
                '＼' -> '\\'
                '｜' -> '|'
                '＜' -> '<'
                '＞' -> '>'
                '？' -> '?'
                // 保留中文逗号「，」和句号「。」不转义（用户希望原样保留）
                '；' -> ';'
                '＂' -> '"'
                '＇' -> '\''
                '｀' -> '`'
                else -> ch
            }
        }.joinToString("")
    }
}

data class ContactMatchScore(
    val tier: Int,
    val position: Int,
    val exact: Int,
    val remaining: Int
) : Comparable<ContactMatchScore> {
    override fun compareTo(other: ContactMatchScore): Int =
        compareValuesBy(
            this, other,
            ContactMatchScore::tier,
            ContactMatchScore::position,
            ContactMatchScore::exact,
            ContactMatchScore::remaining
        )
}

object ContactSearch {
    private val phoneKeyLetters = mapOf(
        '0' to 'q', '1' to 'w', '2' to 'e', '3' to 'r', '4' to 's',
        '5' to 'd', '6' to 'f', '7' to 'z', '8' to 'x', '9' to 'c',
        '+' to 'o'
    )

    private fun mapToLetters(query: String): String =
        query.map { phoneKeyLetters[it] ?: it }.joinToString("")

    private fun coveredSyllables(syllables: List<String>, query: String): Int {
        var rest = query
        var covered = 0
        for (syllable in syllables) {
            if (rest.isEmpty()) break
            when {
                rest.startsWith(syllable) -> {
                    rest = rest.drop(syllable.length)
                    covered++
                }
                syllable.startsWith(rest) -> {
                    covered++
                    rest = ""
                }
                else -> break
            }
        }
        return covered
    }

    private fun nameScore(name: String, query: String, keys: PinyinSearch.Keys): ContactMatchScore? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val lowerName = name.lowercase()

        if (lowerName == q) return ContactMatchScore(0, 0, 0, 0)
        val asciiLetters = q.all { it in 'a'..'z' }
        if (asciiLetters && keys.syllables.isNotEmpty()) {
            if (keys.full == q || keys.initials == q) {
                return ContactMatchScore(0, 0, 0, 0)
            }
        }
        if (lowerName.startsWith(q)) {
            return ContactMatchScore(1, 0, 0, (name.length - q.length).coerceAtLeast(0))
        }
        if (asciiLetters && keys.syllables.isNotEmpty()) {
            if (keys.full.startsWith(q)) {
                val covered = coveredSyllables(keys.syllables, q)
                return ContactMatchScore(1, 0, 0, (keys.syllables.size - covered).coerceAtLeast(0))
            }
            if (keys.initials.startsWith(q)) {
                return ContactMatchScore(1, 0, 0, (keys.syllables.size - q.length).coerceAtLeast(0))
            }
            val suffixFull = keys.syllables.drop(1).joinToString("")
            if (suffixFull.startsWith(q)) {
                val covered = coveredSyllables(keys.syllables.drop(1), q)
                return ContactMatchScore(2, 1, 0, (keys.syllables.size - 1 - covered).coerceAtLeast(0))
            }
            keys.syllables.forEachIndexed { idx, syllable ->
                if (idx > 0 && syllable.startsWith(q)) {
                    return ContactMatchScore(2, idx, if (syllable == q) 0 else 1, keys.syllables.size - idx - 1)
                }
            }
        }
        val idx = lowerName.indexOf(q)
        if (idx >= 0) {
            return ContactMatchScore(2, idx, 1, (name.length - idx - q.length).coerceAtLeast(0))
        }
        return null
    }

    /**
     * 数字串匹配联系人姓名：按飞键映射转字母后取最优拼音匹配。
     */
    private fun bestNameScore(
        name: String,
        query: String,
        keys: PinyinSearch.Keys
    ): ContactMatchScore? =
        nameScore(name, mapToLetters(query), keys)

    internal fun score(
        contact: ContactInfo,
        rawQuery: String,
        keys: PinyinSearch.Keys = PinyinSearch.keysOf(contact.name)
    ): ContactMatchScore? {
        val q = rawQuery.trim().lowercase()
        if (q.isEmpty()) return null
        val digits = contact.phoneNumber.filter { it.isDigit() }

        if (PhoneInput.isDialableNumber(q)) {
            val digitsQuery = q.filter { it.isDigit() }
            val numberScore = when {
                digits.startsWith(digitsQuery) -> ContactMatchScore(0, 0, 0, 0)
                digits.contains(digitsQuery) -> ContactMatchScore(2, 0, 0, 0)
                else -> null
            }
            val nameScore = bestNameScore(contact.name, q, keys)
            return listOfNotNull(numberScore, nameScore).minOrNull()
        }
        if (q.any { it.isDigit() || it == '+' }) {
            val digitsQuery = q.filter { it.isDigit() }
            val numberScore = if (digitsQuery.length >= 2 && digits.contains(digitsQuery)) {
                ContactMatchScore(3, 0, 0, 0)
            } else null
            val nameScore = bestNameScore(contact.name, q, keys)
            return listOfNotNull(numberScore, nameScore).minOrNull()
        }
        // 纯字母输入：若全部为飞键字母则同时按转换后的数字匹配号码
        if (q.all { it in 'a'..'z' } && PhoneInput.isMappableLetters(q)) {
            val converted = PhoneInput.lettersToDigits(q)
            val digitsQuery = converted.filter { it.isDigit() }
            val numberScore = when {
                digitsQuery.isNotEmpty() && digits.startsWith(digitsQuery) -> ContactMatchScore(0, 0, 0, 0)
                digitsQuery.isNotEmpty() && digits.contains(digitsQuery) -> ContactMatchScore(2, 0, 0, 0)
                else -> null
            }
            val nameScore = nameScore(contact.name, q, keys)
            return listOfNotNull(numberScore, nameScore).minOrNull()
        }
        return nameScore(contact.name, q, keys)
    }

    fun rank(contact: ContactInfo, rawQuery: String): Int? = score(contact, rawQuery)?.tier

    /** 仅按姓名打分（addContact 模式下输入姓名时用，不按号码匹配） */
    fun nameScoreFor(contact: ContactInfo, rawQuery: String): Int? {
        val keys = PinyinSearch.keysOf(contact.name)
        return nameScore(contact.name, rawQuery.trim().lowercase(), keys)?.tier
    }

    fun search(contacts: List<ContactInfo>, query: String, limit: Int = 6): List<ContactInfo> =
        search(contacts, query, limit) { PinyinSearch.keysOf(it.name) }

    internal fun search(
        contacts: List<ContactInfo>,
        query: String,
        limit: Int = 6,
        keysProvider: (ContactInfo) -> PinyinSearch.Keys
    ): List<ContactInfo> =
        contacts.mapNotNull { c -> score(c, query, keysProvider(c))?.let { s -> c to s } }
            .sortedWith(
                compareBy<Pair<ContactInfo, ContactMatchScore>> { it.second }
                    .thenBy { it.first.name.lowercase() }
                    .thenBy { it.first.phoneNumber }
            )
            .take(limit)
            .map { it.first }
}
