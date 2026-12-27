# S0 隔离基线运行说明

与 [初始环境](environment-manifest.json)、[源码/输入hash](source-inputs.sha256)、[运行报告](../eval/baseline-report.md) 配套。最新授权/停点只查ledger。CP-005记录LIVE合计10元和预冻结协议，CP-008保留上游超时后的未知费用预留；不能清零账本或把部分轮次改称完整。

## 固定输入与隔离

从实际仓库根核对git root/status/branch/HEAD和189项SHA256。原源码base为fbaf129126d2351cfac40422e10085f36ce71864，原src/pom/测试/期望答案均未改。JDK21.0.11、wrapper Maven3.9.16；初始manifest的not_measured代表初始时点，不代表后续未运行。运行目录见run-session.json，每次复现新建目录，不复用旧data/target/.env/.git或客户数据。

只复制git ls-files列出的src、pom、wrapper、eval_set和既有docs/demo-data，逐项比对hash。run-maven.mjs只转发系统必要环境，应用收到合成凭据和loopback端点。不要执行原run-eval-local/verify-docker/run-cache-it脚本，它们会读取.env或复用共享资源。原application.yml默认是文件H2，禁止直接启动。

两个Java观察器仅复制到独立副本src/test/java/com/kbqa/eval，原src不增加文件。S0EvidenceTest反射调用原EvalRunner.runSingle，再从真实消息/引用存储补齐完整答案/证据；S0TransactionalFaultTest保留原Spring事务代理并注入故障adapter。原测试先执行verify，条件probe显式关闭；真实Qdrant测试仅连接整实例证明本轮所有的目标。

## 本次执行入口

| 文件 | 用途 |
|---|---|
| run-maven.mjs | node入口：隔离副本路径、独立输出路径、Maven目标、显式参数；保留每次退出码与日志；PowerShell的-D含点参数须整体引用 |
| prepare-components.ps1 | 固定本轮镜像ID、owner label、CPU/内存、tmpfs；不操作原compose/已有卷 |
| budget-proxy.mjs / budget-proxy.test.mjs | 预算代理与5项守卫测试；先fake，再经LIVE授权执行 |
| S0EvidenceTest.java | 三轮逐题采样、真实本机HTTP、合成跨空间反例 |
| S0TransactionalFaultTest.java | 有Spring事务的索引/删除/回滚故障反例 |
| run-component-flow.mjs / browser-flow.mjs | 原jar连接本轮MySQL/Redis、普通HTTP与真实浏览器reader流程，模型仅fake |
| sample-java.ps1 | 由运行PID及祖先命令核验归属后采CPU/工作集/线程，不采其他Java进程 |
| summarize-evidence.mjs | 原始逐题/代理账本关联，分fake/LIVE/中止，不把网关记0当免费 |
| cleanup-components.ps1 | 按原记录ID/name/owner和挂载复核后只删除本轮临时容器/网络，停止本轮代理，不删证据或用户卷 |
| repair/run.mjs | 修复侧复跑入口：同wrapper Maven 3.9.16直接JVM，拒绝覆盖已有证据目录，检查BUILD SUCCESS |
| repair/resources.ps1 | 修复侧资源建/删，`-OutputDir` 指定本轮独立证据目录，拒绝复用旧verified.json |
| repair/S0PostRepairEvidenceTest.java | 修复后观察器：原77题×3轮fake轨迹、HTTP隐私断言、KI-01/03/04/05反例；只复制进隔离副本编译 |
| repair/run-post-flow.mjs | 修复后原jar连接本轮MySQL/Redis的22项普通HTTP流程 + Chrome reader断言，模型仅fake |
| repair/summarize-post.mjs | 修复后fake三轮汇总；按本轮attempt起止分离失败尝试，不混合 |

修复后复验的固定顺序：建新副本并核对源码hash → 新owner资源（禁止旧ID/端口）→ `test -Dtest=S0MinimalRepairTest`（真MySQL+Qdrant）与 `-Dtest=SemanticCacheQdrantTest` 分开执行 → 新fake代理下 `-Dtest=S0PostRepairEvidenceTest -Ds0.mode=fake -Ds0.rounds=3` → `package -DskipTests` 后运行普通流程与浏览器 → 汇总、按ID/label清理、更新报告与ledger。源码未变时不必重复已通过的完整H2 verify；改动后必须重跑受影响回归并记录新hash。禁止同时复用同一个 `target` 启动多个Maven任务。

