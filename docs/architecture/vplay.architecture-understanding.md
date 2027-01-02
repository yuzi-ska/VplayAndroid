# Vplay Android 架构

Vplay 使用单个 Android 应用模块。应用连接 Emby 读取媒体、拉取播放流并上报进度。用户可以配置第三方弹幕服务。版本检查读取 GitHub 公开仓库的正式 Release。

## 从哪里开始读

| 需要了解 | 入口 |
| --- | --- |
| 应用连接哪些服务 | [系统全景](#系统全景)与[系统上下文](#系统上下文) |
| 数据保存在哪里 | [容器图](#应用与本地数据) |
| 各功能由哪些组件负责 | [账号与设置](#账号与设置)、[播放与弹幕](#播放与弹幕)、[应用更新](#应用更新) |
| 包之间的依赖 | [依赖图](#包依赖)和[分层规范](../spec/backend/directory-structure.md) |
| 从点击播放到上报进度 | [播放流程图](#一次播放如何完成) |
| 错误的写入、显示与恢复 | [错误状态图](#播放错误与恢复) |
| 具体源码和测试 | [回归入口](vplay.evidence.md) |

## 系统全景

```mermaid
flowchart LR
    viewer(["观看者"]) --> vplay["Vplay Android"]
    vplay --> emby["Emby Server"]
    vplay -.-> external["外链媒体源（按条目）"]
    vplay --> android["Android 平台"]
    vplay --> github["GitHub Releases"]
    vplay -.-> comments["第三方弹幕服务（可选）"]
```

## 系统上下文

播放和更新检查是两条独立流程。弹幕只在已配置服务并开启时请求。

```mermaid
sequenceDiagram
    actor Viewer as 观看者
    participant App as Vplay
    participant Emby as Emby Server
    participant Danmaku as 弹幕服务
    participant GitHub as GitHub Releases
    participant OS as Android
    alt 浏览和播放
        Viewer->>App: 浏览媒体库并选择播放
        App->>Emby: 请求条目、图片和播放信息
        Emby-->>App: 返回媒体源和轨道信息
        Note over App,Emby: 按所选媒体源从 Emby 或外链地址拉流
        App->>OS: 解码并接入系统媒体控制
        opt 已配置并开启弹幕
            App->>Danmaku: 匹配条目并请求弹幕
            Danmaku-->>App: 返回弹幕
        end
        App->>Emby: 上报播放开始、进度与停止
    else 自动或手动检查更新
        App->>GitHub: 查询最新正式版
        GitHub-->>App: 返回版本和附件信息
        opt 有可校验的新版 APK 且用户确认下载
            App->>GitHub: 下载 APK
            App->>OS: 校验通过后请求安装
            OS-->>Viewer: 提示确认安装
        end
    end
```

## 应用与本地数据

DataStore 保存设备 ID、账号、偏好和首页徽标。应用缓存目录分别存放页面快照、Coil 图片和更新包。播放页面和前台服务共用应用进程，通过 Media3 交换指令与事件。`PlaybackSessionRegistry` 按 `mediaId` 保存会话和所属账号。详见[存储清单](../spec/backend/database-guidelines.md#何时用什么)。

```mermaid
flowchart LR
    viewer(["观看者"]) -->|浏览、配置和播放| app["Android 应用<br/>Kotlin、Compose、Media3"]
    app -->|读写设置与缓存| localState[("本地数据<br/>DataStore 与缓存文件")]
    app -->|媒体库、播放流和进度| emby["Emby Server"]
    app -.->|外链播放流| external["外链媒体源"]
    app -->|匹配与加载| comments["第三方弹幕服务"]
    app -->|版本与安装包| github["GitHub Releases"]
    app -->|密钥管理、解码和安装| android["Android 平台"]
```

## 应用组件

### 账号与设置

`VplayApplication` 持有 `AppContainer`，负责依赖装配。`MainActivity` 通过 `resolveStartupState` 读取会话并选择起始页。`VplayApp` 管理导航、更新提示和会话失效，`VplayNavHost` 向页面的 ViewModel 注入依赖。

```mermaid
flowchart TD
    viewer(["观看者"]) -->|浏览、配置和播放| screens["VplayApp 与页面 ViewModel"]
    screens -->|SessionRepository| accounts["SessionRepositoryImpl"]
    accounts -->|读取和切换账号| sessions["SessionDataStore"]
    screens -->|SettingsStore| settings["DataStoreSettingsStore"]
    sessions -->|读写账号| localState[("本地数据")]
    settings -->|按操作读取偏好快照或保存单项| localState
    sessions -->|保护会话令牌| android["Android Keystore"]
    settings -->|保护弹幕地址和授权| android
```

- **设置读取**　设置页、首页和播放器分别读取所需偏好。设置页按字段合并快照，保留刷新期间的编辑和仍在保存的选择。
- **搜索**　`SearchViewModel` 共享一次会话读取，按账号聚合快照。输入框保留原文，本地打分和远程参数共用 `SearchTerm` 的标准化文本。取消查询不会取消会话读取。
- **详情快照**　先保存基础详情。演员或相似内容变化后从最新页面状态补写，避免重复序列化和覆盖用户操作。
- **地址映射**　启动、网络变化或会话激活时，`AppContainer` 调度 `ServerAddressResolver` 探测内网地址。`ServerAddressRegistry` 只接受最新一轮探测结果。清除当前会话时取消探测并清空映射。
- **会话失效**　收到 401 时，`handleAuthExpiry` 比对当前令牌，清除会话时再次核对，避免旧请求让新账号退出。

### 播放与弹幕

```mermaid
flowchart TD
    screens["VplayApp 与业务页面"] -->|进入播放页| screen["PlayerScreen"]
    screens -->|查询媒体库| repo["EmbyRepositoryImpl"]
    screen -->|发起播放、观察状态| state["PlayerViewModel"]
    screen -->|MediaController| service["PlaybackService"]
    state -->|请求播放会话和条目元数据| repo
    state -->|按条目控制弹幕| danmaku["PlayerDanmakuController"]
    danmaku -->|请求弹幕| source["DanmakuSource"]
    screen --> controls["DanmakuControls"]
    settingsPage["SettingsScreen"] --> controls
    settingsPage --> settingsVm["SettingsViewModel"]
    settingsVm --> editor["DanmakuPreferenceEditor"]
    danmaku --> editor
    editor -->|按字段提交| settings["SettingsStore"]
    settings -->|订阅偏好| editor
    screen -->|条目与偏好| overlay["DanmakuOverlay"]
    overlay -->|一次更新| view["DanmakuView"]
    source -->|读取地址和可选令牌| settings
    source -->|匹配并加载弹幕| comments["第三方弹幕服务"]
    service -->|加载媒体流| emby["Emby Server"]
    service -->|直出 M2TS| packets["M2tsDataSource"]
    packets -->|暂存先到的片尾时钟，按片头归一化| index["M2tsPcrIndex"]
    seeker["M2tsSeekExtractor"] -->|查询与校正| index
    seeker -->|解包或回退搜索| ts["Media3 TsExtractor"]
    service -->|直出流定位| seeker
    service -->|未加密蓝光 ISO| iso["BlurayIsoMediaSource"]
    iso -->|UDF 块读取| ranges["BlurayIsoSession<br/>BlurayRangeReader"]
    ranges -->|预读或等待超时后同步取块| emby
    service -.->|外链条目| external["外链媒体源"]
    service -->|解码与系统媒体控制| android["Android 平台"]
    service --> binding["PlaybackBinding"]
    binding -->|更新同账号凭据| registry["PlaybackSessionRegistry"]
    registry -->|按注册键同步预览凭据| state
    registry -->|检查 HLS 请求的可信地址| mappings["ServerAddressRegistry"]
    accounts["SessionRepository"] -->|活动账号| binding
    binding -->|按媒体和账号绑定| progress["PlaybackCoordinator"]
    progress -->|上报播放状态| repo
    repo -->|发送请求和播放报告| emby
```

页面、`PlayerViewModel` 和 `PlaybackCoordinator` 通过 `EmbyRepository` 访问媒体数据。`EmbyRepositoryImpl` 通过 `EmbyApi` 访问媒体库和播放接口。封面请求只向可信来源发送认证头。

未加密蓝光 ISO 通过 HTTP Range 读取镜像，libbluray 与 libudfread 解析目录、播放列表和索引。正片读取按需返回字节，顺序播放时提前请求下一段。换块等待预读超过 500 ms 时，取消预读并同步读取相同区间。退出会唤醒等待线程并阻止补读。拖动时复用索引和已保留的目录块。详见[蓝光播放规范](../spec/frontend/bluray-playback-guidelines.md)。

Emby 直接提供主片 M2TS 时，`M2tsDataSource` 检测 192 字节包，`M2tsPacketReader` 剥离前缀并按 188 字节逻辑地址记录 PCR。`M2tsSeekExtractor` 先查本次播放的索引，未命中时在 Loader 内按需插值校正。时钟异常、定位没有进展或用完 4 次探测预算时回退到 Media3 搜索。普通 TS 使用默认提取器，ISO 按 CLPI 定位。

直出 M2TS 和 ISO 片段共用 `BlurayTsPayloadReaderFactory`，跳转后可从 H.264 非 IDR 的 I 帧恢复。主片流本身不提供 BDMV 目录导航。

两页共用弹幕控件。各自的 `DanmakuPreferenceEditor` 将本页预览和待保存操作叠加到最新偏好上。滑块松手、切换开关或增删屏蔽词时，DataStore 按本次操作更新同一份偏好。保存失败时当前页提示用户，后续编辑只保存实际改动的字段。

`SettingsViewModel` 分开接收 Dandan API 地址和用户令牌。`PlayerDanmakuController` 重新开启弹幕时优先复用本集已匹配的结果。需要加载时，`AppContainer` 装配的 `DanmakuSource` 从 `SettingsStore` 读取配置，再由 `DandanplayDanmakuSource` 发起请求。未配置时提示设置入口，关闭或切集时取消请求。切集成功立即清空旧弹幕，新条目信息到达后再匹配。回写前核对条目 ID。

### 应用更新

```mermaid
flowchart TD
    screens["VplayApp 与设置页"] -->|启动或手动检查| updates["ReleaseUpdateViewModel"]
    updates -->|预留自动检查时间| settings["SettingsStore"]
    updates -->|ReleaseRepository| release["GitHubReleaseRepository"]
    release -->|查询正式版和下载 APK| github["GitHub Releases"]
    release -->|缓存安装包| localState[("本地数据")]
    release -->|读取安装包和签名信息| android["Android 平台"]
    updates -->|版本和下载状态| dialog["ReleaseDialog"]
    dialog -->|手动打开发布页| github
    dialog -->|处理权限与安装| android
```

1. **检查**　`VplayApp` 启动时发起自动检查，`reserveAutomaticUpdateCheck` 在请求前判断并记录检查时间。设置页手动检查不受自动检查间隔限制。
2. **下载**　新版只有一个已上传的 APK，且文件名、大小和摘要符合[发布要求](../spec/ci.md#正式版更新)时，用户可点「立即更新」。否则只提供手动打开 GitHub 发布页的入口。
3. **校验**　`GitHubReleaseRepository` 校验文件大小和 SHA-256，`verifyUpdatePackage` 检查包名、版本名、递增的版本代码及签名证书。下载失败、取消或校验失败时清理临时文件。
4. **安装**　`ReleaseDialog` 在前台检查安装权限。需要授权时，用户可前往系统设置，返回后继续。校验通过的 APK 由 FileProvider 提供只读访问，用户在系统安装界面确认。

第三方请求不携带 Emby 凭据。弹幕失败只影响弹幕面板，后台版本检查失败时静默结束，手动检查和下载失败时显示提示。

## 包依赖

图中只画五个主要包及单列的依赖装配入口。箭头从使用方指向依赖方，虚线标出需要留意的跨层引用。

```mermaid
flowchart TD
    ui["ui<br/>Compose 与 ViewModel"]
    di["core/di/AppContainer<br/>依赖装配"]
    data["data<br/>外部服务与存储"]
    playback["playback<br/>播放服务与媒体源"]
    domain["domain<br/>模型与 Repository 契约"]
    core["core<br/>网络、日志和工具"]

    ui --> di
    ui --> data
    ui -->|控制器与会话| playback
    ui --> domain
    ui --> core
    di --> data
    di --> domain
    di --> core
    data --> domain
    data --> core
    playback --> domain
    playback --> core
    data -.->|设备能力| playback
    playback -.->|设备能力 DTO、封面校验| data
    domain -.->|SkipMarkers 调用 TicksUtil| core
```

`ui` 对 `data` 的直接引用集中在设置、缓存、首页徽标和弹幕。播放信息请求由 `data` 使用 `playback` 的 `AndroidDeviceProfile` 描述设备能力。

## 一次播放如何完成

1. **进入播放器**　详情页把媒体源、音轨和字幕选择绑定到目标条目。导航创建播放器时通过 `PendingPlaybackOptions` 取出匹配的预选。
2. **准备会话**　`PlayerViewModel.load` 获取会话成功后清除预选，失败时保留给当前条目重试。`EmbyRepositoryImpl.startPlayback` 请求播放信息，允许直放和直接串流，关闭转码。它为流和外挂字幕共用一次内网地址映射，构造 `PlaybackSession`。外链媒体源不附加 Emby 认证头。
3. **交接媒体**　`registerMediaLaunch` 按本次启动的 `mediaId` 登记会话。`PlayerScreen` 中的 `PlaybackMediaEffects` 核对指令 token，通过 `EmbyMediaSourceFactory` 构造媒体项，交给 MediaController。缺少标题时一次请求当前条目及章节，失败时分别补取。先更新本集信息，再加载同季列表。本集缺标题时先复用同季列表，仍缺失才单独查询。加载列表失败时保留本集信息和章节。
4. **播放和渲染**　`PlaybackService` 持有 ExoPlayer 和 MediaSession。视频由 PlayerView 显示，Compose 负责全屏和悬停播控。`PlayerScreen` 按播放状态、窗口、手动方向与防误触锁计算方向。`MainActivity` 忽略退出后或与当前片尾状态不符的请求。字幕选轨、读取和 Cue 渲染分别见[字幕规范](../spec/frontend/subtitle-guidelines.md)。
5. **上报和退出**　`PlaybackBinding` 收到媒体和账号后校验归属，同账号刷新凭据不打断上报。每个加载器绑定自己的媒体注册键，在打开视频、HLS 子列表和分片、外挂字幕或 ISO 区间时，按当前服务器与有效映射解析地址和认证头。预览索引和图片跟随当前注册键的凭据更新。账号不符或注销时停播并回收旧媒体。`PlaybackCoordinator` 按播放轮次上报，片尾停止心跳，原地重播时等待前一次停止请求结束再上报开始。切集前记录旧媒体位置。退出时取消待启动指令，释放会话并恢复当前屏幕的方向策略。

```mermaid
flowchart TD
    options["VplayNavHost 按条目取出预选"] --> load
    load["PlayerViewModel.load"] --> start["EmbyRepositoryImpl<br/>startPlayback"]
    profile["AndroidDeviceProfile"] -->|设备能力| start
    start -->|请求 PlaybackInfo| emby["Emby Server"]
    start -->|PlaybackSession| launch["PlayerViewModel<br/>registerMediaLaunch"]
    launch -->|按 mediaId 登记| registry["PlaybackSessionRegistry"]
    launch -->|发送起播指令| item["PlaybackMediaEffects<br/>核对 token 并构造媒体项"]
    launch -->|异步补齐| metadata["当前条目信息与章节"]
    metadata -->|更新标题和封面| item
    metadata -->|需要同季列表时| episodes["加载剧集列表，失败保留当前集"]
    episodes -->|复用标题，仍缺失才补查| item
    connection["rememberPlaybackConnection"] --> controller["MediaController"]
    item -->|设置媒体并准备播放| controller
    screen["PlayerScreen"] -->|播放或片尾、窗口状态与方向控制| direction["MainActivity<br/>播放页方向请求"]
    controller -->|播放指令| service["PlaybackService<br/>MediaSession 与 ExoPlayer"]
    service -->|按 mediaId 读取会话| registry
    controller -->|绑定 PlayerView| surface["PlayerVideoSurface<br/>视频画面与字幕 Cue"]
    controller -->|轨道事件或快照| tracks["PlayerScreen<br/>reportVideoPath"]
    tracks -->|写入或清除轨道错误| state["PlayerViewModel<br/>onVideoPathFailure"]
    controller -->|事件与前台采样| snapshot["进度、跳过标记和恢复位置"]
    service --> binding["PlaybackBinding"]
    binding -->|核对账号和媒体| registry
    registry -->|按注册键更新凭据| preview["PlayerViewModel 切集与拖动预览"]
    controller -->|传递完整媒体注册键| preview
    binding -->|绑定与释放| progress["PlaybackCoordinator"]
    progress -->|开始、进度、停止| report["EmbyRepository"]
    report -->|上报| emby
```

## 播放错误与恢复

需要暂停播放并显示错误卡片的失败写入 `PlayerUiState.error`。切集请求失败时保留当前条目，通过 `playlistNoticeRes` 提示。实线表示错误处理和用户操作，虚线表示播放器事件触发的状态更新。

```mermaid
flowchart TD
    load["会话请求或起播失败<br/>playbackErrorOf"] --> failure
    player["Media3 播放异常<br/>playerPlaybackErrorOf"] --> failure
    dv["杜比视界解码受阻<br/>blockedDolbyVision"] -->|DolbyVisionUnsupported| failure
    audio["READY 时只选中音频<br/>有可支持的视频轨"] -->|VideoTrackUnplayable| failure
    failure["PlayerUiState.error<br/>PlayerPlaybackError"]
    failure --> card["暂停播放并显示<br/>PlayerErrorCard"]
    card --> detail["查看脱敏后的详情"]
    card -->|允许重试| retry["PlayerViewModel.retry"]
    retry -->|有会话和已记录的位置| recover["recoverPlayback<br/>从记录位置恢复"]
    retry -->|否则，仍有原加载参数| reload["按原参数重新 load"]
    failure -.-> ready["onPlaybackReady<br/>清除非轨道错误"]
    failure -.-> selected["视频轨恢复选中<br/>只清除轨道错误"]
    failure -.-> next["onMediaItemTransition<br/>切换条目时清除旧错误"]
```

- `blockedDolbyVision` 要求视频轨未选中、杜比视界轨格式不受支持，且解码器快照确认缺少对应解码器。
- 视频轨恢复选中后，`onVideoPathFailure(null)` 只清除轨道错误。同一条目刷新媒体信息时保留原错误。

## 状态和生命周期

| 状态 | 持有者 | 更新时机 |
| --- | --- | --- |
| 账号、弹幕地址及授权、检查时间 | SessionDataStore、DataStoreSettingsStore | 跨进程启动保留，按各自的[存储规则](../spec/backend/database-guidelines.md)读写 |
| 更新检查、下载和安装提示 | ReleaseUpdateViewModel | 登录页或主导航页显示。下载任务跟随应用根界面的 ViewModel，关闭弹窗取消未完成下载 |
| 搜索词、候选和请求 | SearchViewModel | 输入变化取消旧请求，页面销毁时释放会话读取任务 |
| 详情页预选 | PendingPlaybackOptions、PlayerViewModel | 导航按目标条目一次性交接，获取播放会话成功或退出后清除 |
| 设置刷新 | SettingsViewModel | 本地读取期间记录编辑字段，快照只更新未编辑的字段 |
| 章节、标题、同季列表 | PlayerViewModel | 切集成功、控制器切换条目或退出时取消旧任务。切集失败和同条目刷新保留原任务 |
| 播放条目、起播指令、错误 | PlayerViewModel | 随播放页面管理，切集时核对目标条目、请求代次及原会话，忽略旧播放实例的过渡通知 |
| 账号与媒体绑定 | PlaybackBinding | 等待首次账号读取。同账号更新凭据，切号和注销释放旧媒体。导航层只停止已捕获的旧注册键 |
| 上报轮次 | PlaybackCoordinator | 片尾停止当前轮次，重播开启新轮次。换媒体或释放时移除监听器 |
| 页面进度 | rememberPlayerPlaybackSnapshot | 播控、跳过标记、恢复位置共享进度。暂停、片尾和后台停止轮询，服务端心跳独立 |
| 会话登记与回收 | PlaybackSessionRegistry | 每次起播使用独立的 mediaId，同账号换令牌时同步通知当前 ViewModel。未交接的会话由 ViewModel 清理，已接管的会话由 PlaybackService 回收 |
| ISO 块缓存和预读 | BlurayIsoSession | 每次准备媒体源时创建。最后一个片段关闭时回收当前响应和预读，释放媒体源时取消在途请求 |
| 直出 M2TS 的 PCR 索引 | M2tsFraming | 先扫尾时暂存原始时钟，读到片头原点后并入索引。同一媒体源的跳转和重试共用，最多 8192 个点。切源时重建，不写入磁盘 |
| 弹幕偏好与预览 | DataStoreSettingsStore、DanmakuPreferenceEditor | 偏好跨启动保留。设置页和播放器各自随 ViewModel 订阅。拖动预览仅在本页生效，快照只用于初始化 |
| 本集弹幕与请求 | PlayerDanmakuController | 关闭时取消请求，重新开启可复用本集结果。切集时立即清空旧弹幕并取消请求，退出时清理 |
| 弹幕排版与测量 | DanmakuView | 重新开启时按最新偏好一次过滤和排版。当前弹幕列表按字号复用文本宽度。更换列表、字号或释放时清空宽度，列表或屏蔽词变化时更新过滤结果。仅调整显示区域且行数相同时沿用原排版 |
| 播控可见性、防误触和播放方向 | PlayerScreen | 手机默认跟随传感器，手动切换后仅在前台等待设备转到目标方向。全屏锁定当前方向，系统分屏只锁触控。解锁、切换内外屏、进入系统管理的窗口或片尾时清除手动选择。片尾按当前显示区更新方向，重播恢复播放策略 |
| 实际播放、系统媒体控制 | PlaybackService | 跟随 MediaSessionService，按媒体项和账号绑定进度上报 |

> **必须** 外部服务、数据存储、组件依赖、播放流程或错误处理变更时，更新本文对应的 Mermaid 图和[回归入口](vplay.evidence.md)。同一组件出现在多张图中时，逐图核对其职责和调用方向。
