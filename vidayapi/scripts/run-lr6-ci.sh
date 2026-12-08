#!/usr/bin/env bash
# GitHub Actions: start isolated dependencies before running the real HTTP tests.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
: "${TEST_RUNNER_IMAGE:?TEST_RUNNER_IMAGE must be set to the CI image}"
export IMAGE_NAME="$TEST_RUNNER_IMAGE"
: "${POSTGRES_TEST_IMAGE:?POSTGRES_TEST_IMAGE must be set to the CI PostgreSQL image}"
export POSTGRES_TEST_IMAGE
project="${COMPOSE_PROJECT_NAME:-viday-ci}-lr6-${GITHUB_RUN_ATTEMPT:-1}"
out="$PWD/presentation/build/lr6"
# Clear only this CI job’s output (matrix uses docs/lr6-results, not this directory).
rm -rf "$out"
mkdir -p "$out"
compose=(docker compose -p "$project" -f docker/docker-compose.ci.yml)
cache="${GRADLE_CACHE:-.gradle-ci}"
[[ "$cache" = /* ]] || cache="$PWD/$cache"
mkdir -p "$cache"
cleanup() {
  local rc=$?
  trap - EXIT
  if (( rc != 0 )); then
    mkdir -p "$out"
    { "${compose[@]}" ps -a || true;
      "${compose[@]}" logs --no-color --tail=80 postgres-test redis-test minio-test || true;
    } 2>&1 | tee "$out/compose-diagnostics.log" || true
  fi
  # Container runs as root; make diagnostics and test reports readable to the runner.
  if [[ -n "${GITHUB_ACTIONS:-}" ]]; then
    sudo chown -R "$(id -u):$(id -g)" "$out" "$PWD/presentation/build/test-results/testLr6Overhead" 2>/dev/null || true
  fi
  # Only remove the dedicated LR6 project's containers and volumes, never the main stand.
  "${compose[@]}" down -v || { if (( rc == 0 )); then rc=1; fi; }
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
# Both images were built and pushed by build-vidayapi for this exact commit.
docker pull "$TEST_RUNNER_IMAGE"
docker pull "$POSTGRES_TEST_IMAGE"
"${compose[@]}" up -d --no-build --wait --wait-timeout 180 postgres-test redis-test minio-test
# Compose supplies VIDAY_TEST_* addresses and joins the same network.
"${compose[@]}" run --rm --no-deps --pull never -T -u root \
  -e GRADLE_USER_HOME=/cache/.gradle \
  -v "$PWD:/workspace" \
  -v "$cache:/cache/.gradle" test-runner lr6
