# Skill 对象存储、切换与恢复

开发和生产各有私有的 SeaweedFS 桶。PostgreSQL 使用项目的 `mojie_pgdata` 卷，SeaweedFS 使用 `mojie_objects` 卷，本地后端通过 `http://127.0.0.1:8333` 访问桶，生产后端使用 Compose 内网的 `http://seaweedfs:8333`。开发密钥只用于本地。生产在受保护的 env 文件中设置独立的 `MOJIE_S3_ACCESS_KEY` 和 `MOJIE_S3_SECRET_KEY`，并单独保存供应商密钥文件。

每个 Skill 版本使用不可变对象键 `skills/packages/<版本 UUID>/<文件 SHA-256>`。目录和原文件名由数据库清单保存，同一版本内相同内容只写一份。版本在所有对象写入成功后通过数据库事务发布。恢复时核对大小和哈希；对象服务暂时不可用会中断启动，可以在依赖恢复后重试。

本地导入或备份前先停止本机后端，保持 PostgreSQL 和 SeaweedFS 运行。使用 `deploy/compose.yaml` 时，脚本会在操作期间占用回环端口 8080，端口已被占用则退出。以下命令分别用于本地导入和备份，按需执行。

```sh
python3 scripts/migrate-skill-objects.py --source <旧数据根目录>
python3 scripts/backup-conversation-skills.py --compose-file deploy/compose.yaml \
  --env-file deploy/.env --project deploy --output <新的私有备份目录>
```

## 首次从文件存储切换

新发布契约为 4。全新部署直接使用新版 Compose。有已发布 Skill 的环境先在维护窗口中停止旧后端，使用旧版本工具备份活动数据库和文件，再导入对象。保留原数据库和账号密钥。

1. 在相同 Compose 项目中，用新配置单独启动 `postgres seaweedfs`。已启用自动部署的实例需要先冻结更新并确认活动项目名和活动配置。若新建独立项目，先在空数据库恢复旧 PG dump，包含 `mojie_tenant` 角色的授权需要预先创建该角色。
2. 从旧备份解出含 `skills/packages/` 的目录，或从已停止的旧后端执行 `docker cp <旧后端容器>:/data/. <私有临时目录>`。使用宿主机旧目录的环境直接指定旧目录即可。
3. 在新后端首次启动前运行导入。脚本以目标数据库清单校验源文件，按内容键上传并读回校验，允许重复执行。已确认没有 Skill 版本的空实例可跳过此步。

```sh
python3 scripts/migrate-skill-objects.py --source <旧数据根目录> \
  --compose-file deploy/compose.prod.yaml --env-file deploy/.env.prod --project <目标项目>
```

4. 启动新应用，验证原有账号、作品和 Skill 导出。自动部署的首次跨契约切换须归档原部署状态、保留原环境，并按[登记流程](safe-update-operations.md)登记通过验证的新环境。其后的契约 4 更新使用隔离候选卷自动恢复。

## 备份和恢复

```sh
python3 scripts/backup-conversation-skills.py --compose-file deploy/compose.prod.yaml \
  --env-file deploy/.env.prod --project <活动项目> --output <新的私有备份目录>
python3 scripts/check-skill-restore.py --backup <备份目录> --env-file deploy/.env.prod
```

生产备份会暂停后端写入，记录 `postgres.dump`、桶对象 `objects.zip` 及带大小和 SHA-256 的 `manifest.json`，校验可用 Skill 的所有引用后写入 `complete.json`（版本 3）。恢复演练使用随机项目名和空卷，逐个对象读回校验后清理演练环境。自动更新对候选环境执行相同校验。生产备份应复制到另一台机器，单节点磁盘和本机备份具有同一故障域。
