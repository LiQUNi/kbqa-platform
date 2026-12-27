from pathlib import Path
import json, collections
from docx import Document
from docx.shared import Inches, Pt, RGBColor
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.enum.text import WD_ALIGN_PARAGRAPH

ROOT=Path('D:/project/ai-agent')
OUT=ROOT/'work/interview-doc'
repo=ROOT/'ai-agent'
evidence=ROOT/'work/resume-evidence/20261217-023120358'

def lines(p):
    return [json.loads(s) for s in p.read_text(encoding='utf-8-sig').splitlines() if s.strip()]
report=json.loads((repo/'eval/reports/eval-report-post-upgrade-v2.json').read_text(encoding='utf-8-sig'))
cases=report['cases']; ans=[x for x in cases if not x['refusalCase']]; ref=[x for x in cases if x['refusalCase']]
assert len(cases)==77 and len(ans)==67 and len(ref)==10
assert sum(bool(x['retrievedDocIds']) and x['retrievedDocIds'][0] in x['expectedDocIds'] for x in ans)==65
assert sum(any(d in x['expectedDocIds'] for d in x['retrievedDocIds']) for x in ans)==67
assert sum(x['refusalCorrect'] for x in ref)==10
sync=lines(evidence/'raw/gateway-sync.jsonl'); events=lines(evidence/'raw/gateway-events.jsonl')
checks={}
for mode in ['B','C']:
    for scenario in ['primary-5xx','primary-timeout']:
        rows=[r for r in sync if r['measured'] and r['mode']==mode and r['scenario']==scenario]
        ids={r['id'] for r in rows}
        count=sum(e['event']=='stub-received' and e['id'] in ids for e in events)
        assert len(rows)==30 and all(r['valid'] for r in rows)
        assert count==({'B':60,'C':34}[mode])
        checks[f'{mode}/{scenario}']={'logical_requests':len(rows),'upstream_attempts':count}
v=lines(evidence/'raw/version-queries.jsonl')
assert len([r for r in v if r['scenario']=='normal'])==108
assert sum(r['stale'] for r in v if r['scenario']=='delete')==12
tx=lines(evidence/'raw/transaction.jsonl')[0]
assert tx['outerMessagesAfterRollback']==0 and tx['usageRowsAfterRollbackDelta']==1
(OUT/'verification.json').write_text(json.dumps({'historical':{'total':77,'answerable':67,'refusal':10,'first_doc':65,'any_doc_at_5':67},'gateway':checks,'transaction':tx},ensure_ascii=False,indent=2),encoding='utf-8')

