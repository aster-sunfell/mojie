# 墨界的请求、任务与写入边界

墨界以作品为写作范围，对话保存作者消息和正式回答。提交一条消息会创建回复任务。任务可以有多次执行尝试，也可以产生多份建议。**只有作者审阅保存，建议才会改变正式章节或设定。**

查阅[术语表](glossary.md)和[子系统索引](subsystems/README.md)可定位各对象的接口与约束。

## 一次回复如何完成

```mermaid
sequenceDiagram
    participant W as 写作工作台
    participant A as Spring Boot
    participant P as PostgreSQL
    participant M as 模型供应商
    W->>A: 发送消息和请求标识
    A->>P: 一起提交消息、任务、版本快照和活动槽
    A-->>W: HTTP 202 和 replyJobId
    A->>P: 工作线程领取任务并创建执行尝试
    loop 在预算内按需读取
        A->>M: 请求回复
        M-->>A: 文本或工具调用
        A->>P: 提交步骤、证据和事件
        A-->>W: SSE 更新
    end
    A->>P: 成功时一起发布正式回答和建议
    W->>A: 作者审阅后保存
    A->>P: 校验版本并提交正文、修订和审阅状态
```

1. **受理**　登录会话确定账号，`clientRequestId` 处理同一账号内的重复请求。服务校验对话序号并占用作品与对话活动槽。对话命名独立执行，手动标题优先。见[消息和上下文](subsystems/unified-assistant-context.md)。
2. **执行**　空闲工作线程领取已提交的任务，续约并校验执行身份。失去租约的尝试不能继续写入。自动重试沿用任务 ID，作者手动重试创建关联的新任务。见[事务与重启恢复](subsystems/runtime.md)和[租约决策](../.agents/notes/implemented/architecture/2026-12-10-reply-job-leases.md)。
3. **取材**　模型按需读取已保存的作品信息。搜索固定[章节版本视图](../.agents/notes/implemented/architecture/2026-09-28-chapter-search-view.md)。[Skill 引用](subsystems/conversation-skills.md)锁定版本，[指导文本](subsystems/context-only-skills.md)不扩展工具权限。
4. **展示**　浏览器按任务读取一致快照，从游标后订阅已提交事件。重连仍按序号恢复。见 [HTTP 与 SSE](subsystems/http-sse.md)。
5. **保存**　失败或取消不会发布候选稿。新建建议在保存时才分配正式对象，修改建议要校验基准版本。多份建议分别审阅。见[建议与冲突处理](subsystems/setting-edit-proposals.md)。

## 模块和存储

[前端工作台](../web/README.md)维护编辑草稿和回复展示。[后端](../backend/README.md)按业务划分模块。API 接收请求，服务编排事务，仓储提供数据接口，基础设施实现 JDBC 和模型通信。模型网络调用在持锁事务外进行。边界由[分层测试](../backend/src/test/java/com/mojie/architecture/LayerRulesTest.java)和[模块测试](../backend/src/test/java/com/mojie/architecture/ModuleRulesTest.java)检查。

PostgreSQL 保存账号、作品、对话、任务、事件和文件清单。SeaweedFS 私有桶保存 Skill 文件。恢复需要同时核对数据库与对象。见[备份与恢复](cookbook/conversation-skills-operations.md)。

## 运行环境

[本地开发](development.md)使用宿主机应用和容器化基础服务。生产发布包含 backend 和 web 两个应用镜像。启用自动更新的主机另有维护网关。候选环境在独立数据卷中迁移，提交发布后恢复当前环境以保留新写入。见[自动更新手册](cookbook/safe-update-operations.md)。

[测试说明](testing.md)给出现行验证命令。[故障复盘](postmortem/README.md)记录已发现的失效机制和回归保护。
