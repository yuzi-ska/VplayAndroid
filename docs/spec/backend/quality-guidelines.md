# 质量与测试规范

> 行为变化必须有测试与构建验证。本文列出真实使用的工具链、测试模式、验证流程和常见回归。

---

## 验证流程（每次行为变更）

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintRelease
./gradlew :app:assembleRelease
```

**涉及混淆敏感改动时**（新增 DTO / 新增依赖 / 反射调用 / native 方法 / 修改 `proguard-rules.pro`），必须额外跑 release 构建 + 真机启动验证，详见 [r8-proguard-guidelines.md](./r8-proguard-guidelines.md)：

```bash
./gradlew :app:assembleRelease
# 核验交付包后，将 APK_NAME 设为本次交付文件名。
adb install -r "release/${APK_NAME:?请指定本次交付的 APK 文件名}"
adb shell am start -n com.vplay.android/.MainActivity
adb logcat -d AndroidRuntime:E *:F  # 确认无 FATAL EXCEPTION
```

纯文档变更核对引用、命令和实际行为。测试变更运行受影响的用例。

## 测试工具链

- JUnit4 + `kotlinx-coroutines-test` + OkHttp `MockWebServer`。
- **没有 mockk/mockito**：替身手写在 `app/src/test/java/com/vplay/android/test/FakeRepositories.kt`。`FakeEmbyRepository` 的未覆盖方法抛 `UnsupportedOperationException`，测试若意外依赖未声明的调用路径会立即失败——新替身沿用这个模式，不要返回静默默认值。
- `build.gradle.kts` 已开 `unitTests.isReturnDefaultValues = true`（让 `android.net.Uri` 等在 JVM 返回默认值），Compose 交互使用 Robolectric 和 `createComposeRule`，原生字幕像素布局使用 `androidTest`。

## 性能基线（首页）

- 唯一入口是 `scripts/perf/measure-home.sh`；Windows 侧 `measure-home.ps1` 只转发到同一个 sh，**不要另写一份 PowerShell 实现**。
- 只用 adb + 设备自带 `gfxinfo`/`meminfo`/`top`/`dumpsys`：不新增 Gradle 测试依赖，也不为此建 `androidTest` 源集。
- 指标口径随报告一起落盘（1%/0.1% Low 由 `gfxinfo` HISTOGRAM 复算，>133ms 桶长约 50ms 会低估长尾；`input swipe` 不是手指 fling），前后两次使用相同设备、样本和操作脚本。
- 测量对象是本地 `assembleRelease` 产物。release 包非 debuggable，`run-as`/su 不可用，无法清 Coil 磁盘缓存，所以口径是「进程冷 / 磁盘热」；脚本前置会强制竖屏、保持唤醒并检测锁屏，退出时恢复设备原设置。
- 首页性能相关改动前后各跑一轮，两份 `scripts/perf/results/<versionCode>-<时间>.md` 一起留档。

## 测试模式

**API/URL 层**（`EmbyApiTest`、`EmbyUrlBuilderTest`、`DtoSerializationTest`）：

- MockWebServer 起本地服务，断言 method、path、header（`X-Emby-Authorization` 各字段）、query、body。
- Emby 响应兼容性场景（裸数组/信封、null、异构字段）在这里覆盖；DTO 字段新增或类型放宽时更新 `DtoSerializationTest`。

**ViewModel 层**（`HomeViewModelTest` 等）：

```kotlin
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(testDispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun load_withSavedSession_loadsShellWithoutPerViewLatest() = runTest(testDispatcher) { ... }
}
```

- 注入 Fake，`viewModel.load()` 后断言 `uiState.value` 的状态与字段；必要时断言 Fake 的调用计数与 query 参数。
- 命名：`方法_场景_期望` 下划线式，或反引号句子（`` `getUserViews - sends correct request with headers` ``）。

账号和收藏相关行为必须覆盖：

- `AccountViewModelTest`：账号列表去重、旧当前会话迁移后的读取、登录保存、切换账号清理缓存、别名修改免认证、凭据修改重新认证、退出保留账号记录、删除当前/非当前账号。
- `FavoritesViewModelTest`：只接受 Movie/Series/Episode、类型筛选、最近收藏/评分/年份/名称排序、刷新保留旧内容、单集数据交给横向卡片布局。
- 账号切换测试必须断言旧账号快照不会继续作为当前账号内容；收藏取消测试必须断言乐观更新失败时只回滚收藏列表。

**纯函数测试**：直接覆盖所属模块的计算与判断。例如 `domain/model/BaseItem.kt` 的 `resolvePlaybackPositionTicks`、`ui/player/PlayerPlaybackSupport.kt` 的 `resolveResumeStartPositionMs`。

**版本与设置测试**：版本显示和 Emby 鉴权头读取 `BuildConfig.VERSION_NAME`，版本代码读取 `BuildConfig.VERSION_CODE`。保留专门测试数字排序、预发布过滤、升级迁移的固定版本样例。更新检查分别覆盖无正式版、已有新版、已是最新版、请求失败和重复点击。用 MockWebServer 检查未确认时无附件请求、跳转目标、摘要和取消清理，用设备验证安装器只读授权、拒绝及继续安装。

**必须覆盖的路径**：成功 + 错误 + 关键中间态（刷新保留旧内容、乐观更新回滚、取消不覆盖结果）。播放/凭据边界变化必须覆盖同源、相对地址、外部绝对地址三类 URL。

## Lint 与编译约定

- `lint { disable += "UnsafeOptInUsageError" }`：Media3 `@UnstableApi` 太多，已全局放行，关键边界仍标 `@OptIn(UnstableApi::class)`。
- `ExperimentalMaterial3Api` 通过 `freeCompilerArgs` 全局 opt-in，文件内仍保留 `@OptIn` 标注习惯。
- 所有依赖版本只进 `gradle/libs.versions.toml`。

## 禁止模式

- 吞异常（见 error-handling.md 反模式清单）。
- UI 直接拼 Emby endpoint / 图片 URL / 播放 URL，或在 URL query 放 `api_key`（外部字幕/播放流走 `EmbyUrlBuilder` 的同源校验除外）。
- DTO 穿透到 ui/domain。
- 新增只有一个实现、没有替换需求的接口（现有接口清单之外）。
- 为无离线需求的功能建数据库/缓存层。
- 硬编码版本号到模块 build 文件。
- 提交非 UTF-8 编码或乱码中文的源文件。

## 常见回归

- 播放会话缺失或 PlaybackInfo 失败时显示可操作的错误。生产环境禁止回退到测试流。
- 切换、删除或退出账号时核对内容缓存和图片缓存。密码不落盘。
- 修改图片缓存上限后重启应用，核对 Coil 磁盘缓存配置。

## Review 检查单

- [ ] 按[代码评审](../workflow.md#代码评审)核对结果复用、状态归属、必要防护和执行成本。
- [ ] 分层边界未被打穿（ui 不 import data 实现/DTO）
- [ ] Emby 接口集中在 `EmbyApi`，弹幕与更新检查走各自的客户端，UI 不拼网络参数
- [ ] 错误路径有状态出口，无吞异常，`CancellationException` rethrow
- [ ] 行为变化配了 JVM 单测，三条 Gradle 验证命令通过
- [ ] 依赖版本进 `gradle/libs.versions.toml`；文件 UTF-8；无新增死代码
- [ ] 按[同步表](../workflow.md#文档与测试同步表)核对使用说明、测试、示例、规范和图源
- [ ] 涉及混淆敏感改动（新 DTO / 新依赖 / 反射 / native / `proguard-rules.pro`）时，跑了 `assembleRelease` + 真机启动验证无 FATAL EXCEPTION（详见 [r8-proguard-guidelines.md](./r8-proguard-guidelines.md)）
- [ ] 新增依赖前查过官方是否自带 consumer ProGuard rules，未预防性加 `-keep class xxx.** { *; }`
