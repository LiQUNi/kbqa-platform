# main 分支 CI 变绿记录（S7-AC-05 前置）

- 采集时间：2026-12-28 15:00（Asia/Shanghai）
- 远端：`https://github.com/LiQUNi/kbqa-platform.git`，默认分支 `main`，HEAD `378ffec`
- Workflow：[`.github/workflows/ci.yml`](../../../../.github/workflows/ci.yml)（`KBQA CI`）

## 运行结果

| 项 | 值 |
|---|---|
| Run | `#31`，<https://github.com/LiQUNi/kbqa-platform/actions/runs/52319594356> |
| Commit | `378ffec`（`chore(security): scope gitleaks allowlists to historical commits and normalize test placeholders`） |
| 触发 | push（14:52） |
| 总耗时 | 2m 19s |
| 结论 | **Success** |

| Job 显示名（逐字，与 ci.yml 的 `name:` 一致） | 结果 | 耗时 |
|---|---|---|
| `Build & Test (JDK 21)` | succeeded | 1m 55s |
| `Required Regression Gate (security/version/cache/quality/dev)` | succeeded | 6s |

## 证据强度与已知限制

- 两个 job 的显示名与 `ci.yml` 第 18、62 行的 `name:` 完全一致 → 可作为分支保护 `required_status_checks.contexts` 的取值。
- Summary 页 Artifacts 显示 `surefire-reports` 已上传（612 KB，sha256 `1bbf6b4999ca48da51856001259ea84c59b7fe4b0cf48348adc94c1403641dc3`），说明 Maven Surefire 实际执行了测试（`-DskipTests` 不会产出该产物）。
- **限制 1**：本次采集使用的是未登录浏览器会话，步骤日志显示 “Sign in to view logs”，因此**未能逐字引用**构建日志中的 `Tests run:` 汇总行；测试确实执行的结论由 `surefire-reports` 产物支撑，属间接证据。
- **限制 2**：CI 侧耗时 1m 55s 明显短于本机全量回归（约 9 分钟），差异原因（缓存命中/运行器规格）未逐一取证，不据此推断“CI 覆盖等于本机覆盖”。
- 前一版 `Build & Test (JDK 21)` 在 `94b2d5e` 上失败（`Secret scan` 命中 35 处历史泄漏，25s 失败），处置记录见 [ledger CP-077/CP-078](../../ledger.md#cp-077)。

## 对 S7-AC-05 的意义

- 已满足的前置条件：远端默认分支存在两个具名 check、且当前为**绿**，可被 GitHub 分支保护选中。
- **仍未满足**：分支保护规则本身（required checks 勾选、必须 PR、up-to-date）尚未配置，因此 S7-AC-05 继续记为**未完成**。
- 配置步骤与留证要求见 [branch-protection-checklist.md](branch-protection-checklist.md) §2、§3。
