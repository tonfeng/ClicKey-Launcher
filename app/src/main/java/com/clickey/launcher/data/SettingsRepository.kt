package com.clickey.launcher.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.clickey.launcher.cli.CliExtensionAuth
import com.clickey.launcher.cli.CliExtensionRuntime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "clickey_settings")

data class LauncherSettings(
    val openClawUrl: String = "",
    val openClawToken: String = "",
    val openClawBootstrapToken: String = "",
    val openClawPassword: String = "",
    val openClawTlsFingerprint: String = "",
    val openClawSession: String = "main",
    val openClawDefaultSession: String = "",
    val openClawReminderSession: String = "",
    val openClawNotificationSession: String = "",
    val openClawPinnedSessions: Set<String> = emptySet(),
    val openClawMutedSessions: Set<String> = emptySet(),
    val openClawUnmutedSessions: Set<String> = emptySet(),
    val openClawNotificationForwarding: Boolean = false,
    val lightTheme: Boolean = false,
    val favorites: List<String> = emptyList(),
    val weatherCity: String = "",
    val weatherLat: Double? = null,
    val weatherLon: Double? = null,
    val weatherTemp: Int = 0,
    val weatherCode: Int = -1,
    val weatherUpdatedAt: Long = 0L,
    val dateStyle: String = "default",
    val fontScale: Float = 1.0f,
    val embeddedKeyboard: Boolean = true,
    val keyboardRowHeightDp: Int = 42,
    val keyboardChinDp: Int = 0,
    val localMode: Boolean = true,
    val aiRuntimeMode: AiRuntimeMode = AiRuntimeMode.OPENCLAW,
    val activeCliAlias: String = "",
    val aiContextWindowTokens: Int = 0,
    val capabilityLevels: Map<AiCapability, AiPermissionLevel> = defaultCapabilityLevels(),
    val locationServiceEnabled: Boolean = true,
    val locationPluginPackage: String = "",
    val locationPluginSignature: String = "",
    val cliAuths: Map<String, CliExtensionAuth> = emptyMap(),
    val notificationPromptDismissed: Boolean = false,
    val allowAiCreateExtensions: Boolean = false
)

const val MIN_KEYBOARD_ROW_DP = 30
const val MAX_KEYBOARD_ROW_DP = 72

fun keyboardTotalHeightDp(rowHeightDp: Int, chinDp: Int): Int =
    rowHeightDp.coerceIn(MIN_KEYBOARD_ROW_DP, MAX_KEYBOARD_ROW_DP) * 4 + 18 + chinDp.coerceAtLeast(0)

fun keyboardRowHeightForTotalDp(totalHeightDp: Int, chinDp: Int): Int =
    ((totalHeightDp - chinDp.coerceAtLeast(0) - 18) / 4).coerceIn(MIN_KEYBOARD_ROW_DP, MAX_KEYBOARD_ROW_DP)

fun isKeyboardSpaceInsufficient(screenHeightDp: Int, rowHeightDp: Int, chinDp: Int): Boolean {
    if (screenHeightDp <= 0) return false
    return keyboardTotalHeightDp(rowHeightDp, chinDp) > screenHeightDp * (2f / 3f)
}

/**
 * 输入栏键盘模式：
 * - [InputKeyboardMode.EMBEDDED] 使用内置英文键盘
 * - [InputKeyboardMode.SYSTEM] 使用系统输入法
 *
 * 内置键盘在设置中关闭、检测到实体键盘或屏幕空间不足时，一律回退到系统输入法。
 */
enum class InputKeyboardMode { EMBEDDED, SYSTEM }

