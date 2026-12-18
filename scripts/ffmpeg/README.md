# FFmpeg 音频软解扩展（重建指南）

`app/libs/lib-decoder-ffmpeg-1.10.1-arm64.aar` 是 Media3 `decoder_ffmpeg` 模块的自构建产物，用于补上
平台缺失的音频解码器：`ac3`、`eac3`（含 E-AC3/JOC，Atmos 元数据不做对象渲染）、`dca`（DTS/DTS-HD/DTS-HD MA）、
`truehd`。**仅 arm64-v8a；不含任何视频解码器**（视频永远硬解）。运行期约束见
[音频软解规范](../../docs/spec/frontend/audio-soft-decode-guidelines.md)。

官方扩展不发布到 Google Maven，必须按 Media3 官方 README 自建。本仓库固定组合（2026-10 实测）：

- Media3 **1.10.1**（tag）
- NDK **r26b**（`26.1.10909125`，官方 build 脚本同期测试版本）
- FFmpeg **release/6.0**（浅克隆提交 `b4a62c3`）

## 重建步骤（Windows Git Bash 实测通过；Linux/macOS 同理）

1. 取源码：

   ```bash
   # media3（只用到 libraries/decoder_ffmpeg 与构建脚本）
   curl -L -o media3-1.10.1.tar.gz https://github.com/androidx/media/archive/refs/tags/1.10.1.tar.gz
   tar -xzf media3-1.10.1.tar.gz

   # FFmpeg 6.0 放进模块的 jni 目录
   git clone --filter=blob:none --no-checkout \
     https://github.com/FFmpeg/FFmpeg.git \
     media-1.10.1/libraries/decoder_ffmpeg/src/main/jni/ffmpeg
   git -C media-1.10.1/libraries/decoder_ffmpeg/src/main/jni/ffmpeg checkout b4a62c32549b8295691a8e0ff2c9b82188923159
   ```

2. 安装 NDK r26b：`sdkmanager "ndk;26.1.10909125"`

3. 编译静态库。让本地的 `ANDROID_NDK_HOME` 指向已安装的 NDK，再把工具目录加入 PATH。

   ```bash
   export PATH="$ANDROID_NDK_HOME/prebuilt/windows-x86_64/bin:$PATH"
   bash scripts/ffmpeg/build_ffmpeg_arm64.sh \
     "$PWD/media-1.10.1/libraries/decoder_ffmpeg/src/main" \
     "$ANDROID_NDK_HOME" \
     windows-x86_64 21 ac3 eac3 dca truehd
   ```

   `HOST_PLATFORM`：Windows=`windows-x86_64`、Linux=`linux-x86_64`、macOS=`darwin-x86_64`。
   产物落 `<module>/src/main/jni/ffmpeg/android-libs/arm64-v8a/`。

4. 打 AAR：在 media3 仓库给 `libraries/decoder_ffmpeg/build.gradle` 的 `android.defaultConfig.ndk`
   加 `abiFilters 'arm64-v8a'`（否则 CMake 会按全部 ABI 找静态库而失败），然后：

   ```bash
   ./gradlew :lib-decoder-ffmpeg:assembleRelease
   ```

   产物：`libraries/decoder_ffmpeg/buildout/outputs/aar/lib-decoder-ffmpeg-release.aar`
   （AGP 会自动剥符号；其中 `jni/arm64-v8a/libffmpegJNI.so` 约 1.11 MiB）。

5. 覆盖 `app/libs/lib-decoder-ffmpeg-<版本>-arm64.aar`，跑门禁（单测/Release Lint/assembleRelease）
   并按规范做真机验收（DTS/TrueHD 出声 + 杜比硬解回归 + CPU/体积记录）。

## 验收基线（2026-10-04）

- 体积：AAR 563,609 B；装包增量 +1,196,107 B（+30.6%）；`libffmpegJNI.so` 1,166,536 B（剥符号）。
- 播放期 CPU（4K HDR 硬解 + DTS-HD MA 软解）：FFmpeg 解码线程均值 ≈6.6%（单核口径）。
- 行为：有硬解的机型/编码继续硬解（如本机 E-AC3 走 `OMX.dolby.eac3.decoder`）。

## 许可

AAR 静态链接 FFmpeg（LGPL 2.1 或更高版本）。[第三方声明与源码入口](../../app/src/main/assets/licenses/ffmpeg-NOTICE.txt)随 APK 打包。对外分发时同时提供对应源码和可重新链接的构建材料。
