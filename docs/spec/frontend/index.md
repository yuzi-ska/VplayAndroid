# 前端规范

适用范围：`app/src/main/java/com/vplay/android/ui` 下的 Compose UI、导航、主题、共享组件和屏幕 ViewModel 使用方式。

## 架构边界

- UI 通过 domain 模型和 Repository 契约访问媒体数据。既有缓存、设置、首页和弹幕接口见[依赖方向](../backend/directory-structure.md#依赖方向)。不直接引用 DTO 或 `data/emby` 实现。
- 已知例外（不要扩大）：`ui/home/HomeViewModel` 直接读 `playback.PlaybackStateStaleness.version`（生产者在 playback，消费方只拿一个 `StateFlow<Long>` 版本号，不碰播放实现与凭据）；新增跨层信号前先确认能否走 domain 契约，参照 `backend/index.md` 的 `startPlayback ↔ AndroidDeviceProfile` 先例。
- 屏幕状态放在对应 ViewModel；Composable 负责渲染和用户事件转发，不直接发起 Repository 请求。
- **一个文件只承载一个职责**：屏幕文件混入「状态机 + 画面宿主 + 弹层 + 数据翻译 + 覆盖控件」时必须按职责拆到同包新文件，参照 `ui/player/`；`// region` 只能用于同一职责内部分段，不得给巨型文件做视觉隔断。完整体量与归位规则在 [目录与分层](../backend/directory-structure.md)（该文件同时约束 `ui/` 命名）。
- 跨屏导航只走 `Routes` 与 `VplayNavHost`，不要在屏幕内部拼路由字符串。
- `MainActivity` 只处理平台生命周期、启动状态和 PiP；`VplayApp` 处理 Compose 根布局、顶层导航和底栏刷新；Screen/ViewModel 处理各自业务，不把多个屏幕模块塞进入口文件。
- 媒体库这类同一 tab 内的 drill-down 优先用本地 ViewModel 状态处理，避免重复压入同一路由导致返回栈混乱。

## Compose UI

- 播放画面横向滑动的 Emby 时间缩略图遵循 [滑动预览](seek-preview.md)：仅手势期间取当前帧，无图保留秒数，取消不 seek，切集不复用旧图。
- 缩略图索引必须是显式状态机，不能用 `null` 兼表「还没查」和「服务端没有」：`NotLoaded`（未查询，唯一初始态）/ `Loading`（请求进行中，不重入）/ `Unavailable`（服务端 204/404/空列表明确无索引，**终态**，本次播放不再请求）/ `Failed`（超时、网络、5xx、解析失败，不是终态，下一次手势可再试一次）/ `Ready`（可渲染）。加载中被手势取消（松手、`active` 变 false）必须回滚到 `NotLoaded` 并把取消异常重新抛出，**不得停在 `Loading`**：停住后 `canAttempt` 永远为 false，本次播放内再也出不了缩略图（`SeekIndexLoader.attempt`）。

- 优先复用 `ui/components`、`ui/theme` 中已有组件和尺寸常量；新增组件前先搜索相同卡片、海报、Section、空态是否存在。
- 固定形态的 UI 必须有稳定尺寸：海报用 2:3，横图用 16:9，底栏和图标按钮使用明确尺寸，避免刷新或长标题导致布局跳动。
- 媒体库库内排序（名称 / 最近添加 / 随机 / 年份 / 评分；默认按名称升序 `NAME + ASCENDING`，不保留与名称排序重复的「全部」项）放在顶栏「更多」菜单，不在正文显示 FilterChip；绑定 `LibraryUiState.Success.sortMode` 与 `sortDirection`。
- 图片统一走 `EmbyImage` 或已有 Deck 组件，不直接拼 Emby 图片 URL，不在 UI 中携带 `api_key`。
- 缺失字段时隐藏对应文案，不显示假分类、假数量、假评分。
- 自适应屏幕布局：竖屏手机优先覆盖 `360–430dp`（底栏导航 + 2 列/3 列紧凑卡片）；`≥600dp` 平板/折叠屏展开态自动切为左侧 `SideNavRail`、3/4/5 列海报网格与居中阅读限宽。

## 交互与视觉

- 首页、媒体库、详情页使用项目已有 Deck 风格：克制阴影、8-14dp 圆角、紧凑信息层级、横滑列表保持稳定高度。
- 刷新入口统一用下拉刷新；除错误重试外，不新增独立刷新按钮。
- 有真实返回目标但不适合占正文空间的动作放入右上角更多菜单。
- 顶层 tab 使用 Navigation 多返回栈；tab 内部状态切换不要额外 `navigate()` 到同一个 destination。
- 媒体库外部 `viewId` 只按 `NavBackStackEntry.id + viewId` 初始化一次；返回根页必须清空 `pendingViewId` 并使旧请求结果失效。
- PiP 只允许在真实播放已开始且 Media3 处于播放活跃状态时开启；加载中、错误、未播放或已暂停状态不得自动进入小窗。
- 共享元素、动画和颜色只使用 `ui/theme` 已有节奏；没有明确用户价值时不新增动画。

### 折叠屏与播放器布局

操作步骤见 [播放与折叠屏](../../usage/playback.md)。

- 主界面按显示区的有效短边选择方向。`MainActivity` 取 `Configuration.smallestScreenWidthDp` 和最大窗口短边（换算成 dp）的较大值。小于 `600dp` 时固定竖屏，达到 `600dp` 时跟随系统。这样外屏展开时，即使应用窗口暂时被系统缩窄，也能识别内屏尺寸。
- 手机和合盖外屏的播放页默认请求 `SENSOR`，主界面保持竖屏。旋转键临时切换横竖屏，设备转到目标方向后恢复跟随。只在手动覆盖期间且播放页处于前台时监听角度。检测到折痕或有效短边达到 `600dp` 时默认使用 `UNSPECIFIED`，旋转键第二次点击恢复系统策略。
- 全屏防误触锁同时请求 `LOCKED`，保留正向或反向横屏。解锁时清除手动覆盖，恢复当前显示区的默认播放方向。切换内外屏策略、进入悬停、画中画或多窗口时清除旧锁。系统分屏隐藏旋转键，锁和解锁只控制触控，读屏提示同步切换。
- 片尾隐藏锁和旋转键并清除手动方向。片尾和退出均恢复主界面系统栏。片尾仍按当前显示区更新方向，手机和外屏竖屏，内屏和大屏跟随系统，悬停或系统管理的窗口保持 `UNSPECIFIED`。退出后忽略播放页请求。
- 在片尾依次展开、合盖并重播，核对方向请求和控件恢复。进入系统分屏后检查旋转键隐藏、触控锁可用，退出分屏后检查全屏旋转键恢复。
- 回归时分别在系统锁定竖屏和自动旋转下横放、反向横放、竖持，核对实际画面、锁定和解锁前后的系统开关及锁定角度。检查角度期间用坐标点击和截图，避免 UI 自动化工具冻结旋转。外屏手动转横屏后展开并水平半折，检查悬停布局和合盖恢复。
- `resolvePlayerFoldableMode` 在水平半折、普通单窗口、非 PiP 且折痕上下各有至少 `180dp` 空间时启用悬停布局。上半屏显示画面、字幕、弹幕和视觉反馈，下半屏的 `PlayerTabletopControls` 处理手势和播放设置。手动切回全屏后，本次半折保持全屏，展平后清除覆盖状态。
- 全屏和悬停切换时，`PlayerVideoSurface` 与 `DanmakuOverlay` 留在原来的容器里，只调整视频区域的高度。画面比例按视频容器本身的宽高计算。Debug 包的播放顶栏提供「模拟悬停分屏」，姿态变化可查看 `PlayerFoldable` 日志。
- 沉浸播放时，顶栏从 `displayCutout` 读取顶部边距。横屏时左右挖孔边距不加到顶栏。片尾显示系统栏时，再把状态栏高度纳入计算。`VplayApp` 的 `KeepWindowInsetsActive()` 在控制栏隐藏时继续监听边距。

### 账号入口

- 账号管理只从首页右上角头像打开 `ModalBottomSheet`，设置页不再展示账号列表或退出账号入口。
- 会话为空时的登录页必须提供「本机账号」聚合入口（一行卡片：标题 + 已保存 N 个账号 + 箭头），**不得把账号平铺成 chip/网格**（账号多时会挤满登录页）；点击打开 `ModalBottomSheet`，账号列表用 `LazyColumn` 在弹层内滚动（`heightIn(max = 420.dp)`），每行头像 + 别名/用户名 + 服务器主机。点选只预填服务器地址与用户名并聚焦密码框；长按行弹确认框删除本机记录（不影响服务器账号），删空后收起弹层并隐藏入口。密码不持久化，不提供免密进入；账号列表读取失败只显示空列表，不阻塞手动登录。
- 首页整屏错误态（`HomeUiState.Error`）必须同时提供「账号管理」次要操作，复用同一个 `AccountSheet`；账号入口不得只存在于 Success 内容布局里，否则会话失效/网络错误时用户无法切号或退出（2026-11-04 修复）。
- BottomSheet 必须显示当前账号、已保存账号、添加账号、编辑、删除和退出当前账号；头像优先使用 Emby 用户头像，失败时回退到账户首字母或账户图标。
- 账号切换、修改当前账号凭据和删除当前账号都必须先清理旧账号内容/图片缓存；清理失败时保留原会话并显示错误，成功后才发布账号变化并重新加载首页。
- 编辑当前账号时**只要密码非空就必须重新认证**（`authenticateByName`），成功后发 `AccountChanged` 触发首页 `resetForAccount()` + `load()`；只改别名且密码为空才走 `AccountUpdated` 的轻量替换。首页处于 `Error`/`Loading` 时收到会话更新也必须真正重载，不能因状态不是 `Success` 就静默返回（2026-11-21 修复）。

### 凭据输入（2026-11-07）

- 密码框必须**同时**给 `KeyboardType.Password` 与 `autoCorrectEnabled = false`（共享常量在 `ui/components/CredentialInput.kt`，界面里不得再写字面量）。Compose 1.11.3 里 `KeyboardType.Password` 只把 `inputType` 设成 129，`autoCorrectEnabled` 默认 true 时再 `|= 0x8000`(AUTO_CORRECT)，只给 keyboardType 等于「密码变体 + 自动纠错」，IME 仍会按普通文本纠错/学词。用户名框同理只关自动纠错，不改键盘类型。
- **不得删除 `PasswordVisualTransformation`**：`isPassword`（无障碍掩码 + 禁止复制菜单）来自它而不是 keyboardType，删了明文就能进剪贴板。自动填充语义用 `Modifier.contentType(ContentType.Password/Username)` 声明——Compose 1.11.3 的 `KeyboardOptions` 没有 `contentType` 参数。
- 服务器地址是 `http://` 时，登录页与添加账号表单必须在输入框下方明示「不安全连接：密码与令牌将以明文传输，建议改用 https」；本机账号列表不得剥掉协议前缀，http 项要标「明文」（`serverUrlDisplayLabel`），不许把风险藏起来。
- 明确不做：`FLAG_SECURE`（用户就没法截图反馈登录失败）、`IME_FLAG_NO_PERSONALIZED_LEARNING` 的 hack（Compose 无通道，AOSP 自己承认不是保证）、第三方输入法提示（挡不住恶意 IME，只是噪音）、密码 `String` 清零（Compose 侧做不到，收益为零）。

### 会话失效（401；2026-11-04）

- Emby 禁用用户会**吊销 access token**，重新启用后旧 token 仍永久 401，重试不会自愈，必须重新认证（Emby 社区确认；真机 2026-11-04 复现）。
- 已认证请求（`EmbyAuth.accessToken != null`）收到 401 时，`EmbyApiImpl` 通过 `onAuthExpired` 上报该 token；登录探针/凭据错误（无 token）的 401 不得当作会话失效。
- `AppContainer.authExpiryTokens` 是唯一跨层信号，必须 `replay = 1`：启动预热的内网探测可能在 VplayApp 订阅前就收到 401，不重放会丢事件。`VplayApp` 收集后交给 `handleAuthExpiry`，**只有失效 token 仍等于当前会话的 `accessToken`** 才 `clearSession()` 并登出；比对既保证重放幂等，也防止重新登录后晚到的旧 401 踢掉新会话。清会话失败仍必须登出——死 token 留在本地只会让后续每个请求继续 401。
- 登出只有一条通道 `VplayApp.endSession(expiredSession)`：账号退出（`onLoggedOut` → `onSessionEnded(false)`）与 401 会话失效共用，`VplayNavHost` 不再自己做注册表清理和 `navigate(LOGIN)`。两条路径各导航一次会把返回栈推平两遍，重放事件还会二次 Toast。
- 顺序固定：清会话 → 清播放列表/随机队列注册表 → 停播放（`stopPlaybackForSessionEnd` 复用 `stopPlaybackForExit` 的临时 MediaController 路径）→ 仅 `expiredSession` 时 Toast → 唯一一次 `navigate(LOGIN){popUpTo(0){inclusive=true}}`。停播放不能省：被踢回登录页时媒体服务还在前台放，用户会听到上一个会话的声音。
- 切号和登出通过 `stopPlaybackForSessionEnd` 捕获当时需停播的旧媒体注册键。重新认证仍刷新首页，同一服务器的同一用户保留有效播放。控制器迟到时只允许停止捕获的目标，不得停止后来启动的媒体。切号失败保留原会话。
- 401/403 的首页错误文案按类别中文化（「登录已失效，请重新登录」/「服务器拒绝访问，请稍后重试」），不得把 `HTTP request failed: ... (status 401)` 原文直接当主文案。
- 401 只做清会话回登录，不自动重试、不保留死 token；已保存账号列表保留，重新登录后按 `serverUrl + userId` upsert 同一账号并拿到新 token。

### 收藏页

- 收藏根页使用单个纵向列表，各分类横向预览。电影和剧集分类页用海报网格，单集分类按剧分组纵排。进入详情、分类或播放时保存点击瞬间的列表位置和顶栏偏移，返回时优先恢复这份位置，避免退场时窗口变大使列表底部偏移。
- 收藏页不提供用户可见的分类和排序控件，只展示真实 `Movie`、`Series`、`Episode`，并按媒体类型分组以匹配卡片布局。
- 收藏「单集」二级页必须按所属剧集分组：`DeckSectionHeader` 显示剧名（`groupFavoriteEpisodes`，键 = `seriesId` → `seriesName` 降级），组内按季/集号升序；组间按剧名拼音序（`Collator.getInstance(Locale.CHINESE)`，禁码点序——会把中文剧名排乱）；`seriesId/seriesName` 都缺失的个例归「其他单集」并置底。收藏接口 Fields 必须显式请求 `SeriesId/ParentIndexNumber/IndexNumber`（服务端对 Episode 默认不保证返回）。根页「单集」预览区保持横向最近预览，不分组。
- 单集横向卡片按可得字段显示剧名、季集号、年份和评分；缺失字段隐藏，不填充固定假数据。收藏角标在收藏页卡片与详情页单集行显示（后者见「播放列表与底栏刷新」）；其他可播放横图也按真实收藏状态显示。
- 收藏页统一接入下拉刷新；刷新时保留现有内容和滚动位置，失败时保留旧内容并显示可消费的错误状态。

### 播放列表与底栏刷新

- 播放列表只组织当前剧集的当前季，使用 `PlaybackPlaylistSeed` 传递集元数据，不把播放源或凭据放进路由。
- 随机播放队列候选必须只含可播单元：`libraryPlayableIndexQuery`（Recursive + `IncludeItemTypes=Movie,Episode`，剧集库自动展开为全部单集）。禁止把随机排序的展示快照（`randomCandidateIds`，剧集库含 Series）复用为播放队列——`Series` 不是 `IHasMediaSources`，服务端 `Items/{id}/PlaybackInfo` 直接 500（`Unable to cast 'Series' to 'IHasMediaSources'`，2026-10-06 真机实证）。
- 剧集详情季列表在 ViewModel 层按 `IndexNumber` 去重并排序；缺少季号时才回退到季 ID，不能只按 ID 去重。
- 详情页集卡片预览图优先本集图：`Thumb` → 本集 `Backdrop` → 本集 `Primary`；仅本集完全无图时才回退父级 Backdrop，禁止用系列海报替代有封面的单集。
- 详情页 People / Similar 为次级区块：加载失败时隐藏对应区块，不得整屏 Error。
- 详情页滚动语义（首帧就位，禁止二次跳转）：外部入口（收藏/首页/媒体库）**新进入一律首帧显示顶部**——`DetailScreen` 用 `rememberSaveable` 标志区分「新 entry 首次进入」与「下钻返回」，新进入时 `NavigationScrollState.clear(detail:{itemId})` 丢弃进程级旧快照、initial 位置同步求值为 0；页内下钻（单集/相似/人员/播放/所属剧集）返回同一 entry 时才用快照恢复原位置。定位只允许走 `initialFirstVisibleItemIndex/Offset` 与 LazyListState saveable 恢复，禁止 `scrollToItem`/`animateScrollToItem`/"先渲染后滚动纠正"。
- 竖版海报进入对应详情。已看用右上角对勾，部分播放的竖海报用右上角三角状态图标与底边 3dp 进度条，不叠加可点击的播放键。已看和收藏角标不得互相遮挡。只有活跃单集进度的剧集保留向整剧回填进度的行为。
- 首页续看、横向选集、全部剧集、搜索、收藏和演员作品复用 `PlayableThumbnail` 与 `DetailLink`。横图整块可播放，右下角只放一个播放图标，收藏在左上、已看在右上、进度在底边。标题行显示箭头，点击进入对应详情。图和文字各自响应点击并提供读屏动作，横滑不得触发播放。
- 单集详情的当前集用边框和选中语义标识，不显示「当前」。本页当前集标题不可点，在全部剧集里点当前集标题返回当前详情。两处点图都直接播放。点击另一集不得沿用原集的源或轨道。
- 从详情点图起播按被点单集和当前季完整原始列表构建播放列表，禁止使用过滤、倒序后的列表。首页、搜索、收藏和演员作品只传条目与断点，让播放器异步补齐列表。演员作品页返回时保留同一会话、同一演员的旧列表直到刷新结束，按单集 ID 懒加载各行。退出后保留来源页位置、检索和预览条件。
- 详情页分节标题（演职人员/季/剧集/章节/相似推荐）统一 `vertical = 12.dp` 内边距（2026-10-06 由 8dp 调大：用户反馈分类间距过小；属排版微调，不改 item 数与简介区块）。
- Emby `GET /Shows/{id}/Episodes` 与 `GET /Shows/{id}/Seasons` 必须显式带 `UserId`（官方契约 `MediaBrowser.Api/TvShowsService.cs` 的 `GetEpisodes`/`GetSeasons`：服务端用 `UserId` 取 user 填充 UserData）；缺参时响应条目 `UserData` 全为 null，单集或季海报的进度/已看无法渲染。
- 剧集详情页切换「已播放」：Emby 会把已看级联到整剧所有单集，成功后必须重拉当前季单集并重算 `playbackTarget`（`refreshSeriesEpisodesAfterPlayedToggle`，resumeEpisode 置空——标记已看后服务端 Resume 已消失，旧 target 的进度非真值）、写快照，使单集角标/顶部进度/「继续播放」与"下次重进"同源；重拉失败保留旧列表只记日志，不回滚已生效的已看。收藏/已播放的失败回滚必须留 `Logger.w`（静默回滚会表现为"点了没反应"）。
- 已播切换从用户操作开始递增请求代次，旧确认、失败回滚和级联刷新不得覆盖新操作；级联刷新等待正在进行的切季完成，随后复用单集请求代次，晚到结果不得覆盖更新的季选择、单集列表或快照。
- `playbackTarget` 改变（初次加载、切季、已播级联刷新）统一调用 `ensurePlaybackStreams`：新源返回前同步清空旧 `mediaSources`、源 ID 和轨道索引，并取消旧轨道请求；成功/失败提交均校验目标，取消后的晚到结果丢弃。目标未变且轨道已加载时保留用户选择，不重复请求；无可播目标时清空选项并停止 loading；轨道重载失败保留新目标，但不能恢复旧集选项。
- 详情页「相似推荐」固定为页面最后一个区块：剧集页在季/单集区之后，电影/单集页在章节区之后。
- 单集详情必须提供可见的「所属剧集」入口；导航优先 `popBackStack` 到栈内 Series，否则再 `navigate`。系统返回键语义保持「上一页」。
- 详情头图延伸到状态栏后方，顶部按钮避让系统栏。横图等比铺满，单集优先本集背景或横向剧照，只有竖海报时用深色背景衬托完整前景。滚动后顶栏显示片名，离开详情或进入集列表预览后恢复状态栏图标样式。
- 播放按钮上方只放影片信息和续播进度。轨道选项在播放按钮下方加载，不能把播放按钮向下推。简介超过四行才显示「查看全部」。标记全剧已看或未看必须先确认影响范围，取消时不能写入服务端。
- 剧集总页和单集页在播放操作区之后、简介之前展示横向选集区（`DetailEpisodeSection`），整个选集区算一个列表项。多季使用横向季选择器。切季时显示加载进度，失败时保留原季、原列表和播放目标并提供重试，成功返回空列表才显示「本季暂无剧集」。刷新同一季且已有可用列表时，保留原列表，不插入占高的加载条。已有播放目标时，补集期间轨道仍在等待加载，不得短暂发布空轨道完成态。`SeasonRequest` 仅描述请求状态，不写入磁盘。
- 外部新进剧集优先展示续播季。从单集返回同一详情页，刷新后仍保留用户浏览的季。顶部续播目标独立解析，不能按浏览季重写。点剧集总页单集卡的标题进入单集详情，点「全部 N 集」打开同季预览，可按集号、标题、简介搜索并切换正倒序。
- 单集详情展示所属季的横向剧集列表（`SeasonEpisodesRow`）：`getUserItem` 与 `fetchSeasonEpisodes` 均显式请求 `SeasonId`，复用 `fetchSeasonEpisodes` 异步补齐并在首帧经 `initialFirstVisibleItemIndex` 定位到当前集（禁止渲染后 `scrollToItem`）；缩略图与进度/已看/收藏角标复用 `PlayableThumbnail`，卡片底色、当前集边框与进度条统一随详情页莫奈采样 `accentColor` 派生（仅海报无可用取色时自然回退主题 `primary`，不得硬编码默认蓝色）；点击集区域标题（「第 N 季 · 剧集  全部 M 集 >」）进入同季剧集预览页（`EpisodeSeasonPreviewPage`，通过 `rememberSaveable(itemId)` 维护页内二级视图，提供所属剧集/季信息头部卡片、正序/倒序筛选器（默认正序）以及并排的页内单集搜索框（搜索范围仅限当前季单集标题/集号/简介，不跳转独立搜索页））；点击同季其他集标题保留当前详情栈帧并 push 目标单集（禁止使用 `popUpTo(detailRoute){ inclusive = true }`，否则同路由模板会连带弹空上层详情栈导致进入错误页后按返回直接退回主页而非原来的页面）；本集切换收藏/已播同步更新列表中对应条目的 `userData`（含失败回滚），`detailListItemCount` 与 `PersistedDetailSnapshot` 同步覆盖。
- 详情顶栏返回旁提供首页图标（`navigate(HOME){ popUpTo(HOME) }`）；有中断进度时主按钮为「继续播放」并显示进度条与时间，进度绑定 `playbackTarget`。剧集总详情同时支持 0 进度续播（如 E1-5 已看、E6 尚未开始）：`loadSeriesResumeEpisode` 保留 `Items/Resume` 的 0 进度未播集并在为空时兜底 `Shows/NextUp`（带 `UserId` + `SeriesId`），`resolveDetailPlayback` 按「当前季中断集 → 有效服务端 Resume/NextUp → 当前季最后已看集后的首个未看集 → 当前季首集」解析并输出 `isPlaybackTargetResume`；新进页面默认选季优先续播集所在季；0 进度续播直接复用有进度的显示样式（`detailPlaybackProgressLabel(..., includeZeroProgress = true)` 输出 `S#E# · 0:00 / 总长` + 同款 `LinearProgressIndicator` 0% 轨道 + `继续播放 S#E#` 主按钮）；跨季浏览其他季时保留全剧续播目标，且 `buildDetailPlaybackPlaylistSeed` 仅在目标属于当前已加载季时复用 `episodes`。
- 单集详情元信息显示 `S#E#`（无空格），与集列表格式一致。
- 详情起播前视频源/音轨/字幕快捷入口仅在有可切换项时显示，无则完全隐藏；选择通过进程内 pending 选项交给播放页。
- 常规全屏的播放列表、音轨和字幕从顶栏的独立图标打开。悬停时从下半屏打开。音轨有两种或更多选项时显示切换入口，有字幕轨时显示字幕入口。
- 播放器常规全屏与折叠屏悬停态统一使用纯 Compose 播控（`PlayerView.useController = false`，零淡入淡出动画以保 120Hz 掉帧预算，不再使用原生 XML `PlayerControlView`）。常规全屏采用现代流媒体左下角布局：画面中央零遮挡，顶部全宽带缓冲进度条，左下角固定 `[上一集][播放/暂停][下一集]`（首尾/无队列置灰不隐藏，保按键落点稳定，无 `<500dp` 隐藏限制）+ `≥560dp` 快退/快进 10 秒 + 时间戳，右下角 `[锁屏][旋转][设置]`。
- 播放器画面手势由 `PlayerVideoSurface` 内的 `GestureDetector` 与 `PlayerScrubGesture` 统一承担：单击在抬手瞬间（`onSingleTapUp`，零 300ms 延迟）立即切换控制栏显隐；双击按横向分区处理——左右各 `20%` 窄边缘快退/快进 10 秒（恢复双点前控条显隐态、`700ms` 内同侧连点累加并显示边缘胶囊提示），中央 `60%` 区域双击暂停/继续（暂停常显、恢复即隐，零闪烁）；长按画面进入 `2x` 临时倍速（松手/切后台/切集/锁屏立即恢复原速）；横向拖动支持缩略图预览与上滑取消。
- 「设置 → 弹幕 → Dandan API」分开填写服务地址和可选用户令牌。令牌使用 `PasswordKeyboardOptions` 与 `PasswordVisualTransformation`。改地址清空草稿中的令牌，取消保留原配置。列表只显示主机和端口，HTTP 明示风险。含路径的旧地址不回显，提示更换时分开填写。操作见[使用指南](../../usage/setup.md)。
- 「设置 → 关于」允许手动检查正式版更新。自动检查失败静默结束，播放和画中画期间不弹更新对话框。检查版本只读取元数据，用户点「立即更新」后才开始下载。没有可校验附件时仅提供手动打开固定 GitHub 发布页的入口。
- 下载中显示进度并允许取消。下载或校验失败留在弹窗，提供重试。校验通过后仅在前台打开一次系统安装界面。缺少授权时由用户进入系统设置，返回后重新检查权限。取消安装后等用户点「继续安装」。
- 弹幕入口常显（未配置服务时也让用户进面板看到原因），图标 tint 表达开关状态；弹幕图层插在画面之上、跳过按钮与顶栏之下，PiP 不挂载，`onTouchEvent` 恒 false 保证触摸穿透，且 `importantForAccessibility=no` 不进 TalkBack 树。
- 设置页与播放器共用 `DanmakuControls` 和 `DanmakuPreferenceEditor`。两处都能调整开关、字号、密度、不透明度、显示区域、速度和屏蔽词。滑块本地预览，松手保存。开关和屏蔽词立即保存。两页订阅同一份偏好，返回已打开的设置页无需手动刷新。服务地址只在设置页填写，下次加载弹幕时生效。
- `resolvePlayerOptionSheetPresentation` 在悬停时用 `Embedded` 把面板放进下半屏。常规全屏窗口宽度达到 `600dp`，或横向窗口至少 `500dp` 宽时，从右侧打开 `SideDrawer`。其余窗口从底部打开 `BottomSheet`。
- 右侧面板的宽度取窗口宽度的 42%，再限制在 `280–360dp`。面板内容按 `End` 和上下边缘的导航栏与挖孔留白。横屏左侧有挖孔时，标题和选项仍与面板左缘对齐。点面板外的区域或按返回键可关闭，滑动时保持打开。展开面板时隐藏画面上的播放控件和跳过按钮。
- 面板内容超出可见范围时固定标题，滚动主体。列表使用 `LazyColumn`，较长的设置内容使用 `verticalScroll`。右侧抽屉拦截穿透时在 `PointerEventPass.Main` 做命中判断并保留子项的手势事件。
- 普通页面在 ON_STOP 时按播放意图暂停正在播放或缓冲的媒体。保留手动暂停和片尾状态，PiP 继续播放。后台到达的起播指令等页面可见再消费。
- 进度条、跳过标记和恢复位置共享 `rememberPlayerPlaybackSnapshot`。同一批 Media3 事件只采样一次。仅前台有播放意图且处于就绪或缓冲时轮询，拖动时不覆盖预览。暂停时仍响应显式 seek。
- 应用队列可用性复用冻结列表的当前下标，查询命令集时每个方向只检查一次。系统 MediaSession 继续绑定单媒体 ExoPlayer，不将系统上一项、下一项解释为剧集切换。
- 暂停后从息屏或后台回到同一条目时，`PlayerScreen` 在 `ON_START` 重连已断开的控制器，恢复所记进度和片源并保持暂停。全屏、悬停控制台与中央双击统一通过 `toggleOrRecoverPlayback` 恢复播放。恢复与切集共用取消和 `switchToken` 检查。
- 恢复期间合并显式播放请求，复用在途的 PlaybackInfo 请求或待提交起播指令。已就绪的有效零点以及确认跳转到的 `0ms` 可以覆盖旧进度。未就绪或断连时保留旧进度。前台自动恢复窗口在当前条目完成一次重试或 Service 确认进度推进后结束。
- 切集成功时立即清空上集弹幕并取消其请求，不能等新标题返回。控制器传递完整 `mediaId`，先排除旧起播实例的回调。真正换条目时取消旧标题、章节和季集列表任务。同条目刷新媒体信息保留这些任务。
- 切集请求返回时，原注册项已释放就丢弃响应。同账号更新令牌时，新媒体与后续章节、列表请求使用最新凭据。直达剧集缺名时优先复用同季列表的当前集，仍缺名才补查一次。
- 拖动预览按本次起播的媒体注册键校验归属。同账号更换令牌时，索引和图片使用新凭据，切集或退出后丢弃旧结果。
- 退出或切集时作废未提交的起播指令并清理对应注册项。Compose 调用 `setMediaItem` 前，按指令 token 核对 ViewModel 的最新状态。
- 播放器和设置页的参数滑块统一用 `ui/components/VplaySlider`。只有横拖改值，点按和竖滑不改值、不消费手势。拖动时只预览变化的档位，即使抬手才越过横拖阈值，也按最终坐标预览再保存一次。从未改变档位时不保存。手势取消只提交最后一次有效预览。用 `VplaySliderGestureTest` 覆盖最后一段位移只随抬手到达、同档移动、取消和竖滑。
- `VplaySlider` 外观必须复用 Material3 官方 `SliderDefaults.Track` / `SliderDefaults.Thumb` 渲染，不得自绘仿制（自绘版本已因外观不符被回退）。Track 必须显式传 `thumbTrackGapSize = 8.dp`（= 官方 HandleWidth 4dp/2 + ActiveHandleLeadingSpace 6dp）：官方靠内部状态 `sliderState.thumbWidth` 计算留空，应用层写不进去，缺省时留空偏小、最小/最大刻度点会顶到轨道圆角边缘，与原版外观不一致。
- 弹幕「显示区域」范围 10%～100%，步长 5%，默认 80%。10% 固定在视频顶部共用一条轨道。其余档位按视频高度和所选字号计算能容纳的整行数，至少一行。裁剪范围要容纳整行和上下描边，以视频边界为限。改变区域或切换横竖屏时保持用户字号。
- 排版前同步测量、填充和描边画笔的字号，按新字号算基线。文本宽度只在当前弹幕列表和字号内复用，切集、换字号和释放时清空。条目与偏好在一次调用中交给 `DanmakuView.setDanmaku`。屏蔽词或列表变化时重新过滤。关闭时修改字号和屏蔽词，重开时只测量通过筛选的文本一次。仅调整区域且整行数相同时复用排版。改动后跑 `DanmakuPreferencesCodecTest` 和 `DanmakuViewTest`，检查重复测量次数。竖屏播放宽银幕视频，用 160% 字号比较 10%、15% 和 80% 下同一条弹幕，检查字形尺寸、首帧和描边。横屏用 60% 字号同时显示多条弹幕，确认 10% 仍只有一排，15% 有空间时恢复多排。重进播放器核对两项偏好。
- 高密度弹幕回归同时覆盖整批同刻出现和连续滚动。`DanmakuViewTest` 检查全部区域档位的行数、绘制边界、过期清屏和实际可见条数。`DanmakuLayoutTest` 按生存时间检查密度上限、固定弹幕独占与滚动追及。用签名包加载 12,000 条混合弹幕，暂停在密集段，保持字号和密度为 100%。开启、关闭、再开启弹幕，分别用 600 毫秒横向拖动「显示区域」到 15% 刻度，比较帧耗时，核对松手和重进后的档位与落点一致。单独检查播放中从 100% 收到 10% 后下方是否有残影。先打开设置页，再进播放器改区域和屏蔽词，返回设置页改密度。重进后逐项核对，确认没有覆盖其他字段。
- 弹幕仅当前有滚动条目时逐帧重绘。空档和只有固定弹幕时由 View 持有至多一个下一出现/消失的延时回调；400ms 播放采样只校时及调整等待，不能重启空档帧循环。seek/暂停/恢复/倍速事件立即重画；重排、隐藏、detach 与 release 取消旧回调，重新可见后按当前播放位置恢复。`DanmakuLayoutTest`/`DanmakuClockTest` 覆盖时间边界、过期候选、向后 seek 与倍速向上取整；Release 真机验证空档 CPU、弹幕重新出现、暂停及退出。
- Emby HTTP 播放的压缩媒体目标缓冲为 JVM 堆上限的 1/4，限制在 8–64 MiB；这是 Media3 目标字节数，不是整个播放器/硬解显存的硬上限。低码率沿用 50s 时间预算、1s 起播和 2s 重缓冲，继续让字节预算优先，不能为了满足 50s 给高码率原盘无限扩容。不增用户开关或自建缓存；策略沿 `PlaybackService.createPlaybackLoadControl` → Media3，实际加载/停载/消费/释放回归见 `PlaybackLoadControlTest`。
- 弹幕行索引对滚动/顶部/底部是同一套空间：行 = 轨道索引，绘制侧三种模式共用一个 y 公式（`areaRect.top + laneIndex * laneHeight`），顶部由布局从第一行往下、底部从最后一行往上分配，固定弹幕存活期内独占该行、滚动弹幕不得复用。禁止再给底部弹幕单独写「贴下沿」的偏移公式：那会让底部弹幕与滚动弹幕分属不同索引却画在同一行，滚动文字从居中固定文字上穿过去。
- ASS/SSA 字幕的样式清洗、系统字体回退、双语 Cue 分行与指定时间点验收遵循 [字幕渲染规范](subtitle-guidelines.md)；禁止打包或动态路由字幕字体、全量清除作者字号，或把 PUA 硬编码替换成汉字。
- 音频软解由自构建的 Media3 FFmpeg 扩展承担（白名单仅 `ac3/eac3/dca/truehd`、arm64-only；视频永不软解；集成固定 `EXTENSION_RENDERER_MODE_ON` 平台优先，禁止改 `PREFER`）。范围、重建与验收口径遵循 [音频软解规范](audio-soft-decode-guidelines.md)。
- HLS（STRM/外链 m3u8）由 `media3-exoplayer-hls` 提供；产品禁转码，HLS 只用于源本身是 HLS 的直连地址，不得据此打开 `TranscodingProfiles` 或使用 `transcodingUrl`。R8 需要保留的 `HlsMediaSource$Factory` 构造器由该依赖链自带的 `proguard.txt` 提供，不要手写 keep（见 [R8 规范](../backend/r8-proguard-guidelines.md)）。
- M2TS、BDMV 和未加密 ISO 分别按[蓝光客户端兼容约束](bluray-playback-guidelines.md)验证包格式、轨道、索引和 Range 读取。
- 列表/精选预览图圆角由父级 clip；精选轮播容器必须 clip，避免切换露直角。
- 详情返回来源页面时，首页、媒体库和收藏页在首次显示列表前使用导航层保存的索引和偏移初始化滚动状态，不允许先显示顶部再跳回原位置。首页补充（2026-10-06）：搜索入口与详情/播放同语义——离开首页前必须 `saveScrollPosition`（否则 `HOME_SCROLL_KEY` 残留更早的旧位置）；`HomeScreen` 的重进补位效应只允许服务"创建 LazyListState 时数据未就绪（initial 被占位条数夹到 0）"的首次就位，重进组合一律以 saveable 恢复为准，禁止再用快照覆盖（过期快照会把位置从顶部拉走）。
- 详情页请求 `PlaybackInfo` 获取可用轨道，起播、切集和播放恢复按目标媒体源重新请求。切集结果写回前核对请求代次和目标条目。
- `PlayerScreen` 的退出清理按 `itemId` 绑定，不能把 `MediaController` 放进 effect key；控制器从 null 连接或重连时不得清空播放列表或停止当前播放。替换媒体前先记录旧媒体位置，Service 释放 coordinator 时用该位置上报 Stop。
- 视频通路必须 release 可见：`onTracksChanged` 与首页直达播放的轨道快照各输出一行 `Video path via=...`——MIME、RFC 6381 codec 串、本机解码器候选、面板 HDR 类型。一次事件只取一份 `currentDecoderSnapshot()` 与这一行共用；为什么走 WARN、展开上限与内容边界见 `backend/logging-guidelines.md` 的例外节。
- `PlayerUiState.error` 保存播放错误。`onPlaybackReady` 清除可恢复错误，视频轨恢复选中时清除轨道错误。切换条目清除旧错误，同条目刷新媒体信息时保留错误。
- 主文案使用 `PlayerFailureKind.messageRes`。技术信息放在可复制的详情中。播放器使用 `PlayerPlaybackSupport.kt` 中的 `playbackErrorOf`，普通请求使用 `errorDetail`。脱敏要求见[日志规范](../backend/logging-guidelines.md)。
- `PlayerErrorCard` 叠在播放画面上，保留视频和字幕宿主。使用 `VplayOutlinedCard`、错误图标和播放器背景色。
- 错误卡片只给主文案设置 `liveRegion = LiveRegionMode.Polite`，让 TalkBack 在合适的时机播报。
- 播放错误出现时暂停。可恢复错误显示「重试」，已有会话和有效位置时调用 `recoverPlayback`，否则按原参数重新加载。轨道不支持时仅提供「详情」「返回」。切集或偏好保存失败使用行内提示。
- 播放器轨道面板用 `buildTrackDisplayName` 显示名称，依次取标签、语言和“轨道 N”。
- 取 `Display` 走 `playbackDisplayOf(activity)`：`Activity` 没有 `getDisplay()`，`Context/ContextWrapper.getDisplay()` 要求 API 30 而 minSdk 是 26，直接写 `context.display` 会被 lint `NewApi` 拦下。
- 电影或缺少剧集/季信息的单集不显示播放列表入口；账号切换和退出时清理播放列表注册表。
- 播放器顶栏第二行为「剧集名 · S#E#」：集号只对 Episode 取 `ParentIndexNumber/IndexNumber`，电影永不显示集号；字段缺哪个就少一段，全缺则整行不渲染，不留「第 未知 集」类占位。异步补名查询的 `Fields` 必须带季/集号，否则随机队列条目只有集名没有集号。
- 片尾自动连播偏好只存 `SettingsStore`（`vplay_settings`，默认开），由 `PlayerViewModel` 在每次真实 `STATE_ENDED` 时实时读取，不在起播时缓存；播放途中改设置，下一集片尾即生效。手动切集不受该开关影响。
- “自动下一集”开关放在**播放器的「播放设置」**里（由纯 Compose 底栏/悬停控制台设置键打开，同一面板含播放速度/画面比例/音频/自动连播），不放主设置页、也不在顶栏新增图标；开关状态回显走 `PlayerUiState`，EOF 判定仍直读 `SettingsStore` 真值。
- 播放设置的「静音」调用 `mute()`，画面和进度继续。「取消静音」调用 `unmute()` 恢复原音量。文案跟随当前音量，控制器断连或缺少 `COMMAND_SET_VOLUME` 时禁用。
- 画面比例（自适应/拉伸/裁剪铺满/16:9/4:3）是播放器「播放设置」里的全局偏好（`SettingsStore` 键 `display_aspect_mode`，未知值回退自适应，默认自适应保持既有观感）：自适应用 `RESIZE_MODE_FIT`，拉伸铺满用 `RESIZE_MODE_FILL`，裁剪铺满用 `RESIZE_MODE_ZOOM`，16:9/4:3 用 `RESIZE_MODE_FIT` 并把 `exo_content_frame` 的布局参数收进容器内居中的固定比例窗口（PlayerView 保持全屏，控制栏与手势热区不随窗口缩小）。**生效模式按场景回退、用户选择保留**：PiP 恒按自适应（小窗比例由系统出框）；竖屏 + 拉伸同样按自适应回退——横屏片源被非等比拉满竖屏（2.39:1 在 9:20 竖屏形变约 5 倍）不可观看，回横屏后拉伸继续生效（`effectiveAspectMode`，2026-10-05 用户实录）。弹幕的视频展示带由 `danmakuVideoRect(mode)` 决定：自适应/拉伸/裁剪都按片源比例 contain——形变模式不参与弹幕布局，跟随形变会把弹幕顶到屏幕最上沿、压住顶栏/状态栏区域（2026-10-05 真机回归后回退此语义）；固定比例=窗口内再 contain。落盘失败不回滚已生效的观感值、只给行内提示。
- 连播只在播放器上报真实结束时决策，禁止按“进度临近末尾”自建提前切集；跨季目录查询必须有界超时，失败或超时给一次可关闭的行内提示并停留片尾，不得黑屏干等。用户在决策窗口 seek（含横向拖动进度）、打开播放列表或手动切集一律取消本次连播（音轨/字幕面板不取消），且不得留下“永久失败”状态。
- 季末跨季只作用于自动连播：目标只认真实季集元数据（同季集号歧义、特别篇季不桥接正片时宁可不播），成功后播放列表种子**整体替换**为新一季列表，列表入口始终展示正在播的那一季；手动 next/上一集与播放列表点击仍限当前季。
- 自动连播的取消窗口覆盖目录解析与目标 PlaybackInfo 请求；取消后清除请求加载态，旧结果不得下发 `mediaLaunch`，再次正常 EOF 仍可连播。季内自动连播也必须经过集号歧义校验；当前集元数据不依赖列表入口是否显示，直接进入只有一集的季也能跨季。
- 连播开关保存使用单个协程合并快速点击的最新意图，旧保存失败不能覆盖新选择；最新保存失败回滚并给出行内提示。EOF 等待已在途的保存完成后再读取持久化真值。正式包验收见 [自动连播验收](auto-next-acceptance.md)。
- 底部 Deck 点击使用可取消的 600ms settle 窗口，只有最终到达的 tab 消费刷新 token；ViewModel 已有加载或刷新任务时不得重复发起请求。

## 状态与错误

- 首次加载可以显示骨架或 Loading；手动刷新应保留当前内容，避免整屏闪烁。
- 网络、会话、解析异常不能静默吞掉；ViewModel 要进入可观察的 Error 或保留旧内容并停止刷新态。
- 错误主文案不得出现 `HTTP request failed: … (status 401)` 这类技术原文，但**必须保留原始 HTTP 状态码**（如「服务器开小差了，请稍后重试（HTTP 500）」）：Emby 请求失败统一走 `core/network/UserFacingErrorMessage`（401/403/404/5xx、429、超时、连接失败、证书、解析异常各给一句中文；请求路径、异常类名不上主文案，只在「查看详细」弹层中展示）；登录/加号流程的 401 显示「用户名或密码错误，请重试（HTTP 401）」，404 显示「服务器地址可能无效，请检查地址（HTTP 404）」，已登录请求 401 显示「登录已失效，请重新登录（HTTP 401）」。传输层异常没有状态码，只给类别提示、不得凭空编造 HTTP 码。
- 需要给排障留入口时用现有「查看详细」通道（`ui/components/ErrorState.kt` 的 `detail` 参数 → `ErrorDetailDialog`）：传 `errorDetail(e)` 的产物，不要自己拼异常原文；详情支持长按复制，等于让报错离开进程，凭据必须先被 `redactSecrets` 打码。
- 长标题必须 `maxLines` + `TextOverflow.Ellipsis`；按钮和卡片内文字不得挤出容器。

## ViewModel 模式（照现有屏幕写）

- 状态机固定三态：`sealed interface XxxUiState { Loading; Success(data); Error(message) }`；带刷新的 Success 加 `isRefreshing` 字段，复杂数据体拆成 `XxxUiData`。
- 暴露方式：`private val _uiState = MutableStateFlow(...)` + `val uiState = _uiState.asStateFlow()`；UI 用 `collectAsStateWithLifecycle()` 收集。
- 页面级 ViewModel 在 `VplayNavHost` 的 composable 里用 `viewModel(factory = viewModelFactory { initializer { ... } })` 注入 Repository，参照 LOGIN/HOME 分支。更新检查和下载跨页面共享，由 `VplayApp` 创建 `ReleaseUpdateViewModel`，设置页复用同一实例。
- 加载触发：底栏 tab 屏用 `loadIfNeeded()` 防 tab 切换重复整屏 loading；参数驱动屏（Detail/Person）由 `LaunchedEffect(id) { viewModel.load(id) }` 触发，异步回来后校验 id 未变再写状态。
- 用户可触发的首页刷新入口只有三处：下拉刷新、底栏再点首页、播放结束定向失效。另有两处非用户触发的 `load()`：`loadIfNeeded()` 发现首页来源筛选（精选轮播 / 继续观看 / 最新媒体三处任一）变化、账号切换事件，二者逻辑都不得改动；定向失效必须绕开 `loadIfNeeded()` 的 Success 短路（走 `load()`）。
- 播放结束定向失效：`HomeScreen` 只在首页可交互期间 `LaunchedEffect(viewModel) { viewModel.watchPlaybackStaleness() }` 订阅 `PlaybackStateStaleness.version`（进详情/播放页时组合销毁即停止订阅；PiP 期间首页不在 `visibleEntries` 因此不会被"热更新"——这条是结构推断，真机只验证了等价的「详情页吸收 bump、返回首页补刷一次」）；`onPlaybackStaleness` 只在版本前进**且没有刷新在途**时 `load()` 一次，保留旧内容与滚动位置、不发滚顶事件、不加定时器与可见刷新按钮。
- 收藏/已播等切换用乐观更新：先改本地 state，失败回滚且只回滚自己的字段（参照 `DetailViewModel.toggleFavorite`）。
- `catch (e: CancellationException) { throw e }` 必须在 `catch (e: Exception)` 之前；错误细则见 [后端 error-handling](../backend/error-handling.md)。
- 可独立断言的分支逻辑抽 `internal` 顶层纯函数（参照 `resolvePlaybackPositionTicks`、`calculatePlayPercentage`），配 JVM 单测。
- **SWR 缓存接入**（Home/Library/Detail/Favorites 已实现）：冷启动先渲染快照（`isRefreshing=true`）→ 后台拉新 → 完整取回后整表替换并写回 → 失败保留旧内容**并置 `refreshError` 一次性提示（UI 弹 Snackbar 后调 `consumeRefreshError` 清除），禁止静默失败**；快照必须绑定规范化 `serverUrl + userId` 校验；快照先行渲染让页面提前可交互，刷新完成/失败写状态时必须以**当前 state**为基础合并（不得用 load 开始时捕获的旧引用覆盖刷新窗口内的乐观更新，参照 `DetailViewModel.load` 的 userData 合并）。细则见 [持久化规范](../backend/database-guidelines.md)。
- 搜索页首次进入才自动聚焦。输入防抖与会话加载并行，加载中不能提示未登录。从详情返回保留搜索词和结果，不重新唤起键盘。远程请求中仍可清空搜索词并取消请求。
- 搜索页（`ui/search/`）：本地即时层 + 500ms 防抖远程层，结果混合形态（电影/剧集竖海报占 1 格、单集整行横条，同一 `LazyVerticalGrid` 用 `GridItemSpan` 混排）；远程失败行内提示不整屏 Error。打分规则见 [后端搜索规范](../backend/index.md)。
- 设置页（`ui/settings/`）：**底栏第 4 个顶级 tab**（LargeTopAppBar 无返回按钮，对齐收藏页形态），不走顶栏图标入口；新用户设置项先进设置页信息架构与 `data/settings/SettingsStore`，不散落新入口；「外观」分区放全局「莫奈取色」开关（`monet_color_enabled`，默认开；通过 `SettingsStore.monetColorEnabledFlow` 实时驱动根主题 `VplayTheme(dynamicColor = ...)` 与 `LocalMonetColorEnabled`，在 Android 8.1+ 直接经 `WallpaperManager.getWallpaperColors(FLAG_SYSTEM)` 与 `wall_paper_seed_color` 提取桌面壁纸有彩种子并通过 OKLCH 生成完整 Material 3 色板（绕过部分 OEM ROM 未开系统壁纸取色时锁死默认蓝 overlay），详情页同步启用海报取色，关闭或壁纸/海报取色失效时全应用回退默认主题色 `VplayBlue`）；「首页」分区放三个来源选择器（精选轮播 / 继续观看 / 最新媒体），共用 `ui/settings/HomeSourceSelector.kt` 的按钮行 + ModalBottomSheet 与同一套 toggle 语义（`HomeSourceKind` 分发），不复制第二份实现；缓存上限用**区间滑块**（MIN/MAX/STEP 常量收敛在 SettingsStore，拖动中只动本地值、`onValueChangeFinished` 才落盘）；清除缓存等不可逆动作走 AlertDialog 二次确认，账号退出和账号删除统一从首页头像管理。
- 首页来源筛选（三处独立存储，空列表 = 全部库）：未选中的库在对应模块**零请求、零渲染**（每库最新一排、懒加载与快照一并收敛，`HomeUiData.views` 即"参与首页每库分区的库"）；继续观看收窄时每库一次带 `ParentId` 的并行请求，多库合并按 `UserData.LastPlayedDate` 降序稳定排序（细则见 [后端规范](../backend/index.md)）；选择器一律放设置页，正文不放筛选控件，切换后下次回到首页生效。
- `HomeViewModel.restoreFromCache()` 按本次选择与缓存取交集。从 A 库改选 B 库，首帧不展示 A。无交集时等待网络，成功后展示 B，失败时显示重试入口。只有获取到完整库列表后才处理已删除的库。

## 测试要求

- ViewModel 行为变化写 JVM 单元测试，覆盖成功路径、错误路径和关键中间态。
- 导航规则变化更新 `RoutesTest` 或对应 ViewModel 测试。
- 纯视觉改动运行 `:app:assembleDebug`，检查实际渲染、控件可达性和受影响的交互。行为变化同步更新对应测试。

## 异步状态与交互

- 详情先提交主内容，再补 People/Similar；播放先提交 mediaLaunch，再异步补章节/目录。切集请求期间保留当前媒体的章节/标题加载，仅新会话成功提交、重试或退出时取消旧辅助任务；回写检查所属协程仍活跃和当前条目，不能用切集请求代次使仍在播放的媒体结果失效。失败前后到达的章节/标题均保留，失败不额外重拉；`PlayerViewModelTest` 覆盖这两种返回顺序与切集成功取消旧任务。
- 同条目收藏最多一次在途写入和一个最新意图；快速 ABA 操作不按布尔值判断请求身份，旧失败不得回滚新意图；最终失败回到最后确认值并提示。
- 收藏根页与分类页返回时消费确认版本；收藏/详情刷新失败保留内容与位置，并显示可消费的 Snackbar。
- 首页用户显式刷新重新拉库列表；设置筛选/播放停止触发的定向刷新可复用已获取的库列表。
- 随机播放显示等待状态，空库/失败给提示；换库、返回根页或离开 Screen 取消任务并使晚到结果失效，分页不影响随机播放任务代次。
- 手机（窗口宽度小于 600dp）首页优先展示续看列表中第一集电视剧，没有剧集时展示首部电影。左侧竖海报和右侧剧名进整剧，右侧横图直接播，集名进单集。其余续看按原顺序排列，仅排除主位条目 ID。没有续看时只显示一部静态精选，精选为空直接展示最新内容。图片缺失不改变点击区尺寸。
- 手机首页续播区左侧海报与右栏等高。剧名靠上，集名或电影剩余时间靠下，横图保持 16:9。用单行和双行片名检查上下边缘，标题和集名各保留至少 48dp 的点击高度。
- 底栏由 Material 3 `NavigationBar` 处理系统导航边距。切换手势和三键导航，依次点四个标签，检查选中背景的上下圆角完整、文字无遮挡。
- 首页主位和详情头图的片名最多两行，使用系统均衡断行，保留原始片名和标点。首页、搜索、收藏、演员作品和同季预览的单集标题复用 `EpisodeTitle`，季集号统一为 `S#E#`，与集名共用一个详情点击区。单行海报标题保持原高度。
- 详情简介使用系统字体、14sp 字号、24sp 行高和零额外字距，按段落换行。实测超过四行才显示「查看全部」，展开后允许收起。
- 宽屏首页保留多卡精选与续看横排。宽屏轮播按压或拖动时暂停自动推进，释放后重新计时；自动动画途中按压立即就位实际命中的卡片，不停在半页或改变点击目标。根 Scaffold 统一处理左右和底部系统边距，播放器保持零 Insets。顶部由首页和各页顶栏自行避让。导航转场期间新旧页面共用容器，禁止按目标路由切换容器的顶部边距，避免退场中的详情页整体下移。
- Controller 连接失败/断开显示可重试错误；重试重新连接并起播，待连接的 mediaLaunch 不在 UI 协程中无限等待。
- 登录校验与媒体类型消费语义字符串资源；未知协议类型隐藏，不能作为展示文案或被反向用于业务判断。
- 继续观看沿用 Emby `Items/Resume` 的服务端成员资格，保留零进度预播集；缓存恢复、网络刷新和写回保持一致，按 itemId 去重和最多 20 条。0 进度条目使用现有卡片并从 0 起播，不能为获得推荐伪造播放历史。全选一次请求、来源筛选的 ParentId 请求数保持原样。

## 播放资源与性能

- 时间输入沿 `ui/player/danmaku/DanmakuOverlay.kt` → `DanmakuView.onPlaybackSample(positionMs, playing, speed, forceRedraw)` → `DanmakuClock`；仅真实播放事件传 `forceRedraw=true`，400ms 校时使用默认值。绘制等待由该 View 创建、持有及取消。
- 缓冲沿 `playback/PlaybackService.kt` 的 `createPlaybackLoadControl(maxHeapBytes)` → Media3 默认 Allocator；不改变 Emby 网络重试、媒体源或解码器选择。

| 输入/场景 | 必须满足的行为 | 验证 |
| --- | --- | --- |
| 非空时间轴的空档 / 固定弹幕 | 空档不自发重绘；出现和到期各及时重画，最多一个等待 | Layout/Clock 单测 + Release 真机真实 View 帧计数与截图 |
| 屏内滚动弹幕 | 保持逐帧位移，离开后停帧 | Release 真机滚动及结束后帧计数 |
| 暂停、seek、倍速、隐藏、退出 | 即时反映新位置；取消旧等待；恢复只依赖当前位置 | Clock 边界单测 + 真机暂停/前后 seek/可见性/release |
| 32/128/256/1024 MiB 最大堆 | 分别为 8/32/64/64 MiB 目标；到目标停载，消费后继续；释放再进入无旧分配 | PlaybackLoadControlTest 真实 Allocator |
| 低码率、起播、重缓冲、2x | 50s 时间预算、1s 起播、2s 重缓冲，按播放速度换算；不保留回退缓存 | PlaybackLoadControlTest |
| 服务端限流或无匹配 | 用本地非空样本验证绘制，单独记录空数据表现 | 分别记录弹幕条数、帧计数和 CPU 占用 |

门禁：`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease --rerun-tasks --no-parallel --max-workers=2`（Windows 使用 `gradlew.bat`）。真机性能只测本地签名 Release；本地诊断入口与样本必须在最终包中移除。

## 大屏布局、播放控制与会话恢复

- 窗口宽度达到 `600dp` 时，`VplayApp` 把导航移到左侧。媒体库和搜索用 `adaptivePosterGridColumns` 选择 3、4 或 5 列，首页宽屏轮播使用 `440dp` 宽的卡片。详情、登录和设置页分别限制在 `860dp`、`480dp` 和 `720dp`，内容居中。
- **Token 本地加密与冷启动预热**：`SessionDataStore` 经 `SessionTokenCipher`（Android Keystore AES-256-GCM，`enc:v1:` 前缀）加密落盘 `accessToken` 与多账号列表，读取旧明文自动兼容迁移；`clearSession(expectedToken)` 解密后比对；`AppContainer.warmUp()` 在 Splash 与 Application IO 协程预热 `deviceId` 与图片缓存上限，消除主线程 `runBlocking`。
- `:app:testDebugUnitTest` 用 Robolectric 和 `compose-ui-test-junit4` 检查右侧面板的点击关闭、滚动和挖孔边距，也覆盖全屏播控（含 `360dp` 窄竖屏）、锁屏解锁以及左侧导航和底部导航的交互。
- 全屏与悬停控件共享 `rememberPlayerPlaybackSnapshot`、`PlayerScrubBar` 和时间戳格式。全屏播放时，仅在无面板、无拖动、无错误的情况下，控制栏才会在 4 秒后自动隐藏。
- **系统媒体控制、音频焦点与 PiP 比例钳位**：`EmbyMediaSourceFactory` 为 `MediaItem` 填充 `MediaMetadata`（片名/副标题/`artist`/无 `api_key` 封面 URI），直达播放异步补齐后通过 `replaceMediaItem` 无缝同步（`BlurayIsoMediaSource` 实现 `canUpdateMediaItem`/`updateMediaItem` 保留章节 extras，且 `PlayerViewModel`/`PlaybackService`/`PlayerVideoSurface` 均按 `itemId`/`mediaId` 变更门控，防止同集元数据刷新误清轨道错误或重置音轨/倍速）；`PlaybackService` 配置 `CacheBitmapLoader` + 信任源认证 `createArtworkDataSourceFactory`（`PlaybackBinding.account` + 冷启动同源 `PlaybackSessionRegistry` 兜底 token）、`setSessionActivity(MainActivity)`、`10s` 快进退步长、音频焦点托管（`USAGE_MEDIA` + `AUDIO_CONTENT_TYPE_MOVIE`）、`setHandleAudioBecomingNoisy(true)` 与持续 `observeSession()` 订阅（`runCatchingCancellable`）；`MainActivity` 将 PiP 宽高比经 `clampPictureInPictureAspectRatioPair` 钳位在 `[100/239, 239/100]` 并传入 `setSourceRectHint`，防止 2.40:1 宽银幕电影 PiP 静默失效。
- 详情起播、章节跳转和选集共用 `playItem`。媒体源和轨道只属于预选的条目。导航创建播放器时按条目取一次 `PlaybackOptions`，获取会话失败只在该 ViewModel 内保留预选供重试，成功或退出即清除。
- `PlaybackMediaEffects` 负责向控制器提交媒体及更新系统标题和封面。同条目刷新保留注册键、轨道选择和播放错误。缺少展示信息时在起播后一次读取当前条目与章节，整季加载失败仍显示当前集。已有列表及标题时只补章节。切集成功和退出时取消旧任务，切集失败保留原任务。
- **PlayerViewModel 职责拆分**：弹幕状态与取数偏好抽至 `PlayerDanmakuController`，无状态启动/错误映射/章节与季集种子解析抽至 `PlayerPlaybackSupport`，保持既有 `PlayerViewModel` 公共契约不变。
- **注册表收敛与进程恢复**：退出播放、登出、401 失效、切号与 `PlaybackService.onDestroy` 统一调 `clearPlaybackNavigationRegistries()` 一次清理播放列表、随机队列与预选参数；`PlayerScreen` 用 `rememberSaveable(itemId)` 持久化实际切集后的集 ID，进程被杀重建后从实际在播集恢复（不误带初始集 `resumeTicks`），`PlayerViewModel` 重建出的季集种子同步回写 `PlaybackPlaylistRegistry`。
