param(
  [Parameter(Mandatory=$true)][ValidateSet('Create','Remove')][string]$Action,
  [string]$RunRoot = 'D:/CodexData/kbqa-runs',
  [int]$BasePort = 52390
)
$ErrorActionPreference = 'Stop'

# S2 隔离组件（MySQL 8.4 / Qdrant / Redis）：
# - 只建本轮专属网络与容器，标签 kbqa.s2.run=<runId>，端口仅绑 127.0.0.1，存储用 tmpfs（不落卷）。
# - 不复用、不覆盖任何现有容器/卷；清理只删本文件记录的 ID 且标签/名称必须一致。
$stateFile = Join-Path $RunRoot 's2-components.json'

if ($Action -eq 'Create') {
  if (Test-Path -LiteralPath $stateFile) { throw "已存在本轮组件记录：$stateFile（先 Remove 或另选 RunRoot）" }
  New-Item -ItemType Directory -Force -Path $RunRoot | Out-Null
  $runId = 's2-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
  $network = "$runId-internal"
  if (@(docker network ls --filter "name=^${network}$" --format '{{.ID}}').Count) { throw '网络已存在，不复用' }
  $networkId = docker network create --label "kbqa.s2.run=$runId" $network
  if ($LASTEXITCODE -ne 0) { throw '创建网络失败' }

  # 端口只用 127.0.0.1 显式绑定；先确认本机端口空闲，避免撞上在用实例。
  $definitions = @(
    @{ name='mysql';  image='sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378'; memory='1g';   cpus='1';   ports=@(3306); hostPort=$BasePort;     tmp='/var/lib/mysql:rw,size=768m'; env=@('MYSQL_ROOT_PASSWORD=s2-synthetic-root','MYSQL_DATABASE=kbqa_s2','MYSQL_USER=s2user','MYSQL_PASSWORD=s2-synthetic-db'); args=@() },
    @{ name='qdrant'; image='sha256:688a2aad51c5d5321b475f797ba54d706c712988b80a20d4a56bc70b321f3649'; memory='512m'; cpus='1';   ports=@(6333,6334); hostPort=$BasePort + 1; tmp='/qdrant/storage:rw,size=256m'; env=@(); args=@() },
    @{ name='redis';  image='sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe'; memory='128m'; cpus='0.5'; ports=@(6379); hostPort=$BasePort + 3; tmp='/data:rw,size=32m'; env=@(); args=@('redis-server','--save','','--appendonly','no','--maxmemory','64mb') }
  )
  $resources = @()
  foreach ($definition in $definitions) {
    $name = "$runId-$($definition.name)"
    if (@(docker ps -a --filter "name=^${name}$" --format '{{.ID}}').Count) { throw "容器名已存在，不复用：$name" }
    $args = @('run','-d','--pull','never','--name',$name,'--label',"kbqa.s2.run=$runId",'--network',$network,'--memory',$definition.memory,'--memory-swap',$definition.memory,'--cpus',$definition.cpus,'--tmpfs',$definition.tmp)
    # 多个容器端口时按容器端口偏移分配宿主端口（qdrant: 6333->h, 6334->h+1）
    foreach ($port in $definition.ports) {
      $hostPort = $definition.hostPort + ($definition.ports.IndexOf($port))
      if (Test-NetConnection -ComputerName 127.0.0.1 -Port $hostPort -InformationLevel Quiet -WarningAction SilentlyContinue) { throw "宿主端口已被占用：$hostPort" }
      $args += @('-p', "127.0.0.1:${hostPort}:${port}")
    }
    foreach ($item in $definition.env) { $args += @('-e', $item) }
    $args += @($definition.image) + $definition.args
    $id = docker @args
    if ($LASTEXITCODE -ne 0) { throw "创建组件失败：$($definition.name)" }
    $record = docker inspect --format '{{json .}}' $id | ConvertFrom-Json
    if ($record.Config.Labels.'kbqa.s2.run' -ne $runId) { throw '标签归属不一致，停止' }
    if (@($record.Mounts | Where-Object { $_.Type -ne 'tmpfs' }).Count) { throw '出现持久挂载，停止' }
    $resources += [ordered]@{
      component = $definition.name; id = $id; name = $name; image = $record.Image; owner = $runId
      hostPorts = @($definition.ports | ForEach-Object { $definition.hostPort + $definition.ports.IndexOf($_) })
      ports = $record.NetworkSettings.Ports; mounts = $record.Mounts
      memoryBytes = $record.HostConfig.Memory; nanoCpus = $record.HostConfig.NanoCpus
    }
  }
  [ordered]@{
    runId = $runId; network = $network; networkId = $networkId; internal = $true; at = (Get-Date).ToUniversalTime().ToString('o')
    resources = $resources; credentials = '仅合成：s2user / s2-synthetic-db / kbqa_s2，见本脚本'
    destructionScope = '只删本文件记录且标签 kbqa.s2.run 一致的容器与网络；无卷'
  } | ConvertTo-Json -Depth 12 | Set-Content -Encoding utf8 $stateFile
  $resources | ForEach-Object { [pscustomobject]@{ component=$_.component; id=$_.id; ports=$_.ports } } | ConvertTo-Json -Depth 6
  Write-Output "RUNID=$runId"
} else {
  if (-not (Test-Path -LiteralPath $stateFile)) { throw "缺少组件记录：$stateFile" }
  $record = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
  $runId = $record.runId
  if ($runId -notmatch '^s2-[0-9]{8}-[0-9]{6}$') { throw '归属 ID 格式不符' }
  $events = @()
  foreach ($item in $record.resources) {
    $actual = docker inspect --format '{{json .}}' $item.id | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $actual.Id -ne $item.id -or $actual.Config.Labels.'kbqa.s2.run' -ne $runId -or $actual.Name -ne "/$($item.name)") { throw '拒绝删除未核验容器' }
    if (@($actual.Mounts | Where-Object { $_.Type -ne 'tmpfs' }).Count) { throw '拒绝删除含持久挂载的容器' }
    docker rm -f $item.id | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '容器清理失败' }
    $events += [ordered]@{ kind='container'; id=$item.id; name=$item.name; owner=$runId; action='removed' }
  }
  $net = docker network inspect $record.network | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0 -or $net[0].Labels.'kbqa.s2.run' -ne $runId -or $net[0].Containers.PSObject.Properties.Count) { throw '拒绝删除未核验/仍在用的网络' }
  docker network rm $record.network | Out-Null
  if ($LASTEXITCODE -ne 0) { throw '网络清理失败' }
  $events += [ordered]@{ kind='network'; id=$net[0].Id; name=$record.network; owner=$runId; action='removed' }
  [ordered]@{ at=(Get-Date).ToUniversalTime().ToString('o'); runId=$runId; events=$events; volumesRemoved=0; existingUserResourcesTouched=$false } | ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 (Join-Path $RunRoot 's2-cleanup.json')
  Remove-Item -LiteralPath $stateFile
  Write-Output '本轮组件已清理；证据保留。'
}
