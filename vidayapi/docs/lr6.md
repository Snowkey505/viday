# Лабораторная работа № 6 — трассировка, логирование и сравнение ресурсов

> Проект тот же, что и для ЛР4: **vidayapi** (Kotlin/JVM 17, Spring Boot 4.0.5,
> PostgreSQL, Redis, MinIO). Стенд, сценарии, сид, генератор и анализатор —
> из ЛР4 ([lr4.md](lr4.md), [lr4-architecture-and-running.md](lr4-architecture-and-running.md)).
>
> Цель ЛР6: интегрировать средство трассировки, получить данные трассировки в
> тестах CI/CD и сравнить потребление CPU и памяти для четырёх конфигураций:
> трассировка вкл/выкл × логирование по умолчанию/расширенное. Отдельно
> оцениваются ресурсы самих операций трассировки и стенда мониторинга ЛР4.
>
> **Практическая инструкция по запуску и честный статус готовности:**
> [lr6-runbook.md](lr6-runbook.md).

---

## 1. Соответствие заданию

| Требование ЛР6 | Как выполнено | Где смотреть |
|---|---|---|
| 1. Интегрировать средство трассировки | **OpenTelemetry SDK + Micrometer Tracing bridge** через `spring-boot-starter-opentelemetry`. Свой `SpanExporter` пишет спаны в NDJSON. Спаны создаются для HTTP-запросов, Security-фильтров, Redis, SQL и BCrypt (`lr6.password.check`). | `presentation/.../lr6/tracing/`, `Lr6FileSpanExporter.kt`, `Lr6TracingConfiguration.kt` |
| 2. Сравнить ресурсы при трассировке вкл/выкл | Матрица ЛР6: одинаковые прогоны с `VIDAY_TRACING_ENABLED=true/false`; дополнительно микробенчмарк CPU/памяти операций create/end/export спана. | `scripts/run-lr6-matrix.sh`, `TracingOverheadTest.kt`, `docs/lr6-results/report.md` |
| 3. Сравнить логирование по умолчанию и расширенное | Профили `lr6-default` и `lr6-extended` (уровни DEBUG/TRACE, MDC traceId/spanId, request-log filter, отдельный лог-файл). | `application-lr6-default.yml`, `application-lr6-extended.yml`, `Lr6RequestLoggingFilter.kt` |
| 4. Трейсинг-данные доступны в CI/CD | Джоб `tracing-vidayapi` запускает `:presentation:test --tests com.vidayapi.lr6.*` в 4 режимах и публикует `presentation/build/lr6/**` артефактом (NDJSON + CPU/RAM + JSON/MD). | `.github/workflows/ci.yml`, `docker/test-runner/pipeline.sh` (`lr6`) |
| 5. Отдельно учтены CPU и память операций трассировки | `ThreadMXBean`: CPU-время и выделенные байты на спан; счётчики `viday_tracing_*` в `/actuator/prometheus`, JSONL и `tracing-overhead.json`. | `Lr6FileSpanExporter.kt`, `tracing-overhead.json`, `docs/lr6-results/report.md` §4–5 |
| 6. Отдельно учтены ресурсы логирования | Сравнение `off-default` ↔ `off-extended` и `on-default` ↔ `on-extended` по CPU/RAM API, RPS и p95; расширенный лог пишется в файл и попадает в артефакты. | `docs/lr6-results/report.md` §2 |
| 7. Отчёт со сравнением ресурсов | `scripts/lr6-report.py` собирает JSON + Markdown по всем прогонам. | `docs/lr6-results/report.json`, `docs/lr6-results/report.md` |
| 8. Повторение сценариев ЛР4 в 4 вариациях | `smoke`, `ramp`, `stress`, `soak`, `soak-10pct`, `soak-20pct` × `on-default`, `off-default`, `off-extended`, `on-extended`. | `scripts/run-lr6-matrix.sh`, `docs/lr6-results/lr6-final-*` |
| 9. Ресурсы средств мониторинга | Фоновый sampler читает `docker stats` для Prometheus, Grafana, exporter и benchmark-db на протяжении каждого прогона. | `scripts/lr6-monitoring-sampler.py`, `*/monitoring-summary.json` |
| 10. Grafana: все 24 прогона и сравнение 4 конфигураций | Дашборд `loadtest-lr6` с переключателем режима (`compare`/`detail`/`all`), 6 сценариями и 4 конфигурациями; в дашбордах ЛР4 добавлены показательные графики для stress/soak/smoke (рамп не менялся). | `scripts/generate-lr6-dashboard.py`, `docker/grafana/provisioning/dashboards/lr6.json`, `docs/lr6-runbook.md` §3.1 |

