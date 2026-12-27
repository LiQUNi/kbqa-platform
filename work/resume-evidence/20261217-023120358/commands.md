# 本轮命令和复跑

PowerShell 工作目录为 `D:\project\ai-agent`。源码工程为 `ai-agent`，隔离副本为本目录的 `sandbox`，证据和探针根目录为本目录。Maven 参数 `-o` 使用本地依赖。以下 `$out` 指向本目录，`$agent` 为本机 Maven 本地仓库的 `net/bytebuddy/byte-buddy-agent/1.15.11/byte-buddy-agent-1.15.11.jar`。

```powershell
git -C ai-agent rev-parse HEAD
git -C ai-agent status --short --untracked-files=normal
mvn -version
Robocopy ai-agent/src "$out/sandbox/src" /E /XF README* /NJH /NJS /NFL /NDL /NP
mvn -o -f "$out/sandbox/pom.xml" '-Dtest=ModelGatewayImplResilienceTest' test
mvn -o -f "$out/sandbox/pom.xml" "-Dprobe.root=$out" '-Dtest=VersionExperimentTest' test
mvn -o -f "$out/sandbox/pom.xml" "-Dprobe.root=$out" "-DargLine=-javaagent:$agent" '-Dtest=VersionExperimentTest,ModelGatewayImplResilienceTest,GatewayExperimentTest' test
mvn -o -f "$out/sandbox/pom.xml" "-Dprobe.root=$out" "-DargLine=-javaagent:$agent" '-Dtest=VersionExperimentTest,GatewayExperimentTest' test
mvn -o -f "$out/sandbox/pom.xml" "-Dprobe.root=$out" "-DargLine=-javaagent:$agent" '-Dtest=PermissionExperimentTest,PermissionServiceTest,KbQaServiceTest,PricingCalculatorTest,UsageRecorderTest,VectorStoreConfigSemanticCacheTest' test
mvn -o -f "$out/sandbox/pom.xml" "-Dprobe.root=$out/focused" "-DargLine=-javaagent:$agent" '-Dprobe.stream.stack=true' '-Dtest=GatewayExperimentTest#diagnoseStream' test
docker info --format '{{.ServerVersion}}'
docker --context default info --format '{{.ServerVersion}}'
docker compose version
$env:VECTOR_STORE_TYPE = 'memory'
$env:COMPOSE_DISABLE_ENV_FILE = '1'
docker compose --project-directory "$out/sandbox" -f ai-agent/docker-compose.yml -p kbqaresume023120358 config --services
node "$out/calculate.mjs"
```

从同一提交复跑用 `pwsh -File ./rerun.ps1`。脚本在新的 `replay-*` 目录中写结果，Compose 部分只检查引擎和解析服务名。仅重算现有证据用 `node ./calculate.mjs`。运行完整流式诊断时使用独立的 `focused` 根目录，其数据不加入主样本。

