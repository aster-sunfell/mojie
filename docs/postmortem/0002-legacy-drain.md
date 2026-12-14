# 0002 新版部署程序无法正确检查旧版对话库

## 摘要

V20 升级准备期间，部署程序按新版任务表查询仍在运行的 V17 数据库，还假设迁移前后对话行逐一相同。前者会阻塞排空，后者会把正常迁移误判成数据不一致。旧测试替换了数据库操作。现在回归测试从旧库备份出发，执行真实迁移并篡改一条测试消息，验证校验能识别内容变化。

## 时间线

1. 2026-12-10，[引入回复任务的版本](https://github.com/aster-sunfell/mojie/blob/d81af41d9a9281d26ee7c87ecdcd0b34bcc01481/scripts/mojie_deploy.py)在排空时直接查询新表，摘要只计入已有对话和消息。
2. 同日的[修复](https://github.com/aster-sunfell/mojie/commit/724f92753cd532245f84095e554f1a5e63e458f0)按旧表是否存在选择查询，补齐预期行，并在 CI 加入 PostgreSQL 升级测试。

以上影响依据源码和隔离测试判定。没有证据表明生产环境丢失过对话或发生停机。

## 根因与漏检

排空发生在候选库迁移之前，旧库仍使用 `tb_agent_run`。[V18 迁移](../../backend/src/main/resources/db/migration/V18__conversation_jobs.sql)会给没有对话的历史任务补建对话和提问，有回答时再写一条消息。仅比较现存行会拒绝这些预期变化。

[旧测试](https://github.com/aster-sunfell/mojie/blob/d81af41d9a9281d26ee7c87ecdcd0b34bcc01481/scripts/test_mojie_deploy.py)用模拟驱动控制排空步骤和摘要结果，覆盖了失败回退流程，却没有在旧表上执行查询，也没有比较迁移产生的新行。

## 防复发措施

[数据库查询](../../ops/mojie_ops/database.py)按源库结构计算活动任务和迁移后的预期摘要。[升级测试](../../ops/tests/test_upgrade.py)验证旧任务能阻止排空，随后备份、恢复、迁移并对比摘要。改动候选库一条回答后，消息摘要必须变化，源库摘要保持原值。实际升级步骤见[自动更新手册](../cookbook/safe-update-operations.md)。