fun resolveInputKeyboardMode(
    embeddedKeyboardSetting: Boolean,
    hasHardKeyboard: Boolean,
    screenHeightDp: Int,
    rowHeightDp: Int,
    chinDp: Int,
    allowEmbeddedKeyboard: Boolean = true
): InputKeyboardMode {
    val embeddedEnabled = allowEmbeddedKeyboard && embeddedKeyboardSetting &&
        !hasHardKeyboard && !isKeyboardSpaceInsufficient(screenHeightDp, rowHeightDp, chinDp)
    return if (embeddedEnabled) InputKeyboardMode.EMBEDDED else InputKeyboardMode.SYSTEM
}

/**
 * 检测设备是否存在实体键盘。
 *
 * 优先使用系统配置；部分带实体键盘的设备（如工程机、折叠屏）不会在 Configuration 中
 * 声明 QWERTY，因此额外按输入设备类型兜底识别，避免误判为纯触屏设备。
 */
fun detectHardKeyboard(context: Context): Boolean {
    val cfg = context.resources.configuration
    if (cfg.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY &&
        cfg.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    ) {
        return true
    }
    return runCatching {
        android.view.InputDevice.getDeviceIds().any { id ->
            val dev = android.view.InputDevice.getDevice(id) ?: return@any false
            val isKeyboard = (dev.sources and android.view.InputDevice.SOURCE_KEYBOARD) ==
                android.view.InputDevice.SOURCE_KEYBOARD
            // 排除纯软键盘（虚拟触摸键盘）与触摸设备
            val isVirtual = dev.isVirtual
            val isTouch = (dev.sources and android.view.InputDevice.SOURCE_TOUCHSCREEN) ==
                android.view.InputDevice.SOURCE_TOUCHSCREEN
            isKeyboard && !isVirtual && !isTouch
        }
    }.getOrDefault(false)
}

class SettingsRepository(private val context: Context) {
    private val defaultEmbeddedKeyboard: Boolean by lazy {
        !detectHardKeyboard(context)
    }

    private object Keys {
        val OPENCLAW_URL = stringPreferencesKey("openclaw_url")
        val OPENCLAW_TOKEN = stringPreferencesKey("openclaw_token")
        val OPENCLAW_BOOTSTRAP_TOKEN = stringPreferencesKey("openclaw_bootstrap_token")
        val OPENCLAW_PASSWORD = stringPreferencesKey("openclaw_password")
        val OPENCLAW_TLS_FINGERPRINT = stringPreferencesKey("openclaw_tls_fingerprint")
        val OPENCLAW_SESSION = stringPreferencesKey("openclaw_session")
        val OPENCLAW_DEFAULT_SESSION = stringPreferencesKey("openclaw_default_session")
        val OPENCLAW_REMINDER_SESSION = stringPreferencesKey("openclaw_reminder_session")
        val OPENCLAW_NOTIFICATION_SESSION = stringPreferencesKey("openclaw_notification_session")
        val OPENCLAW_PINNED_SESSIONS = stringPreferencesKey("openclaw_pinned_sessions")
        val OPENCLAW_MUTED_SESSIONS = stringPreferencesKey("openclaw_muted_sessions")
        val OPENCLAW_UNMUTED_SESSIONS = stringPreferencesKey("openclaw_unmuted_sessions")
        val OPENCLAW_NOTIFICATION_FORWARDING = booleanPreferencesKey("openclaw_notification_forwarding")
        val LIGHT_THEME = booleanPreferencesKey("light_theme")
        val FAVORITES = stringPreferencesKey("favorites")
        val WEATHER_CITY = stringPreferencesKey("weather_city")
        val WEATHER_LAT = doublePreferencesKey("weather_lat")
        val WEATHER_LON = doublePreferencesKey("weather_lon")
        val WEATHER_TEMP = intPreferencesKey("weather_temp")
        val WEATHER_CODE = intPreferencesKey("weather_code")
        val WEATHER_UPDATED_AT = longPreferencesKey("weather_updated_at")
        val DATE_STYLE = stringPreferencesKey("date_style")
        val FONT_SCALE = floatPreferencesKey("font_scale")
        val EMBEDDED_KEYBOARD = booleanPreferencesKey("embedded_keyboard")
        val KEYBOARD_HEIGHT_SCALE = floatPreferencesKey("keyboard_height_scale")
        val KEYBOARD_ROW_HEIGHT_DP = intPreferencesKey("keyboard_row_height_dp")
        val KEYBOARD_CHIN_DP = intPreferencesKey("keyboard_chin_dp")
        val LOCAL_MODE = booleanPreferencesKey("local_mode")
        val AI_RUNTIME_MODE = stringPreferencesKey("ai_runtime_mode")
        val ACTIVE_CLI_ALIAS = stringPreferencesKey("active_cli_alias")
        val AI_CONTEXT_WINDOW_TOKENS = intPreferencesKey("ai_context_window_tokens")
        val CAPABILITY_LEVELS = stringPreferencesKey("capability_levels")
        val LOCATION_SERVICE_ENABLED = booleanPreferencesKey("location_service_enabled")
        val LOCATION_PLUGIN_PACKAGE = stringPreferencesKey("location_plugin_package")
        val LOCATION_PLUGIN_SIGNATURE = stringPreferencesKey("location_plugin_signature")
        val CLI_EXT_AUTHS = stringPreferencesKey("cli_ext_auths")
        val NOTIFICATION_PROMPT_DISMISSED = booleanPreferencesKey("notification_prompt_dismissed")
        val ALLOW_AI_CREATE_EXTENSIONS = booleanPreferencesKey("allow_ai_create_extensions")
        val SEEDED_BUILTIN_SKILLS = stringPreferencesKey("seeded_builtin_skills")
    }

