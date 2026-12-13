# ЛР6 — полный разбор: что сделано, где смотреть, как читать Grafana, Git и CI/CD

> **Историческое описание v1.** Команды, числа и описание CI ниже относятся к старой серии, не к исправленной методике. Актуальные настройки и запуск: [lr6-runbook.md](lr6-runbook.md), отчёт: [lr6.md](lr6.md).

> Документ-навигатор по всей лабораторной работе № 6 в репозитории `viday`.
> Он **не заменя**, а дополняет:
> [lr6.md](lr6.md) (теоретический отчёт), [lr6-runbook.md](lr6-runbook.md)
> (практические команды), [lr4-grafana-guide.md](lr4-grafana-guide.md)
> (графики ЛР4), [lr6-results/report.md](lr6-results/report.md) (сводка 24 прогонов).
>
> Здесь собрано «как оно устроено на самом деле»: файлы, номера строк, причины
> выбранных решений, схема потоков данных, разбор переменных Grafana, состояние
> Git и то, что реально происходит в CI.
>
> Дата проверки: 2026-12-06. Ветка: `lab_06`.

---

## 0. Кратко: что получилось

| Блок | Результат |
|---|---|
| Трассировка | OpenTelemetry SDK + Micrometer bridge, свой `SpanExporter` в NDJSON. Спаны HTTP, Security, SQL, Redis и отдельный спан `lr6.password.check` вокруг BCrypt. |
| Управление | Одним булевым свойством `VIDAY_TRACING_ENABLED=true/false`; `@ConditionalOnProperty` (`havingValue = "true"`). |
| Логирование | Три профиля: `lr4-quiet` (старое поведение), `lr6-default`, `lr6-extended` (DEBUG/TRACE, MDC `traceId/spanId`, одна structured-строка на запрос). |
| Матрица | 6 сценариев ЛР4 × 4 конфигурации = **24 финальных прогона**. Дополнительно в БД есть 5 тестовых/проверочных прогонов — в отчёт не входят. |
| Отчёт | `docs/lr6-results/report.md` + `report.json`: 5 разделов (прогоны, дельты, мониторинг, счётчики экспортёра, микробенчмарк). |
| Grafana | Отдельный дашборд `loadtest-lr6` с переключателями «Режим графиков / Сценарий / Конфигурация / Прогон»; в дашбордах ЛР4 добавлены показательные графики для stress/soak/smoke. |
| CI/CD | Джоб `tracing-vidayapi` в `.github/workflows/ci.yml` гоняет тест в 4 режимах и публикует артефакт `vidayapi-lr6-tracing`. |
| Git | База ЛР6 закоммичена (`e2b2315 add lr6`), доработки Grafana находятся в рабочем дереве (не коммитил). |

---

## 1. Формулировка задания и сверка с ним

Исходник: [task_lr6.txt](../task_lr6.txt) в корне репозитория.

### 1.1. Что требуется по заданию (6 пунктов)

| № | Требование задания | Где выполнено | Статус |
|---|---|---|---|
| 1 | «Интегрировать средство трассировки… рекомендуется opentelemetry.io» | `presentation/build.gradle.kts:32` → `spring-boot-starter-opentelemetry`; `presentation/src/main/kotlin/com/vidayapi/lr6/tracing/*` | ✅ OTel SDK + Micrometer Tracing bridge |
| 2 | «Сравнить потребление ресурсов при включенной трассировке и без неё» | Матрица `scripts/run-lr6-matrix.sh:26-40` (варианты `on-*` / `off-*`); отчёт `docs/lr6-results/report.md` §1–2, §4; Grafana `loadtest-lr6` | ✅ 24 прогона + микробенчмарк |
| 3 | «Сравнить потребление ресурсов при логировании по умолчанию и расширенном» | `application-lr6-default.yml`, `application-lr6-extended.yml`; `Lr6RequestLoggingFilter.kt:21-53`; отчёт §2 (`off-default`↔`off-extended`, `on-default`↔`on-extended`) | ✅ |
| 4 | Примечание: использовать тот же проект, что для ЛР4 | Тот же `vidayapi`, те же сценарии/сид/генератор/сте́нд `scripts/run-loadtest.sh`; трассировка включается поверх него | ✅ ЛР4 не сломана: профиль `lr4-quiet` (`application-lr4-quiet.yml:1-18`) оставляет прежнее поведение |

### 1.2. Требования (6 пунктов) — детальная сверка

