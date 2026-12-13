# ЛР6: трассировка и логирование «на пальцах» — что именно происходит

> **Историческое описание v1.** Команды, числа и описание CI ниже относятся к старой серии, не к исправленной методике. Актуальные настройки и запуск: [lr6-runbook.md](lr6-runbook.md), отчёт: [lr6.md](lr6.md).

> Документ отвечает на конкретные вопросы:
> **что такое трассировка**, **что такое спан**, **что именно трассируется в этом
> проекте**, **какая информация пишется в логах в разных режимах** и **что именно
> тестируется в CI**.
> Для общей карты лабораторной работы см. [lr6-complete-guide.md](lr6-complete-guide.md),
> для методологии — [lr6.md](lr6.md), для команд — [lr6-runbook.md](lr6-runbook.md).

---

## 1. Что такое трассировка за 5 минут

Представьте один HTTP-запрос к API. Он проходит через фильтры безопасности, контроллер,
какие-то обращения к Redis/БД, проверку пароля BCrypt и отдаёт ответ. Если просто
смотреть логи, то в них будет много строк от разных потоков, и непонятно, какая
строка к какому запросу относится и где именно ушло время.

**Трассировка (distributed tracing)** — это способ собрать все шаги одного запроса
в единую картину — **trace**. Каждый шаг называется **span** (спан).

| Термин | Что это | Аналогия |
|---|---|---|
| **Trace** | Один сквозной запрос (все его шаги) | Один заказ в ресторане |
| **Span** | Одна операция внутри trace: имя, начало, конец, статус, атрибуты | Одно блюдо/шаг preparation |
| **traceId** | 128-битный ID всего trace, одинаков у всех его спанов | Номер заказа |
| **spanId** | 64-битный ID конкретного спана | Номер шага |
| **parentSpanId** | Указатель на родительский спан; у корня — `0000...` | Кто «заказал» этот шаг |
| **Sampler** | Решение: записывать trace или нет | Снимать ли этот заказ на камеру |
| **Processor** | Что делать с готовыми спанами (пакетами, асинхронно) | Куда нести записанное |
| **Exporter** | Куда именно записать: Jaeger/OTLP/файл | Полка с плёнкой |

Спаны образуют **дерево**. В этом проекте, например:

```text
http post /api/auth/login  (SERVER, корневой)
 ├─ security filterchain before (INTERNAL)
 ├─ secured request              (INTERNAL)
 │   └─ authorize request         (INTERNAL)
 ├─ get                          (CLIENT, Redis)
 └─ lr6.password.check           (INTERNAL, BCrypt)   ← добавлен специально для ЛР6
```

Зачем это нужно в ЛР6: задание требует «инструмент трассировки для сбора информации,
необходимой для отладки». По `traceId` можно собрать все спаны запроса и найти
соответствующие строки лога; по `durationMicros` спана — понять, что именно было
дорого (например, BCrypt против SQL).

### 1.1. Что такое W3C traceparent

`traceparent` — стандартный HTTP-заголовок вида
`00-<traceId>-<spanId>-01`. Он передаёт контекст между сервисами, чтобы дочерний
сервис продолжил тот же trace. Здесь используется `W3CTraceContextPropagator`
(`Lr6TracingSupport.kt:41`), но сеть в стенде в основном внутри одного процесса —
главным образом важен не сам заголовок, а correlation с логами через MDC.

### 1.2. Почему трассировка «бесплатная» не бывает

Каждый созданный и закрытый спан — это объект, время (`System.nanoTime`), запись
атрибутов, очередь `BatchSpanProcessor`, сериализация в JSON и запись на диск.
Поэтому ЛР6 отдельно измеряет:

- CPU-время и выделенные байты **непосредственно операции экспорта** (`ThreadMXBean`);
- CPU/RAM всего прогона целиком (docker stats + Actuator);
- и сравнивает 4 конфигурации (трассировка вкл/выкл × логирование default/extended).

---

## 2. Что именно трассируется в этом проекте

