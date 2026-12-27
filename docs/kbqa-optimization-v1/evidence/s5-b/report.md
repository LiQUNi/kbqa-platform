# S5-B 服务边界、会话归属、缓存撤权与真实组件证据

对应 [S5 plan](../../stages/s5-security/plan.md) S5-B；状态见 [ledger CP-054](../../ledger.md#cp-054)。

## 1. 修复清单（D-06 落地）

| 文件 | 变更 |
|---|---|
| `PermissionService` | `canRead/canDiscover` 改为**先判成员记录**：显式 `denied` 优先于 `public`（D-06-1） |
| `KnowledgeBaseService` | 新增 `findDocumentSpaceId`（Optional），不再把“文档不存在”抛给调用方 |
| `KnowledgeBaseController` | 文档版本/活跃版本/回滚统一走 `findDocumentSpaceId`，不存在与无权限都返回 403（D-06-2）；成员列表对非管理员隐藏 `denied`（D-06-3） |
| `KbQaService` | 新增 `getMessagesForUser(space, conversation, user, admin)`，把会话归属校验收进服务层（D-06-4） |
| `KbQaController` | 会话消息改调用服务层带 owner 的方法 |

## 2. 测试

```powershell
.\mvnw.cmd -B test
# Tests run: 419, Failures: 0, Errors: 0, Skipped: 13
```

| 测试类 | 项数 | 覆盖 |
|---|---|---|
| `S5PermissionMatrixTest` | 12 | 双账号 + 直接 ID：空间/文档/消息/会话/成员/反馈/列表过滤/匿名 |
| `S5PermissionCounterexampleProbeTest` | 3 | S5-A 三个反例翻转（public+denied、denied 发现、未知文档统一 403） |
| `PermissionServiceTest` | 10 | denied 优先、public 无成员可读、写入/管理角色 |

## 3. 真实组件证据（隔离容器）

环境：MySQL 8.0.46（`kbqa_s5`）、Qdrant 16434、Redis 16479；合成 embedding（仅让 Qdrant 可用，不代表语义质量）。
命令见 [ledger CP-054](../../ledger.md#cp-054)；原始记录：[real-components.json](real-components.json)、[counterexamples-after.json](counterexamples-after.json)。

| 断言 | 实测 |
|---|---|
| 双账号直接 ID（documents/versions/ask） | 全部 403；空间所有者读取 200 |
| public + denied 真实入口 | denied 403、无成员用户 200、空间列表不含该空间 |
| 缓存 scope 撤权 | scope 完全变化；撤权前命中、撤权后同问题 miss（`hitBefore=true/hitAfter=false`） |
| Redis 会话隔离 | 同 conversationId 在两个用户下互不可见（`memoryBackend=redis`） |
| 撤权竞态 | 16 并发中 9 次 200（撤权前完成）、7 次 403、**0 次 5xx**；撤权后 12 并发全部 403 |

容器在测试后按名删除，未复用任何在用实例；未做外部模型调用。

## 4. 判定

- S5-AC-01：矩阵测试 + 服务边界修复 → PASS（自动证据）。
- S5-AC-02：真实 MySQL/Qdrant 双账号入口 → PASS。
- S5-AC-03：缓存 scope + Redis 隔离 + 撤权竞态 → PASS（竞态结论是“无 5xx、撤权后确定性 403”，不是形式化线性一致性证明）。
- S5-AC-04/05：S5-C 执行。

## 5. 限制

- 合成 embedding 只验证“管道与隔离”，不代表真实模型检索质量。
- `X-API-Key` 仍是共享客户端凭据，不是用户身份；S5-C 只检查不落日志。
- 未覆盖多节点共享限流/内存桶（单实例基线）。
