# 定位扩展桥接方案（方案 2）

> 状态：待实施。本文只描述改动清单与协议，尚未落代码。

## 1. 背景

本机（Unihertz Titan 2 / Android 16）的系统定位链路存在两个硬伤：

| provider | 依赖 | 现状 |
| --- | --- | --- |
| GPS | 本地卫星解算 | 室内无视野，30 秒窗口内也不出点 |
| network | GMS `NetworkLocationService` → Google 定位后端 | 国内网络不可达（`ping www.google.com` 100% 丢包），注册请求能被 provider 接单但永远不回点 |
| passive | 其他应用定位时搭便车 | 前两者都不出点，它也没有输入 |

实测结论：`network provider` 的 `service:` 已变成我们的 `ProviderRequest[@0, WorkSource{10238 …}]`，说明注册正常；但 8 秒、30 秒窗口内均零交付。缓存因此长期停在旧时间，通知显示「无新定位 · 缓存 08:17（8 小时前）」。

目标是引入国内可用的网络定位源（高德/百度），**并以扩展（插件）形式提供**，使更换供应商无需改 App。

## 2. 为什么不能纯扩展实现

| 障碍 | 依据 |
| --- | --- |
| 扩展拿不到 Wi-Fi/基站信息 | 扩展是本地进程，App 没有把 `WifiManager`/`TelephonyManager` 暴露给扩展的桥接（`CliEngine.kt` 的 `execute` → `runExtension` → `packageManager.execute`） |
| 扩展不能新增 `location.get` 类命令 | 扩展只能返回 `CliToolCall`，由 `registry.call()` 分派到既有命令；`location.get` 定义在 `CapabilityPermissions.kt` 与 `PermissionDeviceTools.kt` |
| 无位置类入口字段 | `CliExtManifest` 只有 `aiEntry/visionEntry/transcribeEntry/imageEntry/videoEntry/searchEntry` |

网络定位的本质是把「当前 Wi-Fi BSSID 列表 + 基站 CellID」发给供应商服务器换坐标。缺少设备侧输入，换成扩展也只是空转。

因此采用**半扩展**：App 负责读设备输入与写缓存，扩展只负责「输入 → 供应商接口 → 坐标」这一段。

## 3. 目标形态

```
LocationService.refreshOnce()
  └─ PermissionDeviceTools.refreshLocationCache(timeoutMs = 45s)
       ├─ network（3s） / gps（剩余约 30-35s） / passive（2s）   ← 现有链路保持不变
       └─ 若以上都没有新点：
            ├─ RadioSnapshot.readWifiScan() + readCells()        ← 新增
            ├─ ExtensionInstanceManager.request(alias, "/locate") ← 已有能力
            ├─ 解析 {"ok":true,"lat":..,"lon":..,"accuracy":..,"coord":"wgs84"}
            └─ saveExternalFix(...) → saveCachedLocation(...)     ← 复用唯一写入口
```

关键点：写缓存仍只有一条路径，缓存格式（`clickey_location_cache.xml`）一字不改，因此 `location.get`、通知文案、时效过滤全部自动复用。

## 4. 协议草案

### App → 扩展

```
POST http://127.0.0.1:{servicePort}/locate
Content-Type: application/json

{
  "v": 1,
  "ts": 1700000000000,
  "want": "coarse",
  "wifi": {
    "bssid": "aa:bb:cc:dd:ee:ff",
    "ssid": "office",
    "rssi": -55,
    "scan": [
      { "bssid": "aa:bb:cc:dd:ee:01", "rssi": -70 },
      { "bssid": "aa:bb:cc:dd:ee:02", "rssi": -82 }
    ]
  },
  "cells": [
    { "type": "lte", "mcc": "460", "mnc": "00", "lac": 123, "cid": 456, "rssi": -90 }
  ]
}
```

### 扩展 → App

成功：

```json
{
  "ok": true,
  "lat": 31.2304,
  "lon": 121.4737,
  "accuracy": 80,
  "provider": "amap",
  "source": "wifi",
  "coord": "wgs84",
  "ts": 1700000000123
}
```

失败：

```json
{ "ok": false, "err": "NO_MATCH", "message": "no wifi match" }
```

`err` 取值约定：`NO_MATCH` / `AUTH`（key 无效）/ `RATE_LIMITED` / `BAD_REQUEST` / `UPSTREAM`。App 侧对一切失败统一下降级，不向用户报错。

**坐标基准必须统一为 WGS-84**：高德返回 GCJ-02、百度返回 BD-09，与 `Location`（WGS-84）混用会产生数百米偏移。转换责任放在扩展侧，App 只信任 `coord == "wgs84"` 的返回。

## 5. 改动清单

### A 扩展侧（几乎无代码）

| 改动点 | 文件:行 | 做什么 | 为什么 |
| --- | --- | --- | --- |
| 定位扩展声明 | `cli/CliExtensionPackage.kt:1236` | manifest 写 `serviceEntry`（含 `{port}` 占位），常驻进程，实现 `POST /locate` | 复用既有后台服务通道，无需新入口字段 |
| 骨架复用 | `cli/CliExtensionPackage.kt:169-193` | 用现有「后台 HTTP Node」模板作骨架，识别 `CLICKEY_PORT` | 模板已处理端口注入与后台标识 |
| 适配表（可选） | `cli/CliAdapterCatalog.kt:21-99` | 仅当希望扩展包不带 manifest 也能声明服务入口时，给 `CliAdapterSpec` 加 `serviceEntry`；否则不改 | 当前适配表只合并 `aiEntry` 等字段 |

