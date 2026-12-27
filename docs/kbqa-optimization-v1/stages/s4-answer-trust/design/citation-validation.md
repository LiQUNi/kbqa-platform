# S4 引用校验与安全输出设计（D-05 冻结）

本文件是 S4-A 的设计冻结件，供 S4-B/S4-C 实现与验收引用。它冻结“什么算被证据支持”“冲突谁说了算”“证据不足怎么退出”，
不把模型输出提升为业务事实。实时状态与判定只维护在 [ledger](../../../ledger.md)。

## 1. D-05 决策（冻结）

| 项 | 冻结内容 | 依据 | 未决时的边界 |
|---|---|---|---|
| 来源权威 | 只认 DB 中该文档的**唯一活动版本**且 `INDEXED` 的 chunk/version；历史版本、失败版本、其它空间一律不作为“已验证依据” | S2 `ChunkEligibility`、S3 `G0` | 无法判定权威时按 `ABSTAIN(VERSION_NOT_CURRENT)` 退出，不猜 |
| 适用范围 | 结论必须与其证据章节的适用条件一致；把“某档位规则”说成“所有情况”视为条件被扩展 | S1 标注协议 `s1-annotation-v1`、ev-refund-004 分档 | 条件缺失或歧义 → `CLARIFY`，不补造条件 |
| 生效时间 | 同一政策多版本时只使用活动版本；历史版本只能作为“历史/已调整”陈述，并显式标注版本号 | ev-refund-002（V2 将 48h 调整为 72h） | 以历史值当现行值 → `ABSTAIN(VERSION_SUPERSEDED)` |
| 冲突处理 | 同一权威等级的两份材料给出互斥数值/条件时，不合成、不择优：输出 `CONFLICT(MANUAL_REVIEW)`，转人工 | S4-AC-04、roadmap S4 | 模型不得裁决“看起来更权威”的一方 |
| 拒答呈现 | 分类输出 `NO_EVIDENCE` / `WRONG_PREMISE` / `MISSING_CONDITION` / `OUT_OF_SCOPE` / `PERMISSION_DENIED`，并给出所需条件 | S4-AC-03 | 不把模型失败包装成“无资料”，也不把无资料包装成正常答案 |
| 判定真值 | 以人工标注的 claim 事实集与可复算规则为准；LLM Judge 只能作为参考分，单独报告，不冒充真值 | validation 指标协议 | 无人工标签时不得宣称答案正确率 |

D-05 不由模型自由选择来源；冲突未定优先级时一律转人工。放宽上述任一项需要新决策记录，不能靠调 plan 降低 spec。

## 2. Claim 边结构（服务端结构化，非模型自由文本）

一条答案被拆成若干 **claim**（含数字、期限、例外条件的陈述句），每个 claim 绑定一条证据边：

```json
{
  "claimId": "clm-<messageId>-<n>",
  "messageId": "<assistant messageId>",
  "text": "出发前 72 小时及以上提出退改，免收平台服务费",
  "chunkId": "<chunk>",
  "versionId": "<document version>",
  "documentId": "<document>",
  "spaceId": "<space>",
  "charStart": 376,
  "charEnd": 586,
  "support": "SUPPORTED | UNSUPPORTED | PARTIAL | NOT_LOCATED",
  "failureCode": "CHUNK_NOT_FOUND | VERSION_NOT_CURRENT | SPACE_MISMATCH | ORIGINAL_NOT_LOCATED | NUMBER_MISMATCH | CONDITION_EXPANDED | CONFLICT",
  "validation": "PASS | FAIL",
  "validatedAt": "<UTC ISO-8601>"
}
```

约束：

- `chunkId/versionId/documentId/spaceId` 全部来自服务端检索结果，不接受客户端声明。
- `charStart/charEnd` 是证据在 chunk 文本中的字符区间（chunk 的定位字段缺失时为 `null`，不编造）。
- 支持的判定是**确定性规则**：证据文本包含 claim 的数字/期限，且条件修饰词不被放宽；语义反例（如“未提及的赔付项”）按 `UNSUPPORTED` 记。
- 算术推导（S4-B 补充）：claim 里的数字若不在原文，但可由原文数字**整数倍（2–12 倍，单位一致）**复算，且原文是“每满/累计/起赔”型倍数规则，则记 `SUPPORTED`（note=`derived-arithmetic`）；其余情况不推导，按 `NOT_LOCATED`/`UNSUPPORTED` 处理。推导只用于“同一规则内按倍数计算”，不跨文档拼数字。
- claim 边只追加，不覆盖历史；重新生成产生新 messageId 与新边。

## 3. 校验层次

| 层 | 检查 | 失败结果 |
|---|---|---|
| L0 存在性 | chunk/version/document 记录存在，`spaceId` 一致 | `CHUNK_NOT_FOUND` / `SPACE_MISMATCH` |
| L1 当前性 | 版本是该文档活动版本、`INDEXED`、唯一 active、chunk 启用 | `VERSION_NOT_CURRENT` |
| L2 权限 | 请求用户对 message 所属空间可读；引用详情同口径重验 | `PERMISSION_DENIED`（对外 403） |
| L3 定位 | claim 原文可在 chunk 文本中定位（数字/短语） | `ORIGINAL_NOT_LOCATED` / `NUMBER_MISMATCH` |
| L4 支持与充分性 | claim 的条件不被扩展；关键事实至少一条有效边；同权威冲突单独识别 | `CONDITION_EXPANDED` / `CONFLICT` |

