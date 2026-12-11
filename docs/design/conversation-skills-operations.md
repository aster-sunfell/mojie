# Skill 文件卷、升级与恢复

本地和生产均将 PostgreSQL 挂到 `mojie_pgdata`，将 `mojie_files` 挂到后端的 `/data`。每个 Compose 项目拥有独立的卷。PG 保存账号、作品、对话、版本清单、引用及请求快照。文件卷的 `skills/packages/<版本 ID>/` 保存完整不可变包，`skills/staging/` 暂存上传。发布在同一卷内原子移动目录。后端启动时检查 READY 包，缺失或损坏的版本会被标记为 UNAVAILABLE。失败上传和孤立目录由定时维护清理。

## 从宿主机 Java 切换开发环境

停止原 Java 后端，沿用 Compose 项目名 `deploy`。检查原 `MOJIE_DATA_DIR`；如果 `skills/packages/` 中有内容，在新后端首次启动前执行以下命令。将 `old_data` 设置为实际旧路径。只复制版本包，复制后设置所有者为 UID 10001。

```sh
old_data="$PWD/.mojie-data"
docker compose -f deploy/compose.yaml -p deploy run --rm --no-deps files-init
docker compose -f deploy/compose.yaml -p deploy run --rm --no-deps \
  -v "$old_data/skills/packages:/old-packages:ro" files-init \
  sh -ec 'mkdir -p /data/skills/packages && cp -R /old-packages/. /data/skills/packages/ && chown -R 10001:10001 /data/skills/packages'
```

旧目录中的自存文件和凭据由其持有人单独管理。若原包目录为空，可直接运行开发启动脚本。

## 生产首次切换到 V22

1. 使用**升级前**的备份脚本对当前活动项目做完整备份，保留原数据库、文件卷归档及对应版本的软件。对已由自动更新管理的实例，使用活动记录中的 Compose 文件、项目名和实际生产 env 文件。
2. 更新宿主机的 `scripts/` 和 `deploy/compose.prod.yaml`，再部署新镜像。当前发布合同为 `deploymentContract: 3`，支持从已有的双镜像部署切换。完成进行中的旧部署事务后再更换宿主机程序。
3. 更新程序冻结写入，在独立的候选数据库卷和文件卷恢复数据库与 Skill 包。候选后端启动时执行 Flyway V22，删除旧 Skill 执行记录、附件和对应事件，按作者的版本包大小重算已用配额。账号、作品、对话、上传的版本包和引用继续保留。
4. 确认候选数据、包清单及入口健康后切换流量。提交前失败可恢复原环境。首次切换的旧备份和原卷保留在原处，旧附件不会进入候选文件卷。

## 日常备份与恢复

运行 `python3 scripts/backup-conversation-skills.py --compose-file <活动配置> --env-file <环境文件> --project <活动项目名> --output <新的备份目录>`。脚本停止正在运行的后端，生成 PG custom dump、版本清单、仅含 `skills/packages/` 的文件归档和带 SHA-256 的 `complete.json`（schemaVersion 2），随后恢复后端。密钥另行备份。

恢复使用独立 Compose 项目与空数据卷。更新程序先核对归档摘要，再恢复 PG（含租户角色和 ACL）与文件卷，在启动前后分别校验 READY 包的文件大小和哈希。人工验收可读取原作品、打开已有对话、按指定版本读参考文件并导出整包。已发布的历史版本继续占用配额；逻辑删除和停用保留历史引用。
