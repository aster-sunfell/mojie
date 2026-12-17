# 文档维护

[架构](architecture.md)说明整体流程，[子系统](subsystems/README.md)维护行为与接口，[术语表](glossary.md)统一名称。接口变更同步[相关契约](subsystems/http-sse.md)。同一事实只在负责页面维护，其他页面链接过去。

[开发](development.md)和[测试](testing.md)面向贡献者。管理员操作放在 `cookbook/`，作者操作放在 `user/`。[设计规则](core-guidelines/README.md)指导实现，[审查规则](defensive-patterns/README.md)说明怎样识别缺陷。

[复盘](postmortem/README.md)记录失效经过与漏检原因，[决策笔记](../.agents/notes/README.md)记录取舍。外部调研引用固定版本。一次性验收结果留在提交或 CI，模型失败证据由[评测工程](../evals/README.md)维护。

移动文件前检查非 Markdown 引用。[Skill 指南](user/skills.md)中的示例由后端校验测试和对话浏览器测试共同读取。
