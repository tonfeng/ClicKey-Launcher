package com.clickey.launcher

import com.clickey.launcher.data.AppInfo
import com.clickey.launcher.data.AppOpenResolution
import com.clickey.launcher.data.PinyinSearch
import com.clickey.launcher.data.normalizeAppQuery
import com.clickey.launcher.data.rankApps
import com.clickey.launcher.data.resolveAppToOpen
import com.clickey.launcher.data.searchAppCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinSearchTest {
    private val dict = mapOf(
        "微信" to listOf("wei", "xin"),
        "支付宝" to listOf("zhi", "fu", "bao"),
        "网易云音乐" to listOf("wang", "yi", "yun", "yin", "yue")
    )

    private fun keys(label: String): PinyinSearch.Keys =
        PinyinSearch.buildKeys(label) { segment -> dict[segment].orEmpty() }

    @Test
    fun `buildKeys extracts full pinyin and initials`() {
        val wx = keys("微信")
        assertEquals("weixin", wx.full)
        assertEquals("wx", wx.initials)
        assertEquals(listOf("wei", "xin"), wx.syllables)

        val zfb = keys("支付宝")
        assertEquals("zhifubao", zfb.full)
        assertEquals("zfb", zfb.initials)

        val music = keys("网易云音乐")
        assertEquals("wangyiyunyinyue", music.full)
        assertEquals("wyyyy", music.initials)
    }

    @Test
    fun `buildKeys handles ascii and mixed labels`() {
        assertEquals("qq", keys("QQ").full)
        assertEquals("steamlink", keys("Steam Link").full)
        assertEquals("sl", keys("Steam Link").initials)
        val mixed = keys("微信HD")
        assertEquals("weixinhd", mixed.full)
        assertEquals("wxh", mixed.initials)
        assertEquals(2, PinyinSearch.matchRank("微信HD", "com.tencent.mm", "hd", mixed))
    }

    @Test
    fun `matchRank supports label full pinyin initials and syllables`() {
        val wx = keys("微信")
        assertEquals(0, PinyinSearch.matchRank("微信", "com.tencent.mm", "微", wx))
        assertEquals(1, PinyinSearch.matchRank("微信", "com.tencent.mm", "weixin", wx))
        assertEquals(1, PinyinSearch.matchRank("微信", "com.tencent.mm", "wei", wx))
        assertEquals(1, PinyinSearch.matchRank("微信", "com.tencent.mm", "wx", wx))
        assertEquals(2, PinyinSearch.matchRank("微信", "com.tencent.mm", "xin", wx))
        assertEquals(2, PinyinSearch.matchRank("微信", "com.tencent.mm", "x", wx))
        assertEquals(3, PinyinSearch.matchRank("微信", "com.tencent.mm", "tencent", wx))
        assertNull(PinyinSearch.matchRank("微信", "com.tencent.mm", "abc", wx))
    }

    @Test
    fun `matchRank ranks label prefix above pinyin above package`() {
        val zfb = keys("支付宝")
        val labelPrefix = PinyinSearch.matchRank("支付宝", "com.eg.android.AlipayGphone", "支", zfb)
        val pinyinInitials = PinyinSearch.matchRank("支付宝", "com.eg.android.AlipayGphone", "zfb", zfb)
        val syllableSuffix = PinyinSearch.matchRank("支付宝", "com.eg.android.AlipayGphone", "fubao", zfb)
        val pkg = PinyinSearch.matchRank("支付宝", "com.eg.android.AlipayGphone", "alipay", zfb)
        assertTrue(labelPrefix!! < pinyinInitials!!)
        assertTrue(pinyinInitials < syllableSuffix!!)
        assertTrue(syllableSuffix < pkg!!)
    }

    @Test
    fun `rankApps sorts by recency within same match rank and keeps match tier priority`() {
        val appDict = mapOf(
            "淘宝" to listOf("tao", "bao"),
            "淘特" to listOf("tao", "te"),
            "高德地图" to listOf("gao", "de", "di", "tu"),
            "百度地图" to listOf("bai", "du", "di", "tu")
        )
        val apps = listOf(
            AppInfo("com.taobao", "淘宝", "com.taobao/.Main"),
            AppInfo("com.taote", "淘特", "com.taote/.Main"),
            AppInfo("com.autonavi", "高德地图", "com.autonavi/.Main"),
            AppInfo("com.baidu.map", "百度地图", "com.baidu.map/.Main")
        )
        val recency = mapOf(
            "com.taote" to 300L,
            "com.taobao" to 100L,
            "com.autonavi" to 400L,
            "com.baidu.map" to 200L
        )
        val keysMap = appDict.mapValues { (_, syllables) ->
            PinyinSearch.Keys(syllables.joinToString(""), syllables.map { it.first() }.joinToString(""), syllables)
        }
        val keysOf: (String) -> PinyinSearch.Keys = { keysMap.getValue(it) }

        assertEquals(
            listOf("淘特", "淘宝"),
            rankApps(apps, "tao", { recency[it] ?: 0L }, keysOf).map { it.label }
        )
        // 地图 suffix matches both map apps (rank 2); most recently used comes first
        assertEquals(
            listOf("高德地图", "百度地图"),
            rankApps(apps, "地图", { recency[it] ?: 0L }, keysOf).map { it.label }
        )
        // Full pinyin / initials prefix (rank 1) outranks syllable suffix (rank 2), recency breaks ties in each tier
        assertEquals(
            listOf("淘特", "淘宝", "高德地图", "百度地图"),
            rankApps(apps, "t", { recency[it] ?: 0L }, keysOf).map { it.label }
        )
    }

    @Test
    fun `normalizeAppQuery strips open commands and quotes without harming real app names`() {
        assertEquals("微信", normalizeAppQuery("帮我打开微信"))
        assertEquals("支付宝", normalizeAppQuery("请启动 支付宝。"))
        assertEquals("微信", normalizeAppQuery("「微信」"))
        assertEquals("WeChat", normalizeAppQuery("open WeChat"))
        assertEquals("Chrome", normalizeAppQuery("please launch the Chrome"))
        assertEquals("微信", normalizeAppQuery("微信"))
        assertEquals("请假条", normalizeAppQuery("请假条"))
        assertEquals("开心消消乐", normalizeAppQuery("开心消消乐"))
        assertEquals("", normalizeAppQuery("打开"))
    }

    @Test
    fun `searchAppCandidates handles app suffix and category fallback with recency and rank`() {
        val appDict = mapOf(
            "微信" to listOf("wei", "xin"),
            "微信读书" to listOf("wei", "xin", "du", "shu"),
            "淘宝" to listOf("tao", "bao")
        )
        val apps = listOf(
            AppInfo("com.tencent.mm", "微信", "com.tencent.mm/.Main"),
            AppInfo("com.tencent.weread", "微信读书", "com.tencent.weread/.Main"),
            AppInfo("com.android.chrome", "Chrome", "com.android.chrome/.Main"),
            AppInfo("com.spotify.music", "Spotify", "com.spotify.music/.Main"),
            AppInfo("com.taobao.taobao", "淘宝", "com.taobao.taobao/.Main")
        )
        val recency = mapOf("com.tencent.weread" to 500L)
        val keysMap = appDict.mapValues { (_, syllables) ->
            PinyinSearch.Keys(syllables.joinToString(""), syllables.map { it.first() }.joinToString(""), syllables)
        }
        val keysOf: (String) -> PinyinSearch.Keys = { keysMap[it] ?: PinyinSearch.Keys(it.lowercase(), it.lowercase(), listOf(it.lowercase())) }

        assertEquals(
            listOf("微信读书", "微信"),
            searchAppCandidates(apps, "微信app", { recency[it] ?: 0L }, keysProvider = keysOf).map { it.app.label }
        )
        val wxCandidates = searchAppCandidates(apps, "帮我打开微信", { recency[it] ?: 0L }, keysProvider = keysOf)
        assertEquals(2, wxCandidates.size)
        assertEquals(0, wxCandidates[0].rank)
        assertTrue(wxCandidates[0].recentlyUsed)
        assertFalse(wxCandidates[1].recentlyUsed)

        // 英文名应用通过类别兜底命中
        assertEquals(
            listOf("Chrome"),
            searchAppCandidates(apps, "浏览器", { recency[it] ?: 0L }, keysProvider = keysOf).map { it.app.label }
        )
        assertEquals(
            listOf("Spotify"),
            searchAppCandidates(apps, "音乐软件", { recency[it] ?: 0L }, keysProvider = keysOf).map { it.app.label }
        )
        assertEquals(
            listOf("淘宝"),
            searchAppCandidates(apps, "购物", { recency[it] ?: 0L }, keysProvider = keysOf).map { it.app.label }
        )
        assertTrue(searchAppCandidates(apps, "不存在的xyz", { 0L }, keysProvider = keysOf).isEmpty())
    }

    @Test
    fun `resolveAppToOpen prefers packageName and unique exact label and rejects ambiguous query`() {
        val appDict = mapOf(
            "微信" to listOf("wei", "xin"),
            "微信读书" to listOf("wei", "xin", "du", "shu")
        )
        val apps = listOf(
            AppInfo("com.tencent.mm", "微信", "com.tencent.mm/.Main"),
            AppInfo("com.tencent.weread", "微信读书", "com.tencent.weread/.Main")
        )
        val keysMap = appDict.mapValues { (_, syllables) ->
            PinyinSearch.Keys(syllables.joinToString(""), syllables.map { it.first() }.joinToString(""), syllables)
        }
        val keysOf: (String) -> PinyinSearch.Keys = { keysMap.getValue(it) }

        val byPkg = resolveAppToOpen(apps, "com.tencent.weread", null, { 0L }, keysOf)
        assertEquals("微信读书", (byPkg as AppOpenResolution.Single).app.label)

        assertEquals(
            "com.unknown",
            (resolveAppToOpen(apps, "com.unknown", null, { 0L }, keysOf) as AppOpenResolution.NotFound).query
        )

        // 精确名称唯一匹配时直接确定目标，即使还有“微信读书”等前缀候选
        val exact = resolveAppToOpen(apps, null, "帮我打开微信", { 0L }, keysOf)
        assertEquals("com.tencent.mm", (exact as AppOpenResolution.Single).app.packageName)

        // 拼音“weixin”同时匹配两个应用且非精确名称，返回多候选而不盲开
        val ambiguous = resolveAppToOpen(apps, null, "weixin", { 0L }, keysOf)
        assertTrue(ambiguous is AppOpenResolution.Multiple)
        assertEquals(2, (ambiguous as AppOpenResolution.Multiple).candidates.size)

        assertTrue(resolveAppToOpen(apps, null, "不存在", { 0L }, keysOf) is AppOpenResolution.NotFound)
        assertTrue(resolveAppToOpen(apps, null, null, { 0L }, keysOf) is AppOpenResolution.NotFound)
    }
}
