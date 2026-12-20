# 蓝光 ISO 读取组件

`app/src/main/jniLibs/arm64-v8a/libblurayJNI.so` 固定使用 VideoLAN **libbluray 1.5.0** 和 **libudfread 1.2.0**。
它只提供未加密 UDF 镜像的正片、MPLS/CLPI 索引和文件读取，不包含视频解码、编码、重封装、BD-J 或交互菜单。
现有 Media3 TS 解析器、MediaCodec 视频硬解和 FFmpeg 音频扩展继续承担原有职责；不重复打包 FFmpeg。

## 可复现构建

安装 Python 3.12+、Android NDK r26b (`26.1.10909125`)，在仓库根目录执行：

```sh
python scripts/bluray/build.py --ndk /path/to/android-sdk/ndk/26.1.10909125
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

Windows PowerShell 将 `python` 和 NDK 路径替换为本机值，Gradle 使用 `./gradlew.bat`。
脚本只下载两个固定源码包，校验 SHA-256，生成头文件，以 API 26 / arm64 / 16 KiB 页对齐构建并剥除符号。编译时将源码路径映射到仓库相对路径，构建后检查二进制中是否仍有本机目录。
下载和中间文件位于忽略的 `build/bluray/`；离线可用 `--source-cache <包含两个 tar.xz 的目录>`。
Gradle 直接打包该 `.so`，日常构建不需要重新下载或安装 NDK。

源码包及校验值固定在 `build.py`。`bluray_jni.c` 编译时包含原版 `bluray.c`，仅为只读 SeekMap 访问已缓存的 NAV/CLPI，
避免 `bd_seek_time` 改变正在读取的文件位置；没有修改或另写 MPLS/UDF 协议实现。
`bdj_disabled.c` 明确阻止创建 JVM；链接的未使用函数通过 section GC 删除。

## 运行约束

- 镜像必须通过既有 Emby 原始流返回完整 ISO 字节，Range 必须严格返回 206 和匹配的 Content-Range。
- 每个媒体源的目录与正片共用 4 MiB 块缓存。首次打开片段命中已有目录块时留出一个槽，供拖动后重开文件使用。正片按需消费 HTTP 响应，顺序读取时最多提前请求下一段。缓存与取消规则见[蓝光播放规范](../../docs/spec/frontend/bluray-playback-guidelines.md)。
- ISO 通过 CLPI 定位。Emby 直出的 M2TS 复用会话内 PCR 索引，按需插值，校正失败时使用 Media3 搜索。两者都允许从非 IDR 的 H.264 I 帧恢复，普通 188 字节 TS 使用默认策略。
- libbluray 选择正片播放列表，Media3 按顺序裁剪与拼接 IN/OUT，并统一章节、Seek、音轨和字幕的时间。
- SeekMap 只查询缓存索引，不发请求或移动 native 文件指针。ISO 换块等待预读最多 500 ms，超时后取消预读并同步请求。退出取消在途 Range，最后一个文件句柄关闭后释放 native 上下文。
- 当前不支持加密、DVD、菜单或 HDMV TrueHD 类型 `0x83`；遇到这些输入明确报错。普通文件的原有 TrueHD 音频扩展不受影响。
- BDMV 目录需要可读取的 MPLS、CLPI 和全部引用 M2TS；服务器磁盘路径不转换为 Android 文件地址，也不选最大 M2TS 冒充原盘。

## 许可与源码

libbluray 和 libudfread 使用 LGPL-2.1-or-later。APK 的 `assets/licenses/` 包含许可和声明。
完整上游源码可从 [libbluray 1.5.0](https://download.videolan.org/pub/videolan/libbluray/1.5.0/libbluray-1.5.0.tar.xz)
和 [libudfread 1.2.0](https://download.videolan.org/pub/videolan/libudfread/libudfread-1.2.0.tar.xz) 获取；
本目录包含应用桥接、禁用 BD-J 的代码和重建脚本，可重建或替换独立共享库。
