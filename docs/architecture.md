# 架构说明

## 模块地图

```text
app/src/main/java/com/catrace/mobile/
├── CatraceApp.kt                  Application：初始化 PairingStore 与通知渠道
├── MainActivity.kt                单 Activity；路由（配对页 / 首页）、深链、权限请求
├── core/
│   ├── Models.kt                  协议 DTO + CatraceJson 配置
│   ├── PairingConfig.kt           PairingConfig + catrace://pair URI 解析/校验
│   ├── PairingStore.kt            SharedPreferences：多台电脑配对列表、deviceId、开关
│   ├── ActivityStore.kt           SQLite 分钟记录表（本机 + 对端 deviceId）、7 天保留、今日统计
│   ├── ActivitySyncCodec.kt       7 天位图编解码 + 屏幕亮屏时长累计器（15 秒阈值）
│   ├── CatraceClient.kt            OkHttp 客户端：ping / postEvent / pollCommands / syncActivity
│   ├── OutboxStore.kt             持久化 FIFO 队列（presence 合并、按 id 确认）
│   └── PermissionChecks.kt        通知使用权 / 短信权限检查
├── notify/
│   ├── CatraceNotificationListener.kt  NotificationListenerService 入口
│   ├── NotificationExtractor.kt        通知 → ExtractedNotification（纯映射）
│   └── NotificationDeduper.kt          同 key 同内容短时去重
├── service/
│   ├── CompanionService.kt        前台服务：出站队列循环 + 长轮询 + 屏幕监听
│   ├── ReplyExecutor.kt           执行回复命令（RemoteInput 优先，SMS 兜底）
│   ├── Notifications.kt           前台服务通知渠道与通知构建
│   ├── CompanionRuntime.kt        StateFlow 界面状态 + 最近动态
│   └── BootReceiver.kt            开机 / 更新后自动拉起服务
└── ui/
    ├── CatraceTheme.kt            Material 3 浅色 / 深色（surface 浅 #FBFBFB / 深 #101010）
    ├── HomeScreen.kt              连接状态、手机状态、权限、最近动态
    └── PairScreen.kt              配对表单 + 配对链接自动识别
```

## 数据流

```text
NotificationListenerService ──┐
屏幕广播 ACTION_SCREEN_ON/OFF ─┤→ OutboxStore（持久化 FIFO）→ drainLoop → POST /v1/mobile/events（广播到所有已配对电脑）
                               │                                  ↑
                     CompanionService（每台已配对电脑一个 desktopLoop：长轮询 25s + 活跃同步）─┘
                               │
                               ├→ RemoteCommand → ReplyExecutor → 通知 RemoteInput / SmsManager（reply-result 入队）
                               └→ 每秒采样屏幕 → ScreenMinuteTracker（≥15 秒/分钟）→ ActivityStore 本地分钟记录
                                                      └→ 每 60 秒/状态变化 POST /v1/activity/sync（7 天位图双向同步）
```

- **协程分工**：`drainLoop` 把 Outbox 事件广播到所有已配对电脑、按 `id` 出队；每台已配对电脑各有一个 `desktopLoop` 负责长轮询命令和活跃记录同步；`trackerLoop` 每秒采样屏幕并结算上一分钟。
- **多电脑状态**：`PairingStore.pairings` 存多台电脑配对（旧版单配对启动时自动迁移）；`CompanionRuntime.State.connections` 保存每台电脑的连接/最近同步/错误状态，首页逐台展示。
- **列表合并**：`presence` 入队时删除队列中所有旧 `presence`，所以离线期间不会堆积屏幕状态。
- **前台服务**：`specialUse` 类型（Android 14+ 声明属性），`START_STICKY`；通知低优先级、无声音震动，只显示「已连接/正在连接 + 电脑名」。
- **开机自启**：`BootReceiver` 在已配对且开关开启时拉起服务。
- **配对即启动**：`PairScreen` ping 成功后保存配置并 `CompanionService.restart`；深链 `catrace://pair?...` 会直接触发同样流程。
- **权限**：`POST_NOTIFICATIONS`（Android 13+，前台服务通知）、通知使用权（设置页手动开启）、`SEND_SMS`（运行时授权）。通知使用权未授权时服务照常运行，只是收不到新通知。

## Android 平台注意点

- 屏幕亮灭通过动态注册的 `ACTION_SCREEN_ON/OFF` 广播 + `PowerManager.isInteractive` 获取；后台活跃记录由 `trackerLoop` 每秒采样累计亮屏毫秒数（不用额外「使用情况访问」权限）。
- 本地 SQLite 用 `SQLiteOpenHelper` 直接建表（未引 Room）；`minute_records(timestamp, device_id, is_active)` 主键 `(timestamp, device_id)`，合并统计直接按分钟 `MAX(is_active) GROUP BY timestamp` 查询，不预分桶。
- 回复通知依赖当前仍活跃的通知：`NotificationListenerService.activeNotifications` 按 `replyKey` 查找；通知消失时若 `channel=sms` 且有 `to` 则回退短信。
- 短信权限在 Android 上属于敏感权限；Play 上架会受限，侧载 / 自用无影响。没有短信权限时只影响短信回复，其它功能正常。
- 明文 HTTP 必须 `android:usesCleartextTraffic="true"`（局域网配对地址是 `http://`）。
- 服务被系统杀掉后 `START_STICKY` 会重建；`OutboxStore` 里的未发事件会继续补发。
