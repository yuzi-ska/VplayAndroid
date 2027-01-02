# 持久化规范（DataStore + 内容缓存）

配置、账号和轻量状态使用 Preferences DataStore，页面快照使用文件缓存，图片由 Coil 管理。

---

## 何时用什么

| 数据 | 方案 | 现有实现 |
| --- | --- | --- |
| 设备 ID | Preferences DataStore（单 key） | `core/util/DeviceIdProvider.kt`（store 名 `device_id`） |
| 会话与已保存账号（serverUrl/token/userId/username/displayAlias） | Preferences DataStore（多 key + JSON） | `data/session/SessionDataStore.kt`（store 名 `vplay_session`） |
| 用户设置（缓存上限等） | Preferences DataStore | `data/settings/SettingsStore.kt`（store 名 `vplay_settings`，**新设置项进这里，不开新 store**） |
| 首页 NEW 徽标 | DataStore + JSON 序列化对象 | `data/home/HomeBadgeStore.kt`（store 名 `vplay_home_badges`） |
| 页面数据快照（SWR 缓存） | 文件型内容缓存 | `data/cache/ContentCacheStore.kt`（`cacheDir/content_cache/`） |
| 图片缓存 | Coil DiskCache（`cacheDir/image_cache/`，上限读 `SettingsStore`） | `core/di/AppContainer.imageLoader` + `data/cache/ImageCacheManager.kt` |
| 应用内更新包 | 应用缓存文件（`cacheDir/updates/`），通过 FileProvider 只读共享 | `data/repository/GitHubReleaseRepository.kt`、`res/xml/update_paths.xml` |
| 播放会话（进程内） | 内存 `ConcurrentHashMap`，不落盘 | `playback/PlaybackSessionRegistry.kt` |

**禁止引入数据库**，除非出现明确的离线查询需求（先在 spec 里立项再动手）。

设置页的「清除缓存」清理页面快照和图片。更新包由 `GitHubReleaseRepository` 单独管理，下载失败或取消时删除临时文件，下次下载前清理旧包。安装前发现文件已被清理时，提示用户重新下载。

## 内容缓存（ContentCacheStore）规范

详情页拿到条目及当前选季后先写快照。演员和相似内容与首次快照相同就跳过第二次写入。发生变化时从当前状态写回，保留刷新期间的收藏和选季操作。用 `DetailViewModelCacheTest` 覆盖空结果、原有内容清空与交互更新。

所有页面数据快照统一走 `data/cache/ContentCacheStore`，禁止各 ViewModel 自建缓存文件：

- **key 单点**：`ContentCacheKeys` 定义全部 key，格式 `<业务域>:<参数摘要>`（如 `home:snapshot`、`library:items:<viewId>`、`detail:<itemId>`）。
- **值为 Persisted 快照**：`data/cache/PersistedModels.kt` 里的 `@Serializable` domain 镜像；**禁止存 DTO**（DTO 兼容性放宽会破坏本地缓存），新增 domain 字段时同步补镜像与映射。
- **快照必须绑定 serverUrl + userId**：所有快照容器携带规范化服务器地址和 `userId`，恢复时任一不匹配一律弃用——不同 Emby 服务器可能复用相同 userId，登出清缓存与在途写入也存在竞态（参照 `snapshotBelongsToSession`）。
- 存储实现：per-key 独立文件 + 临时文件原子替换（`Files.move` ATOMIC_MOVE，Windows 单测环境降级 REPLACE_EXISTING）+ **写互斥（Mutex）**——首页各分区快照并发落盘是常态路径，无锁的共享临时文件会互相覆盖/误删；LRU 字节上限淘汰（上限每次写入后从 `SettingsStore.dataCacheLimitBytes()` 动态读取）；损坏条目读取时删除并返回 null；写失败（IOException）向上抛给调用方的 fire-and-forget catch 记日志，不得在 store 内静默吞掉。
- **快照写盘失败是 fire-and-forget**：`try-catch + Logger.w`，不得把已成功的页面状态改判失败（各 ViewModel 的 `persistSnapshot` 模式）。

## SWR（stale-while-revalidate）语义——固定不可变

接入内容缓存的 ViewModel 必须遵守（Home/Library/Detail/Favorites 均已实现，照抄）：