L0–L2 任一失败，该引用不能作为已验证依据；L3/L4 失败给出安全退出，不输出确定政策结论。

## 4. 输出状态与原因

| 状态 | 触发 | 用户可见语义 |
|---|---|---|
| `ANSWERED` | 有候选证据，全部关键 claim 有有效边且无冲突 | 正常回答，附引用详情 |
| `CLARIFY` | 缺少判定所需条件（如舱位、订单类型、时间点） | 说明缺哪些条件并提问 |
| `ABSTAIN` | 无证据 / 错误前提 / 版本已切换 / 条件被扩展 / 超范围 | 明确“无法依据当前知识库结论” |
| `CONFLICT` | 同权威互斥政策 | “存在冲突，需人工复核”，不给确定结论 |
| `ERROR` | 模型空答、调用失败、校验超时、伪造 ChunkID | “生成失败，请重试”，不附成功语义 |

`reason` 取值：`NO_EVIDENCE`、`WRONG_PREMISE`、`MISSING_CONDITION`、`OUT_OF_SCOPE`、`PERMISSION_DENIED`、
`VERSION_SUPERSEDED`、`UNSUPPORTED_CLAIM`、`CONDITION_EXPANDED`、`MANUAL_REVIEW`、`GENERATION_FAILED`、
`VALIDATION_TIMEOUT`、`INVALID_CITATION`。

兼容规则：`messageId/answer/citations` 保留；新增 `status/statusReason/claims`。
`confidence` 继续表示“检索分档”，并显式携带 `confidenceBasis=retrieval-score-not-probability`，不因新增状态改变含义。
历史消息只追加校验状态；缺映射的历史引用标 `UNVERIFIED`，不静默重绑到新政策。

## 5. 有界性与超时预算

- 校验是进程内确定性计算，不调用外部模型；目标 P95 ≤ 50ms，单请求总预算不超过既有检索+生成预算。
- 校验超时或异常 → `ERROR(VALIDATION_TIMEOUT)`，不降级为“通过”。
- 有限重生成：最多 1 次“补齐引用”的重新生成；仍失败即安全退出，不做无限 LLM 重试。

## 6. 明确不做

- 不赋予模型裁决法规、退款/赔付审批或“哪份政策更权威”的能力。
- 不把相似度、LLM Judge 分数当作答案概率或人工复核结果。
- 不为 S4 新建消息总线、图数据库或第二套检索；沿用现有 chunk/version/citation。

## 7. 迁移与回退

- 只新增可空列与追加表（消息答案状态、claim 边），不重写历史消息原文。
- 回退到旧生成策略时仍保留硬引用/权限门；禁止回到“无条件输出”。
- 历史引用缺 chunk/version 映射时标 `UNVERIFIED`，不重新绑定。

## 8. S4-D 补充（D-05 规则细化，不放宽既有约束）

1. **原文区间口径**：`charStart/charEnd` 为 claim 命中片段在**原文**中的字符区间：
   `chunk.charStart + 片段在 chunk 文本中的局部区间`；数字类 claim 取命中数字的首次出现区间（避免同一数字多处出现把无关档位框入），
   无数字的文本类 claim 取整段 chunk 区间。chunk 缺定位字段（两者皆 null）时保持 null，不编造。
   区间不合法（负起点、终点不大于起点、与 chunk 内容长度不一致、仅一侧为 null）时该证据不得作为定位依据，
   claim 边记 `NOT_LOCATED / ORIGINAL_NOT_LOCATED` 并进入安全退出。
2. **WRONG_PREMISE（确定性规则）**：仅对“确认式”提问（含 `吗/是否/是不是/对吗/对吧/属实` 且不含 `多少/怎么/如何/何时/几/哪些/什么` 等开放疑问词）
   提取阈值前提 `数字 + 单位 + 比较词（及以上/以上/以内/以下/不足/超过）`；若全部有效证据中**同单位、同方向**的门槛只有其他数值，
   判 `ABSTAIN(WRONG_PREMISE)`。开放问题里的数字视为场景输入（如“距出发还有 60 小时…收多少”），不作错误前提。
3. **OUT_OF_SCOPE（确定性规则）**：问题要求助手执行退款/赔付/改单/下单/支付等操作、访问个人订单/航班/票号，
   或明显与政策问答无关的主题（写代码、天气、股票、写诗、医疗诊断、法律判决等），即使检索到相似政策也判 `ABSTAIN(OUT_OF_SCOPE)`。
   该判定排在“无证据”之前，避免被误报为 `NO_EVIDENCE`。
4. **输出话术**：以上两类由 `KbQaService` 用固定安全话术替换模型原文（前端同时把 reason 码映射为中文标签）；
   claim 边为空（不把错误前提当已验证事实输出），状态写入消息 `answerStatus/statusReason`。
