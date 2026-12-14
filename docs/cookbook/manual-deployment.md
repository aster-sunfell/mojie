# 首次部署、手动更新与回退

本手册适用于首次部署或尚未接入自动更新的环境。登记到部署程序后，更新与恢复使用 [自动更新操作说明](safe-update-operations.md) 中的指令，避免手动 Compose 操作与管理中的独立环境冲突。

PR 通过[必需检查](../development.md#ci-与发布)并合并到 `main` 后触发镜像发布。服务器独立拉取镜像。首次部署先等待 [Build images](https://github.com/aster-sunfell/mojie/actions/workflows/images.yml) 成功，然后在服务器克隆仓库。

```bash
git clone https://github.com/aster-sunfell/mojie.git
cd mojie
```

## 选择发布版本

首次部署和后续更新均选择成功工作流对应的完整 SHA。确认两个 `linux/amd64` 镜像和统一发布清单都已发布。在 Actions 摘要中核对镜像地址和摘要值，同一提交的重跑可能更新标签指向。以下变量替换为实际值，按同一提交检出部署文件，以免代码、Compose 和镜像版本不一致；操作前确认工作区修改已保留。

```bash
git status --short
MOJIE_RELEASE_SHA=替换为Actions成功的完整提交SHA
git fetch origin main
git checkout --detach "$MOJIE_RELEASE_SHA"
git rev-parse HEAD
```

## 配置生产环境

首次部署复制 `deploy/.env.example` 为 `deploy/.env.prod`，填写生产密钥与镜像标签；已部署服务器保留原文件，只更新镜像配置，不要覆盖已有密钥。按下面的格式填写镜像信息。

```dotenv
MOJIE_IMAGE_PREFIX=ghcr.io/aster-sunfell/mojie
MOJIE_IMAGE_TAG=替换为Actions成功的完整提交SHA
```

生产环境通过 `deploy/.env.prod` 设置对象存储凭据、数据库密码、稳定的 `MOJIE_CURSOR_SIGNING_KEY` 和镜像提交 SHA。模型供应商通过设置页配置。已有 PostgreSQL 卷的密码轮换需要修改数据库用户密码。构建环境和生产密钥独立管理。

GHCR 新包默认可能为私有，即使源码仓库公开也不代表包公开。私有包拉取前在服务器执行 `docker login ghcr.io -u aster-sunfell`，在密码提示中输入具有包读取权限和 `read:packages` scope 的 PAT（classic），不使用 GitHub 登录密码。公开包无需登录；是否公开由用户在包设置中选择。构建推送遇到包权限错误时，检查 Actions 是否允许运行、发布 job 的 `packages: write` 权限，以及已有包是否向本仓库授予 Actions 写权限。

首次启动前[准备主密钥](accounts-and-https.md#准备加密主密钥)，保护好环境文件。生产入口需要 HTTPS，容器内使用 Secure Cookie。

## 版本兼容与更新

正常应用更新不执行 `docker compose down`，并保留 PostgreSQL 数据卷。若本次提交包含数据库迁移，发布前[备份数据库和对象](conversation-skills-operations.md)并确认迁移与当前数据兼容；若更换 PostgreSQL 大版本或镜像配置，单独制定数据库升级步骤。后端重建会造成短暂服务中断。V19 起，新实例可以领取已入队的回复任务。运行中任务等租约过期后按已提交的输出决定是否重试。升级到 V19 时需先排空任务并停止旧后端，旧版本仍依赖已删除的列。

## 启动与验证

在仓库根目录执行以下命令。

```bash
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod config --quiet
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod pull
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod up -d --no-build --wait --wait-timeout 180
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod ps
curl --fail http://127.0.0.1:8088/api/v1/health
```

生产 Compose 没有 `build`，`--no-build` 明确阻止在服务器编译。`--wait` 等待应用及其存储依赖就绪；失败时查看 `docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml -p mojie-prod logs --tail 100`，检查后端配置和数据库连接。如果设置了自定义 HTTP 端口，相应修改 curl 地址。健康接口在 `DEGRADED` 时也返回 HTTP 200，必须确认响应体的 `status` 为 `UP`；还需实际检查前端页面、API 编辑和 SSE。

`main` 是发布分支；如将来改用其他分支，应同步修改工作流和 fetch 命令。`deploy/.env.prod` 保留在服务器，不随 Git 更新；生产 Compose 会把其中的数据库密码传给相应服务，并向后端只读挂载供应商加密主密钥。更新不需要在服务器安装源码构建工具。

首次部署完成后[创建账号并接入 HTTPS](accounts-and-https.md#直接在-postgresql-开户)。登录后验证作品读写和事件流。

## 手动回退

回退应用时选择此前成功的完整 SHA，检出对应部署文件，将 `MOJIE_IMAGE_TAG` 改回该 SHA，再执行同样的拉取、启动和验证命令。应用回退不回滚数据库迁移；先确认旧版本与当前数据库兼容，不兼容时按备份恢复方案处理。正常发布不要删除旧版本 GHCR 镜像，以便回退。

服务器需按 [操作说明](safe-update-operations.md) 一次性安装后才会自动更新。未接入时仍按本节手动部署。管理中的应用服务使用 `restart: "no"` 并由恢复服务启动当前环境；手动 Compose 中的 `restart: always` 只负责重启，不会自动获取新镜像。
