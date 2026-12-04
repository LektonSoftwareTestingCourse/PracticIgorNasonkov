param([switch]$UseRunningStack, [int]$Runs = 3)
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
if (!(Test-Path '.env')) { Copy-Item '.env.example' '.env' }
$compose = @('compose', '-f', 'docker-compose.yaml', '-f', 'docker-compose.api-tests.yaml', '--profile', 'api-tests')
New-Item -ItemType Directory -Force 'services/api-tests/target/runs' | Out-Null
if (!$UseRunningStack) {
    & docker @compose up -d --build --wait --wait-timeout 240 postgres rabbitmq card-management bin-lookup authorization transaction-logger switch gateway merchant-acquirer terminal-simulator
    if ($LASTEXITCODE) { throw 'Stack startup failed' }
}
& docker @compose up -d --no-deps --wait --wait-timeout 180 api-http-faults api-fault-auth api-fault-gateway api-fault-merchant
if ($LASTEXITCODE) { throw 'HTTP fixture startup failed' }
$result = 0
for ($run = 1; $run -le $Runs; $run++) {
    $reportPath = "services/api-tests/target/runs/run-$run"
    if (Test-Path $reportPath) { Get-ChildItem "$reportPath/TEST-*.xml" | Remove-Item }
    & mvn -B -f services/pom.xml -Papi-tests "-Dapi.reportsDirectory=target/runs/run-$run" test *> "services/api-tests/target/runs/run-$run.log"
    if ($LASTEXITCODE) { $result = 1 }
    Get-Content "services/api-tests/target/runs/run-$run.log" -Tail 25
}
& docker @compose logs --no-color > 'services/api-tests/target/compose.log'
exit $result
