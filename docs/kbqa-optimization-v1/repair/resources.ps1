param([ValidateSet('Create','Remove')][string]$Action='Create',[string]$OutputDir='')
$ErrorActionPreference='Stop'
$repairRoot=$PSScriptRoot
# A new attempt must use its own evidence directory; never reuse an old verified.json.
$out=if($OutputDir){[System.IO.Path]::GetFullPath($OutputDir)}else{Join-Path $repairRoot 'evidence/components'}
if($Action -eq 'Create'){
  if(Test-Path -LiteralPath (Join-Path $out 'verified.json')){throw 'Do not reuse an existing evidence resource set'}
  $owner='s0-'+(Get-Date -Format yyyyMMdd-HHmmss)
  & (Join-Path $repairRoot '../baseline/prepare-components.ps1') -RunId $owner -Output $out | Out-Null
  if($LASTEXITCODE -ne 0){throw 'Prepare components failed'}
  $record=Get-Content -LiteralPath (Join-Path $out 'resources.json') -Raw|ConvertFrom-Json
  $hostNetwork="$owner-host"
  $hostNetworkId=docker network create --label "kbqa.s0.run=$owner" --opt com.docker.network.bridge.enable_ip_masquerade=false $hostNetwork
  if($LASTEXITCODE -ne 0){throw 'Create private host-access network failed'}
  $components=foreach($item in $record.resources){
    docker network connect $hostNetwork $item.id
    if($LASTEXITCODE -ne 0){throw 'Connect owned network failed'}
    $actual=docker inspect --format '{{json .}}' $item.id|ConvertFrom-Json
    if($actual.Config.Labels.'kbqa.s0.run' -ne $owner -or $actual.Id -ne $item.id){throw 'Owner mismatch'}
    [ordered]@{component=$item.component;id=$item.id;name=$item.name;owner=$owner;ports=$actual.NetworkSettings.Ports;image=$actual.Image;memoryBytes=$actual.HostConfig.Memory;tmpfs=$actual.HostConfig.Tmpfs;mounts=$actual.Mounts}
  }
  [ordered]@{owner=$owner;networks=@($record.network,$hostNetwork);hostNetworkId=$hostNetworkId;components=@($components);at=(Get-Date).ToUniversalTime().ToString('o')}|ConvertTo-Json -Depth 12|Set-Content -Encoding utf8 (Join-Path $out 'verified.json')
  Write-Output 'New owned components verified; no original resources reused.'
}else{
  $record=Get-Content -LiteralPath (Join-Path $out 'verified.json') -Raw|ConvertFrom-Json
  $removed=@()
  foreach($item in $record.components){
    $actual=docker inspect --format '{{json .}}' $item.id|ConvertFrom-Json
    if($LASTEXITCODE -ne 0 -or $actual.Id -ne $item.id -or $actual.Name -ne "/$($item.name)" -or $actual.Config.Labels.'kbqa.s0.run' -ne $record.owner){throw 'Refuse deleting unverified container'}
    if(@($actual.Mounts|Where-Object{$_.Type -ne 'tmpfs'}).Count){throw 'Unexpected persistent mount'}
    docker rm -f $item.id | Out-Null
    if($LASTEXITCODE -ne 0){throw 'Owned container cleanup failed'}
    $removed+=$item.id
  }
  foreach($name in $record.networks){
    $network=docker network inspect $name|ConvertFrom-Json
    if($LASTEXITCODE -ne 0 -or $network[0].Labels.'kbqa.s0.run' -ne $record.owner -or $network[0].Containers.PSObject.Properties.Count){throw 'Refuse deleting unverified/in-use network'}
    docker network rm $name | Out-Null
    if($LASTEXITCODE -ne 0){throw 'Owned network cleanup failed'}
  }
  [ordered]@{at=(Get-Date).ToUniversalTime().ToString('o');owner=$record.owner;removedIds=$removed;removedNetworks=$record.networks;volumesRemoved=0;existingResourcesTouched=$false}|ConvertTo-Json -Depth 6|Set-Content -Encoding utf8 (Join-Path $out 'cleanup.json')
  Write-Output 'Only this repair resource set removed; evidence retained.'
}
