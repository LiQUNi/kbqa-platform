# S2 检索正确性与版本一致性：实施计划

本文件定义未来执行步骤，不构成实施或提交授权。实际批次由 [ledger](../../ledger.md) 指定；从 [intent](intent.md) 和 [spec](spec.md) 读取范围/断言，不将本计划当业务事实。阶段内固定A→B→C，单批次进行；未通过前置不得改名越过。

## S2-A 协议与失败反例

前置：S1通过；D-03及涉及D-06的缓存/权限快照协议冻结；真实MySQL/Qdrant/Redis隔离环境明确。

入口/调用链：KnowledgeBaseController.upload/rollback/search → KnowledgeBaseService → Document/DocumentVersion/Chunk及Repository → VectorStore；KbQaService评分与Citation；SemanticCache/ModelGateway接口。

允许文件/交付：本命名空间design/document-version-state-machine.md、缓存契约及migration细化；现有版本/缓存相关测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：现有入库/回滚/检索/引用数据路径、索引对账和缓存协议增量；不引入Hybrid/Rerank、不重建整个应用。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先复现B02/B03/B04/B08反例；冻结状态迁移、版本号分配、job幂等、活动指针/CAS、请求快照和旧worker fencing，定义索引成功证据及恢复。

验收映射：[S2-AC-01](spec.md#s2-ac-01)、[S2-AC-02](spec.md#s2-ac-02)、[S2-AC-03](spec.md#s2-ac-03)、[S2-AC-04](spec.md#s2-ac-04)、[S2-AC-05](spec.md#s2-ac-05)、[S2-AC-06](spec.md#s2-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：设计反例与接口/状态表；此批只交付设计子断言，完整ID不得PASS。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：D-03/D-06关键协议未定不得进入数据/状态实现。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S2-B 索引恢复与活动版本切换

前置：S2-A验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KnowledgeBaseController.upload/rollback/search → KnowledgeBaseService → Document/DocumentVersion/Chunk及Repository → VectorStore；KbQaService评分与Citation；SemanticCache/ModelGateway接口。

允许文件/交付：KnowledgeBaseService、Document/DocumentVersion/Chunk及Repository；必要持久任务/迁移文件及对应集成测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：现有入库/回滚/检索/引用数据路径、索引对账和缓存协议增量；不引入Hybrid/Rerank、不重建整个应用。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先做并发上传、部分写、旧worker、重启失败测试；最小实现幂等索引和就绪验证、单活动切换/回滚、对账；在隔离环境演练回填和切后新写恢复。

验收映射：[S2-AC-02](spec.md#s2-ac-02)、[S2-AC-03](spec.md#s2-ac-03)、[S2-AC-04](spec.md#s2-ac-04)、[S2-AC-05](spec.md#s2-ac-05)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：真实MySQL/Qdrant故障注入、关系/hash核对及恢复报告。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：执行migration扩展→回填→影子核对→单写切换；保留旧ID与切后新写。回滚目标先完整索引再新generation激活；失败保留原活动版本。对账修复只操作owner确认派生投影，未知原件不补造。

停点：未验就绪/回滚不能接新检索策略或切在用实例。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S2-C 检索分数、缓存与端到端闭环

前置：S2-B验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KnowledgeBaseController.upload/rollback/search → KnowledgeBaseService → Document/DocumentVersion/Chunk及Repository → VectorStore；KbQaService评分与Citation；SemanticCache/ModelGateway接口。

允许文件/交付：KnowledgeBaseService.searchChunks、KbQaService、Citation/DTO兼容、SemanticCache/ModelGateway必要接口、static/index.html和对应测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：现有入库/回滚/检索/引用数据路径、索引对账和缓存协议增量；不引入Hybrid/Rerank、不重建整个应用。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先做旧向量残留、缓存版本错配、字符分数误标负例；统一候选及缓存上下文，所有回落和返回前重验；完整上传→切换→问答→引用→回滚与撤权回归。

验收映射：[S2-AC-01](spec.md#s2-ac-01)、[S2-AC-02](spec.md#s2-ac-02)、[S2-AC-03](spec.md#s2-ac-03)、[S2-AC-04](spec.md#s2-ac-04)、[S2-AC-05](spec.md#s2-ac-05)、[S2-AC-06](spec.md#s2-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：版本故障注入报告、缓存key/失效说明、对账报告与UI/接口证据。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：S2全部强制ID通过后停止，不在同批顺手增加BM25。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## 阶段收尾、提交与接续

C批对 S2-AC-01、S2-AC-02、S2-AC-03、S2-AC-04、S2-AC-05、S2-AC-06 全量复核，并执行受影响版本/权限/cache/引用回归和普通用户流程；真实基础设施、迁移恢复或LIVE证据若为必选不能用mock替代。纯报告/文档改动按AGENTS执行文档检查，不额外跑无关应用测试。

对照全部业务断言、允许文件、已测源/数据/配置和证据；满足门禁才登记READY_TO_COMMIT，获提交授权时逐文件暂存并核查staged diff/check/stat、提交、验证SHA与范围；未提交明确记录，不制造WIP。向ledger追加阶段完成/提交/交接检查点，同一停点事件可合并。下一阶段需要相应授权；不push/merge/deploy。

若任何子断言失败、跳过、来源/预算不清或恢复不安全，立即追加阻塞检查点，保留反例与实际工作区。调plan不能降低spec，不能把尚未完成的迁移/安全/人工复核藏到收尾后。
