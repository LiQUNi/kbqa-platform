param([Parameter(Mandatory=$true)][string]$VersionRoot)
$ErrorActionPreference='Stop'
$versionPath=(Resolve-Path -LiteralPath $VersionRoot).Path
if($versionPath -notlike '*\docs\kbqa-optimization-v1'){throw 'Unexpected evidence namespace'}
$resourceFile=Join-Path $versionPath 'evidence/components/resources.json'
$resource=Get-Content -LiteralPath $resourceFile -Raw|ConvertFrom-Json
$runId=$resource.runId
if($runId -notmatch '^s0-[0-9]{8}-[0-9]{6}$'){throw 'Unexpected owner ID'}
$events=@()
foreach($item in $resource.resources){
  $actual=docker inspect --format '{{json .}}' $item.id|ConvertFrom-Json
  if($LASTEXITCODE -ne 0 -or $actual.Id -ne $item.id -or $actual.Config.Labels.'kbqa.s0.run' -ne $runId -or $actual.Name -ne "/$($item.name)"){throw 'Refuse deleting unverified container'}
  if(@($actual.Mounts|Where-Object{$_.Type -ne 'tmpfs'}).Count){throw 'Refuse deleting unexpected persistent mount'}
  $deleted=docker rm -f $item.id
  if($LASTEXITCODE -ne 0){throw 'Owned container cleanup failed'}
  $events+=[ordered]@{kind='container';id=$deleted;owner=$runId;action='removed after evidence snapshot'}
}
foreach($name in @($resource.network,"$runId-host")){
  $net=docker network inspect $name|ConvertFrom-Json
  if($LASTEXITCODE -ne 0 -or $net[0].Labels.'kbqa.s0.run' -ne $runId -or $net[0].Name -ne $name){throw 'Refuse deleting unverified network'}
  if($net[0].Containers.PSObject.Properties.Count){throw 'Refuse deleting a network with remaining containers'}
  docker network rm $name|Out-Null
  if($LASTEXITCODE -ne 0){throw 'Owned network cleanup failed'}
  $events+=[ordered]@{kind='network';id=$net[0].Id;name=$name;owner=$runId;action='removed'}
}
foreach($mode in @('fake','live')){
  $ready=Get-Content -LiteralPath (Join-Path $versionPath "evidence/$mode-proxy/ready.json") -Raw|ConvertFrom-Json
  $proc=Get-CimInstance Win32_Process -Filter "ProcessId=$($ready.pid)"
  if($proc){
    if($proc.Name -ne 'node.exe' -or $proc.CommandLine -notlike '*budget-proxy.mjs*' -or $proc.CommandLine -notlike "*$mode-proxy*"){throw 'Refuse stopping unverified proxy process'}
    Stop-Process -Id $ready.pid -ErrorAction Stop
    $events+=[ordered]@{kind='proxy';mode=$mode;pid=$ready.pid;action='stopped';liveAccountingReset=$false}
  }
}
[ordered]@{at=(Get-Date).ToUniversalTime().ToString('o');runId=$runId;events=$events;volumesRemoved=0;existingUserResourcesTouched=$false}|ConvertTo-Json -Depth 8|Set-Content -Encoding utf8 (Join-Path $versionPath 'evidence/components/cleanup.json')
Write-Output 'Owned ephemeral resources and proxies cleaned; evidence retained.'
