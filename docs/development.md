# 开发与持续集成

## 本地环境

按[项目 README](../README.md#本地开发)准备工具并启动服务。首次使用先[开户](cookbook/accounts-and-https.md#直接在-postgresql-开户)。需要调用模型时再[准备本地密钥](cookbook/accounts-and-https.md#准备加密主密钥)并[配置供应商](user/accounts-and-providers.md)。

本地以 Compose 运行 PostgreSQL、SeaweedFS 和 Nginx 三个基础服务。Spring Boot 和 Vite 在同一 Linux 或 WSL 环境中各自前台运行，可分别停止。后端从本机回环地址连接 PostgreSQL（5432）和 SeaweedFS（8333）。Nginx 通过回环端口 8080 和 5173 转发 API 与前端请求；浏览器入口为 `http://127.0.0.1:8088`，支持 HMR 和 SSE。运行方式的取舍见[开发环境决策](../.agents/notes/implemented/process/2026-12-13-local-development.md)。

## 日常修改

1. 从[系统架构](architecture.md)定位[子系统](subsystems/README.md)，核对相关决策。前后端运行细节见[后端](../backend/README.md)和[前端](../web/README.md)。
2. 按[设计规则](core-guidelines/README.md)修改，按[审查规则](defensive-patterns/README.md)核查受影响的边界。同步更新行为说明和必要的[决策笔记](../.agents/notes/README.md)。
3. 在仓库根目录运行 `node scripts/verify-notes.mjs` 和[相关测试](testing.md)。集成测试使用独立数据库和桶，浏览器回归另行执行。

## CI 与发布

| 触发方式 | [CI](../.github/workflows/ci.yml) | [Build images](../.github/workflows/images.yml) |
| --- | --- | --- |
| 面向 `main` 的 PR | 运行五项检查 | 不发布 |
| 合并到 `main` | 不重复运行 | 直接构建并发布 |
| 在 `main` 手动运行 Build images | 重新运行五项检查 | 全部通过后构建并发布 |
| 在其他分支或标签手动运行 Build images | 运行五项检查 | 不发布 |

**合并前先启用主分支保护。** 发布工作流会响应任何对 `main` 的推送。GitHub 负责在合并前强制执行检查，发布工作流不会查询此前的 PR 记录。见[检查与发布的分工](../.agents/notes/implemented/process/2026-12-14-pr-checks.md)。

在仓库的 **Settings → Rules → Rulesets** 创建分支规则集，目标为 `main`，状态为 **Active**，绕过列表留空。

1. 开启 **Require a pull request before merging**。个人维护时可将必需批准数设为 0。
2. 开启 **Require status checks to pass**。添加来自 GitHub Actions 的 `doc-sync`、`backend-test`、`web-test`、`ops-test`、`evals-test`，并勾选 **Require branches to be up to date before merging**。检查名称变更时同步更新规则。
3. 开启 **Block force pushes** 和 **Restrict deletions**。在 PR 页面确认五项检查都标为必需。镜像构建和发布只在合并后或手动运行时执行，不列入 PR 必需检查。

构建任务使用现有 Dockerfile 并行发布 `backend` 和 `web`，平台为 `linux/amd64`，使用 GitHub Actions 缓存。ARM 服务器需先调整构建平台。镜像发布使用 `GITHUB_TOKEN` 的 `packages: write` 权限，清单证明任务使用 `id-token: write` 和 `attestations: write`，无需服务器 SSH 密钥。

发布成功后，按[手动部署](cookbook/manual-deployment.md)或[自动更新](cookbook/safe-update-operations.md)操作。服务器按所选方式获取发布版本。