真实资源ID/端口见verified-resources.json，是历史运行证据，不可直接复用。内部bridge未提供宿主映射时新增本轮专属host bridge并关闭egress masquerade；所有端口只绑定127.0.0.1。MySQL数据目录、Qdrant存储和Redis目录为tmpfs，无宿主数据挂载；SQL/schema和计数在清理前留档。没有在用迁库、owner切换或在途请求切换。

## 预冻结协议与边界

本机Windows11/16逻辑CPU/物理内存16405549056字节，非独占；单测试JVM最大堆1GiB、请求并发1、现有77题，fake/LIVE各计划3轮，每轮新DB/内存索引/会话并预热1次。JIT与宿主缓存保留，不称整机冷启动。原温度0.7，未新增随机种子或改Prompt/期望；真实模型别名不保证不可变快照。

分位nearest-rank第ceil(p*n)项，分开QA耗时与含两次Judge的采样耗时；超时/失败不丢弃。首轮LIVE的独立CPU采样器晚于最初若干题启动，CPU不是全轮；逐题heap/thread覆盖已采样题。无性能收益阈值、不作企业规模外推。fake完整3轮；LIVE只有首轮68题，不具备完整重复性能基线。正式成绩/限制见报告，验收判定仅在ledger。

## LIVE费用和逐题关联

采用现有DeepSeek官方供应商，项目外代理只接受固定域名的文字非流式请求，按输入UTF-8字节上界加余量与max_tokens输出上界串行预留；内部9元安全阈值、用户10元硬上限。unknown保留预留并halt，停止真实请求。不得重置后重新花10元。QA/Judge/预热/canary/重试/备用合计；没有embedding凭据，memory检索与fake embedding的Qdrant组件验证单列。

价格核验来源为 [DeepSeek官方价格表](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/)，日期2026-12-27。日志actualPeakTariffMicros表示“实际Token按保守高峰价计值”，不是账单。周日公开价及缓存Token可计算估算值；超时请求费用仍unknown，账单未访问。fake费用为0，不能将代理fake模式中的虚拟预算计值当真实费用。

网关createdAt窗口在fake毫秒边界可能遗漏/重复，不能当计费权威。汇总按串行原runSingle的QA→Judge→Judge序列、模型名及时间窗口关联代理ID。完整3调用才合计每题Token；最后中断题Token=null，保留未知预留。LIVE四次本地拒绝不计供应商请求；fake后续组件请求不混入三轮评测。原文档Hit@5不等于Chunk Recall，原Citation命中不等于逐事实支持；无qrels/人工标注的指标保持unknown。

浏览器使用Playwright1.66.1和本机Chrome，headless、临时profile，只放行本机应用origin。reader真实登录、选空间、提问、展开引用；认证Token不写证据。首次networkidle等待超时、首次缺file夹具导致500的证据均保留，合法请求和DOM就绪/元素断言另行重验。

## 失败与恢复

原业务不修复；权限/版本反例阻断共享/发布。没有将成功构建或观察器退出0当业务通过。恢复需重核全部输入/实际Git，承接未知费用预留，明确超时/deadline方案；业务修复须另列最小授权。测试专属资源清理按cleanup记录，用户数据/历史报告不动。未满足阶段强制断言不提交WIP、不进入S1。

完整LIVE重测及对账见 [报告尾部](../eval/baseline-report.md#live-retest)。CP-009在重测前纠正人为28秒截断，代理改62秒对齐原HTTP60秒；读取旧halted账本承接1.560099元，不清零、不释放旧未知预留。三轮231题完整采集后代理关闭，最终保守总额6.780012元。初次中止与新重测分别保存，不能把仪器修正当业务策略提升。snapshot-deliverables.mjs仅在观察器退出、代理关闭后生成交付hash和精确工作区清单；ledger/README及索引自身避免自引用哈希。