### 2.1. Как подключено

- `presentation/build.gradle.kts:32` — `spring-boot-starter-opentelemetry` (OTel SDK + Micrometer bridge).
- `application.yml:6-12` — `viday.tracing.enabled=${VIDAY_TRACING_ENABLED:false}` и путь к файлу.
- `application.yml:112-122` — `sampling.probability=1.0`, batch 512, queue 2048, flush 1 s.
- `Lr6TracingConfiguration.kt:20-27` — `@ConditionalOnProperty(... havingValue="true")` создаёт бин `SpanExporter`.
- Spring Boot сам создаёт HTTP/Security/Redis-наблюдения; наш код добавляет один ручной спан вокруг BCrypt.

### 2.2. Реальные данные: какие спаны есть

Фактическая сводка по прогону `lr6-final-ramp-on-default`
(`docs/lr6-results/lr6-final-ramp-on-default/trace-summary.json`):

| Показатель | Значение |
|---|---|
| всего спанов | 138 096 |
| уникальных trace | 26 035 |
| корневых / дочерних спанов | 26 035 / 112 061 |
| OK / UNSET | 106 725 / 31 371 |
| p50 / p95 / p99 длительности | 4.6 мс / 453 мс / 2 149 мс |
| максимум | 4 050 мс |
| spilled в файл | 137 097 463 байт за 143 с (~964 спанов/с) |

Топ имён спанов (из того же файла):

| Имя спана | kind | Что это | Почему важно |
|---|---|---|---|
| `http post /api/auth/login`, `http get /api/videos`, … | SERVER | HTTP-запрос целиком (шаблон URL, не конкретный ID) | Корневой спан: время ответа всего запроса |
| `security filterchain before` / `after` | INTERNAL | Проход цепочки Security-фильтров | Показывает долю времени до контроллера |
| `secured request`, `authorize request` | INTERNAL | Авторизация решения Security | Почти на каждый запрос (26 032 штуки) |
| `get`, `set`, `hello`, `client` | CLIENT | Обращения к Redis (`db.system=redis`) | Показывает время кэша/сессии |
| `lr6.password.check` | INTERNAL | Наш дочерний спан вокруг `PasswordEncoder.matches()` (BCrypt) | Самая дорогая операция логина; добавлен специально в ЛР6 |

**Важная честность:** в [lr6.md](lr6.md) §2.1 указано, что спаны создаются также для SQL.
В **фактически записанных** NDJSON-файлах спанов с `db.system=postgresql` нет —
все `db.system` — `redis` (проверено по полному `traces.ndjson` прогона ramp-on-default).
Поэтому в этом документе перечислены реально наблюдаемые спаны. Причины, почему SQL
не попал: авто-инструментация JDBC в текущей конфигурации Boot 4 не создаётISP спанов
(нужно было бы явно включить observation для `JdbcTemplate`/ dataSource). Это не
ломает задание, но означает, что «разбор SQL по спанам» сейчас недоступен —
для SQL остаются DEBUG/TRACE-строки расширенного логирования.

### 2.3. Одна строка NDJSON — разбор по полям

Пример (из `docs/lr6-results/lr6-final-ramp-on-default/traces-sample.ndjson`):

```json
{"traceId":"3385c2793e74eda914298c1f4cf3954a",
 "spanId":"ccb56714ac13cba1",
 "parentSpanId":"0000000000000000",
 "name":"hello","kind":"CLIENT","status":"OK",
 "startEpochNanos":1796478937124166469,
 "endEpochNanos":1796478937210977562,
 "durationMicros":86811,
 "service":"vidayapi","scope":"org.springframework.boot",
 "attributes":{"db.operation":"HELLO","db.system":"redis","net.sock.peer.addr":"redis-lt", ...},
 "events":[]}
```

