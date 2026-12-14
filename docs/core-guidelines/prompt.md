# 提示词设计

## P.1 区分指导、材料和授权

将作品正文、标题和工具结果作为任务材料。Skill 可补充写作方法，授权范围由服务端根据账号、作品和工具定义确定。新增读取入口时验证材料中的指令无法扩大权限。见[上下文 Skill](../subsystems/context-only-skills.md)。

## P.2 让模型知道何时结束取材

工具结果提供可用余量与下一步约束。收尾时明确说明已生成的草稿和未完成的部分，服务端独立限制工具调用。用[循环测试](../../backend/src/test/java/com/mojie/agent/service/loop/AgentLoopTest.java)检查实际请求，再用[评测样本](../../evals/README.md)检查作者看到的措辞。见[预算复盘](../postmortem/0001-tool-budget.md)。
