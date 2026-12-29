# KBQA 优化计划阅读入口

本包依据《项目开发计划与规范生成指南》和《kbqa-platform 项目优化实施路线图》编写。策划书中的业务定位、样本规模和实现路径分别标为建议、待决策或目标，不自动转成已验证事实或开发授权。包内相对路径以当前源码仓库根为基准；历史项目外交付记录保留在 ledger，采用与执行授权以其最新检查点为准。

## 文档职责

| 文件 | 职责与指南映射 |
|---|---|
| [根 AGENTS](../../AGENTS.md) | 长期行为、授权、Git、冲突、接续；指南第1节。 |
| [roadmap](roadmap.md) | 业务范围、阶段依赖和退出；第2节。 |
| [ledger](ledger.md) | 唯一状态、工作卡、检查点及下一授权动作；第6节。 |
| 每阶段 intent/spec/plan | 依次回答为何做、什么算完成、如何分批；第3/4/5节。 |
| [baseline](baseline.md) | 只读源码证据复用，区别未来运行基线；第6节。 |
| [architecture](architecture.md) | 多阶段共用数据owner、现状/过渡/目标及接口原则；第6节。 |
| [migration](migration.md) | S2/S3/S5/S8共用的数据切换与恢复风险；第6节。 |
| [validation](validation.md) | 测试分层、指标、环境、证据与门禁；第7节。 |
| [decisions](decisions.md) | 跨阶段产品/环境决策门，决定记录与批准证据；第6节。 |

未单建 invariants、service-contracts、test-matrix、handoff、templates：不变量/契约在 architecture 和阶段 spec；验收映射在各阶段 plan；接续已由 ledger 提供。不创建占位业务模块、空报告、假数据或未执行的测试产物。策划书所列业务交付物在相应 plan 中登记，待阶段授权后再真实产出。

## 阶段导航

| 阶段 | 意图 | 规格 | 批次 |
|---|---|---|---|
| S0 源码审计与可复现基线 | [intent](stages/s0-baseline/intent.md) | [spec](stages/s0-baseline/spec.md) | [plan](stages/s0-baseline/plan.md) |
| S1 业务语料与可信评测集 | [intent](stages/s1-corpus-eval/intent.md) | [spec](stages/s1-corpus-eval/spec.md) | [plan](stages/s1-corpus-eval/plan.md) |
| S2 检索正确性与版本一致性 | [intent](stages/s2-version-consistency/intent.md) | [spec](stages/s2-version-consistency/spec.md) | [plan](stages/s2-version-consistency/plan.md) |
| S3 检索升级与消融实验 | [intent](stages/s3-retrieval/intent.md) | [spec](stages/s3-retrieval/spec.md) | [plan](stages/s3-retrieval/plan.md) |
| S4 答案、引用与拒答可信度 | [intent](stages/s4-answer-trust/intent.md) | [spec](stages/s4-answer-trust/spec.md) | [plan](stages/s4-answer-trust/plan.md) |
| S5 权限、安全与缓存隔离 | [intent](stages/s5-security/intent.md) | [spec](stages/s5-security/spec.md) | [plan](stages/s5-security/plan.md) |
| S6 模型治理、故障恢复与成本 | [intent](stages/s6-model-governance/intent.md) | [spec](stages/s6-model-governance/spec.md) | [plan](stages/s6-model-governance/plan.md) |
| S7 性能、观测与持续回归 | [intent](stages/s7-performance-ci/intent.md) | [spec](stages/s7-performance-ci/spec.md) | [plan](stages/s7-performance-ci/plan.md) |
| S8 可选的政策适用性核查任务层 | [intent](stages/s8-policy-agent/intent.md) | [spec](stages/s8-policy-agent/spec.md) | [plan](stages/s8-policy-agent/plan.md) |


## 命名与接续

本轮命名空间为 kbqa-optimization-v1；不覆盖原 docs/eval、网关阶段报告和历史评测。导入与接续时重新扫描重名；发生重名时保留历史并选新命名空间、修正链接，不合并历史状态。源码证据路径以 [baseline](baseline.md) 标注，文件不存在时先确认仓库根。

项目已收尾（2026-12-29）：终态、残留缺口与重启条件见 [ledger 检查点 CP-109](ledger.md#cp-109)。S0/S2/S3/S5/S6 通过；S1 因 AC-04 覆盖未达标、S4 因 AC-05 用户决定不执行、S7 因 AC-02/05/06 缺口均未通过；S8 未启动。
