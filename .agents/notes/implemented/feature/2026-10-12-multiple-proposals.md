# 整批发布建议，由作者逐份保存

Status: implemented

## 问题

一次请求可能涉及多个章节与设定。生成中断不能留下空章或覆盖作者最新草稿。

## 决策

任务成功后原子发布最多八份建议。CREATE 在保存时分配正式 ID。UPDATE 需要在本轮完整读取并将结果送达模型，保存时还要校验版本。见[建议契约](../../../../docs/subsystems/setting-edit-proposals.md)。

## 备选方案

**每个任务只允许一份建议。** 以任务为唯一键方便查询，但每个目标都需要单独一轮。[V15](../../../../backend/src/main/resources/db/migration/V15__create_and_multiple_proposals.sql)将该约束改为轮内顺序索引。

## 影响

失败轮次不发布建议。每份审阅要独立跟踪状态，并发保存同一新建建议必须得到同一个对象。见 [CreateProposalsIT](../../../../backend/src/test/java/com/mojie/config/CreateProposalsIT.java)。
