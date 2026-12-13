# Agent loop core

Run deterministic tests with JDK 21:

```bash
cd backend
mvn test
```

Run the integration tests with an isolated PostgreSQL 18 database and a dedicated SeaweedFS bucket. Set the four S3 variables for JVM and browser integration tests. The CI workflow starts both services.

```bash
export MOJIE_S3_ENDPOINT=http://127.0.0.1:18333 MOJIE_S3_BUCKET=mojie-ci
export MOJIE_S3_ACCESS_KEY=mojie_ci MOJIE_S3_SECRET_KEY=ci_test_only
MOJIE_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/mojie_ci \
MOJIE_TEST_DB_USER=postgres MOJIE_TEST_DB_PASSWORD=your_test_password mvn verify
```

The integration tests create and drop their own random schemas. They apply the current migration sequence through Flyway and verify chapter view pinning, trace atomicity, terminal success, proposal publication and adoption, idempotent admission, bounded scheduling, cancellation and timeout precedence.

The authenticated HTTP tests in `ContentHttpIT` cover full chapter and setting pagination, newline normalization, Unicode, revision history and repeated saves. `ReplyJobProcessIT` runs the packaged backend in a separate JVM and exercises HTTP cancellation, SSE replay and recovery after a forced restart. Maven Failsafe runs both classes during `mvn verify`. See the [test instructions](../docs/testing.md) for the isolated environment and focused test command.

Reply workers use the `mojie.reply-jobs` settings `lease-duration` (60s), `heartbeat-interval` (15s), `sweep-interval` (2s), `poll-interval` (250ms) and `retry-delay` (2s). The first heartbeat runs after at most one second. The process tests use a five-second lease and wait for it to expire naturally. Provider retry delays, job deadlines and the three-attempt limit still apply.

Both model adapters have opt-in local HTTP tests:

```bash
MOJIE_TEST_LOCAL_HTTP=1 mvn -Dtest=AnthropicModelGatewayIT,ChatCompletionsModelGatewayIT test
```

Both adapters use the signed-in account’s provider. Configure the origin, API path, model ID and API key under Settings → Model providers. Supported API paths are `/v1/messages` and `/v1/chat/completions`. Agent calls stream from the provider, while history compaction uses complete responses without displaying its text. Calls allow up to 180 seconds bounded by the reply job's remaining deadline (300 seconds for conversation turns), with one HTTP attempt. The local tests do not evaluate a real model.

Public text is delivered as durable `model.text.delta` events and a recoverable `output` draft in the reply job detail. The first text is flushed immediately; subsequent text is coalesced at approximately 100 ms, and the existing SSE delivery loop checks for committed events every 500 ms. The draft and its cursor are read in the same database snapshot, so refresh/reconnect can restore a prefix and replay only later events. The frontend appends text locally without fetching details for every delta. Completed tool-call commentary and final answers replace drafts; failed/cancelled prefixes remain visibly unfinished and are never added to successful conversation history. Provider reasoning and tool argument fragments stay internal. Tools execute only after a complete response has been assembled and validated.

`MOJIE_MODEL_FIRST_EVENT_TIMEOUT` defaults to `180s`, and `MOJIE_MODEL_STREAM_IDLE_TIMEOUT` defaults to `60s`; both also bind under `mojie.model.streaming` in YAML. The absolute request and job deadlines still apply while chunks or heartbeats arrive. Cancellation and these deadlines close the upstream stream, including a blocked body read. Chat Completions uses `stream=true` with final usage requested through `stream_options.include_usage`; providers must support this streaming protocol. Anthropic uses the SDK stream accumulator to preserve content-block order, thinking signatures, tool JSON and usage. Missing terminal markers are classified as incomplete responses.

Context windows are resolved from the configured provider's `/v1/models` when it supplies an explicit total-context field, otherwise from the matching provider and exact model ID in [models.dev](https://models.dev/api.json). SiliconFlow China and global endpoints are separate providers; `Pro/` IDs are never treated as aliases. Custom origins require provider metadata or a context window configured on the account provider. API credentials are sent only to the configured model service, never to the public catalog, and redirects are not followed.

