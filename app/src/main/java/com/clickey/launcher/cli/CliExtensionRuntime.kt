package com.clickey.launcher.cli

import androidx.annotation.StringRes
import com.clickey.launcher.R
import com.clickey.launcher.data.ExtensionEntity
import com.clickey.launcher.tool.rtText
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
enum class CliAuthMode(
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [labelRes] */
    val label: String
) {
    NONE("无需验证"),
    API_KEY("API 密钥"),
    OAUTH("OAuth 登录");

    /** 认证方式名称的字符串资源 */
    @StringRes
    fun labelRes(): Int = when (this) {
        NONE -> R.string.label_auth_mode_none
        API_KEY -> R.string.label_auth_mode_api_key
        OAUTH -> R.string.label_auth_mode_oauth
    }

    companion object {
        fun fromName(raw: String?): CliAuthMode = entries.firstOrNull { it.name == raw } ?: NONE
    }
}

@Serializable
enum class CliAuthStatus(
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [labelRes] */
    val label: String
) {
    NOT_REQUIRED("无需登录"),
    MISSING_CREDENTIAL("未配置凭证"),
    API_KEY_READY("API 密钥已配置"),
    OAUTH_PENDING("等待 OAuth 授权"),
    OAUTH_AUTHENTICATED("OAuth 已授权");

    /** 认证状态名称的字符串资源 */
    @StringRes
    fun labelRes(): Int = when (this) {
        NOT_REQUIRED -> R.string.label_auth_state_not_required
        MISSING_CREDENTIAL -> R.string.label_auth_state_missing_credential
        API_KEY_READY -> R.string.label_auth_state_api_key_ready
        OAUTH_PENDING -> R.string.label_auth_state_oauth_pending
        OAUTH_AUTHENTICATED -> R.string.label_auth_state_oauth_authenticated
    }

    companion object {
        fun fromName(raw: String?): CliAuthStatus =
            entries.firstOrNull { it.name == raw } ?: MISSING_CREDENTIAL
    }
}

@Serializable
data class CliExtensionAuth(
    val mode: CliAuthMode = CliAuthMode.NONE,
    val apiKey: String = "",
    val bridgeUrl: String = "",
    val oauthStatus: CliAuthStatus = CliAuthStatus.MISSING_CREDENTIAL,
    val oauthAuthUrl: String = "",
    val accountHint: String = "",
    val modelName: String = "",
    val aiTemplate: String = "",
    val envKey: String = "",
    val loginCommand: String = "",
    val outputMode: String = "",
    val outputPath: String = "",
    val credentialSynced: Boolean = false
) {
    val isReady: Boolean
        get() = when (mode) {
            CliAuthMode.NONE -> true
            CliAuthMode.API_KEY -> apiKey.isNotBlank()
            CliAuthMode.OAUTH -> oauthStatus == CliAuthStatus.OAUTH_AUTHENTICATED
        }

    /** 登录状态展示文案的资源，供 Compose 使用；参数见 [statusLabelArgs] */
    @StringRes
    fun statusLabelRes(): Int = when (mode) {
        CliAuthMode.NONE -> CliAuthMode.NONE.labelRes()
        CliAuthMode.API_KEY -> when {
            apiKey.isBlank() -> R.string.label_auth_api_key_missing
            credentialSynced -> R.string.label_auth_api_key_synced
            else -> R.string.label_auth_api_key_saved
        }
        CliAuthMode.OAUTH -> when (oauthStatus) {
            CliAuthStatus.OAUTH_AUTHENTICATED ->
                if (accountHint.isNotBlank()) R.string.label_auth_logged_in else R.string.label_auth_logged_in_no_account
            CliAuthStatus.OAUTH_PENDING -> R.string.label_auth_oauth_confirm
            else -> R.string.label_auth_not_logged_in
        }
    }

    /** [statusLabelRes] 的格式化参数；多余的参数会被格式化器忽略 */
    fun statusLabelArgs(): Array<Any> = arrayOf<Any>(accountHint)

    /** 登录状态文案（无 Context：优先读 Application 资源，无上下文时回退中文原文） */
    val statusLabel: String
        get() = rtText(
            statusLabelRes(),
            when (mode) {
                CliAuthMode.NONE -> "无需验证"
                CliAuthMode.API_KEY -> when {
                    apiKey.isBlank() -> "未配置 API 密钥"
                    credentialSynced -> "API 密钥已保存 · 已写入登录态"
                    else -> "API 密钥已保存"
                }
                CliAuthMode.OAUTH -> when (oauthStatus) {
                    CliAuthStatus.OAUTH_AUTHENTICATED ->
                        "已登录${if (accountHint.isNotBlank()) ": $accountHint" else ""}"
                    CliAuthStatus.OAUTH_PENDING -> "等待浏览器授权确认"
                    else -> "未登录"
                }
            },
            accountHint
        )
}

data class CliOAuthStart(
    val authUrl: String,
    val instructions: String
)

object CliExtensionRuntime {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val http = OkHttpClient.Builder().callTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()

