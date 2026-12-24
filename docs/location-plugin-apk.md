# 定位源插件 APK（C-a）设计与改动清单

> 状态：已实施。插件为高德 SDK 版，Key 在插件内配置；扩展包（`runtime: "apk"`）负责安装。
> 相关文档：`docs/location-extension-bridge.md`（HTTP 扩展形态，作为后续可选实现保留）。

## 1. 为什么是插件 APK

SDK 需要 ART 运行时、`Context`、manifest 组件（高德 `com.amap.api.location.APSService`、百度 `com.baidu.location.f`）与包级运行时权限。CLI 扩展是外部可执行进程，四样都提供不了；`DexClassLoader` 动态加载也因「manifest 组件必须由宿主 ClassLoader 实例化」而不可行。因此唯一既保留「可替换」又能拿到米级精度的形态是独立 APK 插件。

## 2. 模块结构

插件已拆为独立工程（独立仓库，不在本仓库内），主仓库只保留调用方代码：

```
<独立仓库>/                    独立 Gradle 工程（clickey-location-plugin）
  build.gradle.kts              applicationId com.clickey.locationplugin
  src/main/AndroidManifest.xml
  src/main/java/com/clickey/locationplugin/
    LocateProvider.kt           跨应用入口（ContentProvider.call）
    PluginActivity.kt           隐私说明 + 高德 Key 配置 + 权限申请 + 自测
    AmapEngine.kt               高德定位 SDK 封装（GCJ-02 → WGS-84）
    PluginState.kt              隐私同意与 Key 的本地存储
    Wgs84.kt                    GCJ-02/BD-09 → WGS-84

本仓库：
settings.gradle.kts            include(":app")
app/.../tool/LocationPluginClient.kt   签名校验 + call() + 解析 Bundle
```

主 App 不新增依赖；插件模块引入 `com.amap.api:location:11.3.101`，Key 由用户在插件界面填写并调用 `AMapLocationClient.setApiKey()` 生效，清单里的 `com.amap.api.v2.apikey` 只留空占位。

插件可以两种方式安装：`adb install`，或打成扩展包由扩展系统安装（见 5.1）。

## 3. 跨应用契约

用 `ContentProvider.call()`（免 AIDL、按需拉起进程、同步返回 Bundle）：

```
authority : com.clickey.locationplugin.provider
method    : "locate"
arg       : Bundle { v: Int = 1, want: String = "coarse", timeoutMs: Long = 5000 }
返回值     : Bundle {
              ok: Boolean,
              lat: Double, lon: Double,
              accuracy: Float, provider: String,
              ts: Long, coord: String = "wgs84",
              err: String?, message: String?
            }
err 取值   : NOT_READY（未配置 Key / 未同意隐私 / 未授权）/ NO_FIX / TIMEOUT / AUTH / UPSTREAM
status 方法: 额外返回 consent、permission、keyed 与 message，供设置页显示「插件未就绪」的原因
```

要点：

- **输入由插件自己采集**（它自己持有定位权限与 WiFi 权限），主 App 不传 WiFi/基站，因此主 App 完全不需要新增 `ACCESS_WIFI_STATE` / `NEARBY_WIFI_DEVICES`。
- 坐标一律由插件转成 WGS-84 后返回，主 App 只信任 `coord == "wgs84"`。
- 失败也必须返回合法 Bundle，主 App 静默降级。

## 4. 安全模型

| 项 | 做法 |
| --- | --- |
| 插件发现 | `PackageManager.resolveContentProvider(authority, 0)`；主 App 已声明 `QUERY_ALL_PACKAGES`，无需额外 `<queries>` |
| 签名绑定 | 用户首次在设置页选中插件时，记录插件签名证书 SHA-256；之后每次调用前比对，不一致则拒绝并提示重选 |
| 定向调用 | `ContentResolver.call(uri, "locate", null, arg)`，显式包名 `setPackage()` 防劫持 |
| 插件侧校验 | 可选：`Binder.getCallingUid()` 反查包名，仅接受主 App |

## 5. 主 App 侧改动

