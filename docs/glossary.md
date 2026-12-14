# 墨界术语表

界面和中文文档使用第一列，Java、HTTP、前端和评测使用对应的英文名称。表中的代码标识按现有接口拼写。

## 写作与设置

| 中文名称 | 英文名称 | 含义与边界 |
| --- | --- | --- |
| 作品 | Project | 章节、作品设定和对话所属的写作范围。 |
| 章节 | Chapter | 作品中有顺序的正文单元。 |
| 作品设定 | Setting | 人物、世界观或写作约束。可简称「设定」，由作品管理。 |
| 应用设置 | App Settings | 账户、模型供应商和 Skill 的管理入口。导航可简称「设置」，页面路径沿用 `/settings`。 |
| 模型供应商 | Provider | 提供模型服务的一方。账户可配置连接信息和默认模型。 |
| Skill | Skill | 助手按需读取的写作指导及参考文件。 |
| Skill 版本 | Skill Version | 一次发布的包内容，回复任务固定使用受理时的版本。 |
| Skill 引用 | Skill Mention | 作者在一条消息中点名的 Skill，见 `skillMentions`。后续消息不会自动继承引用要求。 |

见[账户和供应商](user/accounts-and-providers.md)与[引用规则](subsystems/conversation-skills.md)。

## 对话与任务

| 中文名称 | 英文名称 | 含义与边界 |
| --- | --- | --- |
| 对话 | Conversation | 一部作品内按序组织的消息历史。 |
| 对话轮次 | Conversation Turn | 一条作者消息及其对应的回复过程和结果。一轮可以调用模型多次。 |
| 展示消息 | Display Message | 作者输入或成功发布的助手回答，在对话中按 `seq` 排序。 |
| 协议消息 | Protocol Message | 模型交互所需的消息，如工具调用和结果。完整协议仅保存在服务端。 |
| 回复任务 | Reply Job | 为一条作者消息生成回复，使用 `replyJobId` 查询。手动重试沿用消息并创建新任务。 |
| 命名任务 | Title Job | 根据首条消息生成对话标题，独立于回复任务。手动标题优先。 |
| 执行尝试 | Attempt | 工作线程领取任务后的一次执行。自动重试在同一任务下新建尝试。 |
| 租约 | Lease | 当前尝试可继续写入的限时凭据，由工作线程续约。 |
| 活动槽 | Active Slot | 作品或对话当前占用的回复任务名额。等待自动重试时仍占用。 |
| 调用预算 | Budget | 对模型请求、工具调用、工具文本和运行时间分别设置的额度。 |

见[消息与取材](subsystems/unified-assistant-context.md)和[执行与恢复](subsystems/runtime.md)。

## 草稿与保存

| 中文名称 | 英文名称 | 含义与边界 |
| --- | --- | --- |
| 回复草稿 | Reply Draft | 作者可见的流式文字，任务详情字段为 `replyDraft`。失败或停止后仍可展示。 |
| 正式回答 | Answer | 回复任务成功后发布的文字，任务详情字段为 `answer`，同时写入助手展示消息。 |
| 编辑草稿 | Editor Draft | 作者正在编辑的章节或设定。未保存的修改不会作为作品资料送给模型。 |
| 候选稿 | Candidate | 工具在执行过程中生成的内部修改内容。任务失败或取消时不发布。 |
| 建议 | Proposal | 回复成功后供作者审阅的新建或修改请求。一轮可发布多份建议。 |
| 审阅 | Review | 作者核对建议、调整内容并决定如何处理的过程。 |
| 处理决定 | Proposal Decision | 对单处章节修改的选择。`APPLIED` 表示应用，`IGNORED` 表示忽略。 |
| 已应用 | Applied | 已将选中的修改纳入草稿。章节行内审阅会立即请求保存，设定仍需手动保存。 |
| 已保存 | Saved | 服务端已确认提交的内容或处理决定。只描述该次提交，建议状态中没有 `SAVED`。 |
| 版本 | Version | 正式内容的版本号。写入时用 `expectedVersion` 检查并发修改。 |
| 基准版本 | Base Version | 建议生成时依据的版本，记录在 `baseVersion`。 |
| 修订 | Revision | 某个版本的正式内容记录。仅查看建议或保存未改变正文的章节处理决定不会新增修订。 |

整份建议的状态与单处决定分开。章节仍有待处理项时，已有应用项记为 `PARTIALLY_APPLIED`，否则为 `PENDING`。处理完毕后，至少应用一项记为 `APPLIED`，全部忽略记为 `REJECTED`。版本冲突的建议标为 `CONFLICTED`。见[建议与审阅](subsystems/setting-edit-proposals.md)。

## 读取与重放

| 中文名称 | 英文名称 | 含义与边界 |
| --- | --- | --- |
| 快照 | Snapshot | 固定某一时刻的状态。任务详情快照用于界面恢复，受理时的配置快照用于执行。 |
| 事件 | Event | 已提交的任务变化。同一任务内按 `seq` 排序，公开序号可以有间隔。 |
| 游标 | Cursor | 列表用 `nextCursor` 继续分页，事件流用任务内的序号继续重放。两者不能混用。 |

见[HTTP 与 SSE 契约](subsystems/http-sse.md)。
