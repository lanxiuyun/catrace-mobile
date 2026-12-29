# 工作流

## 环境准备（一次性）

| 工具 | 位置（本机） | 说明 |
|---|---|---|
| JDK 17 | `D:\tools\jdk-17` | 编译 + 运行 Gradle |
| Android SDK | `D:\tools\android-sdk` | platform 35、build-tools 35.0.0、platform-tools、emulator、`system-images;android-35;google_apis;x86_64` |
| AVD | `catrace` | Pixel 6 / Android 15，WHPX 加速 |

`local.properties` 由 `.gitignore` 忽略，内容：

```properties
sdk.dir=D\:\\tools\\android-sdk
```

## 日常循环

```powershell
$env:JAVA_HOME = 'D:\tools\jdk-17'
$env:ANDROID_HOME = 'D:\tools\android-sdk'
Set-Location D:\workspace\Catrace-Mobile

# 单测 + 构建 APK
.\scripts\verify.ps1

# 只跑单测
.\gradlew.bat testDebugUnitTest

# 只打 debug 包
.\gradlew.bat assembleDebug
```

产物：`D:\workspace\Catrace-Mobile\app\build\outputs\apk\debug\app-debug.apk`。

## 模拟器 E2E（验收）

脚本：`scripts/e2e.mjs`（Node，无额外依赖）。

```powershell
$env:JAVA_HOME = 'D:\tools\jdk-17'
$env:ANDROID_HOME = 'D:\tools\android-sdk'
node D:\workspace\Catrace-Mobile\scripts\e2e.mjs
```

流程：

1. 启动 `tools/mock-catrace-server.mjs`（端口 26527，令牌 `mock-token`）。
2. 没有运行中的模拟器时，用 `catrace` AVD 无窗口启动并等待开机完成。
3. 安装 debug APK，授予 `POST_NOTIFICATIONS`、`SEND_SMS`，开启通知使用权（`cmd notification allow_listener`）。
4. 通过深链 `catrace://pair?url=http%3A%2F%2F10.0.2.2%3A26527&token=mock-token&name=Mock%20Catrace` 配对并启动服务。
5. 断言 mock 收到 `presence` 事件（屏幕状态）。
6. `adb emu sms send 10086 "…"` 模拟收到短信 → 断言 mock 收到 `notification` 事件。
7. 通过 `/control/commands` 下一条 `reply` 命令 → 断言收到 `reply-result` 且 `ok=true`。
8. 切换屏幕熄灭 / 点亮 → 断言新的 `presence` 事件。
9. 截图保存到 `artifacts/screenshots/`，事件日志保存到 `artifacts/e2e-events.json`。

模拟器内访问宿主机用 `10.0.2.2`。脚本会输出每一步 PASS/FAIL，失败退出码非 0。

## 手动验证 UI

```powershell
# 若模拟器未开（窗口模式，方便看界面）
D:\tools\android-sdk\emulator\emulator.exe -avd catrace
# 安装并打开
D:\tools\android-sdk\platform-tools\adb.exe install -r D:\workspace\Catrace-Mobile\app\build\outputs\apk\debug\app-debug.apk
D:\tools\android-sdk\platform-tools\adb.exe shell am start -n com.catrace.mobile/.MainActivity
```

## 改代码时的顺序

1. **协议/模型先行**：`core/Models.kt` / `core/PairingConfig.kt` + 单元测试。
2. **纯逻辑**（解析、队列、去重、映射）放可 JVM 测试的类里，不依赖 Android 框架。
3. **Android 集成**（Service、Listener、Compose）薄一点，只做「取数据 → 调纯逻辑 → 更新状态」。
4. 更新 `docs/protocol.md` 和 `tools/mock-catrace-server.mjs`（如果协议有变）。
5. 跑 `verify.ps1` 与 `node scripts/e2e.mjs`；把失败当成代码问题修到通过，不跳过断言。
6. 只有用户明确要求才 `git commit` / `git push`。

## 真机安装与调试

### USB 安装

```powershell
& 'D:\tools\android-sdk\platform-tools\adb.exe' devices
& 'D:\tools\android-sdk\platform-tools\adb.exe' -s <USB 序列号> install -r 'D:\workspace\Catrace-Mobile\app\build\outputs\apk\debug\app-debug.apk'
```

### 固定无线端口（推荐日常用）

系统「无线调试」在小米 / HyperOS 上会随锁屏、省电或 Wi-Fi 休眠自动断开或换端口；改用 USB 开启一次固定 TCP 端口更稳定，之后不需要配对码和 mDNS：

1. 手机用 USB 连电脑，`adb devices` 确认出现 USB 序列号。
2. 开启固定端口：

```powershell
& 'D:\tools\android-sdk\platform-tools\adb.exe' -s <USB 序列号> tcpip 5555
Start-Sleep -Seconds 2
& 'D:\tools\android-sdk\platform-tools\adb.exe' connect 192.168.1.100:5555
```

3. 拔掉 USB 后的安装 / 调试命令：

```powershell
& 'D:\tools\android-sdk\platform-tools\adb.exe' -s 192.168.1.100:5555 install -r 'D:\workspace\Catrace-Mobile\app\build\outputs\apk\debug\app-debug.apk'
```

- 把示例 IP `192.168.1.100` 换成手机实际 IP；IP 变化后同样替换；断连时先重跑 `adb connect 192.168.1.100:5555`。
- 手机重启后需重新插 USB 执行一次 `adb tcpip 5555`。
- 如果只是无线调试端口变化，可用 `adb mdns services` 查看 `_adb-tls-connect._tcp` 的新端口；若端口拒绝连接，通常说明系统已经把无线调试关掉了。

## 常见坑

- `services.gradle.org` 直连不通：wrapper 已改走腾讯镜像；不要改回官方地址。
- `dl.google.com` 用 curl 需要 `--ssl-no-revoke`；Gradle 走 JVM TLS 没这个问题。
- 模拟器截图：`adb exec-out screencap -p > artifacts/screenshots/home.png`；无窗口模式下也能截。
- 模拟器里 `adb shell input keyevent KEYCODE_SLEEP` / `KEYCODE_WAKEUP` 可触发屏幕状态切换。
- 模拟器系统对 `10086` 这类短号会弹出「would like to send a message… may cause charges」确认框，且 `SmsManager` 直接发送会返回码 5；E2E 用普通号码 `5551234`。遇到遗留弹窗用 `adb shell input keyevent KEYCODE_BACK` 关掉。
- 通知回复走 RemoteInput 时，手机端短信 App 可能需要用户确认（尤其是短号 / 高资费号码）；手机端 `reply-result ok=true` 只代表已把文本交给该通知的回复动作。
- 通知监听器由系统绑定，应用被强制停止（`am force-stop`）后需要重新打开应用才会恢复；E2E 不要用 force-stop 作为正常重启手段。
- 深链配对在 Activity 前台执行（`am start` 会拉起 Activity），服务重启由配对成功回调触发。
