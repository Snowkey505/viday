#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mode="${1:?mock or real}"
if [[ "$mode" == real ]]; then
  : "${VIDAY_VK_ACCESS_TOKEN:?Set community token}" "${VK_E2E_USER_ID:?Set consented test recipient ID}"
fi
# Unique DB per run, never reuse a real or mock demonstration database.
export LR8_PROJECT="${LR8_PROJECT:-viday-lr8-e2e-${mode}-$(date +%s)}"
mkdir -p lr8-results
cleanup() { scripts/lr8-env.sh "$mode" down -v --remove-orphans; }
trap cleanup EXIT
scripts/lr8-env.sh "$mode" up -d --build --wait --wait-timeout 360
python3 scripts/lr8-e2e.py "$mode" --output "lr8-results/e2e-$mode.json"
