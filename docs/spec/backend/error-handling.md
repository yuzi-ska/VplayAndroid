# 错误处理规范

> 核心原则：**不吞异常**。每一层要么处理成明确的状态/回退值，要么原样向上抛。以下全部来自现有实现，改动这些语义必须同步更新本文件和对应测试。

---

## 错误类型

只有一个自定义异常：`core/network/EmbyHttpException`。

- 继承 `IOException`（与 OkHttp 的 IO 异常同层，调用方可统一捕获）。
- 携带 `path`、`statusCode`、`bodySummary`（body **先 `redactSecrets` 再 `take(512)`**，既防大响应占内存，也保证脱敏完整）。顺序不能反：先截断会把 `Token="…"` 的闭引号切到 512 之外，正则失配，明文前缀照样进 release 日志与「查看详细」详情。
- 其余场景用标准异常：数据缺失/前置条件不满足抛 `IllegalStateException` 并带中文可读消息（如 `"未登录，请先登录"`、`"No valid MediaSource found for item $itemId"`）。

不要为新场景增设异常类型层级；先看这两种够不够。

## API 层（EmbyApiImpl）

统一走 `executeJson` / `executeVoid` / `executeRequest`（`Call.enqueue` + `suspendCancellableCoroutine` + `response.use`）：

- `!response.isSuccessful` → 抛 `EmbyHttpException(path, code)`。
- 空 body（期望 JSON 时）→ 抛 `EmbyHttpException(path, code, "Empty body")`。
- `204`：void 端点正常返回；期望 JSON 的端点视为异常。
- **404 → null**：仅 `getUserItem` 把 404 翻译为 null（"没有这个条目"是业务合法态）。
- **响应格式兼容**：`getLatestItems` 按首字符区分裸数组 `[...]` 与信封 `{Items:[...]}`，两种都要能解析。新增端点遇到异构响应时照此模式在 API 层兜，配 `EmbyApiTest` 用例。

## Repository 层

- **异常透传，不 catch**：请求失败原样抛给 ViewModel（`EmbyRepositoryImpl` 全部方法）。
- 认证成功但响应缺 token/userId → 抛 `IllegalStateException`（`toSession` 返回 null 时），不返回半成品会话。
- DTO 映射对 null 字段填默认值（空串/0/空集合），这是数据兼容不是吞错。

## ViewModel 层（状态机语义）

标准形态（Login/Home/Library/Detail/Favorites/Person 一致）：

```kotlin
try {
    val session = sessionRepository.loadSession()
        ?: throw IllegalStateException("未登录，请先登录")
    ...
    _uiState.value = XxxUiState.Success(...)
} catch (e: CancellationException) {
    throw e            // 协程取消必须 rethrow，否则取消被当成空结果覆盖已加载内容
} catch (e: Exception) {
    _uiState.value = XxxUiState.Error(e.message ?: "加载失败，请重试")
}
```

规则：

