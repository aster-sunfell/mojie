# 墨界工作台

[本地启动](../README.md#本地开发)使用 Node.js 22 和 Vite。日常通过 Nginx 入口访问工作台。单独调试 Vite 时，[代理配置](vite.config.js)用 `MOJIE_API_URL` 指定后端，默认连接 `http://127.0.0.1:8080`。浏览器只使用作者会话，供应商密钥由后端管理。

## 修改入口

- [应用入口](src/app/App.jsx)按路径加载[工作台](src/features/workspace/Workspace.jsx)和[应用设置](src/features/preferences/AppPreferences.jsx)。[作品设定](src/features/settings/ProjectSettings.jsx)属于工作台。命名见[术语表](../docs/glossary.md)。跨功能请求使用[共享客户端](src/shared/api/client.js)。
- [回复订阅](src/features/agent/useReplyJob.js)管理任务快照、流式更新和断线恢复。公开事件见[接口契约](../docs/subsystems/http-sse.md#任务事件)。
- [建议审阅](src/features/proposals/)和[编辑器](src/features/editor/)共享作者正在修改的正文。改动保存流程时检查[审阅回归](src/features/proposals/ProposalPersistence.test.jsx)。
- [Skill 库](src/features/skills/SkillLibrary.jsx)在设置页内切换列表和详情。[用户指南](../docs/user/skills.md)保留创建示例，供[对话回归](e2e/conversation.spec.js)验证导入。

## 验证

在仓库根目录运行 `npm --prefix web test` 和 `npm --prefix web run build`。涉及按需加载时按[前端设计规则](../docs/core-guidelines/frontend.md)核对生产构建的请求和草稿保留。跨前后端流程按[浏览器回归说明](../docs/testing.md#浏览器回归)使用可丢弃数据库和测试桶。
