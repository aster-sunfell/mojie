# HTTP 与 SSE 契约 v0.1

所有路径以 `/api/v1` 为前缀。成功 JSON 使用 `{ "data": ... }`；删除成功返回 204、无正文。失败 JSON 使用 `{ "code": "...", "message": "...", "requestId": "...", "details": {} }`。客户端应按 HTTP 状态和 `code` 处理错误，不解析服务端堆栈。

任务内模型调用的 HTTP 402 记录为 `FAILED / MODEL_PAYMENT_REQUIRED`，提示检查模型账户余额或付费权限。消息采用后端固定文案，不展示提供方原始响应；不自动重试，也不发布候选稿。任务详情查询本身仍正常返回 HTTP 200。

`GET /system/capabilities` 的 `modelId` 表示服务端当前选用的模型；实测客户端应在提交前核对它。受控的 `GET /conversation-reply-jobs/{id}/trace` 另返回该任务持久化的 `modelId` 和 `modelConfig`，后者仅包含 `apiPath`、`maxOutputTokens`、`contextWindowTokens`，以及新任务的 `contextWindowSource`、`contextWindowFetchedAt`，不会把其他配置字段或密钥带出。当前服务配置和历史任务配置可能不同，以任务快照核对该次实测。

## 列表分页

`GET /projects`、`GET /projects/{id}/chapters`、`GET /projects/{id}/settings`、`GET /chapters/{id}/revisions` 和 `GET /conversation-reply-jobs` 的 `data` 为 `{ "items": [...], "nextCursor": string | null }`。`limit` 默认 20、最大 50。传回 `nextCursor` 作为下一次请求的 `cursor`，末页为 `null`；游标绑定当前作者、资源及筛选条件，改条件后从第一页重新请求。无效或篡改游标返回 400 `VALIDATION_ERROR`。游标是已读位置，不是整个列表的时间点快照；翻页期间新增或更改内容可能改变列表。

## 任务事件

`GET /conversation-reply-jobs/{id}/events?afterSeq=N` 返回 `text/event-stream`。请求头 `Last-Event-ID` 存在时优先于 `afterSeq`。两者均表示已处理的最后序号；服务端只发送当前任务中 `seq > N` 的已提交事件，按序递增。事件可以重放，客户端用 `replyJobId` 和 `seq` 去重。约每 15 秒发送 SSE 注释心跳；终态事件发出后连接结束。

每个后端实例最多 20 条活动订阅，超额请求在打开事件流前返回 HTTP 429、`STREAM_CAPACITY_EXCEEDED` JSON 错误；客户端可继续查询任务快照。每条订阅每 500 毫秒检查一次，每批最多 100 条事件。定时调度与查询/发送使用不同的受限执行器，同一连接最多有一个执行中的批次。终态、检测到断线或发送失败时释放订阅名额，重复关闭不重复释放。空闲连接的断线可能直到下一次事件或 15 秒心跳发送时才被检测到。

每条事件的 SSE `id` 是十进制 `seq`，`event` 是类型，`data` 是如下 JSON：

```json
{
  "schemaVersion": 2,
  "replyJobId": "reply job UUID",
  "seq": 3,
  "type": "model.started",
  "occurredAt": "2026-09-28T18:00:00Z",
  "payload": { "callIndex": 1 }
}
```

类型为 `reply_job.queued`、`reply_attempt.started`、`reply_job.retry_wait`、`model.started`、`model.finished`、`model.text.delta`、`tool.started`、`tool.finished`、`reply_job.succeeded`、`reply_job.failed`、`reply_job.cancelled`。模型事件包含 `callIndex`；工具事件包含 `toolExecutionId`、`toolName`，完成时包含 `status` 和 `returnedToModel`；终态事件包含 `status`，失败时可含 `errorCode`，成功发布建议时可含 `proposalId`。客户端按 `model.text.delta` 追加公开草稿，其他事件触发刷新 `GET /conversation-reply-jobs/{id}`。任务详情提供与游标一致的草稿、步骤和来源。断线后可用最后处理的序号重连，同时定期查询任务详情作为降级路径；旧快照不得回退已显示的序号和终态。

