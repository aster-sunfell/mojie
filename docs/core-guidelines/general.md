# 通用设计

## G.1 让配置和使用者共用同一份定义

开发、生产和测试各自提供环境值。验证部署行为时直接使用交付的 Compose 模板，测试只替换端口、凭据和数据卷等隔离参数。另写一份服务定义会让演练漏掉生产挂载变化。见[部署演练决策](../../.agents/notes/implemented/process/2026-12-14-compose-ownership.md)。

## G.2 用稳定标识区分重发和新操作

为可能重复提交的写入明确幂等范围和重复响应。网络重发沿用原请求标识，用户主动发起的新操作单独标识。设计时同时考虑响应丢失和并发提交，检查正式对象的数量与返回标识。见[新建建议测试](../../backend/src/test/java/com/mojie/config/CreateProposalsIT.java)。

## G.3 同一概念沿用同一名称

新增或重命名跨端字段时先核对[术语表](../glossary.md)。同一版本交付的内部接口可以直接改名，在同一次变更中同步更新后端模型、接口契约、前端、评测和测试。用[接口测试](../../backend/src/test/java/com/mojie/config/ConversationStreamingIT.java)核对响应字段与空值，用[客户端测试](../../web/src/features/agent/useReplyJob.test.jsx)验证状态切换。外部契约和持久化数据的兼容需求单独评估。
