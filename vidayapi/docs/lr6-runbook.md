# ЛР6 — инструкция по запуску и статус готовности

> Кратко: трассировка (OpenTelemetry SDK + Micrometer Tracing bridge) интегрирована,
> данные трассировки доступны в CI, есть сравнение четырёх конфигураций
> (трассировка вкл/выкл × логирование default/extended), отдельно измеряются
> ресурсы операций трассировки и стенда мониторинга ЛР4. Методика и результаты —
> в [lr6.md](lr6.md). Этот файл — практический runbook и честный статус.

---

## 0. TL;DR — что делать

```bash
cd vidayapi

# 1) Проверить, что данные трассировки доступны в тестах (то же, что делает CI)
make lr6
# -> presentation/build/lr6/{resources-*.json, traces-*.ndjson, tracing-overhead*.json, report.md}

# 2) Один сценарий ЛР4 в одной из 4 конфигураций (нужен поднятый мониторинг)
make grafana-up
make lr6-scenario SCENARIO=smoke TRACING=1 LOG_MODE=extended

# 3) Полная матрица «6 сценариев × 4 конфигурации» + сводный отчёт
make lr6-matrix
# -> docs/lr6-results/report.md (обновляется автоматически)

# 4) Перегенерировать сводный отчёт/документ без прогонов
python3 scripts/lr6-report.py --results-dir docs/lr6-results \
    --out docs/lr6-results/report.json --markdown docs/lr6-results/report.md
python3 scripts/lr6-doc-results.py --report docs/lr6-results/report.json --doc docs/lr6.md
```

---

## 1. Требования к окружению

| Компонент | Версия / замечание |
|---|---|
| JDK | 17 (toolchain) или 21 — Gradle сам выберет JDK 17 через toolchain |
| Docker | 24+ с доступным daemon (нужен для матрицы и CI-контейнера) |
| Python | 3.10+ (только stdlib; скрипты `lr6-*.py`) |
| CPU | для cpuset-изоляции нужно ≥ 12 логических ядер (см. §5) |
| RAM | ≥ 2 ГБ свободно для API + стенд мониторинга |

Профили приложения:

- `lr6-default` — логирование по умолчанию (`INFO`, без файла);
- `lr6-extended` — расширенное (`DEBUG/TRACE`, MDC traceId/spanId, `Lr6RequestLoggingFilter`, файл `logs/viday-lr6-extended.log`);
- `lr4-quiet` — прежнее поведение ЛР4 (`WARN`, `/dev/null`), включено по умолчанию в `docker-compose.loadtest.yml`, поэтому результаты ЛР4 не изменились.

Переключатели:

| Переменная | Значения | Смысл |
|---|---|---|
| `VIDAY_TRACING_ENABLED` | `true`/`false` | создаётся ли бин `SpanExporter` (NDJSON) |
| `SPRING_PROFILES_ACTIVE` | `lr6-default`/`lr6-extended` | режим логирования |
| `VIDAY_TRACING_SAMPLING` | `0.0..1.0` | доля сэмплируемых трейсов (по умолчанию `1.0`) |
| `VIDAY_TRACING_FILE` | путь | куда писать NDJSON |

---

## 2. Данные трассировки в CI/CD (Требование 1)

Джоба `tracing-vidayapi` в [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml) запускает в контейнере
`docker/test-runner` команду `pipeline.sh lr6`, которая гоняет `TracingOverheadTest`
в 4 режимах и публикует артефакт `vidayapi-lr6-tracing`
(`presentation/build/lr6/**`: NDJSON со спанами, `resources-*.json` с CPU/RAM, `tracing-overhead*.json`, отчёт).

Локальный эквивалент CI:

```bash
cd vidayapi
make lr6            # 4 режима (default/extended × tracing false/true)
```

Что проверяет тест `presentation/src/test/kotlin/com/vidayapi/lr6/TracingOverheadTest.kt`:

1. Спаны реально попадают в NDJSON (есть `traceId`/`spanId`, имя спана сохраняется).
2. Замеряется CPU-время и выделенные байты **create/end** спана через `ThreadMXBean`
   — с OTel SDK и с `OpenTelemetry.noop()`.
3. Замеряются ресурсы **экспорта** батча (CPU, allocation, записанные байты).
4. Результат — `presentation/build/lr6/tracing-overhead.json`.

