# 唯一实施台账

本文件是实时状态、授权、工作卡、成绩、Git和下一动作的唯一来源；README只引用固定检查点。检查点按CP-xxx追加，旧检查点不覆盖。阶段报告保留原始证据，不能另设第二份实时状态摘要。

## 检查点规则

批次开始、完成、实际提交后、交接/暂停/会话结束前、发生阻塞时至少追加一次。同一停点连续完成/提交/交接可合并并列触发原因；阻塞立即记录，不等提交。小改动/常规读取/测试过程汇入本批证据，不逐条快照。恢复追加检查点。检查点包含授权、阶段/批次、工作卡、branch/base、staged/unstaged/untracked及hash/摘要、用户边界、命令/结果/证据、真实commit、决定/阻塞/下一动作；只有SHA不能代表未提交现场。

若另建handoff，先ledger后handoff，后者仅指向固定检查点和批次/已有SHA。接手重核实际Git/文件/环境，不能仅信台账中的历史现场。

<a id="cp-001"></a>
## CP-001 规划盘点与初始授权

触发：本轮文档任务开始及只读盘点。时间基准为2026-12-27本机日期，精确交付检查时间见CP-002。

### 当前授权与工作卡

用户请求：“按照开发计划，以及策划书，生成对应的文件，不要直接生成在项目目录下，生成后先发给我”。因此仅授权项目外文档生成与检查，不授权导入仓库、业务开发、测试运行、数据变更、Git提交、远端和部署。附带文件的未来流程作为目标要求，不视为立即行动指令。

本批为DOCS-A；阶段实施均NOT_STARTED。允许：只读源码/现有配置结构/两份输入，写入D:/CodexData/deliverables/kbqa-optimization-review-20261227文档与压缩包。排除：所有源码写入、.env内容、在用数据、应用/Maven/Eval/压测/外部模型。输入输出：两份资料+只读代码→Markdown审阅包；失败则保留可解释检查结果。依据链见baseline；风险为误用外层Git、历史报告冒充新证据和将计划误当开发授权。退出为DOCS_READY且供用户审阅；不自动落仓。

### 实际Git及未提交现场

- 用户当前目录D:/project/ai-agent为外层Git仓库，main分支且无有效HEAD，git rev-parse HEAD报ambiguous argument。不能虚构SHA，也不能在外层实施内层项目计划。
- 实际源码仓库D:/project/ai-agent/ai-agent，main，base SHA=334a1b6ef099c4722961ef287bc28df4fb99905b。
- 内层tracked staged/unstaged差异均为空；untracked只有KBQA-代码审计.md，SHA256=ab3c055d62e02decbc7ad2688b8896ecb84c0c152abde5648e4d8f8274cf6fa8；用户文件未读正文、未修改、未暂存。
- 外层porcelain列表：.idea/、.screenshots/、KBQA简历量化实验-Work执行指令.md、ai-agent/、data/、work/、两个项目的简历价值与个人技术掌控度审计.md，均为原有未跟踪内容；目录仅登记边界、不递归哈希、不修改。内层细节以上一项为准。
- 本轮实现提交：未提交；文档也未提交。输出目录独立于两个仓库。没有stash/reset/clean或暂存操作。

### 输入与已读源码哈希

指南SHA256：0c00cc74bf0d17979e4291e5efc907407ea9de508cde0154b680ff331a30f1aa。

策划书DOCX SHA256：d8366bec3d7058aa72f0f65e7a7151691fdadf68aa3d6117d481b8fcfdfceee5。通过OOXML按段落/表格读取正文，用于内容规划，未修改原文档。未生成新的DOCX，因此本包无Word版式验收结论。

| 源码根相对路径 | SHA256 |
|---|---|
| pom.xml | 29a7b57a46c9ffb06dea2c00cd61a1f03988cbb3dfd9f37c87eb9efb8e39b532 |
| src/main/java/com/kbqa/kb/KnowledgeBaseService.java | ef669f1332397b0d020787261f590b68ecef8f33fd78347846fcc72cbfc5202a |
| src/main/java/com/kbqa/kb/KbQaService.java | c0758149dcf947b3953131841eeee836264816ecac7e5af16daec701f201b2f0 |
| src/main/java/com/kbqa/kb/KbQaController.java | 2637b6c486d05a69f959d44b7aacff85b3086f216f76e6e95f93c795f37c5c0e |
| src/main/java/com/kbqa/kb/PermissionService.java | 9eff6664eafd66ca59b2bb632928a79469a30b61109f64a50c0ef99fb8ae6490 |
| src/main/java/com/kbqa/gateway/ModelGatewayImpl.java | b5bebfee9e7931df9a1e4c3919aef79ed167c8ccf4bc38cc064bbabb166d52a2 |
| src/main/java/com/kbqa/gateway/SemanticCacheService.java | ad90fb938aaf4ed5fbdc210f807968ad243b9176a636d4ab4a7ab022dd2c50d0 |
| docker-compose.yml | 726d59a58928af424d28a333957c27772d7b18fcdf2c2dae0dd4fbea7012e2c1 |
| .github/workflows/ci.yml | 1336fd54284005d076bf72db4e72e3bbfcabc141416755eb374a87ffb070f6df |

### 命令和结果边界

