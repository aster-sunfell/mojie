# 开发与部署环境方案

**状态：远程部署改为 CI 构建并发布 GHCR 镜像，服务器只拉取运行。** 本文说明当前的本地与远程配置及操作方式。快速启动方式见 [项目 README](../../README.md)。历史本地容器验证记录保留在下文，不能代替新 CI 链路与实际服务器验证。

自动更新、隔离迁移与失败回退的设计见 [安全自动更新与失败回退方案](safe-update-and-rollback.md)，首版代码的安装与维护界面说明见 [操作说明](safe-update-operations.md)。生产服务器尚未接入或验证，未安装更新服务时仍按本文的手动流程操作。

## 本地与生产

本地以 Compose 运行 PostgreSQL、SeaweedFS 和 Nginx 三个基础服务。Spring Boot 和 Vite 在同一 Linux 或 WSL 环境中各自前台运行，可分别停止。后端从本机回环地址连接 PostgreSQL（5432）和 SeaweedFS（8333）。Nginx 通过回环端口 8080 和 5173 转发 API 与前端请求；浏览器入口为 `http://127.0.0.1:8088`，支持 HMR 和 SSE。启停命令见[项目 README](../../README.md)。

开发和生产各有数据库卷和 SeaweedFS 数据卷。后端通过 S3 API 写入私有桶，备份和恢复见[存储运维说明](conversation-skills-operations.md)。

生产拉取 CI 发布的 backend/web 镜像，通过 Compose 内部网络连接 `postgres:5432` 和 `backend:8080`。生产 Nginx 提供静态页面，SSE 路由关闭代理缓冲。对外使用 HTTPS 入口及 Secure Cookie，数据库和后端仅在容器网络开放。开发和生产各自提供供应商主密钥。本地 Java 进程直接读取密钥文件，生产容器通过只读挂载读取。

生产环境通过 `deploy/.env.prod` 设置对象存储凭据、数据库密码、稳定的 `MOJIE_CURSOR_SIGNING_KEY` 和镜像提交 SHA。模型供应商通过设置页配置。已有 PostgreSQL 卷的密码轮换需要修改数据库用户密码。构建环境和生产密钥独立管理。

模型配置由账号在「设置 → 模型供应商」中保存。上下文窗口优先读取供应商元数据，缺少该字段时查询 models.dev 中与供应商和完整模型 ID 对应的条目；结果存入 PostgreSQL 缓存，默认每 24 小时刷新，获取失败时可继续使用 7 天内的缓存。无可用元数据时仍提供内容编辑和健康检查，暂停受理新的模型任务。自定义服务可在供应商设置中填写上下文窗口，目录请求不携带模型密钥。

V8 数据库迁移移除作者身份，保留历史内容并改为实例范围的任务幂等约束；历史请求键冲突时迁移回滚。升级时先停止旧后端，再启动新版本执行迁移。V9 新增模型元数据缓存。

生产配置在 PostgreSQL 健康后启动后端，后端健康后再开放 Nginx。后端启动时由 `StartupLifecycle.start()` 执行 Flyway 迁移并启动回复工作线程，按租约过期时间处理被中断的任务。[健康接口](../../backend/src/main/java/com/mojie/system/api/SystemController.java) 在调度器为 `DEGRADED` 时仍返回 HTTP 200，因此容器健康检查解析响应体，只接受 `UP`。Compose 的 `depends_on` 处理初次启动顺序，不能代替运行期健康监控；`restart: always` 只会重启已退出的容器。

## CI 构建与 GHCR 发布

[工作流](../../.github/workflows/images.yml) 在 `main` 的 push、面向 `main` 的 PR 和手动触发时运行。后端测试 job 启动独立 PostgreSQL 18 和 SeaweedFS，执行 `mvn verify`，覆盖单元测试、数据库集成、本地模拟模型 HTTP 测试、任务取消和进程重启恢复，全程使用模拟模型。前端 job 执行 `npm ci`、`npm test` 和 `npm run build`。浏览器端到端测试按[测试说明](../testing.md)单独运行。

评测 job 在独立的 uv 环境检查样本、版本变更和评测程序，离线运行，不调用模型。