# Each entry provides an interview answer, follow-up detail, and a precise scope note.
QA=[
('第一组：RAG 核心流程',[
('介绍一下这个项目，它解决了什么问题？',
'这是一个面向企业制度和团队知识文档的多知识空间问答系统。它主要解决三件事：文档分散、制度更新后新旧版本容易混淆，以及通用大模型回答缺少依据。我用 Java 21、Spring Boot 和 Spring AI 搭建知识库主链路，将知识空间、文档、版本、片段、引用和反馈建模，用户在获授权的空间里提问，系统先找相关片段，再调用模型生成带来源的答案。',
'文档侧支持同空间同名文件形成版本历史和回滚；模型侧用统一网关处理调用、主备路由、用量记录和可配置的稳定性保护。开发环境默认 H2 加内存检索，部署配置支持 MySQL、Qdrant 和 Redis。面试时可重点讲“版本是否有效”和“答案能否追溯”，不要只描述一次模型 API 调用。',
'这是仓库实现与本地实验，不具备真实企业用户量、生产 SLA 或线上收益证据。RAG 降低无依据回答的风险，不能保证答案一定正确。依据：S1、S2、S3。'),
('RAG 的完整工作流程是什么？从用户提问到最终生成答案，经历了哪些步骤？',
'我把流程分成文档入库和在线问答。入库时先校验并解析文件，找到同空间同名文档，创建版本，按 500 字符、100 字符重叠切块，将片段和版本元数据落库，再写检索索引。Qdrant 模式由 EmbeddingModel 将片段编码为向量。在线提问时，控制器先检查空间读取权限并隔离会话，业务服务保存问题、读取历史，再按空间检索最多 5 个片段。',
'没有片段时直接提示未找到相关内容；有片段时按 [1]、[2] 编号拼接上下文和历史，渲染当前 Prompt 模板，交给 ModelGateway 生成。最后保存助手消息和片段引用，并返回答案、引用、置信度等信息。向量检索为空或异常时会回退到数据库已启用片段的文本相似度检索。',
'当前 KB ask 是同步返回；SSE 在普通聊天入口。当前向量查询只显式过滤 space_id，版本有效性主要依赖旧索引删除，不能把理想中的版本二次校验说成已实现。依据：S1、S2、S4、S9。'),
('Embedding 是什么？为什么需要将文档和用户问题转换为向量？',
'Embedding 是把文本映射成一组数值，使检索系统能在同一个向量空间里比较问题与文档片段的语义相近程度。这样即使用户没有复用原文关键词，也有机会找到相关条款。文档向量通常在入库时计算，问题向量在检索时计算，再按配置的相似度度量查找近邻。相似只表示相关程度，不代表条款真实、现行或适用。',
'文档和查询要使用兼容的 Embedding 模型、维度和预处理方式，换模型通常需要重建索引。相似度检索后还需要权限、空间和版本约束。Embedding 与生成模型是两类职责，不能把 DeepSeek 的生成接口直接当成项目已经验证的向量接口。',
'本项目 Qdrant 配置接收 EmbeddingModel；默认 InMemoryVectorStore 实际使用字符／词项集合相似度，没有调用外部 Embedding。已有内存实验不能证明真实语义向量召回效果。返回的 topScore 也由文本词项相似度重算，并非直接采用 Qdrant 分数。依据：S2、S4。'),
('Qdrant 是什么？为什么选择它作为向量数据库？',
'Qdrant 是用于向量相似度检索的数据库。对这个项目，我看重的是向量搜索与 payload 元数据过滤可以一起使用，能够携带空间、文档、版本和片段标识；另外 Spring AI 提供 QdrantVectorStore，接入现有 VectorStore 抽象比较直接，Docker 配置也方便本地部署。',
'项目知识片段默认 collection 是 kb_chunks；语义答案缓存使用独立的 semantic_cache collection，避免缓存问题和答案混入知识片段。写入元数据包括 space_id、document_id、version_id、chunk_id、chunk_index；这能帮助来源追溯，也为后续有效版本过滤留出基础。',
'这是基于功能适配和接入成本的选型，仓库没有与 Milvus、Elasticsearch、pgvector 的同条件性能对比，不能说“实测性能最佳”。2026-12-17 的量化实验没有跑真实 Qdrant，结论限于内存实现。依据：S1、S4、S10；原理参考 O1。'),
('你的项目为什么采用 500 字符切块、100 字符重叠？',
'这是当前实现采用的工程起点：每块保留一段局部上下文，又避免把整篇制度都塞进提示词；相邻块保留 100 字符，是为了降低关键条件、数字和例外条款在边界被截断后丢失的风险。代码步长是 500－100＝400，最后一块可以小于 500。这里按 Java String 的长度和 substring 切分，不是按 500 个 token 切分。',
'代价是重复存储和上下文冗余，长文本近似有 25% 的片段字符存储增量。固定字符窗口仍可能切断句子和表格，也不理解制度章节。下一步我会先按标题、段落、表格边界切分，再限制长度，必要时带上父级标题；然后在固定题集上比较命中、证据覆盖、回答正确性、延迟和成本。',
'没有证据表明做过切块长度消融，所以应说“折中初值”，不要说“多轮实验确定最优”。当前 splitIntoChunks 没有解析并填充章节 heading，不能把语义分块、表格保全或父子块检索说成现成功能。依据：S1，splitIntoChunks。'),
('为什么使用 Top5 检索？检索时如何结合知识空间、文档版本和元数据过滤？',
'Top5 是在证据数量和提示词长度之间的初始折中：太少可能漏掉跨条款信息，太多会增加噪声、延迟和模型输入量。代码设置的是最多 5 个 chunk，不是 5 篇文档；多个片段可能属于同一文档。这个数目前是固定常量，没有 Top3、Top5、Top10 的对照证据。',
'现有请求通过 SearchRequest 带 query、topK 和 space_id 等值过滤。document_id、version_id 等随片段写入，但查询没有显式过滤活跃 version_id；更新时通过删除旧版向量来间接限制版本。更可靠的改进是先做授权和空间过滤，再按数据库当前有效版本核验候选，必要时扩大召回、过滤后补足，并把版本条件尽量下推到向量库。',
'必须同时核对 documentId 与 versionId 的对应关系，不能把某一个文档的版本 ID 套给整个空间。过滤不足时应拒答或使用已验证的当前版片段。当前无已落地的重排或混合检索证据。依据：S1、S2。')]),
('第二组：文档管理与检索质量',[
('文档更新后，如何保证旧版本不会继续被检索？',
'当前正常路径是：同空间同文件名定位同一 Document，把已有版本 active 设为 false，把旧 chunk 的 enabled 设为 false，并按 version_id 删除旧索引，再创建新版本、保存和索引新片段。回滚则停用所有版本后，重新激活目标版本及其片段，并重建该版本索引。',
'已有本地实验用真实 H2 和内存检索，执行三轮 V1 首发、V2 更新、V1 回滚，每个状态各 12 个问法，总计 108 次；正常路径当前证据命中 108/108，旧版混入 0/108。但注入旧索引删除失败后，12/12 次检索把旧版片段送进了提示词，说明正常路径通过不等于故障下有保证。',
'因此我的准确回答是“正常路径会停用并删旧索引，但当前仍有残留旧向量风险”。改进应以数据库有效版本作最终准入条件，并处理缓存失效。文档里的“状态：待验证”等业务文字与 active 技术标记也不同，不能把索引激活等同于制度正式审批生效。依据：S1、S10。'),
('MySQL 和 Qdrant 分别存储什么？如何保证两个存储之间的数据一致性？',
'关系库保存业务事实：知识空间、文档元数据、版本 active 状态、片段原文及 enabled 状态、成员权限、消息、引用、反馈，以及模型用量等。Qdrant 保存由片段生成的向量和检索所需 payload，用于近邻查找与过滤。它是可重建的检索索引，不能代替业务版本的事实来源。默认开发环境是 H2，不能把 H2 实验说成 MySQL 实测。',
'当前上传方法有本地数据库事务，但 vectorStore.add/delete 是外部副作用，不受同一个 JPA 事务原子提交控制，而且写入、删除异常会被记录后继续执行。所以现有实现是同步尽力更新加数据库回退，既没有跨库强一致，也没有完整的可恢复最终一致性机制。',
'后续方案：业务事务同时提交版本状态和 outbox 事件，由后台任务幂等构建索引，记录 PENDING／READY／FAILED 并重试和对账；采用稳定片段 ID，按完整性检查发布索引，同时查询侧始终核对当前版本。仅靠异步重试仍不能消除过期制度被使用的风险。以上为改进设计。依据：S1、S4、S10。'),
('如果旧向量删除失败，导致过期制度被检索出来，应该如何处理？',
'首先保护答案正确性：在生成前按 chunk_id 回查数据库，校验片段启用状态、所属空间，以及 document_id 对应的当前 active version_id；不一致就丢弃。证据不足时，走数据库当前片段回退或明确拒答。同时暂停或清理相关空间的答案缓存，防止直接返回旧答案。这个校验是需要补齐的方案，当前代码没有做。',
'随后按 version_id 幂等清理残留索引，失败进入可追踪的重试任务，必要时重建空间索引；记录失败版本、任务状态和最后错误，并对旧版混入数告警。验收时不能只看新条款有没有命中，还要断言所有候选和实际提示词都不含旧条款，因为新旧条款可以同时命中。',
'故障注入已有 12/12 旧版混入证据。现有 evictSpace 方法未见上传／回滚链路调用，不能说已自动清缓存。建议以知识空间修订号参与缓存查找，并在版本变化时推进修订号；真实 Qdrant 和缓存换版仍需联调验证。依据：S1、S10、S11。'),
('你的 77 条评测样本是如何构建的？97.01% 首文档命中率是如何计算的？',
'这套题基于仓库演示制度原文编写，JSONL 一行一题，包含问题、逻辑空间、doc_keys、参考要点和标签，跑批时把文档键映射为实际 documentId。77 题来自 67 条基础用例加 10 条 hard 难例，覆盖员工手册、发布回滚、旅游退改等 4 个空间，并有数值、流程、多跳、同名多版本、拒答和错误前提等题型。它是小规模项目回归集，不是真实用户问题的随机抽样。',
'统计时，先取前 5 个 chunk，再按出现顺序去重得到文档列表。对 67 道可答题，判断列表第一个文档是否在期望文档集合中，65 题符合，因此首文档命中率＝65÷67×100%＝97.01%。首文档未命中的是 trav-005 和 hard-003；两题的期望文档都在后续候选里，所以 Top5 任一目标文档命中为 67/67。',
'97.01% 是历史结果重算指标，不是原生 Hit@5，也不是最终答案正确率。多目标题只检查“任一目标命中”，不保证全部证据齐全。原报告未留完整片段排名、版本和原文，不能进一步证明逐句引用支持率。依据：S5、S6、S7、S10。'),
('为什么指标使用 65/67，而不是 65/77？剩余样本如何统计？',
'因为两个分母回答的问题不同。67 道可答题有期望文档，可以评价检索有没有找到依据；另 10 道拒答题没有期望文档，检索到某个文档并不是它们的成功标准。把它们加入分母，会把“应当不作答”和“应该检索命中”混为一谈。65/77 约为 84.42%，但这不是这套评测定义的首文档命中率。',
'剩余 10 题单独计算拒答检测通过率，历史结果为 10/10。当前实现按“未找到”“无法确认”等文字以及版本边界话术判断，不是逐条主张的人工真实性审查。全量 77 题还统计裁判相关性，历史均分约 2.955/3；同题调用裁判两次取有效分数均值。延迟也可按全量统计，但历史计时覆盖 ask 服务段，并非 HTTP 全链路。',
'注意两种“67”只是数值相同：“67 基础题＋10 难题”是构成划分，“67 可答题＋10 拒答题”是评价口径划分。eval/README.md 有“9 条拒答”等旧说明，应以 JSONL、代码和 77 条报告核对后的 10 条为准。依据：S5、S6、S7、S10。'),
('如果检索结果正确，但大模型生成的答案错误，应该如何定位和优化？',
'我会先确认“检索正确”到什么层级：命中文档不等于召回了完整条款，更不等于本次生成实际用了这些片段。要拿到这次请求的完整问题、候选内容和顺序、有效版本、实际 Prompt、历史消息、Prompt 版本、模型及路由结果，再区分证据缺失、上下文冲突、指令不清或模型没有遵循证据。现有 EvalRunner 先检索一次，再调用会重新检索的 ask，因此两次候选不能想当然视为一致。',
'如果是证据问题，补齐条件、例外、表格与跨文档证据；如果是历史污染，要求当前制度优先并清理失效历史；如果上下文完整但模型仍编造，强化仅依证据回答、证据不足拒答、标明版本与引用，降低生成随机性并比较模型。再用完整错误样本做针对性回归，分别评价检索覆盖、答案要点、数值与条件正确性、引用是否逐句支持。',
'当前 KbQaService 会为所有候选保存引用，引用命中指标只检查含任一期望文档，不代表回答每句话都有依据；confidence 是词项相似度启发式，不是校准概率。历史仅有 answerPreview 和文档 ID，无法完整归因，改进需补充受控的链路证据留存与人工抽查。依据：S2、S6、S7、S10。')]),
('第三组：模型治理与流式输出',[
('Resilience4j 是什么？你的项目如何实现超时、熔断、降级和重试？',
'Resilience4j 是 Java 故障容错组件库，项目主要使用它的限流、熔断和重试，并按 modelId 建立独立实例。同步调用经统一 ModelGateway 按主模型和备用候选依次尝试。保护开启时，单次等待由独立线程加 Future.get(timeout) 控制，默认 30 秒；失败计入熔断器，主模型不可用就尝试备用，全部失败返回固定兜底话术。',
'默认配置是计数窗口 10、至少 5 次、失败率 50%、打开等待 30 秒、半开允许 2 次；限流默认每模型每秒 5 次且不排队；retryMaxAttempts=2 表示最多 2 次总尝试，即最多重试 1 次。要按装饰器代码读执行顺序：外到内实际为 Retry → CircuitBreaker → RateLimiter → Future 超时 → 调用，每次重试会重新经过熔断和限流。源码注释写的顺序不能直接当执行顺序。',
'resilienceEnabled 默认 false；默认重试范围较宽，熔断拒绝和限流拒绝也可能被重试。Future.cancel(true) 不保证远端停止或不计费。流式路径只接了首片前重试和结束计量，没有复用同步的完整限流、熔断、超时和主备链。依据：S8、S10。'),
('模型调用次数从 60 次下降到 34 次，这个结果是如何实现和验证的？',
'这个数来自本地可编程 ChatModel 替身实验。固定同一问题，每组 30 个串行逻辑请求，比较 B 组“主备路由但关闭保护”和 C 组“主备路由并开启保护”。主模型持续报模拟 503 或持续超时、备用正常时，B 组每个请求都访问主模型和备用，上游共收到 30＋30＝60 次尝试。',
'C 组早期请求的主模型尝试失败并达到测试熔断阈值，后续主模型被本地短路，不再真正到达上游；主模型实际收到 4 次尝试，备用收到 30 次，共 34 次。减少 26 次，比例约 43.33%，两组仍各有 30/30 有效响应。我按 gateway-events.jsonl 的 stub-received 事件计物理尝试，并与 gateway-sync.jsonl 的请求 ID 和结果交叉核对，不用用量表行数冒充调用次数。',
'测试使用 1 秒网关超时、最少 4 次熔断样本、120 秒打开期，并排除限流／熔断拒绝的重试，和默认参数不同。它是保护组合的结果，不能单独归因给熔断，也不能等同于真实模型降本。超时组 P95 反而从约 1317ms 升到 2023ms，不能宣称所有延迟都改善。依据：S10。'),
('为什么使用 Reactor SSE 实现流式输出？SSE 和 WebSocket 有什么区别？',
'聊天生成天然是服务器持续向浏览器发送文本片段，用 SSE 可以让用户在整段答案完成前看到内容。项目普通聊天返回 Flux<ServerSentEvent<String>>，内容来自模型网关的流式响应；Reactor 便于组合片段、错误、完成和取消信号，再映射为 text/event-stream。它改善的是可感知等待，不保证模型整体生成更快。',
'SSE 是基于 HTTP 的服务端到客户端文本事件流，用户提交问题可通过另一个 HTTP 请求或建立流的请求；WebSocket 建立后是双向通信，更适合双方频繁实时发消息或传二进制数据。原生 EventSource 有重连机制，但应用仍要处理鉴权、代理缓冲、超时和重复消费；自动重连不等于模型能从上次 token 继续。',
'本项目真正逐片流式在普通聊天路径。KB ask 仍同步；工具／Agent 分支先阻塞拿到完整结果，再发一个 SSE 事件，不是逐 token 流式。不能因为返回 Flux 就声称全链路非阻塞。当前没有可恢复的事件重放协议，也没有 SSE 断网恢复实验。依据：S2、S9、S10。'),
('为什么首片段返回后禁止重试？如何避免重复输出？',
'因为重试通常会重新订阅并重新开始生成，不会自动接着已发出的半句话继续。客户端已经看到内容后重试，就可能收到重复前缀，甚至前后相互矛盾的答案。因此项目用 AtomicBoolean started，retryWhen 只在 started=false 时允许重试；收到上游首个 ChatResponse 后就设为 true，之后失败直接终止。',
'当前重试次数是 retryMaxAttempts－1，固定等待 200ms。严格说，代码在任何响应片到来时设 started，哪怕这片没有可见文本，所以边界比“用户看到第一个字”更保守。避免重复还要控制前端对一次请求只建立一次有效订阅；若要支持重连，应增加请求 ID、事件序号和幂等消费，而不是重新触发整段生成。',
'已有真实 ChatClient 本地探针中，首片前失败 10/10 最终错误，重订阅触发 No StreamAdvisors available to execute；首片后失败和取消均未见重复片段，但都不是完整成功回答。后续可尝试 Flux.defer 每次新建请求与状态，并补集成测试；这属于待验证修复，不能说当前首片前重试已可靠恢复。依据：S8、S10。'),
('doFinally 有什么作用？如何统一处理正常完成、异常和取消？',
'doFinally 是 Reactor 在一次订阅结束时执行的回调，可以区分 ON_COMPLETE、ON_ERROR 和 CANCEL。只用 doOnComplete 会漏掉模型异常和用户取消，所以项目把流式用量归集放到 doFinally：读取末片 usage，拿不到时按已收集文本估算，再记录耗时、成本、结果和指标。正常完成记 SUCCESS，异常和取消都记 ERROR，错误码保留终止信号。',
'它位于 retryWhen 之后，所以内部重试不会每次都执行外层最终计量；一次下游订阅结束后统一归集。要强调这是每订阅一次，不是同一个请求 ID 永远只执行一次。当前 started、lastChunk、StringBuilder 在 stream() 调用时创建，多次订阅可能共享状态，因此生产改进应使状态在订阅时创建，并为计量写入提供幂等标识。',
'doFinally 不会把取消转换成成功，也不保证数据库必定写入或远端立即停止。流取消时经常收不到最终 usage，因此成本可能是 ESTIMATED。现有 H2/JPA 写入是阻塞操作，应关注它占用响应式线程的问题；后续可隔离到专用调度器或可靠异步计量。依据：S8、S10；原理参考 O2。'),
('为什么 Token 计量使用 REQUIRES_NEW？它与主业务事务有什么区别？',
'因为模型已经执行后，即使问答业务保存失败并回滚，调用产生的用量仍需要保留。UsageRecorder 是独立 Spring Bean，record 方法声明 REQUIRES_NEW，通过代理调用时会挂起当前事务，开启自己的物理事务并独立提交。主业务事务负责消息和引用的一致性，计量事务负责留下调用记录，两者提交结果互不绑定。',
'默认 REQUIRED 通常加入现有事务，外层回滚会连同其写入一起回滚；REQUIRES_NEW 则允许外层回滚后计量仍在。已有本地 H2 实验外层回滚前有 2 条消息，回滚后 0 条，但用量记录仍新增 1 条，并确认 recorder 是 Spring 事务代理。记录包括模型、场景、路由、Token 来源、Prompt 版本、单价快照和整数微元成本。',
'独立事务不等于必达记账：连接池要容纳额外连接，避免依赖外层尚未提交的业务行；不能靠同类自调用绕过代理。提交时异常可能在方法返回后由代理抛出，网关外层也有捕获。拿不到提供方 usage 就标估算，不能把失败记录的零 Token 当作上游免费。依据：S8、S10；原理参考 O3。')])]

