# S7 性能、观测与持续回归：实施计划

本文件定义未来执行步骤，不构成实施或提交授权。实际批次由 [ledger](../../ledger.md) 指定；从 [intent](intent.md) 和 [spec](spec.md) 读取范围/断言，不将本计划当业务事实。阶段内固定A→B→C，单批次进行；未通过前置不得改名越过。

## S7-A Trace与性能协议

前置：S6通过；D-08正式性能协议冻结，固定镜像/硬件/模型/数据和资源归属。

入口/调用链：实际HTTP入口 → rewrite/dense/bm25/rrf/rerank/context/llm/citation/cache阶段 → Micrometer/Trace → Prometheus/Grafana；.github/workflows/ci.yml。

允许文件/交付：观测接线/配置、observability/trace-schema.md、dashboard-guide.md、performance/load-test-plan.md及关联测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：Trace、指标/看板、隔离压测和CI回归；不以改并发或加机器掩盖退化，不自动merge/push/发布。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先构造阶段丢失/高基数/敏感日志反例；完善requestId/span、指标和看板，冻结D-08和隔离资源，选择一种负载工具。

验收映射：[S7-AC-01](spec.md#s7-ac-01)、[S7-AC-02](spec.md#s7-ac-02)、[S7-AC-03](spec.md#s7-ac-03)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：字段样例、监控查询、冻结协议和环境manifest。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：冻结前不做正式对比，监控工具不接在用敏感数据。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S7-B 固定负载与瓶颈分析

前置：S7-A验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：实际HTTP入口 → rewrite/dense/bm25/rrf/rerank/context/llm/citation/cache阶段 → Micrometer/Trace → Prometheus/Grafana；.github/workflows/ci.yml。

允许文件/交付：获准scripts下独立负载/合成数据脚本、performance报告；不夹带任意业务优化。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：Trace、指标/看板、隔离压测和CI回归；不以改并发或加机器掩盖退化，不自动merge/push/发布。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先以小合成负载检验采样/超时保留；按协议重复冷/热与分层实验，分析检索/LLM瓶颈并核对费用，扩容作为独立配置另报。

验收映射：[S7-AC-03](spec.md#s7-ac-03)、[S7-AC-04](spec.md#s7-ac-04)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：各轮原始样本、资源曲线、统计重算及性能报告。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：观测配置失败可停用exporter并保留业务安全逻辑；压测只清理核验测试资源。CI回退不能把安全/版本必选用例静默skip；新的性能瓶颈修复若涉及业务改动单列批次并重验已测源。

停点：超预算/归属不明立即停止负载；不改阈值美化结果。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S7-C CI门禁与核心验收

前置：S7-B验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：实际HTTP入口 → rewrite/dense/bm25/rrf/rerank/context/llm/citation/cache阶段 → Micrometer/Trace → Prometheus/Grafana；.github/workflows/ci.yml。

允许文件/交付：.github/workflows/ci.yml及测试job配置、本命名空间证据索引与最终报告。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：Trace、指标/看板、隔离压测和CI回归；不以改并发或加机器掩盖退化，不自动merge/push/发布。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：用隔离分支/本地等价runner验证版本/权限/cache/质量反例能使job失败；依授权配置外部门禁；重放核心流程和各强制ID，整理可分享脱敏证据包。

验收映射：[S7-AC-01](spec.md#s7-ac-01)、[S7-AC-02](spec.md#s7-ac-02)、[S7-AC-03](spec.md#s7-ac-03)、[S7-AC-04](spec.md#s7-ac-04)、[S7-AC-05](spec.md#s7-ac-05)、[S7-AC-06](spec.md#s7-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：CI故意失败/修复记录、门禁配置、核心证据索引。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：未获远端授权不push或改保护规则；所需外部门禁未验则保留对应ID未完成。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## 阶段收尾、提交与接续

C批对 S7-AC-01、S7-AC-02、S7-AC-03、S7-AC-04、S7-AC-05、S7-AC-06 全量复核，并执行受影响版本/权限/cache/引用回归和普通用户流程；真实基础设施、迁移恢复或LIVE证据若为必选不能用mock替代。纯报告/文档改动按AGENTS执行文档检查，不额外跑无关应用测试。

对照全部业务断言、允许文件、已测源/数据/配置和证据；满足门禁才登记READY_TO_COMMIT，获提交授权时逐文件暂存并核查staged diff/check/stat、提交、验证SHA与范围；未提交明确记录，不制造WIP。向ledger追加阶段完成/提交/交接检查点，同一停点事件可合并。下一阶段需要相应授权；不push/merge/deploy。

若任何子断言失败、跳过、来源/预算不清或恢复不安全，立即追加阻塞检查点，保留反例与实际工作区。调plan不能降低spec，不能把尚未完成的迁移/安全/人工复核藏到收尾后。
