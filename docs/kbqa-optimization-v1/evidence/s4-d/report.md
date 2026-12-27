# S4-D 报告：补齐 S4-AC-02 原文区间与 S4-AC-03 错误前提/超范围分类

触发：用户在本轮授权中确认“本轮先补 S4 可代码修复项；人工抽检由我确认”。设计口径见 [citation-validation.md](../../stages/s4-answer-trust/design/citation-validation.md) 第 8 节；状态见 [ledger CP-064](../../ledger.md#cp-064)。

## 1. 交付

| 文件 | 作用 |
|---|---|
| `kb/trust/QuestionPremiseClassifier` | 新增确定性分类：`OUT_OF_SCOPE`（执行操作/个人订单/无关主题）与 `WRONG_PREMISE`（确认式阈值前提与证据门槛不一致） |
| `kb/trust/AnswerTrustEvaluator` | 接入两类分类；claim 边区间改为“原文 chunk 起点 + 命中片段局部区间”；非法区间记 `NOT_LOCATED/ORIGINAL_NOT_LOCATED` 并安全退出 |
| `kb/KbQaService` | 两类安全退出使用固定中文话术替换模型原文；无证据路径同样应用 |
| `static/index.html` | 状态横幅的 reason 码增加中文标签（含错误前提、超范围等） |
| `eval/s4-claim-fact-set.jsonl` + `AnswerQualityScorer` | 事实集 19 → 21 条（新增错误前提、超范围各 1 条）；报告样本数改为动态 |
| `src/test/java/com/kbqa/kb/S4DTrustCompletionTest.java` | 8 项行为测试 |

## 2. 关键行为（实测）

| 场景 | 输入 | 结果 |
|---|---|---|
| claim 原文区间 | chunk 原文起点 376，答案 claim 含 72 小时 | `charStart/charEnd` 非空、落在 376 起 chunk 内，截取片段为 `72 小时`，不把 48 小时档位框入 |
| 历史 chunk 无定位字段 | `charStart/charEnd=null` | 保持 null（不编造），答案正常 |
| 非法区间 | 终点小于起点 / 与内容长度不一致 | `ABSTAIN(UNSUPPORTED_CLAIM)`，claim 边 `NOT_LOCATED / ORIGINAL_NOT_LOCATED` |
| 错误前提 | “出发前 48 小时以上提出退改可以免平台服务费吗？”（原文门槛 72 小时及以上） | `ABSTAIN(WRONG_PREMISE)`，claims 为空，服务层话术为“前提与当前知识库不一致…” |
| 正确前提对照 | “出发前 72 小时及以上…可以免平台服务费吗？” | `ANSWERED`，不误判 |
| 开放问题场景数字 | “距出发还有 60 小时…按订单金额的多少收取？” | 不判错误前提，正常 `ANSWERED` |
| 超范围（有证据） | “帮我直接退款到银行卡，订单号是 123456” | `ABSTAIN(OUT_OF_SCOPE)`，服务层话术为“超出政策知识问答范围…” |
| 超范围（无证据） | “帮我写一首关于退改的诗” | `ABSTAIN(OUT_OF_SCOPE)`（排在 NO_EVIDENCE 之前） |
| 普通政策问题对照 | “退款怎么申请？” | 不判超范围 |

## 3. 测试与回归

```powershell
.\mvnw.cmd -B -Dtest="S4DTrustCompletionTest,S4BTrustWiringTest,AnswerTrustEvaluatorTest,S4QualityReportTest,S4EndToEndFaultTest" test
# Tests run: 25, Failures: 0, Errors: 0, Skipped: 0

.\mvnw.cmd -B test
# Tests run: 464, Failures: 0, Errors: 0, Skipped: 13   BUILD SUCCESS
```

13 项跳过仍为 LIVE-only（Qdrant 语义缓存等），按“跳过不记通过”处理。全量回归汇总见 [full-suite.txt](full-suite.txt)；测试重写的 retrieval/baseline 证据已 `git restore` 恢复，`answer-quality-*` 按 21 条样本重新生成并随本批入库。

## 4. claim 事实集重跑（21 条）

| 指标 | S4-C（19 条） | S4-D（21 条） |
|---|---|---|
| 状态一致率 | 1.0000 | 1.0000 |
| claim 支持率 | 0.8333 | 0.8333 |
| 引用有效率 | 0.8947 | 0.9048 |
| 安全退出精确率/召回率 | 1.0 / 1.0 | 1.0 / 1.0 |
| P95 校验耗时 | 890 µs | 777 µs（同机波动） |

新增 `s4-wrong-premise-001`、`s4-out-of-scope-001` 两条均与标注一致。报告见 [answer-quality-report.md](../../eval/answer-quality-report.md)。

## 5. S4 阶段判定更新

| 断言 | 原判定 | 现判定 | 说明 |
|---|---|---|---|
| S4-AC-01 | PASS | PASS | 无变化 |
| S4-AC-02 | 部分 | **PASS（自动证据）** | 原文区间非空（生产 chunk 由 S3 切分写入定位字段）、非法区间安全退出、证据缺失保持 null 不编造 |
| S4-AC-03 | 部分 | **PASS（自动证据）** | 8 类原因码全部可自动产出；WRONG_PREMISE/OUT_OF_SCOPE 为确定性规则并附负例 |
| S4-AC-04 | PASS | PASS | 无变化 |
| S4-AC-05 | 部分 | **部分（人工抽检待你确认）** | 本次仍只做 AI 标注+规则复算，人工抽检属用户本人，未完成不记 PASS |
| S4-AC-06 | PASS | PASS | 无变化 |

**S4 仍未全通过**：唯一剩余缺口为 S4-AC-05 的“人工抽检”。若你确认接受/完成抽检，S4 才可改记全通过。

## 6. 残余风险

1. WRONG_PREMISE 只覆盖“确认式 + 阈值前提”的冲突，语义型错误前提（如把不存在的责任方写进问题）仍可能漏判；开放问题里的冲突数字按场景输入处理，可能漏判。
2. OUT_OF_SCOPE 依赖关键词/操作意图模式，未覆盖的越权话术会被当作普通问题（仍受引用/claim 校验约束）。
3. 原文区间取数字首次出现位置；若同一 claim 含多个数字分布在不同句子，区间可能跨越两句之间（仍落在 chunk 原文区间内，未越界）。
4. `AnswerQualityScorer` 报告中的 P95 受机器负载影响，每次全量重跑会变（与 S4-C 附注一致）。