doc=Document(); sec=doc.sections[0]
sec.page_width=Inches(8.5); sec.page_height=Inches(11)
sec.top_margin=sec.bottom_margin=sec.left_margin=sec.right_margin=Inches(1)
for name in ['Normal','Title','Heading 1','Heading 2','Header','Footer','Caption']:
    st=doc.styles[name]; st.font.name='Times New Roman'; st.font.color.rgb=RGBColor(0,0,0)
    st.element.get_or_add_rPr().rFonts.set(qn('w:eastAsia'),'宋体')
    for k in ['asciiTheme','hAnsiTheme','eastAsiaTheme','cstheme']:
        st.element.get_or_add_rPr().rFonts.attrib.pop(qn('w:'+k),None)
    st.paragraph_format.line_spacing=1.1
    st.paragraph_format.space_after=Pt(6)
doc.styles['Normal'].font.size=Pt(12)
doc.styles['Title'].font.size=Pt(18)
doc.styles['Heading 1'].font.size=Pt(15)
doc.styles['Heading 2'].font.size=Pt(13)
for n in ['Heading 1','Heading 2']:
    doc.styles[n].paragraph_format.keep_with_next=True
    doc.styles[n].paragraph_format.space_before=Pt(12)
for border in doc.styles['Title'].element.xpath('./w:pPr/w:pBdr/w:bottom'):
    border.set(qn('w:val'),'nil')
