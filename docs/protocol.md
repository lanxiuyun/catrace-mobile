# 手机伴侣协议 v1

手机只做 HTTP 客户端，主动连电脑。所有业务请求带 `Authorization: Bearer <token>`，`Content-Type: application/json`。

## 1. 配对

电脑生成配对链接（二维码 / 复制粘贴）：

```text
catrace://pair?url=http%3A%2F%2F192.168.1.20%3A26527&token=<token>&name=<电脑名称>
```

| 参数 | 必填 | 说明 |
|---|---|---|
| `url` | 是 | 电脑端 Mobile Bridge 的根地址，`http(s)://host:port`，不带结尾 `/` |
| `token` | 是 | 32+ 字符随机令牌，后续所有请求的 Bearer |
| `name` | 否 | 电脑显示名，配对成功后显示在手机上 |

手机也可以手动输入地址 + 令牌（`PairingScreen`），校验逻辑与链接一致。
配对时手机调用 `GET /v1/ping` 验证地址和令牌，成功才保存并启动后台服务。

## 2. 端点

### `GET /v1/ping`

鉴权：需要。用于配对校验与连通性检查。

响应 `200`：

```json
{"ok":true,"service":"catrace-mobile-bridge","version":1,"name":"书房电脑"}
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
  "at": 1766200000100
}
```

- `replyKey`：系统通知 key，电脑回复时原样带回。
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
