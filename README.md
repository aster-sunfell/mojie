# 墨界 Mojie

墨界是一个 AI 辅助小说写作工作台。作者可以管理章节和作品设定，让助手查阅前文、提出修改，并逐处审阅。

## 本地开发

Linux 开发环境需要 Docker Compose v2.24+ 和 Node.js 20+。在仓库根目录执行：

```bash
cp -n deploy/.env.example deploy/.env
npm --prefix web ci
sh scripts/start-local-services.sh
npm --prefix web run dev
```

打开 <http://127.0.0.1:8088>。启动脚本会构建后端镜像，启动 PostgreSQL、后端和 Nginx，并等待后端迁移完成和健康检查通过。Vite 在宿主机提供热更新。修改 Java 后重新运行启动脚本；查看后端日志用 `docker compose -f deploy/compose.yaml -p deploy logs -f backend`。

开发和生产各自使用两个 Docker 命名卷。开发数据库沿用 `deploy_mojie_pgdata`，Skill 包和上传暂存写入 `deploy_mojie_files`，挂载在后端的 `/data`。已有开发环境首次切换时先停止宿主机 Java。如果原文件目录里有已发布的 Skill 包，在启动新后端前按[存储切换说明](docs/design/conversation-skills-operations.md)复制这些包。

后端就绪后在 PostgreSQL 创建开发账号。使用写作助手时，在 `deploy/.env` 指定宿主机密钥文件 `MOJIE_PROVIDER_KEY_FILE`，重新运行启动脚本，再到「设置 → 模型供应商」配置模型。[账号创建与模型配置指南](docs/user-guide/accounts-and-providers.md)

用 Ctrl+C 停止 Vite，再停止开发容器。下次启动会复用两个卷。

```bash
docker compose -f deploy/compose.yaml -p deploy stop
```