header=sec.header.paragraphs[0]; header.text='企业制度知识库问答系统　面试问答'
header.style=doc.styles['Header']; header.runs[0].font.size=Pt(9)
footer=sec.footer.paragraphs[0]; footer.alignment=WD_ALIGN_PARAGRAPH.CENTER
footer.add_run('第 ')
f=OxmlElement('w:fldSimple'); f.set(qn('w:instr'),'PAGE'); footer._p.append(f)
footer.add_run(' 页')
for r in footer.runs:r.font.size=Pt(9)

def p(text, label=None, small=False):
    x=doc.add_paragraph()
    if label:
        x.add_run(label+'　').bold=True
    x.add_run(text)
    if small:
        for r in x.runs:r.font.size=Pt(10)
    return x

doc.add_heading('企业制度知识库面试问答',0)
p('多知识空间问答与文档版本管理系统')
p('18 道重点问题　代码与实验核验版')
p('适用重点：RAG、向量检索、文档切块、评测体系、模型故障治理。')
doc.add_heading('先记住这五条口径',1)
for t in [
'97.01%＝65/67，是前 5 个片段去重后“首个文档”命中率；Top5 任一目标文档命中是 67/67，不是同一个指标。',
'77 题＝67 道可答题＋10 道拒答题；拒答检测历史为 10/10，但不能等同于人工确认的真实性。',
'正常换版和回滚验证 108/108；删除旧索引失败时旧版混入 12/12，这个缺口尚未修复。',
'60→34 是每组 30 个逻辑请求的本地上游替身尝试数，来自保护组合实验，不是线上账单或真实模型降本。',
'KB 问答同步返回；SSE 用于普通聊天。首片前重试在真实 ChatClient 本地路径未恢复成功，不能宣称已稳定解决。']:
    doc.add_paragraph(t,style='List Number')
