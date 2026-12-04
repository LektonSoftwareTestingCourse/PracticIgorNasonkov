#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# No down, volume removal or mutation of an existing stack. API tests use only HTTP.
if [[ ! -f .env ]]; then cp .env.example .env; fi
compose=(docker compose -f docker-compose.yaml -f docker-compose.api-tests.yaml --profile api-tests)
mkdir -p services/api-tests/target/runs
if [[ "${API_USE_RUNNING_STACK:-0}" != 1 ]]; then
  "${compose[@]}" up -d --build --wait --wait-timeout 240 postgres rabbitmq card-management bin-lookup authorization transaction-logger switch gateway merchant-acquirer terminal-simulator
fi
"${compose[@]}" up -d --no-deps --wait --wait-timeout 180 api-http-faults api-fault-auth api-fault-gateway api-fault-merchant
result=0
for run in 1 2 3; do
  # Only generated reports for this run; never reuse stale XML as evidence.
  if [[ -d "services/api-tests/target/runs/run-$run" ]]; then
    find "services/api-tests/target/runs/run-$run" -maxdepth 1 -type f -name 'TEST-*.xml' -delete
  fi
  mvn -B -f services/pom.xml -Papi-tests "-Dapi.reportsDirectory=target/runs/run-$run" test > "services/api-tests/target/runs/run-$run.log" 2>&1 || result=1
  tail -n 25 "services/api-tests/target/runs/run-$run.log"
done
"${compose[@]}" logs --no-color > services/api-tests/target/compose.log
exit "$result"
