# Vplay Android 架构

Vplay 使用单个 Android 应用模块。应用连接 Emby 读取媒体、拉取播放流并上报进度。用户可以配置第三方弹幕服务。版本检查读取 GitHub 公开仓库的正式 Release。

## 从哪里开始读

| 需要了解 | 入口 |
| --- | --- |
| 系统与外部服务 | [Structurizr 模型](vplay.structurizr.dsl) |
| 包之间的依赖 | [依赖图](dependency-direction.dot)和[分层规范](../spec/backend/directory-structure.md) |
| 从点击播放到上报进度 | [播放流程图](playback-flow.dot) |
| 错误的写入、显示与恢复 | [错误状态图](player-error-state.dot) |
| 具体源码和测试 | [回归入口](vplay.evidence.md) |

## 启动和外部服务

- `VplayApplication` 持有 `AppContainer`，负责依赖装配。`MainActivity` 读取会话，`VplayApp` 管理导航、更新提示和会话失效。
- **Emby**　`EmbyRepositoryImpl` 通过 `EmbyApi` 访问媒体库和播放接口。封面请求向可信来源发送认证头。
- **弹幕**　`SettingsViewModel` 分开接收 Dandan API 地址和用户令牌，`DanmakuSourceConfig.requestUrl` 按上游规则构造请求。`PlayerDanmakuController` 在开启弹幕时请求数据，每次加载读取保存的地址。未配置时提示设置入口，关闭或切集时取消请求。
- **更新**　`ReleaseUpdateViewModel` 通过 `ReleaseRepository` 检查正式版。用户确认后，`GitHubReleaseRepository` 下载 APK 到应用缓存并检查大小、摘要、包名、版本和签名。`ReleaseDialog` 在前台处理安装权限，并通过 FileProvider 把校验通过的文件交给系统安装器。

第三方请求不携带 Emby 凭据。弹幕失败只影响弹幕面板，后台版本检查失败时静默结束，手动检查和下载失败时显示提示。

## 一次播放如何完成

1. **进入播放器**　详情页通过 `PendingPlaybackOptions` 传递媒体源、音轨和字幕选择。首页或列表直接起播时清空上一次预选。
2. **准备会话**　`PlayerViewModel.load` 消费预选。`EmbyRepositoryImpl.startPlayback` 请求播放信息，选择可用媒体源，构造带流地址、请求头和轨道信息的 `PlaybackSession`。
3. **交接媒体**　`registerMediaLaunch` 按本次启动的 `mediaId` 登记会话。`PlayerScreen` 核对指令 token，通过 `EmbyMediaSourceFactory` 构造媒体项，交给 MediaController。章节、标题等信息可以稍后补齐。
4. **播放和渲染**　`PlaybackService` 持有 ExoPlayer 和 MediaSession。视频由 PlayerView 显示，Compose 负责全屏和悬停播控。字幕选轨、读取和 Cue 渲染分别见[字幕规范](../spec/frontend/subtitle-guidelines.md)。
5. **上报和退出**　`PlaybackCoordinator` 经 Repository 上报开始、进度与停止。切集前记录旧媒体位置。退出时取消待启动指令，释放会话并恢复当前屏幕的方向策略。

## 状态和生命周期

| 状态 | 持有者 | 更新时机 |
| --- | --- | --- |
| 账号、弹幕地址及授权、检查时间 | SessionDataStore、DataStoreSettingsStore | 跨进程启动保留，按各自的[存储规则](../spec/backend/database-guidelines.md)读写 |
| 更新检查、下载和安装提示 | ReleaseUpdateViewModel | 登录页或主导航页显示。下载任务跟随应用根界面的 ViewModel，关闭弹窗取消未完成下载 |
| 播放条目、起播指令、错误 | PlayerViewModel | 随播放页面管理，切集时核对目标条目和请求代次 |
| 播控可见性、手动方向锁 | PlayerScreen | 方向策略变化时释放手动方向锁 |
| 实际播放、系统媒体控制 | PlaybackService | 跟随 MediaSessionService，按媒体项和账号绑定进度上报 |

> **必须** 新增外部服务或变更状态归属时，同步更新相关图源和[回归入口](vplay.evidence.md)。图中标明调用关系，具体类型和字段以源码为准。
