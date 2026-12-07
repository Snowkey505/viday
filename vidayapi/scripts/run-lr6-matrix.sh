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
# smoke 30 c, ramp 20 c/ступень, stress 20+30+20 c, soak 90 c, error-soak 60 c.
# Полные длительности ЛР4 задаются теми же переменными (например SOAK_DURATION=20m).
#
#   ./scripts/run-lr6-matrix.sh
#   SCENARIOS="smoke soak" ./scripts/run-lr6-matrix.sh
#   SOAK_DURATION=20m RAMP_STEP_DURATION=1m ./scripts/run-lr6-matrix.sh
# =============================================================================
set -uo pipefail
cd "$(dirname "$0")/.."

RUN_PREFIX="${RUN_PREFIX:-lr6-final}"
SCENARIOS="${SCENARIOS:-smoke,ramp,stress,soak,soak-10pct,soak-20pct}"
VARIANTS="${VARIANTS:-on-default,off-default,off-extended,on-extended}"
REPORT_DIR="${REPORT_DIR:-docs/lr6-results}"
IMAGES_READY="${IMAGES_READY:-0}"

log() { printf '\n############ [LR6 MATRIX] %s ############\n' "$*"; }

mkdir -p "$REPORT_DIR"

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

for scenario in ${SCENARIOS//,/ }; do
  SCENARIO_ARG="$scenario"
  scenario_config "$scenario" || exit 2
  for variant in ${VARIANTS//,/ }; do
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
      printf '[LR6 MATRIX] прогон %s завершился с кодом %s; продолжаем матрицу\n' "$run_id" "$rc" >&2
    fi
    # Первый успешный прогон собрал оба образа — дальше переиспользуем их.
    if [ "$IMAGES_READY" = 0 ] && docker image inspect viday-lr6-app:local >/dev/null 2>&1; then
      IMAGES_READY=1
      log "образы собраны, последующие прогоны переиспользуют их"
    fi
  done
done

log "сводный отчёт"
if [ -f presentation/build/lr6/tracing-overhead.json ]; then
  cp presentation/build/lr6/tracing-overhead.json "$REPORT_DIR/tracing-overhead.json"
fi
python3 scripts/lr6-report.py --results-dir "$REPORT_DIR" \
  --out "$REPORT_DIR/report.json" --markdown "$REPORT_DIR/report.md"
log "готово: $REPORT_DIR/report.md"
