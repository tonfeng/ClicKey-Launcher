package com.clickey.launcher.tool

import android.content.Context
import android.location.Location
import android.net.Uri
import android.os.Bundle
import androidx.core.content.pm.PackageInfoCompat
import com.clickey.launcher.R
import java.security.MessageDigest

/**
 * 定位插件客户端。
 *
 * 插件是独立 APK（可经扩展包安装），通过 ContentProvider.call() 暴露 `locate`：
 * 输入由插件自己采集，坐标由插件转成 WGS-84，主 App 只信任 `coord == "wgs84"`。
 * 任何失败都返回 [LocateResult.Error]，调用方据此静默降级到系统链路或缓存。
 */
object LocationPluginClient {

    const val AUTHORITY = "com.clickey.locationplugin.provider"

    private const val METHOD_LOCATE = "locate"
    private const val METHOD_STATUS = "status"

    private const val KEY_OK = "ok"
    private const val KEY_LAT = "lat"
    private const val KEY_LON = "lon"
    private const val KEY_ACCURACY = "accuracy"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_TS = "ts"
    private const val KEY_COORD = "coord"
    private const val KEY_ERR = "err"
    private const val KEY_MESSAGE = "message"
    private const val KEY_TIMEOUT_MS = "timeoutMs"

    private const val COORD_WGS84 = "wgs84"

    data class Plugin(
        val packageName: String,
        val label: String,
        val signature: String
    )

    data class Fix(
        val latitude: Double,
        val longitude: Double,
        val accuracy: Float,
        val provider: String,
        val time: Long
    )

    data class PluginStatus(
        val ready: Boolean,
        val message: String
    )

    sealed interface LocateResult {
        data class Ok(val fix: Fix) : LocateResult
        data class Error(val err: String, val message: String) : LocateResult
    }

    /** 扫描所有声明了插件 authority 的包（主 App 已声明 QUERY_ALL_PACKAGES，无需 <queries>）。 */
    fun availablePlugins(context: Context): List<Plugin> {
        val pm = context.packageManager
        val providers = runCatching { pm.queryContentProviders(null, 0, 0) }.getOrDefault(emptyList())
        return providers
            .filter { info -> (info.authority ?: "").split(';').any { it.trim() == AUTHORITY } }
            .map { it.packageName }
            .distinct()
            .map { pkg ->
                val label = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrDefault(pkg)
                Plugin(pkg, label, signatureOf(context, pkg))
            }
            .sortedBy { it.label }
    }

    /** 签名证书 SHA-256；用于首次选择时记录、之后每次调用前比对，防止同名不同签名的包劫持。 */
    fun signatureOf(context: Context, packageName: String): String = runCatching {
        PackageInfoCompat.getSignatures(context.packageManager, packageName)
            .firstOrNull()
            ?.let { sha256Hex(it.toByteArray()) }
            .orEmpty()
    }.getOrDefault("")

    fun isInstalled(context: Context, packageName: String): Boolean =
        packageName.isNotBlank() && runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
        }.isSuccess

    fun status(context: Context, packageName: String, expectedSignature: String): PluginStatus {
        val mismatch = signatureMismatch(context, packageName, expectedSignature)
        if (mismatch != null) return mismatch
        val bundle = runCatching { call(context, METHOD_STATUS, 2_000L) }.getOrNull()
            ?: return PluginStatus(false, context.getString(R.string.svc_plugin_status_no_response))
        return PluginStatus(
            ready = bundle.getBoolean(KEY_OK, false),
            message = bundle.getString(KEY_MESSAGE).orEmpty()
                .ifBlank { context.getString(R.string.svc_plugin_status_unknown) }
        )
    }

    fun locate(
        context: Context,
        packageName: String,
        expectedSignature: String,
        timeoutMs: Long = 5_000L
    ): LocateResult {
        if (packageName.isBlank()) {
            return LocateResult.Error("NOT_CONFIGURED", context.getString(R.string.svc_plugin_err_not_configured))
        }
        signatureMismatch(context, packageName, expectedSignature)?.let {
            return LocateResult.Error("SIGNATURE", it.message)
        }
        val bundle = runCatching { call(context, METHOD_LOCATE, timeoutMs) }.getOrElse {
            return LocateResult.Error("UPSTREAM", it.message ?: context.getString(R.string.svc_plugin_err_call_failed))
        }
        if (!bundle.getBoolean(KEY_OK, false)) {
            return LocateResult.Error(
                bundle.getString(KEY_ERR) ?: "UPSTREAM",
                bundle.getString(KEY_MESSAGE) ?: context.getString(R.string.svc_plugin_err_reported_failure)
            )
        }
        if (bundle.getString(KEY_COORD) != COORD_WGS84) {
            return LocateResult.Error("COORD", context.getString(R.string.svc_plugin_err_coord_not_wgs84))
        }
        val lat = bundle.getDouble(KEY_LAT, Double.NaN)
        val lon = bundle.getDouble(KEY_LON, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) {
            return LocateResult.Error("UPSTREAM", context.getString(R.string.svc_plugin_err_invalid_coord))
        }
        return LocateResult.Ok(
            Fix(
                latitude = lat,
                longitude = lon,
                accuracy = bundle.getFloat(KEY_ACCURACY, 0f),
                provider = bundle.getString(KEY_PROVIDER).orEmpty().ifBlank { "plugin" },
                time = bundle.getLong(KEY_TS, 0L)
            )
        )
    }

    /** 转成缓存链路使用的 Location；provider 记成 `plugin:<包名>`，通知可据此显示插件名。 */
    fun toLocation(fix: Fix, packageName: String): Location = Location("plugin:$packageName").apply {
        latitude = fix.latitude
        longitude = fix.longitude
        accuracy = fix.accuracy
        time = if (fix.time > 0L) fix.time else System.currentTimeMillis()
    }

    private fun signatureMismatch(
        context: Context,
        packageName: String,
        expectedSignature: String
    ): PluginStatus? {
        val pm = context.packageManager
        val provider = runCatching { pm.resolveContentProvider(AUTHORITY, 0) }.getOrNull()
        if (provider == null) return PluginStatus(false, context.getString(R.string.svc_plugin_err_not_installed))
        if (provider.packageName != packageName) {
            return PluginStatus(
                false,
                context.getString(R.string.svc_plugin_err_authority_taken, provider.packageName)
            )
        }
        if (expectedSignature.isBlank()) return null
        val actual = signatureOf(context, packageName)
        if (!actual.equals(expectedSignature, ignoreCase = true)) {
            return PluginStatus(false, context.getString(R.string.svc_plugin_err_signature_mismatch))
        }
        return null
    }

    private fun call(context: Context, method: String, timeoutMs: Long): Bundle {
        val arg = Bundle().apply {
            putInt("v", 1)
            putString("want", "coarse")
            putLong(KEY_TIMEOUT_MS, timeoutMs)
        }
        val uri = Uri.parse("content://$AUTHORITY")
        return context.contentResolver.call(uri, method, null, arg)
            ?: throw IllegalStateException(context.getString(R.string.svc_plugin_err_no_return))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }
}
