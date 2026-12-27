# Catrace Mobile（Android）

Catrace 的轻量 Android 伴侣。和局域网内的 Catrace 桌面端配对后，自动：

- **上报屏幕状态**：手机屏幕亮 / 灭，即 Catrace 里的「活跃」状态。
- **转发新通知**：短信、微信等 App 通知弹出到电脑上的 Catrace。
- **在电脑上直接回复**：电脑发来的回复指令在手机上执行（通知直回优先，短信兜底）。

配对一次后后台常驻，不需要额外操作。

## 构建

环境：JDK 17、Android SDK（platform 35、build-tools 35.0.0），参见 [docs/workflow.md](docs/workflow.md)。

```powershell
$env:JAVA_HOME = 'D:\tools\jdk-17'
$env:ANDROID_HOME = 'D:\tools\android-sdk'
Set-Location D:\workspace\Catrace-Mobile
.\scripts\verify.ps1
```

APK：`app\build\outputs\apk\debug\app-debug.apk`。

## 使用

1. 安装 APK，打开应用。
2. 授予「通知使用权」和「发送短信」权限，允许通知。
3. 在电脑的 Catrace 侧准备配对信息（地址 + 令牌 + 电脑名），在手机上填写或粘贴 `catrace://pair?...` 链接，点「连接并配对」。
4. 配对成功后服务自动启动；之后保持常驻通知即可。

协议与测试用 mock 服务器见 [docs/protocol.md](docs/protocol.md) 与 `tools/mock-catrace-server.mjs`。

## 已知边界

- 仅 Android；iOS 系统不允许后台读取屏幕状态和他人通知。
- 前台服务必须保留一条低优先级常驻通知（Android 系统要求）。
- 局域网明文 HTTP，仅限可信网络；令牌即配对凭证。
- 短信回复使用默认 SIM；无「发送短信」权限时短信回复会失败，其它功能不受影响。
- Play 商店对短信权限有限制；自用 / 侧载无影响。
