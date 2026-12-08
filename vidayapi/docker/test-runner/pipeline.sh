#!/usr/bin/env bash
# =============================================================================
# Пайплайн запуска тестов ЛР2 (точка входа контейнера docker/test-runner).
#
# Порядок этапов фиксирован (Требование 5): unit -> integration -> e2e.
# Если этап падает — последующие НЕ запускаются (Требование 8), но
# автоматический отчёт Allure генерируется в любом случае.
# После integration/e2e хранилище принудительно откатывается (Требование 10).
#
# Использование:
#   pipeline.sh full          # весь конвейер (по умолчанию; repeat только здесь)
#   pipeline.sh unit
#   pipeline.sh integration
#   pipeline.sh e2e
#   pipeline.sh bdd           # ЛР5: Cucumber E2E-сценарии аутентификации (@lr5)
#   pipeline.sh lr6           # ЛР6: трассировка/логирование + замер CPU/RAM
#   pipeline.sh report        # Allure из уже лежащих allure-results* (без тестов)
#   pipeline.sh assemble      # compile / bootJar без тестов
#   pipeline.sh sonar         # SonarQube анализ (нужны SONAR_TOKEN / SONAR_HOST_URL)
#   pipeline.sh sonar-tests   # весь конвейер тестов с JaCoCo (для стадии Sonar в CI)
#   pipeline.sh repeat        # только локально / make ci-runner
# =============================================================================
set -uo pipefail

ROOT="${VIDAYAPI_ROOT:-/workspace}"
if [ ! -x "$ROOT/gradlew" ]; then
  ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
fi
cd "$ROOT"
# Обёртка с повторами: устойчивость к транзиентным 429/сетевым сбоям Maven
# Central (резолвинг плагинов НЕ покрывается Gradle-свойствами max.tentatives).
GRADLE="bash $ROOT/scripts/gradle-retry.sh"
HISTORY_DIR="${ALLURE_HISTORY_DIR:-/workspace/allure-history}"

section_start() {
  local id="$1" title="$2"
  echo -e "\e[0Ksection_start:$(date +%s):${id}[collapsed=true]\r\e[0K${title}"
}
section_end() {
  local id="$1"
  echo -e "\e[0Ksection_end:$(date +%s):${id}\r\e[0K"
}

step_assemble() {
  section_start assemble "assemble (compile + bootJar, без тестов)"
  $GRADLE :presentation:bootJar assemble -x test || { section_end assemble; return 1; }
  section_end assemble
  echo "assemble: OK"
}

step_unit() {
  section_start unit "unit-тесты (ЛР1)"
  echo "### [unit] unit-тесты (ЛР1) ($(date +%T))"
  $GRADLE test || { section_end unit; return 1; }
  $GRADLE coverageSummary || true
  section_end unit
  echo "unit: OK"
}

step_integration() {
  section_start integration "integration (реальный PostgreSQL)"
  echo "### [integration] реальный PostgreSQL (стенд ЛР2) ($(date +%T))"
  $GRADLE :infrastructure:testIntegration || {
    ./scripts/reset-test-db.sh >/dev/null 2>&1 || true
    echo "integration: FAILED"
    section_end integration
    return 1
  }
  ./scripts/reset-test-db.sh || { echo "integration: FAILED (rollback)"; section_end integration; return 1; }
  section_end integration
  echo "integration: OK"
}

step_e2e() {
  section_start e2e "e2e HTTP (SpringBootTest + стенд)"
  echo "### [e2e] полный HTTP-сценарий поверх стенда ($(date +%T))"
  $GRADLE :presentation:testE2E || {
    ./scripts/reset-test-db.sh >/dev/null 2>&1 || true
    echo "e2e: FAILED"
    section_end e2e
    return 1
  }
  ./scripts/reset-test-db.sh || { echo "e2e: FAILED (rollback)"; section_end e2e; return 1; }
  section_end e2e
  echo "e2e: OK"
}

