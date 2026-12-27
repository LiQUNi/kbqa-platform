# S2-B/C 报告：索引恢复、活动版本切换、真实分数与缓存快照

对应 [CP-033](../../ledger.md#cp-033) / [CP-034](../../ledger.md#cp-034)。本报告是 S2 行为证据的主入口；实时成绩仍只写在 [ledger](../../ledger.md)。

## 1. 运行环境与可追溯性

| 项 | 值 |
|---|---|
| 代码 | 分支 `v1-s1-corpus-eval`；S2-A 基线 `d756b81`；本批改动见 `git diff`（已测源哈希见 [tested-source.sha256](tested-source.sha256)） |
| 数据库 | 隔离 MySQL 8.4.13（库 `kbqa_s2`，账号 `s2user@%`，`spring.jpa.hibernate.ddl-auto=create-drop`）；结构与约束见 [real-components.json](real-components.json) 的 `schema` |
| 向量库 | 隔离 Qdrant（127.0.0.1:52392，tmpfs 存储，无卷），collection `s2_kb_chunks` / 缓存 `s2_kb_cache` |
| 隔离方式 | 标签 `kbqa.s2.run`，容器名 `s2-<时间戳>-*`，`scripts/components.ps1` Create/Remove 均校验归属与挂载类型；不触碰既有容器/卷 |
| 模型调用 | 无 LIVE：网关为固定答案替身，embedding 为确定性 64 维替身（只证明一致性与链路，不证明语义质量） |
| 命令 | `mvnw -B test -Dtest=S2RealComponentsIT -Ds2.qdrant.port=… -Ds2.db.url=… -Ds2.evidence=…`（完整输出 [real-components-run.txt](real-components-run.txt)）；全量回归 `mvnw -B test`（[full-suite-summary.txt](full-suite-summary.txt)） |

## 2. 实现要点（对照 [冻结设计](../../stages/s2-version-consistency/design/document-version-state-machine.md)）

- 状态机：`UPLOADING/PARSING/EMBEDDING/INDEXED/FAILED/UNVERIFIED` 取代 `ready/parsing`；`ACTIVE` 改为 `kb_document.active_version_id` 指针 + `active_generation`。
- 三段式入库：意图事务（锁文档行、分配版本号、落 chunk、提交）→ 索引写入 + **计数/ID 集合核对** → CAS 激活（generation+1、镜像与 chunk 启用状态同步、旧向量清理、缓存失效）。
- 幂等：`kb_index_job` 持久任务表（`idempotency_key` 唯一 + `input_hash`），同键同输入返回同一结果，不同输入 409。
- 恢复：启动时 `VersionStateBackfill`（历史 `ready`→`UNVERIFIED`、唯一 active 回填指针）与 `IndexRecoveryRunner`（非终态 job 续跑，受“仍是最新版本 + CAS”双重约束）。
- 对账：`IndexReconciler` 输出 missing/orphan/duplicate/contentMismatch；只改派生投影；失败版本残留投影也纳入清理；`dryRun` 只读。
- 分数语义：`/search` 与 `/ask` 分列 `vectorScore`/`lexicalScore`/`scoreSource`，缺失为 null；`confidence` 附带 `confidenceBasis=retrieval-score-not-probability`；页面文案改为“检索命中：高（非答案概率）”。
- 缓存 scope：`space_id + model_id + prompt_key/prompt_version + kb_scope(活动版本+generation) + perm_scope(可见性+角色)`，全部等值匹配；上传/回滚主动清理；缓存异常一律 miss。

## 3. 验收判定（本阶段强制 ID）

| ID | 判定 | 证据（真实输入/期望/结果） |
|---|---|---|
| S2-AC-01 | **PASS** | `/search` 返回 `scoreSource=vector`、`vectorScore=0.5241…`、`lexicalScore=null`；`/ask` 返回 `confidenceBasis=retrieval-score-not-probability`、`scoreSource=vector`，引用带 `score`+`scoreSource`；UI 负例：`置信度：` 残留 0 处、`score*100` 百分号展示残留 0 处（[ui-labels.txt](ui-labels.txt)、[real-components.json](real-components.json) `S2-AC-01-scores`） |
| S2-AC-02 | **PASS** | 静默部分写入（只写 1/2 条）→ HTTP 503，版本 `FAILED`、`active=false`、活动版本仍为 V1；陈旧 CAS → 409 `SUPERSEDED: 期望 generation=1，当前=2`；3 并发上传 → 版本号 `[4,3,2,1]`、`activeCount=1`、`generation=4`，SQL 校验“同文档多 active”=0；MySQL 结构含 `uk_kb_document_version(document_id,version_no)`（同 JSON `schema`） |
| S2-AC-03 | **PASS** | 删除旧向量失败时旧版本仍残留 1 个 point，但检索只返回 V2（`searchVersionNos=[2]`）；撤权后 `/ask` 403、撤权前 200；DB 回落路径的“活动版本/唯一 active/INDEXED”复核由 `S2VersionStateMachineTest`、`KnowledgeBaseServiceTest` 覆盖 |
| S2-AC-04 | **PASS** | 崩溃恢复：job 停在 RUNNING、版本 `EMBEDDING`、索引 0 点 → `recover()` 后 `INDEXED`、generation 2、job 终态，二次恢复 0 次；回滚：目标索引缺失（0 点）→ 补齐为 1 点、generation=3、切后新写版本行保留；真实 MySQL 回填：历史 `ready` → 检索为空 → 回填指针+`UNVERIFIED` → 影子核对 dryRun 不写索引 → 应用后 `INDEXED` 且可检索 |
| S2-AC-05 | **PASS** | 删除 1 条有效向量 + 造 1 条孤儿：dryRun 报 `missing=1`、`spaceOrphans=[ghost-chunk]` 且索引点不变；应用后缺失重写、孤儿删除；二次运行 `missing=0`、`spaceOrphans=0`、索引点不增长；DB 有效 chunk 数不变（误清理=0）；失败版本残留投影被清理 |
| S2-AC-06 | **PASS** | 知识切换/回滚/角色变化后 `cacheScope` 指纹均变化（4 个不同 sha256）；“旧 scope 条目存在但新 scope miss”成立；Prompt 版本 2 与 1 互不命中；知识变更后旧 scope 条目被主动清理；缓存写入/查询抛异常时按 miss 处理；撤权后入口 403（缓存根本不参与） |

## 4. 回归与失败保留

- 全量 `mvnw -B test`：**319 项，0 失败 0 错误，12 条件跳过**（`SemanticCacheQdrantTest` 7、既有 probe 5）。`S2RealComponentsIT` 在默认运行中被类级条件整类排除（不计入通过），需显式传隔离端点运行，本次显式运行 **12/12 通过**。
- 修正过程如实记录：首轮真实组件运行有 2 处失败——① 并发测试里“同文档多 active”断言写反；② 孤儿删除按 point id 传了非 UUID 的 `chunk_id` 导致 503。前者改断言、后者改为按 payload `chunk_id` 过滤删除，之后全绿；失败未被隐藏，结论以最终代码与最终证据为准。
- 已知副作用（非本批引入）：`ProtocolBaselineRunTest` 每次运行会重写 `docs/.../eval/baseline-s1-metrics-*`。本轮已把这些文件恢复到 HEAD 后再提交，避免用 S2 代码哈希覆盖 S1 基线证据；该测试写入 `docs/` 的行为仍待独立修复。

## 5. 适用性与未覆盖（不记通过的部分）

1. **无 LIVE 模型**：语义质量、引用忠实度不在 S2 断言内；固定答案只验证链路与一致语义。
2. **确定性 embedding 替身**：召回质量与相似度绝对值不可用于对外结论。
3. **Redis**：本仓库的语义缓存落在 Qdrant（`SemanticCacheService` + 独立 collection），Redis 只承载 `/api/chat` 的会话记忆，因此 S2-AC-06 的缓存证据是 Qdrant + 权限 E2E；Redis 容器仅用于隔离环境完整性，未参与 KB 链路断言。
4. **并发范围**：同一 JVM + 真实 MySQL 行锁/CAS；未验证多实例部署下的锁竞争（未声明支持）。
5. **迁移脚本**：本轮结构由 `ddl-auto` 在隔离库生成，回填/影子核对/切后新写已演练；“生产库 ALTER 脚本 + 旧二进制兼容回滚”仍需单独脚本审阅，不在本阶段声称完成。