| № | Требование | Подтверждение |
|---|---|---|
| 1 | Данные трейсинга доступны при запуске тестов из CI/CD | `.github/workflows/ci.yml:510-564` — джоб `tracing-vidayapi`; `docker/test-runner/pipeline.sh:225-253` — `step_lr6` запускает `TracingOverheadTest` в 4 режимах; артефакт `vidayapi-lr6-tracing` со всеми `presentation/build/lr6/**` (NDJSON, CPU/RAM, JSON/MD). |
| 2 | Отдельно учитываются процессорное время и память операций трассировки, либо есть способ сравнить | `Lr6FileSpanExporter.kt:56-57` (`ThreadMXBean`), `:63-89` (замер вокруг `export`), `:136-147` (накопление вMicrometer), `:49-54` (`viday_tracing_*`); `TracingOverheadTest.kt:25-66`; `docs/lr6-results/tracing-overhead.json:6-27`; в БД `lt_app_samples.tracing_*` (`import-loadtest-to-db.py:162-172`). |
| 3 | Также учитываются ресурсы логирования / способ сравнить с расширенным | Профили `lr6-default`/`lr6-extended`, фильтр `Lr6RequestLoggingFilter.kt:38-42`, отдельный файл лога в `run-lr6-scenario.sh:40-44, 101-104`; сравнение пар в `report.md` §2. |
| 4 | Формируется отчёт, где можно сравнить ресурсы | `scripts/lr6-report.py` → `report.json` + `report.md` (5 разделов); Grafana `loadtest-lr6` → таблица «Все прогоны» и «Матрица 6×4» с `ΔRPS/Δp95/ΔCPU/ΔRAM`. |
| 5 | Повторить сценарии ЛР4 в 4 вариациях | `scripts/run-lr6-matrix.sh:26-40` (smoke, ramp, stress, soak, soak-10pct, soak-20pct × on-default, off-default, off-extended, on-extended); 24 каталога `docs/lr6-results/lr6-final-*`. |
| 6 | Оценить ресурсы средств мониторинга (Prometheus и т.п.) | `scripts/lr6-monitoring-sampler.py:46-92` (`docker stats` 4 контейнеров) → `monitoring-summary.json`; `report.md` §3; новая БД-таблица `lt_lr6_monitoring_summary/samples` (`02_loadtest_schema.sql:285-305`) и график в Grafana. |

**Итог:** формально задание покрыто полностью. Есть две оговорки честности, которые нужно помнить при защите:

1. Прогоны сделаны с **компактными длительностями** (ramp 20 с/ступень, stress 20+30+20 с, soak 90 с) — это оговорено в `docs/lr6-runbook.md` §3. Для «чисел в отчёт» желательны полные длительности ЛР4.
2. Вместо UI трейсинга (Jaeger) используется NDJSON-файл. Это допустимо: задание требует «средство трассировки для сбора информации», а не конкретный UI. Смена на `OtlpHttpSpanExporter` — локальная замена бина exporter.

---

## 2. Архитектура: как данные идут от запроса до графика

```mermaid
flowchart LR
    A[Kotlin-генератор<br/>loadtest] -->|HTTP| B[vidayapi<br/>Spring Boot 4]
    B -->|Micrometer Observation<br/>+ OTel bridge| C[SdkTracerProvider<br/>BatchSpanProcessor]
    C --> D[Lr6FileSpanExporter<br/>NDJSON-файл]
    D --> E[docs/lr6-results/&lt;run&gt;/<br/>traces-sample.ndjson]
    B -->|Actuator /prometheus<br/>viday_tracing_*| F[exporter.py<br/>docker stats + scrape]
    F --> G[loadtest/runtime/*.jsonl]
    G --> H[import-loadtest-to-db.py]
    H --> I[(benchmark-db<br/>lt_*)]
    J[lr6-monitoring-sampler.py<br/>docker stats Prometheus/Grafana/exporter/DB] --> K[monitoring-*.json]
    K --> L[import-lr6-monitoring.py] --> I
    I --> M[Grafana<br/>loadtest-lr6 + loadtest-lr4-*]
    D --> N[CI artifact<br/>vidayapi-lr6-tracing]
```

Ключевая идея: **дисковый I/O вынесен из потока запроса**. `SpanExporter.export()` вызывается потоком `BatchSpanProcessor`, а не HTTP-потоком (`Lr6FileSpanExporter.kt:18-22`). Поэтому задержка запроса почти не зависит от записи спанов, а сравнение «on/off» честно показывает цену трассировки, а не цену случайного синхронного `fsync`.

---

## 3. Трассировка: файлы, строки, причины решений

### 3.1. Зависимости

`presentation/build.gradle.kts:32`:

```kotlin
implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
```

Это тянет OTel SDK и Micrometer Tracing bridge. Отдельно OTel/OTLP-коллектор не нужен — в CI нет сети и внешнего коллектора, поэтому выбран «файловый» экспортёр.

### 3.2. Включение/выключение

`presentation/src/main/resources/application.yml:6-12`:

```yaml
viday:
  tracing:
    enabled: ${VIDAY_TRACING_ENABLED:false}
    file: ${VIDAY_TRACING_FILE:logs/traces.ndjson}
```

`presentation/src/main/resources/application.yml:112-122`: 100% сэмплирование (`VIDAY_TRACING_SAMPLING:1.0`), batch 512, очередь 2048, flush 1 s — чтобы настройки были одинаковыми во всех прогонах и их можно было менять окружением без пересборки.

`Lr6TracingConfiguration.kt:20-27`:

```kotlin
@ConditionalOnProperty(prefix = "viday.tracing", name = ["enabled"], havingValue = "true")
class Lr6TracingConfiguration {
    @Bean
    fun lr6SpanExporter(...) : SpanExporter = Lr6FileSpanExporter(properties.file, meterRegistry)
}
```

**Почему именно так:** Boot 4 сам создаёт `SdkTracerProvider`, `Sampler` и `BatchSpanProcessor` (`OpenTelemetryTracingAutoConfiguration`). Наш код объявляет только бин `SpanExporter` — стандартная точка расширения. Поэтому «выключить трассировку» = не создать этот бин; весь остальной код не ветвится. Важно: `havingValue = "true"` сравнивает **строку буквально**, поэтому в скриптах `TRACING=1` превращается в `true` (`run-lr6-scenario.sh:32-33`).