运维 job 在独立的 PostgreSQL 18 容器中验证数据迁移，并在 Python 3.12 和 3.9 上运行运维测试。详见[运维模块](../../ops/README.md#开发与测试)。

四个测试 job 全部通过后，只对 `main` 发布镜像。构建 job 使用现有 Dockerfile 并行发布 `backend` 和 `web`，平台为 `linux/amd64`，使用 GitHub Actions 缓存。ARM 服务器需先调整构建平台。CI 使用自带的 `GITHUB_TOKEN`；镜像发布增加 `packages: write`，清单证明 job 使用 `id-token: write` 和 `attestations: write`，无需服务器 SSH 密钥。

| 镜像 | 内容 |
| --- | --- |
| `ghcr.io/aster-sunfell/mojie-backend:<完整提交SHA>` | Java 21 JRE 与可执行 JAR |
| `ghcr.io/aster-sunfell/mojie-web:<完整提交SHA>` | Nginx、静态页面与 API / SSE 代理配置 |

每个发布 job 的 Summary 显示镜像地址、digest 和可复制的镜像环境变量。必须等待整个工作流成功，确认两个镜像及统一发布清单都完成；部分成功或被取消的工作流不能作为发布依据。自动部署使用已证明来源的 digest；手动重跑同一提交可能重新构建 SHA 标签，审计时结合 digest 确认实际镜像。

GHCR 新包默认可能为私有，即使源码仓库公开也不代表包公开。私有包拉取前在服务器执行 `docker login ghcr.io -u aster-sunfell`，在密码提示中输入具有包读取权限和 `read:packages` scope 的 PAT（classic），不使用 GitHub 登录密码。公开包无需登录；是否公开由用户在包设置中选择。构建推送遇到包权限错误时，检查 Actions 是否允许运行、发布 job 的 `packages: write` 权限，以及已有包是否向本仓库授予 Actions 写权限。

## 服务器首次部署与更新

本节适用于首次部署或尚未接入自动更新的环境。登记到部署程序后，更新与恢复使用 [自动更新操作说明](safe-update-operations.md) 中的指令，避免手动 Compose 操作与管理中的独立环境冲突。

`git push origin main` 自动测试并发布镜像，不会自动登录或更新服务器。首次部署先等待 [Actions](https://github.com/aster-sunfell/mojie/actions/workflows/images.yml) 全部成功，然后在服务器克隆仓库：

```bash
git clone https://github.com/aster-sunfell/mojie.git
cd mojie
```

首次部署和后续更新均选择成功工作流对应的完整 SHA。以下变量替换为实际值，按同一提交检出部署文件，以免代码、Compose 和镜像版本不一致；操作前确认工作区修改已保留：

```bash
git status --short
MOJIE_RELEASE_SHA=替换为Actions成功的完整提交SHA
git fetch origin main
git checkout --detach "$MOJIE_RELEASE_SHA"
git rev-parse HEAD
```

首次部署复制 `deploy/.env.example` 为 `deploy/.env.prod`，填写生产密钥与镜像标签；已部署服务器保留原文件，只更新镜像配置，不要覆盖已有密钥。配置示例：

```dotenv
MOJIE_IMAGE_PREFIX=ghcr.io/aster-sunfell/mojie
MOJIE_IMAGE_TAG=替换为Actions成功的完整提交SHA
```

私有包先登录 GHCR，然后从仓库根目录执行：

```bash
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod config --quiet
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod pull
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod up -d --no-build --wait --wait-timeout 180
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod ps
curl --fail http://127.0.0.1:8088/api/v1/health
```

生产 Compose 没有 `build`，`--no-build` 明确阻止在服务器编译。`--wait` 等待应用及其存储依赖就绪；失败时查看 `docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod logs --tail 100`，检查后端配置和数据库连接。如果设置了自定义 HTTP 端口，相应修改 curl 地址。健康接口在 `DEGRADED` 时也返回 HTTP 200，必须确认响应体的 `status` 为 `UP`；还需实际检查前端页面、API 编辑和 SSE。

`main` 是发布分支；如将来改用其他分支，应同步修改工作流和 fetch 命令。`deploy/.env.prod` 保留在服务器，不随 Git 更新；生产 Compose 会把其中的数据库密码传给相应服务，并向后端只读挂载供应商加密主密钥。更新不需要在服务器安装源码构建工具。

正常应用更新不执行 `docker compose down`，并保留 PostgreSQL 数据卷。若本次提交包含数据库迁移，发布前备份数据库并确认迁移与当前数据兼容；若更换 PostgreSQL 大版本或镜像配置，单独制定数据库升级步骤。后端重建会造成短暂服务中断。V19 起，新实例可以领取已入队的回复任务。运行中任务等租约过期后按已提交的输出决定是否重试。升级到 V19 时需先排空任务并停止旧后端，旧版本仍依赖已删除的列。

回退应用时选择此前成功的完整 SHA，检出对应部署文件，将 `MOJIE_IMAGE_TAG` 改回该 SHA，再执行同样的 pull / up / 检查命令。应用回退不回滚数据库迁移；先确认旧版本与当前数据库兼容，不兼容时按备份恢复方案处理。正常发布不要删除旧版本 GHCR 镜像，以便回退。

首版已提供签名发布清单、服务器主动轮询、维护模式及隔离迁移失败回退；服务器需按 [操作说明](safe-update-operations.md) 一次性安装后才会自动更新。未接入时仍按本节手动部署。管理中的应用服务使用 `restart: "no"` 并由恢复服务启动当前环境；手动 Compose 中的 `restart: always` 只负责重启，不会自动获取新镜像。

## CI 配置本地验证（2026-10-01）

- `actionlint 1.7.12` 检查工作流通过。
- 前端 `npm test` 的 39 个测试和 `npm run build` 通过。
- 后端按 CI 环境连接独立临时 PostgreSQL 18，并启用本地模拟 HTTP：`mvn verify` 的 38 个单元测试、37 个集成测试全部通过，无跳过；未使用生产数据库或真实模型。
- 本地与生产 Compose 配置检查通过；生产配置确认没有 `build`、前后端镜像标签一致、数据库和后端未发布主机端口、数据库卷名称保留。
- GitHub 端构建与发布以对应提交的 Actions 结果为准；实际服务器拉取、启动与浏览器验收需要服务器环境后另行验证。

## 配置验证记录（2026-09-29）

- 本地与生产 Compose 均通过 `docker compose config --quiet`；两份 Nginx 配置均通过目标 Nginx 镜像的 `nginx -t`。
- 本地 Nginx 容器经 `127.0.0.1:8088` 返回 Vite 页面和 `/@vite/client`，Vite 热更新 WebSocket 握手成功；测试后已停止该容器和 Vite。
- 后端与前端生产镜像均构建成功。独立的临时生产 Compose 项目中，PostgreSQL、后端、Nginx 均为 healthy；页面、`/api/v1/health` 与 `/api/v1/system/capabilities` 经 Nginx 返回成功。临时项目及其专用数据库卷已清理，原有本地 PostgreSQL 未改动。
- 前端 `npm run build` 与 `npm test -- --run` 通过，合计 16 个测试。

## 验收与边界

1. 本地 PostgreSQL、SeaweedFS 与 Nginx 均可单独按需启动、停止；手动停止后，重启 Docker 或宿主机不会自动启动它们，数据库卷仍在。后端和 Vite 可在宿主机独立启停，检查本地服务时同时显示容器状态和应用 HTTP 探测结果。
2. 本地浏览器通过 `127.0.0.1:8088` 访问工作台；普通 API、SSE 与 Vite 热更新都经过容器中的 Nginx。
3. Actions 全部成功后发布同一完整 SHA 的前后端镜像；远程主机仅用 Docker / Compose 拉取并启动服务，无需 Maven、Java 或 Node；浏览器同源访问前端、普通 API 和 SSE。
4. 单个生产容器意外退出及宿主机重启后，三个常驻服务恢复；数据库未向主机发布端口。验证服务健康状态，而不只验证容器进程存在。
5. 部署更新与重启后，数据库内容及 `MOJIE_CURSOR_SIGNING_KEY` 保持稳定；备份可恢复。

当前调度器按单后端实例设计，旧进程的任务在租约过期后按恢复规则处理；远程部署保持一个后端副本，不采用多副本滚动更新。当前 API 没有完整鉴权，若入口可从公网访问，须先增加受保护的访问入口，不能直接公开现有写接口。