- **CancellationException 必须 rethrow**。`DetailViewModel.loadEpisodesInternal`、`LibraryViewModel.loadItemsPage` 是范例；新写的 `catch (e: Exception)` 前先想有没有取消路径。
- **刷新失败保留旧内容**：已处于 Success 时刷新出错，恢复 `isRefreshing=false` 并保留原数据，不整屏跳 Error（`HomeViewModel.load`、`LibraryViewModel.refreshViews`）。
- **次级数据失败不阻断主内容**：单季集列表、Featured、详情 People / Similar 等支路 catch 后返回空集合（`DetailViewModel.loadEpisodesInternal` / `loadPeople` / `loadSimilarItems`）。首页“继续观看”只请求 Resume，不把 NextUp 作为首页支路；允许容错的前提是主内容仍完整、loading 态被正确复位。
- **乐观更新失败回滚**：收藏/已播先改本地 state 再请求，失败回滚到原值；回滚时只回滚自己那个字段，防止收藏与已播并发切换互相覆盖（`DetailViewModel.toggleFavorite/togglePlayed`）。
- **过期结果丢弃**：异步回来先校验目标还在（`lastItemId == itemId`、`selectedView?.id == viewId`）再写状态。
- **账号缓存清理不是 fire-and-forget**：切换、退出、删除当前账号前的内容/图片缓存清理失败时，保留原会话并进入可见错误态；只有播放上报允许只记日志继续。
- 错误消息模板：业务/本地异常可用 `e.message ?: "<中文兜底>"`，兜底文案面向用户可读。**Emby 请求路径不适用**：`EmbyHttpException.message` 是 `HTTP request failed: <path> (status xxx)`，禁止直接上 UI。所有把 Emby 请求失败映射为 UI 文案的 ViewModel 统一调用 `core/network/UserFacingErrorMessage.userFacingErrorMessage()`：401/403/404/5xx、429、超时、连不上、证书、解析失败各给一句中文，**原始 HTTP 状态码必须保留**（如「（HTTP 500）」）作为排障主信息；请求路径、异常类名不上主文案，只在「查看详细」弹层中展示。401/404 的原因按上下文覆盖：登录/加号 401 是「用户名或密码错误」、404 是「服务器地址可能无效」，已登录请求 401 是「登录已失效」。传输层异常没有状态码，只给类别提示。播放路径另按 `PlayerFailureKind` / `PlayerPlaybackError` 的资源文案与可复制 detail 处理，`detail` 也不能带含 `api_key` 的 URL。
- 兜底判据是「消息里有没有汉字」：`UserFacingErrorMessage.authoredMessageOrFallback` 只透传**至少含一个 U+4E00–U+9FFF 汉字**的 message，一个都不含的（英文框架原文、纯全角标点、CJK 扩展区、纯假名）一律换成中文兜底。范围刻意取窄：宁可丢掉一条自写提示，也不能把 `Network error` 这类原文送上屏，翻译框架文案更是禁止。
- 本机缓存/持久化失败（`AccountViewModel.switchAccount`、删除账号、退出账号等）直接用 `authoredMessageOrFallback`，**不要**套 `userFacingErrorMessage`：那里会把 `IOException` 说成「网络连接失败」，而磁盘写失败没有网络语义，误导用户按网络故障排障。
- **401 登出必须是条件清会话（compare-and-clear）**：`SessionRepository.clearSession(expectedToken)` 的 token 比对与落盘必须在同一次 `DataStore.edit` 内完成；`edit` 块内当前 `access_token` 已不等于失效 token（比对与落盘之间用户切了号）就放弃清除，`handleAuthExpiry` 拿到 `false` **不调用 `endSession()`**。先 `loadSession` 比对再无条件 `clearSession` 的 check-then-act 会清掉刚登录的新会话，把人踢回登录页。登出/删号传 `expectedToken = null` 保持无条件清；清会话自身抛错仍必须登出，且 `endSession()` / 取当前 token 的异常都不能让 `authExpiryTokens.collect` 中断（取消除外）。
- **SharedFlow replay 缓存在消费后必须清**：`AppContainer.authExpiryTokens` 用 `replay = 1`，保证启动预热在 `VplayApp` 开始收集前收到的 401 不丢；但消费端每处理完一条都必须调 `consumeAuthExpiryReplay()`（`MutableSharedFlow.resetReplayCache`），放在 `finally` 里，比对失败被丢弃的旧事件也要清。不清则最后一条失效 token 常驻缓存，Activity 重建时新收集器会重放它——服务端复用同一 token 时就是「转屏即掉线」。
- 「查看详细」弹窗只展示 `errorDetail(error)`（`core/network/UserFacingErrorMessage.kt`）：拼接状态码 / path / 已脱敏 `bodySummary` 与异常链后，先过 `redactSecrets` 再截 2000 字符（`MAX_ERROR_DETAIL_LENGTH`）。主文案和详情是两条外发通道——详情支持长按复制、会离开进程，所以同样不许出现凭据；禁止把 `throwable.message` 或 `toString()` 直接当详情。
- 播放器错误走另一套详情：`PlayerPlaybackError.detail` 由 `playbackErrorOf` 手工构造（`ui/player/PlayerPlaybackSupport.kt`），只放 `itemId`、状态码、异常类名与 `bodySummary`，绝不拼 `IOException` 的 message（常含完整播放 URL）。新增错误类别照此构造，不要图省事塞 `error.toString()`。

## 播放域

- **上报 fire-and-forget**：`PlaybackCoordinator.launchReport` 用 `SupervisorJob` + try-catch + `Logger.e`，上报失败不影响播放、不向上抛。这是全项目**唯一**允许 catch 后只记日志的场景（因为失败无 UI 可反馈且不能打断播放）。
- 播放 URL 无可用 MediaSource → 抛 `IllegalStateException`，由播放器错误卡片提示。
- `Player` 错误经 `Player.Listener.onPlayerError` 映射为 `PlayerPlaybackError` 写入 `uiState.error` 单一来源，在保留的视频画面上叠 `PlayerErrorCard`（不再整屏替换，也没有 `errorMessage`/`ErrorDisplay`）。
- PiP 参数设置失败（宽高比越界）允许静默忽略（`MainActivity.setVideoSize`），属系统能力探测而非业务错误。

## UI 层

- 整屏错误统一用 `ui/components/ErrorState`（图标 + 消息 + 可选重试），加载用 `LoadingState` 或骨架。
- 行内/分区错误（如首页单库加载失败）显示在该分区内，不打断整页。

## 反模式（review 必拦）

- `catch (e: Exception) {}` 空吞，或 catch 后既不更新状态也不记日志也不 rethrow。
- catch 住 `CancellationException` 不 rethrow。
- 主路径失败伪装成空数据成功。
- 在 UI/Composable 里 try-catch 网络请求（该逻辑属于 ViewModel）。
- 切换账号时先写新 session、再 best-effort 清理缓存；这会在清理失败后暴露旧账号数据或留下错误会话。
