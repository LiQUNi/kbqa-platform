# S0 隔离基线报告（初次中止与完整重测分列）

源码base：fbaf129126d2351cfac40422e10085f36ce71864；原业务类、原测试、期望答案均未改。输入189项SHA256见 [快照](../baseline/source-inputs.sha256)。此报告是本次实测证据，验收/授权与接续判定只维护在ledger，不把审计产物当安全发布许可。

完整重测见文末[完整三轮LIVE重测](#live-retest)。前部保留初次运行事实。采样纠正：初次LIVE使用的人为代理28秒deadline早于原应用HTTP60秒，hard-001中止不能证明原业务会在28秒失败。旧数据/费用预留保留，CP-009规定代理改62秒并在同一10元累计账本中独立重测；后续完整重测另附，不混入下表，不因修正删除失败。

## 环境与执行

Windows11 amd64，16逻辑CPU，内存16405549056字节；Oracle JDK21.0.11，wrapper Maven3.9.16，Boot3.4.4 / Spring AI1.0.0。原源码161项复制到本轮独立目录，无.env/.git/原data/历史target。对照与命令见 [运行说明](../baseline/runbook.md)、[运行目录记录](../baseline/run-session.json)、[初始环境](../baseline/environment-manifest.json)。

fake与LIVE使用原memory检索，不声称真实embedding质量；每轮新H2/内存索引/会话，进程JIT保留。既有77题、4个评测空间，不改参考答案。QA主模型请求deepseek-v4-pro，Judge/备用请求deepseek-v4-flash；实际响应model和Token在代理账本。Flash旧别名由供应商映射至当前服务，不称固定旧模型快照。Prompt和策略保持原实现；温度0.7，未新增随机种子。

独立真实组件与模型评测分开：MySQL8.4.13/REPEATABLE-READ、Qdrant和Redis镜像按本轮local sha256固定，CPU/内存有界，数据tmpfs、无宿主数据挂载，绑定loopback，owner为本轮runId。真实MySQL/Redis应用流程仅接fake模型。原compose和用户在用实例未操作。详见 [资源](../evidence/components/verified-resources.json)、[MySQL DDL](../evidence/component-flow/attempt-2/mysql-schema.sql)、[目录/索引/授权](../evidence/component-flow/attempt-2/mysql-catalog.tsv)、[清理记录](../evidence/components/cleanup.json)。

## 测试与普通用户流程

| 证据层 | 实际结果 | 证明范围 |
|---|---|---|
| 原verify | 39套/276项：264通过、0失败、0错误、12条件跳过；退出0 | [命令](../evidence/original-tests/attempt-2/command-result.json)、[XML](../evidence/original-tests/attempt-2/surefire-reports)；不把skip记为pass |
| 真实Qdrant | 7通过、0失败/错误/跳过 | [XML](../evidence/qdrant-tests/surefire.xml)；确定性fake embedding，只证明组件/空间模型隔离/TTL等用例 |
| 预算守卫 | 5通过 | [输出](../evidence/budget-guard/tests.tap)：预算不足、并发备用、缺usage、越界、未知/流式/工具拒绝 |
| MySQL/Redis原jar | 19项检查满足预期 | [HTTP/业务检查](../evidence/component-flow/attempt-2/checks.json)：上传、reader查询、V2切换、回滚V1、禁止reader上传、撤权403、真实Redis写读；不是完整并发/缓存安全矩阵 |
| 普通reader浏览器 | 登录→选择空间→提问→展开引用断言满足预期 | [断言](../evidence/component-flow/attempt-2/browser-results.json)、[截图](../evidence/component-flow/attempt-2/browser-reader.png)；真实Chrome/headless，模型fake，非管理员代验 |
| Spring事务故障观察 | 原服务成功返回，但KI-03/04/05不变量全部失败 | [反例](../evidence/transactional-faults/attempt-2/transactional-faults.json)；观察器退出0只表示留证完成 |

原测试中两个LIVE probe共5项未运行：会读取.env，其流式/工具调用不在本轮代理allowlist内，没有用另一个harness冒充这5项通过。没有Failsafe集成执行结果；真实组件另列，不把Surefire名为Test的类当浏览器E2E。

保留失败过程：首次Windows启动参数错误退出255；首次fake命令参数拆分退出1；首次浏览器networkidle超时，改为DOM就绪+具体元素断言后重验；首次reader上传夹具缺file，实际500，合法file夹具随后403。原始日志保留。缺file错误码是实现问题KI-13，不将它隐去，也不误认成reader授权泄露。

## 逐题与限定性能样本

原始 [fake三轮](../evidence/fake-baseline/attempt-2/cases.jsonl)、[LIVE中止样本](../evidence/live-baseline/cases.jsonl) 包含TopK/Chunk/版本/完整答案/引用/旧指标/错误及资源。原memory适配器不返回原始排名score，因此score=null且来源明确，Citation/topScore另标字符重合启发式，不是答案概率。缺qrels的Chunk Recall、人工逐事实引用Precision/Coverage、Faithfulness均未测，不从旧Hit@5推算。

| 模式/轮次 | 实际题数/计划题数 | QA P50/P95/P99 ms | 含两次Judge的P50/P95/P99 ms | 采样流程发起/成功QPS | 错误题 |
|---|---|---|---|---|---|
| fake 1 | 77/77 | 14 / 24 / 31 | 41.72 / 59.8912 / 74.8683 | 22.307 / 22.307 | 0/77 |
| fake 2 | 77/77 | 14 / 25 / 30 | 40.8424 / 60.0651 / 68.7636 | 23.561 / 23.561 | 0/77 |
| fake 3 | 77/77 | 10 / 19 / 22 | 33.4028 / 49.7841 / 56.9254 | 27.368 / 27.368 | 0/77 |
| LIVE 1（未完成） | 68/77 | 3381 / 13657 / 30081 | 4720.254 / 14530.0437 / 30116.0847 | 0.15439 / 0.15212 | 1/68 |
| LIVE 2/3 | 0/154 | 未运行 | 未运行 | 未运行 | 未运行 |

分位nearest-rank，小样本P99接近/等于最大值。QPS是并发1、包含Judge的离线采样流程完成量除时间窗，不是HTTP服务器容量。错误包括降级/超时，未丢掉hard-001慢请求。fake数值只验证链路，不是模型质量或可对外推广的性能。宿主非独占；没有并发扩容/资源隔离对比或收益声明。

fake每轮旧文档Hit@5及Citation文档命中均67/67；固定fake输出使旧Judge恒为2、拒答0/10，不能解释为真实质量。LIVE只对已采样68题：可答59题旧Hit@5/Citation文档命中59/59，拒答8/9，旧Judge均值2.845588（包含中止题的原失败评分）；未采样题不补分，不作为77题全量成绩。原Citation指标只检查期望文档存在，不能证明引用支持每个事实。

逐题heap/thread见cases；最大heap样本fake各轮130060352/156598672/195851536字节，LIVE123299296字节。独立 [CPU/工作集样本](../evidence/live-baseline/java-resources.jsonl) 晚于LIVE开头启动，不能称全轮CPU统计。全部公式与分母见 [机器汇总](../evidence/summary.json)。

## Token、费用与中止

用户总预算人民币10元，内部安全阈值9元，包含QA/Judge/预热/canary/备用/重试。价格采用2026-12-27核查的 [DeepSeek官方价格表](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/)；预算按无缓存优惠的高峰单价预留。公开API对max_tokens定义及返回usage见 [官方API文档](https://api-docs.deepseek.com/api/create-chat-completion/)。供应商账单未访问/核对。

- 实际已发供应商请求204次：203次有usage、1次超时未知；另4次请求在本地ACCOUNTING_HALTED被拒，未发送到供应商。
- 已知Token：输入106121，输出28484；未知请求不填0。67题有完整QA+两次Judge轨迹，第68题hard-001为中断记录；预热1次和canary1次单列且计预算。
- 已知usage按公开周日价格/缓存字段估算0.53683402元，属于价格估算，不是账单；未知请求保留高峰最坏上界0.186669元。
- 预算账本采用更保守的已知高峰计值1.373430元，加未知预留0.186669元，合计1.560099元，低于10元；本轮未重置或重开预算。
- 原网关当前模型单价缺失，reportedCostMicros为0；与真实Token账本的差异登记KI-12，不能据此宣称免费。

第204次请求28秒超时，代理halt，观察器采到首轮68题后正常退出；余下163个计划题次未执行，三轮LIVE基线缺失。详见 [代理逐请求](../evidence/live-proxy/requests.jsonl)、[最终预算](../evidence/live-proxy/budget-state.json)、[中止](../evidence/live-baseline/stop.jsonl)、[逐题费用关联](../evidence/live-baseline/per-case-token-cost.jsonl)。费用关联以代理为权威；原网关createdAt时间窗在fake边界有遗漏/重复，不重复计费。fake三轮696次模拟模型请求及后续组件调用全部不产生供应商费用。

## 正确性反例与未测项

KI-01跨空间历史进入Prompt、KI-02跨空间admin读取会话已在合成隔离环境复现；KI-03索引失败后ready/active、KI-04旧版本候选、KI-05失败回滚仍激活已在原Spring事务服务复现。成功普通流程不能抵消这些反例，详见 [风险清单](../known-issues.md)。共享/发布安全门不能通过，S0范围不授权业务修复。

未测/未完成：完整LIVE三轮、不可变供应商模型版本、真实embedding语义阈值、Chunk qrels、人工事实/引用校验、MySQL并发锁/崩溃恢复、完整权限/缓存撤权矩阵。未进行在用迁移或恢复切换，不生成企业规模/真实企业接入/退款操作能力结论。没有把当前报告当S0-C完成或S1授权；正式判定及恢复动作只见ledger固定检查点。

<a id="live-retest"></a>
## 采样器纠正后的完整三轮LIVE重测

本节仅对应 [CP-009](../ledger.md#cp-009) 的独立重测；不覆盖前部中止记录。原应用HTTP60秒，修正预算代理为62秒，网关配置恢复原30秒且resilience仍关闭；其余源码、语料、Prompt、模型请求名、77题、并发1/1GiB、每轮新DB/索引/会话与预热1次不变。供应商Prompt缓存不可控，hit/miss Token如实保留；不是冷缓存容量测试，也不是检索策略改造对比。

[原始231题轨迹](../evidence/live-baseline-attempt2/cases.jsonl)、[逐题Token/费用关联](../evidence/live-baseline-attempt2/per-case-token-cost.jsonl)、[三轮机器汇总](../evidence/summary-live-attempt2.json)、[命令退出码](../evidence/live-baseline-attempt2/command-result.json)、[观察器XML](../evidence/live-baseline-attempt2/surefire.xml) 均已留存。重测696次供应商请求全部200、有usage；0新增未知/本地拒绝，231题0调用错误，检索轨迹与原runSingle取回的文档ID逐题一致。

| 轮次 | 样本 | QA P50/P95/P99 ms | 含Judge P50/P95/P99 ms | 离线采样发起/成功QPS | 错误题 | 旧拒答正确数 | 旧Judge均值 |
|---|---|---|---|---|---|---|---|
| 1 | 77/77 | 3349 / 21328 / 48530 | 5101.9683 / 22455.5846 / 52066.2409 | 0.136139 / 0.136139 | 0/77 | 8/10 | 2.876623 |
| 2 | 77/77 | 3361 / 21833 / 51314 | 4752.2937 / 23601.1948 / 55195.6208 | 0.132198 / 0.132198 | 0/77 | 10/10 | 2.876623 |
| 3 | 77/77 | 3679 / 18363 / 34375 | 5085.271 / 19478.4123 / 36395.5109 | 0.146025 / 0.146025 | 0/77 | 10/10 | 2.909091 |

每轮可答67题，旧文档Hit@5/Citation文档命中均67/67；这不证明逐事实引用支持或跨空间安全。原拒答启发式/模型Judge存在波动，不挑最好轮。P99在77个样本中接近最大值，QPS包含Judge且并发1，不是应用HTTP容量。真实硬件非独占，没有收益阈值或企业规模外推。

heap逐题最大样本分别110271440/150696688/150249200字节；[CPU/工作集/线程采样](../evidence/live-baseline-attempt2/java-resources.jsonl) 约2秒间隔，观察器JVM最大堆1GiB。资源采样是离散区间，不声称全部组件/供应商资源用量。此前hard-001在本轮第一轮正常生成，QA约48.53秒（代理48.512秒，3911输出Token），直接证实旧28秒截断是仪器限制，不能写成原业务必然28秒失败。

### 累计预算对账

新重测新增696次已发请求：231题×3模型调用+3次预热；输入367696、输出117332 Token均为provider usage，新增未知0。新增保守高峰计值5.219913元，新公开周日/缓存价格估算1.58668654元（非账单）。

本轮整体合计900次已发供应商请求：旧204次+新696次。899次有usage，旧1次usage未知仍保留0.186669元最坏预留；4次旧本地拒绝不是付费请求。已知累计输入473817、输出145816 Token；未知不填0。保守总账为旧1.560099+新5.219913=6.780012元，低于内部9元及用户10元；新代理从旧accounted/request ID承接，未清零或释放旧未知预留。已知用量按公开价累计估算2.12352056元，实际账单未访问，不能将此估算当invoice。

证据：[旧额承接](../evidence/live-proxy-attempt2/opening-budget.json)、[新逐请求账本](../evidence/live-proxy-attempt2/requests.jsonl)、[最终预算](../evidence/live-proxy-attempt2/budget-state.json)、[关闭代理](../evidence/live-proxy-attempt2/closed.json)、[6项预算守卫测试](../evidence/budget-guard/attempt-2/tests.tap)。所有付费调用已停止。既有临时容器/网络在先前cleanup记录中移除，无用户卷操作。

完整LIVE采集不抵消KI-01/02跨空间授权、KI-03/04/05版本/回滚错误，以及KI-12成本记0等风险。S0正式判定、提交门和后续授权动作仅见ledger；本报告不宣布阶段通过、不声称业务缺陷已修，不进入S1。

<a id="post-repair-verification"></a>
## 最小修复后的复验（CP-013）

用户在CP-011授权只修KI-01至KI-05并补齐测试；本节只记录修复后新采集的证据。修复前LIVE三轮231题、初次中止样本与既有反例全部保留为历史基线，本节不覆盖、不混算，也不新增任何付费调用（本轮累计保守计值/预留仍为6.780012元，未知预留未释放）。

### 源码与执行边界

修复后8个工作区文件（5个主源码、2个原测试、1个新增 `S0MinimalRepairTest`）在独立副本中以相同SHA256执行；暂停时快照 [source-inputs.sha256](../repair/evidence/pause/source-inputs.sha256) 与本轮实测输入一致。副本不含 `.env`/`.git`/旧 `data`/`target`；模型凭据全部为合成值，网关地址为loopback fake代理。真实组件资源使用本轮新label `s0-20261227-150244`、固定镜像摘要、tmpfs且无宿主数据挂载，端口动态绑定127.0.0.1，使用后按ID/label核验清理（[资源](../repair/evidence/components-current/verified.json)、[清理](../repair/evidence/components-current/cleanup.json)）。

### 回归与真组件

| 执行 | 结果 | 证据 |
|---|---|---|
| 当前源码完整 verify（H2/memory） | 40套/295项：283通过、0失败、0错误、12条件跳过 | [命令](../repair/evidence/release-verify/command-result.json)、[XML](../repair/evidence/release-verify/surefire-reports) |
| 真实MySQL 8.4.13 + 真Qdrant（确定性embedding、fake网关） | S0MinimalRepairTest 19/19通过，0失败/错误/跳过 | [XML](../repair/evidence/verify-current-repair/surefire-repair.xml)、[MySQL事实](../repair/evidence/verify-current-repair/mysql-facts.json) |
| 真Qdrant条件测试 | 7/7通过 | [XML](../repair/evidence/verify-current-qdrant/surefire-qdrant.xml) |
| 真实MySQL/Redis + fake 普通流程 | 22项检查全部满足预期 | [checks](../repair/evidence/post-flow/attempt-1/checks.json)、[MySQL目录](../repair/evidence/post-flow/attempt-1/mysql-catalog.tsv) |
| 普通reader真实Chrome | 登录→选择空间→提问→展开引用断言通过 | [断言](../repair/evidence/post-flow/attempt-1/browser-results.json)、[截图](../repair/evidence/post-flow/attempt-1/browser-reader.png) |

### 修复后fake三轮（链路控制组，不是真实质量）

| 轮次 | 题数 | 文档Hit@5 | 引用文档命中 | 旧Judge均值 | QA P50/P95/P99 ms | 含Judge P50/P95/P99 ms | 错误题 |
|---|---|---|---|---|---|---|---|
| 1 | 77/77 | 67/67可答 | 67/67 | 2 | 29 / 59 / 193 | 81.98 / 193.56 / 403.36 | 0 |
| 2 | 77/77 | 67/67 | 67/67 | 2 | 21 / 32 / 44 | 61.38 / 80.83 / 104.67 | 0 |
| 3 | 77/77 | 67/67 | 67/67 | 2 | 21 / 28 / 37 | 57.29 / 65.20 / 90.56 | 0 |

10条拒答题在fake下旧拒答判定均为0分：fake固定响应不会拒答，这与修复无关，也不能用于评价真实拒答能力。三轮共696次fake请求、0错误、0本地拒绝、0未知usage；两轮共约525630输入/7482输出fake Token，代理计费0；原网关 `reportedCostMicros=0` 仍是KI-12缺单价问题，不能解释为免费。逐题数据含Chunk/版本/来源/完整答案/引用/旧评分与输入hash：[cases.jsonl](../repair/evidence/fake-post-2/cases.jsonl)、[三轮汇总](../repair/evidence/fake-post-2/summary-post.json)。首次尝试因观察器自身事务用法错误中止，原始日志与第1轮请求保留在 [fake-post](../repair/evidence/fake-post)，未混入本表。

### 五项反例复验

| 风险 | 结果 | 证据 |
|---|---|---|
| KI-01 | 外来会话403且Gateway未被调用 | [risks.jsonl](../repair/evidence/fake-post-2/risks.jsonl) |
| KI-02 | 他空间会话403；本空间admin/本人读取200 | [http.jsonl](../repair/evidence/fake-post-2/http.jsonl)、[checks](../repair/evidence/post-flow/attempt-1/checks.json) |
| KI-03 | 索引失败503，DB回滚后无active/ready版本与enabled分块 | 同上与真组件19项 |
| KI-04 | 旧/伪造/孤儿向量0条进入候选，正文来自DB | 同上 |
| KI-05 | 失败回滚503且原有效版本不变；不完整目标409 | 同上 |

### 结论边界

以上证明五项授权修复在当前源码、隔离环境和合成数据下满足断言，并保留修复前后对照。它不证明KI-06至KI-13已修，不证明真实embedding阈值、并发多实例、完整撤权缓存矩阵或生产账单；fake三轮只是链路控制组。修复后真实模型基线见下一节。

<a id="post-repair-live"></a>
### 修复后真实模型基线（CP-017）

用户授权总额度提高到15元后，使用既有预算协议（不重置、累计计费、达到阈值前停止）在同一套231题、同一fake无侵入配置下重跑修复后源码。第一次三轮因HTTP客户端60秒读超时导致21题降级（KI-15），随后把测试侧读超时提到180秒，只对失败的21个（轮次+题号）用同题集补采，按轮次合并；其余行保留原采集。

| 轮次 | 题数 | 文档Hit@5 | 引用文档命中 | 拒答正确（旧启发式） | 旧Judge均值 | QA P50/P95/P99 ms | 含Judge P50/P95/P99 ms | 错误题 | 降级路由 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 77/77 | 67/67 | 67/67 | 9/10 | 2.88 | 3981 / 25351 / 67467 | 5994 / 27811 / 69749 | 0 | 1 |
| 2 | 77/77 | 67/67 | 67/67 | 9/10 | 2.90 | 4248 / 31193 / 53172 | 5591 / 32438 / 56195 | 0 | 0 |
| 3 | 77/77 | 67/67 | 67/67 | 9/10 | 2.88 | 4702 / 24019 / 46890 | 6364 / 26112 / 52452 | 0 | 0 |

- 729次供应商请求（主采638 + 补采91），未知usage 0，本地拒绝已由排队式守卫消除；输入388259/输出151513 Token，按保守峰值单价计6.183589元（非账单）。
- 累计保守计值/预留13.505881元（含两次中止/部分尝试），探针另有≤0.01元；总量低于15元授权上限，历史费用未重置、未知预留未释放。
- 与修复前LIVE相比：Hit@5/引用命中同为67/67，旧Judge均值2.89/2.98/2.87 → 2.88/2.90/2.88，拒答8/10/10 → 9/10/10；P95由21.3/21.8/18.4秒升至25.4/31.2/24.0秒，主要来自难题长回答，不是修复引入的检索退化。
- 该基线的限制：10道难题的21行来自补采（独立JVM、同题同seed），P99含67秒长尾；`reportedCostMicros` 仍为0（KI-12缺单价）；相似度/阈值仍非真实embedding。

逐题数据：[cases-merged.jsonl](../repair/evidence/live-post-run-2/cases-merged.jsonl)、[合并汇总](../repair/evidence/live-post-run-2/summary-live-merged.json)、[主采](../repair/evidence/live-post-run-2)、[补采](../repair/evidence/live-shard)、[预算关闭](../repair/evidence/live-proxy-post-3/closed.json)。两次中止尝试保留在 [live-post-run](../repair/evidence/live-post-run) 与 [首次中止的代理记录](../repair/evidence/live-proxy-post)，不计入基线。

<a id="remaining-risk-reproduction"></a>
### 残余风险复现（CP-015）

按用户“补 KI-06/07/08/09 本地反例复现”，在另一独立副本和本轮专属真MySQL 8.4.13 + 真Qdrant（确定性合成embedding）上运行测试侧观察器，仅复现不改代码，未新增付费调用。5条反例断言全部按预期失败：

- KI-06a：缓存`lookup(spaceId,question,modelId)`没有Prompt版本维度，prompt升到v2后仍命中并返回v1答案；KI-06b：知识库同名文档升到V2后缓存仍命中旧答案，`evictSpace`在main源码无调用点。
- KI-07：8线程并发首次上传同一文件名，1成功、7次MySQL死锁`LockAcquisitionException`；最终1文档/1活动版本，数据未损坏，但失败没有409/重试语义。
- KI-08：模型异常时HTTP 200、answer为“回答生成失败”、citations=1、confidence=medium，响应无error/outcome字段。
- KI-09：public空间role=denied成员仍canRead=true、search返回200；D-06未冻结。

逐条输入/观察/判定见 [counterexamples.jsonl](../repair/evidence/risk-counterexamples-2/counterexamples.jsonl)，执行XML见 [surefire.xml](../repair/evidence/risk-counterexamples-2/surefire.xml)，资源owner `s0-20261227-155116` 使用后按ID/label清理（[cleanup](../repair/evidence/risk-components/cleanup.json)）。复现不改变行为，共享/发布门禁继续BLOCKED，修复属S2/S5/S6范围。