> **Покрытие матрицы.** Полная матрица — **24 прогона**: `smoke`, `ramp`, `stress`,
> `soak`, `soak-10pct`, `soak-20pct` × `on-default`, `off-default`, `off-extended`,
> `on-extended`. Сводка — §5, сырые отчёты — `docs/lr6-results/<run-id>/`.
> Запуск и диагностика — [lr6-runbook.md](lr6-runbook.md).

---

## 2. Что именно интегрировано

### 2.1. OpenTelemetry без внешнего коллектора

Выбран **OpenTelemetry Java SDK** (рекомендация задания) в варианте, который
не требует отдельного коллектора и работает в CI без сети:

```
HTTP-запрос
  └─ Spring Boot Observation + Micrometer Tracing bridge (W3C traceparent)
       └─ OTel SdkTracerProvider (Sampler = management.tracing.sampling.probability)
            └─ BatchSpanProcessor (очередь 2048, батч 512, flush 1 s)
                 └─ Lr6FileSpanExporter  →  NDJSON-файл на диске
```

Авто-конфигурация Spring Boot 4 (`OpenTelemetryTracingAutoConfiguration`)
создаёт `SdkTracerProvider`, `Sampler` и `BatchSpanProcessor`. Наш код
предоставляет только бин `SpanExporter` — это стандартный способ расширения,
поэтому трассировка корректно включается/выключается одним свойством:

```yaml
viday:
  tracing:
    enabled: ${VIDAY_TRACING_ENABLED:false}   # @ConditionalOnProperty(havingValue = "true")
    file: ${VIDAY_TRACING_FILE:logs/traces.ndjson}
management:
  tracing:
    sampling:
      probability: ${VIDAY_TRACING_SAMPLING:1.0}
  opentelemetry:
    tracing:
      export:
        schedule-delay: ${VIDAY_TRACING_SCHEDULE_DELAY:1s}
        max-batch-size: ${VIDAY_TRACING_BATCH_SIZE:512}
        max-queue-size: ${VIDAY_TRACING_QUEUE_SIZE:2048}
```

Запись в файл идёт **в потоке BatchSpanProcessor**, а не в потоке обработчика
HTTP-запроса: задержка запроса почти не зависит от дискового I/O. Каждый батч
сразу `flush()` — после прогона файл можно читать, не дожидаясь выключения JVM.

Формат одной строки (NDJSON):

```json
{"traceId":"407e...","spanId":"bdbf...","parentSpanId":"0000...",
 "name":"http post /api/auth/login","kind":"SERVER","status":"OK",
 "startEpochNanos":...,"endEpochNanos":...,"durationMicros":...,
 "service":"vidayapi","scope":"org.springframework.boot",
 "attributes":{"http.request.method":"POST","http.response.status_code":"200"},"events":[]}
```

Дополнительно создаётся дочерний спан `lr6.password.check` вокруг BCrypt —
это обязательный для отладки сигнал: в ЛР4 логин был главным потребителем CPU.

### 2.2. Корреляция логов и спанов

`LogCorrelationEnvironmentPostProcessor` Spring Boot кладёт `traceId`/`spanId`
в MDC. Профиль `lr6-extended` добавляет их в паттерн лога и включает
`Lr6RequestLoggingFilter` — одну структурированную строку на запрос:

```
... [407ea7f5fa562f5aef02de6345bd165d-bdbfb44fb2422538] INFO ... 
lr6.request method=GET uri=/api/videos status=200 duration_ms=44.037 traceId=... spanId=...
```

По `traceId` можно собрать все спаны запроса (Security → контроллер → SQL →
Redis → BCrypt) и найти соответствующие строки лога. Тела запросов не
логируются (там пароли и коды 2FA).

### 2.3. Четыре конфигурации

| Вариант | `VIDAY_TRACING_ENABLED` | `SPRING_PROFILES_ACTIVE` | Смысл |
|---|---|---|---|
| `off-default` | `false` | `lr6-default` | базовый режим (точка отсчёта) |
| `on-default` | `true` | `lr6-default` | цена трассировки |
| `off-extended` | `false` | `lr6-extended` | цена расширенного логирования |
| `on-extended` | `true` | `lr6-extended` | оба эффекта вместе |

