# Catrace Link 协议 v1

手机（或平板）只做 HTTP 客户端，主动连电脑。所有业务请求带 `Authorization: Bearer <token>`，`Content-Type: application/json`。

手机端可保存多台电脑的配对列表（公司/家里多台电脑），后台服务对所有已配对电脑并行连接：每台可达的电脑分别长轮询命令、广播上报事件并双向同步活跃记录；不在同一局域网时自然只有可达的那台在线。

## 1. 配对（双向确认，无需输入配对码）

### 1.1 局域网发现（UDP `26528`）

手机与电脑两端都可以主动发现对方；发现报文都发往广播地址 `255.255.255.255:26528`（同时补发各网卡广播地址），约每 400–500ms 重发、总超时 1.5–2.5 秒，收到单播应答即收集：

- **手机发现电脑**：手机发送 `{"service":"catrace-mobile-discover","version":1}`；电脑（插件启用时）单播回复
  `{"service":"catrace-mobile-bridge","version":1,"name":"书房电脑","port":26527,"pairing":true}`。
  手机用回复来源 IP + `port` 得到 `http://<ip>:<port>`。
- **电脑发现手机**：电脑发送 `{"service":"catrace-phone-discover","version":1}`；手机 App 打开并停在配对页时（`PhoneAnnouncer` 监听 UDP 26528）单播回复
  `{"service":"catrace-mobile-app","version":1,"deviceId":"<uuid>","deviceName":"Pixel 6","pairing":true}`。

### 1.2 手机端发起：点电脑 → 电脑弹窗允许

1. 手机列出发现的电脑，用户点选一台。
2. 手机调用 `POST /v1/pair/request`（无需 Bearer）：

```json
{"deviceId":"<手机 uuid>","deviceName":"Pixel 6"}
```

响应 `200`：`{"ok":true,"requestId":"<uuid>","desktopName":"书房电脑"}`。
3. 电脑主窗轮询待处理请求（`get_mobile_pair_requests`），弹出「手机请求配对」确认框；用户点允许/拒绝（`respond_mobile_pair_request`）。
4. 手机轮询 `GET /v1/pair/request/<requestId>`：
   - 等待中：`{"ok":true,"state":"pending"}`
   - 电脑允许：`{"ok":true,"state":"approved","token":"<长期令牌>","desktopName":"书房电脑","deviceId":"desktop-<uuid>","port":26527}`；手机保存 `baseUrl`、`token`、`desktopName`、`deviceId`（电脑稳定设备标识）并启动后台服务，电脑同时登记该设备。
   - 电脑拒绝：`{"ok":true,"state":"rejected"}`。
   - 请求 120 秒过期；不存在返回 `404`。

### 1.3 电脑端发起：点手机 → 手机弹窗允许

1. 电脑设置页点「搜索手机」（`discover_mobile_phones`），列出应答的手机。
2. 用户点某台手机的「发起配对」（`send_mobile_pair_invite`），电脑为该 `deviceId` 记下邀请（120 秒有效，重复发起会替换旧邀请）。
3. 手机停在配对页时会对发现的每台电脑轮询 `GET /v1/pair/invite?deviceId=<手机 uuid>`：
   - 无邀请：`{"ok":true,"invite":null}`
   - 有邀请：`{"ok":true,"invite":{"id":"<uuid>","desktopName":"书房电脑"}}`
4. 手机弹出「配对请求」确认框：
   - 允许：`POST /v1/pair/invite/confirm`，body `{"inviteId":"<id>","deviceId":"<手机 uuid>","deviceName":"Pixel 6"}`；成功 `200 {"ok":true,"token":"...","desktopName":"书房电脑","deviceId":"desktop-<uuid>","port":26527}`，邀请作废并登记设备；过期/不匹配返回 `401`。
   - 拒绝：`POST /v1/pair/invite/reject`，body `{"inviteId":"<id>","deviceId":"<手机 uuid>"}`，返回 `200 {"ok":true}`。