    val settings: Flow<LauncherSettings> = context.dataStore.data.map { prefs -> toSettings(prefs) }

    private fun toSettings(prefs: androidx.datastore.preferences.core.Preferences): LauncherSettings =
        LauncherSettings(
            openClawUrl = prefs[Keys.OPENCLAW_URL].orEmpty(),
            openClawToken = SecretCipher.decrypt(prefs[Keys.OPENCLAW_TOKEN].orEmpty()),
            openClawBootstrapToken = SecretCipher.decrypt(prefs[Keys.OPENCLAW_BOOTSTRAP_TOKEN].orEmpty()),
            openClawPassword = SecretCipher.decrypt(prefs[Keys.OPENCLAW_PASSWORD].orEmpty()),
            openClawTlsFingerprint = prefs[Keys.OPENCLAW_TLS_FINGERPRINT].orEmpty(),
            openClawSession = prefs[Keys.OPENCLAW_SESSION] ?: "main",
            openClawDefaultSession = prefs[Keys.OPENCLAW_DEFAULT_SESSION].orEmpty(),
            openClawReminderSession = prefs[Keys.OPENCLAW_REMINDER_SESSION].orEmpty(),
            openClawNotificationSession = prefs[Keys.OPENCLAW_NOTIFICATION_SESSION]
                ?.trim().orEmpty().let { if (it == "main") "" else it },
            openClawPinnedSessions = prefs[Keys.OPENCLAW_PINNED_SESSIONS]
                ?.split("\n")?.filter { it.isNotBlank() }?.toSet() ?: emptySet(),
            openClawMutedSessions = prefs[Keys.OPENCLAW_MUTED_SESSIONS]
                ?.split("\n")?.filter { it.isNotBlank() }?.toSet() ?: emptySet(),
            openClawUnmutedSessions = prefs[Keys.OPENCLAW_UNMUTED_SESSIONS]
                ?.split("\n")?.filter { it.isNotBlank() }?.toSet() ?: emptySet(),
            openClawNotificationForwarding = prefs[Keys.OPENCLAW_NOTIFICATION_FORWARDING] ?: false,
            lightTheme = prefs[Keys.LIGHT_THEME] ?: false,
            favorites = prefs[Keys.FAVORITES]?.split("\n")?.filter { it.isNotBlank() } ?: emptyList(),
            weatherCity = prefs[Keys.WEATHER_CITY].orEmpty(),
            weatherLat = prefs[Keys.WEATHER_LAT],
            weatherLon = prefs[Keys.WEATHER_LON],
            weatherTemp = prefs[Keys.WEATHER_TEMP] ?: 0,
            weatherCode = prefs[Keys.WEATHER_CODE] ?: -1,
            weatherUpdatedAt = prefs[Keys.WEATHER_UPDATED_AT] ?: 0L,
            dateStyle = prefs[Keys.DATE_STYLE] ?: "default",
            fontScale = (prefs[Keys.FONT_SCALE] ?: 1.0f).coerceIn(0.8f, 1.5f),
            embeddedKeyboard = prefs[Keys.EMBEDDED_KEYBOARD] ?: defaultEmbeddedKeyboard,
            keyboardRowHeightDp = prefs[Keys.KEYBOARD_ROW_HEIGHT_DP]
                ?: (42 + ((prefs[Keys.KEYBOARD_HEIGHT_SCALE] ?: 0f).coerceIn(0f, 1f) * 38f).roundToInt()),
            keyboardChinDp = (prefs[Keys.KEYBOARD_CHIN_DP] ?: 0).coerceIn(0, 140),
            localMode = prefs[Keys.LOCAL_MODE] ?: true,
            aiRuntimeMode = AiRuntimeMode.fromName(prefs[Keys.AI_RUNTIME_MODE]),
            activeCliAlias = prefs[Keys.ACTIVE_CLI_ALIAS].orEmpty(),
            aiContextWindowTokens = (prefs[Keys.AI_CONTEXT_WINDOW_TOKENS] ?: 0).coerceIn(0, 2_000_000),
            capabilityLevels = parseCapabilityLevels(prefs[Keys.CAPABILITY_LEVELS]),
            locationServiceEnabled = prefs[Keys.LOCATION_SERVICE_ENABLED] ?: true,
            locationPluginPackage = prefs[Keys.LOCATION_PLUGIN_PACKAGE].orEmpty(),
            locationPluginSignature = prefs[Keys.LOCATION_PLUGIN_SIGNATURE].orEmpty(),
            cliAuths = CliExtensionRuntime.parseAuths(prefs[Keys.CLI_EXT_AUTHS]).mapValues { (_, auth) ->
                auth.copy(apiKey = SecretCipher.decrypt(auth.apiKey))
            },
            notificationPromptDismissed = prefs[Keys.NOTIFICATION_PROMPT_DISMISSED] ?: false,
            allowAiCreateExtensions = prefs[Keys.ALLOW_AI_CREATE_EXTENSIONS] ?: false
        )