1. 冷启动先渲染快照并置 `isRefreshing = true`，页面立即可交互；无快照才显示 Loading/骨架。
2. 后台全量拉新，**新内容完整取回后一次性整体替换**并写回快照；禁止部分字段增量覆盖导致半新半旧。
3. 拉新失败保留当前（快照或内存）内容、复位刷新态、置 `refreshError` 一次性提示（UI Snackbar 消费后清除），无旧内容才进 Error；**禁止静默失败**。
4. 缓存恢复的数据视为可能过期：不得沿用内存态的"跳过重拉"捷径（`HomeViewModel.hasFreshLoad` 门控）。
5. 用户可见状态变更（收藏/已播/移除）成功后同步更新快照，冷启动不得显示过期状态。
6. **刷新窗口竞态**：快照先行渲染让页面提前可交互，刷新完成/失败写状态必须基于**当前 `_uiState.value`** 合并，不得用 load 开始时捕获的旧引用直接覆盖（否则刷新窗口内已在服务器生效的乐观切换被回滚，参照 `DetailViewModel.load` 的 userData 合并与 catch 回退）。
7. 深链/外部参数在缓存态消费前必须校验目标存在于当前列表，不存在则挂起等 fresh 数据到达后再消费（`LibraryViewModel.selectViewWhenReady` 的 `pendingViewId`）。

## DataStore 写法模式

照抄现有实现的结构：

```kotlin
// 1. 文件顶层 private 扩展属性，保证单实例；store 名用 vplay_ 前缀（早期的 device_id 除外）
private val Context.homeBadgeDataStore: DataStore<Preferences> by preferencesDataStore(name = "vplay_home_badges")

class DataStoreHomeBadgeStore(private val context: Context) : HomeBadgeStore {
    // 2. key 收敛在私有 object，不散落
    private object PreferencesKeys {
        val BADGES_JSON = stringPreferencesKey("badges_json")
    }
}
```

- 读：`dataStore.data.firstOrNull()?.get(KEY)`；观察用 `dataStore.data.map { ... }`（见 `SessionDataStore.observeSession`）。
- 写：`dataStore.edit { preferences -> ... }`；删除用 `preferences.remove(KEY)`。
- DataStore 负责文件 I/O。访问 Android Keystore 时切到 `Dispatchers.IO`。

## 弹幕服务与更新检查

| `vplay_settings` 键 | 写入时机 | 读取和失败行为 |
| --- | --- | --- |
| `danmaku_service` | 地址和可选用户令牌分字段序列化，整组用 Android Keystore 加密。保存或清空时在同一次编辑中移除旧键 | 默认未配置。读取失败时不发请求，加密失败保留旧值。清空配置时删除键 |
| `danmaku_base_url` | 兼容旧版加密地址，只读 | 新键缺失时继续按原地址发请求。旧路径可能含令牌，编辑时隐藏，保留到用户明确保存或清空 |
| `danmaku_preferences` | 开关或屏蔽词变化、滑块松手时保存 | `displayAreaPercent` 默认 80，读写限制在 10 至 100，保留旧档位。显示区域与字号独立保存，修改服务地址保留样式 |
| `last_update_check_ms` | 自动检查前在同一次 `edit` 中检查并记录时间 | 首次、间隔满 24 小时或系统时间回拨时允许自动检查。手动检查不受限制 |

> **必须** 设置页与播放器观察 `danmakuPreferencesFlow`。页面快照仅用于初始化弹幕偏好。`updateDanmakuPreferences` 在同一次 DataStore 编辑中读取最新值、应用本次字段变更并编码，禁止用页面整份快照回写。用 `ServiceSettingsTest` 验证跨实例并发编辑，用 `SettingsViewModelDanmakuTest` 验证拖动中同步、延迟写入和失败后再编辑。

> **必须** 设置页用 `settingsSnapshot()`，首页用 `homeSources()`，起播用 `playbackPreferences()`。每次从同一份 Preferences 解析对应字段，保留旧版来源键兼容。首页和起播偏好不解密弹幕服务凭据。片尾连播决策仍读取最新开关。设置刷新按字段合并。保留读取期间的编辑以及开始读取时尚未写完的选择，其余字段仍从快照更新。用 `SettingsViewModelTest` 分别延迟读取和保存，覆盖手动恢复默认值、首页来源、字幕、缓存上限和弹幕。

> **必须** 用 `ServiceSettingsTest` 覆盖重开、清空、加密失败、旧配置兼容和检查间隔，用 `SettingsViewModelTest` 核对设置页回显和切换地址时清空授权。新增设置时同步登记键、默认值和失败行为。

## 账号持久化与切换边界

- 账号记录只能通过 `SessionRepository` 读写；`SessionDataStore` 在 `vplay_session` 内用 `accounts_json` 保存账号列表，禁止另建账号数据库或把账号列表写入设置文件。
- 账号唯一键是规范化后的 `serverUrl + userId`；保存服务器地址时去除末尾 `/`，同一服务器同一用户只保留一条记录，最新凭据排在列表前面。
- 账号记录只保存 `serverUrl`、`accessToken`、`userId`、`username`、`displayAlias`，绝不保存密码。`accessToken` 经 `data/session/SessionTokenCipher`（Android Keystore AES-256-GCM，`enc:v1:` 前缀）加密落盘，读取旧明文自动兼容；`clearSession(expectedToken)` 先解密再比对。旧版本只有当前会话字段时，读取账号列表自动迁移为单账号记录。
- `saveSession` 同时更新当前活动会话和账号列表；`saveAccount` 只更新非当前账号记录。别名修改不需要重新认证，服务器地址或用户名变化必须用新密码认证后再替换凭据。
- `clearSession` 只清除当前活动会话，不删除已保存账号列表；首页头像中的“退出当前账号”依赖此语义。删除当前账号使用 `removeAccount(account, clearActiveSession = true)` 在一次 `edit` 中移除账号记录和活动会话。
- 切换账号后必须先清理内容快照与图片缓存，再写入新会话并发布 `AccountChanged`；清理失败必须进入错误态，不能保存新会话或伪装切换成功。
- 会话文件位于 `files/datastore/`。保持 `android:allowBackup="false"`，不启用备份白名单。

