#!/usr/bin/env bash
# =============================================================================
# ЛР6 — полная матрица: сценарии ЛР4 × 4 конфигурации трассировки/логирования.
#
#   a. трассировка ВКЛ, логирование по умолчанию  -> on-default
#   b. трассировка ВЫКЛ, логирование по умолчанию -> off-default
#   c. трассировка ВЫКЛ, расширенное логирование  -> off-extended
#   d. трассировка ВКЛ, расширенное логирование   -> on-extended
#
# Все прогоны используют ОДНИ И ТЕ ЖЕ образы, сид, warmup и генератор: различаются
# только VIDAY_TRACING_ENABLED и профиль логирования. Образы собираются один раз
# (первым прогоном), дальше SKIP_*_BUILD=1.
#
# По умолчанию длительности сокращены, чтобы матрица укладывалась в CI/сессию:
# smoke 15 c, ramp 6 c/ступень + 10 c plateau, stress 10+15+10 c, soak 35 c.
# Полные длительности ЛР4 задаются теми же переменными (например SOAK_DURATION=20m).
#
#   ./scripts/run-lr6-matrix.sh
#   SCENARIOS="smoke soak" ./scripts/run-lr6-matrix.sh
#   LR6_BUDGET_SECONDS=0 SOAK_DURATION=20m RAMP_STEP_DURATION=1m ./scripts/run-lr6-matrix.sh
# =============================================================================
set -uo pipefail
# 39m30s на работу + 30s на завершение процессов. Не обещает завершение
# всех 24 запусков на медленной машине: незавершённая матрица — ошибка.
if [ "${LR6_DEADLINE_ACTIVE:-0}" = 0 ] && [ "${LR6_BUDGET_SECONDS:-2370}" != 0 ]; then
  exec timeout --signal=TERM --kill-after=30s "${LR6_BUDGET_SECONDS:-2370}s" \
    env LR6_DEADLINE_ACTIVE=1 bash "$0" "$@"
fi
cd "$(dirname "$0")/.."

RUN_PREFIX="${RUN_PREFIX:-lr6-v2-$(date -u +%Y%m%d-%H%M%S)}"
SCENARIOS="${SCENARIOS:-smoke,ramp,stress,soak,soak-10pct,soak-20pct}"
VARIANTS="${VARIANTS:-off-default,on-default,off-extended,on-extended}"
REPORT_DIR="${REPORT_DIR:-docs/lr6-results/$RUN_PREFIX}"
IMAGES_READY="${IMAGES_READY:-0}"

log() { printf '\n############ [LR6 MATRIX] %s ############\n' "$*"; }

if [ -e "$REPORT_DIR" ]; then echo "Выберите новый REPORT_DIR: $REPORT_DIR существует" >&2; exit 2; fi
mkdir -p "$REPORT_DIR" || exit 1
# 24 запуска: 4 × (15 + 40 + 35 + 3×35) = 780 c чистой нагрузки.
export SMOKE_DURATION="${SMOKE_DURATION:-15s}" RAMP_STEP_DURATION="${RAMP_STEP_DURATION:-6s}"
export RAMP_PLATEAU_DURATION="${RAMP_PLATEAU_DURATION:-10s}" SOAK_DURATION="${SOAK_DURATION:-35s}"
export STRESS_BASELINE_DURATION="${STRESS_BASELINE_DURATION:-10s}" STRESS_OVERLOAD_DURATION="${STRESS_OVERLOAD_DURATION:-15s}"
export STRESS_RECOVERY_DURATION="${STRESS_RECOVERY_DURATION:-10s}" MONITOR_INTERVAL="${MONITOR_INTERVAL:-2}"
export LR6_SERIES="$RUN_PREFIX"
export LR6_EXPORTER_INTERVAL="${LR6_EXPORTER_INTERVAL:-2}"
export LT_POSTGRES_IMAGE="${LT_POSTGRES_IMAGE:-viday-lr6-postgres:$RUN_PREFIX}"
export LT_APP_IMAGE="${LT_APP_IMAGE:-viday-lr6-app:$RUN_PREFIX}"
export LT_GENERATOR_IMAGE="${LT_GENERATOR_IMAGE:-viday-lr6-generator:$RUN_PREFIX}"
docker build -t "$LT_POSTGRES_IMAGE" docker/postgres || exit 1
docker compose -f docker/docker-compose.grafana.yml build loadtest-exporter || exit 1
FAILED=0
trap 'exit 130' INT
trap 'exit 143' TERM

