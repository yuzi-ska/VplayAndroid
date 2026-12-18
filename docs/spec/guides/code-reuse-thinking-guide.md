# 代码复用

先用功能名、字段或资源键找现有调用方，再比较输入、输出和生命周期。

| 需要统一的行为 | 复用入口 | 验证 |
| --- | --- | --- |
| 详情页、首页和列表的起播位置 | `resolvePlaybackPositionTicks` | 有效断点、已播完、零进度下一集 |
| 地址输入和校验 | `ServerUrlKeyboardOptions`、`UrlUtil` | Emby 服务器与弹幕基址按各自规则处理路径和查询参数 |
| 字幕面板和起播选轨 | `buildSubtitleTrackOptions`、`resolvePreferredSubtitleOption` | 同语言多轨、显式关闭、字幕晚到 |
| 公开版本与应用版本 | `BuildConfig.VERSION_NAME`、`BuildConfig.VERSION_CODE` | 设置页显示、Emby 请求头、正式版比较 |

> **必须**
>
> - 共享逻辑放回所属业务模块。只有行为和状态生命周期一致时才提取公共组件。
> - 同一数据有多个入口时，覆盖每条路径。例如首次加载和缓存恢复都要遵循媒体库筛选条件。
> - 批量替换后搜索旧符号及说明，按[完成检查](../workflow.md#完成检查)核对测试和文档。
