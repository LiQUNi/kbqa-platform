param([Parameter(Mandatory=$true)][string]$VersionRoot)
$ErrorActionPreference='Stop'
$version=(Resolve-Path -LiteralPath $VersionRoot).Path
if($version -notlike '*\docs\kbqa-optimization-v1'){throw 'Unexpected namespace'}
$commandResult=Join-Path $version 'evidence/live-baseline-attempt2/command-result.json'
if(-not(Test-Path -LiteralPath $commandResult)){throw 'Do not stop proxy before the observer process has exited'}
$statePath=Join-Path $version 'evidence/live-proxy-attempt2/budget-state.json'
$state=Get-Content -LiteralPath $statePath -Raw|ConvertFrom-Json
if($state.pendingCny -ne 0 -or $state.openingAccountedAndReservedCny -ne 1.560099){throw 'Pending request or lost opening reservation'}
$ready=Get-Content -LiteralPath (Join-Path $version 'evidence/live-proxy-attempt2/ready.json') -Raw|ConvertFrom-Json
$process=Get-CimInstance Win32_Process -Filter "ProcessId=$($ready.pid)"
if($process){
  if($process.Name -ne 'node.exe' -or $process.CommandLine -notlike '*budget-proxy.mjs*' -or $process.CommandLine -notlike '*live-proxy-attempt2*'){throw 'Refuse stopping unverified process'}
  Stop-Process -Id $ready.pid -ErrorAction Stop
}
[ordered]@{at=(Get-Date).ToUniversalTime().ToString('o');pid=$ready.pid;action='stopped after observer exit';finalBudget=$state;priorUnknownReservationReleased=$false;budgetReset=$false}|ConvertTo-Json -Depth 8|Set-Content -Encoding utf8 (Join-Path $version 'evidence/live-proxy-attempt2/closed.json')
Write-Output 'Owned retry proxy stopped; cumulative budget and evidence retained.'
