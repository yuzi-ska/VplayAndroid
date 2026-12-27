# Vplay Android 项目指南

## 项目定位

Vplay 是基于 Kotlin、Jetpack Compose、Material 3 与 AndroidX Media3 的 Emby Android 客户端。应用使用单 `app` 模块。使用和构建见 [README](README.md)，分层规范见 [项目文档](docs/README.md)。

## 强制执行

### 代码质量与必要防护

> **必须**
>
> - 所有代码禁止面向结果编程。功能正确、代码整洁、可维护性和性能都属于验收条件。禁止为通过某个用例或呈现预期画面，硬编码特例、掩盖错误、重复执行或绕过已有契约。
> - 从问题产生处修复。同一操作优先复用已有结果和状态来源，删除没有独立职责的转发、重复转换和无效分支。
> - 只为明确的风险编写防护，在负责该风险的边界处理。已有保证不重复检查。保留必要的输入校验、鉴权、取消、晚到结果隔离和失败恢复，不为假想场景叠加兜底、重试或抽象。
> - 评审时检查正常路径和相关失败路径。涉及性能取舍时，用有代表性的输入比较请求、读写、遍历次数或耗时，确认改动有效。

### 隐私内容与填写

> **必须**
>
> - 项目文档和所有拟入库或外发的内容都使用公开可复现的数据。禁止写入个人姓名、邮箱、账号、个人路径、私人服务地址、本机 SDK/JDK 路径、个人设备序列号或 ADB 标识，以及真实环境变量值、凭据和签名材料。范围包括代码、文档、测试数据、文件名、提交说明、截图和附件。
> - 命令示例使用仓库相对路径。地址示例使用 `example.com`。设备说明只记录 Android API 级别、屏幕尺寸或折叠姿态等复现所需条件。配置示例只写键名、占位符或运行时引用。
> - 应用本机配置放在 Git 忽略的 `local.properties`，密钥文件放在 `.secrets/`。一次性变量通过当前 shell 注入，CI 凭据通过 GitHub Secrets 注入。

### 暂存、提交与外发

> **必须**
>
> 1. 按文件暂存。暂存前打开拟提交的截图和附件，检查可见内容、元数据和压缩包内的文件。使用项目认可的非私人 Git 提交邮箱，例如 GitHub noreply 地址。
> 2. 提交前在本机运行 `git diff --cached --name-status` 和 `git diff --cached`，逐项检查路径和内容。确认 `pre-commit` 已启用，并运行 `python3 scripts/privacy/check.py`。Windows 可使用 `python`。安装方法见 [CI 与提交门禁](docs/spec/ci.md)。
> 3. 发现隐私内容立即停止提交、推送或外发。替换或移除原值后重新暂存并复查。已经进入待推送历史的隐私内容须先从该历史清除。报告只写命中位置和类别。
> 4. 禁止强制添加受忽略的本机文件，禁止用 `--no-verify`、`continue-on-error` 或禁用检查绕过门禁。向公开仓库发布前，对实际待公开的文件和提交说明重新执行本节检查。

### 文件归位

> **必须**
>
> - 根目录保留项目入口、许可证、构建文件及工具要求的固定入口。长期文档放 `docs/`，项目交接见 [HANDOFF.md](HANDOFF.md)。新增根目录文件夹须在下表补写用途和提交范围。
> - JVM 测试放 `app/src/test/`，设备测试放 `app/src/androidTest/`，可复用脚本放 `scripts/<用途>/`。
> - 一次性脚本、截图、日志和临时配置放 `verify/<任务>/`。本次任务创建的临时文件在验证完成后清理。根目录禁止存放一次性脚本、临时环境文件和测试产物。

## 根目录

| 路径 | 用途 | Git |
| --- | --- | --- |
| `app/` | Android 应用源码、资源和测试 | 入库，构建产物留在本地 |
| `gradle/` | Gradle Wrapper 和依赖版本目录 | 入库 |
| [`docs/`](docs/README.md) | [英文说明](docs/README.en.md)、使用指南、开发规范、架构和 API 文档 | 入库，`docs/design/` 设计原稿和 `docs/development.md` 本地保留 |
| `scripts/` | 可复用的构建、测试和隐私检查脚本 | 入库，`scripts/perf/results/` 本地保留 |
| `.github/` | GitHub Actions 工作流 | 入库 |
| `release/` | 项目内唯一保留 APK 的目录，存放签名包、校验记录和对应源码包 | 本地 |
| `verify/` | 一次性验证脚本和产物 | 本地 |
| `.secrets/`、`local.properties` | 本机密钥、签名材料和应用配置 | 本地 |
| [`.agents/skills/`](.agents/skills/) | 项目开发技能和配套资源 | 入库，新增技能需在干净克隆中可用 |
| `.claude/`、`.codex/` | 编码工具的本机配置 | 本地 |
| `.gitea/` | 可选的本地 Gitea 配置，按需创建 | 本地 |
| `.idea/`、`.gradle/`、`.kotlin/`、`build/` | IDE 配置、构建缓存和生成产物 | 本地 |
| `.git/` | 当前克隆的 Git 元数据 | 本地，由 Git 管理 |

