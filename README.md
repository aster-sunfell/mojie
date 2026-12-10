# 墨界 Mojie

墨界是一个 AI 辅助小说写作工作台。作者可以管理章节和作品设定，让助手查阅前文、提出修改，并逐处审阅。

## 本地开发

以下步骤适用于 Linux，需要 JDK 21、Maven、Node.js 20+ 和 Docker Compose。所有命令均在仓库根目录执行。

### 首次准备

复制本地配置并安装前端依赖。

```bash
cp -n deploy/.env.example deploy/.env
npm --prefix web ci
```

### 启动服务

先启动 PostgreSQL 和 Nginx。数据库就绪后，命令会返回终端。

```bash
docker compose -f deploy/compose.yaml -p deploy up -d --wait postgres nginx
```

在一个终端启动 Java 后端。脚本会构建应用，启动时自动执行数据库迁移。

```bash
sh scripts/start-local-backend.sh
```

在另一个终端启动前端。

```bash
npm --prefix web run dev
```

浏览器打开 <http://127.0.0.1:8088>。前端支持热更新。修改 Java 代码后，停止后端并重新运行启动脚本。

### 首次登录

后端启动后，先在 PostgreSQL 创建开发账号，再登录工作台编辑作品和章节。要使用写作助手，还需在 `deploy/.env` 中将 `MOJIE_PROVIDER_KEY_FILE` 指向加密主密钥文件，重启后端，再到「设置 → 模型供应商」添加模型。[账号创建与模型配置指南](docs/user-guide/accounts-and-providers.md)

### 停止服务

在前后端终端分别按 `Ctrl+C`，然后停止容器。下次启动可继续使用已有数据。

```bash
docker compose -f deploy/compose.yaml -p deploy stop nginx postgres
```
