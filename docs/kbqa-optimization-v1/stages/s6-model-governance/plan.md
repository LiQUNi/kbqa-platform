# S6 模型治理、故障恢复与成本：实施计划

本文件定义未来执行步骤，不构成实施或提交授权。实际批次由 [ledger](../../ledger.md) 指定；从 [intent](intent.md) 和 [spec](spec.md) 读取范围/断言，不将本计划当业务事实。阶段内固定A→B→C，单批次进行；未通过前置不得改名越过。

## S6-A 错误策略及故障驱动

前置：S5通过；D-07错误分类、超时/重试/预算、Prompt版本与缓存校准协议明确。

入口/调用链：KbQaService/Chat/工具调用 → ModelGatewayImpl.call/callEntity/stream → ResilienceSupport/ModelRouteService/PromptTemplateService/SemanticCache → UsageRecorder/PricingCalculator。

允许文件/交付：design/model-gateway-policy.md、故障stub/注入脚本及现有ModelGatewayImplResilienceTest/ResilienceSupportTest扩展。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：完善现有网关、Prompt发布/回滚、权限/版本感知缓存、限流配额和成本；不再建第二网关，不自动调用未知付费供应商。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先构造429/401/5xx/超时/流中断/取消对照；冻结D-07每模式重试、deadline、配额、Token/货币和备用质量门，核验现有实现差距。

验收映射：[S6-AC-01](spec.md#s6-ac-01)、[S6-AC-02](spec.md#s6-ac-02)、[S6-AC-03](spec.md#s6-ac-03)、[S6-AC-04](spec.md#s6-ac-04)、[S6-AC-05](spec.md#s6-ac-05)、[S6-AC-06](spec.md#s6-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：错误分类表、失败样例与冻结协议；设计部分不得标完整通过。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：无LIVE授权只用stub，真实效果仍未验证。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S6-B 韧性、Prompt与缓存校准

前置：S6-A验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KbQaService/Chat/工具调用 → ModelGatewayImpl.call/callEntity/stream → ResilienceSupport/ModelRouteService/PromptTemplateService/SemanticCache → UsageRecorder/PricingCalculator。

允许文件/交付：ModelGatewayImpl、ResilienceSupport、ModelRouteService、PromptTemplateService、SemanticCache、GatewayRequest/Response必要增量及对应测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：完善现有网关、Prompt发布/回滚、权限/版本感知缓存、限流配额和成本；不再建第二网关，不自动调用未知付费供应商。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：最小修复三种模式预算/取消/备用/熔断；先测旧Prompt误命中和near-miss，再固化不可变版本/完整scope过滤；仅Dev校准敏感条件阈值。

验收映射：[S6-AC-01](spec.md#s6-ac-01)、[S6-AC-02](spec.md#s6-ac-02)、[S6-AC-03](spec.md#s6-ac-03)、[S6-AC-04](spec.md#s6-ac-04)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：并发故障/流式恢复、版本切换和阈值校准报告。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：Prompt新版本先验证再发布，回滚切换指针但保留版本历史；缓存版本自然miss，不能恢复旧权限。配额崩溃恢复处理过期预占，usage记录幂等按request/attempt区分重复持久化与真实多次调用。

停点：已有字节流不自动重放，未满足误命中门则关闭缓存。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S6-C 配额、对账与质量闭环

前置：S6-B验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：KbQaService/Chat/工具调用 → ModelGatewayImpl.call/callEntity/stream → ResilienceSupport/ModelRouteService/PromptTemplateService/SemanticCache → UsageRecorder/PricingCalculator。

允许文件/交付：UsageRecorder/PricingCalculator、必要quota持久化与管理展示、故障/成本报告及受影响测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：完善现有网关、Prompt发布/回滚、权限/版本感知缓存、限流配额和成本；不再建第二网关，不自动调用未知付费供应商。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先并发超额和usage响应丢失重放反例；补齐预占/实际/失败结算与恢复，按获准预算比较主备质量和成本；完成引用/权限/版本回归。

验收映射：[S6-AC-01](spec.md#s6-ac-01)、[S6-AC-02](spec.md#s6-ac-02)、[S6-AC-03](spec.md#s6-ac-03)、[S6-AC-04](spec.md#s6-ac-04)、[S6-AC-05](spec.md#s6-ac-05)、[S6-AC-06](spec.md#s6-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：模型故障注入报告、Prompt发布回滚记录、费用对账和成本看板。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：不扩大模型预算，不发布或部署在用环境。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## 阶段收尾、提交与接续

C批对 S6-AC-01、S6-AC-02、S6-AC-03、S6-AC-04、S6-AC-05、S6-AC-06 全量复核，并执行受影响版本/权限/cache/引用回归和普通用户流程；真实基础设施、迁移恢复或LIVE证据若为必选不能用mock替代。纯报告/文档改动按AGENTS执行文档检查，不额外跑无关应用测试。

对照全部业务断言、允许文件、已测源/数据/配置和证据；满足门禁才登记READY_TO_COMMIT，获提交授权时逐文件暂存并核查staged diff/check/stat、提交、验证SHA与范围；未提交明确记录，不制造WIP。向ledger追加阶段完成/提交/交接检查点，同一停点事件可合并。下一阶段需要相应授权；不push/merge/deploy。

若任何子断言失败、跳过、来源/预算不清或恢复不安全，立即追加阻塞检查点，保留反例与实际工作区。调plan不能降低spec，不能把尚未完成的迁移/安全/人工复核藏到收尾后。
