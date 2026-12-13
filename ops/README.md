# 墨界运维工具

在 Linux 宿主机上运行，支持 Python 3.9 及以上版本。生产入口只使用 Python 标准库。部署、备份和演练使用 Docker Engine 与 Compose v2，拉取和验签发布清单还需要 GitHub CLI。应用镜像中不包含此模块。

从仓库根目录进入 `ops/`。下文命令均在该目录执行。

```bash
cd ops
python3 -m mojie_ops --help
python3 -m mojie_ops backup --help
```

## 常用操作

| 命令 | 作用 |
| --- | --- |
| `register` | 首次登记已运行的生产环境，检查镜像摘要、数据卷和维护目录 |
| `status` | 查看部署阶段、版本序号和失败记录 |
| `poll` | 恢复中断的更新，查找符合条件的新版本并执行部署 |
| `deploy --run-id ID` | 验签并部署指定的 Actions 运行，重试失败版本时追加 `--retry` |
| `recover` | 根据持久化阶段恢复环境。提交前回退到原环境，提交后保留新写入 |
| `backup --output PATH` | 暂停写入，备份数据库和整个对象桶，校验 Skill 引用 |
| `verify-restore --backup PATH` | 在隔离项目中恢复备份并逐个校验对象 |
| `verify-deployment` | 使用本地镜像演练部署、故障回退与重启恢复 |
| `create-release --parts DIR --output FILE` | 在 CI 中合并 backend 和 web 的不可变镜像引用 |

前五个命令读取 [主机配置](../deploy/deploy-config.example.json)。全局参数 `--config` 放在子命令前，默认读取 `/etc/mojie/deploy.json`。例如在已登记的宿主机上查看状态。

```bash
sudo /usr/bin/python3 -m mojie_ops --config /etc/mojie/deploy.json status
```

已有服务器请按[迁移说明](../docs/design/safe-update-operations.md#已登记环境迁移到-ops)同步宿主机模块和 systemd 服务。保留现有 `state.json`、版本 3 的备份和发布契约 4。自动发布应用镜像不会安装这些文件。

## 备份与恢复

手动备份及恢复演练单独读取 `--compose-file` 和 `--env-file`，默认使用仓库的 `deploy/compose.prod.yaml` 和 `deploy/.env.prod`。手动备份默认项目名为 `mojie-prod`，已自动更新过的服务器需要传入当前活动项目名。操作前确认没有并行部署。

- 本地开发时先停止 Java 后端并保持 PostgreSQL、SeaweedFS 运行。示例见[本地备份](../docs/design/conversation-skills-operations.md#本地备份)。
- [生产备份与恢复演练](../docs/design/conversation-skills-operations.md#生产备份与恢复演练)使用新建的私有目录。独立备份结束后会尝试重新启动原先运行的后端。`--keep-stopped` 将恢复服务的责任交给调用方，失败时也会保持停止。
- 备份包含业务数据和对象文件。仅在 `complete.json` 写入并通过校验后用于恢复。另行保管供应商加密密钥和生产配置。

## 隔离演练

准备本地后端镜像、生产版 Web 镜像、生产 Compose 指定的 PostgreSQL 和 SeaweedFS 镜像，以及 `nginx:1.28-alpine`。以下应用镜像名称为示例。

```bash
python3 -m mojie_ops verify-deployment \
  --backend mojie-backend:local --web mojie-web:local \
  --output /tmp/mojie-deployment-report.json
```

演练使用随机端口、临时项目和独立数据卷，验证候选启动失败、切换后失败、成功发布、Skill 文件恢复以及重启后保留新写入。程序注入两处故障，不访问 GitHub。结束后清理演练容器和数据卷。报告中的 `root` 指向保留的临时目录，含测试凭据、备份及故障日志，请在排查完成后清理。

## 开发与测试

开发环境由 uv 独立管理，使用 Python 3.12 和本目录的 `uv.lock`。

```bash
uv sync --locked
uv run --locked pytest
uv run --locked ruff check .
uv run --locked ruff format --check .
uv run --locked mypy
uv run --no-project --python 3.9 python -S -m unittest discover -s tests -t .
```

[旧版迁移测试](tests/test_upgrade.py)需要设置 `MOJIE_TEST_POSTGRES_CONTAINER`，值为可丢弃的 PostgreSQL 18 容器 ID，容器内的 `mojie` 用户需能创建数据库和角色。测试会创建两个随机数据库，测试后删除。未设置时会跳过该项。CI 的 `ops-test` 独立提供数据库并与应用测试并行。

## 代码入口

- [cli.py](mojie_ops/cli.py) 负责参数解析和命令分发。[deployment.py](mojie_ops/deployment.py) 管理部署锁、状态转换和恢复。
- [docker.py](mojie_ops/docker.py) 管理 Compose 项目、网关和健康检查。[database.py](mojie_ops/database.py) 负责 PostgreSQL 查询和迁移前后的内容核对。
- [backup.py](mojie_ops/backup.py) 协调数据库与对象存储的备份和恢复。[storage.py](mojie_ops/storage.py) 读写私有桶并校验文件。
- [release.py](mojie_ops/release.py) 管理发布清单和验签。[verification.py](mojie_ops/verification.py) 执行隔离演练。
