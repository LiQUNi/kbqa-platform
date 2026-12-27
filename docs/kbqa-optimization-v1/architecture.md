# 共用架构、数据所有权与契约

## 现状、过渡和目标

现状链：静态UI → KbQaController → KbQaService → KnowledgeBaseService检索 → ModelGateway → 答案/引用持久化；入库链为Controller → KnowledgeBaseService → JPA和VectorStore。通用Chat/Agent/Legacy入口独立存在，不允许绕过业务权限。

过渡期保留单体和现有DTO，先增加内部证据候选与运行快照，再扩展检索策略；新字段先扩展后回填/核验，旧字段经兼容适配同步。目标链为认证/授权 → 读取知识与权限快照 → 可选rewrite → dense/bm25 → RRF/rerank → 权限及有效版本二次校验 → 证据充分性 → 网关生成 → 引用校验 → 输出。缓存命中也经过同等上下文校验。新增检索实现通过配置开关可退回合格dense路径。

临时适配器只允许把旧Chunk/score DTO映射到明确语义新DTO；S4前完成前端展示迁移，S7前在调用方盘点、回归和决定记录后退役。旧路径不能绕过授权和活动版本校验。基础设施失败时允许显式降级到受授权DB搜索，禁止把降级标成向量命中。

## 数据owner与不变量

| 事实 | 唯一owner | 派生消费者与不变量 |
|---|---|---|
| 空间、成员、授权版本 | DB权限服务 | 检索/缓存/历史/引用/工具都用服务端解析的上下文；不能信任客户端userId/space声明。 |
| 文档及活动版本 | DB文档领域 | 向量/BM25只投影；每文档至多一个活动版本，未完成索引不激活。 |
| Chunk、内容hash、原文位置 | DB/获准原件存储 | 索引载荷不得作为唯一证据；缺失字段不能补造页码。重切分保留旧定位映射。 |
| 候选排名 | 各检索策略 | denseScore、bm25Score、rrfRank、rerankScore分列；缺失为null，不填0伪造测量；source标明DB降级。 |
| 消息与引用 | DB消息领域 | conversation绑定空间与owner；message/citation不允许客户端仅换ID访问。 |
| Prompt/模型/计费 | 网关/不可变Prompt版本 | 每请求固定实际使用版本，cost单位/币种/单价版本明确，unknown不写成0。 |
| 缓存 | 可重建派生存储 | 同scope、知识指纹、权限epoch、Prompt、模型/embedding/策略版本才可命中；查不到可信上下文则miss。 |
| 任务/审核（S8） | DB任务领域 | taskId稳定，幂等键绑定owner和输入hash，工具只读，审核不触发业务写。 |

## 共用内部上下文及错误

拟议内部 RequestContext = requestId、服务端userId、spaceId、authorizationScope、permissionEpoch、knowledgeFingerprint、Prompt ID/version、模型/embedding/config版本、deadline。此处不是已上线API。外部接口沿用已存在的/api/kb路径，新增路由必须先在阶段设计中冻结，不能在报告称为已上线。

ID采用现有稳定字符串，不能用标题/文件名替代documentId/versionId/chunkId。时间新增字段以UTC ISO-8601存储，业务时区/闭开区间由决策冻结。金额使用十进制精确表示及currency，规则计算注明单位与舍入，不使用二进制浮点作钱款判定。知识查询不执行资金操作。

错误目标区分BAD_INPUT、UNAUTHENTICATED、FORBIDDEN、NOT_FOUND、CONFLICT、INDEX_NOT_READY、DEPENDENCY_UNAVAILABLE、DEADLINE_EXCEEDED、RATE_LIMITED及SAFE_ABSTENTION原因；普通HTTP响应建议映射400/401/403/404/409/503/504/429，具体兼容映射由S0盘点后在变更阶段冻结。错误不包含凭据/他人数据；禁止返回HTTP成功并伪装业务成功。现有中文失败文本保留兼容时必须新增机器可判状态。

## 快照、一致性与旧执行者

S2设计需定义请求读取活动版本的线性化点、返回前二次校验点、版本变更后的有限重试/安全退出及缓存epoch。建议以DB活动指针+generation/CAS进行单写切换；旧索引worker只能回写自己的generation，不能覆盖后来激活。查询不要求跨DB/Qdrant事务，但候选必须经DB验证。权限快照与撤权需同等处理，不因缓存命中省略重验。

未冻结D-03/D-06前，不实施状态迁移/在用切换。新版本切换及撤权期间已生成答案是否允许返回必须有明确规则；默认建议返回前变化即重验或安全拒绝，禁止悄悄回旧政策。有限重试耗尽报告状态变化冲突。

## 部署与观测

角色包括应用进程、索引/对账worker（可在同体内异步但需明确故障恢复）、MySQL、Qdrant、Redis、可选BM25实现、模型stub/获准LIVE以及S7监控。H2/memory只证明其测试层；不能替代MySQL唯一性/锁、Qdrant过滤与Redis撤权测试。日志记录关联ID、配置/快照版本、阶段耗时和错误分类，不记录原始凭据和完整敏感Prompt。指标标签只使用有界维度，用户/问题ID放脱敏Trace而非Prometheus标签。
