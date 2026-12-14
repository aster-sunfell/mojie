# 墨界 Mojie

墨界是一个 AI 辅助小说写作工作台。作者可以管理章节和作品设定，让助手查阅前文、提出修改，并逐处审阅。

## 许可

墨界的原创软件采用 [PolyForm Noncommercial License 1.0.0](LICENSE)（`PolyForm-Noncommercial-1.0.0`）。允许按许可条款进行非商业使用、修改和再分发。超出许可范围的商业用途需另行获得授权。

再分发时请随附许可全文或[官方链接](https://polyformproject.org/licenses/noncommercial/1.0.0)，并保留适用的声明。第三方代码适用各自的许可，详见[第三方声明](THIRD_PARTY_NOTICES.md)。

## 本地开发

在同一个 Linux 或 WSL 环境中准备 Docker Compose v2.24+、Bash、JDK 21、Maven 3.9、Node.js 22、npm 和 curl。Compose 运行 PostgreSQL、SeaweedFS 和 Nginx，Spring Boot 和 Vite 直接在本机运行。

SDKMAN 可选。安装了 SDKMAN 且仓库根目录存在 [`.sdkmanrc`](.sdkmanrc) 时，后端启动脚本会加载项目指定的 JDK。缺少该版本时，在仓库根目录运行 `sdk env install`。未安装 SDKMAN 或没有 `.sdkmanrc` 时，Maven 沿用当前 Java 环境。

从旧版全容器开发环境切换时，先停止并移除旧的应用容器，释放 8080 和 5173 端口。仅在这些容器仍存在时执行 `docker stop deploy-backend-1 deploy-frontend-1` 和 `docker rm deploy-backend-1 deploy-frontend-1`。保留项目名 `deploy` 和原有数据卷，切勿执行 `down -v`。

在仓库根目录执行以下命令。已有的 `deploy/.env` 会保留。

```bash
cp -n deploy/.env.example deploy/.env
sh scripts/start-local-services.sh
```

基础服务就绪后，在两个终端分别启动后端和前端。OpenIDEA 和 VS Code 的「启动基础服务」「启动后端」「启动前端」执行相同的脚本。

```bash
bash scripts/start-local-backend.sh
sh scripts/start-local-frontend.sh
```

打开 <http://127.0.0.1:8088>。修改 Java 后重新启动后端，前端支持 Vite 热更新。首次启动前端或依赖清单比本地安装记录更新时，脚本会执行 `npm ci`，优先使用本地缓存。用 `bash scripts/check-local-services.sh` 检查容器和两个本地服务，追加 `--image` 可查看镜像。

PostgreSQL 保存账号、作品、对话和 Skill 文件清单，SeaweedFS 保存文件内容。两者各用独立的 Docker 命名卷。后端通过回环地址访问数据库和 S3。使用写作助手时，在 `deploy/.env` 设置当前用户可读的 `MOJIE_PROVIDER_KEY_FILE` 绝对路径，重新启动后端，再到「设置 → 模型供应商」配置模型。详见[密钥与账号创建](docs/cookbook/accounts-and-https.md)和[模型配置](docs/user/accounts-and-providers.md)。

点停止或按 Ctrl+C 可单独停止对应应用。结束开发时，先停应用，再执行「停止基础服务」或以下命令。

```bash
docker compose -f deploy/compose.yaml -p deploy stop nginx postgres seaweedfs
```

## 工程文档

- [系统架构](docs/architecture.md)从一次消息发送跟踪到建议保存，列出各阶段的状态和数据边界。
- [开发与持续集成](docs/development.md)说明开发流程和镜像发布。部署步骤见[首次部署与手动更新](docs/cookbook/manual-deployment.md)。
- [术语表](docs/glossary.md)和[子系统索引](docs/subsystems/README.md)提供概念和接口查询入口。
- [设计规则](docs/core-guidelines/README.md)、[审查规则](docs/defensive-patterns/README.md)和[故障复盘](docs/postmortem/README.md)说明如何预防已知缺陷。
- [决策笔记](.agents/notes/README.md)记录选择、备选方案及代价。维护规则见 [AGENTS.md](AGENTS.md)。

## 测试与运维

- [测试说明](docs/testing.md)介绍后端集成测试、浏览器回归、任务取消和进程重启测试。
- [模型评测](evals/README.md)介绍独立的 uv 工程、分功能样本、Bad Cases 和版本比较。
- [运维工具](ops/README.md)提供部署、恢复、备份和隔离演练命令，生产环境直接使用系统 Python。
- [存储备份与恢复](docs/cookbook/conversation-skills-operations.md)说明如何备份 PostgreSQL 和 SeaweedFS 并演练恢复。
- [自动更新与回退](docs/cookbook/safe-update-operations.md)说明生产部署和故障演练流程。
