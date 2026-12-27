# S4-C 质量评分、抽检边界与端到端故障安全

对应 [S4 plan](../../stages/s4-answer-trust/plan.md) S4-C；状态见 [ledger CP-050](../../ledger.md#cp-050)。

## 1. 交付

| 文件 | 作用 |
|---|---|
| `src/main/java/com/kbqa/eval/AnswerQualityScorer` | 确定性评分：状态一致率、claim 支持率/UCR、引用有效率、安全退出精确率/召回率、P95 |
| `src/test/java/com/kbqa/eval/S4QualityReportTest` | 用 19 条 claim 事实集跑评估，生成报告与逐样本原始记录 |
| `eval/answer-quality-report.md` | 汇总 + 逐样本表 + 口径/限制 |
| `eval/answer-quality-raw.jsonl` | 每条样本的实际状态、reason、claim/引用计数、耗时 |
| `src/test/java/com/kbqa/kb/S4EndToEndFaultTest` | 真实校验器 + 服务编排：空答/超时/伪造引用/版本被替代 |

## 2. 结果（可复算）

```powershell
.\mvnw.cmd -B test
# Tests run: 403, Failures: 0, Errors: 0, Skipped: 13（LIVE-only 探针）
```

| 指标 | 值 |
|---|---|
| 样本数 | 19 |
| 状态一致率 | 1.0000 |
| claim 支持率 | 0.8333 |
| 无支持 claim 率（UCR） | 0.1667 |
| 引用有效率 | 0.8947 |
| 安全退出精确率 / 召回率 | 1.0000 / 1.0000 |
| P95 校验耗时 | 890 µs（预热后，进程内） |

解读：

- UCR 0.1667 来自故意构造的负例（`s4-hotel-003` 的“另行赔付全部住宿费”等），用于证明“引用相关但不支持”会被识别，而不是被平均掉。
- 引用有效率 0.8947 = 17/19：两条失败引用分别来自伪造 ChunkID 与旧版本，符合预期。
- 状态一致率 1.0 是规则与标注同源的结果，**不代表真实模型回答质量**；本报告不含真实模型输出，也不含 LLM Judge 分数。

## 3. 端到端故障安全（S4-AC-06）

| 故障 | 实际结果 |
|---|---|
| 模型空答 | `ERROR(GENERATION_FAILED)`，回答改为可读失败话术 |
| 网关超时/异常 | `ERROR(GENERATION_FAILED)`，不抛 500 给前端 |
| 伪造/已删除 ChunkID | `ERROR(INVALID_CITATION)`，回答替换为“未通过引用校验”，失败引用不进入已验证列表 |
| 版本被替代 | `ABSTAIN(VERSION_SUPERSEDED)`，引用不进入已验证列表，留档 `FAIL` |
| 正常命中 | `ANSWERED`，`messageId/answer/citations/confidence/conversationId` 全部保留 |

页面（`static/index.html`）对非 ANSWERED 显示状态横幅，不再把拒答/失败渲染成普通答案。

## 4. 关于“人工抽检”

- 本批只做 **AI 标注 + 规则复算 + 可复跑报告**；未做人工逐条抽检。
- 按项目规则，人工抽检属用户本人；未完成前报告与台账只写“AI 标注”，不写“已人工复核”。
- 因此 S4-AC-05 记为**部分覆盖**，不记 PASS。

## 5. S4 阶段判定（如实）

| 断言 | 判定 | 说明 |
|---|---|---|
| S4-AC-01 校验器与状态机 | PASS（自动证据） | 单测 + E2E；状态由确定性规则给出 |
| S4-AC-02 claim 边与原文定位 | 部分 | claim 边、数字/条件命中、失败边已具备；`charStart/charEnd` 依赖 chunk 定位字段，缺失为 null |
| S4-AC-03 安全退出分类 | 部分 | 8 类原因码中 WRONG_PREMISE/OUT_OF_SCOPE 未在运行路径自动识别 |
| S4-AC-04 冲突不合成 | PASS | 合成冲突材料 → `CONFLICT(MANUAL_REVIEW)` |
| S4-AC-05 质量闭环与抽检 | 部分 | 评分与回归完成；人工抽检未做 |
| S4-AC-06 E2E 兼容与故障安全 | PASS（自动证据） | 四类故障显式失败，旧字段保留 |

结论：S4 的**可自动化部分完成并留证**，阶段不宣称“全部通过”；两项部分覆盖需要人工抽检与语义前提识别补充。

## 6. 附注：评测产物重跑漂移

全量 `mvn test` 会重跑 S3 消融并刷新 `eval/retrieval-ablation-*` 与 `eval/baseline-s1-metrics-*`。
本次重跑出现：

- `hybrid-rerank` nDCG@5 0.9599 → 0.9596、Precision@5 0.2439 → 0.2423；
- 各阶段 P95 变化（机器负载不同）。

这与 ledger/S3 记录的“Rerank 跨运行抖动、暂不启用”一致。为保持已归档证据不被测试副作用覆盖，
重跑产物已 `git restore` 回已提交版本，未提交；本批只提交新增 S4-C 产物。