# ЛР5: BDD-сценарии (Cucumber) полной аутентификации, лимита попыток,
# восстановления после блокировки и плановой смены пароля. Технический
# пользователь создаётся/удаляется хуками, пароль приходит из секрета
# (VIDAY_LR5_TECH_PASSWORD) либо генерируется эфемерно.
step_bdd() {
  section_start bdd "bdd auth (Cucumber + стенд)"
  echo "### [bdd] Cucumber E2E-сценарии аутентификации ЛР5 ($(date +%T))"
  # Проверяем схему до запуска Gradle: старый образ/том PostgreSQL не должен
  # превращаться в десятки HTTP 500. Запросы только читают структуру таблиц
  # и выполняются под той же ограниченной ролью, что и auth-эндпоинты.
  local jdbc_url="${VIDAY_TEST_JDBC_URL:-jdbc:postgresql://localhost:55432/viday}"
  if ! PGUSER="${VIDAY_TEST_DB_USER:-viday_admin_user}" \
       PGPASSWORD="${VIDAY_TEST_DB_PASSWORD:-admin_password_change_me}" \
       PGCONNECT_TIMEOUT=5 \
       psql -X -w -v ON_ERROR_STOP=1 -q -o /dev/null --dbname="${jdbc_url#jdbc:}" <<'SQL'
SET ROLE viday_auth;
SELECT session_hash, user_id, status, soft_lock_until, created_at, expires_at, consumed_at
FROM viday.auth_preauth_session LIMIT 0;
SELECT fingerprint, user_id, challenge_id, purpose, status, used_at, used_challenge_id, expires_at, created_at
FROM viday.auth_code_registry LIMIT 0;
SELECT session_hash, captcha_required, soft_lock_until, captcha_cycles
FROM viday.auth_challenge LIMIT 0;
SELECT purpose, session_hash FROM viday.auth_captcha LIMIT 0;
SQL
  then
    echo "bdd: FAILED (PostgreSQL connection/schema/permissions; check migration 08_auth_2fa_resilience.sql and recreate the test stand)" >&2
    section_end bdd
    return 1
  fi
  echo "bdd: PostgreSQL 2FA schema OK"
  $GRADLE :presentation:testBdd || {
    ./scripts/reset-test-db.sh >/dev/null 2>&1 || true
    echo "bdd: FAILED"
    section_end bdd
    return 1
  }
  ./scripts/reset-test-db.sh || { echo "bdd: FAILED (rollback)"; section_end bdd; return 1; }
  section_end bdd
  echo "bdd: OK"
}

step_sonar() {
  section_start sonar "SonarQube анализ"
  echo "### [sonar] SonarQube ($SONAR_HOST_URL) ($(date +%T))"
  # report-task.txt и прочие артефакты сканера кладём в build/sonar —
  # CI-джоба публикует их вместе с HTML-снимком отчёта.
  $GRADLE sonar \
    -Dsonar.host.url="${SONAR_HOST_URL:-http://localhost:9002}" \
    -Dsonar.token="$SONAR_TOKEN" \
    -Dsonar.working.directory=build/sonar \
    -Dsonar.qualitygate.wait=false || { section_end sonar; return 1; }
  section_end sonar
  echo "sonar: OK"
}

step_sonar_tests() {
  # Полный прогон тестов с JaCoCo-покрытием (локальный сценарий):
  # exec-файлы unit + integration + e2e + bdd попадают в один jacocoTestReport.
  # В CI больше НЕ используется: джоба sonar собирает покрытие из exec-файлов,
  # пришедших артефактами из реальных прогонов (без повторного запуска тестов).
  ok=0
  step_unit || ok=1
  if [ "$ok" -eq 0 ]; then step_integration || ok=1; fi
  if [ "$ok" -eq 0 ]; then step_e2e || ok=1; fi
  if [ "$ok" -eq 0 ]; then step_bdd || ok=1; fi
  return "$ok"
}

