#!/usr/bin/env bash
# =============================================================================
# ЛР6 — ОДИН прогон сценария ЛР4 в одной из четырёх конфигураций:
#   TRACING=0/1  ×  LOG_MODE=default|extended
#
# Использует ровно тот же стенд, сценарий, сид и анализатор, что и ЛР4
# (scripts/run-loadtest.sh). Единственное отличие — переменные трассировки и
# профиль логирования. Дополнительно пишутся:
#   docs/lr6-results/<run-id>/traces.ndjson        — спаны OpenTelemetry;
#   .../trace-summary.json                         — сводка по спанам;
#   .../monitoring-samples.jsonl + -summary.json   — ресурсы Prometheus/Grafana.
#
# Пример:
#   SCENARIO=soak TRACING=1 LOG_MODE=extended \
#     SKIP_APP_BUILD=1 SKIP_GENERATOR_BUILD=1 ./scripts/run-lr6-scenario.sh
# =============================================================================
set -uo pipefail
cd "$(dirname "$0")/.."

SCENARIO="${SCENARIO:-smoke}"
PROFILE="${PROFILE:-$SCENARIO}"
VARIANT="${VARIANT:-${TRACING:-0}-${LOG_MODE:-default}}"
RUN_ID="${RUN_ID:-lr6-${SCENARIO}-${VARIANT}}"
OUT_DIR="${OUT_DIR:-loadtest/results/$RUN_ID}"
DEST="${DEST:-docs/lr6-results/$RUN_ID}"
TRACING="${TRACING:-0}"
LOG_MODE="${LOG_MODE:-default}"
ERROR_RATE="${ERROR_RATE:-0}"

[[ "$TRACING" == 0 || "$TRACING" == 1 ]] || { echo "TRACING должен быть 0 или 1" >&2; exit 2; }
[[ "$LOG_MODE" == default || "$LOG_MODE" == extended ]] || { echo "LOG_MODE: default|extended" >&2; exit 2; }
# @ConditionalOnProperty(havingValue="true") сравнивает строку буквально: "1" не подходит.
if [ "$TRACING" = 1 ]; then TRACING_BOOL=true; else TRACING_BOOL=false; fi

log() { printf '\n========== [LR6] %s ==========\n' "$*"; }

mkdir -p "$DEST" "$OUT_DIR" loadtest/runtime
chmod 0777 loadtest/runtime "$OUT_DIR"

if [ "$LOG_MODE" = extended ]; then
  LT_LOG_FILE="/traces/${RUN_ID}.log"
else
  LT_LOG_FILE="${LT_LOG_FILE:-/dev/null}"
fi

log "run=$RUN_ID scenario=$SCENARIO/$PROFILE tracing=$TRACING logging=$LOG_MODE"
log "результаты: $OUT_DIR ; сводка: $DEST ; лог: $LT_LOG_FILE"

# Ресурсы средств мониторинга ЛР4 собираются в фоне на всё время прогона.
python3 scripts/lr6-monitoring-sampler.py \
  --out "$DEST/monitoring-samples.jsonl" \
  --summary "$DEST/monitoring-summary.json" \
  --run-id "$RUN_ID" \
  --interval "${MONITOR_INTERVAL:-5}" \
  --containers "${MONITOR_CONTAINERS:-viday_prometheus,viday_grafana,viday_loadtest_exporter,viday_bench_postgres}" \
  > "$DEST/monitoring.log" 2>&1 &
MON_PID=$!

