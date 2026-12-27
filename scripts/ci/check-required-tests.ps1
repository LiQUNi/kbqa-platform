param(
    [string]$ReportsDir = "target/surefire-reports",
    [string]$RequiredFile = "scripts/ci/required-tests.txt",
    [int]$MinTotal = 400
)
# S7-C 本地等价门禁（与 scripts/ci/check-required-tests.py 同逻辑；CI 在 ubuntu 上跑 Python 版）
$required = Get-Content $RequiredFile -Encoding utf8 | ForEach-Object { $_.Trim() } | Where-Object { $_ -and -not $_.StartsWith('#') }
$xmls = Get-ChildItem $ReportsDir -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue
$total = 0
foreach ($x in $xmls) {
    [xml]$doc = Get-Content $x.FullName -Encoding utf8
    $total += [int]$doc.testsuite.tests
}
$missing = @()
$failed = @()
foreach ($cls in $required) {
    $path = Join-Path $ReportsDir "TEST-$cls.xml"
    if (-not (Test-Path $path)) { $missing += $cls; continue }
    [xml]$doc = Get-Content $path -Encoding utf8
    $ts = $doc.testsuite
    $tests = [int]$ts.tests; $failures = [int]$ts.failures; $errors = [int]$ts.errors; $skipped = [int]$ts.skipped
    if ($tests -le 0 -or $failures -gt 0 -or $errors -gt 0 -or $skipped -gt 0) {
        $failed += "$cls tests=$tests failures=$failures errors=$errors skipped=$skipped"
    }
}
Write-Output "[CI-GATE] required=$($required.Count) total_tests_in_reports=$total min_total=$MinTotal"
if ($missing.Count -gt 0) {
    Write-Output "[CI-GATE] MISSING required suites:"
    $missing | ForEach-Object { Write-Output "  - $_" }
}
if ($failed.Count -gt 0) {
    Write-Output "[CI-GATE] FAILED/SKIPPED required suites:"
    $failed | ForEach-Object { Write-Output "  - $_" }
}
if ($total -lt $MinTotal) {
    Write-Output "[CI-GATE] total tests $total below minimum $MinTotal (possible silent skip/trim)"
}
$ok = ($missing.Count -eq 0 -and $failed.Count -eq 0 -and $total -ge $MinTotal)
Write-Output ("[CI-GATE] RESULT=" + $(if ($ok) { 'PASS' } else { 'FAIL' }))
if (-not $ok) { exit 1 } else { exit 0 }