### 3.3. Экспортёр и учёт ресурсов

`Lr6FileSpanExporter.kt`:

| Строки | Что делает | Почему |
|---|---|---|
| 33-61 | Поля: файл, `lock`, счётчики `AtomicLong`, `ThreadMXBean` / `com.sun.management.ThreadMXBean` | Пишем из нескольких батчей в один файл — нужен `synchronized`. `ThreadMXBean` даёт CPU-время потока; `com.sun.management` даёт выделенные байты. |
| 49-54 | Micrometer-счётчики `viday_tracing_spans_total`, `_export_bytes_total`, `_export_cpu_seconds_total`, `_export_allocated_bytes_total`, `_dropped_spans_total`, `_export_failures_total` | Эти метрики идут в `/actuator/prometheus`, затем в `app-samples.jsonl` и в PostgreSQL — это и есть ответ на требование 2. |
| 63-89 | `export(spans)`: замер `cpuBefore`/`allocatedBefore` → запись строк → `flush()` → `record()` | Каждый батч сразу виден на диске; после прогона можно читать файл, не дожидаясь завершения JVM. Ошибка I/O не роняет запрос — возвращаем `ofFailure()`. |
| 136-147 | `record()`: дельты CPU и allocated, инкремент счётчиков | Resources трассировки считаются **внутри операции export**, отдельно от تجогового CPU/RAM приложения. |
| 167-220 | `spanToJson()`: W3C `traceId`/`spanId`/`parentSpanId`, имя, статус, времена, атрибуты, события | Формат NDJSON: одна строка = один спан; удобно грузить grep/jq, анализировать скриптом и класть компактный sample в git. |
| 222-243 | `escape()` | Имена операций и URL могут содержать кавычки/переводы строк — без экранирования JSON будет битым. |

### 3.4. Дочерний спан BCrypt

`Lr6PasswordEncoderTracingConfig.kt:19-47`: `@Primary`-обёртка над `PasswordEncoder`, создаёт Observation `lr6.password.check` вокруг `matches()`. Причины:

- логин — главный потребитель CPU в ЛР4 (p95 до нескольких секунд под нагрузкой); без отдельного спана нельзя отличить BCrypt от SQL/сети;
- в атрибуты идут только `password.operation` и `password.matched` — **пароль и хеш не логируются**;
- обёртка включается только вместе с трассировкой (`@ConditionalOnProperty`).

### 3.5. Ручная сборка SDK для тестов

`Lr6TracingSupport.kt:22-48`: `build(exporter, scheduleDelay, maxBatchSize, maxQueueSize, sampler)` создаёт `BatchSpanProcessor` + `SdkTracerProvider` + W3C propagator; `noop()` — «трассировка выключена» для сравнения. Это используется `TracingOverheadTest` (чистый микробенчмарк без Spring-контекста).

### 3.6. Тест в CI

`presentation/src/test/kotlin/com/vidayapi/lr6/TracingOverheadTest.kt`:

- `:25-26` — тест `spans are exported to NDJSON and overhead is measured separately`;
- `:49-51` — проверка: каждый созданный спан попал в NDJSON, есть `traceId`, сохранилось имя;
- `:65-66` — CPU экспортёра считается отдельно;
- `:86-98` — `measure(block)` замеряет CPU/стены/аллокации;
- `:99-137` — сборка `tracing-overhead.json`.

Результат в `docs/lr6-results/tracing-overhead.json`: **13 143 нс CPU на спан** при трассировке против **677 нс** у noop; **624 Б** против **32 Б** на спан; экспортёр: 2200 спанов, 825 805 Б записано, 39 698 660 нс CPU, 7 650 720 Б выделено (строки 6-27).

---

## 4. Логирование: три профиля и почему они нужны

| Профиль | Файл | Поведение | Зачем |
|---|---|---|---|
| `lr4-quiet` | `application-lr4-quiet.yml:1-18` | WARN, лог в `/dev/null` | Сохранить результаты/поведение ЛР4 неизменными после добавления ЛР6. Включается по умолчанию в `docker/docker-compose.loadtest.yml:113`. |
| `lr6-default` | `application-lr6-default.yml:1-21` | INFO по коду, WARN по инфраструктуре, без MDC-корреляции, файл `logs/viday-lr6-default.log` | База для сравнения («логирование по умолчанию»). |
| `lr6-extended` | `application-lr6-extended.yml:1-29` | DEBUG/TRACE (SQL-биндинги), паттерн с `[%X{traceId:-}-%X{spanId:-}]` (строки 26-27), отдельный файл | «Расширенное логирование»; получаем цену DEBUG/TRACE и корреляцию со спанами. |

`viday.logging.extended` (`application.yml:11-12`) → `Lr6LoggingProperties.kt:5-9` → `@ConditionalOnProperty` в `Lr6RequestLoggingFilter.kt:47-53`.

Сам фильтр (`Lr6RequestLoggingFilter.kt:21-45`) пишет одну строку в `finally`, то есть даже при исключении:

```text
lr6.request method=GET uri=/api/videos status=200 duration_ms=44.037 traceId=... spanId=...
```

**Почему не логируем тела:** в `application.yml:83-86` стоит `spring.mvc.log-request-details: false`, а `RequestResponseBodyMethodProcessor` принудительно WARN и в обоих LR6-профилях, и в базовом `application.yml:137-138`. Там пароли и одноразовые коды 2FA.

