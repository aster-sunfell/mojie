# 用 PostgreSQL 保存事务状态

Status: implemented

## 问题

章节保存可能与建议审阅并发发生。部分提交会导致界面上的处理结果和实际版本不符。

## 决策

PostgreSQL 保存修订、任务状态、事件和 Skill 清单。服务层在同一事务里提交关联变更。SeaweedFS 保存不可变的 Skill 文件内容。见[事务边界](../../../../docs/subsystems/runtime.md)。

## 备选方案

**启用 WAL 的 SQLite。** 参考项目的本地部署很简单，但写入串行化和锁行为无法覆盖这里的行锁与并发受理语义。

## 影响

可以在生产所用的数据库引擎上复现版本冲突。开发和集成测试需要 PostgreSQL，备份也要覆盖清单引用的对象。
