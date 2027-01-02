# Vplay Android 交接

先读[项目指南](AGENTS.md)，再从[源码与回归入口](docs/architecture/vplay.evidence.md)定位要改的功能。构建步骤见 [README](README.md)，开发流程见[项目规范](docs/spec/workflow.md)。

## 待验证

| 场景 | 已知状态 | 下一步 |
| --- | --- | --- |
| 折叠屏 | 内外屏切换和悬停已在模拟器验证，真机待测 | 用折叠屏真机播放同一条目，切换外屏、展开和悬停。检查进度、字幕、播控位置和退出后的方向。见[折叠屏操作](docs/usage/playback.md) |

## 容易出错的地方

- **播放方向**　全屏时防误触锁同时锁定方向，系统分屏只锁触控。片尾仍响应内外屏切换。验证系统旋转偏好时避免用 `uiautomator dump` 读取控件，部分设备会因此改写锁定角度。用传感器、坐标点击和窗口状态核对左右横屏及解锁恢复，见[前端规范](docs/spec/frontend/index.md)。
- **应用更新**　自动检查通常间隔 24 小时。发版后用上一正式版在独立测试环境验证启动提示、真实附件下载、安装授权和取消后继续安装。核对安装后的版本号和 APK 摘要。更新弹窗直接显示发布说明，优先使用纯文本。见[发布要求](docs/spec/ci.md#正式版更新)。
- **蓝光定位**　直出 M2TS 在去掉前缀后的 188 字节地址上建 PCR 索引，HTTP Range 使用 192 字节包地址。ISO 仍按 CLPI 定位。调整 Media3 后复验连续跳转、回到片头和原搜索回退，见[蓝光定位规范](docs/spec/frontend/bluray-playback-guidelines.md#直出-m2ts-的定位实验)。
- **弹幕偏好**　设置页和播放器共用一份偏好，按字段保存。改动后用 `SettingsViewModelDanmakuTest` 验证跨页编辑，用 `VplaySliderGestureTest` 和 `DanmakuViewTest` 验证抬手档位和重新开启后的排版。真机步骤见[前端规范](docs/spec/frontend/index.md)。
- **弹幕授权**　地址和用户令牌分开填写。修改地址会清空旧令牌。旧版保存的完整地址仍可用，不能把最后一段路径直接当成令牌。改动后跑 `ServiceSettingsTest` 和 `DandanplayDanmakuSourceTest`，核对[接口路径](docs/danmaku-api.md)。
- **重播与换号**　片尾结束一轮上报，释放媒体才移除监听器。刷新凭据前核对服务器和用户，切号停播只处理原媒体。Media3 仍持有初始地址，HLS 子列表、分片和字幕每次请求都按注册键取最新凭据，并核对当前地址映射。复验 `PlaybackCoordinatorTest`、`PlaybackServiceCoordinatorBindingTest` 和[连播验收](docs/spec/frontend/auto-next-acceptance.md)。
- **切集和媒体信息刷新**　详情预选只交给目标条目的播放器，失败重试在当前 ViewModel 内复用。直达播放先合并读取标题和章节，缺名先查同季列表。切集时保留完整媒体注册键，旧回调不能清理新集。用 `StateRecoveryRegressionTest` 检查切集取消。同一条目的标题或封面刷新要保留选轨和播放错误。切换条目时再清除旧错误。用 `PlayerViewModelTest` 检查晚到的回调和重试位置。
- **字幕排查**　先确认选中的轨道，再核对 Cue 文本和实际画面。三步分别检查，详见[字幕规范](docs/spec/frontend/subtitle-guidelines.md)。

> **维护要求** 只保留下一位接手人需要的状态、待办、易错条件和复验入口。解决问题后移除对应待办，长期规则归入模块规范。