两端任何一方确认后，另一方弹出框自然关闭；配对成功后电脑端清掉对应邀请/请求。

### 1.4 配对链接 / 手动输入（兜底）

电脑仍可展示配对链接：

```text
catrace://pair?url=http%3A%2F%2F192.168.1.20%3A26527&token=<token>&name=<电脑名称>
```

| 参数 | 必填 | 说明 |
|---|---|---|
| `url` | 是 | 电脑端 Mobile Bridge 的根地址，`http(s)://host:port`，不带结尾 `/` |
| `token` | 是 | 32+ 字符随机令牌，后续所有请求的 Bearer |
| `name` | 否 | 电脑显示名，配对成功后显示在手机上 |

手机也可以手动输入地址 + 令牌，配对时调用 `GET /v1/ping` 验证地址和令牌，成功才保存并启动后台服务。

## 2. 端点

### `GET /v1/ping`

鉴权：需要。用于配对校验与连通性检查。

响应 `200`：

```json
{"ok":true,"service":"catrace-mobile-bridge","version":1,"name":"书房电脑","deviceId":"desktop-<uuid>"}
```

`401` = 令牌错误；`404` = 电脑未开启手机配对服务。

### `POST /v1/mobile/events`

鉴权：需要。手机向电脑上报三类事件，`type` 区分；成功后 `200 {"ok":true}`。

#### 2.1 屏幕状态 `presence`

屏幕亮/灭切换时上报（服务启动时也上报一次当前状态）；只保留最新一条待发状态。

```json
{
  "type": "presence",
  "id": "uuid",
  "deviceId": "uuid",
  "deviceName": "Pixel 6",
  "screenOn": true,
  "at": 1766200000000
}
```

- 手机「活跃」定义：`screenOn == true`。
- 断网时队列里旧 presence 会被新的覆盖，恢复后只补发最新状态。

#### 2.2 通知 `notification`

Android `NotificationListenerService` 收到新通知时上报。过滤规则：跳过本应用、`android`、`com.android.systemui`、group summary、ongoing 通知、标题和正文都为空的；同一通知 key 相同内容 10 秒内去重。

```json
{
  "type": "notification",
  "id": "uuid",
  "deviceId": "uuid",
  "deviceName": "Pixel 6",
  "packageName": "com.android.mms",
  "appName": "信息",
  "title": "10086",
  "body": "验证码 123456",
  "postedAt": 1766200000000,
  "canReply": true,
  "replyKey": "0|com.android.mms|1|123|null|10",
  "iconDataUrl": "data:image/png;base64,...",
  "appIconDataUrl": "data:image/png;base64,...",
  "at": 1766200000100
}
```

- `replyKey`：系统通知 key，电脑回复时原样带回。
- `iconDataUrl`：通知大图标（`Notification.getLargeIcon()`，聊天类通常是联系人头像；无则回退应用图标）压缩成 64×64 PNG data URL；`appIconDataUrl`：应用图标（包管理器的启动图标，取不到时用 `smallIcon` 着灰）同样为 data URL。宿主可缺省处理，缺失时显示首字色块。
- `canReply`：通知是否存在可自由输入的 RemoteInput 回复动作。
- 正文优先取 MessagingStyle 最后一条消息；群聊时格式为 `发送者：内容`。

#### 2.3 回复结果 `reply-result`

执行完一条电脑指令后上报。

```json
{
  "type": "reply-result",
  "id": "uuid",
  "deviceId": "uuid",
  "deviceName": "Pixel 6",
  "commandId": "cmd-1",
  "ok": true,
  "at": 1766200005000
}
```

失败时 `ok=false` 且带 `error`（如 `没有发送短信权限`、`原通知已消失`、`短信发送超时`）。

### `GET /v1/mobile/commands?deviceId=<id>&wait=<秒>`

鉴权：需要。长轮询下行通道，`wait` 取值 0–25，超时返回空列表。

命令格式：

```json
{
  "commands": [
    {
      "id": "cmd-1",
      "kind": "reply",
      "channel": "notification",
      "replyKey": "0|com.android.mms|1|123|null|10",
      "to": "10086",
      "text": "好的，马上到"
    }
  ]
}
```

