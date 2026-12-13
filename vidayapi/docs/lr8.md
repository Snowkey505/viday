# ЛР № 8 — интеграция VIDAY с VK Messages API

## 1. Цель и сценарий

Внешний сервис — VK Messages API (чёрный ящик). Сообщество **VIDAY** отправляет подписчикам автора сообщения:

```text
У автора creator новое видео: Название видео
У автора creator новая трансляция: Название трансляции
```

Сценарий запускается обычным `POST /api/videos/upload` или `POST /api/streams/{contentId}/start`. Мобильное приложение и прежние API не менялись. В обоих исходных проектах не было поля VK ID; поэтому введена отдельная таблица `viday.vk_profile`. Администратор привязывает числовой ID VK только после проверки, что аккаунт принадлежит пользователю VIDAY и тот согласился на такие уведомления. Пользователь может проверить и отозвать привязку через API. Нет автоматического сопоставления по никнейму и нет рассылки по произвольным аккаунтам.

Сервис отправляет уведомление подписчикам в момент фактической публикации (видео с сохранённым исходным медиавариантом или переход трансляции в LIVE), только если у них есть подтверждённая привязка. Контент PUBLIC и FOLLOWERS учитывается; PRIVATE, редактирование старого видео и создание запланированной трансляции — нет. Ссылка на видео не добавлена: в исходном проекте нет публичного web/deep-link для отдельного видео; используется название, а не техническая ссылка на объект MinIO.

**Предварительное условие VK:** сообщения сообщества включены, ключ сообщества имеет право на сообщения, а получатель разрешил сообщения от сообщества VIDAY (например, открыл диалог и написал ему). Подписка в приложении и VK ID сами по себе не дают сообществу права писать. Если VK возвращает 901/902, сообщение не доставляется; это нормальный бизнес-отказ внешнего API. Внешний сервис нужно согласовать с преподавателем, как требует условие ЛР.

## 2. Контракт внешнего сервиса