Ожидаемые артефакты после `make lr6`:

```
presentation/build/lr6/
├── traces-default-false.ndjson      # 2200 строк (tracing=false в тесте всё равно пишет)
├── traces-default-true.ndjson
├── traces-extended-false.ndjson
├── traces-extended-true.ndjson
├── resources-<mode>-<tracing>.json  # wall/cpu/rss процесса теста
├── tracing-overhead-<mode>-<tracing>.json
├── report.json / report.md          # сводка (§0 «Замеры тестов трассировки»)
```

> **Что запускается в CI, а что — вручную (важно для коммита).**
> При `push`/PR пайплайн выполняет **только** джобу `tracing-vidayapi`:
> `pipeline.sh lr6` → `TracingOverheadTest` в 4 режимах (~2 мин) + артефакт
> `vidayapi-lr6-tracing`. **Матрица из 24 прогонов (`make lr6-matrix`) в CI НЕ
> запускается** — ей нужен стенд ЛР4 (Docker Compose, cpuset-изоляция, генератор,
> Grafana/Prometheus) и 40–60 мин. Результаты матрицы — это статические файлы,
> которые коммитятся в `docs/lr6-results/` и уже вшиты в `docs/lr6.md` §5.
> Т.е. после `push` «в пайплайне» появятся только данные трассировки теста, а
> сравнение 24 прогонов лежит в репозитории как отчёт.
>
> **Размер репозитория.** Тяжёлые сырые артефакты не коммитятся:
> `docs/lr6-results/.gitignore` исключает `preliminary/`, полный `*/traces.ndjson`
> (десятки МБ) и `*/extended.log`. Компактные сводки 24 прогонов занимают ~15 МБ.

---

## 3. Матрица сценариев ЛР4 × 4 конфигурации (Требования 2–5)

```bash
cd vidayapi
make grafana-up                       # Prometheus + Grafana + exporter + benchmark-db

# полная матрица (компактные длительности по умолчанию)
make lr6-matrix

# только выбранные сценарии/варианты
SCENARIOS="smoke,soak" VARIANTS="on-default,off-default" ./scripts/run-lr6-matrix.sh

# полные длительности ЛР4
SOAK_DURATION=20m RAMP_STEP_DURATION=1m RAMP_PLATEAU_DURATION=2m \
STRESS_BASELINE_DURATION=3m STRESS_OVERLOAD_DURATION=4m STRESS_RECOVERY_DURATION=5m \
./scripts/run-lr6-matrix.sh
```

Один прогон вручную:

```bash
SCENARIO=soak TRACING=1 LOG_MODE=extended \
  SKIP_APP_BUILD=1 SKIP_GENERATOR_BUILD=1 \
  ./scripts/run-lr6-scenario.sh
```

Куда попадают результаты:

```
loadtest/results/<run-id>/            # сырые raw.json, report.json, traces.ndjson (gitignored)
docs/lr6-results/<run-id>/            # компактная копия + trace-summary.json
                                      # + traces-sample.ndjson + monitoring-summary.json
docs/lr6-results/report.json|md       # сводный отчёт по всей матрице
```

Сводный отчёт и документ:

```bash
python3 scripts/lr6-report.py --results-dir docs/lr6-results \
    --out docs/lr6-results/report.json --markdown docs/lr6-results/report.md
python3 scripts/lr6-doc-results.py --report docs/lr6-results/report.json --doc docs/lr6.md
```

### 3.1. Дашборд Grafana ЛР6 (все 24 прогона, тесты не перезапускаются)

```bash
make grafana-up          # или make loadtest-dashboard — перегенерировать доски
# http://localhost:3000/d/loadtest-lr6  (admin/admin)
```

Все прогоны уже импортированы в `benchmark-db` (`lt_runs` + `lt_*`), поэтому
доска заполняется сразу. Для будущих прогонов импорт в БД выполняется
автоматически (`scripts/import-loadtest-to-db.sh`), туда же добавляются ресурсы
мониторинга из `monitoring-*.json` (`scripts/import-lr6-monitoring.py`).

Переключатели сверху:

| Переключатель | Значения |
|---|---|
| **Режим графиков** | `compare` — сравнение 4 конфигураций (детали внизу — по свежему прогону); `detail` — всё по выбранному «Прогон»; `all` — все прогоны выборки, отдельный ряд на каждый `run_id` |
| **Сценарий** | `smoke`, `ramp`, `stress`, `soak`, `soak-10pct`, `soak-20pct`, `*` (все) |
| **Конфигурация** | `off-default`, `on-default`, `off-extended`, `on-extended`, `*` (все) |
| **Прогон** | конкретный `run_id`; переключает все графики в режиме `detail` |

**Ни одна панель не остаётся пустой:** режим меняет источник данных, а не
видимость панелей. В таблице «Матрица 6×4» есть явные дельты к `off-default`
того же сценария (`ΔRPS`, `Δp95`, `ΔCPU`, `ΔRAM`).

Панели: таблица всех прогонов с конфигурациями и счётчиками трассировки,
матрица 6 сценариев × 4 конфигурации, CPU/RAM/RPS/p95/отказы по вариантам,
ресурсы операций трассировки (`CPU экспорта`, `выделено экспортом`) и ресурсы
мониторинга (Prometheus/Grafana/exporter/PostgreSQL), а в режиме `detail` —
показательные графики ЛР4 (VU/RPS, задержки, ошибки, ступени ramp/фазы,
операции, полный config). Проверка панелей через Grafana API:

```bash
python3 scripts/probe-lr6-dashboard.py compare '*' '*'
python3 scripts/probe-lr6-dashboard.py detail ramp '*' lr6-final-ramp-on-default
python3 scripts/probe-lr6-dashboard.py detail stress '*' lr6-final-stress-on-extended
```

В дашбордах ЛР4 добавлен блок «Показательные графики сценария» для stress,
soak/soak-errors и smoke; рамп-панели остались без изменений.

---

## 4. Методика измерения ресурсов

| Что | Чем | Где в отчёте |
|---|---|---|
| CPU/RAM приложения | LR4 exporter (`docker stats` + `/actuator/prometheus`) → `resource-summary.json` | §1, §2 |
| CPU/память **операций трассировки** | `ThreadMXBean` + счётчики `viday_tracing_*` в Actuator | §4, §5 |
| Ресурсы **логирования** | пары `off-default`↔`off-extended`, `on-default`↔`on-extended`; файл `extended.log` | §2 |
| Ресурсы **мониторинга** | `scripts/lr6-monitoring-sampler.py` читает `docker stats` 4 контейнеров | §3, §5.4 в lr6.md |
| Микробенчмарк спана | `TracingOverheadTest` → `tracing-overhead.json` | §5 |

> Важно: короткие (компактные) прогоны чувствительны к JIT и прогреву кэша. Для
> «цифр в отчёт» используйте полные длительности ЛР4; компактные — для тренда и CI.

---

## 5. Изоляция CPU (cpuset)

Как в ЛР4: генератор `8,9`, приложение `2,3`, PostgreSQL `4,5`, Redis/MinIO `6`,
мониторинг `10,11`; ядра `0,1,7` — системе. Мониторинг ЛР4 изолирован на отдельных
ядрах, поэтому его нагрузка не искажает измерение API. Переопределяется через
`LT_APP_CPUSET`, `LT_DB_CPUSET`, `PROMETHEUS_CPUSET` и т.д.

---

## 6. Соответствие заданию (карта требований)

| Требование ЛР6 | Где реализовано | Проверено |
|---|---|---|
| 1. Интеграция трассировки | `presentation/.../lr6/tracing/*`, `spring-boot-starter-opentelemetry` | ✅ `make lr6`, live smoke |
| 2. Трассировка вкл/выкл | матрица `run-lr6-matrix.sh`; §1–2 отчёта | ✅ smoke 4 варианта |
| 3. Логирование default/extended | профили `application-lr6-*.yml`, `Lr6RequestLoggingFilter` | ✅ smoke 4 варианта |
| 4. Трассинг в CI/CD | джоба `tracing-vidayapi`, артефакт `vidayapi-lr6-tracing` | ✅ `make lr6` (локально = CI) |
| 5. CPU/память операций трассировки | `Lr6FileSpanExporter`, счётчики `viday_tracing_*`, микробенчмарк | ✅ §4–5 отчёта |
| 6. Ресурсы логирования | сравнение пар вариантов | ✅ §2 отчёта |
| 7. Отчёт сравнения | `scripts/lr6-report.py` → JSON+MD | ✅ |
| 8. Сценарии ЛР4 в 4 вариациях | `run-lr6-matrix.sh` (smoke/ramp/stress/soak/soak-10pct/soak-20pct) | ✅ 24 прогона (6×4) |
| 9. Ресурсы мониторинга | `scripts/lr6-monitoring-sampler.py` | ✅ §3 отчёта |

