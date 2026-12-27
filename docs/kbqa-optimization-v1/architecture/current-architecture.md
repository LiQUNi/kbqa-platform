# S0-A 当前实现核查

本报告保留 [工作卡 CP-003](../ledger.md#cp-003) 时点的静态核查，源码输入见 [哈希清单](../baseline/source-inputs.sha256)。下文静态部分不包含后续运行结果；后续数据库目录、HTTP、模型和基础设施证据见 [基线报告](../eval/baseline-report.md)。验收判定只维护在 ledger。

## 入口与数据流

源码链接以本文件位置解析，符号名用于重新定位；不将目标 architecture 的拟议契约描述为已上线。

```mermaid
flowchart LR
  UI[静态 index.html] --> AUTH[JWT / API Key / 限流]
  AUTH --> KBC[KnowledgeBaseController]
  AUTH --> QAC[KbQaController]
  KBC --> PERM[PermissionService]
  QAC --> PERM
  KBC --> KBS[KnowledgeBaseService]
  QAC --> QA[KbQaService]
  QA --> KBS
  KBS --> DB[(JPA DB)]
  KBS --> VS[memory 或 Qdrant]
  QA --> DB
  QA --> GW[ModelGateway]
  GW --> LLM[主备模型]
  GW --> CACHE[Qdrant 语义缓存]
  GW --> USAGE[用量 / Prompt / 路由]
  EVAL[EvalRunner] --> KBS
  EVAL --> QA
  EVAL --> GW
```

| 入口与调用者 | 实际服务/持久层/外部依赖 | 输出和失败边界 |
|---|---|---|
| [index.html](../../../src/main/resources/static/index.html) 的 api、sendMessage、addKBMessage；POST `/api/kb/spaces/{spaceId}/ask` | [KbQaController.ask](../../../src/main/java/com/kbqa/kb/KbQaController.java) 取服务端userId、canRead；允许客户端conversationId；调用 [KbQaService.ask](../../../src/main/java/com/kbqa/kb/KbQaService.java) | messageId、answer、confidence、topScore、conversationId、citations；空问题400，未登录401，无读权403。引用DTO再查文档/版本/Chunk；UI展示“置信度”。**修复后**：已有会话若属于其他space或user，在任何写库/建Prompt前返回403；历史查询本身按space+conversation+user限定（KI-01，[CP-011](../ledger.md#cp-011)局部契约）。 |
| POST `/api/kb/spaces/{spaceId}/documents` | [KnowledgeBaseController.uploadDocument](../../../src/main/java/com/kbqa/kb/KnowledgeBaseController.java) canWrite → [KnowledgeBaseService.uploadDocument](../../../src/main/java/com/kbqa/kb/KnowledgeBaseService.java) → Document/Version/Chunk Repository → VectorStore.add | MultipartFile；10MB服务上限，空文件/文本拒绝；PDF逐页读取后合并，其他按UTF-8。按空间+文件名追加版本，文档行加PESSIMISTIC_WRITE锁。**修复后**：新版本先inactive、Chunk先disabled，外部索引成功后才在DB事务内停旧启新；索引失败返回503并回滚DB，旧有效版本保留（KI-03）。旧向量删除失败只记告警，检索以DB有效版本为准（KI-04）。没有请求幂等键；同内容直接上传仍可能追加版本。 |
| POST `/api/kb/documents/{documentId}/rollback/{versionNo}` | Controller解析文档空间、canWrite → rollbackToVersion → versionRepo、chunkRepo、VectorStore.delete/add | **修复后**：先锁文档行，校验目标版本ready且分块数量/归属/内容完整，重索引成功后才停旧启新；索引失败503、目标不完整409，原有效版本保留。记录rollbackFromVersion，不创建新的版本号（KI-05）。 |
| GET `/api/kb/spaces/{spaceId}/search?query=...&topK=5` | canRead → searchChunks → space_id向量过滤；空/异常 → searchChunksFromDb → findBySpaceIdAndEnabledTrue | 返回chunkId/documentId/versionId/content/chunkIndex/heading/pageNumber；DB回落按字符相似度排序。**修复后**：向量结果的chunkId必须回读DB原文，并核验space/document/version、enabled、active、ready及唯一活动版本；metadata载荷不能替代DB原文，旧/伪造/孤儿向量被丢弃（KI-04）。接口仍没有source/原始score。 |
| GET messages、GET citations、POST feedback | getMessages(spaceId, conversationId)先按请求space校验会话归属；Controller再检查读权、owner或admin；引用和反馈通过messageId查DB并核对owner/space | **修复后**：会话属于其他space时403；本空间admin保留读取权限，普通用户只能读本人消息（KI-02）。反馈thumbs限定up/down/comment。 |
| POST spaces、GET spaces/documents/versions、成员增删 | KnowledgeBaseController → PermissionService → SpaceMemberRepository、KnowledgeSpaceRepository；创建者设空间admin | public先于denied判断canRead；private/team依赖成员角色；canWrite限writer/admin。PermissionRule实体存在，但本次PermissionService链不使用PermissionRuleRepository。 |
| [EvalApplicationRunner](../../../src/main/java/com/kbqa/eval/EvalApplicationRunner.java) 或 [AdminEvalController](../../../src/main/java/com/kbqa/api/AdminEvalController.java) | [EvalRunner.run](../../../src/main/java/com/kbqa/eval/EvalRunner.java) → seedSpacesAndDocuments/ensureDocument → upload；runSingle → search、ask、Judge网关 | 默认播种，按哈希跳过已有内容，报告写eval/reports。直接调用服务不能证明普通用户HTTP授权。Judge每题两轮，不能在无LIVE预算时执行原脚本。 |

## 问答时序与事实语义

ask在事务内先做会话归属校验，保存用户消息，再按space+conversation+user取历史，截取最近20条并排除当前消息和部分失败文本；检索Top5。无Chunk返回low拒答；有Chunk时render内置/DB Prompt，通过 [ModelGatewayImpl.call](../../../src/main/java/com/kbqa/gateway/ModelGatewayImpl.java) 生成。模型异常转为“回答生成失败”文本继续保存，不抛出依赖错误状态。随后每个召回Chunk均落Citation，再保存助手消息。HTTP成功和引用存在不能证明生成成功或逐事实支持。

topScore/Citation.score为字符token集合重合度，confidence用0.6/0.3阈值和Chunk数分级；不是模型答案概率，不是向量分数。PDF合并文本后按500字符/100重叠切分，当前splitIntoChunks未设置真实页码；不能补造来源定位。

网关已有call/callEntity/stream、主备路由、ResilienceSupport、PromptTemplateService、UsageRecorder及指标，S6并非新建网关。同步/结构化/流式的重试和超时效果尚未验证。SemanticCacheService仅qdrant模式启用，独立collection；lookup按space+model、TTL/相似度查询，写键含Prompt版本；lookup参数不含请求Prompt版本、知识指纹、permissionEpoch，写键不能替代命中时重验。相关风险见 [known-issues](../known-issues.md)。

## JPA声明与SQL边界

下表来自 [kb/entity](../../../src/main/java/com/kbqa/kb/entity)、[gateway/entity](../../../src/main/java/com/kbqa/gateway/entity)、[user/entity](../../../src/main/java/com/kbqa/user/entity)。这是注解声明清单，不是实库DDL导出。Repository为Spring Data派生查询，不编造实际执行SQL或优化器计划。

| 声明表 | owner / 约束与查询 |
|---|---|
| kb_space | 空间事实；KnowledgeSpaceRepository.findAll/findById |
| kb_space_member | 成员角色；space_id,user_id普通联合索引；findBySpaceIdAndUserId。不是声明唯一键 |
| kb_permission_rule | 规则实体；space_id索引；当前PermissionService未消费 |
| kb_document | 文档；唯一(space_id,filename) |
| kb_document_version | 版本；唯一(document_id,version_no)，active默认true，parseStatus默认parsing；未声明单active约束或@Version |
| kb_chunk | 原文分块；space_id,version_id联合索引及document_id索引；enabled用于DB回落 |
| kb_message | 消息；conversation_id、space_id、user_id索引；**修复后**历史按space_id+conversation_id+user_id派生查询，会话归属另有exists校验 |
| kb_citation | 引用；message_id、space_id索引；findByMessageId |
| kb_feedback | 反馈；message_id、space_id索引；findBySpaceId |
| app_user | 用户；username字段unique；密码哈希，不列值 |
| prompt_template | Prompt版本；唯一(template_key,version)；活动选择由服务实现 |
| model_route_config | 模型路由；唯一route_key |
| llm_usage_record | 用量；created_at、space_id/created_at、model_id/created_at索引 |

实体间主要以字符串ID关联；本次未在这些实体发现关系映射注解。MySQL 8.4.13真实DDL/约束/索引已在本轮隔离实例留档（[schema](../repair/evidence/post-flow/attempt-1/mysql-schema.sql)、[catalog](../repair/evidence/post-flow/attempt-1/mysql-catalog.tsv)、[修复测试事实](../repair/evidence/verify-current-repair/mysql-facts.json)），触发器/函数为空；正式环境的额外键与权限仍不能由此推断。application.yml声明ddl-auto=update，默认持久H2路径为./data/agentdb，不能直接启动作为隔离环境。

## 通用能力和未实现边界

[ChatController](../../../src/main/java/com/kbqa/api/ChatController.java) 提供simple/stream、agent/{agentName}、orchestrate、history等；[AgentController](../../../src/main/java/com/kbqa/api/AgentController.java) 提供health/models/list；[ToolController](../../../src/main/java/com/kbqa/api/ToolController.java) 提供工具入口。其调用链独立于KBQA，不能据此认定具有OTA审核任务。管理Prompt/模型/用量/Eval入口单独存在；[JwtAuthFilter](../../../src/main/java/com/kbqa/user/JwtAuthFilter.java) 解析服务端身份，[SecurityConfig](../../../src/main/java/com/kbqa/config/SecurityConfig.java) 配置安全链、API Key和限流。这里只核对实现，未运行授权回归。

[RagController](../../../src/main/java/com/kbqa/rag/RagController.java) 仅legacy.rag.enabled=true注册，默认关闭；Legacy绕过空间隔离，不能为测试便利开启。未发现本计划S8定义的持久政策核查任务、审核状态机或只读业务allowlist已接入；通用Agent目录不等于S8能力验收。

## 环境和重建缺口

JDK/Maven初始版本及配置声明见 [manifest](../baseline/environment-manifest.json)；安全重建步骤见 [runbook](../baseline/runbook.md)。初始盘点中compose固定名称/卷、Qdrant latest，没有资源owner证据，因此未运行compose或访问现有DB。

后续在独立tmpfs容器内由原应用生成13张MySQL表，参见 [DDL](../evidence/component-flow/attempt-2/mysql-schema.sql)、[目录/索引/权限/隔离级别](../evidence/component-flow/attempt-2/mysql-catalog.tsv)、[已核验资源](../evidence/components/verified-resources.json)。这补充真实MySQL8.4.13/REPEATABLE-READ证据，不反推用户在用库DDL。普通reader浏览器与API对照、Qdrant替身embedding集成和Redis真实会话持久化证据在基线报告独立列出。
