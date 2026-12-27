# S0 源码审计与可复现基线：实施计划

本文件定义未来执行步骤，不构成实施或提交授权。实际批次由 [ledger](../../ledger.md) 指定；从 [intent](intent.md) 和 [spec](spec.md) 读取范围/断言，不将本计划当业务事实。阶段内固定A→B→C，单批次进行；未通过前置不得改名越过。

## S0-A 固定现场与调用链

前置：用户明确授权S0；测试环境归属、LIVE预算及D-08基线测量协议先明确。

入口/调用链：KnowledgeBaseController上传/rollback/search → KnowledgeBaseService → JPA/VectorStore；KbQaController.ask → KbQaService → ModelGateway；EvalRunner及静态UI。

允许文件/交付：只读源码；新增本命名空间内architecture/current-architecture.md、testing/test-inventory.md草稿及基线运行说明。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：只读实现盘点、获准隔离测试与原系统评测；不修复业务代码、不改期望答案、不迁移在用数据。紧急缺陷另列最小修复授权。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先以空白环境说明尝试重建所需条件，暴露遗漏；盘点真实DDL/入口/已有CI和脚本副作用，列出权限与外部调用反例；只设计运行隔离，不启动在用compose。

验收映射：[S0-AC-01](spec.md#s0-ac-01)、[S0-AC-02](spec.md#s0-ac-02)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：Git快照摘要、调用链锚点、DDL与组件待核验清单。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：隔离/LIVE授权不足时只完成盘点并登记BLOCKED，不执行依赖运行。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S0-B 隔离运行原行为

前置：S0-A验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KnowledgeBaseController上传/rollback/search → KnowledgeBaseService → JPA/VectorStore；KbQaController.ask → KbQaService → ModelGateway；EvalRunner及静态UI。

允许文件/交付：本命名空间证据、可审阅测试运行配置；不改业务类与现有评测期望。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：只读实现盘点、获准隔离测试与原系统评测；不修复业务代码、不改期望答案、不迁移在用数据。紧急缺陷另列最小修复授权。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先证明测试资源和凭据归属；按测试层复跑现有测试，审查EvalRunner播种后在隔离库运行原行为，对错误/跳过逐项归因；冻结数据、配置和成本采样。

验收映射：[S0-AC-03](spec.md#s0-ac-03)、[S0-AC-04](spec.md#s0-ac-04)、[S0-AC-05](spec.md#s0-ac-05)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：实际命令/退出码、测试汇总、原始逐题结果、资源与费用来源。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：不切换数据owner。测试前快照，测试数据仅在独立资源生成；现有库不写。发现旧评测脚本会stash、污染库或真实调用时改用可审阅隔离运行方式，不直接执行旧建议。

停点：未复现或跳过必选项不能宣布S0通过，禁止用历史报告填空。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S0-C 审计报告与接续

前置：S0-B验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KnowledgeBaseController上传/rollback/search → KnowledgeBaseService → JPA/VectorStore；KbQaController.ask → KbQaService → ModelGateway；EvalRunner及静态UI。

允许文件/交付：architecture/current-architecture.md、testing/test-inventory.md、eval/baseline-report.md、known-issues.md和运行说明，均置于本命名空间。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：只读实现盘点、获准隔离测试与原系统评测；不修复业务代码、不改期望答案、不迁移在用数据。紧急缺陷另列最小修复授权。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：重放关键样本与失败反例，核对指标分母/源码哈希；排序风险与下一阶段依赖，生成可复用脱敏报告，保留完整未完成项。

验收映射：[S0-AC-01](spec.md#s0-ac-01)、[S0-AC-02](spec.md#s0-ac-02)、[S0-AC-03](spec.md#s0-ac-03)、[S0-AC-04](spec.md#s0-ac-04)、[S0-AC-05](spec.md#s0-ac-05)、[S0-AC-06](spec.md#s0-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：正式Baseline、风险清单、第二次重现记录及阶段验收索引。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：仅报告与获准文档提交，不实施S1或修复业务缺陷。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## 阶段收尾、提交与接续

C批对 S0-AC-01、S0-AC-02、S0-AC-03、S0-AC-04、S0-AC-05、S0-AC-06 全量复核，并执行受影响版本/权限/cache/引用回归和普通用户流程；真实基础设施、迁移恢复或LIVE证据若为必选不能用mock替代。纯报告/文档改动按AGENTS执行文档检查，不额外跑无关应用测试。

对照全部业务断言、允许文件、已测源/数据/配置和证据；满足门禁才登记READY_TO_COMMIT，获提交授权时逐文件暂存并核查staged diff/check/stat、提交、验证SHA与范围；未提交明确记录，不制造WIP。向ledger追加阶段完成/提交/交接检查点，同一停点事件可合并。下一阶段需要相应授权；不push/merge/deploy。

若任何子断言失败、跳过、来源/预算不清或恢复不安全，立即追加阻塞检查点，保留反例与实际工作区。调plan不能降低spec，不能把尚未完成的迁移/安全/人工复核藏到收尾后。