step_report() {
  section_start report "Allure из существующих results"
  echo "### [report] агрегированный Allure-отчёт ($(date +%T))"

  # В report-job тесты НЕ запускаются. Все результаты должны быть уже
  # скачаны из artifacts в build/allure-results-ci. Если каталог пуст —
  # это ошибка CI, а не повод публиковать пустой Allure.
  RESULTS_DIR="$ROOT/build/allure-results-ci"
  INPUT_DIR="$ROOT/build/allure-results-ci-input"

  count_input() {
    find "$INPUT_DIR" -maxdepth 1 -type f \
      \( -name '*-result.json' -o -name '*-container.json' \) 2>/dev/null | wc -l
  }

  # CI (джоба report) сама заполняет INPUT_DIR из артефактов. Локальный
  # полный прогон (full) артефактов не имеет — тогда собираем результаты
  # прямо из модульных каталогов allure-results*, как это делает CI-шаг
  # "Collect Allure results from artifacts". Тесты при этом НЕ запускаются.
  if [ ! -d "$INPUT_DIR" ] || [ "$(count_input)" -eq 0 ]; then
    echo "CI input absent/empty -> collecting local allure-results* (no tests re-run)"
    rm -rf "$INPUT_DIR"
    mkdir -p "$INPUT_DIR"
    found=0
    while IFS= read -r -d '' dir; do
      while IFS= read -r -d '' file; do
        base="$(basename "$file")"
        target="$INPUT_DIR/$base"
        # UUID-имена result/container/attachment файлов уникальны, но
        # вспомогательные файлы могут совпадать между модулями/стадиями —
        # никогда не перезаписываем чужой файл.
        if [ -e "$target" ]; then
          stem="${base%.*}"
          ext="${base##*.}"
          n=1
          while [ -e "$INPUT_DIR/${stem}-${n}.${ext}" ]; do
            n=$((n + 1))
          done
          target="$INPUT_DIR/${stem}-${n}.${ext}"
        fi
        cp -p "$file" "$target"
        found=$((found + 1))
      done < <(find "$dir" -type f -print0)
    done < <(find "$ROOT" -mindepth 3 -maxdepth 3 -type d \
      \( -name 'allure-results' -o -name 'allure-results-it' -o -name 'allure-results-e2e' -o -name 'allure-results-bdd' \) -print0)
    echo "Collected local Allure files: $found"
  fi

  result_count="$(count_input)"
  echo "Allure result/container files: $result_count"
  if [ "$result_count" -eq 0 ]; then
    echo "ERROR: no Allure result files available (neither CI input nor local module results)"
    echo "Expected files under: $RESULTS_DIR"
    section_end report
    return 1
  fi

  # History is metadata for trends only; it is not a substitute for test results.
  rm -rf "$RESULTS_DIR"
  mkdir -p "$RESULTS_DIR"

  if [ -d "$HISTORY_DIR" ] && [ -n "$(ls -A "$HISTORY_DIR" 2>/dev/null)" ]; then
    mkdir -p "$RESULTS_DIR/history"
    cp -r "$HISTORY_DIR"/. "$RESULTS_DIR/history"/
  fi

  # This task only builds a report from already collected result files.
  # It MUST NOT depend on test/testIntegration/testE2E.
  $GRADLE allureCiReport || {
    echo "ERROR: allureCiReport failed"
    section_end report
    return 1
  }

  report_dir="$ROOT/build/reports/allure-report-ci"
  if [ ! -f "$report_dir/index.html" ]; then
    echo "ERROR: Allure report index.html was not generated"
    section_end report
    return 1
  fi

  if [ -d "$report_dir/history" ]; then
    rm -rf "$HISTORY_DIR"
    mkdir -p "$HISTORY_DIR"
    cp -r "$report_dir/history"/. "$HISTORY_DIR"/
  fi

  section_end report
  echo "report: OK"
}

