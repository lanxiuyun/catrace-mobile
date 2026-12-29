# Catrace Link（Android）

Catrace Link 的轻量 Android 客户端。和局域网内的 Catrace 桌面端配对后，自动：

- **上报屏幕状态**：手机屏幕亮 / 灭，即 Catrace 里的「活跃」状态。
- **同步跨设备活跃记录**：手机本地按分钟记录自己的活跃（一分钟亮屏 ≥ 15 秒算活跃，仅保留最近 7 天），与所有可达的已配对电脑双向同步，并把其他设备的记录中转给彼此；家里/公司多台电脑之间的活跃记录经手机合并为「人的活跃记录」。
- **转发新通知**：短信、微信等 App 通知弹出到电脑上的 Catrace。
- **在电脑上直接回复**：电脑发来的回复指令在手机上执行（通知直回优先，短信兜底）。

支持保存多台电脑的配对；配对一次后后台常驻，不需要额外操作。主页「今日活跃」卡片展示合并后今天的活跃时长、活跃占比、休息时长、活跃时段与已记录时长。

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
2. 授予「通知使用权」和「发送短信」权限，允许通知；主页「设备名称」可自定义电脑端显示名，默认使用手机系统名称，修改后会立即同步给电脑。
3. 电脑 Catrace 打开「功能插件 → Catrace Link」并启用；手机和电脑连同一个 Wi-Fi。
4. 配对二选一，不需要输入任何数字：
   - **手机发起**：手机配对页会自动列出局域网里的电脑，点一下电脑 → 电脑弹出「手机请求配对」窗口，点「允许」。
   - **电脑发起**：电脑「Catrace Link」设置里点「搜索手机」，手机停在配对页 → 电脑点某台手机「发起配对」→ 手机弹出「配对请求」，点「允许」。
5. 配对成功后服务自动启动；旧方式（手动填地址 + 令牌或粘贴 `catrace://pair?...` 链接）保留在「手动输入地址和令牌」里。

协议与测试用 mock 服务器见 [docs/protocol.md](docs/protocol.md) 与 `tools/mock-catrace-server.mjs`。

## 已知边界

- 仅 Android；iOS 系统不允许后台读取屏幕状态和他人通知。
- 前台服务必须保留一条低优先级常驻通知（Android 系统要求）。
- 局域网明文 HTTP，仅限可信网络；令牌即配对凭证。
- 短信回复使用默认 SIM；无「发送短信」权限时短信回复会失败，其它功能不受影响。
- Play 商店对短信权限有限制；自用 / 侧载无影响。
