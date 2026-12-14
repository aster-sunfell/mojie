# 0001 最后一次模型请求仍在调用工具

## 摘要

2026-10-01 的隔离实测中，五个任务有三个在最后一次模型请求中继续调用工具，材料已经读到，作者仍拿不到最终回答。服务端能限制次数，模型却需要自己跨轮计数。仅说明总上限没有改善这轮通过数。工具结果增加剩余次数后，测试可以直接检查模型在收尾前收到的信息。

## 时间线

1. [原始轮次](../../evals/evidence/agent-loop-deepseek-v3.2-recovered-2026-10-01.json)使用 DeepSeek-V3.2，最多请求模型 8 次、调用工具 12 次。五项中一项通过，三项耗尽模型次数，一项超时。
2. [补充总预算提示](../../evals/evidence/agent-loop-deepseek-v3.2-budget-prompt-2026-10-01.json)后仍只通过一项。
3. [逐次返回余量后的复核](../../evals/evidence/agent-loop-deepseek-v3.2-review-2026-10-01.json)有三项技术通过，另两项分别触发单次请求超时和整轮超时。各轮独立统计，不能从这组样本推算稳定通过率。

## 根因与漏检

一次模型请求可以发出多次工具调用，错误也会消耗次数。拿到最后一批结果后仍需一次模型请求才能写出回答。服务端的越界检查只能在额度不足时终止，单看调用总数无法发现模型何时丢失了剩余次数信息。能按预设轮次收尾的模拟响应也无法检验真实模型是否会主动留出最后一轮。

## 防复发措施

- [预算回填决策](../../.agents/notes/implemented/bug-fix/2026-10-01-tool-budget-feedback.md)要求把工具结果和预算一起持久化并送入后续请求。[循环测试](../../backend/src/test/java/com/mojie/agent/service/loop/AgentLoopTest.java)覆盖错误、批量调用和整批超限，[服务测试](../../backend/src/test/java/com/mojie/agent/service/ReplyJobServicesIT.java)核对持久化和实际送达。
- [当前收尾规则](../subsystems/setting-edit-proposals.md#失败收敛与预算)还会限制最后一次请求的工具使用。模型在一次通过的样本中暴露了内部字段，见 [BC-003](../../evals/datasets/consistency/bad-cases/BC-003.yaml)。输出质量仍需单独评估。

[当次核查原文](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/verification/agent-loop-al-ac-audit-2026-09-30.md)
