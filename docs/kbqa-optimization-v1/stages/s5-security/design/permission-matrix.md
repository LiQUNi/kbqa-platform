# S5 权限矩阵与 D-06 冻结

本文件是 S5-A 的设计冻结件。它定义“谁能对哪个资源做什么”，并给出反例与测试映射；
实时状态与判定只维护在 [ledger](../../../ledger.md)。

## 1. D-06 决策（冻结）

| 编号 | 决策 | 现状/反例 |
|---|---|---|
| D-06-1 | **显式 `denied` 优先于 `public`**：空间可见性为 public 时，被显式拒绝的成员仍不能读、不能发现该空间 | 当前 `PermissionService.canRead/canDiscover` 先判 public，导致 public+denied 仍可读（S5 反例） |
| D-06-2 | **不存在与无权限对外统一 403**：空间/文档/消息不存在时不得返回 400/404/500 或带“文档不存在”的提示，避免枚举 | 当前 `KnowledgeBaseService.getDocumentSpaceId` 抛 `IllegalArgumentException`，控制器未吞 |
| D-06-3 | 成员列表：`canRead` 可看成员与角色；`denied` 成员只对 `admin` 可见 | 当前非管理员也能看到 denied 条目 |
| D-06-4 | 会话：非管理员只能读自己 `userId` 的消息；管理员可读本空间全部；空会话不返回“存在/不存在”差异 | 控制器已按消息 owner 校验；服务层补 owner 参数 |
| D-06-5 | 缓存上下文必须含 `visibility + role + 活跃知识版本`；撤权/删成员/回滚后必须换 scope（自然 miss），且返回前再校验权限 | `KnowledgeScopeService.scopeFor` 已含 visibility+role+版本；撤权场景需真实组件证据 |
| D-06-6 | 引用详情：消息所有者或被引用消息所属空间的管理员 | 已实现 |
| D-06-7 | 写操作：`writer/admin`；回滚同写权限；`reconcile` 仅 `admin` | 已实现 |
| D-06-8 | 管理面 `/api/admin/**`、`/actuator/**`（除 health）仅 `ROLE_ADMIN` | 已实现（方法级 + 路径级） |
| D-06-9 | 匿名仅可访问静态页、`/api/auth/**`、只读模型/工具/策略/存储状态 | 已实现 |
| D-06-10 | 反馈：`canRead` + 消息所有者；反馈列表仅 `admin` | 已实现 |

D-06 只收紧不放宽；任何放宽需要新决策记录，不能靠改测试绕过。

## 2. 路由权限矩阵

> 全表默认要求登录（`/api/kb/**`、`/api/chat/**`、`/api/agent/**`、`/api/admin/**`、`/api/tools/**`），
> 且非只读公开路径还要求 `X-API-Key`（存量安全基线，S5 不改）。下表“空间权限”列是第二道门。

| 方法与路径 | 空间权限 | 附加约束 |
|---|---|---|
| GET `/api/kb/spaces` | `canDiscover` | denied/public 按 D-06-1 |
| POST `/api/kb/spaces` | 任意登录用户 | 创建者自动 admin |
| GET `/api/kb/spaces/{id}` | `canRead` | |
| GET `/api/kb/spaces/{id}/documents` | `canRead` | |
| POST `/api/kb/spaces/{id}/documents` | `canWrite` | 上传/新版本 |
| POST `/api/kb/spaces/{id}/reconcile` | `canAdmin` | 修复索引 |
| GET `/api/kb/documents/{docId}/versions` | `canRead(spaceOfDoc)` | 文档不存在按 D-06-2 统一 403 |
| GET `/api/kb/documents/{docId}/versions/active` | `canRead(spaceOfDoc)` | 同上 |
| POST `/api/kb/documents/{docId}/rollback/{n}` | `canWrite(spaceOfDoc)` | 同上 |
| GET `/api/kb/spaces/{id}/search` | `canRead` | |
| POST `/api/kb/spaces/{id}/members` | `canAdmin` | 目标角色 reader/writer/admin/denied |
| DELETE `/api/kb/spaces/{id}/members/{userId}` | `canAdmin` | |
| GET `/api/kb/spaces/{id}/members` | `canRead` | denied 条目仅 admin 可见（D-06-3） |
| POST `/api/kb/spaces/{id}/ask` | `canRead` | |
| POST `/api/kb/feedback` | `canRead` + 消息 owner | |
| GET `/api/kb/spaces/{id}/feedback` | `canAdmin` | |
| GET `/api/kb/messages/{messageId}/citations` | `canRead` + (owner 或 admin) | |
| GET `/api/kb/spaces/{id}/conversations/{cid}/messages` | `canRead` + (owner 或 admin) | 服务层带 owner 校验（D-06-4） |
| `/api/chat/**` | 登录 | 历史/清空按 `user::conversationId` 隔离；公开的只有 models/tools/strategies/storage-status(GET) |
| `/api/agent/**` | 登录 | 不再匿名放行 |
| `/api/admin/**` | `ROLE_ADMIN` | 用量/路由/Prompt/评测 |
| `/actuator/**` | `ROLE_ADMIN` | health 除外 |
| `/api/auth/**` | 匿名 | 注册/登录 |

## 3. 直接 ID 反例（必须由测试覆盖）

1. 用户 A 用用户 B 空间的 `spaceId` 调 ask/search/documents → 403；A 在 public 空间被 denied → 403（D-06-1）。
2. 用户 A 用 B 空间的 `documentId` 查版本/回滚 → 403；文档不存在 → **同样的 403**（D-06-2）。
3. 用户 A 用 B 的 `messageId` 查引用/反馈 → 403；消息不存在 → 403。
4. 用户 A 猜 B 的 `conversationId` 查消息 → 403 或空（不泄露存在性）；管理员可读。
5. reader 尝试上传/回滚 → 403；writer 尝试 reconcile/加成员 → 403。
6. 撤权后同一 conversationId/同一缓存上下文：读取被拒，缓存不得复用旧答案（D-06-5）。

## 4. 明确 N/A 与限制

- 前端隐藏按钮不算授权；所有判定在服务端。
- 公开空间的“只读匿名”不成立：`/api/kb/**` 仍要求登录 + API Key（存量基线）。
- 不新增 OAuth/SSO、资源级 ACL、字段级脱敏；这些不在 S5 spec 范围。
- `agent.security.api-key` 是共享客户端凭据，不是用户身份；S5-C 只做密钥不落日志与轮换说明，不改造协议。

## 5. 与验收的映射

| 断言 | 覆盖方式 |
|---|---|
| S5-AC-01 路由与服务边界 | `S5PermissionMatrixTest`（控制器/服务层，双账号双空间） |
| S5-AC-02 真实 DB/Qdrant 入口 | `S5RealComponentsIT`（S5-B，隔离容器） |
| S5-AC-03 缓存/撤权竞态 | `S5CacheRevocationIT`（S5-B，真实 Redis + Qdrant 缓存 + 并发） |
| S5-AC-04 注入不越权 | `S5PromptInjectionTest`（S5-C） |
| S5-AC-05 审计与脱敏 | `S5AuditTrailTest` + `S5LogRedactionTest`（S5-C） |
| S5-AC-06 报告 | `evidence/s5-c/report.md` |