### 场景：账号记录原子替换

#### 1. Scope / Trigger

- 触发：编辑账号别名、重新认证后的服务器/用户名变更，或删除当前账号。

#### 2. Signatures

```kotlin
suspend fun replaceAccount(previous: EmbySession, replacement: EmbySession, updateActiveSession: Boolean)
suspend fun removeAccount(account: EmbySession, clearActiveSession: Boolean = false)
```

#### 3. Contracts

- `SessionDataStore` 必须在同一次 `DataStore.edit` 中读取当前账号列表、替换账号记录，并在需要时更新/清除活动会话。
- `saveSession`、`saveAccount`、`removeAccount` 也必须在各自的 `edit` 回调内读取账号列表，禁止先读后写旧快照。

#### 4. Validation & Error Matrix

| 情况 | 持久化结果 | UI 结果 |
| --- | --- | --- |
| 缓存清理失败 | 不写新会话 | 保留当前账号并显示错误 |
| 原子 `edit` 失败 | 不提交部分账号修改 | 保留当前账号并显示错误 |
| 删除当前账号成功 | 移除账号和活动会话 | 返回登录页 |

#### 5. Good / Bad Cases

- Good：同一服务器同一用户更新别名后，账号列表只保留一条新记录。
- Bad：先 `clearSession()` 再单独 `removeAccount()`；第二步失败会让界面和磁盘会话不一致。

#### 6. Tests Required

- 账号切换缓存清理失败时，断言旧会话仍为当前会话。
- 当前账号凭据替换后，断言账号列表没有旧键残留。

#### 7. Wrong vs Correct

```kotlin
// Wrong: edit 外读取的旧列表会覆盖并发写入。
val accounts = dataStore.data.first().readAccounts()
dataStore.edit { it[ACCOUNTS_JSON] = encodeAccounts(accounts) }

// Correct: 同一 edit 中读取并写回。
dataStore.edit { preferences ->
    preferences[ACCOUNTS_JSON] = encodeAccounts(preferences.readAccounts())
}
```

## 结构化数据

超过几个标量就用 `@Serializable` 私有 data class 存 JSON 字符串，序列化统一走 `AppJson`：

```kotlin
// HomeBadgeStore.kt 的模式：私有 schema + 版本容错读取
@Serializable
private data class PersistedHomeBadges(val byView: Map<String, PersistedBadgeEntry> = emptyMap())

private suspend fun loadPersisted(): PersistedHomeBadges {
    val raw = context.homeBadgeDataStore.data.firstOrNull()?.get(PreferencesKeys.BADGES_JSON)
        ?: return PersistedHomeBadges()
    return runCatching { AppJson.decodeFromString<PersistedHomeBadges>(raw) }
        .getOrDefault(PersistedHomeBadges())   // 解析失败回退空状态，不崩、不留脏数据
}
```

## 完整性与失败语义

- **读取失败/字段缺失 → 回退空状态**：`SessionDataStore.loadSession` 要求三个字段都存在才返回会话，缺一个返回 null；徽标 JSON 解析失败返回空对象；`SettingsStore.readLimit` 读失败或脏数据回退默认值。
- **写入失败不伪装成功**：`edit` 抛出的异常向上传播，由调用方（ViewModel/启动流程）决定进 Error 态或重试。不 catch 后静默。（例外：内容缓存快照写盘是 fire-and-forget，见上。）
- **会话数据只走 `SessionRepository`**：token、serverUrl、userId 不得写进其他偏好文件；其他业务偏好各自一个 store，不复用会话 store。
- **退出当前账号必须清缓存**：`AccountViewModel.logout` 先清内容缓存与图片缓存，失败必须保留会话并反馈；成功后再清活动会话，已保存账号列表保持不变。

## 命名约定

- store 名：`vplay_<业务域>` 小写下划线。
- key 名：小写下划线（`server_url`、`badges_json`、`image_cache_limit_bytes`）。
- schema 类：`Persisted` 前缀；DataStore 内私有 schema 只在 store 文件内可见；内容缓存快照类在 `data/cache/PersistedModels.kt` 公开供 ViewModel 映射，但不得泄漏到 domain/ui 契约。
