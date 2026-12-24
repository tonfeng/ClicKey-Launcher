# ClicKey Launcher

面向实体按键小屏安卓机（如 Unihertz Titan 2）的桌面替代品：Kotlin + Jetpack Compose 编写，把「桌面 + 内嵌键盘 + AI 助理 + 设备能力工具」做成一个可以脱离触屏使用的启动器。

- 包名 `com.clickey.launcher`，minSdk 26，targetSdk 35，单模块 `:app`
- 无第三方账号体系，配置全部落在本机（DataStore），不上传云端

## 功能

- **桌面**：应用列表、收藏、天气、日期，可调字号与键盘行高，适配实体键盘机型
- **内嵌键盘**：全键盘输入，支持中文联想与长按符号，可关闭改用系统输入法
- **AI 助理**：接入 OpenClaw 或本地 CLI 运行时，支持会话、提醒、语音便签；模型可调用设备能力工具（见下）
- **设备能力工具**：设备状态/健康、通讯录新增、短信搜索与发送、定位、相机拍照与录像、通知操作、系统通知、相册、个人条目
- **通知转发**：把系统通知按会话转发给 AI 助理，可静音指定会话
- **语音便签**：「Func1」键按住说话，锁屏/熄屏状态随消息一起交给助理
- **定位缓存**：后台前台服务定时刷新定位，写入本地缓存供工具直接读取；支持接入独立的高德定位插件（见下）
- **CLI 扩展**：以扩展包形式安装的外部能力（`runtime: "node"` / `"apk"`），AI 可创建并调用

## 构建

需要 JDK 17 与 Android SDK（`local.properties` 里配置 `sdk.dir`）。

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

debug 变体带 `.debug` 后缀（`com.clickey.launcher.debug`），可与正式包并存。

## 权限与隐私

应用按需申请以下权限，均可在系统设置里随时撤回：

- 定位（含后台）：供 `location.get` 工具与定位缓存使用；取不到新点时会如实显示「无新定位 · 缓存 HH:mm」
- 相机、麦克风：拍照/录像与语音便签
- 通讯录、短信：仅在 AI 工具被调用时读写，不做批量上传
- 通知使用权：用于把通知转发给 AI 助理

定位坐标只在本机缓存，并在 AI 工具被调用时随工具结果发送给用户自己配置的 AI 服务；
不会发送给本项目作者或任何第三方。

## 定位插件

国内网络下系统的 network provider 依赖 Google 后端，室内基本拿不到定位。可以把高德定位能力装成独立插件 APK，
由本应用跨应用调用，Key 与权限都留在插件侧：

- 插件独立仓库：`clickey-location-plugin`（`com.clickey.locationplugin`）
- 契约与设计说明：[docs/location-plugin-apk.md](docs/location-plugin-apk.md)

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

`app/src/main/jniLibs/**` 内的 Node.js 运行时、高德定位 SDK（`com.amap.api:location`）等第三方组件
遵循各自许可，**不在 MIT 许可范围内**；应用内「设置 → 系统与权限 → 开源许可」列出了这些声明。
