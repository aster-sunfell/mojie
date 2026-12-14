# 每次工具调用后向模型回填剩余预算

Status: implemented

## 问题

[工具预算复盘](../../../../docs/postmortem/0001-tool-budget.md)中，模型在最后一次请求仍要求继续调用工具，导致已读材料无法用于最终回答。

## 决策

[工具循环](../../../../backend/src/main/java/com/mojie/agent/service/loop/AgentLoop.java)将模型和工具的已用、剩余次数以及 `finalResponseRequired` 写入每次工具结果。错误也消耗预算，批量调用以最后一条结果为准。服务端独立执行预算检查，整批超过余量时不执行任何一项。

## 备选方案

**只在系统提示中列出总上限。** 请求更短，但实测仍有模型算错余量，尤其在多工具批次或纠错后。

## 影响

模型可以据此及时收尾。预算字段占用工具文本额度，也可能泄露到作者可见的回答中，见[失败样本 BC-003](../../../../evals/datasets/consistency/bad-cases/BC-003.yaml)。
