package com.clickey.launcher.openclaw

import android.content.Context
import android.util.Base64
import com.clickey.launcher.data.SecretCipher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

data class OpenClawDeviceIdentity(
    val deviceId: String,
    val publicKeyRaw: ByteArray,
    val privateKeyRaw: ByteArray
) {
    val publicKeyBase64Url: String
        get() = Base64.encodeToString(publicKeyRaw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    fun sign(payload: String): String {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(privateKeyRaw, 0))
        val bytes = payload.toByteArray(Charsets.UTF_8)
        signer.update(bytes, 0, bytes.size)
        return Base64.encodeToString(
            signer.generateSignature(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }
}

object OpenClawDeviceAuthPayload {
    fun buildV3(
        deviceId: String,
        clientId: String,
        clientMode: String,
        role: String,
        scopes: List<String>,
        signedAtMs: Long,
        token: String?,
        nonce: String,
        platform: String,
        deviceFamily: String?
    ): String {
        val scopesCsv = scopes.joinToString(",")
        val tokenValue = token.orEmpty()
        val platformValue = normalizeMetadataField(platform)
        val familyValue = normalizeMetadataField(deviceFamily)
        return listOf(
            "v3",
            deviceId,
            clientId,
            clientMode,
            role,
            scopesCsv,
            signedAtMs.toString(),
            tokenValue,
            nonce,
            platformValue,
            familyValue
        ).joinToString("|")
    }

    /**
     * 与官方 DeviceAuthPayload.normalizeMetadataField 一致：
     * 仅将 ASCII A-Z 转小写，保证 TS/Swift/Kotlin 跨运行时归一化结果一致。
     */
    fun normalizeMetadataField(value: String?): String {
        val trimmed = value?.trim().orEmpty()
        val out = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            out.append(if (ch in 'A'..'Z') (ch.code + 32).toChar() else ch)
        }
        return out.toString()
    }
}

class OpenClawDeviceStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedIdentity: OpenClawDeviceIdentity? = null

    fun getOrCreateIdentity(): OpenClawDeviceIdentity {
        cachedIdentity?.let { return it }
        synchronized(this) {
            cachedIdentity?.let { return it }
            val storedPriv = SecretCipher.decrypt(prefs.getString(KEY_PRIVATE, "").orEmpty())
            val storedPub = prefs.getString(KEY_PUBLIC, "").orEmpty()
            if (storedPriv.isNotBlank() && storedPub.isNotBlank()) {
                runCatching {
                    val priv = Base64.decode(storedPriv, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    val pub = Base64.decode(storedPub, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    if (priv.size == 32 && pub.size == 32) {
                        return OpenClawDeviceIdentity(sha256Hex(pub), pub, priv).also { cachedIdentity = it }
                    }
                }
            }
            val generated = generateIdentity()
            prefs.edit()
                .putString(KEY_PRIVATE, SecretCipher.encrypt(Base64.encodeToString(generated.privateKeyRaw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)))
                .putString(KEY_PUBLIC, generated.publicKeyBase64Url)
                .putString(KEY_DEVICE_ID, generated.deviceId)
                .apply()
            cachedIdentity = generated
            return generated
        }
    }

    fun deviceId(): String = getOrCreateIdentity().deviceId

    /**
     * 同一安装内的实例标识。官方客户端用它区分同产品的多个连接实例
     * （例如 operator 与 node 两条 WebSocket），服务端据此避免把同一设备的
     * 多条连接当成重复连接而互相关闭。
     */
    fun instanceId(): String {
        val existing = prefs.getString(KEY_INSTANCE_ID, "").orEmpty().trim()
        if (existing.isNotEmpty()) return existing
        val generated = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_INSTANCE_ID, generated).apply()
        return generated
    }

    fun storedDeviceToken(endpointKey: String, role: String): Pair<String, List<String>>? {
        val suffix = endpointSuffix(endpointKey, role)
        val rawToken = SecretCipher.decrypt(prefs.getString("$KEY_TOKEN_PREFIX$suffix", "").orEmpty())
        if (rawToken.isBlank()) return null
        val scopes = prefs.getString("$KEY_SCOPES_PREFIX$suffix", "")
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return rawToken to scopes
    }

    fun saveDeviceToken(endpointKey: String, role: String, token: String, scopes: List<String>) {
        if (token.isBlank()) return
        val suffix = endpointSuffix(endpointKey, role)
        prefs.edit()
            .putString("$KEY_TOKEN_PREFIX$suffix", SecretCipher.encrypt(token))
            .putString("$KEY_SCOPES_PREFIX$suffix", scopes.joinToString(","))
            .apply()
    }

    fun clearDeviceTokens(endpointKey: String) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("$KEY_TOKEN_PREFIX") || it.startsWith("$KEY_SCOPES_PREFIX") }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    fun clearAll() {
        cachedIdentity = null
        prefs.edit().clear().apply()
    }

    fun buildDeviceConnectJson(
        endpointKey: String,
        clientId: String,
        clientMode: String,
        role: String,
        scopes: List<String>,
        signedAtMs: Long,
        nonce: String,
        token: String?,
        platform: String = "android",
        deviceFamily: String? = "Android"
    ): JsonObject {
        val identity = getOrCreateIdentity()
        val payload = OpenClawDeviceAuthPayload.buildV3(
            deviceId = identity.deviceId,
            clientId = clientId,
            clientMode = clientMode,
            role = role,
            scopes = scopes,
            signedAtMs = signedAtMs,
            token = token,
            nonce = nonce,
            platform = platform,
            deviceFamily = deviceFamily
        )
        return buildJsonObject {
            put("id", identity.deviceId)
            put("publicKey", identity.publicKeyBase64Url)
            put("signature", identity.sign(payload))
            put("signedAt", signedAtMs)
            put("nonce", nonce)
        }
    }

    private fun endpointSuffix(endpointKey: String, role: String): String =
        "${sha256Hex(endpointKey.toByteArray(Charsets.UTF_8))}:${role}"

    companion object {
        private const val PREFS_NAME = "openclaw_device_auth"
        private const val KEY_PRIVATE = "device_private_key"
        private const val KEY_PUBLIC = "device_public_key"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_INSTANCE_ID = "device_instance_id"
        private const val KEY_TOKEN_PREFIX = "device_token_"
        private const val KEY_SCOPES_PREFIX = "device_scopes_"

        fun generateIdentity(): OpenClawDeviceIdentity {
            val privateKey = Ed25519PrivateKeyParameters(SecureRandom())
            val publicKey: Ed25519PublicKeyParameters = privateKey.generatePublicKey()
            val pub = publicKey.encoded
            return OpenClawDeviceIdentity(
                deviceId = sha256Hex(pub),
                publicKeyRaw = pub,
                privateKeyRaw = privateKey.encoded
            )
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
