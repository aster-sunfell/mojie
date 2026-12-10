# AI 写作去模板化与“降低 AI 率”项目调研

调研日期：2026-10-29。本文汇总对 AI_NovelGenerator、fuck-your-ai-detection-rate（下文简称 FYADR）和 OpenFic 的源码与提示词分析。

## 1. 结论与调研边界

三个项目处理的问题不同：

- **AI_NovelGenerator**：通过小说规划、前文记忆和人物状态约束，改善生成内容的连贯性与具体性。
- **FYADR**：通过提示词驱动的分块、多轮改写，改变已有文本的词汇、句式和表达风格。
- **OpenFic**：同时提供生成阶段的写作约束，以及生成后的套话诊断、分级修订、自检和文风提炼。

在本次检查范围内，没有发现三个项目实现“调用外部 AI 检测器 → 读取分数 → 根据分数继续优化”的自动闭环。OpenFic 对小说“去 AI 味”的规则最具体，但规则覆盖范围不能证明其检测降分效果更好。

本文区分三类结论：

| 类型 | 含义 |
| --- | --- |
| 源码事实 | 在固定版本的代码、配置或提示词中直接观察到的行为 |
| 机制推断 | 根据实现推断可能改善的写作问题，尚未通过对照实验验证 |
| 效果证据 | 实际运行模型、检测器或读者评审产生的结果；本次未产生这类证据 |

“去 AI 味”指减少模板化、机械感和不合适的表达；“AI 率下降”指某个检测平台的输出变化。两者不能直接等同。本次未运行这三个项目、未调用真实模型或第三方检测器，不能给出降幅、通过率或效果排名，也不将提示词中的百分比当作实验结果。

## 2. 固定版本

以下结论限定于本次读取的提交，后续修改需重新核对。

