# 多建议实测证据（2026-10-12）

[原始报告](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/verification/create-multiple-proposals-2026-10-12.md)记录了测试环境和历次尝试。两次运行分别对应 [BC-005](../datasets/content-creation/bad-cases/BC-005.yaml) 和 [BC-004](../datasets/content-creation/bad-cases/BC-004.yaml)。[部分完成记录](create-multiple-proposals-live-partial-2026-10-12.json)中仅发布两份建议。下文保留最终运行的范围核查。

模型为 SiliconFlow 的 deepseek-ai/DeepSeek-V3.2；隔离服务端口 18082、数据库 mojie_create_live_test。测试将故事构思与“为我创建 任务，世界观和写作约束”放在同一条消息中，不使用额外 Skill。最终证据：[真实模型记录](create-multiple-proposals-live-2026-10-12.json)。

最终运行 SUCCEEDED，用时 250.067 秒，7 次模型请求、6 次工具调用，产生 4 份 CREATE 草稿。保存前正式设定目录为空；任务、世界观和写作约束三份草稿分别为 251、413、343 字，逐份确认并重复确认后，实际目录恰有三项，全部为完整 v1，重复确认返回相同 ID。

模型还额外拟了一份 CHARACTER 人物稿，已拒绝，未创建正式对象。因此功能链路验收通过（verified=true），但严格“只生成请求的三份”检查未通过（strictRequestedScope=false）。提示词约束不能保证供应商完全遵守请求范围；这项模型行为限制保留在证据中，没有用重试掩盖。
