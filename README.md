# 红包手速领取器 (Red Packet Reminder)

微信红包**毫秒级**自动领取 Android 应用，由原「红包提醒」升级而来：

- `NotificationListenerService` 监听微信红包通知，**通知到达瞬间**用 `contentIntent` 秒跳进聊天页
- `AccessibilityService` 监听微信窗口/内容变化（`notificationTimeout=0`），发现「开 / 领取」按钮**在当前回调线程直接点击**，0 ms 延迟无 Handler 调度开销；必要时用 `dispatchGesture` 兜底
- 可配置点击延迟（默认 0 ms）、通知秒跳、响铃提醒与触发计数
- 前台守护服务 + `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` 开机自启，重启后自动恢复
- 一键申请电池优化白名单，支持后台常驻
- 抢红包链路全离线本地闭环：检测/点击只依赖系统本地事件、零网络请求，CPU 用 `WakeLock` 防止休眠拖慢，网络波动时由 `NetworkCallback` 立即重武装守护
- 新版本自动更新：独立后台线程异步检查（1.5s/3s 超时，6 小时节流），modern / legacy / sound 分别读 `version.json`、`version-legacy.json`、`version-sound.json`；离线/弱网静默忽略，不参与红包链路
- 内置 0.24s 简短提示音 `res/raw/rp_alert.wav`（渠道 `red_packet_alert_v2`）；速点版在 App 统计行显示真机本地点击耗时（最快 / 最近毫秒）
- 自检诊断：`Diag.kt` + 测试联通页「刷新自检诊断」，精确显示包名、通知使用权是否授予(组件精确匹配)、监听服务是否连接、本应用通知开关、无障碍状态与已读微信通知数；监听连接及每条微信通知可弹轻量系统提示（可在测试页关闭）
- 领取结果系统提示：`GrabReporter.kt` 在点击「开/领取」后识别金额与结果，成功提示「有红包已领取，本次 ¥X.XX，总钱数 ¥Y.YY，耗时 Z ms」，失败提示「领取失败（原因），耗时 Z ms」；金额累计存本机
- 联通自测：主界面最底部「测试联通」进入 `ConnectivityTestActivity`，可管理单聊/群聊会话、向微信发测试消息并实时查看各群聊/单聊通知回显（`LiveLog.kt`，仅本机）
- 不读取聊天记录、不上传任何数据；`INTERNET`/`REQUEST_INSTALL_PACKAGES` 仅用于更新

> 自动抢红包违反微信用户协议，存在封号风险，请自行评估后使用。

## 获取 APK（无需本地装 Android Studio）

CI 构建后会把两个 APK 推到 `apk` 分支：

- Android 13+（v2.2，targetSdk 34）：https://github.com/K-dji/red-packet-reminder/raw/apk/red-packet-reminder-v2.2.apk
- Android 6~12（v2.2-legacy，minSdk 23 / targetSdk 27，独立包名 `com.kb.redpacket.legacy` 可与新版共存，名称「红包手速领取器·兼容版」）：https://github.com/K-dji/red-packet-reminder/raw/apk/red-packet-reminder-v2.2-legacy.apk
- 纯音效提醒版（v2.2-sound，包名 `com.kb.redpacket.sound`，内置 0.24s 简短提示音 + 震动，无无障碍/无自动跳转/无自动点击，Android 6+）：https://github.com/K-dji/red-packet-reminder/raw/apk/red-packet-reminder-v2.2-sound.apk

固定链接（始终指向最新版本）：
https://github.com/K-dji/red-packet-reminder/raw/apk/red-packet-reminder.apk

也可在 **Actions → Build APK** 查看构建记录。

## 手机端配置（4 步）

1. 打开 App，点 **「① 开启通知使用权」**，在系统列表里勾选「红包手速领取器」（授权后回到 App 会自动重绑监听，无需杀进程重开）
2. 点 **「② 开启自动领取」**，在系统无障碍列表里开启「红包手速领取器」
3. Android 13 及以上再点 **「③ 允许弹出通知」**
4. 打开 **「极速自动领取」** 开关，点击延迟保持 `0 ms` 即为毫秒级
5. 点 **「⑤ 允许后台运行」** 加入电池优化白名单；国产 ROM 另需允许「自启动」与「后台弹出界面」
6. 开机自启已内置，手机重启后系统会自动重新绑定无障碍与通知监听，并拉起守护服务

## 提速要点

- 无障碍服务的 `notificationTimeout` 设为 `0`，事件到达即处理
- 0 ms 延迟时点击在 `onAccessibilityEvent` 回调线程同步执行
- 搜索到最高优先级的「开」按钮立即提前终止遍历
- 通知秒跳与窗口点击双通道并行，并用时间戳去重避免重复跳转
- 国产 ROM 需关闭电池优化、允许自启动与后台运行，否则服务会被系统杀掉

## 项目结构

```
app/src/main/java/com/kb/redpacket/
├── MainActivity.kt              # 权限引导 + 极速开关/延迟设置
├── RedPacketListenerService.kt  # 通知监听 + 秒跳聊天页 + 兜底响铃
├── RedPacketGrabService.kt      # 无障碍识别红包气泡/「开」按钮并点击
├── AlertSender.kt               # 全屏/响铃/震动提醒发送
├── KeepAliveService.kt          # 前台守护服务，保活后台进程
├── BootReceiver.kt              # 开机自启 / 应用更新后拉起守护
├── Updater.kt                   # 新版本异步检查、下载与安装
└── Prefs.kt                     # 设置存储 + 跨服务跳转去重
app/src/main/res/xml/accessibility_config.xml  # 无障碍事件配置
```

