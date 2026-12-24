# Titan 2 Elite 按键体系与 ClicKey 键位（2026-12-19 结项总结）

用途：后续处理 Titan 2 Elite 的按键/快捷键/对讲键位需求时，只看这一份。
写法约定：**A=官方手册原文确认；B=真机文件确认；C=基于 A/B 的推论（未实机验证）；D=仍未知**。

## 一、A 段：官方手册原文（Titan 2 Elite User Manual V1.0 202605，112 页）
来源原件：memory/reference/Titan_2_Elite_User_Manual_V1.0_202605.pdf（FCC 存档 ID 9340428，SHA-256 f6f21f2e…）

A1. **Fn 出厂默认就是 Magic key**；Sym 默认符号键；两者可互换，也可改成 Shift / Alt / Back / Ctrl 等。
    路径：Settings > Shortcut keys > Sym / Fn Key。
A2. **Magic 的用法**：按住 Fn（或红键）+ 同时按某个字母键 = 触发该字母键被分配的快捷功能
    （进入应用 / 直接呼叫联系人 / 直接发消息 / 打开 widget）。
A3. **Magic 生效两个前提**：
    ① 必须先在 Settings > Shortcut keys > letter keys 给字母键分配功能，没分配则毫无反应；
    ② 必须在**非编辑界面**（待机桌面或 App 界面）；在输入框里按无效。
    手册两处原文分别强调 "non-editing interface" 与 "except the editing interface"。
A4. **红键（Programmable Key / Func 1）**可设成 Symbol / Media / Ctrl / Alt / Shift / Home / Back / Tab / Magic；
    每颗键有**短按 / 长按 / 双击**三种手势，每种可指派一个动作或应用。
    路径：Settings > Shortcut keys > Func 1 > Shortcut settings。
A5. **PTT（对讲）**：Settings > Shortcut keys 里 "Choose PTT app" 把对讲 App 设为默认，红键即成对讲键。
A6. **Space 键**：非编辑界面双击可接听 / 挂断 / 拍照 / 回桌面。
A7. **Back / Home / Recent** 三个系统键可改成输入 0 / 句点 / 逗号（社区「巨硬模式」底排选字靠这个）。
A8. **设置入口全集**：Settings > Shortcut keys > { Func 1 key | Sym / Fn Key | letter keys | Space key | PTT key }。
    本机（Elite）这个界面是独立应用 **com.agui.shortcutsettings**，无桌面图标，
    入口 Activity **com.agui.shortcutsettings/.ui.EntryAppActivity**（设置里搜得到但点进去会跳错页面，用 adb am start 直接开）。
A9. 相机预览界面下按红键固定拍照/录像，与系统设置无关。

## 二、B 段：真机文件确认（TitanKey.kl / TitanKey.kcm，主人 2026-12-19 20:51 从手机 pull）
原件：memory/reference/TitanKey.kl（a72 KeyLayout）、memory/reference/TitanKey.kcm

B1. **键码表（a72 KeyLayout）**：
    ROW1: 16 Q  17 W  18 E  19 R  20 T  21 Y  22 U  23 I  24 O  25 P
    ROW2: 30 A  31 S  32 D  33 F  34 G  35 H  36 J  37 K  38 L  14 DEL
    ROW3: 56 ALT_LEFT  44 Z  45 X  46 C  47 V  48 B  49 N  50 M  253 AGUI_SYM  28 ENTER
    ROW4: 42 SHIFT_LEFT  158 BACK  102 HOME  57 SPACE  580 APP_SWITCH  251 FUNC3  54 SHIFT_RIGHT
B2. **这张表里没有任何「Fn + 某键 → 另一个 keycode」的组合条目**，也没有 Fn 的修饰态映射。
    → Elite 的 Fn 组合**不是键盘布局预置的 keycode 替换**（与 Titan 2 的 TitanKey.kl 形态不同）。
B3. **alt 层 = 手机九键数字 + 符号**（kcm 的 alt 字段）：
    Q=0 W=1 E=2 R=3 S=4 D=5 F=6 Z=7 X=8 C=9（标准九键顺序）；
    A=* B=! G=/ H=: I=- J=# K=' L=" M=. N=, O=+ P=@ T=( U=_ V=? Y=)。
    number 字段与 alt 数字一致，用于数字输入场景。
B4. Titan 2 那份同名文件里 Sym+字母=数字、Sym+Back=Home 等组合是**旧机形态**，别套到 Elite 上。

## 三、C 段：推论（未实机验证）
C1. 由 B2 + A2/A3 推得：**Magic 语义由 AGUI 服务（com.agui.shortcutsettings 一侧）在按键分发时软件层拦截**，
    在输入法之前消费；因此第三方 launcher **收不到 Fn+字母组合**，只能收到孤立的 Fn 按键事件。
C2. 由键名推得：**Fn = keycode 251（FUNC3）**，**Sym = 253（AGUI_SYM）**，Alt = 56。
    依据是键名语义 + 手册「Sym / Fn 可互换」；未在设置里互换实机验证过。
C3. 由此推得：要自己接管 Fn+字母，**不要把 Fn 设成 Magic Key**（设成 Ctrl / Alt 等普通修饰键则可自行处理）。

## 四、D 段：仍未知
D1. Magic 触发的是字母键的**短按动作还是长按动作**，手册没写清。
D2. AGUI 服务拦截 Magic 的确切位置（系统服务？输入法的 IME 回调？）未在代码层验证。
D3. Fn 与 Sym 在设置里互换后的实际键码分配未验证。
D4. Unihertz 官方只有 Titan 2 的两篇键盘教程，**没有 Titan 2 Elite 版**；官方 36 页手册是最细的一份。

## 五、对 ClicKey（自建 launcher）的行动项
E1. **按住即对讲 / momentary 动作**：自行监听 keycode 251（FUNC3）的 down / up 最可控，不依赖 AGUI、也不受非编辑界面限制。
E2. 另一条路：红键设成 PTT + "Choose PTT app"，监听系统受保护广播 android.intent.action.PTT.down / PTT.up
    （第三方无法伪造，只能真按物理键触发）。
E3. 调试按键流：adb shell getevent -lt 或 dumpsys input，直接对照 B1 键码表。
E4. 网关侧配合已通：device.openApp（packageName + url）可在他手机 Chrome 直接打开指定链接，
    需要时用 `openclaw nodes invoke --node <id> --command device.openApp --params '{...}'`。

## 六、文件清单
- memory/reference/Titan_2_Elite_User_Manual_V1.0_202605.pdf —— 官方手册原件（112 页）
- memory/reference/TitanKey.kl / TitanKey.kcm —— 真机键位表
- memory/reference/titan2elite-manual-magic-key.md —— 手册原文摘录（A 段出处）
- memory/reference/titan2elite-keylayout-analysis.md —— 键码分析（B 段出处）
- memory/reference/unihertz-titan-shortcut-keys.md —— 官方博客 + 社区 + 二手键位表（含 Titan 2 旧形态）
- memory/reference/titan-2-elite-keyboard-折腾记.md —— luy.li《Titan 2 Elite 键盘折腾记》全文