Файл расширенного лога копируется в результат прогона (`run-lr6-scenario.sh:101-104`) как `extended.log`, но в git не попадает (`docs/lr6-results/.gitignore:6-8`).

---

## 5. Методика измерений и изоляция

### 5.1. Четыре конфигурации

`scripts/run-lr6-matrix.sh:26-40`:

| Вариант | `TRACING` | `LOG_MODE` | Профиль | Смысл |
|---|---|---|---|---|
| `off-default` | 0 | default | `lr6-default` | точка отсчёта |
| `on-default` | 1 | default | `lr6-default` | цена трассировки |
| `off-extended` | 0 | extended | `lr6-extended` | цена расширенного логирования |
| `on-extended` | 1 | extended | `lr6-extended` | оба эффекта вместе |

Имя прогона: `lr6-<scenario>-<variant>` (`run-lr6-scenario.sh:22-25`), например `lr6-final-ramp-on-default`.

### 5.2. Что делается для честного сравнения

- Образы приложения и генератора собираются **один раз** и переиспользуются: `run-lr6-matrix.sh:76-80` (`SKIP_APP_BUILD/SKIP_GENERATOR_BUILD=1`). Иначе разница во времени сборки перекрыла бы эффект трассировки.
- Один и тот же сид, чистый том PostgreSQL, тот же warmup, тот же cpuset — как в ЛР4 (`docs/lr6-runbook.md` §5): генератор `8,9`, API `2,3`, PostgreSQL `4,5`, Redis/MinIO `6`, мониторинг `10,11`.
- Метрики CPU нормализованы к лимиту контейнера: 100% = все доступные ядра (`lr4.md`, `exporter.py`).
- Ресурсы мониторинга Measure отдельно: `lr6-monitoring-sampler.py` крутится фоновым процессом на весь прогон (`run-lr6-scenario.sh:49-56`), собирает 4 контейнера каждые 5 с.

### 5.3. Куда кладутся результаты

```text
loadtest/results/<run-id>/        # raw.json, report.json, traces.ndjson, extended.log (gitignored)
docs/lr6-results/<run-id>/        # компактная копия + trace-summary.json
                                  # + traces-sample.ndjson + monitoring-*.json
docs/lr6-results/report.json|md   # сводка по всей матрице
docs/lr6-results/tracing-overhead.json
presentation/build/lr6/           # CI: NDJSON тестов + resources-*.json + lr6-ci-report.*
```

---

## 6. Отчёт: как читать цифры

`docs/lr6-results/report.md` (сгенерирован `scripts/lr6-report.py`):

| Раздел | Строки | Что показывает |
|---|---|---|
| §1 Все прогоны | 5-32 | 24 строки: запросы, RPS, p95, CPU/RAM API median, спанов, спанов/с |
| §2 Различия к `off-default` | 34-43 | `ΔCPU`, `ΔRAM`, `ΔRPS %`, `Δp95 %` отдельно для трассировки и для расширенного логирования |
| §3 Ресурсы мониторинга | 45-72 | По 4 контейнера на прогон; CPU sum mean ~0.6–3.3 % ядра, RAM sum mean ~156–218 MiB |
| §4 Счётчики экспортёра | 74-101 | У `off-*` нули, у `on-*` 31k–138k спанов, 0.45–1.29 с CPU экспорта, 275–1195 MiB выделено |
| §5 Микробенчмарк | 103-108 | 13 143 нс/спан vs 677 нс noop; 624 Б vs 32 Б |

**Как интерпретировать:**

- В `ramp`, `stress`, `soak*` API упирается в 100% CPU, поэтому `ΔCPU` часто 0 — это **не отсутствие накладных расходов**, а потолок: трассировка «съедает» долю внутри уже занятого ядра. На `smoke` (CPU ~58–83%) дельта видна: +19.48 п.п. CPU при включённой трассировке.
- `ΔRAM` и `Δp95` шумят из-за коротких прогонов и JIT; для выводов используйте §4 (прямые счётчики экспортёра) и §5 (микробенчмарк).
- «Спанов/с» в §1 — это поток спанов, он грубо равен RPS × (~4–6 спанов на HTTP-запрос: HTTP + Security + SQL/Redis + BCrypt).

---

## 7. Grafana: стенд, база, дашборды, как читать

### 7.1. Как поднять

```bash
cd vidayapi
make grafana-up          # Grafana :3000, PostgreSQL :5434, Prometheus :9090, exporter :9101
# admin/admin
```

`Makefile:288-293` и `scripts/setup-grafana-dashboard.sh:72-91` импортируют **четыре** дашборда через `/api/dashboards/import`:

| UID | Ссылка | Что показывает |
|---|---|---|
| `benchmark-lr3` | `/d/benchmark-lr3` | Микробенчмарк ЛР3 (не менялся) |
| `loadtest-lr4-auth` | `/d/loadtest-lr4-auth` | Нагрузка ЛР4/ЛР6, workload auth |
| `loadtest-lr4-public` | `/d/loadtest-lr4-public` | То же для public |
| `loadtest-lr6` | `/d/loadtest-lr6` | **Новый**: трассировка/логирование, 6×4 |

Перегенерация после изменений в генераторах: `make loadtest-dashboard` (обе доски ЛР4 + ЛР6) или `make lr6-dashboard` (только ЛР6).

### 7.2. База данных (источник всех графиков)

