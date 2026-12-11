#!/usr/bin/env bash
# One command: bash scripts/run-api-tests.sh

set -euo pipefail

usage() {
    echo "Usage: bash scripts/run-api-tests.sh [--skip-build] [--repeats 1|2|3]"
}

skip_build=false
repeats=1
while (($#)); do
    case "$1" in
        --skip-build) skip_build=true ;;
        --repeats)
            if (($# < 2)) || [[ ! $2 =~ ^[1-3]$ ]]; then
                echo '--repeats must be 1, 2 or 3' >&2
                exit 2
            fi
            repeats=$2
            shift
            ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
project=smp-practice5
compose=(docker compose --project-name "$project" --env-file "$root/.env.example"
    -f "$root/docker-compose.yaml" -f "$root/infra/compose.api-tests.yaml")
stack=(postgres rabbitmq gateway card-management switch authorization
    bin-lookup notification-service terminal-simulator merchant-acquirer transaction-logger)
urls=(-Dapi.gateway.url=http://localhost:18080 -Dapi.cards.url=http://localhost:18081
    -Dapi.switch.url=http://localhost:18082 -Dapi.auth.url=http://localhost:18083
    -Dapi.merchant.url=http://localhost:18084 -Dapi.logger.url=http://localhost:18088
    -Dapi.bin.url=http://localhost:18096)
output="$root/services/api-tests/target/run-artifacts"
owns_stack=false
failed=0

cleanup() {
    local status=$?
    trap - EXIT
    if "$owns_stack"; then
        echo '[api-tests] Removing dedicated test stack...'
        # Only remove volumes of the project created by THIS invocation.
        "${compose[@]}" down --volumes --remove-orphans || status=1
    fi
    if ((failed)); then status=1; fi
    echo "[api-tests] Finished with exit code $status. Reports: $output"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Never attach to or remove a previously existing project, even with the same name.
existing=$("${compose[@]}" ps --all --quiet)
if [[ -n $existing ]]; then
    echo "Compose project $project already exists; inspect it manually before running." >&2
    exit 1
fi
# Preserve previous reports instead of mixing runs. Docker logs are not collected.
if [[ -e $output ]]; then
    mv -- "$output" "$output-$(date +%Y%m%d-%H%M%S)-$$"
fi
mkdir -p -- "$output"
export API_RATE_CAPACITY=1000 API_RATE_REFILL=1000
up=(up --detach --wait --wait-timeout 240)
if ! "$skip_build"; then up+=(--build); fi
owns_stack=true
echo '[api-tests] Starting dedicated stack and waiting for healthchecks (timeout: 240s)...'
"${compose[@]}" "${up[@]}" "${stack[@]}"

for ((run = 1; run <= repeats; run++)); do
    echo "[api-tests] Baseline $run/$repeats"
    if ! mvn -B -f "$root/services/pom.xml" -Papi-tests verify "${urls[@]}" \
        "-Dapi.reportDirectory=$output/baseline-$run"; then
        failed=1
    fi
    echo "[api-tests] Baseline $run/$repeats complete"
done
