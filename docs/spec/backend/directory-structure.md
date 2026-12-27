# 目录结构与分层

> 单 `app` 模块，按层分包。本文描述当前真实结构，新代码必须归位到对应包，不新建平行体系。

---

## 分层总览

```
app/src/main/java/com/vplay/android/
├── VplayApplication.kt          # 应用入口，构造并持有 AppContainer
├── MainActivity.kt              # 唯一 Activity：Splash、Edge-to-Edge、窗口方向、PiP 与会话启动
├── core/                        # 横向基础设施，不含业务
│   ├── di/AppContainer.kt       # 手动 DI 容器
│   ├── log/Logger.kt            # 日志门面
│   ├── network/                 # OkHttpFactory、EmbyAuth(+Interceptor)、EmbyHttpException、EmbyImageUrlBuilder、
│   │                            #   SecretRedaction（凭据脱敏单点）、UserFacingErrorMessage（文案 + errorDetail）
│   ├── serialization/AppJson.kt # 全局唯一 kotlinx.serialization Json 配置
│   └── util/                    # TicksUtil、UrlUtil、DeviceIdProvider
├── domain/                      # 纯 Kotlin，零 Android/网络/序列化依赖
│   ├── model/                   # 领域模型（data class / enum / 标记接口 DeviceProfile）
│   ├── repository/              # 契约接口：EmbyRepository、SessionRepository、ReleaseRepository
│   ├── playback/                # 杜比视界解析等播放域纯函数（DolbyVisionPlayback）
│   ├── random/                  # RandomPermutationEngine（种子化 Fisher-Yates）
│   ├── search/                  # LibrarySearch（打分/归一化纯函数）
│   └── query/EmbyLibraryQueries.kt  # 按 collectionType 规范化查询参数的顶层函数
├── data/                        # 外部数据接入与映射
│   ├── emby/                    # EmbyApi、EmbyApiImpl、EmbyUrlBuilder、DtoMappers、ServerAddressResolver
│   │   └── dto/                 # 所有 Emby DTO（@Serializable，PascalCase 字段）
│   ├── repository/              # EmbyRepositoryImpl、SessionRepositoryImpl、GitHubReleaseRepository 和更新包校验
│   ├── session/SessionDataStore.kt
│   ├── cache/                   # ContentCacheStore + ContentCacheKeys + PersistedModels（SWR 快照）
│   ├── danmaku/                 # 弹弹play 协议客户端（不走 EmbyApi）
│   ├── settings/SettingsStore.kt
│   └── home/HomeBadgeStore.kt   # 接口 + DataStore 实现同文件
├── playback/                    # Media3 播放域
│   ├── PlaybackService.kt       # MediaSessionService 与 PlaybackBinding，按账号绑定上报
│   ├── PlaybackCoordinator.kt   # 每轮播放的 Start、Progress、Stop 及重播顺序
│   ├── PlaybackConnection.kt    # MediaController 生命周期 + rememberPlaybackConnection
│   ├── PlaybackSessionRegistry.kt  # 按本次启动的 mediaId 保存会话与请求头
│   ├── EmbyMediaSourceFactory.kt   # PlaybackSession → MediaItem / DataSource.Factory
│   ├── M2tsDataSource.kt        # 直出流包长探测、地址转换和 PCR 采集
│   ├── M2tsSeekExtractor.kt     # 会话内 PCR 索引、插值校正及 Media3 回退
│   ├── BlurayIsoMediaSource.kt  # 未加密 ISO 的发现与分段播放
│   ├── BlurayIsoSession.kt      # UDF 文件句柄、HTTP Range 缓存和顺序预读
│   └── AndroidDeviceProfile.kt  # MediaCodec 能力 profile
└── ui/                          # Compose UI
    ├── theme/                   # Color、Type、Shape、Theme、Motion(时长档位)、SharedTransition
    ├── components/              # 跨屏复用组件：EmbyImage、VplayCard、DeckMedia、MediaItemCard、Loading/ErrorState、CredentialInput、VplaySlider
    ├── navigation/              # VplayApp 根编排、Routes、VplayNavHost、BottomNavBar、SideNavRail
    └── <screen>/                # 每屏一包：login、account、home、library、detail、favorites、person、player、search、settings
        ├── XxxScreen.kt         # Composable 屏幕
        ├── XxxViewModel.kt      # 状态机 + 业务编排
        └── ...                  # 该屏专属组件（ViewModel 工厂已并入 VplayNavHost，不再单开文件）
```

测试在 `app/src/test/java/com/vplay/android/`，包结构镜像 main；共享替身在 `test/FakeRepositories.kt`。

## 依赖方向

