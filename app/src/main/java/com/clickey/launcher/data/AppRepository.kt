package com.clickey.launcher.data

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process

data class AppInfo(
    val packageName: String,
    val label: String,
    val componentName: String
)

class AppRepository(private val context: Context) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val recencyPrefs = context.getSharedPreferences("app_launch_recency", Context.MODE_PRIVATE)
    private val launchTimes = java.util.concurrent.ConcurrentHashMap<String, Long>().apply {
        recencyPrefs.all.forEach { (pkg, value) -> if (value is Long) put(pkg, value) }
    }

    fun loadApps(): List<AppInfo> {
        val user = Process.myUserHandle()
        return launcherApps.getActivityList(null, user)
            .mapNotNull { info ->
                val pkg = info.componentName.packageName
                if (pkg == context.packageName) return@mapNotNull null
                AppInfo(
                    packageName = pkg,
                    label = info.label.toString(),
                    componentName = info.componentName.flattenToString()
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun lastLaunchTime(packageName: String): Long = launchTimes[packageName] ?: 0L

    fun launch(packageName: String, url: String? = null): Boolean {
        val targetUrl = url?.trim().orEmpty()
        val intent = if (targetUrl.isNotBlank()) {
            // 带 URL：发 ACTION_VIEW，由目标应用处理（如 Chrome 打开指定网页）
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl))
                .setPackage(packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            context.packageManager.getLaunchIntentForPackage(packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        }
        return runCatching {
            context.startActivity(intent)
            val now = System.currentTimeMillis()
            launchTimes[packageName] = now
            recencyPrefs.edit().putLong(packageName, now).apply()
            true
        }.getOrDefault(false)
    }

    fun openAppInfo(packageName: String) {
        val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(android.net.Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}

data class AppCandidate(
    val app: AppInfo,
    val rank: Int,
    val recentlyUsed: Boolean
)

sealed interface AppOpenResolution {
    data class Single(val app: AppInfo) : AppOpenResolution
    data class Multiple(val query: String, val candidates: List<AppCandidate>) : AppOpenResolution
    data class NotFound(val query: String) : AppOpenResolution
}

private val leadingZhCommand = Regex(
    "^(?:(?:请|帮我|麻烦|我想|我要|给我)\\s*)*(?:(?:打开|启动|运行|开启|开一下)\\s*)+"
)
private val leadingEnCommand = Regex(
    "^(?:(?:please|can\\s+you)\\s+)?(?:open|launch|start|run)\\s+(?:the\\s+)?",
    RegexOption.IGNORE_CASE
)

internal fun normalizeAppQuery(raw: String): String =
    raw.trim()
        .replace(leadingZhCommand, "")
        .replace(leadingEnCommand, "")
        .trim()
        .trim('「', '」', '“', '”', '"', '\'', '《', '》')
        .trim()
        .trimEnd('。', '！', '？', '!', '?', '，', ',', '.')
        .trim()

private fun stripAppSuffix(query: String): String {
    val lower = query.lowercase()
    for (suffix in listOf("app", "应用", "软件")) {
        if (lower.endsWith(suffix) && query.length > suffix.length) {
            return query.dropLast(suffix.length).trim()
        }
    }
    return query
}

private val categoryAliases: Map<String, List<String>> = mapOf(
    "浏览器" to listOf("浏览器", "browser", "chrome", "edge", "firefox", "quark", "via"),
    "相机" to listOf("相机", "camera"),
    "相册" to listOf("相册", "照片", "图库", "photos", "gallery"),
    "地图" to listOf("地图", "导航", "map", "amap", "autonavi"),
    "音乐" to listOf("音乐", "music", "网易云", "qq音乐", "酷狗", "酷我", "spotify", "netease.cloudmusic"),
    "视频" to listOf("视频", "影视", "bilibili", "哔哩", "爱奇艺", "优酷", "腾讯视频", "youtube", "netflix"),
    "购物" to listOf("购物", "淘宝", "京东", "拼多多", "天猫", "taobao"),
    "外卖" to listOf("外卖", "美团", "饿了么", "meituan", "eleme"),
    "聊天" to listOf("聊天", "微信", "qq", "wechat", "tencent.mm", "tencent.mobileqq"),
    "社交" to listOf("社交", "微信", "qq", "微博", "小红书", "抖音", "wechat", "weibo"),
    "支付" to listOf("支付", "支付宝", "云闪付", "alipay", "unionpay"),
    "邮箱" to listOf("邮箱", "邮件", "mail", "gmail", "outlook"),
    "文件" to listOf("文件", "文件管理", "files", "filemanager", "file.manager"),
    "设置" to listOf("设置", "settings"),
    "计算器" to listOf("计算器", "calculator"),
    "日历" to listOf("日历", "calendar"),
    "时钟" to listOf("时钟", "闹钟", "clock"),
    "笔记" to listOf("笔记", "备忘录", "便签", "notes", "keep"),
    "备忘录" to listOf("备忘录", "笔记", "便签", "notes", "keep"),
    "短信" to listOf("短信", "信息", "messages", "messaging"),
    "电话" to listOf("电话", "拨号", "phone", "dialer"),
    "联系人" to listOf("联系人", "通讯录", "contacts"),
    "应用商店" to listOf("应用商店", "应用市场", "play store", "store", "market"),
    "翻译" to listOf("翻译", "translate"),
    "网盘" to listOf("网盘", "云盘", "drive", "netdisk", "pan.baidu")
)

private fun matchCategoryApps(
    apps: List<AppInfo>,
    query: String,
    lastUsedAt: (String) -> Long
): List<Pair<AppInfo, Int>> {
    val q = query.lowercase()
    if (q.isEmpty()) return emptyList()
    val keywords = categoryAliases[q]
        ?: categoryAliases.entries.firstOrNull { (_, aliases) -> aliases.any { it == q } }?.value
        ?: return emptyList()
    return apps.mapNotNull { app ->
        val haystack = "${app.label.lowercase()} ${app.packageName.lowercase()}"
        if (keywords.any { it in haystack }) app to 3 else null
    }.sortedWith(
        compareByDescending<Pair<AppInfo, Int>> { lastUsedAt(it.first.packageName) }
            .thenBy { it.first.label.lowercase() }
    )
}

internal fun searchAppCandidates(
    apps: List<AppInfo>,
    rawQuery: String,
    lastUsedAt: (String) -> Long,
    limit: Int = 8,
    keysProvider: (String) -> PinyinSearch.Keys = PinyinSearch::keysOf
): List<AppCandidate> {
    val normalized = normalizeAppQuery(rawQuery)
    if (normalized.isEmpty()) return emptyList()
    val direct = rankAppMatches(apps, normalized, lastUsedAt, keysProvider)
    val stripped = stripAppSuffix(normalized)
    val matches = when {
        direct.isNotEmpty() -> direct
        stripped != normalized -> rankAppMatches(apps, stripped, lastUsedAt, keysProvider)
            .ifEmpty { matchCategoryApps(apps, stripped, lastUsedAt) }
        else -> matchCategoryApps(apps, normalized, lastUsedAt)
    }
    return matches.take(limit).map { (app, rank) ->
        AppCandidate(app, rank, recentlyUsed = lastUsedAt(app.packageName) > 0L)
    }
}

internal fun resolveAppToOpen(
    apps: List<AppInfo>,
    packageName: String?,
    rawQuery: String?,
    lastUsedAt: (String) -> Long,
    keysProvider: (String) -> PinyinSearch.Keys = PinyinSearch::keysOf
): AppOpenResolution {
    val pkg = packageName?.trim().orEmpty()
    if (pkg.isNotBlank()) {
        val exact = apps.firstOrNull { it.packageName == pkg }
        return if (exact != null) AppOpenResolution.Single(exact) else AppOpenResolution.NotFound(pkg)
    }
    val query = rawQuery?.trim().orEmpty()
    if (query.isBlank()) return AppOpenResolution.NotFound("")
    val normalized = normalizeAppQuery(query)
    val matches = searchAppCandidates(apps, query, lastUsedAt, limit = 6, keysProvider = keysProvider)
    if (matches.isEmpty()) return AppOpenResolution.NotFound(normalized)
    if (matches.size == 1) return AppOpenResolution.Single(matches.first().app)
    val exactMatches = matches.filter { it.app.label.equals(normalized, ignoreCase = true) }
    if (exactMatches.size == 1) return AppOpenResolution.Single(exactMatches.first().app)
    return AppOpenResolution.Multiple(normalized, matches.take(5))
}

private fun rankAppMatches(
    apps: List<AppInfo>,
    query: String,
    lastUsedAt: (String) -> Long,
    keysProvider: (String) -> PinyinSearch.Keys
): List<Pair<AppInfo, Int>> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emptyList()
    return apps.mapNotNull { app ->
        PinyinSearch.matchRank(app.label, app.packageName, q, keysProvider(app.label))
            ?.let { rank -> app to rank }
    }.sortedWith(
        compareBy<Pair<AppInfo, Int>> { it.second }
            .thenByDescending { lastUsedAt(it.first.packageName) }
            .thenBy { it.first.label.lowercase() }
    )
}

internal fun rankApps(
    apps: List<AppInfo>,
    query: String,
    lastUsedAt: (String) -> Long,
    keysProvider: (String) -> PinyinSearch.Keys = PinyinSearch::keysOf
): List<AppInfo> = rankAppMatches(apps, query, lastUsedAt, keysProvider).map { it.first }

object PinyinSearch {
    data class Keys(
        val full: String,
        val initials: String,
        val syllables: List<String>
    )

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Keys>()

    @Volatile
    private var transliterator: android.icu.text.Transliterator? = null

    private val polyphonicWords = mapOf(
        "音乐" to listOf("yin", "yue"),
        "银行" to listOf("yin", "hang"),
        "重庆" to listOf("chong", "qing"),
        "长沙" to listOf("chang", "sha"),
        "长安" to listOf("chang", "an"),
        "厦门" to listOf("xia", "men"),
        "朝阳" to listOf("chao", "yang"),
        "台州" to listOf("tai", "zhou"),
        "东莞" to listOf("dong", "guan")
    )

    private fun stripMarks(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")

    private fun systemSyllables(segment: String): List<String> {
        val tr = transliterator ?: runCatching {
            android.icu.text.Transliterator.getInstance("Han-Latin")
        }.getOrNull()?.also { transliterator = it } ?: return emptyList()
        val raw = synchronized(tr) { tr.transliterate(segment) }
        return raw.split(Regex("\\s+"))
            .map { stripMarks(it).lowercase().filter { c -> c.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
    }

    private fun transliterateHan(segment: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        var plainStart = 0
        while (i < segment.length) {
            val match = polyphonicWords.entries.firstOrNull { (word, _) ->
                segment.startsWith(word, i)
            }
            if (match != null) {
                if (i > plainStart) out.addAll(systemSyllables(segment.substring(plainStart, i)))
                out.addAll(match.value)
                i += match.key.length
                plainStart = i
            } else {
                i++
            }
        }
        if (plainStart < segment.length) out.addAll(systemSyllables(segment.substring(plainStart)))
        return out
    }

    fun keysOf(label: String): Keys = cache.getOrPut(label) {
        buildKeys(label, ::transliterateHan)
    }

    internal fun buildKeys(label: String, transliterateHan: (String) -> List<String>): Keys {
        val syllables = mutableListOf<String>()
        val han = StringBuilder()
        val latin = StringBuilder()

        fun flushHan() {
            if (han.isEmpty()) return
            syllables.addAll(transliterateHan(han.toString()))
            han.clear()
        }

        fun flushLatin() {
            if (latin.isEmpty()) return
            syllables.add(latin.toString().lowercase())
            latin.clear()
        }

        for (ch in label) {
            if (Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN) {
                flushLatin()
                han.append(ch)
            } else {
                flushHan()
                if (ch.isLetterOrDigit()) latin.append(ch)
                else flushLatin()
            }
        }
        flushHan()
        flushLatin()
        return Keys(
            full = syllables.joinToString(""),
            initials = syllables.mapNotNull { it.firstOrNull() }.joinToString(""),
            syllables = syllables
        )
    }

    fun matchRank(
        label: String,
        packageName: String,
        query: String,
        keys: Keys = keysOf(label)
    ): Int? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val lowerLabel = label.lowercase()
        if (lowerLabel.startsWith(q)) return 0

        val asciiQuery = q.all { it in 'a'..'z' || it in '0'..'9' } && q.any { it in 'a'..'z' }
        if (asciiQuery && keys.full.isNotEmpty()) {
            if (keys.full.startsWith(q) || keys.initials.startsWith(q)) return 1
            val suffixFull = keys.syllables.drop(1).joinToString("")
            if (suffixFull.startsWith(q) || keys.syllables.any { it.startsWith(q) }) return 2
        }
        if (lowerLabel.contains(q)) return 2
        if (packageName.lowercase().contains(q)) return 3
        return null
    }
}