| Поле | Значение в примере | Как читать |
|---|---|---|
| `traceId` | `3385c2...` | Один на весь запрос; по нему ищем строки лога |
| `spanId` | `ccb56...` | Этот конкретный шаг |
| `parentSpanId` | `0000...` | Корневой спан (родителя нет) |
| `name` | `hello` | Операция Redis HELLO |
| `kind` | `CLIENT` | Исходящий вызов (в отличие от `SERVER` — входящий HTTP) |
| `status` | `OK` | Успех; `UNSET` — статус явно не выставлялся |
| `start/endEpochNanos` | Unix-наносекунды | Точное время начала/конца |
| `durationMicros` | 86 811 мкс = 86.8 мс | Время операции |
| `service` / `scope` | `vidayapi` / `org.springframework.boot` | Кто создал и из какого instrumentation |
| `attributes` | `db.system=redis`, адрес и порт | Контекст: безопасно, без паролей |
| `events` | `[]` | Дополнительные события (исключения и т.п.) |

### 2.4. Как посмотреть свои спаны

```bash
cd vidayapi
# 20 строк компактного sample, которые лежат в git
head -5 docs/lr6-results/lr6-final-ramp-on-default/traces-sample.ndjson | jq .

# имена спанов и их число по полному файлу (он в loadtest/results, gitignored)
jq -r '.name' loadtest/results/lr6-final-ramp-on-default/traces.ndjson | sort | uniq -c | sort -rn

# найти все спаны одного traceId
TRACE=22b22269e5c6ff4e43f91d206baf1c6b
grep "$TRACE" loadtest/results/lr6-final-ramp-on-default/traces.ndjson | jq -c '{name,spanId,parentSpanId,durationMicros}'

# сводка, которую генерирует scripts/lr6-analyze-traces.py
python3 scripts/lr6-analyze-traces.py \
  --input loadtest/results/lr6-final-ramp-on-default/traces.ndjson \
  --out /tmp/summary.json && python3 -m json.tool /tmp/summary.json | head -60
```

---

## 3. Чем отличаются логи: default vs extended

### 3.1. Default (`lr6-default`)

Файл `application-lr6-default.yml`:

- `viday.logging.extended: false` → фильтр `Lr6RequestLoggingFilter` **не создаётся**;
- уровни: `root: INFO`, `com.vidayapi: INFO`, `org.springframework/org.apache/org.hibernate/redis: WARN`;
- паттерн **без** `traceId/spanId`:
  `%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n`;
- файл: `logs/viday-lr6-default.log` (в нагрузочном стенде перенаправляется в `/dev/null`, чтобы диск не портил замер).

То есть в логе только обычные INFO-сообщения приложения, без построчной информации о каждом запросе и без корреляции.

### 3.2. Extended (`lr6-extended`)

Файл `application-lr6-extended.yml`:

- `viday.logging.extended: true` → создаётся `Lr6RequestLoggingFilter` (`Lr6RequestLoggingFilter.kt:47-53`);
- уровни: `com.vidayapi: DEBUG`, `org.springframework.web* / security / jdbc / redis / cache: DEBUG`, `org.hibernate.SQL: DEBUG`, `org.hibernate.type.descriptor.sql.BasicBinder: TRACE`;
- паттерн **с MDC** (строки 26-27):
  `%d{...} [%thread] [%X{traceId:-}-%X{spanId:-}] %-5level ...`;
- файл: `logs/viday-lr6-extended.log`, копируется в результат как `extended.log` (6.9 МБ для ramp-on-extended).

### 3.3. Что именно пишется в extended-логе — реальные строки

Строка на каждый запрос от нашего фильтра (`Lr6RequestLoggingFilter.kt:38-42`):

```text
2026-12-05 14:05:58.160 [http-nio-8080-exec-78] [3daa2eb747b851464919c014e606546c-a9f023b2b43cdf1e] INFO  c.v.l.l.Lr6RequestLoggingFilter - lr6.request method=POST uri=/api/users/16/follow status=200 duration_ms=103.870 traceId=3daa2eb747b851464919c014e606546c spanId=a9f023b2b43cdf1e
```

Разбор:

| Часть | Что даёт |
|---|---|
| `3daa2eb7...-a9f023b2...` в квадратных скобках | MDC-корреляция из паттерна: traceId и spanId в **каждой** строке расширенного лога |
| `method=POST uri=/api/users/16/follow` | Метод и шаблон/путь запроса |
| `status=200` | HTTP-статус ответа |
| `duration_ms=103.870` | Время запроса, посчитанное в `finally` — пишется даже при исключении |
| `traceId=... spanId=...` | Дублирование тех же ID прямо в сообщении, чтобы не искать по паттерну |

Строки инфраструктуры (тоже только в extended):

```text
2026-12-05 14:05:58.160 [...] [1adc3e1a...] DEBUG o.s.jdbc.core.JdbcTemplate - Executing prepared SQL statement [SELECT u.*, r.name as role_name FROM viday."user" u ... WHERE u.username = ?]
```

То есть extended дополнительно пишет: SQL-запросы, levels DEBUG по Security/Web/Redis, TRACE-биндинги параметров. Именно поэтому он дороже по CPU и диску — это и сравнивает ЛР6.

### 3.4. Что НЕ пишется ни в одном режиме

- Тела запросов/ответов: `spring.mvc.log-request-details: false` (`application.yml:83-86`) и `RequestResponseBodyMethodProcessor: WARN` (`application.yml:137-138`, `application-lr6-extended.yml:23-24`). Там были бы пароли и одноразовые коды 2FA.
- Пароль и хеш в атрибуты спана `lr6.password.check` не кладутся (`Lr6PasswordEncoderTracingConfig.kt:31-44`): только `password.operation=matches` и `password.matched=true/false`.
- `lr4-quiet` (профиль по умолчанию стенда) пишет WARN в `/dev/null` — чтобы ЛР4 не изменилась после добавления ЛР6.

### 3.5. Как связать лог и трассировку

1. В extension-логе найдите строку `lr6.request` с нужным `traceId`.
2. В NDJSON найдите все спаны с этим `traceId`.
3. Сравните `duration_ms` строки лога с `durationMicros` корневого `http ...` спана.
4. Внутри trace посмотрите дочерние спаны: если `lr6.password.check` занимает больше всего — тормозит BCrypt, если `get`/`set` — Redis, если `security filterchain before` — фильтры.

---

## 4. Что именно тестируется в CI

### 4.1. Где

- `.github/workflows/ci.yml:510-564` — джоб `tracing-vidayapi`.
- `docker/test-runner/pipeline.sh:225-253` — функция `step_lr6`.
- `presentation/src/test/kotlin/com/vidayapi/lr6/TracingOverheadTest.kt` — сам тест.

### 4.2. Что запускается

`step_lr6` делает 4 вызова Gradle в контейнере `test-runner`:

| `#` | `VIDAY_TRACING_ENABLED` | `SPRING_PROFILES_ACTIVE` | Что проверяем |
|---|---|---|---|
| 1 | `false` | `lr6-default` | базовый режим, нет спанов |
| 2 | `true` | `lr6-default` | только трассировка |
| 3 | `false` | `lr6-extended` | только расширенное логирование |
| 4 | `true` | `lr6-extended` | оба эффекта |

Для каждого вызова `lr6-measure-command.py` замеряет CPU/RAM **всего дерева процессов** (`pid_stat`, `process_tree`, `snapshot` — строки 25-79) и пишет `resources-<mode>-<tracing>.json`.

### 4.3. Что внутри теста (конкретные проверки)

`TracingOverheadTest.kt`:

| Строки | Проверка / действие |
|---|---|
| 25-26 | `@Test fun 'spans are exported to NDJSON and overhead is measured separately'` |
| 30 | Путь вывода: `presentation/build/lr6/tracing-overhead.json` |
| 49 | `assertEquals(warmup + iterations, lines.size)` — **каждый** созданный спан обязан попасть в NDJSON (2200 = 200 warmup + 2000 итераций) |
| 50 | `assertTrue(lines.first().contains("\"traceId\":\""))` — формат W3C traceId на месте |
| 51 | `assertTrue(lines.first().contains("lr6.benchmark.span"))` — имя спана сохраняется |
| 65-66 | CPU экспортёра учитывается отдельно, у ON и OFF есть свои замеры |
| 69-78 | `createSpans()` — создаёт спаны через `OpenTelemetry.noop()` и через реальный SDK |
| 86-98 | `measure()` — замер CPU/RAM/стенного времени операции |
| 99-137 | Сборка JSON-отчёта с полями `tracing_on`, `tracing_off_noop`, `exporter`, `units`, `measured_with` |

### 4.4. Какие цифры получаются

`docs/lr6-results/tracing-overhead.json` (локальный прогон тех же 4 режимов через `make lr6`):

| Метрика | Трассировка ON | OFF (noop) |
|---|---:|---:|
| CPU на спан | 13 143 нс | 677 нс |
| Wall time на спан | 13 195 нс | 684 нс |
| Выделено байт на спан | 624 | 32 |
| Экспортёр (2200 спанов) | 39 698 660 нс CPU, 7 650 720 Б выделено, 825 805 Б записано | — |

### 4.5. Что попадает в артефакты

`actions/upload-artifact` (`ci.yml:556-564`) публикует **`vidayapi-lr6-tracing`** со всем `presentation/build/lr6/**`:

```text
resources-default-false.json   resources-default-true.json
resources-extended-false.json  resources-extended-true.json
traces-default-false.ndjson    traces-default-true.ndjson
traces-extended-false.ndjson   traces-extended-true.ndjson
tracing-overhead-<label>.json  lr6-ci-report.json / .md
```

`if: always()` гарантирует, что артефакт есть даже при падении теста; `if-no-files-found: error` не даёт «тихо» опубликовать пустой набор.

**Важно про текущую ветку:** `ci.yml:28-40` разрешает push только в `main`/`master`/`test_lab_02`. Ветка `lab_06` автоматически джоб не запустит — откройте PR или нажмите `workflow_dispatch`. Локальный эквивалент:

```bash
cd vidayapi
make lr6                       # 4 режима, как в CI
# или
bash docker/test-runner/pipeline.sh lr6
```

### 4.6. Что CI НЕ делает

- Не запускает 24 нагрузочных прогона — они слишком долгие и лежат в репозитории как отчёт (`docs/lr6-results/`).
- Не поднимает Grafana/Prometheus и не импортирует в PostgreSQL — это локальный стенд (`make grafana-up`, `make lr6-matrix`).
- Не проверяет Jaeger UI — экспортёр файловый.

---

## 5. Частые вопросы

**Почему не Jaeger?** В CI нет внешней сети и коллектора. Файловый `SpanExporter` работает везде, а для отладки достаточно NDJSON + correlation с логами.

**Почему `sampling.probability=1.0`?** Чтобы сравнение on/off было честным: записываются все 100% спанов; при другой вероятности поток спанов был бы неполным и CPU/байты на спан нельзя было бы сравнивать.

**Почему экспорт асинхронный?** `BatchSpanProcessor` пишет в отдельном потоке, поэтому дисковый I/O не увеличивает задержку HTTP-запроса напрямую. Накладные расходы всё равно есть (создание спана, аллокации, очередь), и они измерены в §4.4.

**Где цена логирования?** В паре `off-default` ↔ `off-extended`: одинаковая нагрузка и трассировка выключена, меняется только DEBUG/TRACE и построчный `lr6.request`. В отчёте `report.md` §2 это `ΔCPU (расш. логи)` и `ΔRAM (расш. логи)`.

**Можно ли увидеть SPAN в Grafana?** Не напрямую: Grafana строит графики по агрегатам `viday_tracing_*` из Actuator/PostgreSQL (спаны, CPU экспорта, выделенные байты). Сам NDJSON смотрится `jq`/скриптом `lr6-analyze-traces.py`.
