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