| 项目 | 分支 | 提交 |
| --- | --- | --- |
| [AI_NovelGenerator](https://github.com/YILING0013/AI_NovelGenerator) | `main` | [`a61674fad4dd6c4c5fa9a2ad2f12b667109e628a`](https://github.com/YILING0013/AI_NovelGenerator/commit/a61674fad4dd6c4c5fa9a2ad2f12b667109e628a) |
| AI_NovelGenerator 旧版 | `old` | [`ee47f388d02302d766d47d7de9213941e73898c5`](https://github.com/YILING0013/AI_NovelGenerator/commit/ee47f388d02302d766d47d7de9213941e73898c5) |
| [FYADR](https://github.com/multi-zhangyang/fuck-your-ai-detection-rate) | `main` | [`06e208f3deb2e99db7f7c5170e68b28847c8f8e3`](https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/commit/06e208f3deb2e99db7f7c5170e68b28847c8f8e3) |
| [OpenFic](https://github.com/syrizelink/OpenFic) | `main` | [`efcfd94ce12f795fac597f9265fd817aa4afeb29`](https://github.com/syrizelink/OpenFic/commit/efcfd94ce12f795fac597f9265fd817aa4afeb29) |

**与 Mojie 原有参考基线的关系**：仓库已有的 OpenFic 工程参考基线是 `v0.11.1` / `fd62cb4942f8f6a080a8421de1ea121ef9fee7fb`，见 [基线记录](openfic-baseline.json) 和 [复用清单](reuse-manifest.md)。本文查看的是另一个提交，不更新原有基线，也不表示本文描述的能力已在 Mojie 中实现。

## 3. 三个项目的机制对比

| 维度 | AI_NovelGenerator | FYADR | OpenFic |
| --- | --- | --- | --- |
| 主要对象 | 小说设定、规划、章节 | 已有 DOCX / TXT 正文 | 小说创作与修订 |
| 主要阶段 | 生成前、生成中、章后记录 | 文本生成后 | 生成时约束与生成后修订 |
| 核心方法 | 提供上下文，限制剧情与人物状态 | 模型按模板逐块、逐轮改写 | 写作提示词、问题诊断、局部修订、文风规则 |
| 对语言风格的干预 | 当前版侧重事实和边界，旧版有场景与节奏指导 | 直接指定词汇替换与句式变换 | 直接约束套话、旁白、对白、节奏与结尾 |
| 多次处理 | 当前流程有资料准备后生成；旧版有可选扩写 | 支持 1–3 轮，默认同一模板两轮 | Skill 描述分阶段处理、复扫与停止条件 |
| 质量反馈 | 一致性与资料约束 | 关键内容变化提醒、人工审阅 | 模型按规则诊断、自审及可选 Reviewer 审查 |
| 外部检测分数闭环 | 本次未发现 | 本次未发现 | 本次未发现 |

上述流程分别依据 [AI_NovelGenerator 正文流程][novel-main-flow]、[FYADR 执行器][fyadr-runs] 与 [OpenFic 修订规则][openfic-deslop]。不能把表中的模型自检或内容提醒称作外部 AIGC 检测。

## 4. AI_NovelGenerator：改善叙事与上下文

### 4.1 当前 main：先核对资料，再生成正文

当前版本已经重写，需要与 `old` 分支分开分析。

正文生成先由准备节点读取当前章、场景、相邻边界、前文和相关实体，按需查找必要资料，再将采用的资料交给写作模型。当前章的目标与上层规划的终点会被区分，避免提前完成后续高潮或结局。[正文生成流程][novel-main-flow]

正文提示词重点约束：

- 已确认事实、未知信息和未来计划不能混用。
- 作者知道的秘密，不代表人物当时知道。
- 已经丧失、消耗或支付的资源，不能再次使用。
- 不凭空添加免费能力、替代代价或无铺垫的解法。
- 本章必须完成的行动，不能替换成“决定以后再处理”。

这些约束针对事实混乱、人物突然全知、剧情跳跃等问题。它们可能减少读者感受到的机械感，但正文提示词并没有针对检测器分数进行优化。[正文提示词][novel-main-prompt]

### 4.2 old：场景表现、记忆与避免重复

旧版提示词更明确地指导文字表现，包括对白中的潜台词、人物博弈、感官细节、动作与心理联系、叙事节奏，以及避免重复历史章节的情节模式。[旧版提示词][novel-old-prompts]

旧版后续章节生成会使用全局摘要、人物状态、上一章结尾、近期章节摘要和向量检索结果；定稿时更新摘要、人物状态与向量库。其直接用途是补充记忆并维护连续性。[章节生成代码][novel-old-chapter]、[定稿代码][novel-old-finalization]

其中的扩写功能只是让过短章节在保持连贯的前提下变得充实，没有看到专门的检测降分目标。一致性检查同样检查剧情、人物和未解决冲突，而非文本是否由 AI 生成。[扩写实现][novel-old-finalization]、[一致性检查][novel-old-consistency]

### 4.3 容易误读的实现细节

旧版提示词出现“相似度”“改写比例”等数字，但它们主要是给模型的自然语言要求。知识处理代码主要根据章节远近给检索文本添加使用限制，不能据此认为项目实现了对应的叙事情节相似度评分器，更不能将这些数字解释为 AI 率。[知识处理代码][novel-old-chapter]

**判断**：该项目最值得研究的是生成之前如何组织上下文、划清事实与计划边界。它主要提供小说质量控制，没有直接验证“降低 AI 率”。

## 5. FYADR：特定风格的分块、多轮改写

### 5.1 真正改变文字的是提示词与模型

默认“经典改写”模板要求保留主要语言、技术信息和逻辑，同时改变表达方式：

- 扩展简短动词表达，增加过程描述。
- 增加解释成分与辅助词。
- 替换常用动词、名词、连接词。
- 将括号说明融入句子。
- 调整书面句式，使表达稍偏通俗。

这不是程序逐项执行字符串替换，而是把原文和规则交给模型重新生成。在所检查的请求与改写路径中，没有看到专门训练的降 AI 率模型。[默认模板][fyadr-prompt]、[模型请求代码][fyadr-llm]

### 5.2 执行流程

```text
DOCX / TXT
  → 段落隔离与段内分块
  → 当前轮提示词 + 当前分块
  → 模型完整输出作为下一轮输入
  → 按原文顺序组合
  → 原文对照、差异审阅
  → 导出
```

项目支持 1–3 轮，每轮可以独立选择提示词。新配置默认采用两轮相同的“经典改写”模板。一个分块内部按轮次串行，不同分块可以并发。[默认配置][fyadr-config]、[多轮执行代码][fyadr-runs]

普通请求主要发送当前提示词与正文，英文分块补充英文输出提醒。它不根据上一轮的检测分数决定下一轮修改方向。[请求说明][fyadr-readme]、[模型请求代码][fyadr-llm]

从机制推断，改变词汇、句法和节奏可能影响某些检测结果；但没有检测分数反馈，程序并不知道哪一轮有效，也不能判断继续改写是否改善结果。

### 5.3 工程价值与局限

工程价值主要是长文档处理：语义边界分块、流式生成、断点继续、差异审阅和 DOCX 原位回填。格式保留改善文档可用性，不应算作检测降分方法。[项目说明][fyadr-readme]

局限包括：

1. **提示词目标存在冲突**：要求增加解释和冗余，同时又要求长度不要超过原文，模型需要自行取舍。[默认模板][fyadr-prompt]
2. **固定规则可能形成新的模板感**：重复执行同一组词汇与句式规则，可能使段落表达趋同。这是机制推断，尚无本次实验支持。
3. **分块独立处理限制整体上下文**：跨段术语和指代的一致性需要审阅者检查；不能假定局部改写自动保住全文论证。[分块流程说明][fyadr-readme]
4. **内容保真不是完整语义校验**：程序检查数字、引用、URL、技术标识符和保护词变化，但主要作提醒，不自动恢复内容，也不能证明论证含义完全不变。[提醒检查代码][fyadr-warnings]

项目 README 明确表示不提供 AI 内容检测服务，也不承诺通过任何平台检测。[使用说明][fyadr-readme]

**判断**：该项目值得研究的是如何把提示词改写做成可审阅的长文档流水线。其效果依赖模型、原文、模板和轮数，没有看到稳定降幅证据。

## 6. OpenFic：生成约束、诊断修订与文风提炼

### 6.1 生成阶段的“活人感”约束

Writer 提示词要求使用具体、平实的描述，减少空泛概念、无功能修饰和重复桥段；同时保留自然连接词与完整句子，避免文字被压成提纲。人物对白应随身份、关系、情绪和处境变化，不能让所有角色使用同一种腔调。[Writer 提示词][openfic-writer]

该提示词还约束章节开头、结尾和命名，限制章末总结、升华以及部分高频套话。这些条目在 YAML 中作为启用的 system 提示词配置，直接影响生成；不是生成后由程序逐句删除。

相较 AI_NovelGenerator 当前版的事实与规划约束，OpenFic 的默认写作提示词对语言表达干预更细。

### 6.2 写完后的问题诊断与局部修订

两个最相关的内置 Skill 是：

- [网文禁用词与套话检查][openfic-lexicon]：定位高风险表达，结合语境给出处理方向，主要负责诊断。
- [网文去模板化修订][openfic-deslop]：描述扫描、分级、逐项修改、复核和输出报告的流程。

修订规则覆盖七类问题：

| 类别 | 处理方向 |
| --- | --- |
| A：套话 | 删除或具体化，不只换同义词 |
| B：句式套路 | 调整公式化对比、万能状语等结构 |
| C：心理告知与重复描写 | 保留有效信息，用行动或反应承载情绪 |
| D：节奏机械 | 根据剧情调整句段，避免工整排比与碎句堆积 |
| E：对白腔调 | 区分人物表达，减少解释性台词 |
| F：结尾升华 | 回到事件、动作或未解决问题 |
| G：旁白解释 | 减少叙述者替读者总结、定性和剧透 |

规则强调最小修改、保留剧情功能，并警惕二次改写产生的新模板：机械补小动作、强塞口误与粗话、为比例硬加对白等。[修订规则][openfic-deslop]

与 FYADR 的统一风格改写相比，这种设计要求先识别问题，再选择修法。从编辑方法上更有针对性，但不能据此推出实际检测分数更低。

### 6.3 “检测”“分级”和“三遍法”的实际含义

Skill 中有禁用词密度、对白标签密度等分级参考，也有“去泛化 → 去书面化 → 恢复自然感”的分阶段处理，以及复扫和停止条件。这些均写在给模型的自然语言指南中。[流程定义][openfic-deslop]

运行时代码先向模型提供可用技能名称和简介，再通过 `activate_skill` 加载正文，通过 `reference_skill` 读取参考材料。在本次检查的调用路径里，没有独立执行上述分级指标的评分程序，也没有返回 AI 生成概率的分类器。[技能上下文][openfic-skill-context]、[技能工具][openfic-skill-tool]

因此：

- 所谓逐段“人工扫描”在该规则中描述的是当前会话内的判断方式，不能理解为已有真人评审团队或独立检测服务。
- “轻度 / 中度 / 重度 AI 味”是模型依据编辑规则给出的诊断，不是第三方平台的 AI 率。
- “三遍法”是内容处理阶段，不能直接等同于 FYADR 执行器保证完成的三次 API 请求。
- 提示词中的自述降幅和数值阈值，不构成本次验证过的准确率或效果证据。

### 6.4 内置 Skill 不等于每次自动执行

当前内置 Agent 定义的 `enabled_skills` 默认为空。技能需通过配置挂载，或在会话中显式引用，进入可用列表并被加载。仅在仓库发现某个 Skill，不能证明每次生成都会使用它。[Agent 定义][openfic-definitions]、[技能上下文构建][openfic-skill-context]

OpenFic 还提供 Reviewer 提示词，可按任务材料审查需求符合性、计划、逻辑、上下文和写作质量；这是模型质量审查，不是外部 AI 检测器，也不能假定每个请求都会固定经过它。[Reviewer 提示词][openfic-reviewer]

### 6.5 文风蒸馏

“小说文风蒸馏”从样本中分析视角、句法、词汇、对白和节奏，再形成有触发条件、例外和失真风险说明的可复用规则。[文风蒸馏 Skill][openfic-style]

这里的“蒸馏”是文本分析与提示规则生成，没有涉及模型参数训练。它可能帮助作品建立更具体的表达习惯，减少通用模型腔；该判断仍属于机制推断。

### 6.6 规则冲突与效果边界

OpenFic 的不同提示词存在需要协调的地方。例如，Writer 默认全面限制比喻并强调完整句，而修订 Skill 允许保留有功能的比喻和少量口语化残句。默认格式要求与修订规则中避免机械指标的要求也需要结合当前任务判断。[Writer][openfic-writer]、[修订 Skill][openfic-deslop]

这类规则如果机械执行，可能把不同人物和题材都修成同一种声音。规则中有保留剧情功能、语境豁免等保护设计，但保护能否落实仍取决于模型执行和作者审阅。

**判断**：OpenFic 最值得研究的是问题分类、最小修改、保护原意、复核终止条件与文风提炼。它明确将修订目标限定于读感，不承诺检测分数；本次也没有发现足以证明稳定降幅的实验依据。

## 7. 对后续研究的启示

以下是基于本次调研的建议，不代表 Mojie 已实施或已验证：

1. **生成前维护事实和边界**：参考 AI_NovelGenerator 的资料组织，减少人物状态、资源和剧情目标错误。
2. **生成后按问题局部修订**：参考 OpenFic 的诊断方法，让修改对应到具体段落和叙事功能，避免全文无差别改写。
3. **用具体文风规则替代万能模板**：规则应区分题材、场景和人物，并说明例外。
4. **保留原文对照和作者决定权**：参考 FYADR 的差异审阅，检查事实、专名、数字、伏笔和因果是否被改变。
5. **分别验证读感与检测分数**：如需后续实验，应固定原文、模型版本、提示词、轮数和检测平台，记录多次结果，同时检查语义保真与读者评价。单次分数不能支持稳定效果结论。

本报告只记录公开源码的机制分析；不引入新的产品功能承诺，不替换现有工程基线。

[novel-main-flow]: https://github.com/YILING0013/AI_NovelGenerator/blob/a61674fad4dd6c4c5fa9a2ad2f12b667109e628a/backend/services/task_flows/defaults/write_chapter_by_ai.json
[novel-main-prompt]: https://github.com/YILING0013/AI_NovelGenerator/blob/a61674fad4dd6c4c5fa9a2ad2f12b667109e628a/backend/services/task_flows/defaults/write_chapter_by_ai_story_prompt.md
[novel-old-prompts]: https://github.com/YILING0013/AI_NovelGenerator/blob/ee47f388d02302d766d47d7de9213941e73898c5/prompt_definitions.py
[novel-old-chapter]: https://github.com/YILING0013/AI_NovelGenerator/blob/ee47f388d02302d766d47d7de9213941e73898c5/novel_generator/chapter.py
[novel-old-finalization]: https://github.com/YILING0013/AI_NovelGenerator/blob/ee47f388d02302d766d47d7de9213941e73898c5/novel_generator/finalization.py
[novel-old-consistency]: https://github.com/YILING0013/AI_NovelGenerator/blob/ee47f388d02302d766d47d7de9213941e73898c5/consistency_checker.py
[fyadr-prompt]: https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/blob/06e208f3deb2e99db7f7c5170e68b28847c8f8e3/prompts/defaults/classical-rewrite.md
[fyadr-config]: https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/blob/06e208f3deb2e99db7f7c5170e68b28847c8f8e3/scripts/core_config.py
[fyadr-runs]: https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/blob/06e208f3deb2e99db7f7c5170e68b28847c8f8e3/scripts/core_runs.py
[fyadr-llm]: https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/blob/06e208f3deb2e99db7f7c5170e68b28847c8f8e3/scripts/core_llm.py
[fyadr-warnings]: https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/blob/06e208f3deb2e99db7f7c5170e68b28847c8f8e3/scripts/core_warnings.py
[fyadr-readme]: https://github.com/multi-zhangyang/fuck-your-ai-detection-rate/blob/06e208f3deb2e99db7f7c5170e68b28847c8f8e3/README.md
[openfic-writer]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/prompts/builtin-agents/writer.yaml
[openfic-deslop]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/skills/deslop-writing.yaml
[openfic-lexicon]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/skills/deslop-lexicon.yaml
[openfic-skill-context]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/agent_runtime/context/parts/skills.py
[openfic-skill-tool]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/agent_runtime/tools/impls/skill/skill.py
[openfic-definitions]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/agent_runtime/agents/definitions.py
[openfic-reviewer]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/prompts/builtin-agents/reviewer.yaml
[openfic-style]: https://github.com/syrizelink/OpenFic/blob/efcfd94ce12f795fac597f9265fd817aa4afeb29/backend/app/skills/novel-style-distillation.yaml
