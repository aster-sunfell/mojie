# 由业务服务管理事务

Status: implemented

## 问题

一次保存可能涉及章节、修订和多条审阅决定。各仓储独立提交会留下未完成的审阅。

## 决策

接口层调用服务层。服务通过仓储接口访问数据并确定事务范围，JDBC 适配器共享事务绑定的连接。[LayerRulesTest](../../../../backend/src/test/java/com/mojie/architecture/LayerRulesTest.java)检查依赖方向。

## 备选方案

**每个 JDBC 操作自行提交。** 简单请求的处理代码更短，却无法原子回滚组合保存。见[重构验证](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/verification/backend-three-layer-refactoring-2026-10-02.md)。

## 影响

业务变更可以整体回滚。仓储接口增加了映射工作，持锁事务还必须避开模型网络请求。
