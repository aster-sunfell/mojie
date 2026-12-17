# 对话中的 Skill 引用

为何按消息指定并锁定版本，见[渐进加载决策](../../.agents/notes/implemented/feature/2026-10-02-skill-loading.md)。

- 全局设置入口位于作品列表页。Skill、模型供应商和我的账户分别使用 `/settings/skills`、`/settings/providers` 和 `/settings/account`。桌面端从 `/settings` 进入 Skill，手机端先显示分类列表。模型尚未配置时，对话输入区提供供应商配置链接，返回后可继续写作。工作区右侧的作品设定入口可打开人物、世界观和写作约束标签。
- Skill 详情使用 `/settings/skills?skill=<id>`。返回列表时保留筛选、搜索和滚动位置，见[页内导航决策](../../.agents/notes/implemented/feature/2026-12-17-skill-library-navigation.md)。[管理 Skill](../user/skills.md#管理-skill) 后更新助手可引用的目录。
- 输入区 Skill 按钮打开引用列表，或输入 `$` 搜索；选择后插入 `$名称`，含空格/标点的名称使用 `$[名称]`。发送 `skillMentions: [{skillId, name}]`，删除引用同步删除结构化记录。稳定 ID 保留改名前已插入的引用。
- 接收事务验证显式引用并锁定当前版本，始终绑定所有已启用 Skill 的摘要目录。初始请求仅包含摘要与显式引用 ID，不读取指导全文。
- 模型统一调用 `read_skill` 渐进读取。显式引用必须成功读取且正文进入后续模型请求，才能执行其他工具或完成任务；参考文本通过 `read_skill_file` 按需读取，脚本仅供保存、预览和导出。自然语言明确指定同样要求读取；名称歧义由助手澄清。
- 无显式引用时按任务匹配描述；没有合适 Skill 可以直接回答。显式引用不会关闭其他 Skill 的发现能力。旧引用作为历史任务上下文，不成为后续轮次的强制配置。
- 消息保存结构化引用，回复任务保存 Skill 版本记录。重试使用原消息引用与显式版本快照。
- 执行详情仅显示实际加载的 Skill，区分用户指定、助手发现，以及“已加载”和“已供模型使用”。

机制参考：[OpenAI 官方 Skill 文档](https://learn.chatgpt.com/docs/build-skills#how-codex-uses-skills)。

读取与权限规则见[上下文 Skill](context-only-skills.md)，任务执行见[助手上下文](unified-assistant-context.md)。
