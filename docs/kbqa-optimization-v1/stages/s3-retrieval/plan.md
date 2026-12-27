# S3 检索升级与消融实验：实施计划

本文件定义未来执行步骤，不构成实施或提交授权。实际批次由 [ledger](../../ledger.md) 指定；从 [intent](intent.md) 和 [spec](spec.md) 读取范围/断言，不将本计划当业务事实。阶段内固定A→B→C，单批次进行；未通过前置不得改名越过。

## S3-A 结构分块与词项通道

前置：S2通过，D-04设施/预算/收益门及S1评测协议冻结；S2安全和版本约束持续有效。

入口/调用链：KnowledgeBaseService.splitIntoChunks/searchChunks → 内部候选契约 → 可配置检索策略 → KbQaService context；现有EvalRunner按策略记录逐题轨迹。

允许文件/交付：KnowledgeBaseService切分/检索职责的最小拆分、Chunk增量字段/迁移、单一BM25适配及对应测试；design/retrieval-pipeline-v2.md。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：增量结构切分、可配置dense/bm25/hybrid、RRF、可选Cross-Encoder和rewrite；不改变业务政策，不引入多套重复搜索基础设施。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先以表格跨块/政策编号miss复现原行为；冻结D-04设施和预算；构建结构切分与词项候选，影子比较原文映射并保持dense可运行。

验收映射：[S3-AC-01](spec.md#s3-ac-01)、[S3-AC-02](spec.md#s3-ac-02)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：切分负例、原文映射、BM25真实组件结果。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：新投影未核对不能替换活动索引，不能同时引入多种搜索设施。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S3-B 融合与可选重排改写

前置：S3-A验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KnowledgeBaseService.splitIntoChunks/searchChunks → 内部候选契约 → 可配置检索策略 → KbQaService context；现有EvalRunner按策略记录逐题轨迹。

允许文件/交付：检索策略、RRF/Rerank适配、rewrite Prompt不可变版本、KbQaService最小接线及对应测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：增量结构切分、可配置dense/bm25/hybrid、RRF、可选Cross-Encoder和rewrite；不改变业务政策，不引入多套重复搜索基础设施。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先手算排名和near-miss/超时反例；实现有界融合/重排/rewrite，保留原query及全轨迹；只用Dev评估，按预登记实验一次改变一个变量；额外执行F组固定窗口对结构化切分对照，保持检索/模型不变，并保存qrels定位映射。

验收映射：[S3-AC-02](spec.md#s3-ac-02)、[S3-AC-03](spec.md#s3-ac-03)、[S3-AC-04](spec.md#s3-ac-04)、[S3-AC-05](spec.md#s3-ac-05)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：算法/条件保持回归、Dev逐项消融及故障降级。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：新索引先影子构建，不替换原件与历史Citation；对照新旧证据定位，切换检索策略可配置回退。重切分必须重新生成映射并核验qrels，不能更改Holdout事实答案迎合新分块。

停点：不读Holdout调Prompt/阈值，未满足预算保持增强关闭。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S3-C 最终对照与策略取舍

前置：S3-B验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KnowledgeBaseService.splitIntoChunks/searchChunks → 内部候选契约 → 可配置检索策略 → KbQaService context；现有EvalRunner按策略记录逐题轨迹。

允许文件/交付：EvalRunner/Report必要追踪、eval/retrieval-ablation-report.md、最终策略配置及受影响回归。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：增量结构切分、可配置dense/bm25/hybrid、RRF、可选Cross-Encoder和rewrite；不改变业务政策，不引入多套重复搜索基础设施。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：冻结候选/数据/代码/模型/预算后运行最终Holdout；核对质量、耗时、费用和版本/权限回归；不达门保留dense并写不采用决定，不把负结果藏起。

验收映射：[S3-AC-01](spec.md#s3-ac-01)、[S3-AC-02](spec.md#s3-ac-02)、[S3-AC-03](spec.md#s3-ac-03)、[S3-AC-04](spec.md#s3-ac-04)、[S3-AC-05](spec.md#s3-ac-05)、[S3-AC-06](spec.md#s3-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：同条件报告、采用/关闭决定、配置回退与用户流程。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：停止调优；Holdout暴露后若继续研究须换未见测试集。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## 阶段收尾、提交与接续

C批对 S3-AC-01、S3-AC-02、S3-AC-03、S3-AC-04、S3-AC-05、S3-AC-06 全量复核，并执行受影响版本/权限/cache/引用回归和普通用户流程；真实基础设施、迁移恢复或LIVE证据若为必选不能用mock替代。纯报告/文档改动按AGENTS执行文档检查，不额外跑无关应用测试。

对照全部业务断言、允许文件、已测源/数据/配置和证据；满足门禁才登记READY_TO_COMMIT，获提交授权时逐文件暂存并核查staged diff/check/stat、提交、验证SHA与范围；未提交明确记录，不制造WIP。向ledger追加阶段完成/提交/交接检查点，同一停点事件可合并。下一阶段需要相应授权；不push/merge/deploy。

若任何子断言失败、跳过、来源/预算不清或恢复不安全，立即追加阻塞检查点，保留反例与实际工作区。调plan不能降低spec，不能把尚未完成的迁移/安全/人工复核藏到收尾后。
