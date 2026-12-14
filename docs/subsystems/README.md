# 子系统索引

从[系统架构](../architecture.md)看一次回复的完整路径。查单个对象时先看[术语表](../glossary.md)。

| 要确认的行为 | 负责说明的页面 |
| --- | --- |
| 消息受理、对话命名、按需取材与历史上下文 | [统一助手](unified-assistant-context.md) |
| 事务、活动槽、任务领取、续租、取消和恢复 | [运行时](runtime.md) |
| 公开字段、HTTP 分页、SSE 事件和重连游标 | [HTTP 与 SSE](http-sse.md) |
| 本轮读取证据、候选稿发布、审阅保存和冲突 | [章节与设定建议](setting-edit-proposals.md) |
| 显式引用的解析、版本选择和重试 | [对话中的 Skill 引用](conversation-skills.md) |
| Skill 文件读取、兼容性和工具权限边界 | [上下文 Skill](context-only-skills.md) |

前后端入口见[后端说明](../../backend/README.md)和[工作台说明](../../web/README.md)。要复现行为，按[测试说明](../testing.md)选择隔离环境。
