#!/usr/bin/env bash
# Original LR4 soak, unchanged generator, plus a controlled VK publishing side workload.
set -euo pipefail
cd "$(dirname "$0")/.."
export LR8_VK_MOCK=1 SCENARIO=soak PROFILE=lr8-soak WORKLOAD=auth ERROR_RATE=0 EARLY_STOP=0
export SOAK_VUS="${SOAK_VUS:-60}" SOAK_DURATION="${SOAK_DURATION:-20m}"
export RUN_ID="${RUN_ID:-lr8-soak-$(date +%Y%m%d-%H%M%S)}"
export LT_COPY_TO_LR4_RESULTS=0
# Explicitly prevent inheriting real credentials into this run.
unset VIDAY_VK_ACCESS_TOKEN VIDAY_VK_BASE_URL VIDAY_VK_MODE
exec ./scripts/run-loadtest.sh