`docker/grafana/init/02_loadtest_schema.sql` (применяется при первом старте PostgreSQL; при повторном импорте выполняется снова через `CREATE TABLE IF NOT EXISTS`):

| Таблица | Содержимое |
|---|---|
| `lt_runs` | run_id, scenario, started_at, `config` (JSONB, включая `config->'lr6'`), `environment` |
| `lt_scenario_summary`, `lt_percentiles`, `lt_timeseries` | RPS, перцентили, ошибки по 5-с окнам |
| `lt_cdf_ts`, `lt_histogram_ts` | CDF/гистограмма во времени |
| `lt_ramp_curve`, `lt_phases` | Ступени ramp и фазы stress/soak |
| `lt_resources`, `lt_resource_samples` | CPU/RAM/диск/сеть контейнеров |
| `lt_app_samples` | JVM/HTTP + **счётчики трассировки** (`tracing_spans_total` и др., строки 194-204) |
| `lt_lr6_monitoring_samples` (строки 285-294) | Сырые точки `docker stats` мониторинга |
| `lt_lr6_monitoring_summary` (строки 296-305) | min/median/max/mean CPU и RAM по 4 контейнерам |

Импорт: `scripts/import-loadtest-to-db.py:162-172` пишет `tracing_*`; `scripts/import-loadtest-to-db.sh:44-53` после основного импорта вызывает `scripts/import-lr6-monitoring.py` (он читает уже существующие `monitoring-*.json`, **тесты не перезапускаются**). Для уже сделанных 24 прогонов бэкфилл выполнен вручную (1792 строки).

### 7.3. Дашборд `loadtest-lr6` — переключатели

Определения переменных: `scripts/generate-lr6-dashboard.py:711-770`.

| Переключатель | Значения | Как работает в SQL |
|---|---|---|
| **Режим графиков** (`mode`) | `compare`, `detail`, `all` | `compare` — 4 варианта на одной оси, детали внизу по свежему прогону; `detail` — всё по выбранному `run`; `all` — все прогоны выборки, отдельный ряд на каждый `run_id` |
| **Сценарий** (`scenario`) | `*`, smoke, ramp, stress, soak, soak-10pct, soak-20pct | Ключ сценария `SCENARIO_KEY` (`generate-lr6-dashboard.py:31-36`) разводит `soak-errors` по `config.profile`, потому что в БД 10% и 20% — один `scenario` |
| **Конфигурация** (`variant`) | `*`, off-default, on-default, off-extended, on-extended | `VARIANT_KEY` (`:38-43`) выводится из `config->'lr6'->>'tracing_enabled'` и `logging_profile` |
| **Прогон** (`run`) | run_id | `RUN` (`:52-64`) — подзапрос с fallback на самый свежий прогон, поэтому пустой/устаревший `$run` не ломает панели |

**Важный технический нюанс:** переменные `mode`/`scenario`/`variant` сделаны `custom` с `text == value`. Причина: Grafana 11 при импорте из JSON иногда подставляет в SQL **текст** option вместо её значения; с разными `text`/`value` все SQL-фильтры (`'$scenario' = '*'`) переставали работать и панели показывали `No data`. Одинаковые строки делают подстановку однозначной.

**Ещё один нюанс:** `detail_scope()` (`generate-lr6-dashboard.py:432-434`) и `RUN_SET` (`:67-73`) убирают «No data»: в любом режиме каждая панель получает данные; меняется только источник (один прогон / свежий / все). Раньше условия `'$mode' = 'detail'` прямо в SQL отключали половину панелей.

### 7.4. Дашборд `loadtest-lr6` — панели по порядку

`build_panels()` — `generate-lr6-dashboard.py:598-694`.

| Панель | SQL/источник | Как читать |
|---|---|---|
| Текст «Как читать дашборд» | `:561-596` | Правила режимов и ссылки |
| 4 stat: прогонов в выборке / финальных / с трассировкой / медиана p95 | `COUNT_SQL`, `COUNT_FINAL_SQL`, `TRACE_COUNT_SQL`, `MEDIAN_P95_SQL` (`:267-330`) | Должно быть 29 / 24 / 15 / ~883 мс при `*` |
| «Все прогоны ЛР6» | `ALL_RUNS_TABLE_SQL` (`:206-239`) | 29 строк: сценарий, конфигурация, tracing, лог-профиль, CPU/RAM, RPS, p95, отказы/инъекции, CPU API, RAM API, спаны, CPU экспорта, выделено, мониторинг |
| «Матрица 6×4» | `MATRIX_SQL` (`:242-320`) | 24 строки + `ΔRPS/Δp95/ΔCPU/ΔRAM` к `off-default` того же сценария; длительности показываются только для своего сценария |
| CPU/RAM/RPS+p95 по конфигурациям | `COMPARE_CPU_SQL` (`:333`), `COMPARE_RAM_SQL`, `COMPARE_PERF_SQL` | 4 линии (варианты) на оси времени `started_at`; в `detail` остаётся одна точка выбранного прогона |
| Счётчики трассировки | `COMPARE_TRACE_SQL` (`:384-407`) | Спаны, CPU экспорта, выделено/записано MiB, `CPU мс/спан`, `байт/спан` — у `off-*` пусто/нули, это и есть сравнение |
| Ресурсы мониторинга | `COMPARE_MON_SQL` (`:409-429`) | CPU/RAM Prometheus, Grafana, exporter, benchmark-db по вариантам |
| VU/RPS, p50/p95/p99, ошибки, CPU/RAM, трассировка, мониторинг | `DETAIL_*` (`:432-520`) | Ряд на `run_id`; в `detail` — один прогон, в `all` — все сразу |
| Ступени ramp / фазы, операции, полный config | `DETAIL_PHASES_SQL`, `DETAIL_OPS_SQL`, `DETAIL_CONFIG_SQL` | Accessibility: ramp → 11 ступеней, stress → 3 фазы, config → ~41 ключ, включая `lr6.*` |

