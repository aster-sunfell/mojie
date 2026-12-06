# 账号、模型供应商与 HTTPS

## 准备加密主密钥

应用使用 PostgreSQL 18。启动后端时 Flyway 自动执行 V17。升级前备份数据库及文件卷。生产 Compose 还需要一个宿主机密钥文件，默认路径为 `/etc/mojie/provider.keys`。以下命令在服务器上**首次**生成文件，已有文件时会停止；容器内 Java 的 UID 为 10001。

```sh
sudo install -d -m 700 /etc/mojie
sudo sh -ec 'set -C; umask 077; key=$(openssl rand -base64 32); printf "1=%s\n" "$key" > /etc/mojie/provider.keys; chown 10001 /etc/mojie/provider.keys'
```

本地 Java 可将同样格式的文件放在自己有权读取的仓库外目录，权限设为 600，在 `deploy/.env` 里指定 `MOJIE_PROVIDER_KEY_FILE` 的绝对路径。未配置主密钥的本地环境仍可登录、编辑作品。让测试或开发用 HTTP 只监听回环地址；本地启动脚本使用开发 Cookie 设置。

## 直接在 PostgreSQL 开户

后端迁移完成后，从交互终端生成 Argon2id 密码哈希。密码输入不会回显。生产容器使用：

```sh
docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml exec backend java -jar /app/app.jar --hash-password
```

本地可执行 `java -jar backend/target/mojie-agent-core-0.1.0-SNAPSHOT-exec.jar --hash-password`。复制生成的哈希，在目标实例的 `psql` 会话中输入：

```sql
\prompt '用户名: ' username
\prompt 'Argon2id 哈希: ' password_hash
INSERT INTO tb_user(username, password_hash) VALUES (:'username', :'password_hash');
```

**领取原有作品**时，将上面的 INSERT 换成以下 UPDATE。V17 在一次事务中把旧数据归到这个固定 UUID，账号初始停用。使用 UPDATE 设置用户名和密码后登录，即可看到原有作品、对话及 Skill。管理员可用下面的一次性迁移命令把旧模型配置归到这个账号。后续直接新建的账号均从空工作台开始。

```sql
UPDATE tb_user SET username=:'username', password_hash=:'password_hash', enabled=true
 WHERE id='00000000-0000-4000-8000-000000000001' AND NOT enabled;
```

生产手动部署可通过 `docker compose --env-file deploy/.env.prod -f deploy/compose.prod.yaml exec postgres psql -U mojie -d mojie` 进入数据库。自动更新部署请针对当前活动 Compose 项目执行。更改密码或禁用账号会撤销该用户的全部登录会话。会话最长七天。网页登录入口不提供注册。

## 登录并配置模型

同一服务的多个设备登录同一账号即可共享配置。在「设置 → 模型供应商」添加名称、协议、服务地址、模型 ID 和 API Key。首条记录自动成为默认项。「测试连接」发送一次小额模型请求。可添加多个供应商，并选择默认项。修改后下一轮对话或新任务立即使用当前选择，已开始的任务保留提交时的版本。

升级旧部署时，把自定义服务地址先加入 `MOJIE_PROVIDER_ALLOWED_ORIGINS`，用逗号分隔完整且可信的 origin。新版后端默认不接收旧模型密钥。在服务器上将原模型配置加载为环境变量，指定当前活动的后端容器，然后运行一次管理命令：

```sh
docker exec -e MOJIE_MODEL_API_PATH -e MOJIE_MODEL_BASE_URL -e MOJIE_MODEL_ID \
  -e MOJIE_MODEL_API_KEY -e MOJIE_MODEL_CONTEXT_TOKENS -e ANTHROPIC_API_KEY \
  -e MOJIE_ANTHROPIC_BASE_URL "$backend_container" java -jar /app/app.jar --import-legacy-provider
```

命令使用容器内数据库配置和加密主密钥，只将旧供应商迁入历史账号。重复运行会跳过，保留已有默认项。通过网页测试连接后，可从当前生产环境文件中移除旧模型变量。历史回退环境和备份须继续按敏感数据保管。自定义模型缺少上下文元数据时可手动填写窗口。线上服务应使用 HTTPS。

供应商 Key 用 AES-256-GCM 加密，每次保存生成随机 96 位 nonce，认证数据包含用户、供应商记录、目标地址和主密钥版本。接口不回显 Key。**数据库备份和主密钥文件需要分开备份**，丢失对应版本的主密钥后需要重新录入供应商 Key。轮换主密钥时，在同一文件追加更高版本（例如 `2=...`），保留旧版本并重启后端。新建或重新保存记录时使用最高版本。旧备份仍依赖相应历史密钥。

## 接入 HTTPS

1. 准备域名，将 A 记录指向服务器。设置了 AAAA 记录时也要确保 IPv6 可达。允许公网访问 TCP 80、443。
2. 已有 Nginx 或面板的服务器，给该域名配置有效证书、HTTP 到 HTTPS 跳转及反向代理。代理到 **127.0.0.1:8088**，覆盖客户端提供的 `X-Forwarded-Proto`，禁止公网访问 `/__mojie_deploy_probe`，为事件流关闭代理缓冲。内部数据库与应用端口保留在私网或回环地址。
3. 使用宿主机 Caddy 时，将仓库的 [Caddyfile 示例](../../deploy/Caddyfile.example) 合并到 Caddy 配置，替换为自己的域名。执行 `sudo caddy validate --config /etc/caddy/Caddyfile` 和 `sudo systemctl reload caddy`。证书由 Caddy 自动申请和续期。
4. 用 HTTPS 访问站点，检查匿名访问 `/api/v1/projects` 返回 401，登录后 Cookie 有 Secure、HttpOnly、SameSite=Lax。检查两台设备登录、流式输出及维护页。启用安全更新功能的服务器还需同步宿主机部署脚本、Compose 及网关模板并重建稳定入口，宿主机配置不会随镜像自动更新。

迁移或恢复时，数据库管理账号需要创建或使用普通 NOLOGIN、NOBYPASSRLS 角色 `mojie_tenant` 的权限。墨界用独立的租户连接池以该角色执行用户查询。手工向新 PostgreSQL 集群恢复备份时，先创建同名角色以恢复 ACL，恢复后确认应用数据库账号能 SET ROLE。自动更新脚本会准备该角色。
