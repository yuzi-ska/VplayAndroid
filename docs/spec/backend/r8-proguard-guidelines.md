# R8 / ProGuard 规范

> Release 构建启用 R8 和资源裁剪。配置入口为 `app/build.gradle.kts` 和 `app/proguard-rules.pro`。
> 本文档规定后续修改必须遵守的 R8 兼容规则，避免运行时 ClassNotFoundException / NoSuchFieldException。

---

## 现状

- `app/build.gradle.kts` release 块：`isMinifyEnabled = true` + `isShrinkResources = true`
- AGP 8.0+ R8 fullMode 默认开启，无需在 `gradle.properties` 配 `android.enableR8.fullMode`
- `proguardFiles` 用 `proguard-android-optimize.txt`（非 deprecated 的 `proguard-android.txt`）
- `app/proguard-rules.pro` 保留需要的签名、注解、JNI 方法名和异常类名。

## 资源语言过滤

- `androidResources.localeFilters` 选取中文语言资源，完整地区列表见 `app/build.gradle.kts`。
- **localeFilters 按完整 qualifier 精确匹配**：`"zh"` 命不中 `"zh-rCN"`；依赖库的中文全部以 `zh-rCN/zh-rTW/zh-rHK` 形式存在，必须逐个列出。新增对外语言时同步维护该列表（列表漏写等于该语言资源被裁剪）。
- 其余语言回退依赖库 default（英文）与应用 default values（中文）；本应用自身无 locale 目录，界面中文文案不受影响。

## keep 规则最小化原则

**现代 AndroidX 库自带 consumer ProGuard rules**，R8 自动应用，无需手动 keep。当前已确认自带的库：

| 库 | 版本 | 自带 consumer rules | 是否需要手动 keep |
| --- | --- | --- | --- |
| kotlinx.serialization | 1.8.0 | 是（默认 Companion 已覆盖） | 否（除非用命名伴生对象） |
| OkHttp / okio | 5.4.0 | 是（JAR 内 `META-INF/proguard/okhttp3.pro`） | 否（仅加 dontwarn 消除 JSSE 探测噪音） |
| Coil3 | 3.2.0 | 是 | 否 |
| androidx.media3 | 1.10.1 | 是 | 否（连反射建源 `HlsMediaSource$Factory` 的 keep 也由 AAR 自带，见下节） |
| Jetpack Compose BOM | 2026.06.00 | 是 | 否（可选加 `-checkdiscard` 强制剥离 @Preview） |
| DataStore Preferences | 1.1.7 | 是（1.1.x 已修复反射问题） | 否 |

**新增依赖时**：先查官方文档/GitHub README 是否自带 consumer rules，再决定是否加 keep。不要预防性加 `-keep class xxx.** { *; }`，这会让 R8 失去优化空间。

## Media3 反射建源

- `media3-exoplayer-1.10.1.aar` 自带 `proguard.txt`，其中已含 `-keepclasseswithmembers class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { <init>(androidx.media3.datasource.DataSource$Factory); }`，Dash / SmoothStreaming / Rtsp 与各 decoder Renderer 构造器同理；AGP 自动合并 consumer 规则，**不要手写这些 keep**，重复声明只会在 `-printconfiguration` 里变成噪音。
- HLS 只有单独模块才有实现：`DefaultMediaSourceFactory` 按 MIME 反射加载 `HlsMediaSource$Factory`，类不在 classpath 时 `Class.forName` 抛出的 `ClassNotFoundException` 会被包装成 `IllegalStateException` 从建源处抛出（不是 `ClassNotFoundException` 上抛）。因此 `media3-exoplayer-hls` 必须在 `app/build.gradle.kts` 显式声明，漏了就表现为「m3u8 一点播就崩」，而不是缺 keep。
- 用本机签名 Release 播放 STRM 外链 m3u8，确认出现首帧，并检查 Logcat 中的反射加载错误。


## 必须手动 keep 的场景

### 1. kotlinx.serialization 命名伴生对象

DTO 用默认 `Companion` 时无需 keep。若新增 DTO 用**命名伴生对象**（非默认 `Companion` 名字），必须在 `proguard-rules.pro` 加：

