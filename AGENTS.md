# Catrace Link — Agent Guide

Android 原生 Catrace Link 客户端：和局域网内的 Catrace 桌面端配对，上报屏幕亮灭和手机通知，并执行电脑发来的回复指令（短信 / 通知直回）。

协议见 [docs/protocol.md](docs/protocol.md)，架构见 [docs/architecture.md](docs/architecture.md)，工作流见 [docs/workflow.md](docs/workflow.md)。

## 硬约束

1. **只做这些功能**：配对、屏幕亮灭上报、通知转发、回复执行。范围外功能先问用户。
2. **手机只主动出站**：所有请求都是手机 → 电脑（HTTP + Bearer token）。不要在手机上开监听端口。
3. **协议是契约**：改接口/字段必须同一次改动更新 `docs/protocol.md`、`tools/mock-catrace-server.mjs`、对应单测。
4. **本地优先**：不上传、不埋点、不接云。明文 HTTP 只允许局域网；不要引导用户暴露公网。
5. **平台边界**：`minSdk 26` / `targetSdk 35`。Android 专属 API 不需要 `#[cfg]` 等价分支，但 API 级别判断必须有，低版本要有降级。
6. **代码风格**：Kotlin + Compose，Material 3；界面文案用中文、说人话；注释只写「为什么」，不复述代码。
7. **单源状态**：配对配置在 `PairingStore`，待发事件在 `OutboxStore`，界面状态在 `CompanionRuntime`。不要在 UI 里另存一份真相。
8. **编译通过不算完成**：纯逻辑改动用 JVM 单测证明；网络改动用 MockWebServer 测；涉及前台服务 / 通知监听 / 屏幕状态 / 回复链路的改动必须跑模拟器 E2E 并看截图。

## 验证命令（PowerShell）

```powershell
$env:JAVA_HOME = 'D:\tools\jdk-17'
$env:ANDROID_HOME = 'D:\tools\android-sdk'
Set-Location D:\workspace\Catrace-Mobile
.\scripts\verify.ps1
```

模拟器 E2E（需要已安装 `catrace` AVD，脚本会自动启动无窗口模拟器）：

```powershell
$env:JAVA_HOME = 'D:\tools\jdk-17'
$env:ANDROID_HOME = 'D:\tools\android-sdk'
node D:\workspace\Catrace-Mobile\scripts\e2e.mjs
```

## 环境事实（本机）

- JDK 17：`D:\tools\jdk-17`；Android SDK：`D:\tools\android-sdk`（已装 platform 35 / build-tools 35 / emulator / google_apis x86_64 镜像）。
- `local.properties` 已指向 SDK，且被 `.gitignore` 忽略；新机器需自行创建。
- Gradle wrapper 的 `distributionUrl` 指向腾讯镜像（`services.gradle.org` 本机直连不通）。
- 模拟器 AVD：`catrace`（Pixel 6，Android 15 / API 35），用 WHPX 硬件加速。
- 访问 `dl.google.com` 的 curl 需 `--ssl-no-revoke`（schannel 吊销检查离线）；Gradle/JVM 不受影响。
- 安卓真机：固定无线调试端口 `<手机IP>:5555`（USB 执行 `adb tcpip 5555` 开启，重启手机后需重新开启）；安装见 `docs/workflow.md`「真机安装与调试」。

## 改动流程

1. 先读 `docs/protocol.md` 与相关源码。
2. 协议/数据结构先行：改 `core/Models.kt` + 单测。
3. 实现最小改动，保持 `CompanionService` 的「出站队列 + 长轮询」模型不被破坏。
4. 跑 `scripts/verify.ps1`，再跑 `node scripts/e2e.mjs`；截图与事件证据在 `artifacts/`（已忽略）。
5. 只有用户要求才提交 / push；提交信息写用户看得懂的功能说明。