### 7.5. Дашборды ЛР4 — что добавлено

`scripts/generate-loadtest-dashboard.py`:

| Строки | Что |
|---|---|
| 576-690 | SQL новых панелей: `STRESS_PHASE_LATENCY_SQL` (p95/p99 по фазам), `STRESS_PHASE_RESOURCE_SQL`, `STRESS_RECOVERY_SQL`, `STRESS_PHASE_TABLE_SQL`, `SOAK_ERRORS_SQL`, `SOAK_RESOURCE_TREND_SQL`, `SOAK_INJECTED_SQL`, `SMOKE_LATENCY_SQL`, `SMOKE_PHASE_TABLE_SQL`, `LR6_CONFIG_SQL` |
| 1554-1611 | Блок панелей «Показательные графики сценария…» + таблица «Все параметры прогона (включая lr6.*)» |
| 1645 | Таймпикер по умолчанию `now-7d` (было `now-24h`) — иначе вчерашние прогоны ЛР6 пропадали из графиков |
| 113-118 | Обновлён текст методики |

**Рамп-панели не трогались:** из 63 исходных панелей изменена только текстовая (id 2); все реальные графики ramp остались побайтово теми же.

### 7.6. Как читать Graph'ы на практике

1. Откройте `/d/loadtest-lr6`, поставьте «Сценарий = soak-20pct», «Конфигурация = *».
2. В таблице «Матрица 6×4» сравните 4 строки: `ΔCPU/ΔRAM/ΔRPS/Δp95` показывает эффект трассировки и/logging относительно `off-default`.
3. В «Счётчиках трассировки» увидите, что у `on-*` 77–83 тыс. спанов и ~1.1–1.3 с CPU экспорта, у `off-*` — нули. Это прямое доказательство требования 2.
4. Поставьте «Режим графиков = detail», выберите `run = lr6-final-soak-20pct-on-extended` — все нижние графики переключатся на этот прогон; таблица config покажет `tracing_enabled=true`, `logging_profile=lr6-extended`.
5. Поставьте «all» — те же графики покажут все прогоны сценария сразу, каждый отдельным рядом. Это удобно для визуального сравнения стабильности.
6. Для «сырой» методики ЛР4 откройте `/d/loadtest-lr4-auth`, выберите «Тип прогона = stress» и `run = lr6-final-stress-on-default`: появятся фазы baseline/overload/recovery, время восстановления и CPU/RAM по фазам.

**Единственная панель, которая может легитимно показывать `No data`** — `LIVE: текущий прогон` на досках ЛР4, когда сейчас ничего не запущено.

### 7.7. Проверка дашбордов без браузера

```bash
cd vidayapi
python3 scripts/probe-lr6-dashboard.py compare '*' '*'
python3 scripts/probe-lr6-dashboard.py detail ramp '*' lr6-final-ramp-on-default
python3 scripts/probe-lr6-dashboard.py all stress '*'
python3 scripts/probe-grafana-panels.py lr6-final-stress-on-default stress auth
```

Скрипты подставляют переменные и гоняют **каждый** SQL через `/api/ds/query`. Ожидаемый результат: `20 заполненных панелей, 0 ошибок SQL` для ЛР6 и `проблемных панелей: 0` для ЛР4 (кроме live-панели).

---

## 8. CI/CD: что реально происходит

### 8.1. Workflow

`.github/workflows/ci.yml` (заголовок :1-25):

- Триггеры (:28-40): `push` в `main`, `master`, `test_lab_02` (только изменения в `vidayapi/**`, `viday/**`, workflow); `pull_request` по тем же путям; `workflow_dispatch`.
- Джоб `tracing-vidayapi` (:510-564) зависит от `build-vidayapi`, работает в `vidayapi`, использует образ `test-runner` из GHCR, тегированный SHA коммита.
- Шаг :540-547: `docker run ... "$TEST_RUNNER_IMAGE" lr6`.
- Шаг :548-555: JUnit-отчёт `dorny/test-reporter` (даже при падении).
- Шаг :556-564: `actions/upload-artifact` с именем **`vidayapi-lr6-tracing`**, путь `vidayapi/presentation/build/lr6/**`, `if: always()`, retention 14 дней, `if-no-files-found: error`.

**Практический нюанс для текущей ветки:** ветка `lab_06` **не входит** в список push-веток. Поэтому при простом `git push` в `lab_06` джоб не запустится автоматически — нужно открыть PR, запустить `workflow_dispatch` вручную или запустить локально `make lr6` / `bash docker/test-runner/pipeline.sh lr6`. Это не баг, а настройка триггеров.

### 8.2. Что внутри контейнера

`docker/test-runner/pipeline.sh:225-253` (`step_lr6`):

