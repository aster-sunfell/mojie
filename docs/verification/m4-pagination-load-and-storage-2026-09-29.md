# M4 分页、负载与存储恢复回归（2026-09-29）

> 下文是 M4 的历史测量记录。演示数据和计时脚本已移除，分页、文本往返和重复保存由 [ContentHttpIT](../../backend/src/test/java/com/mojie/content/ContentHttpIT.java) 覆盖。

环境：Java 21、Node 20+、PostgreSQL 18.6（固定镜像 digest `sha256:5a5a84b19854a9ffaa54082c166ff4ec27473a361e496e5ea167f298f2da9722`），本机回环 HTTP。未配置真实模型密钥。

- 内容与任务列表采用绑定作者、资源和筛选条件的签名游标；PostgreSQL 集成测试验证作品、章节、设定、历史与任务翻页、末页、筛选绑定和篡改拒绝。前端测试验证加载更多章节、设定搜索可查到首批加载之外的数据，以及 SSE 断线后轮询取得终态。`mvn verify -q`、`npm test`（11 个前端用例）和 `npm run build` 通过。
- 对第 51 章进行选择和保存后，侧栏保留已加载页并更新该章版本；前端回归测试覆盖这一交互。
- `node scripts/seed-demo.mjs` 经实际 HTTP 创建固定的三章、三条设定；`--scale` 创建 100 章、200 条设定。`check-m4-load.mjs` 逐页读取 100/200 条，未发现重复。连续 20 次非模型接口请求（章节列表、设定列表、章节详情、相同正文保存各 5 次）全部不超过 1 秒：首次运行 2–8 ms，Java 进程重启后 3–31 ms。数值仅代表这台本机的回环环境，不含模型生成。
- Java 进程重启后，原 100/200 数据仍可分页访问。另用带持久测试卷的 PostgreSQL 容器验证存储故障：停库后作品详情返回脱敏 `INTERNAL_ERROR`、HTTP 500，约 5.0 秒；恢复数据库后，同一 Java 进程可在约 7 ms 读取原作品。连接等待上限由 `MOJIE_DB_CONNECTION_TIMEOUT_MS` 配置，默认 5000 ms。运行中的模型任务在存储故障下的完整恢复仍以事务注入测试覆盖，未在这次手动容器测试中执行。
- 提供 `deploy/nginx.conf.example` 作为同源部署与 SSE 关闭代理缓冲的配置示例。当前环境没有 Nginx，尚未做 `nginx -t` 或浏览器经代理的实测。
- `docs/api/openapi.yaml` 列出 19 条路径、28 个操作；YAML 解析及本地 `$ref` 检查通过。`docs/api/HTTP_SSE_contract_v0.1.md` 记录事件序号、重连和错误/分页结构；`m4-ac-matrix-2026-09-29.md` 逐项标记 AC-01–41 的证据与缺口。
- `RunSchedulerIT.fullConsistencyReviewPagesEvidenceAndPublishesOnlyAProposal` 在 PostgreSQL 18.6 上用模拟模型走完七工具：列章节、读取目标章、按类型列设定并翻页、搜索设定并翻页、批读设定、搜索前文并翻页、读取前文、提出候选稿。任务以 5 次模型调用、11 次工具调用成功；11 条步骤顺序正确，来源均确认进入模型输入，建议为 PENDING，正式正文保持版本 2。这覆盖确定性的 AC-04、AC-40 路径；真实模型质量仍待人工核查。
- `check-text-roundtrip.mjs` 通过实际 HTTP 保存首尾空行、连续空行、CRLF/CR、中文与表情。当前正文和历史版本逐字等于归一化预期；重复保存保持版本 2、历史 2 条。前端切章三种选择及保存冲突有 jsdom 回归；采纳成功后若正文或建议详情刷新失败，已确认的 APPLIED 状态保留，页面只提供读取重试，不再次发起采纳。
- 章节搜索改为只按归一化后的 LF 分行；U+2028 等未归一化字符仍属于原行。`AgentLoopTest.chapterSearchKeepsNonLfCharactersAndReplaysLiteralPages` 验证表情后的码点位置、重复词非重叠命中、特殊符号字面匹配、合法游标重放与改词拒绝。Java 全套 `mvn verify -q` 在 PostgreSQL 18.6 上通过。
- 搜索扫描现在读取 run 的取消信号，在逐章、逐行及密集命中循环中检查。`AgentLoopTest.cancellationDuringChapterScanStopsWithoutReturningPartialEvidence` 在历史正文读取时触发取消，验证任务停止、没有部分工具结果/来源回填、没有下一轮模型请求；Java 21 的完整 `mvn -o verify -q` 再次通过。实际 PostgreSQL 大规模扫描的取消延迟仍待量测。
- `RunSchedulerIT.oversizedChapterScopeFailsWithoutPartialSearchAndCanFallBackToRead` 在 PostgreSQL 18.6 中建立 1001 章：Agent 搜索得到 `SEARCH_SCOPE_TOO_LARGE`，未生成搜索视图或片段来源；后续读取目标章可完成带覆盖不足说明的分析。7 个 Scheduler 集成用例通过。
- `AgentLoopTest.longLineSnippetKeepsOriginalCodePointPositionAndFullRead` 验证 6000 码点单行（开头包含表情）尾部命中：原行 `matchStart=5998`、`matchEnd=6000`，320 码点摘录从 `snippetStart=5680` 开始，标记已截取；随后 `read_chapter` 返回完整 6000 码点正文。Java 单测通过。实际数据库扫描超时延迟仍待测。

尚未满足发布门槛：真实模型固定五输入、接近 6000 码点建议稿和上下文边界评估；真实浏览器断线/重连验收；M0 上游 Agent 读取/编辑/取消/刷新实测（固定源码、普通搜索与缺模型边界已另行记录）；AC-01–41 的逐项签收。因此本记录不是 MVP 发布通过声明。
