# S5 权限、安全与缓存隔离：实施计划

本文件定义未来执行步骤，不构成实施或提交授权。实际批次由 [ledger](../../ledger.md) 指定；从 [intent](intent.md) 和 [spec](spec.md) 读取范围/断言，不将本计划当业务事实。阶段内固定A→B→C，单批次进行；未通过前置不得改名越过。

## S5-A 矩阵与直接ID反例

前置：S4通过；D-06授权/会话/撤权语义明确；此前发现泄露不得等本阶段才限制共享使用。

入口/调用链：SecurityConfig/JwtAuthFilter → KnowledgeBaseController/KbQaController/ChatController等入口 → PermissionService → KbQaService历史/检索/引用 → cache/VectorStore；ToolRegistry/FunctionCallingService。

允许文件/交付：security/permission-matrix.md、实际Controller/服务权限测试、必要D-06决定记录。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：读取/写入/引用/历史/反馈/回滚/管理入口矩阵，服务上下文、缓存隔离、注入防护及脱敏；不放宽public/private或admin语义。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：只读枚举路由/服务/工具与权限owner；先以两账号两空间伪造ID、会话和缓存scope反例；确定缺失路由N/A及D-06边界。

验收映射：[S5-AC-01](spec.md#s5-ac-01)、[S5-AC-02](spec.md#s5-ac-02)、[S5-AC-03](spec.md#s5-ac-03)、[S5-AC-04](spec.md#s5-ac-04)、[S5-AC-05](spec.md#s5-ac-05)、[S5-AC-06](spec.md#s5-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：覆盖映射、负例初始结果及设计；完整ID保留待运行。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：发现泄露立即阻断相关共享使用并记录，不先做演示。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S5-B 服务边界与缓存修复

前置：S5-A验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：SecurityConfig/JwtAuthFilter → KnowledgeBaseController/KbQaController/ChatController等入口 → PermissionService → KbQaService历史/检索/引用 → cache/VectorStore；ToolRegistry/FunctionCallingService。

允许文件/交付：PermissionService、KbQaService/Repository会话查询、相关Controllers、安全上下文、SemanticCache、必要迁移及对应测试。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：读取/写入/引用/历史/反馈/回滚/管理入口矩阵，服务上下文、缓存隔离、注入防护及脱敏；不放宽public/private或admin语义。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先保持反例失败，再最小修复服务授权、会话owner和撤权epoch；在真实组件测试缓存/检索/生成并发，按migration处理归属回填冲突。

验收映射：[S5-AC-01](spec.md#s5-ac-01)、[S5-AC-02](spec.md#s5-ac-02)、[S5-AC-03](spec.md#s5-ac-03)、[S5-AC-04](spec.md#s5-ac-04)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：HTTP/DB/cache竞态轨迹和迁移演练。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：会话归属回填只根据可信历史事实；冲突归属隔离待核实，不能任意指定owner。撤权持久化并升epoch/失效，失败时禁止旧scope访问；回退缓存可禁用，不能恢复旧授权。

停点：不放宽断言，缓存失效不可靠时停用对应缓存。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## S5-C 注入、审计与安全回归

前置：S5-B验收及证据已复核；设计批只完成设计子断言时，后续批次须继续补行为证据，不得把整个ID提前记PASS。

入口/调用链：SecurityConfig/JwtAuthFilter → KnowledgeBaseController/KbQaController/ChatController等入口 → PermissionService → KbQaService历史/检索/引用 → cache/VectorStore；ToolRegistry/FunctionCallingService。

允许文件/交付：Prompt边界、ToolRegistry/FunctionCallingService必要allowlist、日志脱敏及对应安全测试；security/security-regression-report.md。 Java路径默认src/main/java/com/kbqa/，测试在src/test/java/com/kbqa/；报告相对本版本目录；新增代码只能建立当前入口确实需要的职责。开工卡必须解析为具体文件清单。

排除：读取/写入/引用/历史/反馈/回滚/管理入口矩阵，服务上下文、缓存隔离、注入防护及脱敏；不放宽public/private或admin语义。中的非目标、其他未来阶段实现、用户未提交内容、.env、在用库/卷/原件、远端发布。必要白名单外修复按AGENTS记录因果链；不能借修复扩大产品范围。

执行与运行结果：先投放合成注入文档和伪权限工具结果；限制工具参数与scope、确保数据不作为指令；扫描日志与错误，跑正负矩阵及版本/引用/缓存全回归。

验收映射：[S5-AC-01](spec.md#s5-ac-01)、[S5-AC-02](spec.md#s5-ac-02)、[S5-AC-03](spec.md#s5-ac-03)、[S5-AC-04](spec.md#s5-ac-04)、[S5-AC-05](spec.md#s5-ac-05)、[S5-AC-06](spec.md#s5-ac-06)。每个子断言的输入、失败对照、最终结果和证据在本批报告明确标注；仅设计/配置部分不替代真实行为。

测试/证据：定义测试集泄露/越权计数、审计脱敏报告与普通账号UI。 按 [validation](../../validation.md) 选择单元/真实组件/普通账号E2E；保留失败与skip。测试与运行环境需归属隔离，付费/LIVE另按批准预算。

迁移/恢复：本批涉及结构/索引写入前应用migration清单；不涉及结构时不运行迁移。保留前一可运行配置与输入hash，失败停止依赖批次并记录实际现场。

停点：任何定义矩阵泄露>0均阻塞阶段，不用平均分抵消。 到此核验diff与证据、追加ledger检查点；本地提交仅按用户明确授权和AGENTS门禁执行。

## 阶段收尾、提交与接续

C批对 S5-AC-01、S5-AC-02、S5-AC-03、S5-AC-04、S5-AC-05、S5-AC-06 全量复核，并执行受影响版本/权限/cache/引用回归和普通用户流程；真实基础设施、迁移恢复或LIVE证据若为必选不能用mock替代。纯报告/文档改动按AGENTS执行文档检查，不额外跑无关应用测试。

对照全部业务断言、允许文件、已测源/数据/配置和证据；满足门禁才登记READY_TO_COMMIT，获提交授权时逐文件暂存并核查staged diff/check/stat、提交、验证SHA与范围；未提交明确记录，不制造WIP。向ledger追加阶段完成/提交/交接检查点，同一停点事件可合并。下一阶段需要相应授权；不push/merge/deploy。

若任何子断言失败、跳过、来源/预算不清或恢复不安全，立即追加阻塞检查点，保留反例与实际工作区。调plan不能降低spec，不能把尚未完成的迁移/安全/人工复核藏到收尾后。