variant_config() {
  case "$1" in
    on-default)   TRACING=1 LOG_MODE=default ;;
    off-default)  TRACING=0 LOG_MODE=default ;;
    off-extended) TRACING=0 LOG_MODE=extended ;;
    on-extended)  TRACING=1 LOG_MODE=extended ;;
    *) echo "неизвестный вариант: $1" >&2; return 2 ;;
  esac
}

scenario_config() {
  case "$1" in
    smoke)      PROFILE=smoke ERROR_RATE=0 ;;
    ramp)       PROFILE=ramp ERROR_RATE=0 ;;
    stress)     PROFILE=stress ERROR_RATE=0 ;;
    soak)       PROFILE=soak ERROR_RATE=0 ;;
    soak-10pct) PROFILE=soak-10pct SCENARIO_ARG=soak-errors ERROR_RATE=0.1 ;;
    soak-20pct) PROFILE=soak-20pct SCENARIO_ARG=soak-errors ERROR_RATE=0.2 ;;
    *) echo "неизвестный сценарий: $1" >&2; return 2 ;;
  esac
}

SCENARIO_TOTAL=$(awk -F, '{print NF}' <<< "$SCENARIOS")
VARIANT_TOTAL=$(awk -F, '{print NF}' <<< "$VARIANTS")
INDEX=0
TOTAL=$((SCENARIO_TOTAL * VARIANT_TOTAL))

SCENARIO_INDEX=0
for scenario in ${SCENARIOS//,/ }; do
  SCENARIO_ARG="$scenario"
  scenario_config "$scenario" || exit 2
  # Rotate order across scenarios to reduce systematic order bias.
  read -ra ordered <<< "${VARIANTS//,/ }"
  for ((v=0; v<${#ordered[@]}; v++)); do
    variant="${ordered[$(((v + SCENARIO_INDEX) % ${#ordered[@]}))]}"
    variant_config "$variant" || exit 2
    INDEX=$((INDEX + 1))
    run_id="${RUN_PREFIX}-${scenario}-${variant}"
    log "[$INDEX/$TOTAL] $run_id (tracing=$TRACING, logging=$LOG_MODE)"

    env \
      SCENARIO="$SCENARIO_ARG" PROFILE="$PROFILE" VARIANT="$variant" \
      ERROR_RATE="$ERROR_RATE" RUN_ID="$run_id" \
      DEST="$REPORT_DIR/$run_id" OUT_DIR="loadtest/results/$run_id" \
      TRACING="$TRACING" LOG_MODE="$LOG_MODE" \
      SKIP_APP_BUILD="$IMAGES_READY" SKIP_GENERATOR_BUILD="$IMAGES_READY" \
      ./scripts/run-lr6-scenario.sh
    rc=$?
    if [ "$rc" -ne 0 ]; then
      FAILED=1
      printf '[LR6 MATRIX] прогон %s завершился с кодом %s; продолжаем матрицу\n' "$run_id" "$rc" >&2
    fi
    # Первый успешный прогон собрал оба образа — дальше переиспользуем их.
    if [ "$IMAGES_READY" = 0 ] && docker image inspect "$LT_APP_IMAGE" "$LT_GENERATOR_IMAGE" >/dev/null 2>&1; then
      IMAGES_READY=1
      log "образы собраны, последующие прогоны переиспользуют их"
    fi
  done
  SCENARIO_INDEX=$((SCENARIO_INDEX + 1))
done

log "сводный отчёт"
# Не импортируем старый микро-замер автоматически. CI отчёт хранится отдельно.
python3 scripts/lr6-report.py --results-dir "$REPORT_DIR" \
  --out "$REPORT_DIR/report.json" --markdown "$REPORT_DIR/report.md" || exit 1
log "отчёт: $REPORT_DIR/report.md"
[ "$FAILED" = 0 ] || exit 1
python3 - "$REPORT_DIR/report.json" "$TOTAL" <<'PYCODE'
import json,sys
r=json.load(open(sys.argv[1]))
if len(r['runs']) != int(sys.argv[2]) or not all(x['validated'] for x in r['runs']): raise SystemExit('Incomplete matrix')
PYCODE
