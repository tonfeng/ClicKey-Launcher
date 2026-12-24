package com.clickey.launcher

import android.app.Application
import androidx.room.Room
import com.clickey.launcher.cli.CliEngine
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.AppDatabase
import com.clickey.launcher.data.AppRepository
import com.clickey.launcher.data.LauncherSettings
import com.clickey.launcher.data.SettingsRepository
import com.clickey.launcher.data.SystemDataSource
import com.clickey.launcher.data.WeatherRepository
import com.clickey.launcher.data.capabilityLevel
import com.clickey.launcher.data.hasSystemGrant
import com.clickey.launcher.openclaw.OpenClawClient
import com.clickey.launcher.service.LocationService
import com.clickey.launcher.tool.BuiltinDeviceTools
import com.clickey.launcher.tool.DeviceToolRegistry
import com.clickey.launcher.tool.OpenClawToolBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ClicKeyApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var currentActivity: android.app.Activity? = null

    companion object {
        @Volatile
        var instance: ClicKeyApp? = null
            private set
    }

    /** 检查设备是否有可用的网络连接 */
    fun hasNetworkConnection(): Boolean {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    val db: AppDatabase by lazy {
        Room.databaseBuilder(this, AppDatabase::class.java, "clickey.db")
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5)
            .build()
    }
    val settingsRepo: SettingsRepository by lazy { SettingsRepository(this) }
    val appRepo: AppRepository by lazy { AppRepository(this) }
    val system: SystemDataSource by lazy { SystemDataSource(this) }
    val weatherRepo: WeatherRepository by lazy { WeatherRepository(settingsRepo) }
    val cliPackageManager: com.clickey.launcher.cli.CliExtensionPackageManager by lazy {
        com.clickey.launcher.cli.CliExtensionPackageManager(this, db, settingsRepo)
    }
    val extensionInstanceManager: com.clickey.launcher.cli.ExtensionInstanceManager by lazy {
        com.clickey.launcher.cli.ExtensionInstanceManager(this, db, settingsRepo, cliPackageManager)
    }
    val extensionDeletionApprover: com.clickey.launcher.cli.ExtensionDeletionApprover by lazy {
        com.clickey.launcher.cli.ExtensionDeletionApprover()
    }
    val deviceToolRegistry: DeviceToolRegistry by lazy {
        DeviceToolRegistry(
            BuiltinDeviceTools.create(
                this, system, appRepo, weatherRepo, db, settingsRepo, cliPackageManager,
                extensionInstanceManager, extensionDeletionApprover
            )
        ) { cap -> hasSystemGrant(this, cap) }
    }
    private val openClawToolBridge: OpenClawToolBridge by lazy {
        OpenClawToolBridge(deviceToolRegistry) { cachedSettings }
    }
    val ocClient: OpenClawClient by lazy {
        OpenClawClient(this).apply {
            nodeCommandHandler = openClawToolBridge
            nodeCommandsProvider = { openClawToolBridge.exposedCommands() }
            nodeCapsProvider = { openClawToolBridge.exposedCapabilities() }
            nodePermissionsProvider = { openClawToolBridge.exposedPermissionFlags() }
        }
    }
    val openClawRepo: com.clickey.launcher.openclaw.OpenClawRepository by lazy {
        com.clickey.launcher.openclaw.OpenClawRepository(this, settingsRepo, db, ocClient)
    }

    @Volatile
    var cachedSettings = LauncherSettings()
        private set

    val cliEngine: CliEngine by lazy {
        CliEngine(this, db, settingsRepo, appRepo, system, ocClient, weatherRepo, deviceToolRegistry, { cachedSettings }, cliPackageManager, extensionInstanceManager).apply {
            onContextInvalidated = { com.clickey.launcher.data.SharedFileReader.clearInbox(this@ClicKeyApp) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.clickey.launcher.data.SharedFileReader.clearInbox(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) {
                currentActivity = activity
                // 回到前台（含回到桌面）时立即恢复定位服务：location 类型前台服务只允许在前台启动
                syncLocationService()
            }
            override fun onActivityPaused(activity: android.app.Activity) {
                if (currentActivity === activity) currentActivity = null
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
        appScope.launch {
            settingsRepo.settings.collect { cachedSettings = it }
        }
        appScope.launch {
            settingsRepo.settings
                .map { settings ->
                    settings.locationServiceEnabled &&
                        capabilityLevel(settings.capabilityLevels, AiCapability.LOCATION) != AiPermissionLevel.OFF
                }
                .distinctUntilChanged()
                .collect { enabled -> LocationService.sync(this@ClicKeyApp, enabled) }
        }
        appScope.launch {
            while (isActive) {
                syncLocationService()
                delay(60L * 1000)
            }
        }
        appScope.launch {
            com.clickey.launcher.cli.SkillManager.seedBuiltinSkills(this@ClicKeyApp, db, settingsRepo)
            com.clickey.launcher.cli.SkillManager.syncFromDisk(this@ClicKeyApp, db)
        }
    }

    private fun syncLocationService() {
        val settings = cachedSettings
        LocationService.sync(
            this,
            settings.locationServiceEnabled &&
                capabilityLevel(settings.capabilityLevels, AiCapability.LOCATION) != AiPermissionLevel.OFF
        )
    }
}