doc.add_heading('如何用于面试',1)
p('每题先说“可口述答案”，再根据追问展开。对于已知不足，可以坦诚说明触发条件、已有复现证据和准备如何修复，不把改进设计说成已完成能力。第一人称仅表达实现机制，不代替个人经历证明；个人职责、开发周期、用户规模与上线情况请按本人实际调整。')
p('核验基准：当前代码提交 334a1b6ef099c4722961ef287bc28df4fb99905b；历史评测报告和 2026-12-17 本地实验原始记录。本次仅只读核对、重算既有数据并生成文档，没有重新调用付费模型或复跑服务。',small=True)
p('证据编号 S1—S11 在文末提供项目相对路径和方法名；O1—O3 是补充原理参考。正文明确标注的改进均不算当前已实现成果。',small=True)

num=0
for group,items in QA:
    doc.add_page_break(); doc.add_heading(group,1)
    for item_index,(q,a,b,c) in enumerate(items):
        if item_index and item_index % 2 == 0:
            doc.add_page_break()
        num+=1
        doc.add_heading(f'{num}. {q}',2)
        p(a,'可口述答案'); p(b,'追问展开'); p(c,'真实性边界',True)

doc.add_page_break(); appendix_start=len(doc.paragraphs); doc.add_heading('证据索引与复核方法',1)
p('以下路径相对于 D:\\project\\ai-agent。S1—S9、S11 以当前源码和数据为准；S10 为既有本地实验，不代表本次新执行。',small=True)
SOURCES=[
('S1','ai-agent/src/main/java/com/kbqa/kb/KnowledgeBaseService.java','uploadDocument、searchChunks、chunkFromDocument、splitIntoChunks、disableChunksForVersion、rollbackToVersion'),
('S2','ai-agent/src/main/java/com/kbqa/kb/KbQaService.java','ask、buildContext、scoreSimilarity；同步生成、候选引用与置信度'),
('S3','ai-agent/src/main/java/com/kbqa/kb/KbQaController.java','ask 入口权限检查与 conversationId 隔离；另见 KnowledgeBaseController 上传和回滚入口'),
('S4','ai-agent/src/main/java/com/kbqa/config/VectorStoreConfig.java','inMemoryVectorStore、qdrantVectorStore、semanticCacheVectorStore、InMemoryVectorStore'),
('S5','ai-agent/eval/eval_set.jsonl','77 条原始问题、参考要点、doc_keys 与 no-answer 标签；eval/README.md 为辅助说明，个别计数已陈旧'),
('S6','ai-agent/src/main/java/com/kbqa/eval/EvalRunner.java','runSingle、isRefusalAnswer、judge；前 5 片段去重、任一目标命中、二次检索与计时范围'),
('S7','ai-agent/eval/reports/eval-report-post-upgrade-v2.json','cases 中 retrievedDocIds、expectedDocIds、refusalCase、refusalCorrect 和 relevance'),
('S8','ai-agent/src/main/java/com/kbqa/gateway/','ModelGatewayImpl.java、ResilienceSupport.java、ResilienceConfig.java、GatewayProperties.java、UsageRecorder.java'),
('S9','ai-agent/src/main/java/com/kbqa/api/ChatController.java','streamChat：普通聊天 SSE 与工具／Agent 单事件路径'),
('S10','work/resume-evidence/20261217-023120358/','summary.md、calculate.mjs；raw/historical.jsonl、version-queries.jsonl、gateway-sync.jsonl、gateway-events.jsonl、gateway-stream.jsonl、transaction.jsonl；probes/GatewayExperimentTest.java'),
('S11','ai-agent/src/main/java/com/kbqa/gateway/SemanticCacheService.java','lookup、store、evictSpace；当前知识库上传／回滚入口未见 evictSpace 调用')]
for sid,path,loc in SOURCES:
    p(sid+'　'+path,label=None,small=True); p(loc,small=True)
