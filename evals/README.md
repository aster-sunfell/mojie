# 墨界模型评测

这个工程通过墨界 HTTP API 运行写作任务，核对任务行为和建议，并保存可供人工复核的材料。应用开发、部署和[工程测试](../docs/testing.md)可独立运行。

## 离线校验

需要 [uv](https://docs.astral.sh/uv/getting-started/installation/)。从仓库根目录进入本目录，uv 会使用 Python 3.12 和本地 `.venv`。

```bash
cd evals
uv sync --locked
uv run mojie-evals validate
uv run mojie-evals validate --base HEAD
uv run pytest
```

`validate` 列出样本和 Bad Cases，检查格式、重复 ID、素材引用、替换片段、历史证据和替代关系。`--base HEAD` 额外检查工作区相对当前提交的变更。CI 对照检出提交的第一父提交校验并执行工具测试，两步都不需要模型、数据库或会话令牌。

## 样本索引

每项能力的 `cases/` 存放可执行样本，`rubric.md` 定义人工评判标准。发现真实问题时，在对应能力下的 `bad-cases/` 增加记录。

| 能力 | 样本 | 已收录的历史问题 |
| --- | --- | --- |
| [一致性判断](datasets/consistency/rubric.md) | [无需修改](datasets/consistency/cases/consistency-001.yaml)、[证据不足](datasets/consistency/cases/consistency-002.yaml) | [只读超时、内部字段外露](datasets/consistency/bad-cases/) |
| [章节修改](datasets/chapter-edit/rubric.md) | [指定句替换](datasets/chapter-edit/cases/chapter-edit-001.yaml)、[5900 码点整章保留](datasets/chapter-edit/cases/chapter-edit-002.yaml) | [长文超时、采纳状态表述](datasets/chapter-edit/bad-cases/) |
| [证据检索](datasets/retrieval/rubric.md) | [同义证据](datasets/retrieval/cases/retrieval-001.yaml) | [错误描述查阅限制](datasets/retrieval/bad-cases/BC-007.yaml) |
| [多建议生成](datasets/content-creation/rubric.md) | [空作品三份设定](datasets/content-creation/cases/content-creation-001.yaml) | [多生成、少生成](datasets/content-creation/bad-cases/) |
| [设定修改](datasets/setting-edit/rubric.md) | [精确更新人物设定](datasets/setting-edit/cases/setting-edit-001.yaml) | — |
| [多轮对话](datasets/conversation/rubric.md) | [跨轮指代](datasets/conversation/cases/conversation-001.yaml) | — |
| [上下文](datasets/context/rubric.md) | [记住更正后的口令](datasets/context/cases/context-001.yaml) | — |
| [Skill](datasets/skills/rubric.md) | [显式引用并遵循指导](datasets/skills/cases/skills-001.yaml) | — |

前三组保留原来的五条 Agent Loop 指令与目标正文。多建议样本根据[历史记录](evidence/create-multiple-proposals-2026-10-12.md)重建了故事构思。历史问题初始标记为 `investigating`，当前版本能否复现仍需实测。上下文样本覆盖历史信息更正，尚未覆盖触发压缩后的长对话。

## 运行评测

**运行会创建测试数据并可能产生费用。** 请使用独立的后端实例、空测试库、测试桶和专用测试账号。每次尝试都会新建作品与会话，保留建议草稿和失败任务供排查。评测程序不会采纳建议。Skill 场景会临时导入、启用一个随机命名的 Skill，结束时删除该项。测试账号原有的已启用 Skill 会影响模型输入，建议从空账号开始。

1. 在隔离后端启用 `MOJIE_DEV_TRACE=true`，设置 `MOJIE_DEV_TRACE_TOKEN`。诊断接口仅供受控环境使用。
2. 用[测试账号](../docs/cookbook/accounts-and-https.md#直接在-postgresql-开户)登录并[配置默认供应商](../docs/user/accounts-and-providers.md)。模型密钥由后端管理。
3. 在评测终端通过环境变量提供 `MOJIE_SESSION_TOKEN`（仅 `mojie_session` 的值）和同一个 `MOJIE_DEV_TRACE_TOKEN`。不要提交令牌。

在 `evals/` 下按需选择一条运行命令。以下地址和模型是示例。也可通过 `--base-url` 和 `--model` 指定。

```bash
export MOJIE_EVAL_BASE_URL=http://127.0.0.1:18082/api/v1
export MOJIE_EVAL_MODEL=deepseek-ai/DeepSeek-V3.2

uv run mojie-evals run --case retrieval-001 --repeat 3
uv run mojie-evals run --suite chapter-edit
uv run mojie-evals run --bad-cases
uv run mojie-evals run --output results/baseline
```

- 不加筛选时顺序执行全部 `active` 样本。筛选条件取交集。`--bad-cases` 对关联到有效问题的样本去重，包含已修复、已接受的问题。每项运行 `--repeat` 次，保留每次结果。
- 运行前检查健康状态和账号默认模型。模型不匹配时不写入作品或提交任务。每轮提交前再次核对，并在执行后检查实际持久化的模型 ID。
- 每轮默认观察 360 秒，可用 `--timeout` 调整。观察超时仍可能有后台任务在执行，请先按已记录的 `replyJobId` 查询。多轮样本的前置消息也会调用模型，生成对话标题可能另计用量。
- 退出码 `0` 表示自动检查全部通过，`1` 表示有未通过的尝试，`2` 表示参数、配置或运行前提有误。普通任务失败保留错误码并继续，模型不符或诊断权限异常会停止后续提交。

## 结果与复核

默认使用 `results/<UTC 时间与随机后缀>/`，也可通过 `--output` 指定一个尚不存在的目录。逐轮结果用 `answer` 记录[正式回答](../docs/glossary.md#草稿与保存)。运行评测请使用同版本后端。评分器要求逐轮结果包含 `answer`，旧格式报告保留作历史证据。

| 文件 | 内容 |
| --- | --- |
| `manifest.json` | 模型、评测代码提交及工作区状态、样本修订与材料哈希、评分规则哈希、后端诊断返回的提示词与工具定义哈希 |
| `cases/<样本 ID>-<尝试序号>.json` | 素材、逐轮输入与回答、任务 ID、建议、工具与证据送达情况、用量、自动检查和人工复核历史 |
| `summary.json` | 按样本、能力和整次运行汇总的技术结果、人工评价、时间和用量 |
| `report.md` | 汇总表、失败检查和逐次记录链接 |

已确认部署版本时可传 `--application-commit`。默认 `applicationCommit` 为 `null`，本地 Git 提交只标识评测代码。诊断中的哈希对应后端为每个任务保存的系统提示词与工具定义。Token 统计取自任务 Trace，只包含返回用量的模型调用。结果会包含正文和模型输出，默认由 Git 忽略。归档前请脱敏，供失败样本离线引用的证据放在 [evidence/](evidence/)，一并保留报告依赖的原始结果。

先打开逐次记录，核对实际送达的材料、引用范围、建议与最终判断。按 `criteria` 和 `rubric` 给出人工结论，再执行以下示例命令。每次复核追加历史，汇总采用最新结论。

```bash
uv run mojie-evals review results/baseline retrieval-001-001 --verdict pass --note '已引用泅水和不谙水性，并说明字面搜索局限'
uv run mojie-evals compare results/baseline results/candidate
```

自动检查覆盖提案数量、目标、操作、全文精确替换、指定工具、完整读取结果是否送达后续成功请求等。回答是否合理、是否虚构证据需要人工判定。未评样本保持待评。比较命令分别给出技术与人工结果。样本修订、有效材料或评分规则哈希不同的项会标记为不可直接比较。

## 编写与维护

从同类样本复制一份 YAML，文件名与 `id` 一致。用 `<能力名>-NNN` 分配永久 ID。字段约束见 [schemas.py](src/mojie_evals/schemas.py)。

- `input.fixture` 引用 [fixtures/](fixtures/) 中的作品。章节、设定的键是本地标识。可选的 `input.target` 作为最后一章，键固定为 `target`。长文可使用套件内 `fixtures/` 下的 `contentFile`，逐字比较时保留文件末尾换行。
- `input.turns` 是同一会话中的前置消息，预期均成功且不生成草稿。`input.message` 是待评消息。显式引用 Skill 时在消息里写 `{skill}` 并提供 `input.skill`。
- `expected.proposals` 列出所有预期建议，空数组表示只读。UPDATE 的 `target` 引用本地标识，`replacement.before` 必须只出现一次。比较全文时只允许这一处替换。
- `fullReads` 使用本地标识。`tools` 只填用户明确要求或任务必需的工具，不限定调用顺序。指定搜索词时用 `searchKeywords` 记录工具和关键词，无需在 `tools` 重复声明。
- `answerContains` 和 `answerExcludes` 检查字面内容。`evidence`、`conclusion`、`criteria` 与能力下的 `rubric.md` 供人工核对。

| 变化 | 处理方式 |
| --- | --- |
| 新样本 | 从 `revision: 1` 开始，`draft` 评审后改为 `active` |
| 标题、标签修订 | 保留 ID 和 revision |
| 改动输入、预期或检查标准 | 保留 ID，增加 revision 并填写 `changeReason` |
| 修改共用素材或 rubric | 相关样本的材料哈希自动变化。语义变化时同步修订受影响样本 |
| 功能移除 | 改为 `deprecated`，写明原因，保留旧文件 |
| 场景重定义或拆分 | 新建 ID，原样本改为 `superseded`，填写 `changeReason` 和 `replacedBy` 列表 |

### Bad Cases

参考 [BC-004](datasets/content-creation/bad-cases/BC-004.yaml)。每个问题使用唯一的 `BC-NNN`，关联 `caseId` 和发现时对应的样本修订 `caseRevision`。历史证据路径相对仓库根目录。评测始终执行当前有效修订，复查旧材料可通过 Git 检出当时版本。

- `open` 和 `investigating` 必须关联有效样本。场景被替代时，将仍然适用的问题关联到后继样本并保留原证据。
- 确认修复后标为 `resolved`。在 `resolutions` 追加日期、模型、提交、原因、验证次数和通过次数。再次出现时改回 `open` 并保留已有记录。
- `accepted` 表示当前接受的限制，`obsolete` 表示问题已失去适用场景，两者都要填写 `reason`。退役问题不会触发回归。
- 修改 Prompt 或切换模型时用原样本新跑一轮。避免因模型失败放宽评价条件。
