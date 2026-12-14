# HTTP 与 SSE 契约

所有路径以 `/api/v1` 为前缀。成功 JSON 使用 `{ "data": ... }`。删除成功返回 204，响应正文为空。业务错误包含 `code`、`message`、`requestId` 和 `details`。账户过滤器拒绝请求时返回 `code` 和 `message`。客户端按 HTTP 状态和 `code` 处理错误。

`POST /auth/login` 成功后设置 `mojie_session` Cookie。包括登录在内的写请求都需带上 `X-Mojie-Request: 1`。登录后的会话用于访问 `/providers` 等账户资源。[账户入口](../../backend/src/main/java/com/mojie/account/api/AccountController.java) · [供应商入口](../../backend/src/main/java/com/mojie/provider/api/ProviderController.java)

## 作者可见的回复

`GET /conversation-reply-jobs/{id}` 在同一数据库快照中读取状态、回复草稿、正式回答、按时间排序的活动和游标。字段含义见[术语表](../glossary.md#草稿与保存)。

| 字段 | 读取规则 |
| --- | --- |
| `replyDraft` | 有可展示的回复草稿时返回 `{ id, text }`，否则为 `null`。失败或停止后可保留未完成的文字，成功后为 `null`。 |
| `answer` | 成功后返回与助手展示消息一致的正式回答，其他状态为 `null`。不包含模型的内部推理。 |

任务详情始终包含这两个字段。收到成功快照后，客户端清除回复草稿并展示正式回答。见[回复字段决策](../../.agents/notes/implemented/architecture/2026-12-14-reply-fields.md)。

成功后过程默认收起。`processDurationMs` 从开始执行计到生成正式回答的模型调用开始，单位为毫秒。无过程或缺少计时依据时为 `null`。失败原因使用面向作者的中文文案。

每项活动使用稳定的公开 `id`、`kind` 和 `text`。工具活动另有 `status`，有补充说明时才附 `details` 字符串列表。阅读单章展示标题，读取多条设定可展开名称，搜索数量取当前批次实际返回的条目数。已载入 Skill 的后续成功文件读取合并展示。未知工具仅显示通用动作。对话消息和任务列表也使用作者字段。完整的工具参数、协议消息、版本、预算、执行标识、异常详情与来源记录保存在服务端。

`proposals` 在建议正式发布后提供目标、审阅状态和适用时的剩余修改数。打开审阅时通过 `/edit-proposals/{id}` 获取建议全文。任务资源接口返回实际载入的 Skill 名称和作者可下载的附件摘要，单附件元数据与列表使用相同字段。章节、设定和 Skill 管理接口继续按各自的业务权限读取内容。

开发诊断接口 `GET /conversation-reply-jobs/{id}/trace` 同时要求启用 `MOJIE_DEV_TRACE=true`、配置 `MOJIE_DEV_TRACE_TOKEN`、请求头 `X-Mojie-Diagnostic-Token` 匹配且登录账户可访问该任务。未授权返回 404。浏览器作者界面不配置诊断凭据。

## 列表分页

`GET /projects`、`GET /projects/{id}/chapters`、`GET /projects/{id}/settings`、`GET /chapters/{id}/revisions` 和 `GET /conversation-reply-jobs` 的 `data` 为 `{ "items": [...], "nextCursor": string | null }`。`limit` 默认 20、最大 50。传回 `nextCursor` 作为下一次请求的 `cursor`，末页为 `null`；游标绑定当前作者、资源及筛选条件，改条件后从第一页重新请求。无效或篡改游标返回 400 `VALIDATION_ERROR`。游标是已读位置，不是整个列表的时间点快照；翻页期间新增或更改内容可能改变列表。

## 任务事件

`GET /conversation-reply-jobs/{id}/events?afterSeq=N` 返回 `text/event-stream`。请求头 `Last-Event-ID` 存在时优先于 `afterSeq`。两者均表示已处理的最后序号；服务端只发送当前任务中 `seq > N` 的已提交事件，按序递增。事件可以重放，客户端用 `replyJobId` 和 `seq` 去重。约每 15 秒发送 SSE 注释心跳；终态事件发出后连接结束。

每个后端实例最多 20 条活动订阅，超额请求在打开事件流前返回 HTTP 429、`STREAM_CAPACITY_EXCEEDED` JSON 错误；客户端可继续查询任务快照。每条订阅每 500 毫秒检查一次，每批最多 100 条事件。定时调度与查询/发送使用不同的受限执行器，同一连接最多有一个执行中的批次。终态、检测到断线或发送失败时释放订阅名额，重复关闭不重复释放。空闲连接的断线可能直到下一次事件或 15 秒心跳发送时才被检测到。

SSE 的 `id` 使用十进制 `seq`，`event` 与信封中的 `type` 一致。公开正文增量示例如下。

```json
{
  "schemaVersion": 3,
  "replyJobId": "reply job UUID",
  "seq": 7,
  "type": "text.delta",
  "payload": { "id": "public text block ID", "text": "我先核对前文。" }
}
```

`text.delta` 只追加到相同公开 ID 的回复草稿块。`reply.updated`、`activity.updated`、`reply.finished` 使用空对象作为 payload，提示客户端刷新作者快照。实时推送与重放使用相同的允许列表，内部事件可以造成序号间隔。订阅从快照的 `lastEventSeq` 开始，已处理的序号、过期快照和重复片段应丢弃。断线时查询详情即可恢复。排队、自动重试、取消以及失败均可沿用原任务游标。

## 模型可用性

[供应商运行时](../../backend/src/main/java/com/mojie/infrastructure/model/ProviderRuntime.java)优先使用用户填写的上下文窗口。未填写时读取供应商元数据，缺少该字段时查询 models.dev 中与供应商和完整模型 ID 对应的条目；结果存入 PostgreSQL 缓存，默认每 24 小时刷新，获取失败时可继续使用 7 天内的缓存。

`GET /system/capabilities` 返回 `modelMetadataAvailable`，表示是否具备可用于新任务的窗口信息；`agentConfigured` 表示模型凭据已配置且执行器健康。无可用元数据时，新任务受理返回 HTTP 503 / `MODEL_METADATA_UNAVAILABLE`，不创建任务；已有任务的幂等重试仍返回原受理结果，内容编辑和查询继续可用。每次任务固定使用受理时的窗口快照。

## 回复任务与资源

账户由登录会话确定。`clientRequestId` 在当前账户范围内唯一。

回复任务最多使用 16 次模型/32 次工具、120000 新增工具码点和 300 秒运行预算，存入配置快照；请求保存历史来源 ID 与完整逻辑输入。终态展示消息和对话活动槽在数据库事务内收尾。

Skill 目录固定在回复任务上，版本文件保存在 SeaweedFS 私有桶，PG 保存状态及引用；Skill 指导不授予权限。`context.compacted`、`skill.loaded` 事件持久化后，按公开事件映射向作者更新状态。文件下载 attachment/nosniff。对象存储及协调备份见 [运维说明](../cookbook/conversation-skills-operations.md)。

## 对话与设定

发送消息返回 HTTP 202 和 `{ messageId, conversationSeq, replyJobId, status }`。助手按需查找作品资料，修改目标由各份建议记录。创建对话时登记独立的命名任务，状态为 `WAITING_FOR_MESSAGE`。首条消息提交后任务入队，由后台生成标题。手工重命名优先于自动标题。

设定具有版本和修订历史，建议通过 targetType 区分 CHAPTER/SETTING。read_settings 返回 version，propose_setting_edit 必须使用本轮已读取并供模型查阅的版本。手动 PATCH /settings/{id} 必须传 expectedVersion；审阅草稿通过 PUT /edit-proposals/{id}/setting 保存，冲突返回 409 且不写入正式设定。建议记录提供 targetSettingId 和 targetTitle。作者通过自然语言表达只分析或生成修改建议的意图。见 [设定建议设计](setting-edit-proposals.md)。

## Skill 消息引用

输入区从 `GET /skills/references` 获取可引用的 Skill ID、名称和用途。消息请求使用可选 `skillMentions: [{skillId, name}]`，客户端不选版本；服务端还解析 `$名称` / `$[名称]`，校验 Skill 可用性并在回复任务中锁定版本。展示消息返回已解析的 `skillMentions`；重试保留原引用及其版本。

`PATCH /conversations/{id}` 只用于重命名，发现范围由账号下的启用状态决定。所有已启用 Skill 始终可发现，完整正文经 `read_skill` 按需进入模型请求。用户显式指定却未完成指导读取时，任务以 `SKILL_GUIDANCE_REQUIRED` 失败；不能静默忽略后发布回答或建议。

## 建议发布

章节和设定 edit 工具支持 CREATE/UPDATE，统一轮次最多 8 份建议。收到终态事件后，客户端重新读取详情中的 `proposals`。CREATE 生成时无正式目标，保存后返回 targetChapterId/targetSettingId 并写入完整 v1；UPDATE 保留读取及版本检查。详见 [建议设计](setting-edit-proposals.md)。
