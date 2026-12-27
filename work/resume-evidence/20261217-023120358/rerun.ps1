param(
    [string]$Repository = (Join-Path $PSScriptRoot '../../../ai-agent'),
    [string]$ByteBuddyAgent,
    [switch]$ExistingRunOnly
)
$ErrorActionPreference = 'Stop'
if ($ExistingRunOnly) {
    node (Join-Path $PSScriptRoot 'calculate.mjs')
    exit $LASTEXITCODE
}

$Repository = (Resolve-Path $Repository).Path
$commit = git -C $Repository rev-parse HEAD
$trackedChanges = git -C $Repository status --porcelain --untracked-files=no
if ($commit -ne '334a1b6ef099c4722961ef287bc28df4fb99905b' -or $trackedChanges) {
    throw 'Replay requires an unmodified tracked checkout at the baseline commit.'
}
if (-not $ByteBuddyAgent) {
    $mavenHome = Split-Path -Parent (Split-Path -Parent (Get-Command mvn.cmd).Source)
    $relative = 'net/bytebuddy/byte-buddy-agent/1.15.11/byte-buddy-agent-1.15.11.jar'
    $ByteBuddyAgent = @((Join-Path $mavenHome "mvn_repo/$relative"),
        (Join-Path $env:USERPROFILE ".m2/repository/$relative")) |
        Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
}
if (-not $ByteBuddyAgent -or -not (Test-Path -LiteralPath $ByteBuddyAgent)) {
    throw 'Pass -ByteBuddyAgent with the path to the locally cached 1.15.11 agent jar.'
}
$run = Join-Path $PSScriptRoot ('replay-' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmssfff'))
New-Item -ItemType Directory -Path "$run/raw","$run/sandbox","$run/focused/raw" -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'input') -Destination $run -Recurse
Copy-Item -LiteralPath (Join-Path $Repository 'pom.xml') -Destination "$run/sandbox/pom.xml"
robocopy (Join-Path $Repository 'src') "$run/sandbox/src" /E /XF README* /XD README* /NJH /NJS /NFL /NDL /NP
if ($LASTEXITCODE -ge 8) { throw "Source copy failed ($LASTEXITCODE)." }
$package = New-Item -ItemType Directory "$run/sandbox/src/test/java/com/kbqa/experiment"
Copy-Item -Path "$PSScriptRoot/probes/*.java" -Destination $package
$common = @('-o', '-f', "$run/sandbox/pom.xml", "-DargLine=-javaagent:$ByteBuddyAgent")
function Invoke-Probe($Tests, $Root, $Log, [switch]$StreamStack) {
    $extra = @()
    if ($StreamStack) { $extra += '-Dprobe.stream.stack=true' }
    mvn @common "-Dprobe.root=$Root" "-Dtest=$Tests" @extra test *> $Log
    if ($LASTEXITCODE -ne 0) { throw "Maven returned $LASTEXITCODE. See $Log" }
}
Invoke-Probe 'ModelGatewayImplResilienceTest' $run "$run/raw/existing-gateway.log"
Invoke-Probe 'VersionExperimentTest,GatewayExperimentTest#runMatrixAndTrace' $run "$run/raw/priority.log"
Invoke-Probe 'PermissionExperimentTest,PermissionServiceTest,KbQaServiceTest,PricingCalculatorTest,UsageRecorderTest,VectorStoreConfigSemanticCacheTest' $run "$run/raw/permission.log"
Copy-Item "$run/sandbox/target/surefire-reports/*.txt" "$run/raw"
Invoke-Probe 'GatewayExperimentTest#diagnoseStream' "$run/focused" "$run/focused/raw/maven.log" -StreamStack
if (Get-Command docker -ErrorAction SilentlyContinue) {
    docker --context desktop-linux info --format '{{.ServerVersion}}' *> "$run/raw/docker-engine.txt"
    $env:VECTOR_STORE_TYPE = 'memory'
    $env:COMPOSE_DISABLE_ENV_FILE = '1'
    docker compose --project-directory "$run/sandbox" -f (Join-Path $Repository 'docker-compose.yml') -p kbqaresume-replay config --services *> "$run/raw/compose-services.txt"
}
node (Join-Path $PSScriptRoot 'calculate.mjs') $run
if ($LASTEXITCODE -ne 0) { throw 'Metric calculation failed.' }
Write-Output $run

