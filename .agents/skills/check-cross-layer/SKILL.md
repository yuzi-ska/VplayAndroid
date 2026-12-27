---
name: check-cross-layer
description: "Vplay 改动跨越页面、数据或播放层，尤其涉及多处写入、隐式传参或重复处理时，复查契约、取消和回归。"
---

在仓库根目录执行 `git status --short` 和 `git diff --name-only HEAD`。选取受影响的路径，按[跨层检查](../../../docs/spec/guides/cross-layer-thinking-guide.md)复验。

| 改动 | 追踪路径 | 检查 |
| --- | --- | --- |
| Emby 数据 | 请求 → DTO → 映射 → 领域模型 → ViewModel → Compose | 字段缺省、兼容响应、用户提示和取消 |
| 设置或会话 | 输入 → 校验 → DataStore → 重新读取 → 消费方 | 默认值、旧值迁移、清空和写入失败 |
| 播放 | PlayerViewModel → MediaController → PlaybackService → PlaybackCoordinator | 目标条目、会话、晚到结果、切集和退出 |
| 公共工具或常量 | 定义 → 所有调用点 → 测试与文档 | 按[代码复用指南](../../../docs/spec/guides/code-reuse-thinking-guide.md)确认归属 |

遇到全局对象或依赖调用顺序的传参，追到写入、消费、重试和清理处。用切换条目或账号的场景核对归属。判断中间层是否承担转换、隔离或生命周期管理，对照[开发流程](../../../docs/spec/workflow.md)核实可省去的重复工作。

用 `git grep -n -F "旧符号" -- app/src docs` 查找遗漏，另查未跟踪的新文件。核对分层和导入，用实际操作或测试复验原问题，报告受影响路径、结果和剩余风险。
