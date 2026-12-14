# 缩短测试时长并保留真实租约过期

Status: implemented

## 问题

等待完整生产租约会拖慢 CI。只测服务方法也无法证明 JVM 被强制终止并重启后的行为。

## 决策

[ReplyJobProcessIT](../../../../backend/src/test/java/com/mojie/config/ReplyJobProcessIT.java)观察到续约后终止自己的后端进程，以五秒租约等待自然过期。[测试参数](../../../../docs/testing.md)同时缩短心跳和扫描间隔。生产默认仍为六十秒。

## 备选方案

**用 SQL 回写过期时间。** 完成很快，却跳过最后一次真实续约到回收之间的等待。进程测试只读执行记录。

## 影响

测试覆盖[恢复策略](../architecture/2026-12-10-reply-job-leases.md)，并核对正式回答只发布一次。仍需打包后端、准备隔离存储并等待进程启动。
