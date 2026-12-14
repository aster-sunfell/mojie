# 墨界仓库协作规则

从[系统架构](docs/architecture.md)了解运行机制。修改前按任务主题检索 [.agents/notes/implemented/](.agents/notes/implemented/)，按需查阅提案、否决原因或历史取舍，无需遍历全部笔记。历史报告与封存笔记仅供追溯。

- 代码、测试和现有文档不足以解释长期取舍时，在同一 PR 中更新对应笔记。局部机械修改无需立项。
- 重大待实施方案从 `proposed/` 开始。已做出的决策可直接放入 `implemented/`。按[笔记规范](.agents/notes/README.md)记录实际考虑过的备选及代价，不推测历史动机。
- 变更行为、路径或默认值时同步修正文档与笔记。保留仍适用的理由，检查替代关系和入链。不得修改已封存内容。
- 执行 `node scripts/verify-notes.mjs` 及[相关测试](docs/testing.md)。实测模型会产生费用，常规验证使用离线用例及模拟模型。
