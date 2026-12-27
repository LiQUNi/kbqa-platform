# S5-A 权限矩阵与直接 ID 反例

对应 [S5 plan](../../stages/s5-security/plan.md) S5-A；状态见 [ledger CP-052](../../ledger.md#cp-052)。

## 1. 交付

- [权限矩阵与 D-06](../../stages/s5-security/design/permission-matrix.md)：全部 `/api/kb/**`、`/api/chat/**`、
  `/api/admin/**`、`/actuator/**` 的权限列、直接 ID 反例清单、N/A 与限制。
- [S5PermissionCounterexampleProbeTest](../../../src/test/java/com/kbqa/security/S5PermissionCounterexampleProbeTest.java)：
  3 个改造前反例（public+denied 可读、denied 可发现、未知文档抛 IllegalArgumentException）。
- [counterexamples-before.json](counterexamples-before.json)：探针机器可读记录。

## 2. 结果

```powershell
.\mvnw.cmd -B -Dtest="S5PermissionCounterexampleProbeTest" `
  "-Ds5.evidence=docs/kbqa-optimization-v1/evidence/s5-a" test
# Tests run: 3, Failures: 0, Errors: 0 → BUILD SUCCESS
```

| 反例 | 实测（改造前） |
|---|---|
| public + `denied` | `canRead=true`、`canDiscover=true`（D-06-1 被违反） |
| `denied` 成员 | 仍在空间列表可见（`canDiscover=true`） |
| 不存在 `documentId` | 抛 `IllegalArgumentException("文档不存在: …")`，与无权限 403 不一致（D-06-2 被违反） |

## 3. 判定

- S5-AC-01：设计冻结与反例具备，**不记 PASS**（矩阵测试在 S5-B 落地）。
- S5-AC-02/03：需要真实 DB/Qdrant/Redis 证据，S5-B 执行。
- S5-AC-04/05：S5-C 执行。

## 4. 下一动作

S5-B：修 `PermissionService`（denied 优先 public）、统一未知资源 403、成员列表 denied 仅 admin 可见、
会话服务层带 owner 校验；随后用隔离 MySQL/Qdrant/Redis 跑双账号入口与撤权竞态。