cleanup() {
  if kill -0 "$MON_PID" 2>/dev/null; then
    kill -TERM "$MON_PID" 2>/dev/null || true
    wait "$MON_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT

# ЛР6 сам кладёт компактные отчёты в docs/lr6-results, поэтому дублирование
# в docs/lr4-results отключено (иначе на каждый прогон второй полный набор).
env \
  SCENARIO="$SCENARIO" PROFILE="$PROFILE" RUN_ID="$RUN_ID" OUT_DIR="$OUT_DIR" \
  ERROR_RATE="$ERROR_RATE" \
  LT_COPY_TO_LR4_RESULTS=0 \
  VIDAY_LOG_MODE="lr6-$LOG_MODE" SPRING_PROFILES_ACTIVE="lr6-$LOG_MODE" \
  VIDAY_TRACING_ENABLED="$TRACING_BOOL" \
  VIDAY_TRACING_SAMPLING="${VIDAY_TRACING_SAMPLING:-1.0}" \
  LT_LOG_FILE="$LT_LOG_FILE" \
  LT_APP_IMAGE="${LT_APP_IMAGE:-viday-lr6-app:local}" \
  LT_GENERATOR_IMAGE="${LT_GENERATOR_IMAGE:-viday-lr6-generator:local}" \
  SKIP_APP_BUILD="${SKIP_APP_BUILD:-0}" \
  SKIP_GENERATOR_BUILD="${SKIP_GENERATOR_BUILD:-0}" \
  CPU="${CPU:-2}" RAM="${RAM:-1024}" APP_HEAP_MB="${APP_HEAP_MB:-512}" \
  COROUTINES="${COROUTINES:-100}" DISPATCHER_THREADS="${DISPATCHER_THREADS:-2}" \
  WARMUP="${WARMUP:-5s}" THINK_MIN_MS="${THINK_MIN_MS:-100}" THINK_MAX_MS="${THINK_MAX_MS:-200}" \
  REQUEST_TIMEOUT="${REQUEST_TIMEOUT:-5s}" \
  SMOKE_VUS="${SMOKE_VUS:-20}" SMOKE_DURATION="${SMOKE_DURATION:-30s}" \
  SOAK_VUS="${SOAK_VUS:-30}" SOAK_DURATION="${SOAK_DURATION:-90s}" \
  RAMP_MAX_VUS="${RAMP_MAX_VUS:-100}" RAMP_STEP_DURATION="${RAMP_STEP_DURATION:-20s}" \
  RAMP_PLATEAU_DURATION="${RAMP_PLATEAU_DURATION:-20s}" \
  STRESS_BASELINE_VUS="${STRESS_BASELINE_VUS:-30}" STRESS_OVERLOAD_VUS="${STRESS_OVERLOAD_VUS:-80}" \
  STRESS_BASELINE_DURATION="${STRESS_BASELINE_DURATION:-20s}" \
  STRESS_OVERLOAD_DURATION="${STRESS_OVERLOAD_DURATION:-30s}" \
  STRESS_RECOVERY_DURATION="${STRESS_RECOVERY_DURATION:-20s}" \
  LT_MONITORING="${LT_MONITORING:-1}" \
  ./scripts/run-loadtest.sh
RC=$?

cleanup
trap - EXIT

# Копируем компактные отчёты и данные трассировки в каталог ЛР6.
for file in report.json report.md resource-summary.json metadata.json summary.json \
            traces.ndjson extended.log run-state.json; do
  [ -f "$OUT_DIR/$file" ] && cp "$OUT_DIR/$file" "$DEST/" || true
done

if [ -f "$DEST/traces.ndjson" ]; then
  python3 scripts/lr6-analyze-traces.py --input "$DEST/traces.ndjson" \
    --out "$DEST/trace-summary.json"
  # Полный NDJSON остаётся в loadtest/results/<run-id>/ (не в git).
  # В компактный отчёт кладём только пример строк для проверки формата.
  head -n 20 "$DEST/traces.ndjson" > "$DEST/traces-sample.ndjson"
  rm -f "$DEST/traces.ndjson"
else
  python3 - "$DEST/trace-summary.json" <<'PY'
import json, sys
with open(sys.argv[1], "w", encoding="utf-8") as fh:
    json.dump({"spans_total": 0, "note": "трассировка выключена"}, fh, ensure_ascii=False, indent=2)
PY
fi

log "готово: $RUN_ID (rc=$RC); отчёт: $DEST/report.md"
exit "$RC"