```bash
for mode in default extended; do
  for tracing in false true; do
    python3 scripts/lr6-measure-command.py --out resources-<mode>-<tracing>.json --label ... -- \
      env VIDAY_TRACING_ENABLED="$tracing" VIDAY_LR6_OUT_DIR=... \
          VIDAY_TRACING_FILE=... SPRING_PROFILES_ACTIVE="lr6-$mode" \
          $GRADLE :presentation:test --tests com.vidayapi.lr6.TracingOverheadTest --rerun-tasks
  done
done
python3 scripts/lr6-report.py --results-dir ... --out lr6-ci-report.json --markdown lr6-ci-report.md
```

4 прогона теста = 4 конфигурации. `lr6-measure-command.py:25-79` снимает CPU/RAM всего дерева процессов (`pid_stat`, `process_tree`, `snapshot`), чтобы замерить стоимость запуска теста в каждом режиме.

`$GRADLE` намеренно **не в кавычках** (`pipeline.sh:234-235`) — иначе `env` попытается запустить одну программу с именем `"./gradlew --no-daemon ..."` (этот баг был исправлён).

### 8.3. Почему данные трейсинга «доступны в CI/CD»

Тест генерирует NDJSON в `presentation/build/lr6/`, артефакт загружается даже при падении (`if: always()`). Это и есть требование 1. Дополнительно JUnit-отчёт публикуется в интерфейсе PR. Матрица же из 24 нагрузочных прогонов в CI не запускается (слишком долго) — она лежит в репозитории как отчёт; это честно описано в `docs/lr6-runbook.md` §2.

---

## 9. Git: состояние, что коммичено, что нет

### 9.1. Базовое состояние

```text
ветка:   lab_06
последний коммит: e2b2315 add lr6  (2026-12-05 19:14:25 +0300)
предыдущие: 9fe10dc add sender, bc8a502 captcha, c2cacac lab5 …
```

Коммит `e2b2315` — это «базовая ЛР6»: исходники трассировки/логирования, тест, скрипты matrицы, 24 каталога результатов, отчёты, CI-джоб, `presentation/build.gradle.kts`, схема БД с `tracing_*` и т.д. (265 файлов, ~611k строк в основном из-за JSON-отчётов).

### 9.2. Рабочее дерево сейчас (изменения, сделанные при доработке Grafana)

| Файл | Статус | Смысл |
|---|---|---|
| `vidayapi/scripts/generate-lr6-dashboard.py` | **untracked** | Генератор нового дашборда (805 строк) |
| `vidayapi/scripts/import-lr6-monitoring.py` | **untracked** | Импорт ресурсов мониторинга в БД (110 строк) |
| `vidayapi/scripts/probe-lr6-dashboard.py` | **untracked** | Проверка всех SQL-панелей через API (94 строки) |
| `vidayapi/docker/grafana/provisioning/dashboards/lr6.json` | **untracked** | Сгенерированный дашборд (1765 строк) |
| `vidayapi/scripts/generate-loadtest-dashboard.py` | modified | Новые панели + таймпикер 7 дней |
| `vidayapi/docker/grafana/provisioning/dashboards/loadtest-auth.json`, `loadtest-public.json` | modified | Сгенерированные доски ЛР4 (75 панелей вместо 63) |
| `vidayapi/docker/grafana/init/02_loadtest_schema.sql` | modified | Две таблицы `lt_lr6_monitoring_*` |
| `vidayapi/scripts/import-loadtest-to-db.sh` | modified | Автоимпорт мониторинга после прогона |
| `vidayapi/scripts/setup-grafana-dashboard.sh` | modified | Импорт 4-го дашборда |
| `vidayapi/Makefile` | modified | Цели `lr6-dashboard`, обновление `loadtest-dashboard`/`grafana-up` |
| `vidayapi/docs/lr4-grafana-guide.md`, `lr6-runbook.md`, `lr6.md` | modified | Документация по новым графикам |
| `task_lr6.txt`, `lr5.txt` (корень) | untracked | Ваши исходники; **не трогались** |

**Ничего не закоммичено consciously** — задача была «доработать графану», а не менять историю. Если нужно зафиксировать: `git add` перечисленных файлов (кроме `lr5.txt`/`task_lr6.txt`, если это ваши заметки) и `git commit -m "lr6: grafana dashboard for all 24 runs"`.

### 9.3. Политика .gitignore

`docs/lr6-results/.gitignore:1-8`: в git идут только компактные сводки; `preliminary/`, полный `*/traces.ndjson` (десятки МБ) и `*/extended.log` исключены. В каталоге каждого прогона лежит `traces-sample.ndjson` (20 строк) — достаточно, чтобы проверить формат.

---

## 10. Воспроизведение и диагностика

### 10.1. Полный сценарий с нуля

```bash
cd vidayapi
make grafana-up                  # поднять стенд и импортировать доски
make loadtest-dashboard          # перегенерировать ЛР4 + ЛР6 (если меняли генераторы)

# Проверка данных без перезапуска тестов
python3 scripts/probe-lr6-dashboard.py compare '*' '*'
python3 scripts/probe-grafana-panels.py lr6-final-ramp-on-default ramp auth

# Новый прогон (если нужен)
make lr6-scenario SCENARIO=soak TRACING=1 LOG_MODE=extended

# Вся матрица заново (долго)
make lr6-matrix

# Пересборка отчёта
python3 scripts/lr6-report.py --results-dir docs/lr6-results \
  --out docs/lr6-results/report.json --markdown docs/lr6-results/report.md
python3 scripts/lr6-doc-results.py --report docs/lr6-results/report.json --doc docs/lr6.md
```

