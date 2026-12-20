# Vplay Android 交接

先读[项目指南](AGENTS.md)，再从[源码与回归入口](docs/architecture/vplay.evidence.md)定位要改的功能。构建步骤见 [README](README.md)，开发流程见[项目规范](docs/spec/workflow.md)。

## 待验证

| 场景 | 已知状态 | 下一步 |
| --- | --- | --- |
| 折叠屏 | 内外屏切换和悬停已在模拟器验证，真机待测 | 用折叠屏真机播放同一条目，切换外屏、展开和悬停。检查进度、字幕、播控位置和退出后的方向。见[折叠屏操作](docs/usage/playback.md) |
| 应用更新 | 已用模拟发布数据验证校验失败、重试、授权和系统覆盖安装。真实 GitHub 附件待验 | 有更高正式版时，用旧版本核对实际附件的摘要、下载重定向和更新结果。见[发布要求](docs/spec/ci.md#正式版更新) |

## 容易出错的地方

- **蓝光定位**　直出 M2TS 在去掉前缀后的 188 字节地址上建 PCR 索引，HTTP Range 使用 192 字节包地址。ISO 仍按 CLPI 定位。调整 Media3 后复验连续跳转、回到片头和原搜索回退，见[蓝光定位规范](docs/spec/frontend/bluray-playback-guidelines.md#直出-m2ts-的定位实验)。
- **弹幕授权**　地址和用户令牌分开填写。修改地址会清空旧令牌。旧版保存的完整地址仍可用，不能把最后一段路径直接当成令牌。改动后跑 `ServiceSettingsTest` 和 `DandanplayDanmakuSourceTest`，核对[接口路径](docs/danmaku-api.md)。
- **切集和媒体信息刷新**　同一条目的标题或封面刷新要保留选轨和播放错误。切换条目时再清除旧错误。用 `PlayerViewModelTest` 检查晚到的回调和重试位置。
- **字幕排查**　先确认选中的轨道，再核对 Cue 文本和实际画面。三步分别检查，详见[字幕规范](docs/spec/frontend/subtitle-guidelines.md)。

> **维护要求** 只保留下一位接手人需要的状态、待办、易错条件和复验入口。解决问题后移除对应待办，长期规则归入模块规范。
