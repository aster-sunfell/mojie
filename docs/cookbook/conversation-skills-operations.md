# Skill 对象存储、备份与恢复

开发和生产各有私有的 SeaweedFS 桶。PostgreSQL 使用项目的 `mojie_pgdata` 卷，SeaweedFS 使用 `mojie_objects` 卷，本地后端通过 `http://127.0.0.1:8333` 访问桶，生产后端使用 Compose 内网的 `http://seaweedfs:8333`。开发密钥只用于本地。生产在受保护的 env 文件中设置独立的 `MOJIE_S3_ACCESS_KEY` 和 `MOJIE_S3_SECRET_KEY`，并单独保存供应商密钥文件。

每个 Skill 版本使用不可变对象键 `skills/packages/<版本 UUID>/<文件 SHA-256>`。目录和原文件名由数据库清单保存，同一版本内相同内容只写一份。版本在所有对象写入成功后通过数据库事务发布。恢复时核对大小和哈希；对象服务暂时不可用会中断启动，可以在依赖恢复后重试。

## 本地备份

备份前先停止本机后端，保持 PostgreSQL 和 SeaweedFS 运行。使用 `deploy/compose.yaml` 时，脚本会在操作期间占用回环端口 8080，端口已被占用则退出。

```sh
cd ops
python3 -m mojie_ops backup --compose-file ../deploy/compose.yaml \
  --env-file ../deploy/.env --project deploy --output "$HOME/mojie-backup-$(date +%Y%m%d-%H%M%S)"
```

## 生产备份与恢复演练

手动备份前确认自动更新没有运行，操作期间暂停定时更新。先核对活动项目名和生产环境文件。下例在宿主机的受信任目录执行，将 `PROJECT` 设为当前 Compose 项目名。已登记环境的项目名见 `/var/lib/mojie-deploy/state.json` 中的 `current.project`。

```sh
cd /opt/mojie/ops
BACKUP="/var/backups/mojie/$(date +%Y%m%d-%H%M%S)"
sudo python3 -m mojie_ops backup --env-file /etc/mojie/production.env \
  --project "${PROJECT:?请先设置活动项目名}" --output "$BACKUP"
sudo python3 -m mojie_ops verify-restore --backup "$BACKUP" --env-file /etc/mojie/production.env
```

生产备份会暂停后端写入，记录 `postgres.dump`、桶对象 `objects.zip` 及带大小和 SHA-256 的 `manifest.json`，校验可用 Skill 的所有引用后写入 `complete.json`（版本 3）。恢复演练使用随机项目名和空卷，逐个对象读回校验后清理演练环境。自动更新对候选环境执行相同校验。生产备份应复制到另一台机器，单节点磁盘和本机备份具有同一故障域。