    fun parseAuths(raw: String?): Map<String, CliExtensionAuth> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, CliExtensionAuth>>(raw) }.getOrDefault(emptyMap())
    }

    fun serializeAuths(auths: Map<String, CliExtensionAuth>): String =
        json.encodeToString(auths)

    private val knownAiCliNames = listOf(
        "kimi", "claude", "codex", "gemini", "ollama", "aichat", "openai", "anthropic", "moonshot", "chatgpt", "llm"
    )

    fun isAiCapable(ext: ExtensionEntity): Boolean {
        if (ext.type == "cli") return true
        if (ext.type !in listOf("cmd", "http")) return false
        val head = ext.target.substringBefore("?").lowercase()
        return knownAiCliNames.any { name ->
            head.split(Regex("[\\s/_.-]+")).any { it == name || it.startsWith("$name-") || it.endsWith("-$name") }
        }
    }

    fun aiCapableExtensions(extensions: List<ExtensionEntity>): List<ExtensionEntity> =
        extensions.filter { isAiCapable(it) }

    fun resolveActiveAlias(currentAlias: String, extensions: List<ExtensionEntity>): String {
        val aiExts = aiCapableExtensions(extensions)
        return aiExts.firstOrNull { it.alias == currentAlias }?.alias
            ?: aiExts.firstOrNull()?.alias.orEmpty()
    }

    fun isHttpTarget(target: String): Boolean =
        target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)

    fun resolveHttpUrl(ext: ExtensionEntity, args: String, auth: CliExtensionAuth): String? {
        val encoded = URLEncoder.encode(args, "UTF-8")
        return when {
            isHttpTarget(ext.target) -> ext.target.replace("{args}", encoded)
            auth.bridgeUrl.isNotBlank() -> {
                val sep = if (auth.bridgeUrl.contains("?")) "&" else "?"
                "${auth.bridgeUrl.trimEnd('/')}/exec$sep" +
                    "cmd=${URLEncoder.encode(ext.target.replace("{args}", args), "UTF-8")}"
            }
            else -> null
        }
    }

    fun buildRequest(url: String, args: String, auth: CliExtensionAuth): Request {
        val builder = Request.Builder().url(url)
        if (auth.apiKey.isNotBlank()) {
            when (auth.mode) {
                CliAuthMode.API_KEY -> builder.header("Authorization", "Bearer ${auth.apiKey}")
                CliAuthMode.OAUTH -> builder.header("Authorization", "Bearer ${auth.apiKey}")
                CliAuthMode.NONE -> Unit
            }
        }
        return if (url.contains("{args}")) {
            builder.url(url.replace("{args}", URLEncoder.encode(args, "UTF-8"))).get().build()
        } else if (isHttpTarget(url) && url.contains("/exec?")) {
            builder.get().build()
        } else {
            val body = buildJsonObject { put("prompt", args) }.toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            builder.post(body).build()
        }
    }

    suspend fun execute(
        ext: ExtensionEntity,
        args: String,
        auth: CliExtensionAuth,
        aiAllowed: Boolean
    ): String = withContext(Dispatchers.IO) {
        if (!aiAllowed) return@withContext rtText(R.string.rt_cli_ext_ai_mode_only, "CLI 扩展仅在 AI 集成模式的 CLI 模式下可用")
        if (!auth.isReady) {
            return@withContext rtText(
                R.string.rt_cli_ext_auth_incomplete,
                "扩展 /${ext.alias} 尚未完成登录验证：${auth.statusLabel}",
                ext.alias, auth.statusLabel
            )
        }
        val url = resolveHttpUrl(ext, args, auth)
            ?: return@withContext rtText(
                R.string.rt_cli_ext_bridge_required,
                "命令 '${ext.target}' 需要配置 CLI 桥接地址（Bridge URL）才能在本机调用",
                ext.target
            )
        runCatching {
            http.newCall(buildRequest(url, args, auth)).execute().use { resp ->
                val text = resp.body?.string().orEmpty().take(2000)
                if (resp.code == 401 || resp.code == 403) {
                    rtText(
                        R.string.rt_cli_ext_auth_failed,
                        "认证失败 (${resp.code})：请检查 /${ext.alias} 的 API 密钥或重新登录",
                        resp.code, ext.alias
                    )
                } else {
                    rtText(
                        R.string.rt_cli_ext_response,
                        "/${ext.alias} [${resp.code}]: ${text.ifBlank { "(空响应)" }}",
                        ext.alias, resp.code, text.ifBlank { rtText(R.string.rt_cli_ext_empty_response, "(空响应)") }
                    )
                }
            }
        }.getOrElse {
            rtText(
                R.string.rt_cli_ext_call_failed,
                "CLI 扩展 /${ext.alias} 调用失败: ${it.message}",
                ext.alias, it.message.orEmpty()
            )
        }
    }

    fun startOAuthLogin(ext: ExtensionEntity, auth: CliExtensionAuth): CliOAuthStart {
        val target = ext.target.lowercase()
        val providerUrl = when {
            "kimi" in target -> "https://www.kimi.com/code"
            auth.bridgeUrl.isNotBlank() -> auth.bridgeUrl
            isHttpTarget(ext.target) -> ext.target.substringBefore("?")
            else -> ""
        }
        val instructions = if ("kimi" in target) {
            rtText(
                R.string.rt_cli_oauth_kimi_instructions,
                "Kimi Code CLI 登录：在已安装 kimi 的终端运行 kimi 并输入 /login，选择 Kimi Code (OAuth) 获取验证码完成授权；" +
                    "若通过桥接主机调用，也可在桥接地址完成授权后在此粘贴访问令牌。"
            )
        } else {
            rtText(
                R.string.rt_cli_oauth_generic_instructions,
                "在浏览器打开授权页面完成登录后，将颁发的访问令牌粘贴到下方完成绑定。"
            )
        }
        return CliOAuthStart(authUrl = providerUrl, instructions = instructions)
    }

    fun describeExposedTools(
        extensions: List<ExtensionEntity>,
        auths: Map<String, CliExtensionAuth>
    ): List<JsonObject> =
        extensions.filter { it.type == "cli" }.map { ext ->
            val auth = auths[ext.alias] ?: CliExtensionAuth()
            buildJsonObject {
                put("name", "cli_${ext.alias}")
                put("description", "CLI extension /${ext.alias} (${auth.statusLabel})")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("args", buildJsonObject { put("type", "string") })
                    })
                })
            }
        }
}
