#!/usr/bin/env bash
# Usage: scripts/lr8-env.sh mock|real up|down|logs|ps|exec ...
set -euo pipefail
cd "$(dirname "$0")/.."
mode="${1:?mock or real}"; shift
[[ "$mode" == mock || "$mode" == real ]] || { echo 'Expected mock or real' >&2; exit 2; }
export VIDAY_VK_MODE="$mode"
files=(-f docker/docker-compose.test.yml -f docker/docker-compose.lr8.yml)
if [[ "$mode" == mock ]]; then
  export VIDAY_VK_BASE_URL=http://vk-mock:8081/method VIDAY_VK_ACCESS_TOKEN=lr8-mock-token
  files+=(-f docker/docker-compose.lr8-mock.yml)
else
  export VIDAY_VK_BASE_URL=https://api.vk.com/method
  if [[ "${1:-}" == up ]]; then : "${VIDAY_VK_ACCESS_TOKEN:?Set the community access token}"; fi
fi
command -v docker >/dev/null && docker compose version >/dev/null 2>&1 || { echo "Docker Engine / Compose v2 required" >&2; exit 1; }
exec docker compose -p "${LR8_PROJECT:-viday-lr8-$mode}" "${files[@]}" "$@"
