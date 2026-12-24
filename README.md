# ClicKey Launcher

**English** | [简体中文](README.zh-CN.md)

## Pushing interaction down to its simplest form

When I first came across small-screen phones with a full physical keyboard, I kept wondering: if a phone could
avoid deep menu hierarchies and let you reach information and enter content by the shortest path, you would also
be spared from being distracted by the prompts along the way — no jumping to another screen just to spend more
screen time.

I strongly agree with the Minimal OS philosophy. But I also kept asking whether simplifying too much would make
everyday life inconvenient, and whether there might be a way for AI to step in more naturally and less intrusively,
without adding to the screen time.

That is where the idea for ClicKey came from:

It is a home-screen replacement for small-screen Android phones with a physical keyboard, developed on the
Unihertz Titan 2 Elite. Written in Kotlin + Jetpack Compose, it turns "launcher + built-in keyboard + AI assistant +
device tools" into a launcher you can drive without the touchscreen.

- Inspired by BBkey and Minimal OS, with a different take on the CLI layer
- No third-party account system: all configuration stays on the device (DataStore) and is never uploaded

## Features

- **Home screen**: app list, favorites, weather and date, adjustable font scale and keyboard row height for keyboard phones
- **Built-in English keyboard and rich CLI operations**: a simple full keyboard for devices without one, with long-press shortcuts for symbols, forming a rich set of CLI combinations
- **Custom personal modules**: a deliberately simplified todo list and calendar, so everyday use stays simple
- **AI assistant**: works with OpenClaw or a local CLI runtime; sessions, reminders and voice input; the model can call the device tools below
- **Device tools**: device status/health, contact creation, SMS search and send, location, photo and video capture, notification actions, system notifications, photo library, personal modules
- **Notification forwarding**: forward system notifications to the AI assistant, per session
- **Voice input**: speech through the digital-assistant service, handed to the AI assistant; on Unihertz Titan 2 the side PTT key is supported for quick voice capture
- **Location cache**: a foreground service refreshes the location periodically and stores it locally, so tools can read it directly
- **CLI extensions**: external capabilities installed as extension packages (`runtime: "node"` / `"apk"`), which the AI can create and call

## Build

Requires JDK 17 and the Android SDK (`sdk.dir` in `local.properties`). minSdk 26, targetSdk 35.

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds carry the `.debug` suffix (`com.clickey.launcher.debug`) and can be installed alongside a release build.

## Permissions and privacy

Permissions are requested as needed. Each of them can be limited to on-device use or exposed to the AI, and can be
revoked in the system settings at any time:

- Location: used by the `location.get` tool and the location cache; with the persistent notification enabled, location is refreshed in the background
- Camera and microphone: photo/video capture and voice input
- Contacts and SMS: read and written only when an AI tool is invoked
- Notification access: forwarding notifications to the AI assistant

Location is cached on the device only, and is sent to the AI service you configured as part of tool results.
None of this data is sent to the project author or any other third party.

## Location plugin

In mainland China, when GMS-based network location is unavailable, you can install a location plugin that follows
this app's contract. The AMap implementation ships as a standalone plugin APK that this app calls across apps:

- Plugin repository: `clickey-location-plugin` (`com.clickey.locationplugin`)
- Contract and design notes: [docs/location-plugin-apk.md](docs/location-plugin-apk.md)

Set the plugin's location permission to "Allow all the time", otherwise the system blocks Wi-Fi scanning while the
plugin runs in the background and network positioning falls back to stale results.

## Project layout

```
app/                application
  src/main/java/com/clickey/launcher/
    ui/             Compose UI (home screen, settings, drawer)
    assistant/      AI assistant and sessions
    cli/            extension packages, installation, runtime
    openclaw/       OpenClaw client and protocol
    service/        foreground services (location, notification listener, timers)
    tool/           device-capability tools
    data/           DataStore, Room, system data sources
docs/               design and contract documents
design/             design scripts such as app icons
```

## License

Source code in this repository is released under the MIT license, see [LICENSE](LICENSE).

Third-party components keep their own licenses and are **not** covered by MIT. The in-app
"Settings → System & permissions → Open source licenses" entry lists them.