---

## 7. Статус готовности и что осталось

### Сделано и проверено

- Интеграция OTel (NDJSON-экспортёр без внешнего коллектора), MDC-корреляция, спан `lr6.password.check`.
- Профили `lr6-default` / `lr6-extended` / `lr4-quiet`.
- CI-джоба `tracing-vidayapi` + `pipeline.sh lr6` + артефакты.
- Скрипты: `run-lr6-matrix.sh`, `run-lr6-scenario.sh`, `lr6-report.py`,
  `lr6-analyze-traces.py`, `lr6-doc-results.py`, `lr6-measure-command.py`, `lr6-monitoring-sampler.py`.
- Отчёт `docs/lr6-results/report.md` + вставка в `docs/lr6.md`.
- **Проверено запуском:** `make lr6` (4 режима, тест PASSED, 2200 спанов/режим) и
  живой smoke во всех 4 вариантах (on-default ≈ 32 100 спанов, on-extended ≈ 31 300 спанов;
  off-* — 0 спанов; в `app_samples` появились `tracing_*`-счётчики).
- **Полная матрица собрана:** 24 прогона (`smoke`, `ramp`, `stress`, `soak`,
  `soak-10pct`, `soak-20pct` × 4 варианта). Сводка перегенерирована в
  `docs/lr6-results/report.md` и вставлена в `docs/lr6.md` §5.

### Исправленные дефекты (были блокирующими)

1. `scripts/lr6-measure-command.py` — `argparse.REMAINDER` некорректно обрабатывал `--`,
   из-за чего `make lr6` падал с «нужно указать команду после --». Теперь argv режется
   вручную по первому `--`.
2. `docker/test-runner/pipeline.sh` — `"$GRADLE"` в кавычках превращался в одно «имя
   программы» с пробелами и `env` не мог его запустить. Исправлено на `$GRADLE`.
3. `scripts/lr6-report.py` — CI-отчёт был пустым, т.к. генератор искал только каталоги
   с `metadata.json`. Добавлена секция «§0. Замеры тестов трассировки (CI-режим)»,
   которая собирается из `resources-*.json` + `tracing-overhead-*.json`.

### Что осталось (необязательно)

1. **Матрица полная** — 24 прогона (6 сценариев × 4 варианта) собраны, `report.md`
   и `lr6.md` §5 перегенерированы. Повторный запуск при изменениях — `make lr6-matrix`
   (при необходимости `SCENARIOS=... VARIANTS=... ./scripts/run-lr6-matrix.sh`).
2. (Опционально) Для «цифр в отчёт» прогнать матрицу с полными длительностями ЛР4
   (см. §3) — компактные длительности дают шумный CPU, особенно на `ramp`/`stress`,
   где API упирается в 100 % и дельта трассировки вырождается в 0.
3. (Опционально) Если нужен UI трейсинга — заменить бин `SpanExporter` на
   `OtlpHttpSpanExporter`; остальной код не меняется.

---

## 8. Диагностика

| Симптом | Причина / решение |
|---|---|
| `make lr6` → «нужно указать команду после --» | устаревшая версия `lr6-measure-command.py`; обновите репозиторий (см. §7.1) |
| CI lr6: «env: './gradlew --no-daemon ...': No such file» | кавычки вокруг `$GRADLE` в `pipeline.sh` (см. §7.2) |
| CI-отчёт пустой (0 runs) | нет `metadata.json` в каталоге — теперь есть секция §0 (см. §7.3) |
| Файл `traces-*.ndjson` не создаётся | `VIDAY_TRACING_ENABLED` должен быть строкой `true` (не `1`): `@ConditionalOnProperty(havingValue="true")` |
| `docker stats`-сэмплы пустые | не поднят `make grafana-up` или `LT_MONITORING=0` |
| API не `healthy` | мало RAM: для Spring Boot нужно ≥ 256 MiB, практично 512 MiB |
