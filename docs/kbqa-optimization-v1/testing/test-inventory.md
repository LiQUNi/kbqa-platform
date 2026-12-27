# S0-A 现有测试清单（运行前盘点）

对应 [CP-003](../ledger.md#cp-003) 与 [源码快照](../baseline/source-inputs.sha256)。下表保留运行前盘点，运行结果见后文。表中计数仅为源码独立行 @Test 标记数，不是Surefire用例数；嵌套、动态或参数化情况由真实XML确认。层级为启用标记初筛，不能代替逐条副作用复核。

普通Spring上下文测试多数显式使用本地不可达模型端点、H2/memory和自动配置排除；这些声明尚未在本轮进程生效验证。没有把MockMvc当作真实浏览器E2E，没有把H2当作MySQL。

| 测试类 | 静态 @Test 数 | 层/证明范围 | 条件/风险 |
|---|---|---|---|
| [ChatControllerTest](../../../src/test/java/com/kbqa/api/ChatControllerTest.java) | 17 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [AdminAccessSecurityTest](../../../src/test/java/com/kbqa/config/AdminAccessSecurityTest.java) | 10 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [AgentAccessSecurityTest](../../../src/test/java/com/kbqa/config/AgentAccessSecurityTest.java) | 7 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [InMemoryVectorStoreTest](../../../src/test/java/com/kbqa/config/InMemoryVectorStoreTest.java) | 17 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [JwtRouteSecurityTest](../../../src/test/java/com/kbqa/config/JwtRouteSecurityTest.java) | 4 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [LegacyRagDisabledTest](../../../src/test/java/com/kbqa/config/LegacyRagDisabledTest.java) | 2 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [QdrantBeanConfigTest](../../../src/test/java/com/kbqa/config/QdrantBeanConfigTest.java) | 2 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [SecretsStartupValidatorTest](../../../src/test/java/com/kbqa/config/SecretsStartupValidatorTest.java) | 5 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [SecurityConfigTest](../../../src/test/java/com/kbqa/config/SecurityConfigTest.java) | 5 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [VectorStoreConfigSemanticCacheTest](../../../src/test/java/com/kbqa/config/VectorStoreConfigSemanticCacheTest.java) | 2 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [EvalReportTest](../../../src/test/java/com/kbqa/eval/EvalReportTest.java) | 3 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [EvalRunnerSeedingTest](../../../src/test/java/com/kbqa/eval/EvalRunnerSeedingTest.java) | 3 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [ModelGatewayImplResilienceTest](../../../src/test/java/com/kbqa/gateway/ModelGatewayImplResilienceTest.java) | 5 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [ModelGatewayImplTest](../../../src/test/java/com/kbqa/gateway/ModelGatewayImplTest.java) | 20 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [ModelRouteServiceTest](../../../src/test/java/com/kbqa/gateway/ModelRouteServiceTest.java) | 8 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [PricingCalculatorTest](../../../src/test/java/com/kbqa/gateway/PricingCalculatorTest.java) | 6 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [PromptTemplateServiceTest](../../../src/test/java/com/kbqa/gateway/PromptTemplateServiceTest.java) | 9 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [ResilienceSupportTest](../../../src/test/java/com/kbqa/gateway/ResilienceSupportTest.java) | 6 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [SemanticCacheQdrantTest](../../../src/test/java/com/kbqa/gateway/SemanticCacheQdrantTest.java) | 7 | 真实Qdrant + fake embedding | qdrant.it=true；删除固定semantic_cache_it |
| [SemanticCacheServiceTest](../../../src/test/java/com/kbqa/gateway/SemanticCacheServiceTest.java) | 11 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [UsageQueryServiceTest](../../../src/test/java/com/kbqa/gateway/UsageQueryServiceTest.java) | 5 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [UsageRecorderTest](../../../src/test/java/com/kbqa/gateway/UsageRecorderTest.java) | 3 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [KbQaServiceTest](../../../src/test/java/com/kbqa/kb/KbQaServiceTest.java) | 17 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记；CP-011后新增会话归属/历史scope断言 |
| [KnowledgeBaseServiceTest](../../../src/test/java/com/kbqa/kb/KnowledgeBaseServiceTest.java) | 8 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记；CP-011后新增索引失败/回滚/版本校验断言 |
| [S0MinimalRepairTest](../../../src/test/java/com/kbqa/kb/S0MinimalRepairTest.java) | 19 | Spring上下文/MockMvc + 真实JPA + fake网关；可选真Qdrant/MySQL | 无类级启用条件标记；`-Ds0.qdrant.port`/`-Ds0.db.*` 提供真组件，缺省H2+memory |
| [PermissionServiceTest](../../../src/test/java/com/kbqa/kb/PermissionServiceTest.java) | 9 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [KbqaPlatformApplicationTest](../../../src/test/java/com/kbqa/KbqaPlatformApplicationTest.java) | 1 | Spring上下文/MockMvc，非浏览器E2E | 无类级启用条件标记 |
| [ChatMemoryServiceTest](../../../src/test/java/com/kbqa/memory/ChatMemoryServiceTest.java) | 7 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [ParallelStrategyTest](../../../src/test/java/com/kbqa/orchestrator/ParallelStrategyTest.java) | 4 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [SequentialStrategyTest](../../../src/test/java/com/kbqa/orchestrator/SequentialStrategyTest.java) | 5 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [ProviderUsageProbeTest](../../../src/test/java/com/kbqa/probe/ProviderUsageProbeTest.java) | 3 | LIVE供应商探针 | probe.provider.usage=true；读取.env/真实调用，禁止启用 |
| [ToolTraceProbeTest](../../../src/test/java/com/kbqa/probe/ToolTraceProbeTest.java) | 2 | LIVE工具探针 | probe.tool.trace=true；读取.env/真实调用，禁止启用 |
| [RagServiceTest](../../../src/test/java/com/kbqa/rag/RagServiceTest.java) | 9 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [CalculatorToolTest](../../../src/test/java/com/kbqa/tool/builtin/CalculatorToolTest.java) | 12 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [FileOperationToolTest](../../../src/test/java/com/kbqa/tool/builtin/FileOperationToolTest.java) | 9 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [HttpRequestToolTest](../../../src/test/java/com/kbqa/tool/builtin/HttpRequestToolTest.java) | 7 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [WeatherFunctionCallingTest](../../../src/test/java/com/kbqa/tool/builtin/WeatherFunctionCallingTest.java) | 0 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [WeatherToolTest](../../../src/test/java/com/kbqa/tool/builtin/WeatherToolTest.java) | 8 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [FunctionCallingServiceTest](../../../src/test/java/com/kbqa/tool/FunctionCallingServiceTest.java) | 4 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |
| [JwtAuthTest](../../../src/test/java/com/kbqa/user/JwtAuthTest.java) | 12 | 单元/组件替身（按源码标记粗分） | 无类级启用条件标记 |

静态盘点：39 个测试类文件；274 个独立行 @Test 标记；其中 7 个文件带 @SpringBootTest。

## 最小修复后的测试构成（CP-013）

CP-011授权后新增 `S0MinimalRepairTest`（19项）并扩充 KbQaServiceTest/KnowledgeBaseServiceTest；测试侧另有采样观察器（不在src仓库）：`repair/S0PostRepairEvidenceTest.java` 只在隔离副本编译，负责原77题×3轮fake轨迹、HTTP隐私断言与KI-01/03/04/05反例。修复后实际执行：

| 执行 | 结果 | 证据 |
|---|---|---|
| 当前源码完整 verify（独立副本、H2/memory、fake端点） | 40套/295项：283通过、0失败、0错误、12条件跳过；19项S0MinimalRepairTest全通过 | [命令](../repair/evidence/release-verify/command-result.json)、[XML目录](../repair/evidence/release-verify/surefire-reports) |
| 当前源码 + 真实MySQL 8.4.13 + 真Qdrant（确定性embedding/fake网关） | 19通过、0失败/错误/跳过 | [XML](../repair/evidence/verify-current-repair/surefire-repair.xml)、[MySQL事实](../repair/evidence/verify-current-repair/mysql-facts.json) |
| 当前源码 + 真Qdrant条件测试 | 7通过、0失败/错误/跳过 | [XML](../repair/evidence/verify-current-qdrant/surefire-qdrant.xml) |
| 修复后fake 3轮×77题 | 231/231，错误题0；每轮232次fake请求（含预热与2次Judge） | [cases](../repair/evidence/fake-post-2/cases.jsonl)、[汇总](../repair/evidence/fake-post-2/summary-post.json) |
| 修复后真实MySQL/Redis + fake 普通流程 | 22项检查全部满足预期（含Chrome reader登录/提问/引用） | [checks](../repair/evidence/post-flow/attempt-1/checks.json)、[浏览器断言](../repair/evidence/post-flow/attempt-1/browser-results.json) |
| KI-06/07/08/09 本地反例复现（真MySQL + 真Qdrant，测试侧观察器） | 1项测试用例执行完成、总体退出0；5条反例断言均按预期失败，风险成立 | [counterexamples](../repair/evidence/risk-counterexamples-2/counterexamples.jsonl)、[XML](../repair/evidence/risk-counterexamples-2/surefire.xml) |
| 修复后真实模型三轮231题（含10道难题补采） | 231/231，0错误；729次供应商请求，未知usage 0 | [合并汇总](../repair/evidence/live-post-run-2/summary-live-merged.json) |
| 两个LIVE探针（直连供应商） | 5/5通过：流式usage可用、最终toolCalls为0、ToolContext历史不可用、并发轨迹隔离 | [probe报告](../repair/evidence/live-probes/provider-usage-probe.txt)、[tool报告](../repair/evidence/live-probes/tool-trace-probe.txt) |

测试侧观察器文件（不在仓库src、只复制进隔离副本编译）：`repair/S0PostRepairEvidenceTest.java`（修复后fake三轮/隐私/KI-01至05反例，支持 `-Ds0.onlyIds` 补采）、`repair/S0RemainingRiskEvidenceTest.java`（KI-06/07/08/09反例）。它们不把失败的反例断言改成通过，也不进入CI。

“全通过”仅限上述清单；两个LIVE探针已运行，KI-06/07/08/09等风险已复现但未修复，不因本表扩充而视为已修。

## 运行结果与覆盖缺口

授权恢复后，在独立副本运行原verify，实际39套、276项，264通过、0失败、0错误、12跳过。7个Qdrant条件测试随后在本轮独立Qdrant实例执行，7通过、0跳过。原测试剩余两个LIVE探针共5项保持未运行：原类会主动读取.env，其流式/工具调用不在本轮非流式预算代理allowlist内；未用新harness声称这5项已通过。

原verify的 [命令/退出码](../evidence/original-tests/attempt-2/command-result.json)、[XML目录](../evidence/original-tests/attempt-2/surefire-reports) 和 [Qdrant XML](../evidence/qdrant-tests/surefire.xml) 分开保存。首次Windows参数启动错误日志保留，不算业务测试失败。授权恢复及预算协议见CP-005/006；实际LIVE由不读.env的预算代理和测试侧采样执行。

KnowledgeBaseServiceTest已有上传、同名版本、回滚、向量返回和DB回落等mock用例；KbQaServiceTest已有回答、无Chunk、空问题、反馈/消息保存等mock用例。静态存在不能证明KI-01至KI-11的失败注入/隔离/并发已覆盖。后续需对照known-issues逐项记录反例，不能擅自修复业务实现。

补充测试侧观察器采到fake三轮231题；初次LIVE首轮68题被采样器过短deadline截断，纠正后在同一累计预算内另测完整三轮231题。旧失败和预留均保留；观察器退出0不证明业务不变量通过或完整LIVE轮次完成。事务观察器实测KI-03/04/05失败；独立MySQL/Redis正常流程19项检查满足预期，普通reader浏览器问答/引用断言满足预期。详见 [基线报告](../eval/baseline-report.md)。未运行MySQL并发锁恢复矩阵、真实embedding校准、完整撤权缓存矩阵；这些缺口不能被普通流程成功代替。

## 旧脚本副作用

| 脚本/入口 | 静态核查的副作用 | 后续处理 |
|---|---|---|
| scripts/run-eval-local.ps1 | 读取.env注入进程，运行应用、默认播种，可能真实QA/Judge调用，写旧eval/reports | 不执行；采用显式隔离配置及本版本独立证据路径 |
| scripts/verify-gateway.ps1 | 读取.env，包含模型验证路径 | 不直接执行；拆出获准范围并审阅 |
| scripts/verify-docker.ps1 | compose build/up/down，使用原项目固定资源 | 不执行 |
| scripts/run-cache-it.sh | 创建/重启固定qdrant-it，修改restart策略，host网络，复用宿主Maven缓存 | 不执行；另建本轮独立资源 |
| SemanticCacheQdrantTest | 固定collection semantic_cache_it，BeforeAll/AfterAll删除 | 仅整个Qdrant目标实例证明独立归属后才可运行 |
| scripts/verify-local.ps1 | mvn clean verify，删除target且覆盖旧输出 | 不执行；保留本轮独立日志，优先wrapper且不盲目clean |
| .github/workflows/ci.yml | JDK21，gitleaks容器，mvnw verify | 仅为CI声明，本轮未触发，不继承历史成功 |

执行建议和错误/跳过归因格式见 [runbook](../baseline/runbook.md)；未满足前置不运行依赖批次。