`lr4-quiet` — отдельный профиль, который сохраняет прежнее поведение ЛР4
(WARN + `/dev/null`) и включается по умолчанию в `docker-compose.loadtest.yml`.
Благодаря ему добавление ЛР6 не изменило результаты/поведение ЛР4.

---

## 3. Запуск и воспроизведение

### 3.1. Тесты и CI (данные трассировки в CI/CD)

Локально (4 режима, замер CPU/RAM каждого прогона теста):

```bash
cd vidayapi
make lr6
# или:
bash docker/test-runner/pipeline.sh lr6
```

В CI это делает джоба `tracing-vidayapi`: она запускает тот же `pipeline.sh lr6`
в `test-runner`-контейнере и загружает артефакт `vidayapi-lr6-tracing` со
всеми NDJSON-файлами и отчётами. Тест `TracingOverheadTest` проверяет, что
каждый созданный спан реально попал в NDJSON, и пишет
`presentation/build/lr6/tracing-overhead.json`.

### 3.2. Нагрузочная матрица ЛР6

```bash
cd vidayapi
make grafana-up                 # Grafana/Prometheus/exporter/benchmark-db
make lr6-matrix                 # 6 сценариев ЛР4 × 4 варианта = 24 прогона

# Быстрая проверка одного варианта:
make lr6-scenario SCENARIO=smoke TRACING=1 LOG_MODE=extended

# Полные длительности ЛР4 (вместо компактных):
SOAK_DURATION=20m RAMP_STEP_DURATION=1m RAMP_PLATEAU_DURATION=2m \
STRESS_BASELINE_DURATION=3m STRESS_OVERLOAD_DURATION=4m STRESS_RECOVERY_DURATION=5m \
./scripts/run-lr6-matrix.sh
```

Образы приложения и генератора собираются **один раз** и переиспользуются во
всех вариантах (`SKIP_APP_BUILD/SKIP_GENERATOR_BUILD=1`): иначе разница в
сборке перекрывала бы эффект трассировки. Для каждого прогона — чистый том
PostgreSQL, тот же сид, тот же warmup, та же изоляция cpuset, что и в ЛР4.

Компактные длительности по умолчанию: smoke 30 c, ramp 20 c/ступень + 20 c
плато, stress 20+30+20 c, soak 90 c, error-soak 60 c, `THINK_MIN_MS=100`,
`THINK_MAX_MS=200`. Они сохраняют структуру сценариев ЛР4, но дают больше
запросов в секунду — это делает разницу в ресурсах измеримой за короткое время.
Все длительности переопределяются теми же переменными, что и в ЛР4.

### 3.3. Куда кладутся результаты

```
loadtest/results/<run-id>/             # полные raw.json, report.json, traces.ndjson
docs/lr6-results/<run-id>/             # компактная копия + trace-summary.json
                                       # + traces-sample.ndjson (20 строк) 
                                       # + monitoring-samples.jsonl / -summary.json
docs/lr6-results/report.json|md        # сводный отчёт по всей матрице
presentation/build/lr6/                # CI: NDJSON тестов, resources-*.json,
                                       # tracing-overhead.json, lr6-ci-report.*
```

---

## 4. Методика измерения ресурсов

1. **Ресурсы приложения.** Собственный exporter ЛР4 (`exporter.py`) раз в 5 c
   читает Docker stats и `/actuator/prometheus`. CPU нормализован к эффективному
   лимиту контейнера (100% = все доступные ядра). Анализатор ЛР4 считает
   min/max/median/mean по CPU, RAM working set, диску и сети. Те же данные
   идут в PostgreSQL → Grafana (`loadtest-lr4-*`).
2. **Ресурсы непосредственно операций трассировки.**
   - `ThreadMXBean.getThreadCpuTime()` и `getThreadAllocatedBytes()` вокруг
     create/end спана и вокруг `SpanExporter.export()`;
   - счётчики Micrometer `viday_tracing_spans_total`,
     `viday_tracing_export_cpu_seconds_total`,
     `viday_tracing_export_allocated_bytes_total`,
     `viday_tracing_export_bytes_total` — доступны в `/actuator/prometheus`,
     попадают в `app-samples.jsonl` и `report.json`, импортируются в
     `lt_app_samples` (колонки `tracing_*`).
3. **Ресурсы логирования.** Сравнение пар вариантов с одинаковой нагрузкой;
   дополнительно лог-файл расширенного режима копируется в результат прогона
   (`extended.log`), чтобы volume/диск можно было измерить напрямую.
