param(
    [string]$OnlyIds = '',
    [string]$OutName = 'review-worksheet-s1.md',
    [string]$RoundLabel = '第 2 轮'
)
$ErrorActionPreference = 'Stop'
$root = 'd:\project\ai-agent\docs\kbqa-optimization-v1'
$dataDir = Join-Path $root 'data\eval'

$items = @()
$items += Get-Content (Join-Path $dataDir 'dev.jsonl') -Encoding utf8 | ForEach-Object { $_ | ConvertFrom-Json }
$items += Get-Content (Join-Path $dataDir 'holdout.jsonl') -Encoding utf8 | ForEach-Object { $_ | ConvertFrom-Json }

$allItems = $items
$round2 = [bool]$OnlyIds
if ($round2) {
    $keep = @($OnlyIds.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    $picked = @($items | Where-Object { $keep -contains $_.id })
    if ($picked.Count -ne $keep.Count) {
        $missed = @($keep | Where-Object { $picked.id -notcontains $_ })
        throw "OnlyIds 中未命中用例: $($missed -join ',')"
    }
    $items = @(foreach ($id in $keep) { $picked | Where-Object { $_.id -eq $id } })
}

$evidence = @{}
Get-Content (Join-Path $dataDir 'evidence.jsonl') -Encoding utf8 | ForEach-Object {
    $e = $_ | ConvertFrom-Json
    $evidence[$e.evidenceId] = $e
}

$reviewed = @{}
if (-not $round2) {
    'trav-001','trav-002','trav-003','trav-004','trav-005','trav-006' | ForEach-Object { $reviewed[$_] = '用户已查看，通过' }
    $reviewed['trav-007'] = '用户已查看，已按您意见修订为 rev2'
}

function Get-Family([string]$id) {
    return ($id -split '-')[0]
}

$familyName = @{
    'trav' = '退改规范 V2.0（travel-ota/refund-change-policy-v2）'
    'cs'   = '客服升级流程（travel-ota/customer-service-escalation）'
    'reg'  = '监管基线（travel-ota/regulatory-baseline）'
    'hb'   = '员工手册（employee-handbook）'
    'rel'  = '发布手册 V2（release-manual-v2）'
    'htl'  = '酒店取消与担保（ops/hotel-cancellation-guarantee）'
    'bag'  = '行李与超售（ops/baggage-and-oversale）'
    'inv'  = '发票与结算（ops/invoice-and-settlement）'
    'mbr'  = '会员与优惠券（ops/loyalty-and-coupon）'
    'prv'  = '隐私数据请求（ops/privacy-data-request）'
    'qc'   = '质量审计与录音（ops/quality-audit-and-recording）'
    'spx'  = '特殊旅客服务（ops/special-passenger-service）'
    'tkt'  = '机票改签与姓名更正（ops/ticket-change-and-name-correction）'
    'ins'  = '保险与签证协助（ops/insurance-and-visa-assist）'
}

$tagCount = @{}
$noAnswer = 0
foreach ($it in $allItems) {
    foreach ($t in $it.tags) { if ($tagCount.ContainsKey($t)) { $tagCount[$t]++ } else { $tagCount[$t] = 1 } }
    if (-not $it.answerable) { $noAnswer++ }
}

$sb = [System.Text.StringBuilder]::new()
if ($round2) {
    [void]$sb.AppendLine('# S1 改动项复判工作单（' + $RoundLabel + '，仅改动项）')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('本文件只列上一轮判定为「修改 / 拒绝」的 ' + $items.Count + ' 条用例在修订后的样子，供**用户本人**复判；其余用例不在本单内。')
    [void]$sb.AppendLine('AI 生成此清单**不等于**复判；未勾选的条目一律记“待复判”，不得推断为通过。')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('- 数据集：s1.0 修订后（各轮判定逐条见 [review-verdicts-s1.jsonl](review-verdicts-s1.jsonl)）')
    [void]$sb.AppendLine('- 每条含：修订后的问、追问（多轮）、参考事实、本条修订说明、证据原文与版本/行号')
    [void]$sb.AppendLine('- 修订依据：逐轮判定意见见 [review-verdicts-s1.jsonl](review-verdicts-s1.jsonl)；汇总见 [review-record](review-record.md)')
} else {
    [void]$sb.AppendLine('# S1 人工复核工作单（S1-AC-02 / S1-AC-04）')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('本文件只做一件事：把 179 条标注用例和它们的证据原文摆在一起，供**用户本人**逐条判定。')
    [void]$sb.AppendLine('AI 生成此清单**不等于**人工复核；未填写的条目一律记“未复核”，不得推断为通过。')
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine("- 数据集：s1.0（Dev 133 / Holdout 46，共 $($items.Count) 条）")
    [void]$sb.AppendLine('- 证据原文来源：`data/eval/evidence.jsonl`（`excerpt` 为原文片段，`factSummary` 为事实摘要）')
    [void]$sb.AppendLine('- 判定口径见 [annotation-guideline](annotation-guideline.md) 第 9 节；进度登记见 [review-record](review-record.md)')
}
[void]$sb.AppendLine('')
[void]$sb.AppendLine('## 0. 怎么用（3 步）')
[void]$sb.AppendLine('')
[void]$sb.AppendLine('1. 逐条看：先读“问”（多轮题含追问），再读“参考事实”与“本条修订说明”，然后对照“证据原文”判断参考事实是否被原文支持、数字是否一致、可答性是否正确。')
[void]$sb.AppendLine('2. 在每条的 `判定：` 行后打勾：`[x] 通过` / `[x] 修改` / `[x] 拒绝`，并在 `备注：` 后写一句话理由（拒绝/修改必须写）。')
[void]$sb.AppendLine('3. 全部或部分完成后告诉我进度，我按您的勾选回写台账并更新 `review-record.md`；勾选只登记，不改写您的判定。')
[void]$sb.AppendLine('')
[void]$sb.AppendLine('> 判定含义：**通过**＝问题、参考事实、证据三者一致且可答性正确；**修改**＝方向对但参考事实/措辞/证据需调整；**拒绝**＝问题不成立（不可答判断错误、前提错误、证据不支持、重复等）。')
[void]$sb.AppendLine('')
[void]$sb.AppendLine('## 1. 覆盖度快照（对应 S1-AC-04）')
[void]$sb.AppendLine('')
[void]$sb.AppendLine('| 题型标签 | 条数 |')
[void]$sb.AppendLine('|---|---|')
foreach ($k in ($tagCount.Keys | Sort-Object { $tagCount[$_] } -Descending)) {
    [void]$sb.AppendLine("| ``$k`` | $($tagCount[$k]) |")
}
[void]$sb.AppendLine("| 不可答（answerable=false） | $noAnswer |")
[void]$sb.AppendLine('')
[void]$sb.AppendLine('> S1-AC-04 要求：每个题型标签 ≥6 条、`multi-hop`/`version-conflict` ≥10 条、`no-answer` ≥15 条。上表数字用于您核对覆盖度是否达标。')
if ($round2) {
    [void]$sb.AppendLine('> 修订后 `no-answer` 为 13 条，**低于 ≥15 门槛**（trav-022、rel-012 由不可答改可答），其余标签达标；原因与是否补题见 [review-record](review-record.md) §4.5。')
}
[void]$sb.AppendLine('')
[void]$sb.AppendLine('## 2. 逐条复核')
[void]$sb.AppendLine('')

$order = @('trav','cs','reg','hb','rel','htl','bag','inv','mbr','prv','qc','spx','tkt','ins')
$idx = 0
foreach ($fam in $order) {
    $group = $items | Where-Object { (Get-Family $_.id) -eq $fam }
    if (-not $group) { continue }
    [void]$sb.AppendLine("### 2.$($order.IndexOf($fam)+1) $($familyName[$fam])（$($group.Count) 条）")
    [void]$sb.AppendLine('')
    foreach ($it in $group) {
        $idx++
        $ans = if ($it.answerable) { '可答' } else { '不可答' }
        $tags = ($it.tags -join ', ')
        $done = $reviewed[$it.id]
        [void]$sb.AppendLine("#### $idx. ``$($it.id)`` · $ans · $tags · $($it.split) · rev$($it.annotationRevision)")
        [void]$sb.AppendLine('')
        [void]$sb.AppendLine("**问**：$($it.question)")
        [void]$sb.AppendLine('')
        if ($it.turns -and $it.turns.Count -gt 1) {
            $t = 0
            foreach ($turn in $it.turns) {
                $t++
                $label = if ($t -eq 1) { '第 1 轮（首问）' } else { "第 $t 轮追问" }
                [void]$sb.AppendLine("- ${label}：$turn")
            }
            [void]$sb.AppendLine('')
        }
        $n = 0
        foreach ($f in $it.referenceFacts) { $n++; [void]$sb.AppendLine("- 参考事实 $n：$f") }
        if ($it.forbiddenFacts -and $it.forbiddenFacts.Count -gt 0) {
            [void]$sb.AppendLine("- 禁止事实：$($it.forbiddenFacts -join '；')")
        }
        if (-not $it.answerable) {
            [void]$sb.AppendLine("- 不可答类型：``$($it.expectedRefusalReason)``")
            if ($it.revisionNote) {
                [void]$sb.AppendLine("- 具体缺失依据：$($it.revisionNote)")
            } else {
                [void]$sb.AppendLine('- 具体缺失依据：**未登记**（须核对所问确实不在语料内后再补写）')
            }
        } elseif ($it.revisionNote) {
            [void]$sb.AppendLine("- 本条修订说明：$($it.revisionNote)")
        }
        [void]$sb.AppendLine('')
        foreach ($eid in $it.evidenceIds) {
            $ev = $evidence[$eid]
            if ($ev) {
                $ex = $ev.excerpt
                if ($ex.Length -gt 320) { $ex = $ex.Substring(0, 320) + '…' }
                [void]$sb.AppendLine("- 证据 ``$eid``（$($ev.versionLabel) · 行 $($ev.lineStart)-$($ev.lineEnd) · $($ev.docKey)）")
                [void]$sb.AppendLine("  - 摘要：$($ev.factSummary)")
                [void]$sb.AppendLine("  - 原文：$ex")
            } else {
                [void]$sb.AppendLine("- 证据 ``$eid``：**未在 evidence.jsonl 中找到**")
            }
        }
        [void]$sb.AppendLine('')
        if ($done) {
            [void]$sb.AppendLine("判定：[x] 通过　[ ] 修改　[ ] 拒绝　备注：已复核（$done）")
        } else {
            [void]$sb.AppendLine('判定：[ ] 通过　[ ] 修改　[ ] 拒绝　备注：')
        }
        [void]$sb.AppendLine('')
    }
}

$mdPath = Join-Path $root "eval\$OutName"
[System.IO.File]::WriteAllText($mdPath, ($sb.ToString().TrimEnd() + "`n"), [System.Text.UTF8Encoding]::new($false))

if (-not $round2) {
    $rows = foreach ($it in $items) {
        [pscustomobject]@{
            id            = $it.id
            split         = $it.split
            family        = Get-Family $it.id
            answerable    = $it.answerable
            tags          = ($it.tags -join '/')
            question      = $it.question
            referenceFact = ($it.referenceFacts -join ' | ')
            evidenceIds   = ($it.evidenceIds -join '/')
            verdict       = if ($reviewed[$it.id]) { '通过' } else { '' }
            remark        = if ($reviewed[$it.id]) { $reviewed[$it.id] } else { '' }
        }
    }
    $csvPath = Join-Path $root 'eval\review-worksheet-s1.csv'
    $rows | Export-Csv -Path $csvPath -NoTypeInformation -Encoding utf8BOM
    "csv_rows=$($rows.Count) csv_kb=$([math]::Round((Get-Item $csvPath).Length/1KB))"
}

"md_lines=$((Get-Content $mdPath).Count) md_kb=$([math]::Round((Get-Item $mdPath).Length/1KB)) items=$($items.Count)"
