package com.clickey.launcher.cli

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.clickey.launcher.R
import java.io.File

/**
 * 扩展包携带 APK 时的安装器（clickey-ext.json 里 runtime = "apk"）。
 *
 * 扩展仍是分发层：下载、校验、解包、记录包名都由扩展系统负责，
 * 但真正需要 ART / manifest 组件 / 包级权限的 SDK 依然跑在独立 APK 里。
 */
object ApkInstaller {

    const val ACTION_RESULT = "com.clickey.launcher.action.APK_INSTALL_RESULT"

    /** 用户是否已允许本应用安装未知应用（Android 8+ 必须）。 */
    fun canRequestInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun isInstalled(context: Context, packageName: String): Boolean =
        packageName.isNotBlank() &&
            runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess

    fun packageNameOf(context: Context, apk: File): String? = runCatching {
        context.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
    }.getOrNull()

    /** 提交安装会话，返回会话 id；真正的结果通过 [ACTION_RESULT] 广播回来。 */
    fun install(context: Context, apk: File): Int {
        require(apk.isFile) { context.getString(R.string.rt_apk_not_found, apk.path) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        packageNameOf(context, apk)?.let { params.setAppPackageName(it) }
        val installer = context.packageManager.packageInstaller
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, ApkInstallReceiver::class.java).setAction(ACTION_RESULT)
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(pending.intentSender)
        }
        return sessionId
    }
}

/** 安装结果的落点：只记录日志，界面上的状态以「包是否已安装」为准。 */
class ApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ApkInstaller.ACTION_RESULT) return
        val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME).orEmpty()
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        android.util.Log.i("ApkInstaller", "session result pkg=$pkg status=$status message=$message")
    }
}
