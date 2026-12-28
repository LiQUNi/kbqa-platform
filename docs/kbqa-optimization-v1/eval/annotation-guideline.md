# S1 标注与数据协议（annotation-guideline）

本文件冻结 S1 的语料来源规则、标注字段、证据定位、qrels 等级、拆分与人工复核流程。协议版本 `s1-annotation-v1`，与 [dataset.schema.json](schema/dataset.schema.json)、[validate-dataset.mjs](tools/validate-dataset.mjs) 共同构成可机器校验的契约。协议变更须递增 `protocolVersion` 并在 ledger 记录；已冻结的 Holdout 答案不得因协议调整被改写。

## 1. 决策与边界

| 项 | 冻结内容 | 依据 |
|---|---|---|
| 业务定位 | OTA 退改政策演示；模拟制度与公开法规摘要分标 | D-01（ACCEPTED，ledger CP-019） |
| 语料范围 | 复用 `docs/demo-data/` 现有 9 份，可在模拟标志下新增纯合成政策文档承载独立证据 | D-01 补充（CP-019） |
| 规模 | 目标 150–180 题；不足先报缺口，不批量生成未经核验题目 | D-02（ACCEPTED，CP-019） |
| 拆分 | 按文档家族与相似问题簇分组，Dev/Holdout 不交叉 | 本文件第 7 节 |
| 复核 | 独立人工复核由用户本人完成；AI 审阅只能标注为 AI 审阅 | D-02（CP-019） |
| 禁止 | 不新增真实企业内部资料、不整页复制第三方页面、不让模型补造原文或页码 | AGENTS、S1 spec |

数据目录为本版本命名空间下的独立增量（`docs/kbqa-optimization-v1/data/`），不覆盖仓库既有 `eval/eval_set.jsonl`、旧报告与既有期望答案。

## 2. 文件布局

| 文件 | 内容 | 生产批次 |
|---|---|---|
| `data/corpus-manifest.json` | 语料来源登记：docKey、路径、hash、来源类型、日期、版本、适用范围 | S1-A 建骨架，S1-B 补齐 |
| `data/corpus/*.md` | S1-B 新增的纯合成政策文档（模拟） | S1-B |
| `data/eval/evidence-sections.json` | 人工选定“哪个章节支持哪条事实”（证据来源） | S1-B |
| `data/eval/evidence.jsonl` | 证据条目：原文位置与内容 hash，由 `tools/build-section-evidence.mjs` 生成，不手改 | S1-A 样例，S1-B 全量 |
| `data/eval/dev.jsonl` / `holdout.jsonl` | 标注用例，按拆分分文件 | S1-A 样例，S1-B 全量 |
| `data/eval/qrels.jsonl` | 用例→证据的相关等级 0–3 | S1-A 样例，S1-B 全量 |
| `data/eval/split-manifest.json` | 文档家族与拆分归属、冻结 hash | S1-B |
| `data/eval/protocol.json` | 指标协议、空间映射、K 值与冻结版本 | S1-A 建，S1-C 使用 |
| `eval/review-checklist.md` | 人工复核清单（按家族分组，供复核人逐条判定） | S1-B |

JSONL 为 UTF-8（无 BOM）、一行一对象、行尾 LF；空行不计入行数。文件 hash 以文件字节计算 sha256。

`protocol.json` 的 `spaces[].seedDocKeys` 顺序即上传顺序：同一文件名（同一文档）的多个版本按顺序上传，最后一个成为当前有效版本，因此历史版必须排在现行版之前。

## 3. 稳定 ID 与修订

- `docKey`：语料逻辑键，人可读、跨版本稳定（如 `travel-ota/refund-change-policy-v2/refund-change-policy`）。不使用文件名或标题代替 ID。
- `evidenceId`：`ev-<caseId 归属域>-<序号>`，创建后不复用；证据内容变化时新建 ID，旧条目保留并在 `supersedes` 注明。
- `caseId`：沿用现有前缀风格（`hb-`/`rel-`/`trav-`/`cs-`），新增域使用 `kb-`/`pol-` 等前缀并在 split-manifest 登记。ID 唯一且不随批次重命名。
- `annotationRevision`：单条用例的标注修订号，从 1 递增；任何问题文本、参考事实、证据集合或 qrels 等级变化都必须递增并记录原因（`revisionNote`）。
- Holdout 冻结后，修订仅允许“修正事实错误且有用户确认”的情形；不得为让模型得分更高而修改参考事实。

## 4. corpus-manifest 字段

