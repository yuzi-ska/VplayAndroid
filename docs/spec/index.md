# Vplay Android 维护规范入口

前端规范覆盖 Compose 界面和交互，后端规范覆盖 Android 工程内的 `domain`、`data`、`core`、`playback`。

## 规范索引

| 规范 | 适用范围 |
| --- | --- |
| [开发流程](./workflow.md) | 开始任务、验证、交接和提交 |
| [CI 与提交门禁](./ci.md) | 本地隐私检查、合并门禁、Release 打包 |
| [前端规范](./frontend/index.md) | Compose UI、导航、主题、交互、屏幕状态、ViewModel 模式 |
| [后端规范](./backend/index.md) | Emby API、Repository、DTO、DataStore、播放数据边界（细分：目录结构 / 持久化 / 错误处理 / 日志 / 质量测试 / R8 ProGuard） |
| [思考指南](./guides/index.md) | 跨层改动、复用判断、编码前检查 |

## 维护原则

> **必须**
>
> - 每次交付按[文档与测试同步表](workflow.md#文档与测试同步表)逐项核对。发现遗漏时，同步更新模块文档、相关测试和对应检查项。
> - 行为变更必须有对应测试。涉及新增 DTO、第三方依赖、反射、原生方法或 keep 规则时，按 [R8 规范](./backend/r8-proguard-guidelines.md) 执行 Release 构建和真机启动验证。
> - 先查现有规范，再按模块补齐已实现的约束。短期计划放 `verify/<任务>/`，任务完成后清理，长期决策写入本目录。
