# 测试说明

从仓库根目录运行以下命令。后端测试需要 JDK 21 和 Maven 3.9，前端和浏览器测试还需要 Node.js 22。使用 SDKMAN 时可先运行 `sdk env`。

## 隔离环境

后端集成测试和浏览器测试需要独立的 PostgreSQL 18 测试库和 SeaweedFS 测试桶。先准备好两者，并设置以下环境变量。示例使用本机测试端口，请按实际配置调整。

```bash
export MOJIE_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:15432/mojie_test
export MOJIE_TEST_DB_USER=mojie MOJIE_TEST_DB_PASSWORD=test_only
export MOJIE_S3_ENDPOINT=http://127.0.0.1:18333 MOJIE_S3_BUCKET=mojie-test
export MOJIE_S3_ACCESS_KEY=mojie_test MOJIE_S3_SECRET_KEY=test_only
```

后端集成测试为每个用例创建独立 schema，结束后删除。浏览器测试会在指定库中执行迁移、创建账号和测试数据。请使用可丢弃的空库与私有桶，避免连接开发库或生产环境。以下测试使用本地模拟模型。

## 后端和前端

```bash
MOJIE_TEST_LOCAL_HTTP=1 mvn -f backend/pom.xml verify
npm --prefix web ci
npm --prefix web test
```

`mvn verify` 包含 [ContentHttpIT](../backend/src/test/java/com/mojie/content/ContentHttpIT.java)。测试登录临时账号，通过 HTTP 创建 100 章和 200 条设定，逐页核对全部 ID，并检查中文、Emoji、换行和重复保存后的历史版本。未设置测试数据库时，依赖 PostgreSQL 的用例会跳过。

## 回复任务进程测试

缩短测试租约的理由和保留的验证条件见[进程恢复测试决策](../.agents/notes/implemented/testing/2026-12-14-process-recovery.md)。

[ReplyJobProcessIT](../backend/src/test/java/com/mojie/config/ReplyJobProcessIT.java) 随 `mvn verify` 和后端 CI 一起运行。仅筛选这组集成测试时，在配置好上面的隔离环境后执行以下命令。

```bash
mvn -f backend/pom.xml -Dit.test=ReplyJobProcessIT verify
```

Maven 在集成测试前打包后端。每个用例通过 JDK 21 启动独立的后端进程，使用临时密钥、测试账号和本地模拟模型。

- 取消用例在模型请求阻塞时取消任务，再占满两个工作线程，确认排队任务取消后不会调用模型。两种情况都检查 SSE 终态回放。
- 重启用例先确认心跳已续约，再强制终止自己的后端进程并重启。它等待租约自然过期，只读查询执行记录，确认首次执行因 `LEASE_EXPIRED` 中断、重试成功且只发布一条回复。已完成任务、待采纳建议和原文版本应保持不变。

进程测试和使用 [RuntimeFixture](../backend/src/test/java/com/mojie/support/RuntimeFixture.java) 短时间配置的服务测试采用下表中的测试值。日常开发和生产使用默认值。

| 参数 | 默认值 | 测试值 |
| --- | ---: | ---: |
| 任务租约 | 60 秒 | 5 秒 |
| 心跳间隔 | 15 秒 | 1 秒 |
| 过期扫描间隔 | 2 秒 | 500 毫秒 |
| 空闲线程轮询间隔 | 250 毫秒 | 100 毫秒 |
| 重试基础间隔 | 2 秒 | 100 毫秒 |

心跳间隔必须短于租约。重试等待时间取基础间隔乘以当前尝试次数和供应商 `Retry-After` 两者中的较大值。任务截止时间和最多三次尝试的限制保持不变。

## 浏览器回归

```bash
(cd web && npx playwright install chromium && npm run test:e2e)
```

Playwright 自行启动后端、模拟模型和 Vite，使用本机端口 18080、18081 和 15173。[对话测试](../web/e2e/conversation.spec.js)覆盖跨轮记忆、Skill 加载、查阅资料和后续修改建议的采纳。

## 模型评测

用例修订及线上调用的边界见[评测策略](../.agents/notes/implemented/testing/2026-12-14-model-evaluation.md)。

[评测工程](../evals/README.md)独立管理样本、历史失败记录、执行与评分。CI 运行离线校验和工具单元测试。连接模型需手动执行，可能产生费用。

## 运维测试

[运维模块](../ops/README.md#开发与测试)独立测试部署状态恢复、备份完整性和发布清单。CI 另外提供一次性 PostgreSQL 18 容器验证旧版数据迁移。使用本地生产镜像的[容器演练](../ops/README.md#隔离演练)可单独运行。