```proguard
-keepattributes InnerClasses
-if @kotlinx.serialization.Serializable class com.vplay.android.YourDtoClass { static **$* *; }
-keepnames class <1>$$serializer { static <1>$$serializer INSTANCE; }
-keepclasseswithmembers, allowshrinking, allowobfuscation, allowaccessmodification class com.vplay.android.YourDtoClass { *; }
```

**当前项目 DTO 层（`data/emby/dto/*`）全部用默认 Companion，无需此规则。** 新增 DTO 时确认伴生对象名。

### 2. native methods

项目包含蓝光读取和 FFmpeg 音频解码 JNI 库。保留 native 方法名，并检查打包后的库与目标 ABI。

```proguard
-keepclasseswithmembernames class * { native <methods>; }
```

（已写入 `proguard-rules.pro`）

### 3. Kotlin 协程 Continuation

R8 fullMode 下保留 Continuation 签名，避免协程状态机被误裁：

```proguard
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
```

（已写入 `proguard-rules.pro`）

### 4. 异常类名（keepnames）

错误详情弹窗与 logcat 直接展示异常类名；R8 默认会把 `EmbyHttpException` 一类改名成 `c` / `f9.c`，弹窗就成了「异常：c」：

```proguard
-keepnames class * extends java.lang.Throwable
```

保留应用和依赖库的异常类名，方便从日志和详情弹窗识别失败类型。

### 5. 自定义反射调用

若新增代码用 `Class.forName` / `getDeclaredField` / `getDeclaredMethod` 等反射访问类或字段，必须 keep 被反射的类。**优先避免反射**，用接口注入或 sealed class 替代。

## Release 构建验证流程

> **必须** 新增序列化模型时，验证混淆后的解析路径。更新检查涉及 `GitHubRelease` 和 `GitHubAsset`，用正式版响应核对版本、说明、附件大小和摘要，用 404 核对空状态。

R8 启用后，每次涉及混淆敏感的改动（新增 DTO / 新增依赖 / 反射调用 / native 方法）必须跑：

```bash
./gradlew :app:testDebugUnitTest   # 单测先过
./gradlew :app:lintRelease         # Release Lint 先过
./gradlew :app:assembleRelease     # R8 + Lint Vital Release 必须通过
```

release 构建通过后，**必须真机安装 release APK 做启动验证**（R8 可能引入运行时 ClassNotFoundException）：

```bash
# 核验交付包后，将 APK_NAME 设为本次交付文件名。
adb install -r "release/${APK_NAME:?请指定本次交付的 APK 文件名}"
adb shell am start -n com.vplay.android/.MainActivity
adb logcat -d AndroidRuntime:E *:F  # 确认无 FATAL EXCEPTION
```

涉及播放 / 详情 / 收藏 / 设置 / 搜索核心路径改动时，真机端到端跑一遍（启动 → 登录 → 首页 → 媒体库 → 详情 → 播放 → 收藏 → 设置 → 搜索）。

## 禁止模式

- **禁止** `-keep class okhttp3.** { *; }` / `-keep class androidx.media3.** { *; }` 这类过度保留，会让 R8 失效。
- **禁止** 在 `build.gradle.kts` 模块文件硬编码库版本，统一收敛到 `gradle/libs.versions.toml`。
- **禁止** 用 `proguard-android.txt`（已 deprecated 且含 `-dontoptimize`），必须用 `proguard-android-optimize.txt`。
- **禁止** 在 release 构建失败时用 `-dontwarn` / `-dontobfuscate` 绕过，必须定位根因。
- **禁止** 提交未在 release APK 真机验证过的混淆敏感改动。

## 修改 proguard-rules.pro 的规则

1. 新增 keep 规则前先确认库是否自带 consumer rules（查官方文档）。
2. keep 规则必须附注释说明用途（哪个库 / 哪个反射场景）。
3. 调试时可临时启用 `-printconfiguration build/outputs/logs/r8-configuration.txt` 输出 R8 最终合并规则集，排查冗余后删除该行。
4. keep 规则改动必须跑 release 构建 + 真机启动验证。
