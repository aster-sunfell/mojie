# 墨界 Mojie

墨界是一个 AI 辅助小说写作工作台。作者可以管理章节和作品设定，让助手查阅前文、提出修改，并逐处审阅。

## 本地开发

Linux 开发环境使用 Docker Compose v2.24+。首次运行先复制配置。已有 Skill 包的环境先按[存储切换说明](docs/design/conversation-skills-operations.md)导入文件，再启动后端。

```bash
cp -n deploy/.env.example deploy/.env
sh scripts/start-local-services.sh
```

「启动基础服务」运行 PostgreSQL、SeaweedFS 和 Nginx。OpenIDEA 和 VS Code 中的「启动后端」「启动前端」各自占用一个运行窗口，点停止或按 Ctrl+C 只停止对应服务。命令行可在两个终端分别执行：

```bash
docker compose -f deploy/compose.yaml -p deploy up --no-deps --build backend
docker compose -f deploy/compose.yaml -p deploy up --no-deps --build frontend
```

打开 <http://127.0.0.1:8088>。修改 Java 后重新运行「启动后端」。Vite 容器读取宿主机源码并提供热更新。检查状态用 `bash scripts/check-local-services.sh`，追加 `--image` 可查看镜像。结束开发时，先停应用，然后执行：

```bash
docker compose -f deploy/compose.yaml -p deploy stop nginx postgres seaweedfs
```

PostgreSQL 保存账号、作品、对话及 Skill 文件清单，SeaweedFS 保存文件内容。两者各用独立的 Docker 命名卷。后端通过内部 S3 接口访问文件。使用写作助手时，在 `deploy/.env` 指定宿主机密钥文件 `MOJIE_PROVIDER_KEY_FILE`，重新启动后端，再到「设置 → 模型供应商」配置模型。[账号创建与模型配置](docs/user-guide/accounts-and-providers.md)
