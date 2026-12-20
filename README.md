# Vplay Android

[English](docs/README.en.md)

Vplay 是面向 Emby 的原生 Android 客户端，使用 Kotlin、Jetpack Compose、Material 3 和 AndroidX Media3 构建。连接你的 Emby 服务器后，即可浏览媒体库、播放视频和音频，并同步观看进度。

<p>
  <img src="docs/usage/images/home.png" width="30%" alt="首页的续播卡片和剧集列表" />
  <img src="docs/usage/images/library.png" width="30%" alt="媒体库中的剧集海报网格" />
  <img src="docs/usage/images/dark.png" width="30%" alt="深色模式下的剧集详情、播放进度与选集" />
</p>

从左到右依次为首页、剧集库和深色模式下的剧集详情页。截图使用演示数据。

## 安装和更新

从 [GitHub Releases](https://github.com/yuzi-ska/VplayAndroid/releases) 下载 APK。需要 Android 8.0 或更高版本，以及你有权使用的 Emby 服务器。应用不提供媒体内容。

1. 安装后输入 Emby 服务器地址、用户名和密码。
2. 打开「媒体库」选择影片。需要弹幕时，在「设置 → 弹幕 → Dandan API」分别填写服务地址和用户令牌。免授权服务只填地址。
3. 在「设置 → 关于」检查更新。点「立即更新」后，Vplay 下载并校验 APK，再由 Android 提示你确认安装。

详见[首次使用、弹幕和更新](docs/usage/setup.md)。

## 功能

- **媒体库**　浏览电影、剧集和演职人员，搜索、收藏、继续观看，按媒体库筛选首页内容。
- **播放**　支持音轨和字幕切换、播放列表、画中画、系统媒体控制、外链 HLS 和未加密蓝光 ISO。支持常见文本字幕，arm64-v8a 提供 FFmpeg 音频软解。
- **折叠屏预览**　展开后使用侧边导航，水平半折时可用悬停播放。已在模拟器验证，实际设备表现可能不同。操作见 [播放与折叠屏](docs/usage/playback.md)。
- **账号与弹幕**　支持切换本机账号记录、调整缓存，连接弹弹play 兼容服务并在播放时自定义弹幕。

原盘格式与播放条件见 [蓝光播放规范](docs/spec/frontend/bluray-playback-guidelines.md)，弹幕接口见 [弹幕 API](docs/danmaku-api.md)。

## 从源码构建

1. 安装 JDK 17 和 Android SDK Platform 36。有 Android Studio 时可直接打开仓库。
2. 在仓库根目录构建或安装 Debug 版。
3. 打开 Vplay，填写 Emby 服务器地址和登录凭据，再选择媒体库开始播放。

```sh
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

`installDebug` 需要连接设备或启动模拟器。Windows PowerShell 使用 `./gradlew.bat`。

## 开发与验证

| 环境 | 基线 |
| --- | --- |
| Java / Kotlin | JDK 17 / Kotlin 2.3.0 |
| 构建 | Gradle Wrapper 8.13 / AGP 8.13.2 |
| Android | compileSdk 36 / targetSdk 36 / minSdk 26 |
| UI / 播放 | Compose BOM 2026.06.00 / Media3 1.10.1 |

依赖版本统一维护在 [版本目录](gradle/libs.versions.toml)。代码分层见 [架构说明](docs/architecture/vplay.architecture-understanding.md)。

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:lintRelease
```

PR 必须通过隐私检查、Wrapper 校验、JVM 单测和 Release Lint。`main` 推送另有未签名 Release 打包门禁。真机验收和正式发布使用本机签名的 `:app:assembleRelease` 产物，仅在 `release/` 保留 APK，记录版本、SHA-256 和 Git 提交号。构建和测试结束后清理其他目录中的 APK。详见 [CI 与提交门禁](docs/spec/ci.md)。

## 参与开发

- 从[项目指南](AGENTS.md)和[交接说明](HANDOFF.md)开始。[项目技能](.agents/skills/)随源码提供，可直接阅读或在支持的工具中使用。
- [项目文档](docs/README.md)按使用指南、开发规范和接口参考组织。
- 提交前阅读[贡献和隐私要求](docs/spec/ci.md)。报告问题时请附应用版本、Android 版本和复现步骤，移除账号、服务地址和凭据。
- 第三方原生组件的声明和许可见 [licenses](app/src/main/assets/licenses/)。[FFmpeg](scripts/ffmpeg/README.md) 和[蓝光读取组件](scripts/bluray/README.md)各有独立的重建说明。

## 许可证

Vplay Android 采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。分发原版或修改版 APK 时，须按许可提供对应源码，保留许可和版权声明，并注明所做的修改。第三方组件沿用各自的许可。

## 发布社区

[LinuxDO](https://linux.do/)
