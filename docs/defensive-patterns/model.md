# 模型交互审查

## 同批调用和失败是否正确计数

模型一次返回多项工具请求时，仅在整批结束后扣一次额度会低估成本。检查错误调用也计数，最后一条结果包含准确余量。若整批超额，第一项也不能执行。见[工具循环测试](../../backend/src/test/java/com/mojie/agent/service/loop/AgentLoopTest.java)。

## 供应商的协议标记是否被当作回答

HTTP 200 和非空正文仍可能携带未解析的原生工具调用。对 Chat Completions 返回的 DSML 调用块，核对适配器将其识别为协议错误，避免把它发布给作者。见[适配器测试](../../backend/src/test/java/com/mojie/infrastructure/model/openai/ChatCompletionsModelGatewayIT.java)。

## 内部字段是否通过两条路径泄露

一条路径是直接序列化诊断记录，在内部字段中放入独特标记，核对[作者响应](../../backend/src/test/java/com/mojie/agent/service/AuthorReplyTest.java)不包含它。另一条是模型在自然语言中复述调度字段。即使响应结构正确，仍需按 [BC-003](../../evals/datasets/consistency/bad-cases/BC-003.yaml)检查最终文字。