扩展进程的输入只有 argv 与环境变量（`CLICKEY_ARGS`、`CLICKEY_CAPABILITIES`、`PORT/HOST/CLICKEY_SERVICE_URL`），没有 stdin；输出走 stdout。常驻形态下与 App 的通信走 `ExtensionInstanceManager.request()` 的 127.0.0.1 HTTP 请求，**不需要动 `ext.request` 或设备命令注册表**。

### B App 侧读取设备输入（全新代码）

| 改动点 | 文件:行 | 做什么 | 为什么 |
| --- | --- | --- | --- |
| 权限声明 | `app/src/main/AndroidManifest.xml:5-32` | 加 `ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE`（`maxSdkVersion=32`）、`NEARBY_WIFI_DEVICES`（`usesPermissionFlags="neverForLocation"`） | 读 BSSID 与触发扫描必需 |
| 读取器 | 新文件 `tool/RadioSnapshot.kt` | `readWifiScan()`：`startScan` + `getScanResults`，去重取最强若干条；`readCells()`：`TelephonyManager.allCellInfo` 映射为协议里的 cells | 全仓库 `WifiManager`/`ScanResult`/`allCellInfo` 零命中 |
| 权限判定 | 不并入 `CapabilityPermissions.kt:154-160` | 另写独立判断函数 | 并入会改变 `hasSystemGrant` 语义与设置页「定位」授权态显示 |

注意 `readCells()` 依赖 `READ_PHONE_STATE`（manifest 已声明），`allCellInfo` 在 Android 12+ 还需定位权限开启，否则返回空列表。

### C App 侧调用扩展并复用缓存

| 改动点 | 文件:行 | 做什么 | 为什么 |
| --- | --- | --- | --- |
| 开放写入口 | `tool/PermissionDeviceTools.kt:548-565` | `saveCachedLocation` 改 `internal`；新增 `saveExternalFix(context, lat, lon, accuracy, timeMs, provider)`，内部构造 `Location` 后调用它 | 缓存格式与读取逻辑完全复用 |
| 回退分支 | `tool/PermissionDeviceTools.kt:594-631` | 系统 provider 取不到新点时，才构造 `RadioSnapshot` 并调用扩展；成功则 `saveExternalFix` 并返回该点 | 保证原链路优先，扩展只做兜底 |
| 解析外壳 | `cli/ExtensionInstanceManager.kt:453-459` | `request()` 返回 `"HTTP 200 <url>\n{body}"`，需剥第一行再解析 JSON；失败返回中文串而非 JSON，用 `startsWith("HTTP ")` 判定是否可解析 | 返回非结构化，必须容错 |
| 实例保活 | `service/LocationService.kt:98-104` | 刷新前 `if (!im.get(alias).isActive) im.start(alias)`，并要求扩展 `backgroundAllowed = true`、`servicePort` 固定非 0 | `request` 对未运行实例直接返回错误 |

### D 权限、设置与文案

| 改动点 | 文件:行 | 做什么 | 为什么 |
| --- | --- | --- | --- |
| 设置项 | `data/SettingsRepository.kt` | 新增 `locationSourceExtension: String = ""`，空串表示不启用 | 用户可关、可切换供应商 |
| 设置 UI | `ui/SettingsAiSections.kt:1315-1346` | 定位区块加「定位来源扩展」选择行；未安装、未开后台、未运行给降级提示 | 避免静默失效 |
| 通知文案 | `service/LocationService.kt:111-120` | `describe()` 增加「扩展定位」措辞，仍按 `fix.time` 判断新旧 | 防止成功却显示「无新定位」 |

`AiCapability.LOCATION` 不需要改动：App 内部调用不经过能力校验，`exposedCapabilitiesForExtension` 产出的只是给扩展的提示字符串。

## 6. 风险与坑

1. **坐标基准**：GCJ-02/BD-09 直接写入会让 `location.get` 偏移数百米。必须由扩展转 WGS-84 并在响应里声明 `coord`。
2. **Wi-Fi 扫描节流**：前台约 4 次/2 分钟，后台几乎不可用；Android 9+ 未开启定位时 `getScanResults()` 为空。拿不到 BSSID 时只剩 CellID，精度退化到公里级。
3. **权限拒绝**：`refreshLocationCache` 在无 COARSE/FINE 时直接返回 null，扩展链路需同样前置判空，避免白跑。
4. **扩展不可用**：未安装、未开后台、启动失败、无 key、配额超限，全部静默回落到原 GMS/GPS 链路。
5. **超时隔离**：扩展请求单独给 3–5 秒，不要落进 `runProcess` 的默认超时，否则吃掉后台刷新的 45 秒预算。
6. **时间戳**：扩展回填的未来时间会被 `isFreshFix`（要求 `ageMs >= 0`）判无效，写入前 `coerceAtMost(now)`。
7. **隐私与计费**：Wi-Fi 扫描结果属于位置数据；第三方接口需 key 与配额，必须可关闭。

## 7. 验收步骤

1. 未安装扩展时：行为与现在完全一致，通知仍显示缓存时间与年龄。
2. 安装扩展、开启后台、配置 key 后：室内刷新应得到「定位已更新 · HH:mm」。
3. `adb shell dumpsys location` 中应能看到扩展坐落的 provider 为 `extension`（或实际写入值），且 `clickey_location_cache.xml` 的 `time` 随之前进。
4. 关闭定位权限后：扩展链路不发起请求。
5. 关闭 Wi-Fi 且无基站信息时：扩展返回 `NO_MATCH`，App 静默降级。

## 8. 规模自评

A 小、B 中、C 中、D 小。主要工作量集中在 B 的读取模块与 C 的降级编排；扩展侧只是一个 HTTP 服务。