## 技术基线

- JDK 17，CI 固定使用 17
- Gradle 8.13 / AGP 8.13.2
- Kotlin 2.3.0
- compileSdk 36 / targetSdk 36 / minSdk 26
- Compose BOM 2026.06.00
- Media3 1.10.1（含 `media3-exoplayer-hls`，STRM/外链 m3u8 建源必需）
- AndroidX Window 1.5.1（折叠屏 Tabletop 姿态适配）
- OkHttp 5.4.0
- Robolectric 4.14.1 + `compose-ui-test-junit4`（随 `:app:testDebugUnitTest` 运行）

依赖版本统一维护在 `gradle/libs.versions.toml`，不得在业务模块中零散声明版本。

## 代码边界

| 包（位于 `app/src/main/java/com/vplay/android/`） | 职责 |
| --- | --- |
| `ui` | Compose 页面、组件、导航和 UI 状态 |
| `domain` | 独立于 Android UI 和网络实现的领域模型与 Repository 契约 |
| `data` | Emby API、DTO、映射、Repository 实现和 DataStore |
| `core` | 网络、日志、通用工具和依赖装配 |
| `playback` | Media3 Service、媒体源、播放会话和设备能力 |

UI 通过 domain 契约访问业务数据，既有缓存、设置、首页和弹幕接口按[分层规范](docs/spec/backend/directory-structure.md#依赖方向)使用；Emby HTTP 接口统一收敛在 `data/emby`；播放器 UI 只连接 MediaController，不直接创建 ExoPlayer。新增逻辑优先沿现有业务域收敛，避免按单个功能点拆出零散文件或微型抽象。

## 字幕与播放不变量

- 字幕轨选择、字幕响应解码与字幕画面渲染是三个独立环节，修复时必须用实际轨道、Cue 文本和截图分别定位。
- 字幕字体统一交给 Android 系统与 Media3 正常回退；APK 不打包字幕字体，不解析 ASS `[Fonts]`，也不下载或路由 Emby 字体 Attachment。字幕文本保持原始 Unicode；不得把 PUA 硬编码替换成某个汉字，也不得按剧集补丁伪造字形。
- ASS/SSA 渲染保留作者字号和定位，只清理会破坏可读性的颜色、字体族和字符级字号 Span。
- 直板机和合盖外屏浏览时保持竖屏，常规播放页独立跟随传感器。全屏防误触锁同时锁定当前方向，解锁恢复跟随。系统分屏只锁触控。片尾隐藏锁和旋转键，随当前显示区恢复浏览方向。禁止修改系统旋转设置。折叠屏展开态和大屏（≥600dp）默认使用 `UNSPECIFIED` 遵守系统自动旋转，保留 Tabletop 悬停分屏。
- 播放器统一使用纯 Compose 播控（`PlayerView.useController = false`，常规全屏采用左下角布局、零淡入淡出动画、0ms 单击显隐、左右窄边缘 20% 双击快退/快进 10s、中央 60% 双击暂停/继续、长按 2x 临时倍速、锁屏防误触与横屏/宽屏右侧半透明抽屉），不得回退原生 XML `PlayerControlView` 或长期遮挡视频中央画面。
- `PlaybackService` 接入音频焦点（`USAGE_MEDIA` + `AUDIO_CONTENT_TYPE_MOVIE`）、拔耳机暂停、持续会话订阅及 `MediaSession` 系统媒体控制（标题/副标题/认证封面 `CacheBitmapLoader`/`setSessionActivity`）；PiP 宽高比统一钳位在 `[100/239, 239/100]` 并提供 `sourceRectHint`。
- 播放退出、切集、网络地址探测和异步会话更新必须处理取消与晚到结果，避免旧状态回写；同条目异步刷新 `MediaMetadata` 不得清除轨道错误或覆盖用户选轨。
- 音频软解由自构建的 Media3 FFmpeg 扩展承担（`app/libs` 内 AAR，白名单仅 `ac3/eac3/dca/truehd`、arm64-only），集成固定 `EXTENSION_RENDERER_MODE_ON`（平台优先：有硬解的机型不受影响）；不得向白名单加视频解码器；重建与升级见 `scripts/ffmpeg/README.md`。

字幕细则见 [字幕规范](docs/spec/frontend/subtitle-guidelines.md)。

## 安全不变量

- 密码框必须 `KeyboardType.Password` + `autoCorrectEnabled = false`（共享常量 `ui/components/CredentialInput.kt`），且不得删除 `PasswordVisualTransformation`（a11y 掩码与禁复制来自它）；用户名框关自动纠错。
- 凭据脱敏只有一个入口：`core/network/SecretRedaction.redactSecrets`；所有日志走 `core/log/Logger.formatLogMessage`（release 只保留 `w`/`e`），错误详情弹窗展示的原文也必须先脱敏。
- 本地落盘的 `accessToken` 统一经 `data/session/SessionTokenCipher`（Android Keystore AES-256-GCM）加密存储，读取旧明文自动兼容迁移；图片与封面 URL 严禁携带 `api_key`，只经请求头 `X-Emby-Token` 对信任源鉴权。
- `android:allowBackup="false"`，不允许恢复备份白名单；服务器地址允许 `http://`，但 UI 必须对明文连接明示风险（不剥协议、标「明文」）。

## CI/CD 与发布

> **必须**
>
> - 合并到 `main` 前通过隐私检查、Wrapper 校验、JVM 单测和 Release Lint。`main` 推送后通过未签名 Release 打包门禁。失败时修复原因并重跑。详见 [CI 与提交门禁](docs/spec/ci.md)。
> - 性能测量、真机验收和公开发布统一使用本机 `:app:assembleRelease` 的签名产物。签名配置从 `local.properties` 注入，签名材料禁止写入源码、日志、缓存或 CI Artifact。
> - 项目内的 APK 只允许保留在仓库根目录的 `release/`。本机签名交付包统一命名为 `release/vplay-android-<versionName>-<versionCode>-release.apk`。同版本修复也要更新交付包、校验值和构建记录。对外发布时同步递增 `versionName` 和 `versionCode`，记录 SHA-256 与对应 Git 提交号。
> - 弹幕服务地址和可选用户令牌由用户在设置页分开填写，默认留空。构建脚本和 CI 不读取、不注入弹幕地址或凭据。更新检查只读取公开仓库的正式 Release。

## 验证要求

播放器与字幕修改除上述门禁外，还应安装本机 `:app:assembleRelease` 的签名产物，在真实设备覆盖进入、播放、控制栏显示/隐藏、字幕切换、目标时间点画面、退出恢复以及 Logcat 异常检查。

## 每次交付前

> **必须**
>
> - 按[安装包归位与清理](docs/spec/ci.md#安装包归位与清理)核对交付包。构建和测试结束后清理 `release/` 外的所有 APK，包括 Gradle 产物、测试包、设备回读包和临时副本。交付前扫描整个项目，含隐藏和 Git 忽略目录，确认目录外 APK 数量为 0。
> - 对照本次变更逐项执行[文档与测试同步表](docs/spec/workflow.md#文档与测试同步表)。同一批改动更新受影响的说明、示例、测试与验收步骤。行为变更必须有对应单元测试和模块规范。
> - 每次交付前对照代码差异检查[架构说明](docs/architecture/vplay.architecture-understanding.md)。组件增删或改名、依赖方向、外部服务、数据存储、状态归属、关键流程或异常分支变化时，同批更新受影响的正文、Mermaid 图、生命周期表和[源码与回归入口](docs/architecture/vplay.evidence.md)。按[架构复验步骤](docs/spec/workflow.md#架构复验)核对。
> - 用旧名称、旧配置键和旧行为搜索遗漏，覆盖文档、架构图源、测试数据、脚本和注释。发现漏项时，修正内容并把触发条件和检查位置补进同步表或模块规范。
> - 交付时列出更新的文档、执行的测试和待验证项。只有下一位接手人需要了解的行为、待办或易错点发生变化时才更新交接。写清复验入口，移除已完成的待办。个人环境、临时分析和排查过程不写入交接。