同一回复任务的每次领取会产生一个带 `attemptId` 的 `reply_attempt.started`。自动重试等待期间详情状态为 `RETRY_WAIT`，可以停止任务，SSE 可继续使用原游标。事件中的 `callIndex` 跨尝试递增。300 秒整轮期限从入队起计算，含退避时间。超时、限流、上游服务故障和租约过期可以触发重试；已有公开正文或工具活动时，保留记录并结束任务。消息列表中的用户消息包含关联任务的 `clientRequestId`，可用于提交回执丢失后的核对。

模型上下文窗口在后台联网解析并持久化缓存。`GET /system/capabilities` 新增 `modelMetadataAvailable`，表示是否具备可用于新任务的窗口信息；`agentConfigured` 继续表示模型凭据已配置且执行器健康。无可用元数据时，新任务受理返回 HTTP 503 / `MODEL_METADATA_UNAVAILABLE`，不创建任务；已有任务的幂等重试仍返回原受理结果，内容编辑和查询继续可用。每次任务固定使用受理时的窗口快照。

账户由登录会话确定。`clientRequestId` 在当前账户范围内唯一。

## 连续对话与 Skill 扩展（2026-10-02）

回复任务最多使用 16 次模型/32 次工具、120000 新增工具码点和 300 秒运行预算，存入配置快照；请求保存历史来源 ID 与完整逻辑输入。终态展示消息和对话活动槽在数据库事务内收尾。

Skill 目录固定在回复任务上，版本包在文件卷不可变保存，PG 保存状态及引用；Skill 指导不授予权限。新增 context.compacted、skill.loaded、script.started、script.finished、artifact.created 持久化事件，继续使用按回复任务序号恢复的 SSE。文件下载 attachment/nosniff。独立脚本沙箱及协调备份见 [运维说明](../design/conversation-skills-operations.md)。

## 统一助手上下文（2026-10-12）

发送消息返回 HTTP 202 和 `{ messageId, conversationSeq, replyJobId, status }`。助手按需查找作品资料，修改目标由各份提案记录。创建对话时登记独立的命名任务，状态为 `WAITING_FOR_MESSAGE`。首条消息提交后任务入队，由后台生成标题。手工重命名优先于自动标题。

V12 增加设定 version/修订历史，建议通过 targetType 区分 CHAPTER/SETTING。read_settings 返回 version，propose_setting_edit 必须使用本轮已读取并供模型查阅的版本。手动 PATCH /settings/{id} 必须传 expectedVersion；审阅草稿通过 PUT /edit-proposals/{id}/setting 保存，冲突返回 409 且不写入正式设定。提案记录提供 targetSettingId 和 targetTitle。输入区不提供分析模式，发送请求及运行详情不再包含 analysisOnly；作者通过自然语言表达只分析或生成修改建议的意图。见 [设定建议设计](../design/setting-edit-proposals.md)。

## Skill 消息引用（2026-10-12）

消息请求使用可选 `skillMentions: [{skillId, name}]`，客户端不选版本；服务端还解析 `$名称` / `$[名称]`，校验技能可用性并在回复任务中锁定版本。展示消息返回已解析的 `skillMentions`；重试保留原引用及其版本。

`PATCH /conversations/{id}` 只用于重命名，不再配置自动发现；移除 `GET/PUT /conversations/{id}/skills` 固定接口。所有已启用 Skill 始终可发现，完整正文经 `read_skill` 按需进入模型请求。用户显式指定却未完成指导读取时，任务以 `SKILL_GUIDANCE_REQUIRED` 失败；不能静默忽略后发布回答或建议。

V15：章节和设定 edit 工具支持 CREATE/UPDATE，统一轮次最多 8 份建议。运行详情新增 proposals，终态事件新增 proposalIds，保留第一份 proposalId 兼容字段。CREATE 生成时无正式目标，保存后返回 targetChapterId/targetSettingId 并写入完整 v1；UPDATE 保留读取及版本检查。详见 [建议设计](../design/setting-edit-proposals.md)。