| 字段 | 必填 | 说明 |
|---|---|---|
| `corpusVersion` | 是 | 语料快照版本，形如 `s1.0`、`s1.1` |
| `documents[]` | 是 | 每份文档一条 |
| `documents[].docKey` | 是 | 逻辑键，全局唯一 |
| `documents[].path` | 是 | 仓库相对路径 |
| `documents[].sha256` | 是 | 文件字节 hash，校验时与磁盘一致 |
| `documents[].title` | 是 | 文档标题（原文） |
| `documents[].versionLabel` | 是 | 文档内声明的版本（如 `V2.0`、`1.0`）；无版本声明填 `unknown` |
| `documents[].sourceType` | 是 | `simulated`（纯合成）/`public-summary`（公开法规摘要）/`public-snapshot`（获准快照） |
| `documents[].simulatedDisclaimer` | 是 | 文档是否含模拟/虚构声明；`simulated` 必须为 true |
| `documents[].sourceUrls[]` | 条件 | `public-*` 至少一条可访问公开链接；`simulated` 必须为空数组 |
| `documents[].publisher` | 是 | 发布主体；模拟文档填 `simulated` |
| `documents[].collectedAt` | 是 | 采集/入库日期（ISO-8601 日期） |
| `documents[].publishedAt` / `effectiveFrom` / `effectiveTo` | 是 | 无法核验填字符串 `unknown`，不得留空或猜测 |
| `documents[].scope` | 是 | 适用业务范围 |
| `documents[].family` | 是 | 文档家族，同一政策的不同版本共享 family |
| `documents[].language` | 是 | 语言标签，如 `zh-CN` |
| `documents[].lifecycle` | 是 | `current`（当前有效）/`historical`（历史版本，仅用于版本冲突对照） |

模拟文档必须在正文首部含“虚构/模拟/不代表真实制度”声明，`simulatedDisclaimer=true` 与之对应；两者不一致视为校验失败。

## 5. 证据定位与 qrels

证据定位不依赖数据库 chunkId（重切分会变化），只依赖原文：

| 字段 | 说明 |
|---|---|
| `evidenceId` | 稳定证据 ID |
| `docKey` | 所属文档 |
| `versionLabel` | 引用时该文档的版本标签，必须与 manifest 一致 |
| `sectionPath` | 标题链，如 `["4. 平台服务费规则"]`；用于人工定位 |
| `lineStart` / `lineEnd` | 冻结语料中的 1-based 闭区间行号 |
| `excerptSha256` | 该行区间原文（以 LF 连接、去掉行尾 CR）的 sha256 |
| `excerpt` | 原文摘录（截断到 240 字符，仅用于审阅；校验以 hash 为准） |
| `factSummary` | 该证据支持的事实点，一句话 |
| `supersedes` | 可选，被本证据替代的旧 evidenceId |

qrels 等级（整数）：

| 等级 | 含义 |
|---|---|
| 3 | 直接给出完整答案，可单独支撑结论 |
| 2 | 部分支撑，需与其他证据合并才能完整回答 |
| 1 | 相关但不足以支撑（背景、原则性表述） |
| 0 | 已判定不相关但被标注者显式排除的候选（用于反例记录，不参与 Recall 分子） |

本数据集（s1.0，2026-12-28 修订后为 166 条可答题）中，每条被引用证据都直接支撑其对应的参考事实，因此 qrels 统一为 `grade=3`；`grade=0–2` 尚未使用，若后续引入“相关但不充分”的证据必须逐条标注并说明原因。可答题至少一条 `grade>=2`；多跳题按“全部必需证据至少各一条 `grade>=3` 或 `2`”登记，缺一条即标注不完整。不可答题 `evidenceIds` 必须为空数组，并填写 `expectedRefusalReason`。

`evidence.jsonl` 的行号、标题链、摘录与 hash 由 `tools/build-section-evidence.mjs` 从 `evidence-sections.json` 机械生成；语料变更后必须重新生成并跑校验器，不允许手改生成结果。

## 6. 用例字段与标注规则

| 字段 | 必填 | 规则 |
|---|---|---|
| `id` | 是 | 全局唯一，不复用 |
| `question` | 是 | 用户真实提问口吻，不含答案提示 |
| `spaceKey` | 是 | 逻辑空间键，映射见 `protocol.json` |
| `answerable` | 是 | 布尔；与 `evidenceIds` 是否为空强一致 |
| `referenceFacts[]` | 是 | 参考事实，必须逐条可由 `evidenceIds` 原文支撑；不得写入原文没有的数字或结论 |
| `forbiddenFacts[]` | 否 | 不得出现的结论（如历史版本数字、其他版本时限）；用于陷阱题与版本冲突题 |
| `evidenceIds[]` | 是 | 可答题非空；不可答题为空 |
| `docKeys[]` | 是 | 期望命中的文档键；不可答题为空数组 |
| `tags[]` | 是 | 题型标签，取值见 6.1 |
| `split` | 是 | `dev` 或 `holdout`，必须与 split-manifest 一致 |
| `source` | 是 | 出题来源：`existing-eval`（复用旧 77 题）/`authored`（本次撰写）/`user-review`（复核补充） |
| `annotationRevision` | 是 | 见第 3 节 |
| `revisionNote` | 否 | 修订原因 |
| `expectedRefusalReason` | 条件 | `answerable=false` 时必填，取值见 6.2 |
| `turns[]` | 否 | 多轮用例的依次提问；有值时 `question` 为该轮首问 |

### 6.1 标签枚举

`fact`、`policy`、`procedure`、`numeric`、`table`、`multi-hop`、`version-conflict`、`paraphrase`、`trap`、`no-answer`、`multi-turn`。