> **必须**
>
> - `domain` 只放领域规则和契约。现有 `SkipMarkers` 复用 `core.util.TicksUtil`，不得引入 Android、DTO、网络或存储实现。
> - `data` 实现领域契约，复用 `core` 的网络和序列化工具。`core/di/AppContainer` 负责装配。
> - `ui` 通过领域契约读写业务数据，可使用既有缓存、设置、首页和弹幕接口。禁止直接导入 DTO、`EmbyApiImpl`、DataStore 和 OkHttp。播放页经 `rememberPlaybackConnection` 连接服务，首页只读播放失效信号。
> - `playback` 管理 Media3、设备能力和上报。保留已有跨包调用：`EmbyRepositoryImpl.startPlayback` 读取 `AndroidDeviceProfile`，后者构造 Emby 能力 DTO。`EmbyMediaSourceFactory` 使用 `EmbyUrlBuilder` 检查封面请求的可信来源。新增依赖优先通过领域契约传递。

## 归位规则

| 要加的东西 | 放哪 | 参照 |
| --- | --- | --- |
| 新 Emby 端点 | `EmbyApi` 接口 + `EmbyApiImpl` 加方法，不新建 API 文件 | `data/emby/EmbyApi.kt` |
| 新 DTO | `data/emby/dto/`，`@Serializable` 全 nullable 默认 null | `dto/ItemsDto.kt` |
| DTO→Domain 映射 | `data/emby/DtoMappers.kt` 扩展函数 `toDomain()` | `DtoMappers.kt` |
| 新查询参数组合 | `domain/query/EmbyLibraryQueries.kt` 或 Repository 方法内 | `libraryItemsQuery()`、`librarySearchQuery()` |
| 新 URL 构建 | `data/emby/EmbyUrlBuilder`（图片纯路径在 `core/network/EmbyImageUrlBuilder`） | `buildStreamUrl()` |
| 新偏好/轻量持久化 | `data/` 下按业务域一个文件（接口+实现可同文件） | `data/home/HomeBadgeStore.kt` |
| 新用户设置项 | `data/settings/SettingsStore.kt`（store 名 vplay_settings）+ `ui/settings/` 信息架构 | `SettingsStore.kt` |
| 页面数据快照缓存 | `data/cache/`：key 进 `ContentCacheKeys`，快照进 `PersistedModels.kt` | `ContentCacheStore.kt` |
| 搜索打分/归一化逻辑 | `domain/search/LibrarySearch.kt` 纯函数 | `searchLibraryItems()` |
| 新屏幕 | `ui/<screen>/` 屏幕 + ViewModel + `Routes` 常量 + `VplayNavHost` composable（工厂内联） | `ui/person/`、`ui/settings/` |
| 跨屏复用组件 | `ui/components/`，先搜索已有卡片/Section/空态 | `DeckMedia.kt` |
| 新依赖版本 | 只写 `gradle/libs.versions.toml`，模块内用 `libs.` 别名 | `libs.versions.toml` |

## 命名约定

- DTO 使用 `Dto` 后缀。Repository 实现沿用 `Impl` 后缀或按数据源命名，如 `GitHubReleaseRepository`。页面级 ViewModel 在 `VplayNavHost` 内联创建，跨页面的 `ReleaseUpdateViewModel` 由 `VplayApp` 创建。
- Deck 风格组件前缀 `Deck`（`DeckPosterCard`、`DeckSectionHeader`）；项目级封装组件前缀 `Vplay`（`VplayElevatedCard`、`VplayBrand`）。
- 加载型页面可用 `sealed interface XxxUiState { Loading; Success; Error }`，数据体命名 `XxxUiData`。播放页用 `PlayerUiState` 同时保存会话、加载和错误状态。
- 常量 `UPPER_SNAKE_CASE`：类内放 `private companion object`，文件级用 `private const val`；需要被测试断言的用 `internal`（如 `LIBRARY_PAGE_SIZE`、`HOME_BADGE_TTL_MILLIS`）。
- **不允许单个大文件承载多个职责**：一个文件只做一件事；出现「主屏状态机 + 画面宿主 + 弹层 + 数据翻译 + 覆盖层控件」这类混合时必须按职责拆到同包新文件，而不是继续加行数。参照 `ui/player/`：`PlayerScreen`（状态机与编排）、`PlayerVideoSurface`（PlayerView 绑定与手势）、`PlayerOptionSheets`（弹层分发与样式）、`PlayerTrackOptions`（Tracks→选项翻译）、`PlayerScreenChrome`（加载/错误/覆盖控件）、`PlayerTopBar`、`PlayerQueueCommands`。
- `// region Xxx` / `// endregion` 只用于**同一职责内部**的分段（如 `EmbyApiImpl`、`EmbyRepositoryImpl` 按端点分组），不得拿来给巨型文件做视觉隔断。

## 注释与编码

> **必须** 使用 UTF-8。注释说明功能、约束或异常分支。创建时间、作者、历史行数和已解决问题的过程留在版本历史中。

## 文件体量

- 典型 200-400 行，上限约 800 行；超限先拆可复用组件到 `ui/components/` 或抽纯函数。
- `MainActivity.kt` 只允许保留 Activity 生命周期、启动会话判断和 PiP 等平台协调；Compose 根布局、顶层导航和底栏刷新放在 `ui/navigation/VplayApp.kt`，入口文件目标控制在约 300 行以内。
- 新增页面业务、Repository 请求、筛选排序和 ViewModel 编排不得写入 `MainActivity.kt`；应归位到对应 `ui/<screen>/` 或 `ui/navigation/`。