### 10.2. Таблица диагностики

| Симптом | Причина / решение |
|---|---|
| В Grafana `No data` на всех SQL-панелях ЛР6 | Не импортированы данные или/`$scenario` подставился текстом. Перезапустите `make loadtest-dashboard`, проверьте `var-scenario=*` и переменные с `text == value`. |
| Панели пусты через сутки после прогона | Таймпикер 24 ч. На досках ЛР4 теперь по умолчанию 7 дней; на ЛР6 — 90 дней. Используйте «Весь архив». |
| `make lr6` падает «нужно указать команду после --» | Устаревший `lr6-measure-command.py`; сейчас argv режется по первому `--` (`lr6-measure-command.py:79-92`). |
| CI: `env: './gradlew --no-daemon ...': No such file` | `$GRADLE` был в кавычках; исправлено в `pipeline.sh:234-235`. |
| CI-отчёт пустой | Раньше генератор искал только каталоги с `metadata.json`; добавлена секция §0 из `resources-*.json` + `tracing-overhead-*.json`. |
| `traces-*.ndjson` не создаётся | `VIDAY_TRACING_ENABLED` должен быть строкой `true`, а не `1` (`@ConditionalOnProperty(havingValue="true")`). |
| `docker stats`-сэмплы пустые | Не поднят `make grafana-up` или `LT_MONITORING=0`. |
| Приложение не стартует с RAM 64/128 MiB | Spring Boot умирает по OOM; практический минимум 256 MiB, рекомендуется 512 MiB (`lr4-grafana-guide.md` §8). |

---

## 11. Что сознательно НЕ делалось

1. **Перезапуск тестов/прогонов** — все 24 прогона уже были в БД; были только перечитаны JSON и пересобраны дашборды.
2. **Jaeger/OTLP-коллектор** — NDJSON достаточно и работает в CI без сети; смена exporter — одна строка бина.
3. **Изменение рамп-панелей ЛР4** — по вашей просьбе; проверено сравнением JSON (63 исходные панели, изменилась только текстовая).
4. **Коммит** — изменения оставлены в рабочем дереве; история не переписывалась.

---

## Приложение А. Быстрый индекс файлов с номерами строк

| Файл | Ключевые строки |
|---|---|
| `task_lr6.txt` (корень) | 1-31 — задание и требования |
| `vidayapi/presentation/build.gradle.kts` | 32 — starter-opentelemetry |
| `vidayapi/presentation/src/main/kotlin/com/vidayapi/lr6/tracing/Lr6FileSpanExporter.kt` | 33-61, 63-89, 136-147, 167-220 |
| `.../Lr6TracingConfiguration.kt` | 20-27 |
| `.../Lr6PasswordEncoderTracingConfig.kt` | 19-47 |
| `.../Lr6TracingSupport.kt` | 22-48 |
| `.../lr6/logging/Lr6RequestLoggingFilter.kt` | 21-53 |
| `.../lr6/logging/Lr6LoggingProperties.kt` | 5-9 |
| `presentation/src/main/resources/application.yml` | 6-12, 83-86, 112-122, 137-138 |
| `presentation/src/main/resources/application-lr6-default.yml` | 1-21 |
| `presentation/src/main/resources/application-lr6-extended.yml` | 1-29 |
| `presentation/src/main/resources/application-lr4-quiet.yml` | 1-18 |
| `presentation/src/test/kotlin/com/vidayapi/lr6/TracingOverheadTest.kt` | 25-66, 86-137 |
| `.github/workflows/ci.yml` | 28-40, 510-564 |
| `docker/test-runner/pipeline.sh` | 225-253, 264-294 |
| `scripts/run-lr6-matrix.sh` | 26-40, 60-85 |
| `scripts/run-lr6-scenario.sh` | 22-33, 40-56, 69-95, 100-121 |
| `scripts/lr6-measure-command.py` | 25-79, 93-145 |
| `scripts/lr6-monitoring-sampler.py` | 46-92, 94-130 |
| `scripts/lr6-analyze-traces.py` | 19-94 |
| `scripts/lr6-report.py` | 19, 48-113, 136+ |
| `scripts/import-loadtest-to-db.py` | 162-172, 214-289 |
| `scripts/import-loadtest-to-db.sh` | 27-53 |
| `scripts/import-lr6-monitoring.py` | 36-110 |
| `scripts/generate-loadtest-dashboard.py` | 576-690, 1106-1615, 1645 |
| `scripts/generate-lr6-dashboard.py` | 31-73, 206-320, 333-520, 561-805 |
| `scripts/setup-grafana-dashboard.sh` | 72-91 |
| `scripts/probe-lr6-dashboard.py` | 22-94 |
| `scripts/probe-grafana-panels.py` | 56-88 |
| `docker/grafana/init/02_loadtest_schema.sql` | 176-206, 285-305 |
| `docker/loadtest/exporter/exporter.py` | 222-245 |
| `Makefile` | 240-291 |
| `docs/lr6-results/report.md` | 5-108 |
| `docs/lr6-results/tracing-overhead.json` | 1-28 |
| `docs/lr6-runbook.md` | 114-155 (§3/§3.1), 183-249 |
| `docs/lr4-grafana-guide.md` | 14-29, 59-123, §4.1 |
| `docs/lr6.md` | 17-34 (таблица соответствия), §5 |
