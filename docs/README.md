# Vplay Android 文档

[项目首页](../README.md) · [English](README.en.md)

## 使用指南

- [首次使用、弹幕和更新](usage/setup.md)介绍登录、第三方服务配置、数据共享范围及升级。
- [播放与折叠屏](usage/playback.md)说明如何使用外屏、悬停分屏和播放设置，以及息屏后怎么接着看。

## 开发与维护

- [项目指南](../AGENTS.md)说明代码边界，[项目交接](../HANDOFF.md)列出待办和易错点。
- [项目技能](../.agents/skills/)按任务组织。支持技能的工具可从 `start` 开始，其他工具可直接阅读相应目录的 `SKILL.md`。
- [架构说明](architecture/vplay.architecture-understanding.md)从系统全景、外部服务和本地数据讲到[应用组件](architecture/vplay.architecture-understanding.md#应用组件)、[包依赖](architecture/vplay.architecture-understanding.md#包依赖)、[播放流程](architecture/vplay.architecture-understanding.md#一次播放如何完成)与[错误恢复](architecture/vplay.architecture-understanding.md#播放错误与恢复)。
- [开发规范](spec/index.md)收录界面、数据、播放和测试约定。
- [开发流程](spec/workflow.md)说明任务从开始到验证、提交和交接的做法。

## 接口参考

- [弹幕服务 API](danmaku-api.md)说明文件匹配、弹幕拉取和响应格式。