覆盖率要求（S1-AC-04）：上述标签每个至少 6 条；`multi-hop` 与 `version-conflict` 至少 10 条；`no-answer` 至少 15 条。缺口如实登记在 dataset-card，不靠改名凑数。

### 6.2 不可回答原因枚举

`not-in-corpus`（语料未覆盖）、`historical-version`（问的是历史版本，当前库只有现行版）、`wrong-premise`（前提错误）、`missing-field`（必要字段缺失）、`out-of-scope`（超出演示业务范围）。

### 6.3 编写要求

1. 先定位原文证据，再写问题；不允许先写问题再让模型“找依据”。
2. 数字、时限、百分比必须与原文逐字一致；改写题必须保持答案语义不变。
3. 陷阱题的错误前提要明确，参考事实中说明“应纠正前提”而不是复述错误。
4. 多轮题的第二轮必须依赖首轮上下文（如“那超出 24 小时呢？”）。
5. 同一问题不得同时出现在 Dev 与 Holdout。

## 7. 拆分规则

1. 拆分单位是**文档家族**（`family`）与**相似问题簇**，不是单题随机抽样。
2. 同一 family 的现行版与历史版必须落在同一 split（版本冲突题需要两边证据）。
3. 近重复判定：问题文本去标点、去空白、统一小写后，字符 3-gram Jaccard ≥ 0.8 视为近重复簇；同簇必须同 split。
4. Holdout 目标占比 25%–30%，按题型分层，避免某一题型只出现在一侧。
5. 冻结后 `split-manifest.json` 记录 `dev`/`holdout` 文件 hash 与冻结时间；调参、Prompt 调整、检索策略调整只能读 Dev。
6. 若 Holdout 发生泄漏（如被写入 Prompt、被用于调参），必须记录泄漏事实并另建未见集，不得继续把原集合称为盲测。

## 8. 来源与模拟标注

- 模拟文档：`sourceType=simulated`、`publisher=simulated`、`sourceUrls=[]`、正文含虚构声明。dataset-card 必须声明“不代表任何企业真实政策”。
- 公开摘要：`sourceType=public-summary`，至少一条公开 URL 与采集日期；摘要与法规原文的差异由人工核对，未能核验的部分标 `unknown`。
- 缺失来源时标 `unknown` 或 `unavailable`，不允许用模型生成“原文”。

## 9. 人工复核流程

1. 标注完成后由 AI 生成复核清单（[review-checklist.md](review-checklist.md)，每条含问题、参考事实、证据原文与行号、qrels、判定列）。
2. 用户逐条确认“通过 / 需修改 / 拒绝”，修改项须写原因。
3. 记录：复核人、复核时间、复核题数、通过数、修改数、拒绝数、一致率（首轮通过率 = 通过数 / 复核题数）。
4. 未复核的条目在 dataset-card 记为“未复核”，不得在验收中声明已人工复核。
5. AI 交叉审阅单独统计，命名为“AI 审阅”，不得计入人工复核数量或一致率。

## 10. 机器校验

```powershell
node docs/kbqa-optimization-v1/eval/tools/validate-dataset.mjs --root .
node docs/kbqa-optimization-v1/eval/tools/validate-dataset.mjs --root . --self-test
```

- 默认模式：校验 `data/corpus-manifest.json` 与 `data/eval/` 下全部数据文件，输出 JSON 报告，`errors` 非空时退出码为 1。
- `--self-test`：以 `eval/schema-negative/base/` 的最小数据集为基线，逐条应用 `eval/schema-negative/fixtures.json` 的变异，断言每个负例命中预期错误码、基线零错误。
- 校验项：字段类型/必填、枚举取值、ID 唯一、引用完整性、行号范围、证据 hash、拆分交叉、近重复簇、qrels 等级、可答/不可答一致性、文件 hash 与 manifest 一致。

## 11. 指标协议（S1-C 使用）

协议版本 `s1-metrics-v1`，K=5，冻结于 `protocol.json`：

| 指标 | 定义 |
|---|---|
| Chunk 级 Recall@5 | 命中的不同相关证据数 / 该 query 全部相关证据数（`grade>=2`）；分母 0 的 query 排除并单列 |
| Precision@5 | 命中的相关证据数 / 5（不足 5 按空位不相关） |
| MRR@5 | 首个相关证据排名倒数，未中为 0 |
| nDCG@5 | gain=2^grade−1，折损 log2(rank+1)；IDCG=0 的 query 排除并单列 |
| 多跳完整覆盖 | 全部必需证据均被召回的比例，与 Recall 并列报告 |
| 旧 Hit@5 | 文档级命中，另行报告，不与 Chunk 级混算 |

零分母、重复 Chunk（同 chunkId 只计一次）、多跳缺一证据三种情况必须有手算对照单测；协议版本变更须新增测试并保留旧版本结果。

## 12. 禁止事项

1. 不修改已冻结的 Holdout 参考事实以迎合模型输出。
2. 不删除难题、不以改名方式把失败题移出分母。
3. 不把 AI 审阅记作人工复核。
4. 不用旧 77 题的历史 Hit@5 冒充新协议 Recall@5。
5. 不把模拟政策描述为真实企业制度，不声称真实企业接入。
