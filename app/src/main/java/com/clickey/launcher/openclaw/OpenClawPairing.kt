package com.clickey.launcher.openclaw

import android.net.Uri
import android.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class OpenClawPairing(
    val url: String,
    val token: String = "",
    val bootstrapToken: String = "",
    val password: String = "",
    val tlsFingerprint: String = ""
)

object OpenClawPairingParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun normalizeWebSocketUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = when {
            trimmed.startsWith("ws://", ignoreCase = true) ||
                trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) ->
                "ws://" + trimmed.removePrefix("http://")
            trimmed.startsWith("https://", ignoreCase = true) ->
                "wss://" + trimmed.removePrefix("https://")
            trimmed.startsWith("oc-pair://", ignoreCase = true) -> return null
            else -> "ws://$trimmed"
        }
        val uri = runCatching { Uri.parse(withScheme) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank()) return null
        return withScheme
    }

    fun parse(raw: String): OpenClawPairing? {
        val input = raw.trim()
        if (input.isEmpty()) return null

        if (input.startsWith("{")) {
            return parseJsonObject(input)
        }

        if (input.startsWith("oc-pair://", ignoreCase = true)) {
            val tail = input.substringAfter("://")
            val hasUrlQuery = tail.contains("url=") || tail.contains("wsUrl=") || tail.contains("gatewayUrl=")
            if (hasUrlQuery) {
                parseOcPairUri(input)?.let { return it }
            }
            val payload = tail.trim('/')
            if (payload.startsWith("{")) parseJsonObject(payload)?.let { return it }
            decodeBase64Json(payload)?.let { return it }
            decodeBase64Json(payload.substringBefore("?"))?.let { return it }
            return parseOcPairUri(input)
        }

        decodeBase64Json(input)?.let { return it }
        normalizeWebSocketUrl(input)?.let { return OpenClawPairing(url = it) }
        return null
    }

    private fun parseOcPairUri(raw: String): OpenClawPairing? {
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val urlParam = uri.getQueryParameter("url")
            ?: uri.getQueryParameter("wsUrl")
            ?: uri.getQueryParameter("gatewayUrl")
        if (!urlParam.isNullOrBlank()) {
            val wsUrl = normalizeWebSocketUrl(urlParam) ?: return null
            return OpenClawPairing(
                url = wsUrl,
                token = uri.getQueryParameter("token").orEmpty(),
                bootstrapToken = uri.getQueryParameter("bootstrapToken").orEmpty(),
                password = uri.getQueryParameter("password").orEmpty(),
                tlsFingerprint = uri.getQueryParameter("tlsFingerprint").orEmpty()
            )
        }
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val wsUrl = normalizeWebSocketUrl("ws://$host$port${uri.path.orEmpty()}") ?: return null
        return OpenClawPairing(
            url = wsUrl,
            token = uri.getQueryParameter("token").orEmpty(),
            bootstrapToken = uri.getQueryParameter("bootstrapToken").orEmpty(),
            password = uri.getQueryParameter("password").orEmpty(),
            tlsFingerprint = uri.getQueryParameter("tlsFingerprint").orEmpty()
        )
    }

    private fun decodeBase64Json(candidate: String): OpenClawPairing? {
        val cleaned = candidate.trim()
        if (cleaned.length < 16 || cleaned.any { it.isWhitespace() }) return null
        val padded = cleaned.padEnd((cleaned.length + 3) / 4 * 4, '=')
        val decoded = listOf(Base64.URL_SAFE, Base64.DEFAULT).firstNotNullOfOrNull { flags ->
            runCatching {
                String(Base64.decode(padded, flags or Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrNull()?.takeIf { it.trimStart().startsWith("{") }
        } ?: return null
        return parseJsonObject(decoded)
    }

    private fun parseJsonObject(raw: String): OpenClawPairing? {
        val obj: JsonObject = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        fun field(vararg names: String): String =
            names.firstNotNullOfOrNull { name -> obj[name]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } }.orEmpty()
        val nestedSetupCode = field("setupCode")
        if (nestedSetupCode.isNotEmpty() && nestedSetupCode != raw.trim()) {
            parse(nestedSetupCode)?.let { return it }
        }
        val rawUrl = field("url", "wsUrl", "gatewayUrl", "endpoint")
        val wsUrl = normalizeWebSocketUrl(rawUrl) ?: return null
        // 与官方一致：仅在 wss/https 时才接受 TLS 指纹，否则整个配对码作废
        val fingerprint = field("tlsFingerprint", "fingerprint")
        if (fingerprint.isNotEmpty() && !wsUrl.startsWith("wss://", ignoreCase = true) &&
            !wsUrl.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return OpenClawPairing(
            url = wsUrl,
            token = field("token", "authToken"),
            bootstrapToken = field("bootstrapToken"),
            password = field("password"),
            tlsFingerprint = fingerprint
        )
    }
}
