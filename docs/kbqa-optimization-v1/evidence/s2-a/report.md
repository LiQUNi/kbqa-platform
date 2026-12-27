# S2-A 报告：协议冻结与失败反例（真实 MySQL + Qdrant）

对应 [CP-031](../../ledger.md#cp-031)。本报告只交付 S2-A 的设计子断言与失败反例；S2-AC-01~06 均未在本批记 PASS。设计冻结见 [document-version-state-machine](../../stages/s2-version-consistency/design/document-version-state-machine.md)。

## 1. 环境与归属

| 项 | 值 |
|---|---|
| 源码 | 分支 `v1-s1-corpus-eval`，HEAD `34ca87782e11e950604b5fd612bc77db101e1b90`（`git archive HEAD` 导出到项目外运行目录，不含 .env） |
| 运行目录 | `D:/CodexData/kbqa-runs/s2-a-20261227-201000/tree`（探针源码另存于 `stages/s2-version-consistency/probe/`） |
| 隔离资源 | 标签 `kbqa.s2.run=s2-20261227-200120`：MySQL 8.4（`sha256:32e5836c…`，127.0.0.1:52390）、Qdrant（`sha256:688a2aad…`，gRPC 52392）、Redis 7（`sha256:7f7d30b7…`，52393）；tmpfs 存储、无卷 |
| 凭据 | 仅合成：`s2user / s2-synthetic-db`、库 `kbqa_s2`；脚手架见 `scripts/components.ps1`（Create/Remove 都校验标签与 ID） |
| 归属证据 | [resources.json](environment/resources.json)、[running.json](environment/running.json)；首轮（端口未发布）已按 ID 清理，见 [first-attempt-cleanup.json](environment/first-attempt-cleanup.json) |
| 运行 | `mvnw -B test -Dtest=S2CounterexampleProbeTest`（JDK 21.0.11，Maven 3.9.16）；7 场景全部执行，0 失败 0 跳过 |
| 模型/embedding | 无 LIVE 调用：网关被替换为固定答案，embedding 用确定性 64 维替身；只证明链路与一致性，不证明语义质量 |

## 2. 反例观察（对 HEAD 源码）

原始数据：[counterexamples-before.json](counterexamples/counterexamples-before.json)。

| 场景 | 输入 | 期望 | 实际观察 | 结论 |
|---|---|---|---|---|
| B02 索引抛错 | V1 已就绪后上传 V2，`add()` 抛错 | 不出现新的活动版本 | HTTP 503；事务整体回滚，仅剩 V1（active/ready，索引点=1） | 该路径已被 CP-011 修复，本场景**未**复现“失败版本激活” |
| **B02b 静默部分写入** | V2 产生 3 个 chunk，`add()` 只写入第 1 个后正常返回 | 计数/ID 校验不通过 → 不得激活 | 无异常、`status=ready`、`active=true`、`chunkCount=3` 但索引点=1；检索仅能命中 1/3 | **缺陷复现**：就绪判定只看“没抛异常”，没有计数/ID 校验（对应 S2-AC-02 的核心断言） |
| B03 部分写入丢确认 | V2 写入成功后抛错 | 孤儿向量不可服务 | HTTP 503；最新版本行随事务回滚，`orphanPointsOfNewestVersion=1`、`newestVersionChunksInDb=1`（向量按版本过滤后仍存在） | 孤儿向量未进入检索（DB 复核生效），但**无对账报告**能发现并清理它（S2-AC-05） |
| B03 删除失败 + 旧向量残留 | V2 覆盖 V1，`delete(version)` 抛错 | 旧版本不得进入最终上下文 | 旧版本索引点仍=1，但 `searchVersions=[2]`，`oldVersionLeakedInSearch=false` | DB 活动版本复核生效（CP-011）；残留缺少可观测的对账闭环（S2-AC-03/05） |
| B03 回滚目标索引缺失 | 手工删除 V1 索引，`add()` 抛错后回滚 V1 | 先补齐、失败保持原活动版本 | 回滚返回 503，活动版本仍为 V2，`targetPointsAfterFailedRepair=0`；放开故障后再次回滚成功，目标点=1 | 补齐行为存在且失败安全，但**缺“先核对再用”的显式证据与 generation 语义**（S2-AC-04） |
| B04 分数语义 | 检索与问答 HTTP | 向量分/词项分分列、`scoreSource` 可追踪 | `/search` 响应键为 `chunkId…pageNumber`，**没有任何分数字段**；`/ask` 仅 `confidence`+`topScore`，`topScore=0.4564…` 恰为词项重合度，引用 `score` 同值；无 `scoreSource` | **缺陷复现**：分数不可追踪，`confidence` 无校准依据（S2-AC-01） |
| B08 缓存 scope | 写入答案 → 上传新版本 → 同一问题再查 | 知识版本变化后不得命中 | 切换前 hit=true；切换后 hit=true 且返回“旧知识下的答案”；缓存 payload 键只有 `space_id/model_id/prompt_key/prompt_version/answer/cache_key/expires_at/distance`；`lookup(spaceId, question, modelId)` 无知识版本/权限入参 | **缺陷复现**：缓存上下文不含知识版本与权限（S2-AC-06 / D-06） |

## 3. 由反例推出的实现要求（S2-B/C 的验收对象）

1. 就绪=可激活必须有**计数与 ID 集合核对**（DB chunk 集合 == 索引集合），并在核对通过后才允许切活动指针；仅“未抛异常”不算通过。
2. 活动指针、`generation`、旧 worker fencing 要显式化，使“索引完成后才切换”和“旧执行者不能覆盖新 generation”可被并发/故障测试直接观察。
3. 需要持久 job 与启动恢复：崩溃点位于外部写前后时，行为必须可机器判定（续跑或明确 FAILED），不能停在“无记录的中间态”。
4. 需要可重复运行的对账：能发现 missing/orphan/duplicate/contentMismatch，修复只作用于派生投影，且二次运行不产生新重复。
5. 检索与问答 DTO 必须分列 `vectorScore`/`lexicalScore`/`scoreSource`；缺失为 null；`confidence` 明确标为关键词重合度分级，UI 同步改文案。
6. 缓存 key/过滤必须加入知识 scope（活动版本+generation）与权限 scope，并在切换/回滚/成员变更后失效；缓存不可用时走受校验实时路径。

## 4. 未覆盖与限制

- 本轮用确定性替身 embedding，不能据此判断语义召回质量；S2 不涉及质量收益。
- 未做进程崩溃演练（S2-B 补），未做并发上传（S2-B 补真实 MySQL 并发）。
- 首轮资源创建因 `--internal` 网络导致端口未发布，已按 ID 清理并重建；该过程保留为环境证据，不记业务结果。
- S2-AC-01~06 本批全部保持未通过；本批只冻结协议并复现反例。