doc.add_heading('补充原理参考',2)
urls=[('O1　Qdrant 元数据过滤','https://qdrant.tech/documentation/search/filtering/'),('O2　Reactor 错误处理与 doFinally','https://projectreactor.io/docs/core/release/reference/coreFeatures/error-handling.html'),('O3　Spring 事务传播与 REQUIRES_NEW','https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html')]
from docx.opc.constants import RELATIONSHIP_TYPE as RT
for title,url in urls:
    x=doc.add_paragraph(); h=OxmlElement('w:hyperlink'); h.set(qn('r:id'),x.part.relate_to(url,RT.HYPERLINK,is_external=True))
    r=OxmlElement('w:r'); t=OxmlElement('w:t');t.text=title;r.append(t);h.append(r);x._p.append(h)
p('外部文档仅用于核对通用语义；项目参数、功能范围和实验结果均以本地源码及原始数据为依据，不据当前官方文档推断本项目已实现全部能力。',small=True)
for para in doc.paragraphs[appendix_start:]:
    para.paragraph_format.space_after=Pt(3)
    para.paragraph_format.line_spacing=1.05
doc.core_properties.title='企业制度多知识空间问答与文档版本管理系统：面试问答'
doc.core_properties.subject='18 题可口述答案、追问展开与项目证据'
doc.core_properties.author=''
dest=OUT/'企业制度知识库系统_面试问答18题.docx'
doc.save(dest)
assert num==18
saved=Document(dest)
assert len([p for p in saved.paragraphs if p.style.name=='Heading 2' and p.text[:1].isdigit()])==18
print(str(dest)); print('Verified 18 questions, historical metrics, upstream attempt counts, version fault evidence, transaction evidence.')
