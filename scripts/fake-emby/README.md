# 假 Emby 服务（401 / HLS / 弱网回归）

一套最小 Emby 兼容服务，用来在**不动真实服务器、不踢真实账号**的前提下回归三类问题：

- 已登录会话收到 401 时的行为（回登录页、清会话、播放是否停止）
- HLS 建源与多分片播放（本机没有 H.264 编码器，用现成素材 `-c copy` 切片）
- 弱网抖动下的缓冲/错误/恢复表现

只用 Python 标准库，无第三方依赖。

**生成物不进版本库**：HLS 素材、`mode.txt`、日志都落在仓库内 `build/fake-emby/`
（`build/` 已被 `.gitignore` 覆盖），也可以用 `--assets` 指到任意目录。

## 1. 生成 HLS 素材

```powershell
pwsh -File scripts/fake-emby/generate-hls.ps1 -Source ./sample.mp4
# 输出到 build/fake-emby/：long.mp4、video.m3u8、seg000.ts…
# 默认 Loop=5（约 39 秒、5 分片）；需要更长用 -Loop 20（约 155 秒、20 分片）
```

`-Source` 必填：仓库不携带样例视频（`verify/` 已在 `.gitignore` 内），需自备一段 H.264 mp4。
脚本只做 `-c copy`，**不依赖 libx264**（本机 ffmpeg 没有该编码器，重新编码会失败），
但 `ffmpeg` 与 `ffprobe` 都必须在 PATH 里。

## 2. 起服务 + 打通设备

```powershell
python scripts/fake-emby/server.py --port 18096 --mode b
adb reverse tcp:18096 tcp:18096
./gradlew.bat :app:installDebug
adb shell am start -n com.vplay.android.debug/com.vplay.android.MainActivity
```

用 debug 包 + 独立 applicationId（`com.vplay.android.debug`）登录 `http://127.0.0.1:18096`，
**不碰**真机上的正式包与真实账号。

> HyperOS 装完包会弹「安装完成」全屏页抢焦点，先 `am start` 或按 BACK 顶掉再操作。

测试结束后按[安装包归位与清理](../../docs/spec/ci.md#安装包归位与清理)清理本机临时 APK。

## 3. 三种模式

模式写在 `build/fake-emby/mode.txt`（运行中改文件即时生效，无需重启）：

| 模式 | 行为 | 验证点 |
|---|---|---|
| `b` | 正常：Views / Items / PlaybackInfo / m3u8 / ts 全 200 | HLS 建源、多分片播放、跨分片 seek |
| `a` | 登录成功，之后所有已认证请求 401 | 踢线：回登录页 + 「登录已失效」+ 会话清除 |
| `j` | 在 `b` 上对 `/hls/*` 随机延迟 0–800ms，25% 返回 503，10% 提前断连 | 弱网：缓冲/错误提示/自愈或可重试 |

```powershell
Set-Content build/fake-emby/mode.txt 'a'   # 切踢线
Set-Content build/fake-emby/mode.txt 'j'   # 切抖动
Set-Content build/fake-emby/mode.txt 'b'   # 切回正常
```

## 4. 判定标准

**401 踢线**：`adb shell dumpsys media_session` 不再有 `state=PlaybackState`（会话消失）、
App 回到登录页并出现「登录已失效，请重新登录」、`logcat` 中 `FATAL EXCEPTION` 为 0。

**HLS 多分片**：连续采样 `dumpsys media_session` 的 `position` 应跨过 `#EXTINF` 累计的 ≥2 个分片边界；
seek 到 30s 之后仍能继续前进且 `error=null`。

**弱网抖动**：出现缓冲或错误时必须有可见反馈；能自愈或提供「重试」；不允许永久卡死或无提示。

## 5. 清理

```powershell
adb reverse --remove-all
adb shell pm uninstall com.vplay.android.debug
# 结束后台 python 进程；生成物在 build/fake-emby/，随 build 目录一起可随时删除
Remove-Item build/fake-emby -Recurse -Force
```