    suspend fun currentSettings(): LauncherSettings = toSettings(context.dataStore.data.first())

    suspend fun setAllowAiCreateExtensions(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ALLOW_AI_CREATE_EXTENSIONS] = enabled }
    }

    suspend fun isBuiltinSkillSeeded(name: String): Boolean =
        context.dataStore.data.first()[Keys.SEEDED_BUILTIN_SKILLS].orEmpty().split(",").contains(name)

    suspend fun markBuiltinSkillSeeded(name: String) {
        context.dataStore.edit { prefs ->
            val cur = prefs[Keys.SEEDED_BUILTIN_SKILLS].orEmpty().split(",").filter { it.isNotBlank() }.toMutableSet()
            cur.add(name)
            prefs[Keys.SEEDED_BUILTIN_SKILLS] = cur.joinToString(",")
        }
    }

    suspend fun setAiRuntimeMode(mode: AiRuntimeMode) {
        context.dataStore.edit { it[Keys.AI_RUNTIME_MODE] = mode.name }
    }

    suspend fun setActiveCliAlias(alias: String) {
        context.dataStore.edit { it[Keys.ACTIVE_CLI_ALIAS] = alias.lowercase().removePrefix("/").trim() }
    }

    suspend fun setAiContextWindowTokens(tokens: Int) {
        context.dataStore.edit {
            it[Keys.AI_CONTEXT_WINDOW_TOKENS] = if (tokens <= 0) 0 else tokens.coerceIn(8_000, 2_000_000)
        }
    }

    suspend fun setCapabilityLevel(capability: AiCapability, level: AiPermissionLevel) {
        context.dataStore.edit { prefs ->
            val current = parseCapabilityLevels(prefs[Keys.CAPABILITY_LEVELS]).toMutableMap()
            current[capability] = level
            prefs[Keys.CAPABILITY_LEVELS] = serializeCapabilityLevels(current)
        }
    }

    suspend fun setLocationServiceEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LOCATION_SERVICE_ENABLED] = enabled }
    }

    /** 选中定位插件时同时记录签名，之后每次调用前比对，签名变了就要求重选。 */
    suspend fun setLocationPlugin(packageName: String, signature: String) {
        context.dataStore.edit {
            it[Keys.LOCATION_PLUGIN_PACKAGE] = packageName
            it[Keys.LOCATION_PLUGIN_SIGNATURE] = signature
        }
    }

    suspend fun setCliExtensionAuth(alias: String, auth: CliExtensionAuth) {
        val encryptedAuth = auth.copy(apiKey = SecretCipher.encrypt(auth.apiKey))
        context.dataStore.edit { prefs ->
            val current = CliExtensionRuntime.parseAuths(prefs[Keys.CLI_EXT_AUTHS]).toMutableMap()
            current[alias.lowercase().removePrefix("/")] = encryptedAuth
            prefs[Keys.CLI_EXT_AUTHS] = CliExtensionRuntime.serializeAuths(current)
        }
    }

    suspend fun removeCliExtensionAuth(alias: String) {
        context.dataStore.edit { prefs ->
            val current = CliExtensionRuntime.parseAuths(prefs[Keys.CLI_EXT_AUTHS]).toMutableMap()
            current.remove(alias.lowercase().removePrefix("/"))
            prefs[Keys.CLI_EXT_AUTHS] = CliExtensionRuntime.serializeAuths(current)
        }
    }

    suspend fun setLocalMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LOCAL_MODE] = enabled }
    }

    suspend fun setNotificationPromptDismissed(dismissed: Boolean) {
        context.dataStore.edit { it[Keys.NOTIFICATION_PROMPT_DISMISSED] = dismissed }
    }

    suspend fun setOpenClaw(
        url: String,
        token: String,
        bootstrapToken: String = "",
        password: String = "",
        tlsFingerprint: String = ""
    ) {
        context.dataStore.edit {
            it[Keys.OPENCLAW_URL] = url.trim()
            it[Keys.OPENCLAW_TOKEN] = SecretCipher.encrypt(token.trim())
            it[Keys.OPENCLAW_BOOTSTRAP_TOKEN] = SecretCipher.encrypt(bootstrapToken.trim())
            it[Keys.OPENCLAW_PASSWORD] = SecretCipher.encrypt(password.trim())
            it[Keys.OPENCLAW_TLS_FINGERPRINT] = tlsFingerprint.trim()
        }
    }

    suspend fun setOpenClawSession(session: String) {
        context.dataStore.edit { it[Keys.OPENCLAW_SESSION] = session.trim().ifBlank { "main" } }
    }

    suspend fun setOpenClawDefaultSession(session: String) {
        context.dataStore.edit { it[Keys.OPENCLAW_DEFAULT_SESSION] = session.trim() }
    }

    suspend fun setOpenClawReminderSession(session: String) {
        context.dataStore.edit { it[Keys.OPENCLAW_REMINDER_SESSION] = session.trim() }
    }

    suspend fun setOpenClawNotificationSession(session: String) {
        context.dataStore.edit {
            it[Keys.OPENCLAW_NOTIFICATION_SESSION] = session.trim()
        }
    }

    suspend fun setOpenClawPinnedSessions(sessions: Set<String>) {
        context.dataStore.edit { it[Keys.OPENCLAW_PINNED_SESSIONS] = sessions.filter { s -> s.isNotBlank() }.joinToString("\n") }
    }

    suspend fun setOpenClawMutedSessions(sessions: Set<String>) {
        context.dataStore.edit { it[Keys.OPENCLAW_MUTED_SESSIONS] = sessions.filter { s -> s.isNotBlank() }.joinToString("\n") }
    }

    suspend fun setOpenClawUnmutedSessions(sessions: Set<String>) {
        context.dataStore.edit { it[Keys.OPENCLAW_UNMUTED_SESSIONS] = sessions.filter { s -> s.isNotBlank() }.joinToString("\n") }
    }

    suspend fun setOpenClawNotificationForwarding(enabled: Boolean) {
        context.dataStore.edit { it[Keys.OPENCLAW_NOTIFICATION_FORWARDING] = enabled }
    }

    suspend fun setLightTheme(light: Boolean) {
        context.dataStore.edit { it[Keys.LIGHT_THEME] = light }
    }

    suspend fun setEmbeddedKeyboard(enabled: Boolean) {
        context.dataStore.edit { it[Keys.EMBEDDED_KEYBOARD] = enabled }
    }

    suspend fun setKeyboardLayout(rowHeightDp: Int, chinDp: Int) {
        context.dataStore.edit {
            it[Keys.KEYBOARD_ROW_HEIGHT_DP] = rowHeightDp.coerceIn(MIN_KEYBOARD_ROW_DP, MAX_KEYBOARD_ROW_DP)
            it[Keys.KEYBOARD_CHIN_DP] = chinDp.coerceIn(0, 140)
        }
    }

    suspend fun toggleFavorite(packageName: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITES]?.split("\n")?.filter { it.isNotBlank() }?.toMutableList()
                ?: mutableListOf()
            if (current.contains(packageName)) current.remove(packageName) else current.add(packageName)
            prefs[Keys.FAVORITES] = current.joinToString("\n")
        }
    }

    suspend fun setWeatherLocation(city: String, lat: Double, lon: Double) {
        context.dataStore.edit {
            if (it[Keys.WEATHER_CITY] != city.trim() || it[Keys.WEATHER_LAT] != lat || it[Keys.WEATHER_LON] != lon) {
                it[Keys.WEATHER_UPDATED_AT] = 0L
            }
            it[Keys.WEATHER_CITY] = city.trim()
            it[Keys.WEATHER_LAT] = lat
            it[Keys.WEATHER_LON] = lon
        }
    }

    suspend fun setWeatherCache(temp: Int, code: Int, updatedAt: Long) {
        context.dataStore.edit {
            it[Keys.WEATHER_TEMP] = temp
            it[Keys.WEATHER_CODE] = code
            it[Keys.WEATHER_UPDATED_AT] = updatedAt
        }
    }

    suspend fun setDateStyle(style: String) {
        context.dataStore.edit {
            it[Keys.DATE_STYLE] = style.trim().ifBlank { "default" }
        }
    }

    suspend fun setFontScale(scale: Float) {
        context.dataStore.edit {
            it[Keys.FONT_SCALE] = scale.coerceIn(0.8f, 1.5f)
        }
    }

    suspend fun clearWeather() {
        context.dataStore.edit {
            it.remove(Keys.WEATHER_CITY)
            it.remove(Keys.WEATHER_LAT)
            it.remove(Keys.WEATHER_LON)
            it.remove(Keys.WEATHER_TEMP)
            it.remove(Keys.WEATHER_CODE)
            it.remove(Keys.WEATHER_UPDATED_AT)
        }
    }
}
