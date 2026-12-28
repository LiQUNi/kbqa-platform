# S7-AC-05 分支保护配置清单（外部权限，由仓库管理员执行）

本文件是 S7-AC-05「CI 能阻断回归」中**外部保护配置实证**部分的操作清单与留证要求。
按 AGENTS 与 S7 spec：外部配置无授权时只能交付步骤并让对应断言保持**未完成**，
不得用“CI 已有门禁”代替“保护配置确有实证”。

- 当前状态：**未完成（等待仓库管理员配置与证据）**。证据入库前 S7-AC-05 不得判通过。
- 生成时间：2026-12-28，对应本地 HEAD `294857a`（分支 `v1-s1-corpus-eval`）。

## 1. 事实前提

| 项目 | 值 |
|---|---|
| 远端仓库 | `https://github.com/LiQUNi/kbqa-platform.git`（`origin`） |
| 默认分支 | `main`（保护规则应至少覆盖 main；develop 可选） |
| 本地分支状态 | `v1-s1-corpus-eval`（**未推送**；未执行 push/merge/tag/release） |
| 只读探测结果 | 未认证 GitHub API 返回 `403 rate limit exceeded`，本代理无法在不使用凭据的情况下自证远端配置 |
| 工作流文件 | [`.github/workflows/ci.yml`](../../../../.github/workflows/ci.yml) |
| 需设为 required 的 job 显示名 | `Build & Test (JDK 21)`、`Required Regression Gate (security/version/cache/quality/dev)` |

> 提醒：required status checks 只有在对应 workflow **至少运行过一次**（该 check 名称在 GitHub 上出现过）时才可被选中。
> 若远端尚无运行记录，先推送一次 `main` 或开一个 PR 触发 CI，再设置 required checks。

## 2. 网页操作步骤（GitHub 管理员）

1. 打开 `https://github.com/LiQUNi/kbqa-platform/settings/branches`。
2. 「Branch protection rules」→「Add branch protection rule」（或 Rulesets → New ruleset）。
3. Branch name pattern 填 `main`。
4. 勾选：
   - **Require a pull request before merging**（建议同时 Required approvals = 1）
   - **Require status checks to pass before merging**
     - 搜索并添加：`Build & Test (JDK 21)`
     - 搜索并添加：`Required Regression Gate (security/version/cache/quality/dev)`
   - **Require branches to be up to date before merging**
   - **Do not allow bypassing the above settings**（可选，但更接近“门禁不可绕过”）
5. 保存。

## 3. 留证要求（三选一即可，建议 a+b 都留）

| 证据 | 采集方式 | 存放位置 |
|---|---|---|
| a. 配置页面截图 | 设置页 + required checks 列表清晰可见 | `evidence/s7-d/branch-protection-settings.png` |
| b. API 响应 JSON | 见下方命令，把输出保存为 JSON | `evidence/s7-d/branch-protection-api.json` |
| c. 阻断演示（最强证据） | 开一个故意让必选测试失败的 PR，截取「Checks 失败 + Merge 按钮禁用」页面 | `evidence/s7-d/branch-protection-blocked-pr.png` |

API 采集命令（PowerShell，token 只从环境变量读取，**不要写进任何文件或命令历史**）：

```powershell
$env:GITHUB_TOKEN = Read-Host -AsSecureString | ConvertFrom-SecureString -AsPlainText   # 或由管理员在本地临时设置
$h = @{ Authorization = "Bearer $env:GITHUB_TOKEN"; "User-Agent" = "kbqa-audit"; Accept = "application/vnd.github+json" }
Invoke-RestMethod -Uri "https://api.github.com/repos/LiQUNi/kbqa-platform/branches/main/protection" -Headers $h |
  ConvertTo-Json -Depth 12 | Out-File -Encoding utf8 docs/kbqa-optimization-v1/evidence/s7-d/branch-protection-api.json
Remove-Item Env:GITHUB_TOKEN
```

判定用关键字段：`required_status_checks.contexts` 同时包含上述两个 job 显示名；
`required_pull_request_reviews` 非空；`enforce_admins.enabled` 记录实际取值（不改写事实）。

## 4. 代理侧复核（证据到位后执行）

1. 核对 `branch-protection-api.json` 中 `contexts` 与 ci.yml 的 job 显示名完全一致。
2. 核对截图/JSON 的来源仓库与默认分支与第 1 节一致。
3. 在 [核心验收索引](../s7-c/core-acceptance-index.md) 与台账登记：证据文件、采集时间、判定；
   S7-AC-05 只有在“故意失败的 CI 或等价隔离演练（已在 S7-C 完成）+ 保护配置实证”两者同时成立时才可判通过。
4. 若只提供截图而无 API JSON，须在台账注明“以截图为准、未取得 API 结构化证据”，不夸大证据强度。

## 5. 已知边界

- 本清单不包含 push/PR/远端写操作授权；执行前需仓库管理员明确执行。
- 保护规则只约束远端合并路径，不改变本地测试与门禁脚本行为（见 `scripts/ci/`）。
- 若后续对 main 采用 Rulesets 而非 Branch protection rules，API 端点不同
  （`/repos/{owner}/{repo}/rulesets`），留证时需说明所用机制。
