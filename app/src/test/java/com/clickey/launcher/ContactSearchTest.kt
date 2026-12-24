package com.clickey.launcher

import com.clickey.launcher.data.ContactInfo
import com.clickey.launcher.data.ContactSearch
import com.clickey.launcher.data.PhoneInput
import com.clickey.launcher.data.PinyinSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSearchTest {
    private val contacts = listOf(
        ContactInfo(1L, "Zhang San", "13800138000"),
        ContactInfo(2L, "Zhao Si", "13912345678"),
        ContactInfo(3L, "Li Si", "13711112222"),
        ContactInfo(4L, "Wang Wu", "+8613612345678"),
        ContactInfo(5L, "Song Da", "13511112222"),
        ContactInfo(6L, "Wu Song", "13099998888")
    )

    @Test
    fun `dialable number allows digits and plus sign`() {
        assertTrue(PhoneInput.isDialableNumber("10086"))
        assertTrue(PhoneInput.isDialableNumber("+8613800138000"))
        assertFalse(PhoneInput.isDialableNumber("+"))
        assertFalse(PhoneInput.isDialableNumber(""))
        assertFalse(PhoneInput.isDialableNumber("zs"))
        assertFalse(PhoneInput.isDialableNumber("10086a"))
    }

    @Test
    fun `letters convert to dial digits using fly key mapping`() {
        // 逐字符转换，不可映射字母保留原样，便于继续输入拼音
        assertEquals("74", PhoneInput.lettersToDigits("zs"))
        assertEquals("74", PhoneInput.lettersToDigits("74"))
        // 已是数字的输入保持不变，z 仍可映射为 7
        assertEquals("747", PhoneInput.lettersToDigits("74z"))
        // 不可映射字母（a/g/n/m 等不在飞键映射中）保留原样
        assertEquals("74a", PhoneInput.lettersToDigits("74a"))
        // 与飞键映射严格互逆：q->0 w->1 e->2 r->3 s->4 d->5 f->6 z->7 x->8 c->9
        assertEquals("049", PhoneInput.lettersToDigits("qsc"))
        assertEquals("128", PhoneInput.lettersToDigits("wex"))
        assertEquals("+86", PhoneInput.lettersToDigits("+86"))
        assertTrue(PhoneInput.isMappableLetters("qsc"))
        assertTrue(PhoneInput.isMappableLetters("QSC"))
        assertFalse(PhoneInput.isMappableLetters("wang"))
        assertFalse(PhoneInput.isMappableLetters(""))
    }

    @Test
    fun `full width symbols normalize to half width`() {
        assertEquals("/help", PhoneInput.normalizeSymbols("／help"))
        // 中文顿号在中文输入法下常被用作斜杠替代
        assertEquals("/help", PhoneInput.normalizeSymbols("、help"))
        assertEquals("!note", PhoneInput.normalizeSymbols("！note"))
        assertEquals("-todo", PhoneInput.normalizeSymbols("—todo"))
        assertEquals(":10086", PhoneInput.normalizeSymbols("：10086"))
        assertEquals("#log", PhoneInput.normalizeSymbols("＃log"))
        assertEquals("*cal", PhoneInput.normalizeSymbols("＊cal"))
        assertEquals("+10m", PhoneInput.normalizeSymbols("＋10m"))
        assertEquals("@msg", PhoneInput.normalizeSymbols("＠msg"))
        // 普通文本不受影响
        assertEquals("hello world", PhoneInput.normalizeSymbols("hello world"))
    }

    @Test
    fun `phone prefix accepts full width colon and hash`() {
        assertEquals('：', PhoneInput.phonePrefix("：10086"))
        assertEquals('#', PhoneInput.phonePrefix("#10086"))
        assertTrue(PhoneInput.isPhoneQuery("：10086"))
        assertFalse(PhoneInput.isPhoneQuery("hello"))
    }

    @Test
    fun `letters typed on physical keyboard match contact by converted digits`() {
        // "zs" -> 74，与数字输入 "74" 等价，均命中张三/赵四首字母
        assertEquals(
            ContactSearch.search(contacts, "74").map { it.name },
            ContactSearch.search(contacts, "zs").map { it.name }
        )
        // "ww" -> 11 命中 Wang Wu
        assertEquals("Wang Wu", ContactSearch.search(contacts, "ww").first().name)
        // 不可映射的字母仍按拼音匹配，不被数字路径干扰
        assertEquals("Wang Wu", ContactSearch.search(contacts, "wang").first().name)
    }

    @Test
    fun `matches by pinyin syllables initials and name`() {
        assertEquals("Zhang San", ContactSearch.search(contacts, "zhang").first().name)
        assertEquals("Zhao Si", ContactSearch.search(contacts, "zhao").first().name)
        assertEquals("Li Si", ContactSearch.search(contacts, "li").first().name)
        assertEquals("Wang Wu", ContactSearch.search(contacts, "wang").first().name)
        assertNull(ContactSearch.rank(contacts[0], "97"))
    }

    @Test
    fun `digit fly keys also match their letters against contact pinyin`() {
        // 7 -> Z, 4 -> S => "zs" matches Zhang San / Zhao Si initials
        assertEquals(listOf("Zhang San", "Zhao Si"), ContactSearch.search(contacts, "74").map { it.name })
        // 1 -> W => "ww" matches Wang Wu initials
        assertEquals("Wang Wu", ContactSearch.search(contacts, "11").first().name)
        // 4 -> S, 5 -> D => "sd" matches Song Da initials
        assertEquals("Song Da", ContactSearch.search(contacts, "45").first().name)
        // Mixed letter outside digit range + digit key: "w4" => "ws" matches Wu Song
        assertEquals("Wu Song", ContactSearch.search(contacts, "w4").first().name)
        assertNull(ContactSearch.rank(contacts[4], "54"))
        assertNull(ContactSearch.rank(contacts[4], "99"))
    }

    @Test
    fun `matches by phone number prefix and digits`() {
        assertEquals("Zhao Si", ContactSearch.search(contacts, "139").first().name)
        assertEquals("Wang Wu", ContactSearch.search(contacts, "136").first().name)
        assertNotNull(ContactSearch.rank(contacts[3], "12345678"))
        assertNull(ContactSearch.rank(contacts[0], "999"))
    }

    @Test
    fun `same pinyin prefix prefers shorter exact name over longer name`() {
        val hanContacts = listOf(
            ContactInfo(11L, "张三丰", "13100000001"),
            ContactInfo(12L, "张思远", "13100000002"),
            ContactInfo(13L, "张三", "13100000003"),
            ContactInfo(14L, "赵四", "13100000004"),
            ContactInfo(15L, "张", "13100000005")
        )
        val dict = mapOf(
            "张三丰" to listOf("zhang", "san", "feng"),
            "张思远" to listOf("zhang", "si", "yuan"),
            "张三" to listOf("zhang", "san"),
            "赵四" to listOf("zhao", "si"),
            "张" to listOf("zhang")
        )
        val keysOf: (ContactInfo) -> PinyinSearch.Keys = { c ->
            val syllables = dict.getValue(c.name)
            PinyinSearch.Keys(syllables.joinToString(""), syllables.map { it.first() }.joinToString(""), syllables)
        }

        // 全拼前两个字相同：张三 优先于 张三丰 / 张思远
        assertEquals("张三", ContactSearch.search(hanContacts, "zhangsan", 6, keysOf).first().name)
        // 首字母相同：张三、赵四（完整首字母匹配）优先于 张三丰、张思远
        assertEquals(listOf("张三", "赵四"), ContactSearch.search(hanContacts, "zs", 2, keysOf).map { it.name })
        // 数字飞键 7->Z, 4->S 同样适用
        assertEquals("张三", ContactSearch.search(hanContacts, "74", 1, keysOf).first().name)
        // 姓完全匹配优先，随后按未匹配字数递增
        assertEquals(
            listOf("张", "张三", "张三丰", "张思远"),
            ContactSearch.search(hanContacts, "zhang", 6, keysOf).map { it.name }
        )
        // 中文前缀：张三 优先于 张三丰
        assertEquals("张三", ContactSearch.search(hanContacts, "张三", 6, keysOf).first().name)
    }
}
