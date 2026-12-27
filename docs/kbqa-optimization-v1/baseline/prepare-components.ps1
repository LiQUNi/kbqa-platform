param([Parameter(Mandatory=$true)][string]$RunId,[Parameter(Mandatory=$true)][string]$Output)
$ErrorActionPreference='Stop'
if($RunId -notmatch '^s0-[0-9]{8}-[0-9]{6}$'){throw 'Unexpected run ID'}
New-Item -ItemType Directory -Force -Path $Output|Out-Null
$network="$RunId-internal"
$existing=@(docker network ls --filter "name=^${network}$" --format '{{.ID}}')
if($existing.Count){throw 'Network name already exists; inspect instead of reusing'}
$networkId=docker network create --internal --label "kbqa.s0.run=$RunId" $network
if($LASTEXITCODE -ne 0){throw 'Create network failed'}
$resources=@()
$definitions=@(
  @{name='qdrant';image='sha256:688a2aad51c5d5321b475f797ba54d706c712988b80a20d4a56bc70b321f3649';memory='512m';cpus='1';ports=@(6333,6334);tmp='/qdrant/storage:rw,size=256m';args=@()},
  @{name='redis';image='sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe';memory='128m';cpus='0.5';ports=@(6379);tmp='/data:rw,size=32m';args=@('redis-server','--save','','--appendonly','no','--maxmemory','64mb')},
  @{name='mysql';image='sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378';memory='1g';cpus='1';ports=@(3306);tmp='/var/lib/mysql:rw,size=512m';args=@()}
)
foreach($definition in $definitions){
  $name="$RunId-$($definition.name)"
  if(@(docker ps -a --filter "name=^${name}$" --format '{{.ID}}').Count){throw 'Container name exists; do not reuse'}
  $args=@('run','-d','--pull','never','--name',$name,'--label',"kbqa.s0.run=$RunId",'--network',$network,'--memory',$definition.memory,'--memory-swap',$definition.memory,'--cpus',$definition.cpus,'--tmpfs',$definition.tmp)
  foreach($port in $definition.ports){$args+=@('-p',"127.0.0.1::${port}")}
  if($definition.name -eq 'mysql'){$args+=@('-e','MYSQL_ROOT_PASSWORD=s0-synthetic-root','-e','MYSQL_DATABASE=kbqa_s0','-e','MYSQL_USER=s0user','-e','MYSQL_PASSWORD=s0-synthetic-db')}
  $args+=@($definition.image)+$definition.args
  $id=docker @args
  if($LASTEXITCODE -ne 0){throw "Create component failed: $($definition.name)"}
  $record=docker inspect --format '{{json .}}' $id|ConvertFrom-Json
  if($record.Config.Labels.'kbqa.s0.run' -ne $RunId){throw 'Resource owner mismatch'}
  if(@($record.Mounts|Where-Object{$_.Type -ne 'tmpfs'}).Count){throw 'Unexpected durable mount; stop for inspection'}
  $resources+= [ordered]@{component=$definition.name;id=$id;name=$name;image=$record.Image;owner=$RunId;ports=$record.NetworkSettings.Ports;mounts=$record.Mounts;memoryBytes=$record.HostConfig.Memory;nanoCpus=$record.HostConfig.NanoCpus}
  [ordered]@{runId=$RunId;network=$network;networkId=$networkId;internal=$true;resources=$resources;credentials='synthetic-only; see this script';destructionScope='only recorded IDs with matching kbqa.s0.run label; no volumes'}|ConvertTo-Json -Depth 10|Set-Content -Encoding utf8 (Join-Path $Output 'resources.json')
}
$resources|ForEach-Object{[pscustomobject]@{component=$_.component;id=$_.id;ports=$_.ports}}|ConvertTo-Json -Depth 6
