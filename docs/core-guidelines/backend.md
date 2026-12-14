# 后端设计

## B.1 事务由服务层划定

接口层解析请求并调用业务服务。一次操作涉及的仓储共享服务开启的事务，JDBC 适配器使用事务绑定的连接。跨模块调用经过对方提供的业务接口。见[事务决策](../../.agents/notes/implemented/architecture/2026-10-02-backend-layers.md)和[模块边界测试](../../backend/src/test/java/com/mojie/architecture/ModuleRulesTest.java)。

## B.2 外部请求与持锁写入分开

先在短事务中预留调用额度、记录输入引用，提交后再请求模型。响应到达后重新检查当前任务和执行权，在同一事务中记录结果与事件。需要一致读取的详情查询使用独立快照。见[运行时事务](../subsystems/runtime.md)。
