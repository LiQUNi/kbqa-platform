# 文档版本状态机、活动指针与缓存快照契约（D-03 / D-06 冻结）

对应 [CP-031](../../../ledger.md#cp-031)。本文件是 S2 的设计冻结：把 [spec](../spec.md) 要求的“活动版本、索引完整性、真实分数、缓存上下文”落成可实现的协议。它只冻结设计，不替代任何验收；实际成绩只写 [ledger](../../../ledger.md)。

## 1. 事实 owner 与不变量

| 事实 | owner | 派生/不允许 |
|---|---|---|
| 文档哪些版本存在、哪个版本活动、generation | MySQL（`kb_document`、`kb_document_version`、`kb_chunk`） | 向量索引、缓存、请求快照都不是 owner |
| 索引是否完整可用 | MySQL 的 `status=INDEXED` + 向量库命中核对 | 不能只凭 `add()` 未抛异常就宣告就绪 |
| 检索返回的分数 | 检索实现（向量分 or DB 词项分），逐字段标注来源 | 不把字符重合度写成向量相似度或答案概率 |
| 缓存可复用范围 | 服务端计算的 scope 指纹（知识版本/权限/Prompt/模型），随请求下发 | 缓存不能成为权限或版本事实来源 |

不变量（硬门）：

1. `status != INDEXED` 的版本永远不能成为活动版本，也不能进入检索候选。
2. 一个文档在任一时刻最多一个活动版本；活动指针与 `generation` 只能在 DB 事务内以 CAS 改变，且 `generation` 严格单调递增。
3. 任何检索、DB 回落、缓存、引用都要在返回前按 DB 活动版本 + 空间/文档归属 + 权限复核；复核不通过就丢弃该候选（返回空也不扩大到其他版本/空间）。
4. 缓存条目的 scope 与当前请求 scope 不完全一致即 miss；scope 变化不需要“删对缓存”，但会主动清一次。
5. 派生数据（向量、缓存）缺失或残留只影响可用性/性能，不能改变活动版本事实。

## 2. D-03：版本状态机

### 2.1 状态

`kb_document_version.status`（沿用列 `parse_status`，值改为大写枚举；迁移把历史值映射为 `UNVERIFIED`）：

| 状态 | 含义 | 允许的下一状态 |
|---|---|---|
| `UPLOADING` | 已登记版本与 job，尚未解析出 chunk | `PARSING`、`FAILED` |
| `PARSING` | 文本已解析，chunk 正在落库 | `EMBEDDING`、`FAILED` |
| `EMBEDDING` | chunk 已提交，向量写入/校验进行中 | `INDEXED`、`FAILED` |
| `INDEXED` | 向量写入并通过计数/ID 校验，可被激活或作为回滚目标 | （回滚不改状态；仅在隔离时人工转 `FAILED`） |
| `FAILED` | 本次索引失败或被更新 generation 淘汰；不参与检索 | （重新上传生成新版本） |
| `UNVERIFIED` | 迁移得到的历史 `ready` 版本，尚无向量核对证据 | `INDEXED`（核对通过）、`FAILED`（核对失败且不修复） |

`ACTIVE` 不是状态，是 `kb_document.active_version_id` 指针；回滚是动作，不是状态（记录 `rollback_from_version` 与新的 `generation`）。

### 2.2 字段（新增/复用）

| 表 | 字段 | 说明 |
|---|---|---|
| `kb_document` | `active_version_id` | 活动版本指针（可空；空=没有可用活动版本，检索按空结果处理） |
| `kb_document` | `active_generation` | 单调递增计数，默认 0；每次成功切换 +1 |
| `kb_document_version` | `status`（列 `parse_status`） | 上表状态 |
| `kb_document_version` | `generation` | 该版本被激活时的 generation 快照（未激活为 0） |
| `kb_document_version` | `index_hash` | chunk 集合的内容指纹：`sha256(按 chunkIndex 排序的 "chunkId:sha256(content)" 拼接)` |
| `kb_document_version` | `index_job_id` | 产生该版本的 job |
| `kb_document_version` | `activated_at` | 最近一次激活时间 |
| `kb_chunk` | `enabled` | 保留：与活动指针一致时才为 true；只作为镜像，不单独作为事实 |

`kb_index_job`（新表，持久任务；不引入消息中间件）：

| 字段 | 说明 |
|---|---|
| `id` | UUID 主键 |
| `document_id` / `space_id` / `version_id` | 归属 |
| `idempotency_key` | 客户端幂等键，唯一（可空；空=不参与幂等） |
| `input_hash` | `sha256(filename + "\n" + contentType + "\n" + fileBytes)` |
| `status` | `PENDING` / `RUNNING` / `SUCCEEDED` / `FAILED` |
| `attempts` / `last_error` | 有界重试与机器可读失败原因 |
| `created_at` / `updated_at` / `finished_at` | 观测与恢复判据 |

### 2.3 事务边界

`upload` 拆成三段，任一段失败都不牺牲旧活动版本：

1. **意图事务（DB）**：锁文档行（`SELECT ... FOR UPDATE`）→ 分配 `version_no = max+1` → 落 `UPLOADING`→`PARSING` chunk → 置 `EMBEDDING` 并提交。提交后即使进程退出，chunk 与版本都在，可续跑。
2. **外部写 + 校验（无 DB 事务）**：按稳定 ID `upsert` 向量（幂等），然后核对“DB chunk ID 集合 == 索引内该版本 ID 集合”（Qdrant：`count(filter)` + `retrieve(ids)`；内存实现：快照过滤）。
3. **激活事务（DB，CAS）**：`generation` 未变且版本仍是该文档最新版本时才激活；写 `active_version_id`/`active_generation`、版本 `generation`/`activated_at`、其他版本 `active=false` 与其 chunk `enabled=false`、目标 chunk `enabled=true`；同步清理该空间的语义缓存（派生，失败只告警）。

第 2 段失败：job 与版本置 `FAILED`（独立事务），旧活动版本不变，HTTP 返回 503（可重试）或 409（不可重试的冲突）。

### 2.4 幂等与并发

- 相同 `idempotencyKey` + 相同 `input_hash`：返回同一 job/版本的结果，不新增版本（重复提交不放大副作用）。
- 相同 `idempotencyKey` + 不同 `input_hash`：409，不改任何数据。
- 同一文档并发上传：意图事务的文档行锁串行化，`version_no` 由 `max+1` 在锁内分配，`uk_kb_document_version(document_id, version_no)` 兜底；结果必须是合法唯一版本序列 + 单一活动指针。
- 旧 worker / CAS 失败：激活前重新读取 `active_generation`，不等于自己记录的期望值即放弃（版本保持 `FAILED`，`last_error=SUPERSEDED:` + 实际 generation），绝不覆盖更新的 generation。

### 2.5 回滚

`rollbackToVersion(documentId, targetVersionNo)`：

1. 锁文档行；目标必须存在、`status=INDEXED`、`space/document/version` 归属一致、chunk 数与 `chunk_count` 一致、内容非空。
2. 核对索引内目标版本 ID 集合；缺失/多余则**先补齐**（幂等 upsert 缺失项）并再次核对；仍不一致 → 409，保持当前活动版本。
3. CAS 激活（`generation+1`），写 `rollback_from_version` 为切换前版本号；切后新写（上传产生的更新版本）保留不动。
4. 目标已是活动版本且 chunk/索引完整时直接返回，不做无意义重写。

### 2.6 崩溃恢复

启动时两段（顺序固定）：

1. **回填（`VersionStateBackfill`）**：把历史小写 `ready/parsing/failed` 映射为 `UNVERIFIED/FAILED/FAILED`；对 `active_version_id IS NULL` 且“恰好一个 `active=true` 且归属一致的版本”回填指针与 `generation=1`；0 个或多个活动版本只记录异常，不猜、不删。
2. **恢复（`IndexRecoveryRunner`）**：扫描非终态 job：`PENDING`/`RUNNING` 且版本存在 → 重新执行第 2、3 段（幂等）；版本不存在（意图事务未提交）→ job 置 `FAILED`（`last_error=INTERRUPTED_BEFORE_INTENT_COMMIT`）。恢复同样受 CAS/fencing 约束，不会重复激活（已激活即幂等返回）。

### 2.7 对账

`IndexReconciler.reconcile(spaceId, dryRun)`（管理入口，见 §4）：

- 输入：该空间所有 `INDEXED`/`UNVERIFIED` 版本及其 DB chunk 集合。
- 差集：`missing`（DB 有、索引无）、`orphan`（索引有、DB 无或版本已非活动且超过保留窗口外的残留）、`duplicate`（同 ID 多写入）、`contentMismatch`（`index_hash` 与按 DB 内容重算不符）。
- 修复只做派生投影：`missing` 幂等重写；`orphan` 按稳定 ID 删除（仅限 DB 已确认不属于任何有效版本的 ID）；`UNVERIFIED` 且核对通过 → `INDEXED`。
- 重复运行不产生新的重复投影（upsert + 按 ID 删除）；报告包含每次运行的时间、输入版本、差集、已修复项与**未修复项及原因**；未知原件不补造。

## 3. D-06：缓存与权限快照

### 3.1 缓存条目 scope

缓存 key/过滤维度（全部等值匹配，缺一即 miss）：

| 维度 | 来源 | 变化后效果 |
|---|---|---|
| `space_id` | 请求 | 跨空间隔离（越权，不是体验） |
| `model_id` | 路由结果 | 换模型不复用旧答案 |
| `prompt_key` + `prompt_version` | `PromptTemplateService` 渲染结果 | 改 Prompt 后自然 miss |
| `kb_scope` | 该空间所有活动版本的 `documentId:versionId:generation` 排序后 sha256 | 上传/切换/回滚/删除后自然 miss |
| `perm_scope` | 请求者的访问级别（`public`/`member:<role>`/`admin`）+ 空间可见性 | 角色变化（含撤权前降级）后自然 miss |

`perm_scope` 不是授权判断本身：授权仍在入口（`PermissionService`）与返回前复核；缓存只是把“同一请求上下文”限定住。

### 3.2 线性化点

- **撤权**：`canRead` 在入口与返回前各判一次；撤权后立刻 403，缓存未被查询也就无从泄漏。角色从 `writer/admin` 降为 `reader`、或 `public` 空间成员被标 `denied` 时，`perm_scope` 变化 → miss。
- **知识切换/回滚**：激活事务提交后 `generation` 变化 → `kb_scope` 变化 → miss；同时主动 `evictSpace`（尽力而为）。
- **缓存不可用**：`SemanticCache.lookup` 异常/连接失败一律按 miss，走受校验的实时路径；没有可信 scope（`kb_scope` 计算失败、权限不可判定）时也按 miss，不写缓存。

### 3.3 不做的事

- 不放宽 `public`/`denied` 语义、不新增“缓存命中即视为有权限”。
- 不引入事件总线/outbox；恢复用持久 job 表 + 启动扫描。
- 不在本阶段引入 Hybrid/Rerank 或改向量模型。

## 4. HTTP / DTO 兼容

| 变更 | 契约 |
|---|---|
| `POST /api/kb/spaces/{spaceId}/documents` 增加可选表单字段 `jobId` | 幂等键；重复同输入返回同一结果（200），不同输入 409；未提供时行为等同旧接口 |
| 同上响应增加 `versionId`、`status`、`jobId` | 新增字段，旧字段保留 |
| `GET /api/kb/documents/{documentId}/versions` 的 `parseStatus` 取值改为新枚举 | 旧值的 `ready` 迁移为 `UNVERIFIED`，前端按“未核验”展示 |
| `GET /api/kb/spaces/{spaceId}/search` 每项增加 `score`、`scoreSource`、`vectorScore`、`lexicalScore` | `scoreSource ∈ {vector, database}`；缺失为 `null`，不填 0 |
| `POST /api/kb/spaces/{spaceId}/ask` 响应保留 `confidence`/`topScore`，新增 `scoreSource`、`retrievalScore`、`confidenceBasis` | `confidenceBasis="keyword-overlap-not-probability"`；`confidence` 只表示关键词重合度分级 |
| `POST /api/kb/spaces/{spaceId}/reconcile`（仅空间 admin，`dryRun` 默认 true） | 返回 §2.7 报告；`dryRun=false` 才执行派生投影修复 |
| 错误码 | 索引失败 503（可重试）、幂等冲突/目标不完整/CAS 失败 409、无权限 403、参数 400 |

## 5. 迁移清单（S2-B 执行）

1. 扩展：`kb_document.active_version_id/active_generation`、`kb_document_version.status/generation/index_hash/index_job_id/activated_at`、新表 `kb_index_job`（JPA `ddl-auto=update` 在隔离环境生成；真实环境脚本另行审阅）。
2. 回填：`VersionStateBackfill`（§2.6）。历史 `ready` 一律 `UNVERIFIED`，不直接当 `INDEXED`。
3. 影子核对：`IndexReconciler` 先 `dryRun`，比对 DB chunk 与索引 ID 集合、内容指纹，输出差集。
4. 单写切换：新代码是唯一写入方（`KnowledgeBaseService` + `IndexJobService`）；旧 worker 无回写路径；切后新写保留。
5. 回退：结构回退须证明旧二进制可读新列（新增列均可空/有默认）；不做仅恢复旧备份覆盖切后新写的操作。

## 6. 待后续阶段

- S4/S6：答案失败语义（KI-08）与 citation precision/faithfulness 的人工口径。
- S5：更细的权限 epoch 与会话归属（本文件只冻结 `perm_scope` 维度）。
- D-04：BM25/混合检索选型；本文件不预设。
