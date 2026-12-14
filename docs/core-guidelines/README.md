# 工程设计规则

按改动范围阅读对应页面。每条规则保留稳定编号，写明适用边界、做法和验证入口。业务字段归[子系统](../subsystems/README.md)，具体缺陷检查归[审查规则](../defensive-patterns/README.md)。

| 领域 | 设计问题 |
| --- | --- |
| [通用](general.md) | 配置归属、可重试操作与跨端命名 |
| [后端](backend.md) | 事务所有权与外部调用 |
| [前端](frontend.md) | 异步状态、草稿保存与按需加载 |
| [数据交换](data-exchange.md) | 公开数据和事件恢复 |
| [提示词](prompt.md) | 材料权限与模型收尾 |