## v2.2.5：电脑 ADB 命令通道（检测红包 / 触发领取）与群聊修复

USB 调试连接后，电脑端可直接用 `am broadcast` 让 App 返回结果（`am broadcast` 的 `data="..."` 即命令输出，logcat 标签 `KbCmd` 同步打印）：

```bash
# 包名：modern com.kb.redpacket / legacy com.kb.redpacket.legacy / sound com.kb.redpacket.sound
# 环境与统计：listener connected a11y overlay auto received reds lastAt lastText grab total lastMs result …
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.STATUS
# 最近一条微信通知：at=23:30:01.123 red=1 from=群名 text=李四: [微信红包] 恭喜发财
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.LAST
# 最近一条红包通知
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.RED
# 开关自动领取
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.AUTO --ez on true
# 立即扫描当前微信窗口并点击（红包气泡→开），8 秒内自动继续点开红包页的「开」
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.CLAIM
# 模拟一条微信通知（不依赖真的有人发；加 --ez alert true 触发响铃）
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.FAKE --es from 群名 --es text "[微信红包] 恭喜发财"
# 动作轨迹 / 清空
adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver -a com.kb.redpacket.CMD.TRACE
```

- Windows 电脑脚本：`packet/rp-cmd.ps1` + `packet/rp.cmd`，放同一目录：`rp.cmd status | watch | last | red | claim | auto on | auto off | open | fake "发送人" "内容" | trace`，兼容版加 `-Variant legacy`，`watch` 每 0.5 秒轮询并在识别到红包时红字打印「检测到红包！」。`fake` 通过 Base64 传中文，避免命令行乱码。
- 命令通道在「测试联通」页新增开关「允许电脑 ADB 命令通道（调试）」，默认开启；关闭后所有命令返回 `error=cmd_disabled`。
- 群聊修复：多条红包气泡同优先级时，`Collector.offer` 改为取屏幕 `y` 最大（最下方、最新）的气泡，避免群聊里点到上方已领过的旧红包。
- 通知识别补充 `EXTRA_SUB_TEXT`、`EXTRA_TEXT_LINES`，兼容合并/折叠通知；`LAST/RED/STATUS` 均记录毫秒时间戳。
- 群聊限制：群被设为「消息免打扰」或「折叠该群聊」时微信不发出状态栏通知，后台无法检测（无障碍也收不到）；窗口打开着该群时，普通窗口事件仍可扫描到底部最新红包气泡。群聊与单聊共用同一识别/点击/结果确认链路，无法在本环境用真机保证 100% 成功。

## v2.2.4 修复（秒跳/自动领取）

- **Android 14+ BAL**：`targetSdk 34` 发送 `PendingIntent` 默认不再继承后台启动权限，`contentIntent.send()` 会被系统静默拦截（Logcat: `Background activity launch blocked!`）。新增 `Launcher.kt`：API 34+ 使用 `ActivityOptions.setPendingIntentBackgroundActivityStartMode(MODE_BACKGROUND_ACTIVITY_START_ALLOWED)` 再 `send(...)`。
- **后台弹出界面权限**：声明 `SYSTEM_ALERT_WINDOW`（不绘制任何悬浮窗，仅满足 BAL 豁免），主页新增「允许后台弹出界面」按钮（小米优先跳「后台弹出界面」权限页，其他机型跳「显示在其他应用上层」）；诊断新增 ⑧ 项，未授权时主页状态明确提示。
- **手势兜底修复**：`accessibility_config.xml` 补 `canPerformGestures="true"`，节点 `ACTION_CLICK` 失败时 `dispatchGesture` 才能真正生效。
- **领完自动返回**：成功/失败/超时确认后自动连按返回离开微信回到原界面（开关「领完自动返回原界面」默认开启）。
- **动作轨迹**：`Trace.kt` 内存记录最近 40 条自动领取动作（红包通知→条件判断→contentIntent 发送结果→命中节点→耗时→结果页→返回），显示在测试联通页诊断下方，便于定位断在哪一步。
- 说明：Android 不允许在纯后台点击别的 App 的界面，领取红包必须让微信聊天/红包页短暂显示后点到「开」；本版把显示时间压到最短并在领完自动退回。

## v2.2.3 修复

- 授权通知使用权后回到 App 自动 `requestRebind` 重绑监听服务，不再需要杀进程重开才显示已连接
- 修复未开启自动领取 / 未真正跳转时，3.2 秒后仍弹「领取失败」的误报
- 修复无障碍通道已秒跳后，通知监听通道 `tryClaimJump` 去重失败仍回退响铃的问题
- 修复 `MainActivity.isAccessibilityEnabled()` 用 `contains(packageName)` 导致新版把兼容版无障碍误判为已开启（改为精确组件匹配）
- 金额识别收紧：无货币符号时要求整段为 `x.xx` 金额，避免「版本 2.2.2」等数字被解析成金额而误判领取成功；成功文案移除易与聊天气泡混淆的「已领取」
- 联通自检逐条提示改用独立的静默低优先级渠道（`red_packet_conn_hint`），不再响铃；测试联通页顶部状态每秒刷新，LiveLog 写入加同步
- 纯音效版自检诊断不再显示无障碍项，守护通知文案按版本区分

## 免责声明

本应用仅供个人技术研究与自用。自动抢红包类工具违反微信用户协议且可能导致账号受限或封禁，使用者需自行承担风险。
