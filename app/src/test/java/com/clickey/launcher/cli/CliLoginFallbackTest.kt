package com.clickey.launcher.cli

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * mmx 登录 region 回退推导测试。
 *
 * 实机验证（mmx-cli@1.0.31）：
 * - 无 --region + 弱网/key 无效：探测失败，exit=1，不落盘 config.json
 * - 带 --region：验证失败也会落盘 "Saving the explicitly selected region"
 */
class CliLoginFallbackTest {

    @Test
    fun `sk-cp key appends region cn`() {
        val tpl = """auth login --api-key {key} --non-interactive --no-color"""
        assertEquals(
            """auth login --api-key {key} --non-interactive --no-color --region cn""",
            CliLoginFallback.apply(tpl, "sk-cp-xxxxx")
        )
    }

    @Test
    fun `sk-api key appends region global`() {
        val tpl = """auth login --api-key {key} --non-interactive --no-color"""
        assertEquals(
            """auth login --api-key {key} --non-interactive --no-color --region global""",
            CliLoginFallback.apply(tpl, "sk-api-xxxxx")
        )
    }

    @Test
    fun `unknown key prefix leaves template untouched`() {
        val tpl = """auth login --api-key {key} --non-interactive"""
        assertEquals(tpl, CliLoginFallback.apply(tpl, "sk-unknown-xxxxx"))
    }

    @Test
    fun `explicit region flag is not overwritten`() {
        val tpl = """auth login --api-key {key} --region cn --non-interactive"""
        assertEquals(tpl, CliLoginFallback.apply(tpl, "sk-cp-xxxxx"))
    }

    @Test
    fun `region with equals form is detected`() {
        val tpl = """auth login --api-key {key} --region=global --non-interactive"""
        assertEquals(tpl, CliLoginFallback.apply(tpl, "sk-cp-xxxxx"))
    }

    @Test
    fun `blank template stays blank`() {
        assertEquals("", CliLoginFallback.apply("", "sk-cp-xxxxx"))
    }
}
