# 音频软解规范（Media3 FFmpeg 扩展）

适用范围：`PlaybackService` 的 `DefaultRenderersFactory` 装配、`app/libs` 内的 FFmpeg 扩展 AAR（含 R8 规则与
JNI 装载）、`scripts/ffmpeg/` 的重建流程，以及"设备平台缺音频解码器"场景（DTS/TrueHD、无杜比授权机型）的真机验收。

## 范围与目标

- 软解只覆盖设备平台缺失的音频编码，白名单固定 `ac3`、`eac3`（含 JOC）、`dca`（DTS 家族，含 DTS-HD MA）、`truehd`。
  AAC/MP3/FLAC/Opus/Vorbis/AMR/G711 等平台自带软解，不编入；**任何情况下不得向白名单加入视频解码器**。
- 视频永远硬解：扩展中的 `ExperimentalFfmpegVideoRenderer` 会被 `DefaultRenderersFactory`（Media3 1.10.1）
  顺手反射装配，但白名单不含视频解码器且平台优先，它不会接管任何视频轨；不得为了"允许视频软解"而扩展白名单。
- 集成方式固定 `EXTENSION_RENDERER_MODE_ON`（平台优先）：有硬解的机型/编码继续硬解，缺解码器的自动落 FFmpeg 软解。
  **禁止改为 `PREFER`**（会把所有杜比/DTS 强制软解，改变有硬解机型的行为与耗电）。
- DTS 5.1 软解输出的 16-bit PCM，在确认的双声道输出设备上采用客户端标准下混；中置必须等量进入左右声道，不能只保留环绕或通过任意增益掩盖声道错误。只处理 FFmpeg 的 DTS 输入，平台 Renderer、AC3/EAC3/TrueHD、mono/stereo、未验证的 7.1/float 与多声道设备保持原输出路径。
- PCM 处理器与输入类型由单个扩展 Renderer/Sink 在播放线程拥有。输出路由查询只发生在配置或设备事件中，不逐帧发系统查询；路由变化必须先写完正在重试的缓冲，再排空旧处理链并切换配置。Seek/reset 释放旧缓冲与配置；配置错误进入现有播放器错误流程。
- 6→2 系数按输入声道 `[FL,FR,FC,LFE,SL,SR]` 的逐行顺序排列：FL/FR=1，中置左右=0.7071，LFE 左右=0.5，左右环绕分别=0.7071。Media3 1.10.1 的 `createForConstantPower(6,2)` 默认数组是按输出列排列的，不能直接用于此次逐行矩阵；应通过真实声道 impulse 测试验证左右和中置，而非只核对声道数量。
- 下混输出为未截断的 float PCM，放在现有整数静音/变速处理之后，避免混音前后整数截断丢失峰值余量。解码器的输入 PCM 位深选择仍使用原 Sink 的格式支持策略，不能全局开启 FFmpeg float 输出改变其他编码。不得任意加增益、固定按最坏情况衰减实际对白、自动增益或限幅；系统音量继续由 Android 控制，输出设备前仍存在物理满幅限制，不能宣称任意内容在系统最大音量绝不削波。验收须包含满幅线性测试、默认静音/变速处理链、实际片段峰值，以及从低音量开始的升降和恢复测试。

## 设备能力声明（DirectPlayProfile 门控）

- `AndroidDeviceProfile` 的 `DirectPlayProfile.AudioCodec` 只在 arm64 软解真实可用（`System.loadLibrary("ffmpegJNI")` 不抛 `UnsatisfiedLinkError`）时才声明 `dts`/`truehd`，任何时候都不声明 `dts-hd`（DTS 家族统一由 `dts` 覆盖，扩展侧只把 `audio/dts(-hd)` 一并映射到 `dca` 解码器）；产品禁转码，声明了解不了的 codec 只会被判 DirectPlay 后静音。
- 能力判定必须直探 `System.loadLibrary("ffmpegJNI")`，不要用 `FfmpegLibrary.isAvailable()`：后者失败时经 media3 `LibraryLoader` → `android.util.Log`，在 JVM 单测里 `Log.getStackTraceString` 返回 null 会让 NPE 从 catch 块逃脱（原词：逃逸），且它在首次失败后即记下 `loadAttempted`、之后静默返回 false，问题极难复现。
- `ac3`/`eac3` 不参与门控：它们由厂商 Dolby 解码器承担（软解白名单同样含 `ac3`/`eac3`），且是改动前就一直声明的既有行为；已知残留是「老 armv7 且无 Dolby 解码器的设备仍可能声明 ac3/eac3」，本次不处理。

## 依赖与构建

- AAR 以 `implementation(files("libs/lib-decoder-ffmpeg-1.10.1-arm64.aar"))` 引入；官方不发布该扩展到 Maven，
  制品随仓库分发，避免每个构建者（含 CI 门禁）安装 NDK。
- 重建/升级（Media3 大版本、FFmpeg 版本、白名单变更）固定组合与步骤见
  [scripts/ffmpeg/README.md](../../../scripts/ffmpeg/README.md)（NDK r26b + FFmpeg release/6.0 + Media3 1.10.1）。
- 许可：AAR 链入 FFmpeg（LGPL 2.1+，非 GPL 构建）。对外分发需附声明与源码获取途径（随开源流程处理）。

## 运行时与 R8

- AAR 自带 consumer rules（`-keepclasseswithmembernames ... native <methods>` 与
  `FfmpegAudioDecoder.growOutputBuffer`），保证 JNI 名称不被混淆；不得删除或覆盖。发布包可核对 dex 中仍含
  `Landroidx/media3/decoder/ffmpeg/` 类、APK 内 `lib/arm64-v8a/libffmpegJNI.so` 存在。
- 软解线程名为固定值 `ExoPlayer:SimpleDecoder`；`top` 会截断为 `ExoPlayer:Simpl`——grep 校验时不要用完整未截断名匹配
  （会漏）。`ppid` 内有该线程 + 无平台音频 codec 实例 = 音频走软解。
- `FfmpegLibrary` 的 MIME→解码器映射（1.10.1）：`audio/ac3`→`ac3`、`audio/eac3`/`audio/eac3-joc`→`eac3`、
  `audio/dts(-hd)`→`dca`、`audio/true-hd`→`truehd`；能否解码只取决编译白名单，无运行时开关。

## 真机验收口径（arm64 真机 / Android 16 基线，2026-10-04 实测）

- 出声证据链：logcat `Loaded FfmpegAudioRenderer.` + `libffmpegJNI.so` 装载成功 → 音频 `STATE_ACTIVE`
  （DTS-HD MA 为 5.1/48kHz PCM、路由扬声器）→ 人工试听确认。
- 硬解回归：《阿凡达》（E-AC3）在 ON 形态必须仍由平台解码——`dumpsys media.metrics` 可见
  `OMX.dolby.eac3.decoder`，且进程内不得出现音频软解线程。
- 性能记录（4K HDR 硬解 + DTS-HD MA 软解）：FFmpeg 解码线程均值 ≈6.6%（单核口径），App 总负载 ≈0.65 核。
- 体积记录：`libffmpegJNI.so` 1,166,536 B（剥符号）→ APK +1,196,107 B（+30.6%）。