执行Get-Content、rg --files/rg -n、Git status/branch/rev-parse/diff及DOCX OOXML只读提取。未发现有效AGENTS.md（检查工作区隐藏目录搜索及D:/project/AGENTS.md、D:/AGENTS.md），因此本包AGENTS为供审阅的新拟议规则。读取pom、相关Controller/服务/实体/Repository、compose、测试配置和CI，事实/风险列baseline。没有运行构建、应用测试、评测、模型、迁移或负载；没有本轮业务PASS结果。

### 阶段/决定状态

| 阶段 | 状态 | 当前实施批次 | 业务验收 |
|---|---|---|---|
| S0 | NOT_STARTED | 无 | 全部未执行 |
| S1 | NOT_STARTED | 无 | 全部未执行 |
| S2 | NOT_STARTED | 无 | 全部未执行 |
| S3 | NOT_STARTED | 无 | 全部未执行 |
| S4 | NOT_STARTED | 无 | 全部未执行 |
| S5 | NOT_STARTED | 无 | 全部未执行 |
| S6 | NOT_STARTED | 无 | 全部未执行 |
| S7 | NOT_STARTED | 无 | 全部未执行 |
| S8 | NOT_STARTED | 无 | 全部未执行 |

D-01至D-09全部OPEN；本包建议不等于ACCEPTED。待决定的问题/最晚门见decisions。开发阻塞：没有实施授权；真实环境、指标阈值、人工复核、LIVE预算尚未确认。当前文档生成不受这些实施门阻塞。

### 下一动作和可复用授权示例

下一动作：用户先审阅项目外文档包。采用/导入及S0执行须获得明确新授权；不因用户阅读或时间经过视为同意。

可直接使用的分步授权示例（示例不是当前授权）：

> 我已审阅并采用该计划包。请先核对实际源码仓库与有效规则，将包内AGENTS.md和docs/kbqa-optimization-v1/导入实际仓库；保留现有文件和我的未提交内容，重名先登记并调整命名空间。此次仅导入并做文档检查，不运行应用、不实施S0、不提交。

> 授权执行S0-A至S0-C，在已确认归属的隔离环境内按plan顺序自主推进；先完成工作卡与环境清单。允许本地合成数据和fake模型；真实付费模型/在用资源操作不包含在此次授权中，相关验收缺证据则记录阻塞。通过强制验收和Git门禁后允许对本阶段明确文件本地提交，保留用户原改动，不push/merge/deploy；到S0阶段终点或无法安全处理的阻塞处停止，更新ledger并交接。若S0必选LIVE基线需要真实调用，再由我指定供应商与金额/Token上限。

上述S0授权若未覆盖所有必选证据，S0保持未完成，不以fake替代真实质量成绩。后续阶段可将示例S0替换为相应阶段，仍须先关闭对应决定及明确环境/预算。

<a id="cp-002"></a>
## CP-002 文档完成与项目外交接

触发：DOCS-A完成、交付前文档检查与会话交接（同一停点合并）。检查时间UTC：2026-12-27T04:18:23.727Z。

授权范围仍为CP-001的项目外文档生成；用户未授权导入/实施/提交。工作卡DOCS-A完成；文档状态DOCS_READY。S0–S8全部NOT_STARTED，54个业务验收ID全部未执行。D-01至D-09仍OPEN，实施环境/LIVE预算/人工复核等仍待后续决定。

### 本轮产出及文档检查

根AGENTS、版本目录总览/台账、27份阶段三文档和5份必要配套，共36份规划Markdown；另附交付说明和SHA256SUMS.txt，共38个包内文件。9个阶段、27个批次、54个验收ID定义唯一；相对文件链接及固定锚点全部解析有效。已检查占位符/UTF-8替换字符、明显密钥格式、阶段导航、spec与plan验收映射、单一状态源以及所选指南字段。核心行为、权限、数据owner、兼容、回退、提交和Holdout约束人工对照复核。SHA256SUMS对除自身外的所有37个文件逐个登记哈希。

检查只证明文档结构/引用/一致性，不证明未来业务实现。没有运行Maven/应用/Eval/压测/迁移/外部模型；没有Word版式检查结论。

### Git与未提交现场复核

内层仍为main，HEAD=334a1b6ef099c4722961ef287bc28df4fb99905b；staged/unstaged无差异；未跟踪KBQA-代码审计.md仍在，hash与CP-001一致。已读核心源码清单哈希复核一致。外层原有未跟踪清单与CP-001一致，未创建HEAD或操作其文件。输出全部在D:/CodexData/deliverables/kbqa-optimization-review-20261227，ZIP位于同级；两个项目目录均未新增生成文件。未stage/commit，真实实现提交为“未提交”。

文档校验过程中一次哈希表行解析把末尾分隔符带入比较，导致脚本停止；修正解析后逐项重验一致，没有源码变更。此为文档检查脚本问题，不是业务测试失败。

### 限制及下一授权动作

下一动作是用户审阅本包；若采用，先明确授权导入实际源码仓库，再按阶段执行。可直接复用 [CP-001授权示例](#cp-001)。未获采用/实施授权前不导入、不运行S0或其他阶段。当前无文档阻塞；后续阶段的决策/环境缺口按对应spec处理，不用本次DOCS_READY替代任何业务PASS。