# ЛР6 (Требование 1): тесты запускаются с включённой трассировкой; NDJSON со
# спанами и замеры CPU/RAM уходят артефактами CI. Четыре комбинации дают
# сравнение "трассировка вкл/выкл" и "логирование по умолчанию/расширенное".
step_lr6() {
  section_start lr6 "ЛР6: трассировка и логирование + замеры ресурсов"
  local out="$ROOT/presentation/build/lr6"
  mkdir -p "$out"
  local mode tracing label
  for mode in default extended; do
    for tracing in false true; do
      label="${mode}-${tracing}"
      echo "### [lr6] mode=$mode tracing=$tracing ($(date +%T))"
      # $GRADLE — строка "bash /workspace/scripts/gradle-retry.sh": её НЕЛЬЗЯ
      # заключать в кавычки, иначе env получит одно «имя программы» с пробелами.
      python3 "$ROOT/scripts/lr6-measure-command.py" \
        --out "$out/resources-${label}.json" --label "$label" -- \
        env VIDAY_TRACING_ENABLED="$tracing" \
            VIDAY_LR6_OUT_DIR="$out" \
            VIDAY_TRACING_FILE="$out/traces-${label}.ndjson" \
            SPRING_PROFILES_ACTIVE="lr6-${mode}" \
            $GRADLE :presentation:test --tests 'com.vidayapi.lr6.TracingOverheadTest' --rerun-tasks \
        || { section_end lr6; echo "lr6: FAILED ($label)"; return 1; }
      if [ -f "$out/tracing-overhead.json" ]; then
        cp "$out/tracing-overhead.json" "$out/tracing-overhead-${label}.json"
      fi
    done
  done
  python3 "$ROOT/scripts/lr6-report.py" --results-dir "$out" \
    --out "$out/lr6-ci-report.json" --markdown "$out/lr6-ci-report.md" || true
  section_end lr6
  echo "lr6: OK (артефакты: $out)"
}

step_repeat() {
  echo "### [repeat] повторяемость: integration x2 (Требование 14) ($(date +%T))"
  $GRADLE :infrastructure:testIntegration >/dev/null 2>&1 || { echo "repeat: FAILED (run 1)"; return 1; }
  ./scripts/reset-test-db.sh >/dev/null || { echo "repeat: FAILED (rollback 1)"; return 1; }
  $GRADLE :infrastructure:testIntegration >/dev/null 2>&1 || { echo "repeat: FAILED (run 2)"; return 1; }
  ./scripts/reset-test-db.sh >/dev/null || { echo "repeat: FAILED (rollback 2)"; return 1; }
  echo "repeat: OK (identical results, stand intact)"
}

case "${1:-full}" in
  assemble)    step_assemble ;;
  unit)        step_unit ;;
  integration) step_integration ;;
  e2e)         step_e2e ;;
  bdd)         step_bdd ;;
  lr6)         step_lr6 ;;
  report)      step_report ;;
  sonar)       step_sonar ;;
  sonar-tests) step_sonar_tests ;;
  repeat)      step_repeat ;;
  full)
    ok=0
    step_unit || ok=1
    if [ "$ok" -eq 0 ]; then step_integration || ok=1; fi
    if [ "$ok" -eq 0 ]; then step_e2e || ok=1; fi
    if [ "$ok" -eq 0 ]; then step_bdd || ok=1; fi
    step_report
    if [ "$ok" -eq 0 ]; then step_repeat || ok=1; fi
    if [ "$ok" -eq 0 ]; then
      echo "PIPELINE: OK"
    else
      echo "PIPELINE: FAILED (последующие этапы пропущены, отчёт сгенерирован)"
    fi
    exit "$ok"
    ;;
  *)
    echo "usage: pipeline.sh [full|unit|integration|e2e|bdd|lr6|report|assemble|sonar|sonar-tests|repeat]"
    exit 2
    ;;
esac
