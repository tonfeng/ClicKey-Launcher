package com.clickey.launcher

import com.clickey.launcher.cli.QuickEventParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class QuickEventParserTest {
    private val baseNow: Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 16, 10, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun `parses title followed by HHmm`() {
        val ev = QuickEventParser.parse("周会 14:00", baseNow)
        assertNotNull(ev)
        assertEquals("周会", ev!!.title)
        val cal = Calendar.getInstance().apply { timeInMillis = ev.start }
        assertEquals(16, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(14, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, cal.get(Calendar.MINUTE))
    }

    @Test
    fun `parses day keyword before or after title`() {
        val ev1 = QuickEventParser.parse("明天 09:30 牙医", baseNow)
        assertEquals("牙医", ev1!!.title)
        val cal1 = Calendar.getInstance().apply { timeInMillis = ev1.start }
        assertEquals(17, cal1.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, cal1.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal1.get(Calendar.MINUTE))

        val ev2 = QuickEventParser.parse("后天 站会 08:15", baseNow)
        assertEquals("站会", ev2!!.title)
        val cal2 = Calendar.getInstance().apply { timeInMillis = ev2.start }
        assertEquals(18, cal2.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, cal2.get(Calendar.HOUR_OF_DAY))
        assertEquals(15, cal2.get(Calendar.MINUTE))
    }

    @Test
    fun `parses MM-dd HHmm and relative duration`() {
        val ev1 = QuickEventParser.parse("体检 12-20 08:00", baseNow)
        assertEquals("体检", ev1!!.title)
        val cal1 = Calendar.getInstance().apply { timeInMillis = ev1.start }
        assertEquals(20, cal1.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, cal1.get(Calendar.HOUR_OF_DAY))

        val ev2 = QuickEventParser.parse("+1h 站会", baseNow)
        assertEquals("站会", ev2!!.title)
        assertEquals(baseNow + 3600_000L, ev2.start)

        val ev3 = QuickEventParser.parse("+30m 喝水", baseNow)
        assertEquals(baseNow + 1800_000L, ev3!!.start)
    }

    @Test
    fun `past time today rolls to tomorrow and invalid input rejected`() {
        val past = QuickEventParser.parse("晨会 08:00", baseNow)!!
        val cal = Calendar.getInstance().apply { timeInMillis = past.start }
        assertEquals(17, cal.get(Calendar.DAY_OF_MONTH))

        assertNull(QuickEventParser.parse("只有标题没有时间", baseNow))
        assertNull(QuickEventParser.parse("14:00", baseNow))
        assertNull(QuickEventParser.parse("", baseNow))
        assertTrue(QuickEventParser.formatDayHeader(baseNow, baseNow).startsWith("今天"))
    }

    @Test
    fun `bare day keyword defaults to 9am on that day`() {
        val ev1 = QuickEventParser.parse("明天 牙医", baseNow)!!
        assertEquals("牙医", ev1.title)
        val c1 = Calendar.getInstance().apply { timeInMillis = ev1.start }
        assertEquals(17, c1.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, c1.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, c1.get(Calendar.MINUTE))

        val ev2 = QuickEventParser.parse("交报告 后天", baseNow)!!
        assertEquals("交报告", ev2.title)
        val c2 = Calendar.getInstance().apply { timeInMillis = ev2.start }
        assertEquals(18, c2.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, c2.get(Calendar.HOUR_OF_DAY))

        val ev3 = QuickEventParser.parse("today 写周报", baseNow)!!
        assertEquals("写周报", ev3.title)
        val c3 = Calendar.getInstance().apply { timeInMillis = ev3.start }
        assertEquals(16, c3.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, c3.get(Calendar.HOUR_OF_DAY))

        assertNull(QuickEventParser.parse("明天", baseNow))
    }

    @Test
    fun `parses Chinese period times with Chinese and Arabic numerals`() {
        val ev1 = QuickEventParser.parse("明天下午三点 开会", baseNow)!!
        assertEquals("开会", ev1.title)
        val c1 = Calendar.getInstance().apply { timeInMillis = ev1.start }
        assertEquals(17, c1.get(Calendar.DAY_OF_MONTH))
        assertEquals(15, c1.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, c1.get(Calendar.MINUTE))

        val ev2 = QuickEventParser.parse("开会 晚上八点半", baseNow)!!
        assertEquals("开会", ev2.title)
        val c2 = Calendar.getInstance().apply { timeInMillis = ev2.start }
        assertEquals(16, c2.get(Calendar.DAY_OF_MONTH))
        assertEquals(20, c2.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, c2.get(Calendar.MINUTE))

        val ev3 = QuickEventParser.parse("上午九点十五分 站会", baseNow)!!
        val c3 = Calendar.getInstance().apply { timeInMillis = ev3.start }
        assertEquals(9, c3.get(Calendar.HOUR_OF_DAY))
        assertEquals(15, c3.get(Calendar.MINUTE))

        val ev4 = QuickEventParser.parse("下午3点45 评审", baseNow)!!
        assertEquals("评审", ev4.title)
        val c4 = Calendar.getInstance().apply { timeInMillis = ev4.start }
        assertEquals(15, c4.get(Calendar.HOUR_OF_DAY))
        assertEquals(45, c4.get(Calendar.MINUTE))

        val ev5 = QuickEventParser.parse("15点30分 同步", baseNow)!!
        val c5 = Calendar.getInstance().apply { timeInMillis = ev5.start }
        assertEquals(15, c5.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, c5.get(Calendar.MINUTE))

        val ev6 = QuickEventParser.parse("凌晨一点 值班", baseNow)!!
        val c6 = Calendar.getInstance().apply { timeInMillis = ev6.start }
        assertEquals(17, c6.get(Calendar.DAY_OF_MONTH))
        assertEquals(1, c6.get(Calendar.HOUR_OF_DAY))

        val ev7 = QuickEventParser.parse("中午十二点 午饭", baseNow)!!
        val c7 = Calendar.getInstance().apply { timeInMillis = ev7.start }
        assertEquals(16, c7.get(Calendar.DAY_OF_MONTH))
        assertEquals(12, c7.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun `parses English am pm and 24h clock`() {
        val ev1 = QuickEventParser.parse("Dentist 3pm", baseNow)!!
        assertEquals("Dentist", ev1.title)
        val c1 = Calendar.getInstance().apply { timeInMillis = ev1.start }
        assertEquals(16, c1.get(Calendar.DAY_OF_MONTH))
        assertEquals(15, c1.get(Calendar.HOUR_OF_DAY))

        val ev2 = QuickEventParser.parse("tomorrow 3:30 PM Dentist", baseNow)!!
        assertEquals("Dentist", ev2.title)
        val c2 = Calendar.getInstance().apply { timeInMillis = ev2.start }
        assertEquals(17, c2.get(Calendar.DAY_OF_MONTH))
        assertEquals(15, c2.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, c2.get(Calendar.MINUTE))

        val ev3 = QuickEventParser.parse("12am 午夜", baseNow)!!
        val c3 = Calendar.getInstance().apply { timeInMillis = ev3.start }
        assertEquals(0, c3.get(Calendar.HOUR_OF_DAY))

        val ev4 = QuickEventParser.parse("12pm 午饭", baseNow)!!
        val c4 = Calendar.getInstance().apply { timeInMillis = ev4.start }
        assertEquals(12, c4.get(Calendar.HOUR_OF_DAY))

        val ev5 = QuickEventParser.parse("Dentist 15:00", baseNow)!!
        val c5 = Calendar.getInstance().apply { timeInMillis = ev5.start }
        assertEquals(15, c5.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, c5.get(Calendar.MINUTE))

        assertNull(QuickEventParser.parse("3pm", baseNow))
        assertNull(QuickEventParser.parse("13pm 开会", baseNow))
    }
}