| 字段 | 说明 |
|---|---|
| `kind` | 目前仅 `reply`；未知值返回 `reply-result` 失败 |
| `channel` | `notification` 或 `sms` |
| `replyKey` | 可选；指向一条仍存活的通知，优先走 RemoteInput 直接回复 |
| `to` | 短信收件人，`channel=sms` 时使用 |
| `text` | 回复正文，必填（trim 后为空则失败） |

执行策略（`ReplyExecutor`）：

1. 有 `replyKey` → 在当前活跃通知中找它；有 RemoteInput 回复动作就填入正文并触发 `actionIntent`。
2. 通知路径失败且 `channel == "sms"` 且有 `to` → 用默认 SIM 发短信（需要 `SEND_SMS` 权限）；超 160 字自动分片，等待系统发送广播结果，最多 20 秒。
3. 其余情况返回失败。

### `POST /v1/activity/sync`

鉴权：需要。手机与电脑双向同步最近 7 天每个设备（`deviceId`）的逐分钟活跃记录。

请求体：

```json
{
  "deviceId": "android-<id>",
  "deviceName": "Pixel 6",
  "records": [
    {
      "deviceId": "desktop-<uuid>",
      "days": {
        "2026-12-30": { "known": "<base64 180 字节>", "active": "<base64 180 字节>" }
      }
    }
  ]
}
```

- `days` 的日期按 **UTC 自然日**（`YYYY-MM-DD`）；每天 1440 个分钟槽，`known` 位图标记该分钟是否有记录（1=已知，0=未知），`active` 位图标记已知分钟内是否活跃；位序为槽位 `slot` 对应字节 `slot / 8` 的 `1 << (slot % 8)`。
- 手机发送自己已知的所有设备记录（本机的 + 从其他电脑同步来中转的），按 `deviceId` 分桶。
- 电脑导入非自身 `deviceId` 的行（同分钟同设备 `is_active` 单调取或），清理过期对端行，返回窗口内全部设备的记录（含电脑自己的）。
- 响应：`{"ok":true,"deviceId":"desktop-<uuid>","records":[…同上结构…]}`；手机把返回的非本机记录按 `deviceId` 合并进本地库。
- 窗口为 `[下个整分钟 - 7 天, 下个整分钟)` 的 UTC 分钟时间戳；手机本地只保留最近 7 天记录。

手机端本地记录规则：后台服务运行时每秒采样屏幕状态，累计每分钟亮屏毫秒数；当分钟结束时亮屏累计 ≥ 15 秒记为活跃、其余为休息（服务未运行的分钟不写记录，视为未知）。手机每隔约 60 秒、连接成功时和屏幕开关变化后触发一次同步；手机自己的活跃记录也纳入合并。

## 3. 失败与重试

- 待发事件持久化到 `filesDir/outbox.json`（最多 200 条，FIFO）。失败指数退避 1s → 30s，恢复后按顺序补发。
- 轮询失败同样退避；长轮询成功即视为连接正常，刷新 `lastSyncAt`。
- HTTP 状态码映射：`401` 令牌不正确，`404` 未开启配对服务，`429` 过于频繁，`5xx` 电脑端出错；网络错误统一「连不上这台电脑」。

## 4. 安全边界

- 仅限可信局域网明文 HTTP；令牌等同于配对凭证，不写日志、不上传。
- 手机不开放任何入站端口；无云中继、无账号体系。
- 电脑端应只绑定局域网地址或在防火墙中限制可信网段。

## 5. 参考实现

`tools/mock-catrace-server.mjs` 实现以上全部端点，并提供无鉴权的 `/control/*` 测试入口（仅本地验证用）：

- `POST /control/commands`：投递一条命令（`deviceId` 可选，用于限定目标设备）
- `GET /control/events`：查看已收到的全部事件
- `POST /control/reset`：清空事件与命令队列
- `GET /control/state`：查看 mock 状态
