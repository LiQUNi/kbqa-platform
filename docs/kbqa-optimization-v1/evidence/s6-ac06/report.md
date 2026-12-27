# S6-D（补齐 S6-AC-06）：主备模型固定数据 LIVE 质量与成本对比

对应 [S6 spec](../../stages/s6-model-governance/spec.md) S6-AC-06 与 [S6 plan](../../stages/s6-model-governance/plan.md)。状态以 [ledger CP-066](../../ledger.md#cp-066) 为准。

## 1. 授权与边界

- 用户 2026-12-28 授权原文：“授权真实答案质量数据集或 LIVE 预算，用于补齐 S6-AC-06 的降级质量/引用；之后进入 S7，S7完整完成后自动进入 S8,注意”。
- 同日 AskUserQuestion 明确：
  1. **新增 LIVE 预算 5.00 元**（旧账累计 13.505881 元 / 旧上限 15 元不复用不混入；本批次只用于 S6-AC-06，剩余额度可留 S7 小样本）；
  2. 固定对比数据：`docs/kbqa-optimization-v1/data/eval/dev.jsonl` 按空间分层抽 30 题，主/备各答一次；
  3. S4 缺口本轮只补可代码修复项，人工抽检由用户本人确认。
- 调用范围：仅已配置的 DeepSeek 兼容端点（`https://api.deepseek.com`），主 `deepseek-v4-pro`、备 `deepseek-v4-flash`；未调用未知供应商，未打印/落盘凭据值。

## 2. 固定数据与配置

| 项 | 值 |
|---|---|
| 数据集 | `docs/kbqa-optimization-v1/data/eval/dev.jsonl`（已冻结 dev 划分） |
| 抽样 | 按 `spaceKey` 分层、固定 seed `20261228` 打乱后轮询取 30 题，再按 id 排序；28 可答 + 2 不可答（`rel-012` 历史版本、`qc-008` 语料外） |
| 样本 id | 见 [sample.json](sample.json) |
| 检索 | `chunking=legacy`、`retrieval.mode=hybrid`、topK 5 |
| 存储 | 测试上下文 H2 + InMemoryVectorStore（每轮重新 seeded；非生产 MySQL/Qdrant/Redis） |
| Prompt | `prompt-store-enabled=false`，代码内置 `kb_qa_plain` 模板 |
| 模型路由 | 运行期 `ModelRouteService.update("kb_qa", model, "")` 分别切到主/备模型 |
| 生成参数 | `temperature=0`、`max-tokens=768` |
| 权限 | 评测用户在每轮临时空间上显式授 `reader`（走 `CitationValidator` L2 权限校验） |
| 单价口径 | 2026-12-28 官方定价页高峰/miss 保守价：`deepseek-v4-pro` 输入 9 元/百万、输出 27 元/百万；`deepseek-v4-flash` 输入 2 元/百万、输出 8 元/百万；微元/百万 token 写入 `application.yml` 的 `agent.gateway.pricing.models` |
| 复跑命令 | `.\mvnw.cmd -B "-Dtest=S6DegradeQualityLiveTest" "-Ds6.live=true" test`（无 `-Ds6.live=true` 时该项自动跳过，不产生调用） |

说明：D-07 冻结时 LIVE 预算为 0 元；本轮按用户授权在 [D-07 §12](../../stages/s6-model-governance/design/model-gateway-policy.md) 追加预算变更登记，不改写冻结历史。单请求 0.20 元上限未变，本轮单题最高实测 27 423 微元（0.027423 元）。

## 3. 预算与真实花费

新批准预算 5.00 元（5 000 000 微元），代码安全停止线 4.50 元（4 500 000 微元），每次调用前按最坏单价检查，达到即停。

| 运行 | 目的 | 结果 | 微元 | 元 |
|---|---|---|---|---:|---:|
| 诊断 1 | 单价表未加载，断言拦截 | 0 次调用 | 0 | 0.000000 |
| 诊断 2 | 权限角色误用 `member`（非法角色），4 次调用均 ERROR/PERMISSION_DENIED | 未计质量 | 25 521 | 0.025521 |
| 冒烟 | 修正为 `reader`，样本 2 题（`hb-005`、`mbr-009`） | 2/2 均 ANSWERED | 26 410 | 0.026410 |
| 正式 | 30 题 × 主备各一次（60 次模型调用） | 见 §4 | 603 660 | 0.603660 |
| **合计（本轮新增预算）** | | | **655 591** | **0.655591** |

- 正式轮：主模型 507 384 微元 + 备用 96 276 微元 = 603 660 微元，与 `summary.json.budget.spentMicros` 一致；未触及安全停止线，费用全部来自 `llm_usage_record.costMicros` 且 `cost_unknown=false`。
- 诊断/冒烟轮为真实付费调用，已如实计入本轮总花费（终端 `[S6-AC06] totalSpentMicros` 输出；诊断 2 未落盘 artifact）。
- 旧账 13.505881 元 / 旧上限 15 元与本轮新增 5.00 元分开记账；如按合计口径为 14.161472 元（仅陈述，不改变旧账上限）。剩余新增额度约 4.34 元，未自动使用。

## 4. 对比结果（正式轮，30 题）

数据来源：[summary.json](summary.json)、[cases-primary.jsonl](cases-primary.jsonl)、[cases-fallback.jsonl](cases-fallback.jsonl)、[live-run.txt](live-run.txt)。

| 指标 | 主 `deepseek-v4-pro` | 备 `deepseek-v4-flash` |
|---|---:|---:|
| 可答题数 | 28 | 28 |
| 状态 ANSWERED 的可答题 | 22 | 23 |
| 可答成功率（ANSWERED/可答） | 0.7857 | 0.8214 |
| 不可答题数 | 2 | 2 |
| 正确拒答（状态 ABSTAIN/CLARIFY） | 0 | 0 |
| 正确拒答（答案文本含“未找到/未提及”） | 2（人工核对原文） | 2（人工核对原文） |
| 引用总数（全部经 L0–L2 校验） | 102 | 102 |
| 出现 INVALID_CITATION 的案例 | 0 | 0 |
| claim 支持率（SUPPORTED/claims） | 22/29 = 0.7586 | 23/30 = 0.7667 |
| 参考事实平均覆盖（可答 28 题，确定性启发式） | 0.9464 | 0.9643 |
| 禁止事实违规（字面包含 + 否定前瞻） | 0 | 0 |
| Prompt tokens | 34 032 | 32 442 |
| Completion tokens | 7 448 | 3 924 |
| 总 tokens | 41 480 | 36 366 |
| 费用（微元） | 507 384 | 96 276 |
| 费用（元） | 0.507384 | 0.096276 |
| 端到端 P95（本地含检索/模型，非正式性能基线） | 9 946 ms | 1 778 ms |

- 备用/主费用比 ≈ 0.190（约为主模型 1/5.3）；备用 P95 更低，但 D-08 未冻结，**本 P95 不作为对外性能数字**。
- S4/S5 门：两模型走同一 `KbQaService` → 检索 → Prompt → 网关 → 引用校验（L0–L2）→ claim/信任评估链路；备用未绕过拒答/冲突/引用校验，禁止事实 0 违规，输出引用均有效；未发现突破 S4/S5 门。
- 启发式局限：参考事实覆盖按数字必须出现 + 二元组阈值（有数字 0.5 / 无数字 0.6）；禁止事实只做字面包含并排除紧邻否定前缀（如“不可以上传到公共网盘”不误报），不识别同义改写；claim 支持来自既有确定性评估器，不冒充人工语义评审。

### 4.1 案例差异与异常（如实登记）

- 双侧均非 ANSWERED 的案例：`rel-015`（`ERROR/GENERATION_FAILED`，两侧 completion tokens 均为 768，疑似触顶 `max-tokens=768`，待后续排查网关/生成异常处理）、`htl-001`（`ABSTAIN/UNSUPPORTED_CLAIM`）、`inv-006` 与 `trav-009`（`CONFLICT/MANUAL_REVIEW`）。
- 仅主模型非 ANSWERED：`hb-005`（主 `CLARIFY/MISSING_CONDITION`，备 `ANSWERED`；两侧答案原文均正确表达“不可以上传到公共网盘”）、`htl-013`（主 `ABSTAIN/UNSUPPORTED_CLAIM`，备 `CONFLICT/MANUAL_REVIEW`）。属 claim 切分/状态判定差异，备用并未输出错误事实。
- 不可答题 `rel-012`、`qc-008`：两侧答案文本均明确写“知识库中未找到……未提及…”，但状态机标记为 `ANSWERED`（claims 0/0 或 1/1，引用有效），导致按状态口径正确拒答 0/2。这是 S4 拒答/状态识别对“知识库中未找到 + 说明”变体的漏判，本批次不顺手改 S4 规则，登记为残余缺陷，不以文本口径替代状态口径宣称拒答达标。
- 诊断 2 曾因测试脚本使用非法角色 `member` 导致所有引用 L2 校验 PERMISSION_DENIED；已改为合法角色 `reader` 后冒烟/正式通过，说明服务端权限校验实际生效（非绕过）。

## 5. 采用决定（S6-AC-06）

1. **维持现有主备策略**：`kb_qa` 主 `deepseek-v4-pro`，备 `deepseek-v4-flash` 仅在可跨模型恢复错误时启用；不把备用提升为默认主模型，不扩大 LIVE 预算。
2. **降级可用性结论**：在本轮固定 30 题样本上，备用的可答成功率、引用有效性、参考事实覆盖与 claim 支持率与主模型处于同一水平（差距 ≤ 1 题，且差异来自状态/claim 判定而非事实错误），费用约为主模型 1/5、端到端 P95 更低；未发现低成本方案突破 S4/S5 门。
3. **严格限定**：样本 30 题、启发式评分、无显著性检验/人工语义评审，不宣称“质量提升”或“与主模型统计等价”；LIVE 结论只基于本轮真实调用，不外推到生产 MySQL/Qdrant/Redis 或未授权供应商。
4. **不启用缓存**：S6-AC-04 维持关闭路径，不因本轮结果启用语义缓存。

## 6. 回归与产物

- 全量回归（无 LIVE 调用，`S6DegradeQualityLiveTest` 自动跳过）：**465 项，0 失败，0 错误，14 跳过**（跳过均为 LIVE-only 条件测试，不记通过），见 [full-suite.txt](full-suite.txt)；`eval/**` 重写产物已用显式文件列表恢复，零改动。
- 产物清单：`sample.json`、`cases-primary.jsonl`、`cases-fallback.jsonl`、`summary.json`、`live-run.txt`、`smoke-summary.json`、`full-suite.txt`、本报告。冒烟汇总 `smoke-summary.json` 为 2 题诊断样本，仅作过程记录，不参与 §4 正式对比。
- 代码/配置变更：`src/test/java/com/kbqa/eval/S6DegradeQualityLiveTest.java`（`-Ds6.live=true` 门控）、`src/main/resources/application.yml`（新增路由模型官方单价，未知单价仍记 `cost_unknown=true` 不写 0）、D-07 §12 变更登记。

## 7. 残余风险与后续

- `rel-015` 在 `max-tokens=768` 下两侧均生成失败，绝对成功率被同等压低；后续如需正式质量基线，应另行冻结生成参数并复测。
- 不可答题状态漏判（`rel-012`、`qc-008`）与 `hb-005` 过度 CLARIFY 属 S4 信任层可改进项，未在本批修改，登记待后续评估是否修复。
- 质量指标为确定性启发式，非人工评审；不得当作语义正确率或答案概率。
- 本轮 LIVE 使用测试上下文（H2 + 内存向量库 + 内置单模板），Prompt 版本未落库；生产配置（MySQL/Qdrant/Redis、Prompt 库）下的降级质量未在本轮测量。
- 新增预算余额约 4.34 元未使用；S7 如需 LIVE 小样本必须重新核对账目并在 5 元额度内，且需先冻结 D-08。