| 改动点 | 文件 | 内容 |
| --- | --- | --- |
| 插件客户端 | 新增 `tool/LocationPluginClient.kt` | `availablePlugins()`：扫描 authority 返回包名/标签/SHA-256；`locate()`：校验包名与签名 → `call()` → 解析 Bundle；`status()` 供设置页显示就绪原因 |
| 接入刷新链路 | `tool/PermissionDeviceTools.kt` | 新增 `pluginLocation()`；`captureLocation` 在系统 provider 全部失败后调用；`refreshLocationCache` 在系统链路超时/无 provider 时调用 |
| 写缓存入口 | `tool/PermissionDeviceTools.kt` | 复用原 `saveCachedLocation`，插件点以 `plugin:<provider>` 作为 provider 写入 |
| 设置项 | `data/SettingsRepository.kt` | `locationPluginPackage`、`locationPluginSignature` + `setLocationPlugin(pkg, sig)` |
| 设置 UI | `ui/SettingsAiSections.kt` | 定位区块加「定位源插件」：已装列表 / 启用 / 停用 / 打开插件 / 签名不一致提示 / 插件实时状态（`status()` 走 IO 线程） |
| 通知文案 | `service/LocationService.kt` | `describe()` 对 `plugin:` 前缀的点显示「插件定位已更新」 |

`LocationService` 的刷新预算（45 秒）不变；插件调用单独限制 5 秒。

### 5.1 通过扩展安装（`runtime: "apk"`）

扩展仍是分发层：`clickey-ext.json` 里写 `runtime: "apk"`（可选 `apkPackage`、`apkAuthority`），扩展包内放插件 APK。`CliExtensionPackageManager.registerInstalled` 识别该 runtime 后交给 `cli/ApkInstaller.kt`：

- `PackageInstaller` 提交 `MODE_FULL_INSTALL` 会话，结果经 `ApkInstallReceiver` 广播回来；
- 需要 `REQUEST_INSTALL_PACKAGES`，用户在系统设置里允许一次「安装未知应用」，系统弹窗确认不可省略；
- 记录 `ExtensionEntity(alias, "apk", 包名)`，`/ext list` 与扩展列表可见，`isAiCapable` 天然排除该类型，不会混进 AI 来源。

## 6. 插件侧实现要点

- `PluginActivity`：隐私说明（读取定位、外发高德服务器、可随时关闭）+「同意并继续」→ 请求 `ACCESS_FINE_LOCATION`；同意状态与 Key 都写在插件自身 SharedPreferences。
- `AmapEngine`：`AMapLocationClient.updatePrivacyShow/updatePrivacyAgree` → `setApiKey(userKey)` → `AMapLocationClientOption(Hight_Accuracy, onceLocation, onceLocationLatest)` → `startLocation()`，用 `CountDownLatch` 等 `timeoutMs`。
- **`updatePrivacyShow/updatePrivacyAgree` 属于插件内的 SDK，因此就在插件侧调用**，与主 App 的隐私开关互不影响。
- 返回前按 `AMapLocation.getCoordType()` 判断：GCJ-02 一律经 `Wgs84.fromGcj02` 转 WGS-84；`getErrorCode() != 0` 时按 12→`AUTH`、13/14→`NO_FIX`、其余→`UPSTREAM` 映射，并把原始错误码写进 message。
- 未配置 Key → `NOT_READY`，主 App 静默降级；超时宁早返回 `TIMEOUT` 也不拖住调用方。

## 7. 里程碑

| 阶段 | 内容 | 状态 |
| --- | --- | --- |
| M1 | 插件模块骨架 + Provider + 隐私/权限页 | 完成 |
| M2 | 主 App 客户端 + 设置项 + 降级 + 端到端验证 | 完成 |
| M3 | 插件内接高德 SDK（`AmapEngine`）+ Key 在插件内配置 | 完成，待填 Key 后实测 |

Key 申请时选「Android 平台」，PackageName 填 `com.clickey.locationplugin`，安全码 SHA1 用插件签名证书的 SHA1（debug 包为本机 `~/.android/debug.keystore`）。

## 8. 风险

1. **双份授权**：插件要自己申请定位权限，用户会看到两次授权，设置页必须明确引导。
2. **进程拉起延迟**：首次 `call()` 需启动插件进程，可能 1–2 秒；预算内可接受，冷启动慢时降级。
3. **插件被冻结**：国产 ROM 可能限制后台，`call()` 失败即降级，不重试轰炸。
4. **坐标基准**：必须插件侧转 WGS-84，否则与 `location.get` 相差数百米。
5. **签名变更**：插件升级若换签名，主 App 需重新确认；用「签名不匹配 → 提示重选」而不是静默失效。
6. **合规**：隐私说明需写清「读取位置并发送给第三方定位服务」，并随插件一起展示。

## 9. 验收

1. 未安装插件：行为与现在一致（无新定位时显示缓存时间与年龄）。
2. 安装插件但未同意隐私/未授权：App 提示「插件未就绪」，链路静默降级。
3. 完成插件设置后：室内刷新得到「定位已更新 · HH:mm」，`clickey_location_cache.xml` 的 `time` 前进。
4. 卸载插件：App 自动回落到系统链路，设置页显示「插件未安装」。
5. 篡改签名（换装同名不同签名包）：调用被拒绝并提示重选。
