# S0-A 风险与最小反例设计

对应 [CP-003](ledger.md#cp-003)，源码版本与边界见 [current-architecture](architecture/current-architecture.md)。下表保留S0-A静态反例设计与其后运行证据，不把尚未执行的行混为已复现。每例只允许合成字符串、隔离资源、fake网关。CP-011前未修改业务代码；其后仅在用户明确授权范围内修复KI-01至KI-05，状态见末节，其余风险仍按原记录保留。排序按权限/版本正确性影响优先，验收判定仅查ledger。

| ID / 优先级 | 入口与因果链 | 最小输入、期望与静态预测 | 影响 / 建议 |
|---|---|---|---|
| KI-01 P0 | KbQaController.ask接受conversationId → KbQaService.ask只按该ID查历史 → buildHistoryContext → ModelGateway | 先以合成ownerA/spaceA记录conversation-X的marker-A；ownerB仅有spaceB读权，在spaceB ask传conversation-X，确保有可检索Chunk。期望拒绝或Prompt不含marker-A；当前控制流会将无owner/space筛选历史组入Prompt。待捕获fake GatewayRequest复现 | 历史跨用户/跨空间暴露风险；共享/公开演示前必须验证关闭，不能等S5才处理。S0-AC-02/06、S5；最小修复须另获授权 |
| KI-02 P0 | KbQaController.getMessages仅验证请求space读权；isAdmin为true跳过owner；qaService.getMessages只按conversationId | 合成A空间admin不具B空间权限，路由传A空间与B的conversationId。期望403或不返回B消息；静态路径未过滤message.spaceId。普通用户同owner跨空间也需覆盖 | 消息读取跨空间风险；定义D-06并验证服务端scope；S0-AC-02/06、S5 |
| KI-03 P0 | uploadDocument停用旧版本，创建默认active新版本，设ready；indexToVectorStore吞add异常 | 原有V1；上传合成V2时令VectorStore.add抛异常。期望V1继续有效或V2未就绪不可激活；静态路径V2仍ready/active且旧Chunk disabled | 失败版本激活，必须阻断共享/发布安全基线；S0-AC-06、S2。未执行，不记已证明外部一致性 |
| KI-04 P0 | disableChunksForVersion吞delete异常；searchChunks → chunkFromDocument信metadata并设enabled=true，无DB有效版本复核 | 上传V1后更新V2，令V1删除失败并让向量返回V1。期望过滤V1；静态路径V1可能进入最终上下文 | 旧政策污染；S2进行DB有效版本二次校验，不能只重试删除；S0-AC-02/06、S2 |
| KI-05 P1 | rollbackToVersion先切active，再enableChunks/重索引；索引异常同样吞掉 | V1向量缺失、V2为当前；回滚V1并令add失败。期望完整性检查失败且保持V2；静态路径V1仍active | 回滚不是完整索引恢复保证；S2迁移/恢复验收覆盖 |
| KI-06 P1 | SemanticCacheService.lookup参数只有space/question/model；过滤不含Prompt/权限/知识版本 | 固定space/model/question，先写Prompt v1答案，再请求v2/更新政策；期望miss。静态接口无法按请求v2核验 | 陈旧或上下文不匹配缓存；S2/S5/S6共同冻结契约，fake不能校准真实embedding阈值 |
| KI-07 P1 | uploadDocument取最大versionNo+1，未声明锁/单active唯一约束 | 同文档并发两次上传，期望至多一个完整活动版本且冲突可解释；可能触发版本唯一键冲突/活动状态竞争，实际结果依事务隔离，尚未测 | MySQL并发/失败恢复未证明；S2；不靠H2或静态推断定论 |
| KI-08 P1 | KbQaService捕获模型失败返回文本；仍对全部Chunk建引用、计算confidence；UI称置信度 | fake网关超时且返回高字符相似Chunk。期望机器可判依赖失败、无成功语义；静态路径仍成功DTO/引用/评分 | HTTP和UI可误判成功；字符重合不是答案正确概率，引用不是逐事实支持；S4/S6 |
| KI-09 P1/待决策 | PermissionService.canRead先判断public再查denied | public空间成员role=denied；期望由D-06明确，当前直接允许读 | 策略未冻结，不能擅自改变public/denied产品语义；D-06、S5 |
| KI-10 P1 | EvalRunner.runSingle及EvalReport只留docIds/answerPreview等旧字段；Judge两轮异常可变0 | 运行后要求原始chunk/version/score来源、完整答案和每题Token，旧CaseResult不含这些字段；缺失不能填0/造证据 | S0-AC-04/05缺少完整追踪，需隔离旁路采样方案；保持旧期望答案和旧指标语义 |
| KI-11 P1/环境 | run-eval-local.ps1读取.env；run-cache-it.sh复用/重启固定qdrant-it；SemanticCacheQdrantTest前后删除semantic_cache_it | 直接执行脚本可能接触非本轮资源；本轮未执行。期望独立daemon/容器命名/collection/卷owner可证 | 环境不明时禁止运行；不可把端口变化当隔离；S0-AC-01/03 |

## 复现与证据要求

以上表格是反例设计。运行后逐项记录输入hash、源码hash、命令/退出码、fake请求捕获或SQL/索引断言、期望/实际；行为与静态预测不符时保留反证。KI-01/02使用合成marker，不打印真实历史；KI-03/04/05禁止在现有库/collection注入故障。风险未关闭前不把该实现作为共享/发布安全基线。

本阶段不授权业务修复。缺少LIVE和性能协议的处理由 [S0-A plan停点](stages/s0-baseline/plan.md) 约束，后续不能绕过阻塞换批次名称。

## 后续隔离实测证据

| 风险 | 实际观察 | 证据与边界 |
|---|---|---|
| KI-01 | 另一空间历史合成marker实际进入捕获的GatewayRequest | [risks.jsonl](evidence/fake-baseline/attempt-2/risks.jsonl)：真实H2/JPA历史，fake网关，不向LIVE发送marker |
| KI-02 | 本机HTTP以A空间admin读取B会话，期望403，实际200并返回B的合成marker | [http.jsonl](evidence/fake-baseline/attempt-2/http.jsonl)；reader正确拒绝他空间搜索的对照同时保留 |
| KI-03/04/05 | 原Spring事务代理服务：索引失败后新版本仍active/ready；DB已inactive的旧版本向量仍返回1条；重索引失败后回滚目标仍active | [事务反例](evidence/transactional-faults/attempt-2/transactional-faults.json)；真实H2/JPA + 故障adapter，保留原事务，不等同MySQL并发证明 |
| KI-12 P1：单价缺失记0 | 原网关对deepseek-v4-pro/flash缺少配置单价，LIVE结果reportedCostMicros=0，代理却测得真实Token | [LIVE逐题](evidence/live-baseline/cases.jsonl)、[代理请求](evidence/live-proxy/requests.jsonl)；入口PricingCalculator.costMicros → Gateway/EvalReport，建议S6补齐价格/unknown语义；不将0解释为免费 |
| KI-13 P2：缺文件错误码 | 真实HTTP上传缺file part时返回500，原GlobalExceptionHandler兜底Exception；非权限缺陷 | [首轮组件检查](evidence/component-flow/checks.json)与app.log；合法file夹具的reader上传随后返回403；建议独立错误契约修复 |
| KI-14：采样配置限制，非已证实业务缺陷 | 初次代理人为28秒deadline早于原AiConfig的60秒HTTP timeout，在hard-001提前中断，usage未知；不能据此认定原业务必然28秒失败 | [中止记录](evidence/live-baseline/stop.jsonl)、[预算状态](evidence/live-proxy/budget-state.json)、[纠正决定CP-009](ledger.md#cp-009)；旧预留继续占用总额度，代理改62秒后另行完整重测，原失败不删除 |

KI-06/07/08/09及真实embedding阈值仍以设计/静态证据为主，没有补造运行结论。默认检索、版本切换、回滚与撤权的成功对照见 [真实MySQL/Redis流程](evidence/component-flow/attempt-2/checks.json)；这些成功不能抵消上述失败反例。

完整LIVE重测在修正采样器deadline后采到三轮231题、696次全部有usage的新调用；没有改变业务源码或修复上述缺陷。见 [三轮汇总](evidence/summary-live-attempt2.json)。初次未知费用保留，累计保守计值/预留6.780012元；KI-14仅为采样配置纠正，不据此声称业务超时缺陷已修。

## 最小修复后的状态（KI-01至KI-05）

用户在CP-011明确授权只修KI-01至KI-05，替代原S0“不修业务代码”排除项；其余风险未改。修复后重新采集的证据如下，均为合成数据/隔离资源，未新增付费调用。

| 风险 | 修复前实测 | 修复后实测 | 证据 |
|---|---|---|---|
| KI-01 跨空间历史进入Prompt | 外来会话marker进入捕获的GatewayRequest | 已有会话属于其他space/user时403，且Gateway未被调用 | [risks.jsonl](repair/evidence/fake-post-2/risks.jsonl)、[HTTP](repair/evidence/fake-post-2/http.jsonl) |
| KI-02 admin读取他空间会话 | 期望403，实际200并返回他空间marker | 期望403，实际403；本空间admin读取仍200 | 同上与[正常流程](repair/evidence/post-flow/attempt-1/checks.json) |
| KI-03 索引失败仍active/ready | 新版本仍active/ready | 索引失败返回503，事务回滚后无active/ready版本与enabled分块 | [risks.jsonl](repair/evidence/fake-post-2/risks.jsonl)、[真MySQL/Qdrant 19项](repair/evidence/verify-current-repair/surefire-repair.xml) |
| KI-04 旧版本向量成为候选 | DB已inactive的旧版本向量仍返回1条 | 向量结果回读DB并核验active/ready，旧/伪造/孤儿向量返回0条 | 同上 |
| KI-05 失败回滚仍激活目标 | 重索引失败后目标仍active | 失败返回503且原有效版本不变；不完整目标409 | 同上 |

复验范围与边界：当前源码在独立副本执行完整H2 verify（40套/295项，283通过、0失败、0错误、12条件跳过）、真实MySQL+Qdrant的19项修复测试与7项Qdrant条件测试、修复后fake三轮231题、真实MySQL/Redis+fake的22项普通流程与Chrome浏览器断言。见 [基线报告复验节](eval/baseline-report.md#post-repair-verification) 与 [ledger CP-013](ledger.md#cp-013)。

仍未关闭：KI-06缓存未按Prompt版本/权限/知识版本校验；KI-07仅有文档行锁+同文档串行，未覆盖多实例/跨文档竞争；KI-08模型失败仍以文本成功返回；KI-09 public/denied语义未冻结；KI-10旧评测字段缺失（已由测试侧观察器旁路）；KI-11旧脚本副作用；KI-12缺单价记0；KI-13缺file返回500。修复前LIVE三轮231题仍是唯一真实模型基线，不能标为修复后质量。

## 残余高风险的本地反例复现（CP-015）

按用户“补 KI-06/07/08/09 本地反例复现”指令，在独立副本、当前源码、真MySQL 8.4.13 + 真Qdrant条件下运行（[counterexamples.jsonl](repair/evidence/risk-counterexamples-2/counterexamples.jsonl)、[surefire.xml](repair/evidence/risk-counterexamples-2/surefire.xml)）。本轮只复现、不修复，也未新增付费调用。

| 风险 | 复现输入 | 实际观察 | 判定 |
|---|---|---|---|
| KI-06a | 真Qdrant缓存写入prompt_key=kb_qa_plain、version=1的答案后，以“当前prompt已升到v2”的请求查缓存 | `lookup(spaceId,question,modelId)`参数里没有prompt版本；仍命中并返回v1答案（returnedPromptVersion=1） | 风险成立 |
| KI-06b | 同一空间缓存命中后上传同名文档新版本（V2） | 缓存仍命中旧答案；`evictSpace`在整个main源码中没有调用点 | 风险成立 |
| KI-07 | 8个线程并发首次上传同一文件名（文档行尚不存在，行锁无对象可锁） | 1次成功、7次`LockAcquisitionException`（MySQL死锁，原文“try restarting transaction”），最终1个文档/1个活动版本；失败无409/重试语义 | 数据未损坏，但冲突不可机器解释 |
| KI-08 | fake网关抛异常，真实HTTP提问 | HTTP 200、answer=“回答生成失败，请稍后重试。”、citations=1、confidence=medium，响应无error/degraded/outcome字段 | 风险成立（客户端/UI会误判成功） |
| KI-09 | public空间加入role=denied成员后读取 | canRead=true，GET search返回200；D-06未冻结，现有语义是public先于denied放行 | 风险成立（需D-06决策） |

由此，S0-AC-06 的“每项高风险有入口、最小反例、影响和建议阶段”已具备运行证据，不再只是静态设计。但复现不等于修复：上述行为未改变，**共享/公开发布门禁继续BLOCKED**，直到S2处理缓存版本/知识失效、S5/D-06处理public/denied与错误语义、S6处理失败可观测性，并按各自验收重新验证。KI-06的缓存相似度阈值在真实embedding下仍未校准。

## 修复后真实模型基线与新发现（CP-017）

修复后源码已完成真实模型三轮231题（含10道难题补采）与两个LIVE探针：231/231成功、0错误，文档Hit@5与引用命中67/67，旧Judge均值2.88/2.90/2.88，QA P95 25.4/31.2/24.0秒。证据见 [合并汇总](repair/evidence/live-post-run-2/summary-live-merged.json) 与 [基线报告](eval/baseline-report.md#post-repair-live)。修复前LIVE三轮仍作为对照基线保留，两者不可混算。

**KI-15（新）：默认HTTP客户端读超时与网关超时不一致。** 观测到KB_QA主模型（deepseek-v4-pro）在10道多文档难题上多次超过60秒：网关层配置为150秒，但底层HTTP客户端约60秒即读超时，触发降级；首次三轮采集因此有21条答案为“当前模型服务繁忙”。把测试侧 `spring.http.client.read-timeout` 提到180秒后，同样10题×3轮全部得到真实答案，仅1条经FALLBACK成功。该不一致属默认配置风险：网关超时不会真正生效，长回答会被60秒截断并降级，且降级调用与主调用并发争用串行预算守卫。本轮未改业务配置，默认行为仍为60秒；建议在S5/S6前统一超时口径并补超时/降级验收。

两个LIVE探针已实际运行（5/5通过，直连供应商、未走本地预算代理，属有界例外：共6次调用、max_tokens 64/256）：非流式与流式均返回usage（流式在最后一个chunk给出totalTokens），`getToolCalls()` 最终为0条，`ToolContext` 历史不可用，并发轨迹隔离。证据见 [provider-usage-probe](repair/evidence/live-probes/provider-usage-probe.txt) 与 [tool-trace-probe](repair/evidence/live-probes/tool-trace-probe.txt)。
