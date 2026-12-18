---
name: start
description: "开始 Vplay 开发任务，确认现有改动和适用规范。"
---

阅读[项目指南](../../../AGENTS.md)、[项目交接](../../../HANDOFF.md)和[开发流程](../../../docs/spec/workflow.md)。在仓库根目录运行 `git status --short --branch`，保留已有改动。

按任务选读对应的模块规范，沿实际调用链确定修改范围和最小验证。跨模块改动先在 `verify/<任务>/` 记录目标、约束和验收条件。
