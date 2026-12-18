# 日志规范

> 统一走 `core/log/Logger` 门面，禁止直接调用 `android.util.Log`。没有 Timber、没有文件日志、没有上报 SDK——需要时替换 Logger 内部实现，调用方不动。

---

## 级别语义

| 级别 | 何时输出 | 用途 |
| --- | --- | --- |
| `Logger.d` | 仅 `BuildConfig.DEBUG` | 状态转换、请求成功等开发期追踪 |
| `Logger.i` | 仅 `BuildConfig.DEBUG` | 同上 |
| `Logger.w` | 始终输出 | 可恢复的异常路径：PlaybackSession 缺失、EmbySession 未就绪；唯一例外见下节 |
| `Logger.e` | 始终输出 | 失败且已被兜住的错误：上报失败、会话加载失败、播放器错误 |

Release 构建没有 d/i 日志，w/e 会输出——所以 w/e 的消息文本必须无凭据，异常自带的凭据由日志出口统一脱敏兜住（见「凭据与日志出口」）。

## 例外：播放器视频通路诊断常驻 WARN

`PlayerScreen` 在每次 `onTracksChanged` 与首页直达播放的轨道快照上各输出一行 `Video path via=...`。它不是异常路径，但「视频轨被判不支持」不抛 `PlaybackException`，而 release 包里只有 w/e 可见——只留 `Logger.d` 等于没有任何线索，所以这一条按 WARN 常驻交付包。约束：

- 一次轨道事件只取一份 `MediaCodecList` 快照（`currentDecoderSnapshot()`），诊断行与杜比视界阻断判定共用，不按 MIME 重复构造。
- 单条日志过长会被 logd 截断，轨道展开条数有上限（`DIAGNOSTIC_GROUP_LIMIT`），超出只写 `+N groups omitted`，保证行尾的 `displayHdrTypes` 还在。
- 内容只允许轨道 MIME、RFC 6381 codec 串、分辨率、支持度、本机解码器名与面板 HDR 类型；媒体 URL、itemId 一律不进这一行。
- 再加同类「release 必须可见的正常路径」日志要先登记到本节，不得默认套用 WARN。

## TAG 约定

```kotlin
class PlaybackService : MediaSessionService() {
    private companion object {
        private const val TAG = "PlaybackService"
    }
}
// 或文件级（PlayerScreen.kt）：
private const val TAG = "PlayerScreen"
```

TAG 用类名/屏幕名原文；不传 tag 时 Logger 落默认 `"Vplay"`。

## 记录范围

| 场景 | 允许记录 |
| --- | --- |
| 播放与上报 | 状态变化、条目 ID、进度及 Start、Progress、Stop 事件 |
| PlaybackInfo 或建源失败 | `playbackFailureLogMessage` 生成的状态码、相对路径、已脱敏响应摘要或异常类名 |
| 弹幕服务 | HTTP 状态码、协议路径和异常类型。路径前缀可能含令牌，禁止记录完整地址 |
| 更新检查与下载 | 手动检查失败时提示重试，自动检查失败静默结束。下载错误使用固定文案，禁止输出带签名的临时下载链接 |

## 凭据与日志出口

> **必须**
>
> - 所有日志经 `Logger.formatLogMessage` 处理消息与异常链，再由 `redactSecrets` 脱敏。禁止写入密码、账号、认证头、完整播放地址和原始响应。
> - `EmbyHttpException.bodySummary` 先脱敏再截取 512 字符。`errorDetail` 脱敏后截取 2,000 字符。播放器通过 `playbackErrorOf` 单独构造详情，网络失败只使用错误类型和原因类名。
> - 播放与字幕请求仅向受信任的 Emby 来源附加凭据。封面使用请求头。第三方弹幕与 GitHub 更新请求不携带 Emby 凭据。
> - 新增敏感字段或日志出口时更新 `SecretRedaction` 和脱敏用例。用测试凭据核对日志和复制的错误详情，确认没有原值。回归入口为 `SecretRedactionTest`、`LoggerRedactionTest` 和 `UserFacingErrorMessageTest`。

## 频率纪律

- 3 秒心跳类高频路径只在 DEBUG 输出（`PlaybackCoordinator` 心跳走 `Logger.d`）。
- 不在 Composable 重组路径、列表 item 渲染路径打日志。
- 轨道事件级诊断只在 `onTracksChanged` / 控制器快照两处输出，一个事件一行；不得挪进重组路径或 `onCues`、`onPositionDiscontinuity` 这类逐帧/高频回调。
