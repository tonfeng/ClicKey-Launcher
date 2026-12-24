package com.clickey.launcher

import com.clickey.launcher.cli.CliParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CliParserTest {
    @Test
    fun `parse slash command with arguments`() {
        val cmd = CliParser.parse("/msg 13800001111 你好 世界")!!
        assertTrue(cmd.isSlash)
        assertEquals("msg", cmd.name)
        assertEquals("13800001111 你好 世界", cmd.args)
    }

    @Test
    fun `parse bare command case insensitively`() {
        val cmd = CliParser.parse("  TODO   add 买牛奶 ")!!
        assertFalse(cmd.isSlash)
        assertEquals("todo", cmd.name)
        assertEquals("add 买牛奶", cmd.args)
    }

    @Test
    fun `parse lone slash returns home marker`() {
        val cmd = CliParser.parse("/")!!
        assertTrue(cmd.isSlash)
        assertEquals("", cmd.name)
    }

    @Test
    fun `parse blank input returns null`() {
        assertNull(CliParser.parse("   "))
    }

    @Test
    fun `duration parser handles plain minutes and combined units`() {
        assertEquals(300L, CliParser.parseDurationSeconds("5"))
        assertEquals(600L, CliParser.parseDurationSeconds("10m"))
        assertEquals(90L, CliParser.parseDurationSeconds("90s"))
        assertEquals(5400L, CliParser.parseDurationSeconds("1h30m"))
        assertEquals(3723L, CliParser.parseDurationSeconds("1h2m3s"))
    }

    @Test
    fun `duration parser rejects invalid or zero values`() {
        assertNull(CliParser.parseDurationSeconds("0"))
        assertNull(CliParser.parseDurationSeconds("0m"))
        assertNull(CliParser.parseDurationSeconds("abc"))
        assertNull(CliParser.parseDurationSeconds("-5m"))
        assertNull(CliParser.parseDurationSeconds("10m abc"))
        assertNull(CliParser.parseDurationSeconds("0 seconds"))
    }

    @Test
    fun `duration parser supports long english and chinese units`() {
        assertEquals(3600L, CliParser.parseDurationSeconds("1hour"))
        assertEquals(7200L, CliParser.parseDurationSeconds("2 hours"))
        assertEquals(5400L, CliParser.parseDurationSeconds("1 hr 30 mins"))
        assertEquals(600L, CliParser.parseDurationSeconds("10min"))
        assertEquals(600L, CliParser.parseDurationSeconds("10 minutes"))
        assertEquals(45L, CliParser.parseDurationSeconds("45sec"))
        assertEquals(45L, CliParser.parseDurationSeconds("45 seconds"))
        assertEquals(5415L, CliParser.parseDurationSeconds("1 hour 30 minutes 15 seconds"))
        assertEquals(5400L, CliParser.parseDurationSeconds("1h 30m"))
        assertEquals(3723L, CliParser.parseDurationSeconds("1小时2分钟3秒"))
    }

    @Test
    fun `leading duration splits timer label from spaced units`() {
        assertEquals(5400L to "泡茶", CliParser.parseLeadingDuration("1 hour 30 min 泡茶"))
        assertEquals(600L to "break", CliParser.parseLeadingDuration("10 minutes break"))
        assertEquals(45L to "", CliParser.parseLeadingDuration("45 seconds"))
        assertEquals(600L to "泡茶", CliParser.parseLeadingDuration("10 泡茶"))
        assertEquals(300L to "写周报", CliParser.parseLeadingDuration("5min 写周报"))
        assertNull(CliParser.parseLeadingDuration("stop"))
        assertNull(CliParser.parseLeadingDuration("abc 备注"))
    }

    @Test
    fun `gateway url normalization supports bare host and http schemes`() {
        assertEquals("ws://192.168.1.10:18789", CliParser.normalizeGatewayUrl("192.168.1.10:18789/"))
        assertEquals("ws://127.0.0.1:18789", CliParser.normalizeGatewayUrl("http://127.0.0.1:18789"))
        assertEquals("wss://oc.example.com:18789", CliParser.normalizeGatewayUrl("https://oc.example.com/"))
        assertEquals("wss://oc.example.com:8443", CliParser.normalizeGatewayUrl("https://oc.example.com:8443/"))
        assertEquals("ws://10.0.2.2:18789", CliParser.normalizeGatewayUrl("10.0.2.2"))
        assertEquals("ws://100.64.0.2:18789", CliParser.normalizeGatewayUrl(" ws://100.64.0.2:18789 "))
        assertEquals("", CliParser.normalizeGatewayUrl("  "))
    }

    @Test
    fun `symbol prefixes expand to builtin commands`() {
        assertEquals("msg", CliParser.expandSymbol("@"))
        assertEquals("msg", CliParser.expandSymbol("@ msg"))
        assertEquals("msg 13800001111 你好", CliParser.expandSymbol("@msg 13800001111 你好"))
        assertEquals("msg 13800001111 你好", CliParser.expandSymbol("@ 13800001111 你好"))
        assertEquals("dail 10086", CliParser.expandSymbol("#10086"))
        assertEquals("dail 10086", CliParser.expandSymbol(":10086"))
        assertEquals("dail 10086", CliParser.expandSymbol("# dail 10086"))
        assertEquals("note 买牛奶", CliParser.expandSymbol("!买牛奶"))
        assertEquals("cal", CliParser.expandSymbol("*"))
        assertEquals("cal 周会 14:00", CliParser.expandSymbol("*周会 14:00"))
        assertEquals("timer 10m 泡茶", CliParser.expandSymbol("+10m 泡茶"))
        assertEquals("timer 10m", CliParser.expandSymbol("+ timer 10m"))
        assertEquals("todo 写周报", CliParser.expandSymbol("- 写周报"))
        assertEquals("/msg 138", CliParser.expandSymbol("/msg 138"))
        assertEquals("weather", CliParser.expandSymbol("weather"))
    }
}
