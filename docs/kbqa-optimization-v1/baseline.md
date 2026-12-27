# 只读源码依据与未核实项

本文件记录规划时的静态核查，不是S0运行基线。实际Git与未提交现场只在 [ledger CP-001](ledger.md#cp-001) 保存。源码定位以实际仓库根为起点，均为代码事实或风险推断，不能据此声称测试已通过。

## 入口与实现证据

| 编号 | 源码位置/符号 | 已读事实及规划含义 |
|---|---|---|
| B01 | pom.xml | Java21、Boot3.4.4、Spring AI1.0.0、Resilience4j2.2.0；含H2/MySQL、Qdrant、Redis、JPA。没有要求换栈。运行JDK和依赖解析尚须S0核验。 |
| B02 | kb/KnowledgeBaseController.java 的上传、回滚、search入口；kb/KnowledgeBaseService.java 的 uploadDocument/rollbackToVersion/searchChunks | 上传为同空间同名文档追加版本；逐个停用旧版本/Chunk，标ready再调用indexToVectorStore；外部索引异常被捕获为non-fatal。DB事务不覆盖Qdrant，失败激活风险须通过反例验证。 |
| B03 | KnowledgeBaseService.searchChunks/chunkFromDocument/searchChunksFromDb | 向量请求显式过滤space_id；返回转换为Chunk并设enabled=true，未在这条路径重新核验DB活动版本；空结果/异常回落到DB enabled Chunk。旧向量删除失败的正确性不能仅靠删除保证。 |
| B04 | kb/KbQaController.ask → kb/KbQaService.ask → ModelGateway.call | 主问答链已走统一网关；KbQaService以字符集合重合计算topScore/confidence和Citation.score，并非保留真实向量分数；召回Chunk全部形成引用，不能等同逐事实支持校验。 |
| B05 | KbQaService.ask 的history查询；kb/repository/KbMessageRepository.findByConversationIdOrderByCreatedAtAsc | 服务内部按conversationId取历史；控制器接受传入conversationId。单看读取接口过滤不足以证明写入/Prompt组装隔离，须S0/S5核验跨空间和跨用户复用ID反例，不把风险推断写成已证实泄露。 |
| B06 | kb/PermissionService；KnowledgeBaseController；KbQaController | 已有public/private、reader/writer/admin/denied和多处服务端权限校验；引用读取校验消息owner或空间admin，反馈也校验消息归属。需保留并扩展，不能描述成“完全没有权限”。 |
| B07 | gateway/ModelGatewayImpl.call/callEntity/stream、ResilienceSupport、PromptTemplateService、UsageRecorder | 已有主备、韧性、Prompt及用量相关实现；三种调用语义、超时取消、错误分类和真实效果须运行验证；S6是完善和验证，不是新建网关。 |
| B08 | gateway/SemanticCacheService.lookup/store/spaceFilter/cacheKey | 元数据含空间、模型、Prompt、TTL；lookup过滤按空间+模型，写入cacheKey带Prompt信息。当前接口不能单凭键存在证明权限epoch、活动知识指纹或Prompt版本在命中时全匹配，需S2/S5/S6统一契约。 |
| B09 | kb/entity/Document、DocumentVersion、Chunk；对应Repository | 文档唯一约束space_id+filename；版本唯一document_id+version_no；active/parseStatus和Chunk.enabled并存。未看到数据库“每文档至多一个active”约束；生产实际DDL、锁、外键/触发器/隔离级别未核验。 |
| B10 | src/main/resources/static/index.html；eval/EvalRunner、EvalCase、EvalReport；eval/README.md | 已有静态UI、离线评测及历史报告。旧README和历史统计不是本轮运行成绩；Hit@5文档命中与Chunk级Recall@5不能混用。已有评测播种有写操作，不能直接在在用库复跑。 |
| B11 | api/ChatController 的agent/orchestrate入口；api/AgentController；rag/RagController | 已存在通用Agent与编排路由；Legacy RAG受legacy.rag.enabled条件控制。并非所有Agent都是无入口实验类，但OTA政策任务持久化/审核是否可用未验证；不能宣称已实现S8。 |
| B12 | docker-compose.yml；src/test/resources/application.yml；.github/workflows/ci.yml | compose含MySQL8.4、Qdrant latest、Redis7-alpine，固定容器名与持久卷；测试配置H2内存；CI声明JDK21、secret scan和mvnw verify。声明不等于运行通过，真实组件覆盖尚待S0。 |

上表Java路径前缀均为 src/main/java/com/kbqa/，除另注明。精确核查入口/方法名可用 rg -n；不得将本包根误当源码根。

## 限制与S0补查

未启动服务、Docker、数据库或外部模型；未执行Maven、Eval、压测或迁移；未读取.env内容。部署版本、实际DDL、共享锁/触发器、数据库隔离、Qdrant镜像摘要、Redis运行状态、外部模型固定版本及单价均未验证。S0要从真实入口逐条跟到SQL/外部调用，并区分配置声明、mock结果和真实运行。

未统计或继承旧报告通过数量，未将既有报告当成本轮证据。公开法规摘要不作为已核验法律结论；S1只在获准范围内重新核验来源/日期与模拟声明。本轮不联网收集政策，也不生成新语料。