Источники: официальная документация [messages.send](https://dev.vk.com/ru/method/messages.send), [JSON Schema VKCOM / messages/methods.json](https://github.com/VKCOM/vk-api-schema/blob/master/messages/methods.json), [responses.json](https://github.com/VKCOM/vk-api-schema/blob/master/messages/responses.json), [errors.json](https://github.com/VKCOM/vk-api-schema/blob/master/errors.json). Официальная JSON Schema содержит API 5.199 и доступ с group token; использована именно эта версия. Страница dev.vk.com не открылась в среде подготовки, контракт сверялся по опубликованной VKCOM схеме.

| Поле | Значение / назначение |
|---|---|
| URL | `https://api.vk.com/method/messages.send` |
| Метод | POST |
| Content-Type | `application/x-www-form-urlencoded; charset=UTF-8` |
| `access_token` | ключ **сообщества**, не пользовательский токен и не service key |
| `v` | `5.199` |
| `user_id` | положительный числовой VK ID одного получателя (int64) |
| `random_id` | положительный уникальный идентификатор отправки (int32), один и тот же при повторе |
| `message` | UTF-8 текст до 9000 символов по контракту; здесь короткое название автора и контента |

Пример HTTP-формы (условные данные, реального ключа в проекте нет):

```http
POST /method/messages.send HTTP/1.1
Host: api.vk.com
Content-Type: application/x-www-form-urlencoded; charset=UTF-8

user_id=123456&random_id=87654&message=New+video&access_token=COMMUNITY_TOKEN&v=5.199
```

Успех для отправки одному `user_id`:

```json
{"response": 12345}
```

Ошибка VK (в том числе при HTTP 200):

```json
{"error": {"error_code": 901, "error_msg": "Cannot send messages to this user"}}
```

Адаптер отдельно проверяет HTTP-статус и тело JSON. Ошибки 1, 6, 9, 10, 29, временные сетевые ошибки, HTTP 429/5xx и некорректный ответ повторяются с backoff 5/10/20/40 сек, максимум 5 попыток. Остальные ошибки VK считаются терминальными (например, 5, 100, 901, 902). Токен передаётся только в POST body, не пишется в журнал и не встраивается в код. Режим real принимает только официальный HTTPS URL; режим mock — только фиктивный токен. HTTP redirects отключены.

## 3. Архитектура и реализация

```mermaid
sequenceDiagram
    participant C as Клиент VIDAY
    participant A as Kotlin Spring API
    participant P as PostgreSQL
    participant W as VK outbox worker
    participant V as VK API или HTTP mock
    C->>A: Загрузить видео / начать стрим
    A->>P: Сохранить исходный медиавариант / LIVE
    Note over P: В той же SQL-транзакции триггер выбирает подписчиков и добавляет outbox
    P-->>A: COMMIT
    A-->>C: Успех публикации
    W->>P: Claim due row (SKIP LOCKED), проверка подписки и согласия
    W->>V: POST /method/messages.send
    V-->>W: response / error
    W->>P: SENT / PENDING с backoff / FAILED / SKIPPED
```

`docker/postgres/init/09_vk_notifications.sql` создаёт профиль, очередь и триггеры. Уникальность `(content_id, recipient_id)` предотвращает создание двух заданий для одной публикации, а `random_id` хранится в очереди и не меняется при повторных отправках. Последовательность `random_id` стартует с случайной точки на новой БД, чтобы снизить риск пересечения с другими тестовыми стендами; в пределах одной БД ID уникальны. `VkMessagesClient.kt` отвечает за HTTP-контракт. `VkNotificationWorker.kt` забирает по одному заданию, устанавливает lease 60 с и повторяет временные ошибки. После остановки процесса просроченный lease позволяет повторно забрать задание. Повтор с тем же random_id использует дедупликацию VK. Это модель at-least-once с дедупликацией, не гарантия доставки или прочтения. Состояние `SENT` означает подтверждение VK API (числовой message ID), не read receipt.

Перед отправкой проверяются актуальные подписка, доступность контента и привязка: если они отозваны до проверки, состояние становится `SKIPPED`. Отзыв непосредственно между проверкой и HTTP-запросом не может атомарно отменить уже начатую внешнюю отправку. Доступ к профилям и очереди ограничен ролями БД, функция триггера `SECURITY DEFINER` не доступна для прямого вызова обычными пользователями. HTTP-ошибка не откатывает публикацию. Ошибка самой записи outbox в БД — ошибка сохранения, чтобы не потерять событие молча.

Настройки — `presentation/src/main/resources/application.yml`:

| Переменная | Значение по умолчанию | Назначение |
|---|---|---|
| `VIDAY_VK_MODE` | `disabled` | `disabled`, `mock`, `real` |
| `VIDAY_VK_BASE_URL` | `https://api.vk.com/method` | адрес внешнего сервиса (в mock — URL контейнера) |
| `VIDAY_VK_ACCESS_TOKEN` | пустой | секрет/фиктивный ключ |
| `VIDAY_VK_API_VERSION` | `5.199` | версия API |
| `VIDAY_VK_POLL_DELAY_MS` | `350` | пауза между попытками worker (примерно до 2.9 запросов/с на экземпляр при малой задержке) |

`disabled` не запускает worker; если профили уже привязаны, публикации продолжают формировать очередь. Не переключайте реальное и тестовое окружения на одной БД: старые тестовые ID не должны уйти в реальный VK. Compose-команды ниже создают отдельные БД и проекты. Один worker на тестовый стенд; для крупного production deployment нужны централизованный лимитер на группу, отдельная минимально привилегированная роль worker и политика хранения/очистки outbox. В проекте для доступа к outbox используется уже существующий внутренний административный RLS-контекст.

## 4. Подготовка и демонстрация

Команды выполняются из `vidayapi/` в Linux/WSL2/Git Bash с Docker Engine, Docker Compose v2 (`--wait`), Python 3 и ffmpeg (E2E генерирует настоящий короткий MP4 и JPEG). Для локальной Gradle-сборки также нужны JDK 17 и доступ к репозиториям Gradle/Maven. Порты стенда: API 18080, mock 18081, PostgreSQL 55432, Redis 56380, MinIO 59002/59003. Для работы старого Android-клиента с localhost:8080 задайте `LR8_API_PORT=8080`, если порт свободен, и используйте прежние настройки адреса сервера/adb reverse. Не запускайте mock и real одновременно с одинаковыми портами.

### Mock

```bash
# Поднять стенд; настоящий VK не вызывается
./scripts/lr8-env.sh mock up -d --build --wait --wait-timeout 360
curl http://127.0.0.1:18080/api/health
curl http://127.0.0.1:18081/health

# Выполнить сценарий на свежем демонстрационном стенде
python3 scripts/lr8-e2e.py mock --output lr8-results/demo-mock.json
curl http://127.0.0.1:18081/__admin/messages
./scripts/lr8-env.sh mock logs -f api
# Удаление именно демонстрационной БД, не production
./scripts/lr8-env.sh mock down -v
```

Mock реализован на Python stdlib: `docker/vk-mock/server.py`. Он принимает реальные form-поля `messages.send`, возвращает VK-образный JSON, эмулирует успех, неправильный токен (5), неверные параметры (100), запрет (901, ID 900001), ограничение (6, ID 900002 — первый запрос для random_id), дедупликацию. Внутренний маршрут `GET /__admin/messages` возвращает журнал отправок без токена только в mock. Его порт открыт только на loopback. `GET /health` — health-check mock, не часть VK API.

### Real (с настоящим сообществом VIDAY)

1. В настройках сообщества включить сообщения и получить ключ с правом сообщений. Ключ уже создан по условию пользователя. Проверить, что тестовый получатель разрешил сообщения; в идеале использовать свой аккаунт.
2. Ввести ключ безопасно в терминале (не в git, не в чате, не в YAML). Ввести **числовой** ID тестового получателя, например для `vk.com/id123456` это `123456`; короткий адрес сначала нужно преобразовать в ID средствами VK.

```bash
read -rsp 'VK community token: ' VIDAY_VK_ACCESS_TOKEN; echo
export VIDAY_VK_ACCESS_TOKEN
read -rp 'VK numeric user ID: ' VK_E2E_USER_ID
export VK_E2E_USER_ID
./scripts/lr8-env.sh real up -d --build --wait --wait-timeout 360
python3 scripts/lr8-e2e.py real --output lr8-results/demo-real.json
# Проверить появление сообщения от VIDAY в диалоге VK.
./scripts/lr8-env.sh real down -v
unset VIDAY_VK_ACCESS_TOKEN VK_E2E_USER_ID
```

Real E2E посылает ровно одно ожидаемое уведомление на заданный согласованный VK ID (повторные попытки используют один random_id) и проверяет, что приватное видео не породило отправок. Подтверждение в чате VK — отдельная ручная проверка.

### Привязка VK ID для существующего аккаунта VIDAY

Обязательно примените миграцию к существующей БД (Docker init-скрипты запускаются только на пустом томе!). Не удаляйте рабочий том для применения миграции.

```bash
# Пример для исходного dev compose (однократно, как владелец схемы)
docker compose -f docker/docker-compose.yml exec -T postgres \
  psql -v ON_ERROR_STOP=1 -U viday_admin_user -d viday \
  < docker/postgres/init/09_vk_notifications.sql
```

Для уже запущенного backend после миграции установите переменные real и перезапустите приложение с ними. Если приложение запускается через другой Compose, пробросьте переменные в его сервис API. Для стандартного локального запуска:

```bash
export VIDAY_VK_MODE=real
export VIDAY_VK_BASE_URL=https://api.vk.com/method
# VIDAY_VK_ACCESS_TOKEN уже введён через read -s выше
./gradlew :presentation:bootRun
```

После проверки личности/согласия администратор VIDAY авторизуется обычным логином и получает JWT. В Swagger или curl:

```bash
# VIDAY_ID — ID пользователя в приложении, VK_ID — его числовой ID в VK.
# ADMIN_JWT — JWT администратора VIDAY, не VK-токен!
curl -X PUT "http://127.0.0.1:8080/api/admin/users/${VIDAY_ID}/vk-profile" \
  -H "Authorization: Bearer ${ADMIN_JWT}" \
  -H 'Content-Type: application/json' \
  -d "{\"vkUserId\":${VK_ID},\"consentConfirmed\":true}"
```

Ответ 204 — привязано, 400 — неправильный ID или согласие не подтверждено, 403 — не администратор, 404 — нет пользователя, 409 — VK ID уже привязан другому пользователю. Пользователь со своим JWT может получить `GET /api/users/me/vk-profile` (200 или 404) или отвязать `DELETE /api/users/me/vk-profile` (204). Для ручной привязки через SQL администратором БД (только после проверки согласия):

```sql
INSERT INTO viday.vk_profile(user_id,vk_user_id) VALUES (42,123456)
ON CONFLICT (user_id) DO UPDATE SET vk_user_id=excluded.vk_user_id,consent_at=now();
```

Проверка очереди (доступ только администратору):

```sql
SELECT id,content_id,recipient_id,state,attempts,vk_message_id,error_code
FROM viday.vk_notification ORDER BY id DESC;
```

После привязки никаких изменений мобильного клиента не требуется: пользователь следует за автором штатным способом, автор публикует видео, VIDAY отправляет уведомление.

## 5. E2E и CI

Запуски с автоматическим чистым стендом и cleanup:

```bash
python3 scripts/lr8-mock-test.py
./gradlew :infrastructure:test --tests 'com.vidayapi.vk.VkMessagesClientTest'
./scripts/lr8-run-e2e.sh mock
# Экспорт VIDAY_VK_ACCESS_TOKEN и VK_E2E_USER_ID, как выше:
./scripts/lr8-run-e2e.sh real
```

E2E `scripts/lr8-e2e.py` идёт через HTTP API VIDAY: регистрация пользователей, вход, активация канала, привязка профиля, подписка, загрузка настоящего MP4, ожидание outbox и проверка ответа mock/real. Тестовые права администратора подготавливаются SQL (fixture). Проверяется отсутствие уведомлений у незаполненных профилей и неподписчиков, для приватного видео; в mock дополнительно два успешных получателя, VK 901, повтор VK 6 с тем же random_id, создание/старт стрима, отписка от VK-профиля и повторный старт без дубликатов. В реальном режиме используется только один согласованный ID, подтверждение `SENT` и message ID. E2E не подменяет код адаптера, а меняет только endpoint и ключ в конфигурации.

Новый workflow `.github/workflows/lr8.yml`: на push/PR mock E2E и тест адаптера. На `workflow_dispatch` с `run_real=true` после mock выполняется real E2E, с `run_load=true` — нагрузка. В GitHub → Settings → Secrets and variables → Actions создать secrets `VK_COMMUNITY_TOKEN` и `VK_E2E_USER_ID`. Реальная отправка не запускается на обычном PR/push. JSON отчёты публикуются как Actions artifacts. Если secrets не указаны при ручном real-запуске, job явно завершится ошибкой. Для нагрузки нужен self-hosted Linux runner с меткой `lr4-loadtest` (см. ниже). Основной старый CI не заменён.

## 6. Нагрузочный тест ЛР4 с mock

Из исходной ЛР4 использован именно фиксированный `soak`: 60 VU, 20 минут, workload auth, 0% намеренных ошибок; тот же Kotlin coroutines-генератор, сценарий, анализ, Docker-стенд, сбор ресурсов и Grafana. Для того чтобы интеграция реально использовалась во время нагрузки (оригинальная ЛР4 не публикует видео), добавлен независимый контролируемый производитель событий: один новый старт/стоп трансляции примерно раз в 5 секунд через HTTP API, с одним синтетическим подписчиком VK. Mock в отдельном контейнере; real ключ принудительно исключён. Это дополнительная фиксированная нагрузка поверх неизменённого генератора ЛР4, а не замена его отдельным тестом mock.

```bash
# Полный предусмотренный заданием прогон (60 VU / 20m):
./scripts/lr8-loadtest.sh
# Короткий технический прогон перед защитой (НЕ заменяет полный):
SOAK_VUS=2 SOAK_DURATION=30s WARMUP=0s LT_MONITORING=0 ./scripts/lr8-loadtest.sh
```

Требуется исходное окружение ЛР4; для стандартных cpuset CPU 2–9 должны быть доступны, на меньших машинах настройте cpuset в соответствии с `docs/lr4-loadtest-configuration.md`. В CI требуется self-hosted runner с Docker, Python 3, зависимостями ЛР4 и достаточным числом ядер. Overlay `docker/docker-compose.lr8-loadtest.yml` собирает новый PostgreSQL image с миграцией 09 и mock; backend — исходный loadtest Dockerfile. `scripts/run-loadtest.sh` расширен опциональным `LR8_VK_MOCK=1`, старые режимы ЛР4/ЛР6 сохраняются. Продюсер не отправляет HTTP в VK напрямую: он создаёт контент, а штатный worker доставляет его уведомления. Сценарий прекращается после окончания основного генератора и сверяет outbox с mock: количество публикаций равно количеству принятых сообщений, random_id совпадают, дубликатов нет.

Результаты после успешного прогона: `loadtest/results/lr8-soak-*/report.md`, `report.json`, `raw.json`, `summary.json`, `metadata.json`, `resource-summary.json` и новый `lr8-vk-delivery.json` (публикации, принятые сообщения, число попыток, интервал, длительность). Если генератор или проверка уведомлений падает, прогон не считается успешным. Пример старых результатов ЛР4 из `docs/lr4.md` — не результаты ЛР8.

## 7. Состояние проверки на момент подготовки

| Пункт задания | Что реализовано | Статус проверки |
|---|---|---|
| 1. Контракт внешнего сервиса | §2, VKCOM JSON Schema 5.199 | Сверено по официальной схеме; согласование преподавателя за студентом |
| 2. Интеграция в коде | SQL outbox + Kotlin HTTP adapter/worker + профиль | Реализовано; компиляция всего проекта не подтверждена |
| 3. E2E | `scripts/lr8-e2e.py`, тест клиента | Настроено; E2E не запущен из-за отсутствия Docker |
| 4. Mock-сервер | `docker/vk-mock/server.py` | **5/5 тестов прошли** локально, см. `lr8-results/mock-contract.txt` |
| 5. Pipeline mock/real | `.github/workflows/lr8.yml` | Конфигурация добавлена; ещё не запускалась в GitHub Actions |
| 6. Демонстрационные окружения | 3 compose-конфигурации, `lr8-env.sh` | YAML синтаксически проверен; Docker-прогон не выполнен |
| 7. Фиксированная нагрузка ЛР4 | `lr8-loadtest.sh` + overlay + producer | Попытка запуска остановилась до нагрузки: Docker отсутствует |
| Переключение конфигурацией | `VIDAY_VK_MODE`/`VIDAY_VK_BASE_URL`/токен | Реализовано, mock/real изолированы по БД |

В среде подготовки архивов нет Docker/Compose и PostgreSQL, скачивание Gradle 9.4.1 не удалось (`UnknownHostException: services.gradle.org`), ключа сообщества и тестового реального VK ID нет. Поэтому **не заявляется**, что Gradle-тесты, полноценный E2E, реальные VK-отправки или полный 20-минутный soak успешно выполнены. Подлинные логи попыток в `docs/lr8-results/`; никаких выдуманных RPS/перцентилей/скриншотов. Python-файлы проверены компиляцией, bash-скрипты — `bash -n`, YAML — парсером PyYAML. Для закрытия пункта 7 необходимо выполнить полный запуск на стенде с Docker и приложить реальные полученные отчёты. После реального E2E можно приложить скриншот входящего уведомления (без токена и личных данных).