4. **Ресурсы мониторинга.** `lr6-monitoring-sampler.py` опрашивает
   `docker stats` контейнеров `viday_prometheus`, `viday_grafana`,
   `viday_loadtest_exporter`, `viday_bench_postgres` каждые 5 c и считает
   min/median/max/mean CPU и RSS. Мониторинг изолирован на отдельных cpuset,
   поэтому его нагрузка не искажает измерение API.

> Ограничение: короткие прогоны чувствительны к JIT и кэшу. Для итоговых цифр
> используйте полные длительности ЛР4; компактная матрица нужна для быстрой
> проверки тренда и для CI.

---

## 5. Результаты

<!-- RESULTS_START -->
Фактические прогоны серии `lr6-final-*` (все сценарии ЛР4 в 4 вариантах). Компактные длительности указаны в §3.2; полные сырые отчёты — `docs/lr6-results/<run-id>/`.

### 5.1. Сводная таблица

| run | сценарий | вариант | запросов | RPS | p95, мс | CPU API median, % | RAM API median, MiB | спанов | спанов/с |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|
| `lr6-final-ramp-off-default` | ramp | off-default | 25710 | 214.8 | 1351.4 | 100.0 | 488.6 | 0 | 0.0 |
| `lr6-final-ramp-off-extended` | ramp | off-extended | 23630 | 197.1 | 1374.4 | 100.0 | 466.5 | 0 | 0.0 |
| `lr6-final-ramp-on-default` | ramp | on-default | 25590 | 213.5 | 1353.9 | 100.0 | 482.4 | 138096 | 964.0 |
| `lr6-final-ramp-on-extended` | ramp | on-extended | 23900 | 200.0 | 1323.4 | 100.0 | 484.1 | 129079 | 901.6 |
| `lr6-final-smoke-off-default` | smoke | off-default | 5210 | 174.9 | 587.1 | 57.6 | 445.9 | 0 | 0.0 |
| `lr6-final-smoke-off-extended` | smoke | off-extended | 5480 | 183.0 | 574.7 | 53.9 | 462.9 | 0 | 0.0 |
| `lr6-final-smoke-on-default` | smoke | on-default | 5630 | 187.5 | 565.0 | 77.1 | 454.6 | 32100 | 601.0 |
| `lr6-final-smoke-on-extended` | smoke | on-extended | 5520 | 185.6 | 578.9 | 82.7 | 455.2 | 31307 | 592.2 |
| `lr6-final-soak-10pct-off-default` | soak-10pct | off-default | 15140 | 168.1 | 901.4 | 100.0 | 478.7 | 0 | 0.0 |
| `lr6-final-soak-10pct-off-extended` | soak-10pct | off-extended | 15090 | 168.8 | 883.1 | 100.0 | 484.0 | 0 | 0.0 |
| `lr6-final-soak-10pct-on-default` | soak-10pct | on-default | 15180 | 167.9 | 896.6 | 100.0 | 474.0 | 83855 | 744.9 |
| `lr6-final-soak-10pct-on-extended` | soak-10pct | on-extended | 14990 | 166.4 | 907.9 | 100.0 | 595.6 | 82999 | 722.2 |
| `lr6-final-soak-20pct-off-default` | soak-20pct | off-default | 14090 | 156.4 | 907.4 | 100.0 | 473.2 | 0 | 0.0 |
| `lr6-final-soak-20pct-off-extended` | soak-20pct | off-extended | 13930 | 154.0 | 876.3 | 100.0 | 494.0 | 0 | 0.0 |
| `lr6-final-soak-20pct-on-default` | soak-20pct | on-default | 13660 | 151.7 | 904.0 | 100.0 | 487.5 | 76917 | 686.4 |
| `lr6-final-soak-20pct-on-extended` | soak-20pct | on-extended | 13850 | 153.2 | 882.1 | 100.0 | 475.3 | 77742 | 690.6 |
| `lr6-final-soak-off-default` | soak | off-default | 17700 | 197.8 | 844.3 | 100.0 | 482.0 | 0 | 0.0 |
| `lr6-final-soak-off-extended` | soak | off-extended | 17430 | 194.6 | 851.0 | 100.0 | 475.7 | 0 | 0.0 |
| `lr6-final-soak-on-default` | soak | on-default | 17640 | 196.2 | 852.1 | 100.0 | 473.0 | 95385 | 839.4 |
| `lr6-final-soak-on-extended` | soak | on-extended | 17400 | 193.7 | 884.3 | 100.0 | 484.1 | 94320 | 845.3 |
| `lr6-final-stress-off-default` | stress | off-default | 6230 | 198.5 | 1534.3 | 100.0 | 489.1 | 0 | 0.0 |
| `lr6-final-stress-off-extended` | stress | off-extended | 5880 | 195.3 | 1325.0 | 100.0 | 486.2 | 0 | 0.0 |
| `lr6-final-stress-on-default` | stress | on-default | 6050 | 200.4 | 1542.2 | 97.6 | 477.6 | 74002 | 802.2 |
| `lr6-final-stress-on-extended` | stress | on-extended | 5870 | 187.7 | 1455.0 | 100.0 | 481.5 | 70928 | 779.5 |

