# ClicKey Launcher

[English](README.md) | **简体中文**

## 极致简化的功能操作

当第一次看到小屏幕全键盘手机的时候，我就在思考，如果有这样一种手机，可以避免复杂的层级操作，用最快的路径完成信息查看和内容输入，是否可以避免被交互过程中的提示信息干扰，跳转到其他地方消耗更多的 screen time。

当我看到Minimal OS理念的时候，我非常认同，但同时我也在想，如果过度简化功能，是否会和生活带来不便，是否可以有一种方式，让AI能够更自然，更少侵入性的进入，同时不增加对于 screen time 的占用。

所以我产生了ClicKey的创意：

它是一个面向实体按键小屏安卓机的桌面替代品。基于Unihertz Titan 2 Elite进行开发。使用Kotlin + Jetpack Compose 编写，把「桌面 + 内嵌键盘 + AI 助理 + 设备能力工具」做成一个可以脱离触屏使用的启动器。

- 创意灵感来自 BBkey 和 Minimal OS，但是对 CLI 部分给出了全新的理解和解释
- 无第三方账号体系，配置全部落在本机（DataStore），不上传云端

## 功能

- **桌面**：应用列表、收藏、天气、日期，可调字号与键盘行高，适配实体键盘机型
- **内嵌英文键盘和丰富的CLI操作**：对于无键盘机型，提供简易的全键盘输入，支持长按符号快捷操作，形成丰富的CLI组合
- **定制的个人事务模块**：对待办和日历进行定制，大幅简化功能，让使用更简单
- **AI 助理**：接入 OpenClaw 或本地 CLI 运行时，支持会话、提醒、语音输入；模型可调用设备能力工具（见下）
- **设备能力工具**：设备状态/健康、通讯录新增、短信搜索与发送、定位、相机拍照与录像、通知操作、系统通知、相册、个人事务模块
- **通知转发**：把系统通知按会话转发给 AI 助理
- **语音输入**：通过数字助理服务，可直接语音输入并交给 AI 助理处理；对于 Unihertz Titan 2，可以支持侧边 PTT 事件，实现快速语音听取
- **定位缓存**：后台前台服务定时刷新定位，写入本地缓存供工具直接读取
- **CLI 扩展**：以扩展包形式安装的外部能力（`runtime: "node"` / `"apk"`），AI 可创建并调用

## 构建

需要 JDK 17 与 Android SDK（`local.properties` 里配置 `sdk.dir`）。minSdk 26，targetSdk 35。

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

debug 变体带 `.debug` 后缀（`com.clickey.launcher.debug`），可与正式包并存。

## 权限与隐私

应用按需申请以下权限，这些权限均可设置仅用于本机使用或用于 AI 使用，可在系统设置里随时撤回：

- 定位：供 `location.get` 工具与定位缓存使用；开启通知栏驻留后会进行后台定位
- 相机、麦克风：拍照/录像与语音输入
- 通讯录、短信：仅在 AI 工具被调用时读写
- 通知使用权：用于把通知转发给 AI 助理

定位坐标只在本机缓存，并在 AI 工具被调用时随工具结果发送给用户自己配置的 AI 服务；
以上所有数据不会发送给本项目作者或任何第三方。

## 定位插件

本应用支持定位服务。在中国大陆网络下如果无法通过 GMS 获取基于网络的定位，可以安装遵循本应用契约的定位插件，
现已实现把高德定位能力装成独立插件 APK，由本应用跨应用调用：

- 插件独立仓库：`clickey-location-plugin`（`com.clickey.locationplugin`）
- 契约与设计说明：[docs/location-plugin-apk.md](docs/location-plugin-apk.md)

插件安装后需要把它的定位权限设为「始终允许」，否则主桌面在后台调用时系统会拒绝 WiFi 扫描，
网络定位会退化成旧缓存或直接超时。

## 目录结构

```
app/                应用主体
  src/main/java/com/clickey/launcher/
    ui/             Compose 界面（桌面、设置、抽屉）
    assistant/      AI 助理与会话
    cli/            扩展包、安装、运行时
    openclaw/       OpenClaw 客户端与协议
    service/        前台服务（定位、通知监听、定时器）
    tool/           设备能力工具
    data/           DataStore、Room、系统数据源
docs/               设计与契约文档
design/             图标等设计脚本
```

## 许可证

本仓库源代码以 MIT 许可发布，见 [LICENSE](LICENSE)。

第三方组件遵循各自许可，**不在 MIT 许可范围内**；应用内「设置 → 系统与权限 → 开源许可」列出了这些声明。