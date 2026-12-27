param([Parameter(Mandatory=$true)][int]$JavaPid,[Parameter(Mandatory=$true)][string]$RunId,[Parameter(Mandatory=$true)][string]$Output)
$ErrorActionPreference='Stop'
$initial=Get-CimInstance Win32_Process -Filter "ProcessId=$JavaPid"
$owned=$false;$ancestor=$initial
for($depth=0;$depth -lt 6 -and $ancestor;$depth++){
  if($ancestor.CommandLine -like "*$RunId*"){$owned=$true;break}
  $ancestor=Get-CimInstance Win32_Process -Filter "ProcessId=$($ancestor.ParentProcessId)"
}
if(-not $initial -or $initial.Name -notmatch '^java(w)?\.exe$' -or -not $owned){throw 'Refuse sampling a process outside this isolated run'}
while($true){
  $sample=Get-Process -Id $JavaPid -ErrorAction SilentlyContinue
  if(-not $sample){break}
  [ordered]@{atUtc=(Get-Date).ToUniversalTime().ToString('o');pid=$JavaPid;cpuSeconds=$sample.CPU;workingSetBytes=$sample.WorkingSet64;privateMemoryBytes=$sample.PrivateMemorySize64;threads=$sample.Threads.Count;processorCount=[Environment]::ProcessorCount}|ConvertTo-Json -Compress|Add-Content -Encoding utf8 -LiteralPath $Output
  Start-Sleep -Seconds 2
}