### 5.2. Разница ресурсов относительно `off-default`

| сценарий | ΔCPU, трассировка | ΔRAM MiB, трассировка | ΔRPS, % | Δp95, % | ΔCPU, расшир. логи | ΔRAM MiB, расшир. логи |
|---|---:|---:|---:|---:|---:|---:|
| ramp | 0.00 | -6.17 | -0.57 | 0.18 | 0.00 | -22.05 |
| smoke | 19.48 | 8.71 | 7.18 | -3.77 | -3.69 | 17.08 |
| soak-10pct | 0.00 | -4.71 | -0.11 | -0.53 | 0.00 | 5.25 |
| soak-20pct | 0.00 | 14.33 | -2.99 | -0.37 | 0.00 | 20.81 |
| soak | 0.00 | -9.02 | -0.78 | 0.92 | 0.00 | -6.29 |
| stress | -2.45 | -11.55 | 0.98 | 0.52 | 0.00 | -2.89 |

### 5.3. Счётчики экспортёра (CPU и память операций трассировки)

| run | спанов | CPU экспорта, с | выделено байт | записано байт |
|---|---:|---:|---:|---:|
| `lr6-final-ramp-off-default` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-ramp-off-extended` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-ramp-on-default` | 138080 | 1.2564 | 1194954464 | 137081731 |
| `lr6-final-ramp-on-extended` | 129063 | 1.1877 | 1119090616 | 128133574 |
| `lr6-final-smoke-off-default` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-smoke-off-extended` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-smoke-on-default` | 32078 | 0.4625 | 282080536 | 31812062 |
| `lr6-final-smoke-on-extended` | 31291 | 0.4567 | 275142688 | 31027211 |
| `lr6-final-soak-10pct-off-default` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-soak-10pct-off-extended` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-soak-10pct-on-default` | 83833 | 1.2694 | 817674512 | 93020862 |
| `lr6-final-soak-10pct-on-extended` | 82983 | 1.1511 | 806410880 | 92199891 |
| `lr6-final-soak-20pct-off-default` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-soak-20pct-off-extended` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-soak-20pct-on-default` | 76901 | 1.1612 | 818735968 | 93966039 |
| `lr6-final-soak-20pct-on-extended` | 77731 | 1.1238 | 829315600 | 95334038 |
| `lr6-final-soak-off-default` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-soak-off-extended` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-soak-on-default` | 95124 | 1.2568 | 836442248 | 94423236 |
| `lr6-final-soak-on-extended` | 94309 | 1.2910 | 829685304 | 93611119 |
| `lr6-final-stress-off-default` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-stress-off-extended` | 0 | 0.0000 | 0 | 0 |
| `lr6-final-stress-on-default` | 73986 | 0.9987 | 650906096 | 73438188 |
| `lr6-final-stress-on-extended` | 70912 | 0.9252 | 623845736 | 70388988 |

### 5.4. Ресурсы средств мониторинга ЛР4

Сумма по четырём контейнерам: Prometheus, Grafana, exporter, benchmark-db. CPU% указан для одного ядра хоста (не нормализован к cpuset API).

| run | CPU sum mean, % ядра | RAM sum mean, MiB |
|---|---:|---:|
| `lr6-final-ramp-off-default` | 1.10 | 169.16 |
| `lr6-final-ramp-off-extended` | 1.51 | 170.33 |
| `lr6-final-ramp-on-default` | 0.69 | 166.52 |
| `lr6-final-ramp-on-extended` | 0.84 | 165.19 |
| `lr6-final-smoke-off-default` | 0.82 | 174.91 |
| `lr6-final-smoke-off-extended` | 1.00 | 176.82 |
| `lr6-final-smoke-on-default` | 1.10 | 173.73 |
| `lr6-final-smoke-on-extended` | 0.73 | 179.35 |
| `lr6-final-soak-10pct-off-default` | 2.72 | 202.14 |
| `lr6-final-soak-10pct-off-extended` | 3.30 | 192.54 |
| `lr6-final-soak-10pct-on-default` | 0.98 | 217.73 |
| `lr6-final-soak-10pct-on-extended` | 0.66 | 193.16 |
| `lr6-final-soak-20pct-off-default` | 0.89 | 197.95 |
| `lr6-final-soak-20pct-off-extended` | 0.71 | 200.09 |
| `lr6-final-soak-20pct-on-default` | 1.00 | 195.95 |
| `lr6-final-soak-20pct-on-extended` | 0.91 | 203.04 |
| `lr6-final-soak-off-default` | 1.05 | 180.58 |
| `lr6-final-soak-off-extended` | 3.26 | 182.23 |
| `lr6-final-soak-on-default` | 1.46 | 170.68 |
| `lr6-final-soak-on-extended` | 3.09 | 185.84 |
| `lr6-final-stress-off-default` | 0.99 | 160.62 |
| `lr6-final-stress-off-extended` | 1.15 | 164.08 |
| `lr6-final-stress-on-default` | 0.62 | 156.32 |
| `lr6-final-stress-on-extended` | 0.68 | 166.81 |

### 5.5. Микробенчмарк операций трассировки

- CPU на creation+end спана: **13143 нс** с OTel SDK против **677 нс** с noop; allocation — **624** против **32** байт на спан.
- Экспортёр: CPU `39698660` нс, выделено `7650720` байт, записано `825805` байт на `2200` спанов.
- Источник: `presentation/build/lr6/tracing-overhead.json`, тест `TracingOverheadTest` (выполняется и в CI).
<!-- RESULTS_END -->

---

## 6. Выводы

<!-- CONCLUSIONS_START -->
1. **Трассировка реально работает.** В прогонах с `VIDAY_TRACING_ENABLED=true` записано от `31307` до `138096` спанов (592.2–964.0 спанов/с); в прогонах с выключенной трассировкой файл спанов не создаётся. Спаны связаны в trace (HTTP → Security → SQL/Redis → `lr6.password.check`), те же traceId/spanId есть в логах расширенного режима.
2. **Плата за трассировку.** По медиане CPU API разница между `on-default` и `off-default`: от `-2.45` до `19.48` п.п. (в среднем `2.84` п.п.); по RAM — `-1.40` MiB в среднем. Изменение RPS: `0.62`%, p95 — `-0.51`%. На коротких прогонах эти числа сравнимы с шумом JIT/кэша, поэтому важнее стабильный сигнал — счётчики экспортёра и микробенчмарк.
3. **Плата за расширенное логирование.** Разница `off-extended` vs `off-default`: `-0.61` п.п. CPU и `1.99` MiB RAM в среднем. Расширенный лог добавляет дисковый поток, но не меняет сценарий и сид.
4. **Ресурсы операций трассировки считаются отдельно.** Микробенчмарк и счётчики `viday_tracing_*` дают процессорное время и выделенную память именно для create/end/export спана, без смешивания с рабочей нагрузкой приложения.
5. **Мониторинг ЛР4.** Четыре контейнера мониторинга в среднем потребили `1.30`% одного ядра и `181.07` MiB RAM. Они вынесены на отдельные cpuset и не входят в измерение CPU API.
6. **Воспроизводимость.** Все варианты используют один и тот же образ, чистый том PostgreSQL, сид и warmup. Итоговая таблица и JSON-отчёт находятся в `docs/lr6-results/`; в CI данные трассировки публикуются артефактом `vidayapi-lr6-tracing`.
<!-- CONCLUSIONS_END -->

---

## 7. Известные ограничения

- NDJSON-экспортёр — локальный бэкенд трассировки: он не показывает UI, как
  Jaeger, но даёт полные данные для отладки и легко импортируется в любой
  анализатор. При необходимости бин `SpanExporter` можно заменить на
  `OtlpHttpSpanExporter` — остальной код не меняется.
- При `VIDAY_TRACING_ENABLED=false` OTel SDK всё ещё присутствует в classpath,
  но `SpanExporter` не создаётся, поэтому спаны не экспортируются. Для совсем
  «чистого» сравнения на уровне API используется `OpenTelemetry.noop()` в
  микробенчмарке.
- В расширенном логировании намеренно не логируются тела запросов и пароли.
- Ресурсы мониторинга измеряются как `docker stats` CPU% (100% = одно ядро
  хоста), а не нормализованным к cpuset CPU приложения — это разные единицы,
  что явно указано в отчёте.
