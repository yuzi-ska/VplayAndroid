# 后端与接口层规范

本仓库没有独立服务端。这里的“后端”指 Android 客户端内与 Emby 服务交互的数据层、领域层、播放边界和持久化边界。

## 细分规范

| 文件 | 内容 |
| --- | --- |
| [directory-structure.md](./directory-structure.md) | 分层目录、依赖方向、归位规则、命名与文件头注释 |
| [database-guidelines.md](./database-guidelines.md) | 持久化（DataStore）规范；本项目无数据库 |
| [error-handling.md](./error-handling.md) | 各层错误语义、状态机 catch 模式、反模式 |
| [logging-guidelines.md](./logging-guidelines.md) | Logger 门面、级别、不许记清单、凭据与日志出口脱敏（`redactSecrets` 单点） |
| [quality-guidelines.md](./quality-guidelines.md) | 测试模式、验证流程、常见回归与交付检查 |
| [r8-proguard-guidelines.md](./r8-proguard-guidelines.md) | R8/ProGuard keep 规则、release 构建验证、混淆敏感改动规范 |

## 分层边界

- `domain` 放纯 Kotlin 模型和 Repository 契约，不依赖 Android、网络库、DTO 或 DataStore。
- `data` 放 Emby API、DTO、Repository 实现和 DataStore，负责把外部数据映射成 domain 模型。
- `core` 放网络、序列化、日志、DI、设备标识等横向基础设施。
- `playback` 放 Media3 播放、播放上报、设备能力和播放 URL 边界。
- `ui` 不得直接引用 DTO、`EmbyApiImpl`、DataStore 或 OkHttp 实现。
- 设备能力 DTO 和播放封面的可信来源检查涉及跨包调用，见[依赖方向](directory-structure.md#依赖方向)。

## Emby API 规范

- Emby HTTP 入口统一收敛在 `data/emby/EmbyApi` 和 `EmbyApiImpl`，不要按端点新增零散 API 文件。
- Repository 对外返回 domain 模型；DTO 只能在 `data` 层内流转。
- DTO 字段保持 Emby JSON 的 PascalCase 命名，除非服务端字段无法直接映射，否则不额外使用 `@SerialName`。
- 新增 `Fields`、查询参数或 endpoint 时，优先放到已有 query helper 或 Repository 方法附近，避免 UI 拼参数。
- 第三方弹幕使用 Dandan API。每次加载读取一份地址和令牌，所有请求共用。地址为空时不发请求。`danmu_api` 要求自定义令牌放在路径中，由 `DanmakuSourceConfig.requestUrl` 在发送时追加。免授权时省略该段。禁止携带 Emby 鉴权头、记录用户地址、令牌或响应正文。弹幕内容仅存于当前播放器内存。
- GitHub 更新检查只读公开仓库的最新正式 Release，不传登录信息。启动检查的时间戳存入设置 DataStore，手动检查不受 24 小时间隔限制。
- `GitHubReleaseRepository` 按[发布约定](../ci.md#正式版更新)选择 APK。使用固定仓库、标签及附件名构造 HTTPS 地址，只允许一次到 GitHub 附件域名的 HTTPS 跳转。缺少附件摘要时不执行应用内下载。
- 下载流写入应用私有的 `cache/updates/`，限制长度并计算 SHA-256。取消时中止 HTTP 调用，失败或取消清理未完成的包。`verifyUpdatePackage` 检查包名、标签对应版本、递增版本代码和当前签名证书集合。只有校验通过的文件才通过 FileProvider 临时授予系统安装器只读权限。
- 修改弹幕请求或响应时，按[弹幕接口契约](../../danmaku-api.md)同步 Kotlin DTO、请求示例、OpenAPI 路径和 MockWebServer 用例。区分官方字段和兼容服务提供的扩展字段。
- 弹幕优先使用候选的节目链接。链接缺失或校验失败时走集 ID 路径。两条路径的查询参数分别由 `DandanplayDanmakuSourceTest` 覆盖。
- **在途请求必须可取消**：HTTP 走 `Call.enqueue` + `suspendCancellableCoroutine`，取消时 `Call.cancel()`；`DandanplayDanmakuSource.execute()` 在回调线程用 `response.use` 完整读取、解码后才恢复协程，使等待响应头和读取响应体都可取消。不把 Response 从挂起函数返回，避免恢复调度竞态泄漏；不得收到响应头就结束取消绑定。回归分别在响应头延迟、响应体开始读取后取消，断言 Call 已取消且协程及时结束。**不要用阻塞式 `Call.execute()`**。
- **搜索回退先按季号筛选**：`DanmakuRequest.seasonNumber` 非空时，用 `dandanplayTitleSeason()` 识别候选作品标题里的 `第 N 季`（中文零至九十九或数字）、`Season N`、`SNN`；无后缀仅可当第一季，非首季无明确命中则 `NoMatch`。筛选后才走现有作品/集名/年份排名与空候选顺延，不能跨季补弹幕。季号缺失不筛选；文件名直接命中保持原行为。请求仍用既有 `anime`/`episode` 参数。覆盖第二季与同名第一季竞争、目标季缺失、目标季空数据三个场景。
- 弹幕面板通过 `danmakuFailureDetail` 显示 HTTP 状态码或异常类名。日志只写受控路径、状态码或错误类型，避免记录地址中的路径令牌和原始响应。
- 单次弹幕响应上限为 8 MiB，超限时整次请求失败。
- 按作品和剧集排序后，最多尝试 5 个不同集 ID。评论为空或 404 时继续，首个非空结果胜出。若只有空结果与 404，保留首个空结果。全部为 404 时报告失败。其他请求错误立即停止。
- 首页续看使用 `resumeItemsQuery(parentId)` 请求剧集信息和播放进度。限库查询携带 `ParentId` 与 `Recursive=true`。用两个库的不同续看条目验证筛选结果。
- 媒体库入口源头只暴露 Emby `CollectionType` 为 `movies` / `tvshows` 的库；music/photos/homevideos/books/audiobooks/boxsets/playlists 等分支可保留实现但不得进入常规 UI 数据流，后续放开时必须同步测试和本文档。
- 详情页触发播放前必须解析到真实可播放条目：`Movie` / `Episode` 播放自身，`Series` 必须先落到具体 `Episode`，禁止对剧集总 ID 请求 `Items/{Id}/PlaybackInfo`。
- Android 原生真实播放走 strict PlaybackInfo，不伪造播放源；**产品禁止转码**：`startPlayback` 固定 `EnableTranscoding=false`，DeviceProfile 不声明 TranscodingProfiles，流 URL 永不使用 `transcodingUrl`，仅 DirectPlay static 或 DirectStream。
- 保留杜比视界原始 codec。诊断日志同时记录 Media3 支持级别的数字和名称，profile 仅用于定位片源。
- `VideoTrackDiagnostic.blockedDolbyVision` 仅在以下条件同时成立时报告不支持：未选中视频轨、存在 `video/dolby-vision` 轨、解码器快照确认该 MIME 无解码器、Media3 对该轨返回 `FORMAT_UNSUPPORTED_TYPE`、`FORMAT_UNSUPPORTED_SUBTYPE` 或 `FORMAT_UNSUPPORTED_DRM`。超出设备能力或轨道尚在选择时继续等待播放结果。
- 一次轨道事件只取一份 `MediaCodecList(REGULAR_CODECS)` 快照（`currentDecoderSnapshot()`），诊断行与阻断判定共用：构造要向媒体服务取整机清单，不能每个 MIME 造一次；`MediaCodecInfo.getSupportedTypes()` 对非公开编解码器会抛，所以整份快照一次取一次兜。取不到快照必须与「该 MIME 无解码器」区分开，探针失败一律不阻断。`VideoTrackDiagnosticTest` 覆盖已选视频轨早退（含 DV 轨在前后两种排列）、同组备选轨、探针失败、本机有 DV 解码器、无 codecs 串，以及诊断行的展开条数上限。
- `AndroidDeviceProfile` 只声明真能解码的 codec：不得为了让 Emby 判成"可直播"而虚报设备不具备解码能力的格式（如 `dvhe`/杜比视界）。`dts`/`truehd` 已由自构建 FFmpeg 扩展在 arm64 上软解，属真实能力但**按进程内 JNI 装载结果门控声明**，且任何时候都不声明 `dts-hd`（DTS 家族统一由 `dts` 覆盖）；门控判据与 `ac3`/`eac3` 例外见 [音频软解规范](../frontend/audio-soft-decode-guidelines.md)。新增格式前必须有对应解码路径与真机证据。
- 图片 URL、播放 URL、认证 header 必须通过现有 builder/interceptor 处理，不在调用方手写 token 或 `api_key`。
- Emby 返回结构不稳定时，在 `EmbyApiTest` 或 DTO 序列化测试里覆盖裸数组、包装对象、null、数字/字符串混用等真实兼容场景。

## 随机排序与随机播放（2026-08-12 实装）

- 底层统一使用 `domain/random/RandomPermutationEngine`（种子化 Fisher-Yates）：随机排序与随机播放共用算法，但各自持有独立 seed 与排列，禁止共用状态。
- **服务端 `SortBy=Random` 只用于一次性随机取样**（首页精选等），不得作为稳定分页/稳定播放队列的依据：Emby/Jellyfin 的 Random 排序每次请求都重新随机，配 `StartIndex` 分页必然跨页重复/遗漏。
- 随机排序（媒体库"更多"排序下拉）：
  - 客户端维护候选快照（`randomCandidateIds`，确定性排序全量轻量 ID，`EnableImages=false`/`EnableUserData=false`）+ `randomSeed`；种子化排列按页切片，`Ids` 逗号分隔单次回查完整对象，一轮不重复、翻页顺序稳定。
  - 候选绑定当前库：切换库/返回根页清空重建；再次点击"随机"或下拉刷新才换 seed 重建排列。
- 随机播放（媒体库顶栏按钮）：
  - 独立于排序会话生成播放队列，通过 `RandomPlaybackQueueSeed` + `RandomPlaybackQueueRegistry` 以进程内注册表传递（导航只传首个媒体 ID），登出/退出播放页时随 `PlaybackPlaylistRegistry` 一并清理。
  - 队列一旦建立即冻结：片尾自动连播到队尾停止；不得让媒体库页面排序/刷新回写队列。
  - 下一/上一集统一从 `currentItemId`（正在播的内容）推导相邻项（`PlayerViewModel.neighborItem`），不预推下标——切集失败时下标不会与实际播放内容失同步，重复触发按当前项幂等。手动切集优先取消在途自动连播；手动网络切集或 `mediaLaunch` 尚未被 UI 消费时忽略新的上一/下一命令，避免覆盖未播放目标；`randomQueueIndex` 唯一写点在 `switchTo` 成功回写处。
  - 全屏与悬停的 Compose 按钮直接调用 `PlayerViewModel.playPrevious` 或 `playNext`。`PlayerQueueCommands` 让 PlayerView 的前后项命令遵循应用队列，`MediaSession` 直接绑定 ExoPlayer。分别用 `PlayerTransportControlsTest` 和 `PlayerQueueCommandsTest` 检查按钮与命令。
- `Ids` 批量回查与分页并存仍生效（Emby 文档 "This allows multiple, comma delimited"）；每页 ID 数控制在 40 以内，避免 URL 过长（414）。

## 搜索规范（2026-07-03 实装）

- 搜索即 `getUserItems` + `SearchTerm`，不新增 API 端点或 Repository 方法。
- `SearchTerm` 保留原始输入，每次输入只归一化一次。长度判断、本地打分和 `librarySearchQuery` 使用同一份标准化文本。打分和排序见 `domain/search/LibrarySearch.kt`。
- `SearchViewModel` 在进入页面时读取一次会话。输入后等待 500 ms，切换类型或手动重试立即查询。会话未就绪时等待原任务，只有读取完成后才判断是否登录。改词或清空取消上一次查询。失败后暂停自动请求 30 秒，手动重试解除等待。
- 本地即时层来自内容缓存快照聚合（必须按规范化 `serverUrl + userId` 校验），远程返回后按 itemId 去重、统一重打分、**整表替换**，禁止增量插入导致列表跳动。

## Repository 与状态

- Repository 方法只做请求、映射和必要的兼容处理，不保存 UI 状态。
- 续看主位的整剧海报标签随 DTO、领域对象和快照传递，旧快照缺失时按空值处理。优先复用同剧现有标签。手机主内容提交后仍缺图才按剧 ID 补查，写回前核对账号、会话和当前条目，失败保留原内容。
- 横图与主播放按钮通过 `resolvePlaybackPositionTicks` 计算起点。正数且未到片尾的精确位置优先，已看剧集再次观看时也保留真实断点。无有效位置时，已看或播放到结尾从头开始，未看完可按时长与百分比换算。搜索和收藏查询保留时长与用户进度。
- ViewModel 负责合并属于同一 UI 语义的多来源数据，例如分库最新、季/剧集选择；首页“继续观看”以 `Users/{userId}/Items/Resume` 的服务端列表为准，其中可以包含零进度下一集。网络和快照都用 `buildContinueWatchingItems` 保留顺序、按 itemId 去重并限制 20 条，不能以正进度作为成员资格。`Shows/NextUp` 仍用于明确的播放目标或自动连播决策，首页不额外请求或客户端推算下一集。
- 多库续看合并顺序必须显式确定：按 `UserData.LastPlayedDate` 降序稳定排序（无偏移值按 UTC 解析、解析失败垫底），之后才按 itemId 去重与 `take(20)`。禁止用库顺序、请求发起顺序或响应到达顺序充当展示顺序；单个库请求失败时丢该页并记日志，全部失败才向上抛给 `load()` 走“保留旧内容 + 一次性提示”。
- 刷新行为必须可追踪：用户触发刷新才刷新；不要新增静默轮询或自动热更新。
- `PlaybackCoordinator` 成功上报停止后才调用 `PlaybackStateStaleness.markStoppedReported()`。开始、进度及失败的停止上报均不推进版本。页面在版本前进且无刷新任务时发起刷新，启动后再记录版本，保留刷新期间到达的下一次停止通知。收藏确认也可触发定向刷新。
- Stop 上报是 fire-and-forget 且通常晚于退出播放页的 `popBackStack`（首页下一帧就已重新组合），因此跨页失效信号必须是**可重放的版本流**（`StateFlow`），不能用一次性取标，否则中途退出的那一次刷新必然丢失。
- 异常不能吞掉。确实需要容错的支路要返回空集合或保留旧内容，并在调用层停止 loading/refreshing 状态。

## 持久化

- 简单偏好和轻量状态使用 DataStore；不要引入数据库，除非已有明确的离线查询需求。
- DataStore schema 使用小而明确的序列化对象，读取失败要回退为空状态，写入失败不得伪装成功。
- token、serverUrl、用户 ID 等会话信息只走 `SessionRepository`，不要散落到其他偏好文件。

## 测试要求

- API 请求路径、header、query、响应兼容性用 `EmbyApiTest` / URL builder 测试覆盖。
- DTO 字段新增或类型放宽时更新 `DtoSerializationTest`。
- Repository 查询参数和 ViewModel 数据合并逻辑用 JVM 单元测试覆盖。
- 播放 URL 或凭据边界变化必须覆盖同源、相对地址、外部绝对地址三类情况。

## 禁止模式

- 禁止 UI 直接拼 Emby endpoint、图片 URL、播放 URL。
- 禁止 DTO 穿透到 UI 或 domain 契约。
- 禁止新增只有一个实现、没有真实替换需求的接口。
- 禁止为当前没有离线能力支撑的功能提前建数据库或缓存层。
- 禁止把异常 `catch` 后不更新状态、不记录原因、不反馈给调用方。

## 2026-10-11 审查修复契约

- Emby token/header 只发送给配置地址与已验证映射的可信 origin；外部 STRM 保留自身 RequiredHttpHeaders，剥离 Emby 认证头。OkHttp 网络拦截器逐跳检查 origin，跨源/HTTPS 降级剥离 Emby 认证头及复制的本次 api_key。请求头和原始查询中的凭据分开比对，不能因换令牌遗漏旧值；同源及已验证配置/内网地址对保留认证，外源自身参数保留。带 Emby tag 的请求按其配置身份限定映射，不能借其他配置项扩大信任。带请求体的 Emby 请求不允许跳转到不可信 origin，包括登录密码与写入操作，302/307/308 都要拒绝，避免转发密码或伪造写入确认；登录协议错误显示资源化恢复提示。
- Emby API 与弹幕一样，取消覆盖等待响应头、读体与解码，Response.use 在回调线程关闭响应，不把裸 Response 交回协程。
- 人员页并行任务放在 coroutineScope 内，作用域外处理业务失败并传播 CancellationException；重载取消旧任务。
- 每轮播放在首次 READY 且实际播放时发送 Start。片尾发送一次 Stop 并停止心跳，保留监听器供原地重播。重播 Start 必须等上一轮 Stop 请求结束。Progress 和 Stop 等待本轮 Start。切换媒体或销毁时解除监听，已结束的轮次不重复上报。
- `PlaybackBinding` 等待媒体与活动账号，按服务器和用户核对注册项。首次读取尚未完成时等待，确认无会话或账号不符时停止并回收旧媒体。同账号换令牌时，同步更新上报、预览与已有的 Emby 认证头。媒体源固定使用自己的注册键，每次打开视频、外挂字幕或发起 ISO Range 请求时，用同一份快照解析原始地址和请求头。只替换原先属于此账号的查询凭据，保留外链和第三方签名，不重建在途连接。HLS 子列表和分片同样按当前账号的配置地址与有效内网映射校验。每次打开时只替换该播放实例使用过的令牌。对外站和 HTTPS 降级请求移除 Emby 认证头及复制的登录凭据，保留独立签名。用 `PlaybackServiceCoordinatorBindingTest` 覆盖连续换令牌、撤销映射及其他配置项的同源映射。
- 每次起播或通过 PlaybackInfo 重建时分配新的 MediaItem 注册键。同条目、同片源重建时，Service 也释放旧协调器并开始新会话。停止位置与实际播放推进按注册键关联。Service 回收已接管的媒体，UI 回收未提交的起播指令。通过 `replaceMediaItem` 刷新元数据时沿用原键。
- FavoriteStateChanges 仅在服务器确认收藏写入后递增；收藏页可见时消费版本，刷新在途的版本不得丢弃。无需后台订阅或轮询。
- 回归入口：EmbyNetworkSafetyTest、PersonViewModelTest、PlaybackCoordinatorTest、StateRecoveryRegressionTest。