`ModelMetadataResolver` persists the window, source and retrieval time in `tb_model_metadata_cache`, keyed by owner, provider, origin and model ID. Refresh defaults to 24 hours with 5-second request timeouts; failed refreshes retain cache entries no older than 7 days. These settings live under `mojie.model.metadata` in YAML and can be overridden through Spring configuration. Without credentials, no metadata request is made. Content editing and health remain available without metadata; new task admission returns HTTP 503 / `MODEL_METADATA_UNAVAILABLE`. Capabilities expose `modelMetadataAvailable`, and the client checks for recovery. Each accepted job snapshots its resolved window, source and retrieval time alongside its API path, so a later refresh does not change an active or historical task. Idempotent retries of an existing reply job remain available when metadata is temporarily missing.

Catalog entries are reference metadata rather than a provider guarantee: the SiliconFlow V3.2 entry currently reports 164000, whereas the historical provider listing used 163840. The optional override can supply an exact provider-specific limit. Before a model call, the loop separately checks the 200,000-code-point application cap and a conservative UTF-8-byte input bound plus output allowance and protocol reserve against the configured token window. This is a preflight bound, not an exact provider tokenizer count; model-side context errors still need classification and real-model validation. Both paths share admission, capabilities, the agent loop and persistence. Chat Completions preserves `reasoning_content` across tool turns as an opaque protocol field, separate from the final analysis (see the [SiliconFlow protocol](https://docs.siliconflow.cn/docs/api/chat-completions-post)). The selected client closes after its model attempt. Local HTTP coverage includes tool/result round trips, malformed responses, finish reasons, refusal, authentication, rate limits, timeout, network failure and interrupted requests.

`AgentLoop` owns model turn progression, whole-batch protocol validation, sequential tool execution, reply pairing, budgets, cancellation and deadline checks. `ContentTools` supplies the seven PRD tools. `ToolContext` is created for each reply attempt. `ModelGateway` makes one provider attempt and must preserve the provider's complete response; it must not execute tools or retry. `ReplyJobTraceService` implements **durable transaction boundaries**, and its message sequence numbers refer to committed messages. `ReplyJobCompletionService` commits a `Completed` outcome and an optional proposal in one conditional transaction; a candidate in `ToolContext` is never a published proposal.

The system prompt tells the model the default request/tool budgets, asks it to reserve a final response after any candidate submission, and allows independent calls with known arguments in one response. Tool execution remains sequential and the runtime enforces the same limits. This addresses the [V3.2 recovery audit](../docs/verification/agent-loop-deepseek-v3.2-recovered-2026-10-01.json), where three of five runs requested more tools on the last allowed model turn; it does not guarantee completion or remove the separate long-output timeout risk.

Each actual tool reply also contains a `budget` snapshot with used/remaining model and tool calls and `finalResponseRequired`. The last reply of a batch has the latest counts; failed tools consume budget too. This metadata is stored with the identical step result and tool message and counts toward the tool-text cap. The model still chooses its tools; requesting more tools on the last allowed response fails the reply job.

Only a committed reply job can be claimed. `ConversationService` commits the user message and job together, then returns a receipt. Each backend instance starts two consumers in `ReplyWorkers`. A free consumer claims a job using PostgreSQL `FOR UPDATE SKIP LOCKED` and creates an attempt in the same transaction. `AgentRunner` executes that attempt. The recovery scan checks expired leases every two seconds. A safe retry keeps the same job ID and creates a new attempt when the backoff expires. [Execution and recovery](../docs/design/runtime.md).

`ProposalService` accepts or rejects a published proposal in a separate transaction, with version conflict and single-history protection. The Messages and Chat Completions gateways map complete provider responses into the same loop protocol. Opaque provider blocks remain in the stored assistant message for accurate continuation, while the local developer trace redacts their contents before returning them over HTTP.


## Backend layers

Each business module has its HTTP controllers in `api`, its business logic in `service`, and its SQL implementations in `repository.jdbc`. Repository contracts return typed records. Provider settings use the tenant-scoped data source and update inside a service transaction. Session lookups run through the maintenance pool so the account filter can establish the user scope before tenant queries. [Account repository](src/main/java/com/mojie/account/repository/jdbc/JdbcAccountRepository.java) · [Provider service](src/main/java/com/mojie/provider/service/ProviderService.java)

For new or revised types, use the business module and the type's caller to choose its name and package.

- Keep a request used by one controller in that controller. Give HTTP-specific types names such as `SaveChapterContentRequest` or `XxxResponse`. Place HTTP types shared by several controllers in the module's `api.dto` package. A service result such as a message `Receipt` can also serve as the response when its fields match the public contract.
- Use business names for rules and results in `model`. Both `ProjectRepository.lockVisible` and `ChapterRepository.lockVisible` return a view of the locked row, named `LockedProject` and `LockedChapter` respectively.
- Name use-case entry points `XxxService` and cross-service coordinators for the operation they coordinate. Pair a repository contract such as `ChapterRepository` with its SQL implementation `JdbcChapterRepository`.
- Use `XxxConfiguration` for Spring bean assembly and `XxxProperties` for configuration binding. Name runtime components for the work they perform.

A conversation message enters as a `SendMessageRequest`. The controller converts it to a `SendMessageCommand` and returns the resulting `Receipt`. Skill package versions and uploads have independent model types. Author-facing replies use `AuthorReplyDetail` and `AuthorReplySummary`. The query service projects stored reply data into those results. [Conversation API](src/main/java/com/mojie/conversation/api/ConversationController.java) · [Reply query](src/main/java/com/mojie/agent/service/ReplyJobQueryService.java)

`ConversationTitleWorker` schedules the next attempt. `TitleJobService` claims the job through `TitleJobRepository`, binds the account, calls the selected model and writes the result in a transaction. The JDBC adapter checks the attempt number and the current title source before applying a generated title. [Worker](src/main/java/com/mojie/infrastructure/runtime/ConversationTitleWorker.java) · [Title job service](src/main/java/com/mojie/conversation/service/TitleJobService.java)

For example, `PUT /api/v1/chapters/{id}/content` binds a `ChapterController.SaveChapterContentRequest`. The controller converts the optional proposal reviews to business commands. `ChapterSaveCoordinator.saveChapter` opens a REQUIRED transaction and locks the project, the proposals in stable ID order, then the chapter. When the text changes, `ChapterService.persist` writes the content through `ChapterRepository.updateContentIfVersionMatches` and records the revision in the same transaction. [Controller](src/main/java/com/mojie/content/api/ChapterController.java) · [Coordinator](src/main/java/com/mojie/proposal/service/ChapterSaveCoordinator.java) · [Chapter service](src/main/java/com/mojie/content/service/ChapterService.java)

`ProposalService` uses the same content writer for adoption and returns a committed conflict result for HTTP 409. `ContentReadService` provides tool reads; `ToolContentService` pins and commits a chapter view before scanning history.

`agent.service.loop` and the tool contracts remain portable Java. Model ports live in `agent.service.port`; protocol implementations and local worker resources live in `infrastructure`. `config` constructs these components, and the Spring-managed SSE adapter lives in `agent.api.sse`.

Run `mvn -Dtest=LayerRulesTest,ModuleRulesTest test` from `backend` to check the architecture. ArchUnit locates HTTP controllers by `@RestController` across the application. The cycle check groups business code by the first package below `com.mojie`, covering account, agent, content, conversation, proposal, provider, skill and system. It includes module-root classes. HTTP entry points may coordinate several modules, so the cycle check covers the code outside their `api` packages. The separate layer checks cover HTTP dependencies and the boundaries of `common`. Spring wiring and infrastructure live outside the business graph. [Layer rules](src/test/java/com/mojie/architecture/LayerRulesTest.java) · [Module rules](src/test/java/com/mojie/architecture/ModuleRulesTest.java)

PostgreSQL tests cover transaction propagation, independent read-only repeatable-read snapshots, multiple-proposal rollback and concurrent saves, as well as all migrated cancellation, timeout, capacity and fault assertions. The [refactoring verification](../docs/verification/backend-three-layer-refactoring-2026-10-02.md) records the historical comparison of two backend JARs.

## HTTP service

From the repository root, run `sh scripts/start-local-services.sh` to start PostgreSQL, SeaweedFS and Nginx. Then run `bash scripts/start-local-backend.sh` with JDK 21 and Maven 3.9. If SDKMAN and `.sdkmanrc` are both present, the launcher loads the project JDK. Run `sdk env install` in the repository root if that version is missing. Otherwise, when SDKMAN or the project file is absent, Maven uses the current Java environment.

The launcher uses Compose to read single-line `MOJIE_*` settings from `deploy/.env` with shell variables taking precedence, then runs `mvn spring-boot:run` on the host. The local launcher fixes the API at `127.0.0.1:8080`, connects to PostgreSQL on loopback port 5432 and SeaweedFS on 8333, and disables Secure cookies for local HTTP. If you run the Java entry point in a debugger, use the same environment variables as the launcher.

Configure `MOJIE_DB_PASSWORD`, `MOJIE_S3_ACCESS_KEY` and `MOJIE_S3_SECRET_KEY` consistently with the storage services. Set `MOJIE_CURSOR_SIGNING_KEY` and a readable absolute path for `MOJIE_PROVIDER_KEY_FILE` in `deploy/.env` as needed. Sign in and configure a default model under Settings → Model providers. The trace endpoint requires `MOJIE_DEV_TRACE=true`, a configured `MOJIE_DEV_TRACE_TOKEN`, and the matching `X-Mojie-Diagnostic-Token` header in a session that can access the job. `MOJIE_DB_CONNECTION_TIMEOUT_MS` defaults to 5000 so database outages return a bounded error. Spring's Flyway auto initialization is disabled because `StartupLifecycle.start()` applies migrations before starting consumers.

`/api/v1` exposes project/chapter/setting CRUD, immutable chapter revisions, conversation message submission, reply job list/detail/cancellation, committed SSE event replay, proposal detail/accept/reject, health and capabilities. The web frontend lives in `../web`. Vite proxies `/api` to port 8080 by default; use `MOJIE_API_URL` to target another local port. Search database statements use a local PostgreSQL timeout bounded by five seconds and the reply job's remaining time.

Project, chapter, setting, revision and reply job lists return `data: {items, nextCursor}`. Pass the opaque `nextCursor` back as `cursor` with the same resource and filters to continue; `null` marks the final page. The default page size is 20 and the maximum is 50. Set a stable, private `MOJIE_CURSOR_SIGNING_KEY` (at least 16 bytes) across server restarts and instances; changing it invalidates outstanding list cursors.
The route inventory is in `../docs/api/openapi.yaml`; event replay details are in `../docs/api/HTTP_SSE_contract_v0.1.md`.

SSE admits at most 20 active subscriptions per backend instance. An additional connection receives HTTP 429 / `STREAM_CAPACITY_EXCEEDED`. Reply job queries remain available. Each connection has at most one in-flight batch, with bounded delivery workers separate from the 500 ms timer and the Agent workers. Terminal completion and detected disconnects release the slot once. The HTTP regression in `web/e2e/agent-loop.spec.js` opens 20 streams, verifies rejection of the 21st, and replays terminal events 25 times to check capacity recovery.

The [2026-09-30 real-model verification](../docs/verification/agent-loop-real-model-2026-09-30.md) covers analysis, searches, and a complete 5,910-code-point proposal. [Browser tests](../docs/verification/browser-agent-loop-2026-09-30.md) cover basic refresh, disconnected SSE recovery, draft protection, adoption, and cancellation through the real Java API. [Database recovery verification](../docs/verification/agent-loop-db-recovery-2026-09-30.md) covers in-process terminal retry after connection loss and atomic rollback during tool and success commits. Remaining release gates include unverified browser timing races, further failure combinations, full PRD acceptance sign-off, and provider-tokenizer validation of the context preflight.

## Repeatable live-model verification

The previous successful live report used DeepSeek V4 Flash. For SiliconFlow V3.2, the exact model ID is `deepseek-ai/DeepSeek-V3.2`, and the historical window of 163840 tokens matched the provider's [model listing](https://siliconflow.cn/models?page=1&q=DeepSeek-V3.2). The optional `Pro/` variant is a different provider ID and must be recorded separately. Configuration validity and a successful single request do not prove that a multi-turn run can finish. The [initial V3.2 audit](../docs/verification/agent-loop-deepseek-v3.2-2026-10-01.json) records the original configuration failure, timeouts and provider rate limits.

After billing recovered, three rounds of the five fixed materials used standard V3.2 only. The [latest review](../docs/verification/agent-loop-deepseek-v3.2-review-2026-10-01.json) records 3/5 technical passes after adding budget feedback: short proposal/adoption, synonymous evidence, and insufficient evidence. The latest readonly run hit the run deadline and the 5,900-code-point case hit a request timeout; neither had a published proposal. Output quality also remains incomplete: one successful analysis exposed an internal budget field and a process preface. Earlier successes, all failures, source inspections and unchanged limits are preserved in the [acceptance audit](../docs/verification/agent-loop-al-ac-audit-2026-09-30.md). This establishes real V3.2 tool-loop capability on short cases, not stable completion or release acceptance.

Start the Java API against a dedicated test database, with a real model configured and `MOJIE_DEV_TRACE=true`. Set the same `MOJIE_DEV_TRACE_TOKEN` for the API and audit process. Do not point the verification at an author's working database. From the repository root:

```bash
python3 scripts/check-agent-loop-live.py \
  --base-url http://127.0.0.1:18082/api/v1 \
  --model deepseek-ai/DeepSeek-V3.2 \
  --output /tmp/mojie-live-new-attempt.json
```

The script uses Python's standard library only as an HTTP test client; the application still runs without Python. It creates separate three-chapter/three-setting projects for the five PRD materials: no change, contradiction with adoption, a 5,900-code-point whole-chapter edit, an empty literal search with synonymous evidence, and insufficient evidence. It checks full target delivery, unchanged official text before adoption, exact whole-chapter preservation, one-time adoption and terminal SSE replay. It exits nonzero on failed technical assertions and records both failed and successful reply jobs. Existing output files are never overwritten; `--cases readonly edit long synonym insufficient` can select a subset for a separately recorded attempt. Before creating any fixtures or tasks, `--model` must match the server's `/system/capabilities` model ID. Each result also checks the persisted model ID and records the allowlisted configuration from the reply job trace. This option never changes server configuration. Inspect the saved final analyses and evidence manually for literary correctness and honest coverage.

## Accounts and model providers

V17 assigns the existing library to a disabled legacy account and enforces per-user ownership on application queries. Provision accounts directly in PostgreSQL. The web client signs in at `/auth/login`, and writes include the `X-Mojie-Request: 1` header. Each new task uses the signed-in user's default provider, including turns in existing conversations. For the live audit, supply the test account's session token in `MOJIE_SESSION_TOKEN`. See the [account, keyring and HTTPS setup](../docs/user-guide/accounts-and-providers.md).

## Historical single-author schema migration

V8 removes `owner_id` from projects and runs without deleting content or history. All previously separated owners' resources become visible to this instance. Task idempotency is now instance-wide via `UNIQUE(client_request_id)`. Migration reports conflicting historical request IDs and rolls back if different owners reused a key; resolve those records explicitly before retrying. Existing upstream V1–V7 migrations remain unchanged. V9 adds the metadata cache. Stop the old backend before deploying the new schema and application together; an older backend cannot use the schema after V8.

The merged migration sequence keeps upstream V6/V7 for conversations and Skills, with single-author conversion in V8 and model metadata in V9. V8 also removes owner columns from conversations, Skills, uploads and artifacts, and aggregates storage quotas into one instance-wide row. Duplicate enabled Skill names stop migration for explicit resolution. Databases initialized from the earlier local branch using V6 `single_author` / V7 `model_metadata_cache` have a different Flyway history; do not run `repair` or rename history entries to bypass validation. Back up that database and migrate it separately before using this merged build.

## Unified conversation history migration

V11 removes `tb_conversation.status` and its check constraint. Active and previously archived conversations appear together, ordered by creation time; IDs, messages, run references, timestamps and original model configurations remain intact. The list endpoint no longer filters by status, and PATCH accepts title, discoveryEnabled and expectedVersion. Conversation responses no longer contain status; message and run statuses are unchanged. Previously issued conversation-list cursors must be discarded and the list reloaded.

Back up the database before release and stop the old backend before applying V11. Deploy the frontend, backend and schema together. An older backend cannot use the schema after V11; rolling back requires the matching pre-migration database backup. V17 uses the current account default for the next turn, and preserves the model selection recorded on historical runs.

## Local context counts

The workspace estimates the next input using eight category totals. The displayed input budget subtracts the configured maximum output and a 4,096-token reserve from the model window. The existing byte and character checks still apply when sending. Provider framing can change actual counts. Unsent drafts and quoted passages are estimated in the browser.

JTokkit ships with the backend. GPT-4o and GPT-4.1 use `o200k_base`, while GPT-4 and GPT-3.5 Turbo use `cl100k_base`. An OpenAI-compatible API alone does not determine a model's vocabulary. Without a default model, the most recent task's model ID can still select a tokenizer for the conversation. The panel omits the budget whenever the current window is unavailable.

To add a local Hugging Face tokenizer, set `MOJIE_TOKENIZER_DIR` to a server directory containing `registry.json` and the corresponding trusted, version-matched tokenizer files. For a container, mount that directory read-only at the configured path. Use the exact model ID from the provider settings as the key.

```json
{
  "Qwen/Qwen3-8B": {
    "type": "huggingface",
    "path": "qwen3-8b/tokenizer.json"
  }
}
```

The backend reads the registry at startup and caches each local tokenizer on first use. Restart after changing files. DJL needs a writable native library cache, which can be set with `DJL_CACHE_DIR`. No model weights or remote token-counting requests are needed. Unknown models and unavailable files fall back to the browser's character estimate of one token per four ASCII characters or one non-ASCII code point.
