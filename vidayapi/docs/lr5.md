# ЛР5. Двухфакторная аутентификация, CAPTCHA и BDD/E2E-тесты

Документ описывает реализацию лабораторной работы № 5 в `vidayapi` и Android-приложении `viday`:

- двухфакторную аутентификацию (пароль → код из email);
- **CAPTCHA после трёх неверных паролей** (защита от перебора и блокировки чужих аккаунтов);
- **повторную отправку кода не чаще одного раза в минуту**;
- **реальную доставку кодов по SMTP** (Gmail / Yandex / Mail.ru / корпоративная почта);
- ограниченное число попыток, временную блокировку и восстановление доступа;
- плановую смену пароля;
- BDD-сценарии Cucumber-JVM, интегрированные в CI/CD без хранения паролей в репозитории.

> Пошаговая инструкция «как создать аккаунт со своей реальной почтой и получить код» —
> в отдельном документе: **[lr5-real-email-setup.md](lr5-real-email-setup.md)**.

---

## 1. Соответствие требованиям ТЗ

| Требование | Реализация | Проверка |
|---|---|---|
| 2FA: логин + пароль, код на почту | `AuthenticationService.login/verifyTwoFactor`, `OneTimeCodeService` (OTP-библиотека RFC 6238), `EmailSenderPort` | `authentication.feature` (2 сценария) |
| 3 попытки ввода пароля → CAPTCHA | `CaptchaService`, `GET /api/auth/captcha`, поле `captchaRequired` в ответе | `login_attempts.feature` (2 сценария) |
| Повторная отправка кода ≥ 1 минуты | `AuthenticationService.resendTwoFactor`, `POST /api/auth/2fa/resend`, `429 + Retry-After` | `resend.feature` |
| Реальная отправка email | `SmtpEmailSender` (`VIDAY_AUTH_EMAIL_PROVIDER=smtp`) | ручной прогон с SMTP + разбор письма (см. guide) |
| Ограниченное число попыток и блокировка | `recordFailedLogin`, `lockedUntil`, 5 попыток / 15 минут | `login_attempts.feature` |
| Восстановление после блокировки | `requestRecovery` / `confirmRecovery` | `recovery.feature` (2 сценария) |
| Технический пользователь до/после теста | `TechnicalUserHooks` (`@Before` / `@After`) | `technical_user.feature` |
| BDD-фреймворк, интеграция в CI | Cucumber-JVM 7 + `cucumber-spring`, джоба `bdd-vidayapi` | `.github/workflows/ci.yml` |
| Пароли не в явном виде | `VIDAY_LR5_TECH_PASSWORD`, `JWT_SECRET` — секреты CI; локально эфемерная генерация | `TechnicalUserHooks.resolvePassword` |
| Плановая смена пароля | `password_changed_at`, 90 дней | `password_rotation.feature` |

**Итого 10 BDD-сценариев**, все проходят (в том числе точный поток ТЗ
«3 ошибки → CAPTCHA → верный пароль → 2FA → JWT», сценарий добавлен при проверке
2026-12-03; подробности — [lr5-verification-report.md](lr5-verification-report.md)).

---

## 2. Как устроена аутентификация

### 2.1. Поток входа

```text
1. POST /api/auth/login {username, password, captchaId?, captchaAnswer?}
   ├─ 200 {token}                         — успех (старые аккаунты без email)
   ├─ 200 {passwordChangeToken}           — пароль просрочен (только смена пароля)
   ├─ 202 {challengeId, emailMasked, ...} — включён 2-й фактор: нужен код из письма
   ├─ 401 {attemptsRemaining, captchaRequired?}
   │                                      — неверный пароль; после 3-й ошибки captchaRequired=true
   ├─ 400 {captchaRequired:true}          — CAPTCHA обязательна/неверна
   └─ 423 {lockedUntil}                   — 5 неверных попыток, блокировка на 15 минут

2. GET /api/auth/captcha?username=... → {captchaId, imageBase64, mimeType, expiresInSeconds}
   (нужна только когда сервер ответил captchaRequired)

3. POST /api/auth/2fa/verify {challengeId, code}
   └─ 200 {token} либо {passwordChangeToken}

4. POST /api/auth/2fa/resend {challengeId}
   ├─ 202 — новый код отправлен
   └─ 429 + Retry-After — слишком рано (или исчерпан лимит 5 повторов)
```

### 2.2. Почему CAPTCHA после трёх попыток

Без CAPTCHA злоумышленник мог бы просто отправить 5 неверных паролей и заблокировать
**любой** чужой аккаунт (отказ в обслуживании перебором). Поэтому:

1. Первые **3** неверных пароля не блокируют аккаунт окончательно — они только
   требуют CAPTCHA для следующих попыток.
2. CAPTCHA привязана к нормализованному username, одноразовая, живёт 120 секунд,
   хранится в БД только как BCrypt-хеш ответа, имеет 3 попытки ввода.
3. После 5 неверных паролей аккаунт всё ещё блокируется на 15 минут —
   этот сценарий сохранён для требования «восстановление после блокировки».
4. Дальнейшие попытки требуют и CAPTCHA, и верного пароля; CAPTCHA одноразовая
   и после успешного ввода помечается использованной.
5. Запрос CAPTCHA не проверяет существование аккаунта — перебором нельзя
   узнать, существует ли пользователь.

### 2.3. Почему повторная отправка не чаще минуты

Cooldown проверяется **на сервере** (`viday.auth.two-factor-resend-cooldown-seconds`,
по умолчанию 60) по полю `auth_challenge.last_sent_at`. Клиентский таймер — только UX.
Дополнительно: не более 5 повторов на challenge, новый код делает предыдущий
недействительным, счётчик неверных вводов кода сбрасывается при повторной отправке.

### 2.4. Схема БД

Миграции применяются по порядку (только на пустом data-каталоге Postgres):

- `06_auth_lr5.sql` — `user_auth`, `auth_challenge`, `auth_email_outbox`, роль `viday_auth`;
- `07_auth_captcha_and_resend.sql` — `auth_captcha`, `auth_challenge.last_sent_at`,
  `auth_challenge.resend_count`.

```text
viday.user_auth       email, флаг 2FA, failed_login_attempts,
                      locked_until, password_changed_at
viday.auth_challenge  code_hash (BCrypt), attempts, expires_at,
                      last_sent_at, resend_count
viday.auth_captcha    answer_hash (BCrypt), attempts, expires_at,
                      username_normalized — привязка к аккаунту
viday.auth_email_outbox  тестовый «транспорт» для BDD/CI (не для реальной почты)
```

Анонимные `/api/auth/**` выполняются под ограниченной ролью `viday_auth`
(см. `RlsContextResolver`), они не получают прав администратора стенда.

### 2.5. Провайдеры email

`EmailSenderPort` имеет две реализации, выбираемые `VIDAY_AUTH_EMAIL_PROVIDER`:

| Значение | Класс | Когда использовать |
|---|---|---|
| `outbox` (по умолчанию) | `JdbcEmailOutboxSender` | BDD, CI, локальные тесты без почты |
| `smtp` | `SmtpEmailSender` | реальная доставка писем |

В `smtp`-режиме пароль/код **никогда** не пишутся в логи: `SmtpEmailSender`
логирует только recipient, purpose и challengeId. Отключено логирование тел
запросов Spring MVC (`spring.mvc.log-request-details: false`), иначе в логи
попадали бы пароли и коды 2FA.

### 2.6. Политика (env-переменные)

| Переменная | По умолчанию | Смысл |
|---|---|---|
| `VIDAY_AUTH_MAX_LOGIN_ATTEMPTS` | `5` | лимит неверных паролей |
| `VIDAY_AUTH_CAPTCHA_AFTER_ATTEMPTS` | `3` | после скольких ошибок нужна CAPTCHA |
| `VIDAY_AUTH_CAPTCHA_TTL_SECONDS` | `120` | время жизни CAPTCHA |
| `VIDAY_AUTH_CAPTCHA_MAX_ATTEMPTS` | `3` | попытки ввода CAPTCHA |
| `VIDAY_AUTH_LOCK_DURATION_MINUTES` | `15` | длительность блокировки |
| `VIDAY_AUTH_TWO_FACTOR_TTL_MINUTES` | `5` | время жизни кода |
| `VIDAY_AUTH_TWO_FACTOR_MAX_ATTEMPTS` | `5` | попытки ввода кода |
| `VIDAY_AUTH_TWO_FACTOR_RESEND_COOLDOWN_SECONDS` | `60` | minimum interval повторной отправки |
| `VIDAY_AUTH_TWO_FACTOR_MAX_RESENDS` | `5` | максимум повторных отправок |
| `VIDAY_AUTH_PASSWORD_ROTATION_DAYS` | `90` | плановая смена пароля |
| `VIDAY_AUTH_EMAIL_PROVIDER` | `outbox` | `outbox` или `smtp` |
| `VIDAY_AUTH_EMAIL_FROM` | `no-reply@viday.local` | адрес отправителя |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_AUTH`, `SMTP_STARTTLS`, `SMTP_SSL` | — | SMTP-подключение |

---

## 3. BDD-сценарии

Feature-файлы: `presentation/src/test/resources/features/`, шаги:
`presentation/src/test/kotlin/com/vidayapi/bdd/`. Все сценарии помечены `@lr5`
и запускаются отдельной задачей `:presentation:testBdd` (`maxParallelForks = 1`).

1. **2FA success** — верный пароль даёт `challengeId`, код читается из последнего
   письма, JWT появляется только после верного кода.
2. **Лимит неверных кодов** — после 5 неверных кодов challenge отклоняется.
3. **Пять неверных паролей** — CAPTCHA после 3-й ошибки, 4-я и 5-я только с CAPTCHA,
   пятая блокирует аккаунт на 15 минут.
4. **CAPTCHA обязательна** — без неё и с неверным ответом сервер возвращает
   `400 captchaRequired=true`; с верным — обычная проверка пароля.
4a. **CAPTCHA не блокирует аккаунт** — после 3 ошибок верный пароль с верной
   CAPTCHA даёт `202` и 2FA, счётчик ошибок обнуляется.
5. **Плановая смена пароля** — после 2FA просроченный пароль даёт только
   `passwordChangeToken`; после смены старый пароль не работает.
6. **Восстановление после блокировки** — код снимает блокировку и задаёт новый пароль.
7. **Неизвестный пользователь** — `recovery/request` всегда `202`, не раскрывает аккаунт.
8. **Resend cooldown** — immediate `429 + retryAfterSeconds`, после ожидания `202`
   и новое письмо; вход по новому коду выдаёт JWT.
9. **Технический пользователь** — создаётся до сценария реальным API и удаляется после.

BDD принудительно использует `outbox` и cooldown 1 секунду, чтобы тесты были
детерминированными и не ждали реальную минуту (см. `CucumberSpringConfiguration`).

### 3.1. Технический пользователь

`TechnicalUserHooks`:

- `@Before`: уникальный `lr5_tech_<random>` с email `<username>@lr5.viday.test`
  через `POST /api/auth/register`;
- пароль из `VIDAY_LR5_TECH_PASSWORD` (секрет CI) или криптостойко сгенерирован
  в памяти процесса;
- `@After`: пользователь и каскадные `user_auth`, `auth_challenge`,
  `auth_email_outbox` удаляются. Строки `auth_captcha` не имеют FK к пользователю
  и каскадом **не** удаляются;
- пароль не попадает в feature-файлы, логи, Allure и `toString()` при текущей
  конфигурации логирования (в старых локальных логах до исправления он встречался —
  такие файлы нужно удалить).

---

## 4. CI/CD

Джоба `bdd-vidayapi` в `.github/workflows/ci.yml` поднимает postgres/redis/minio,
запускает `test-runner bdd` с секретами `VIDAY_LR5_TECH_PASSWORD` и `JWT_SECRET`,
публикует JUnit XML, Allure-results и JaCoCo. Стенд всегда уничтожается
в `finally`-шаге (`docker compose down -v`).

В CI **не задаётся** `VIDAY_AUTH_EMAIL_PROVIDER=smtp`: тесты используют `outbox`.
Реальные SMTP-учётки нужны только для ручного прогона «своя почта → код» и
должны храниться в секретах, а не в репозитории.

При проверке 2026-12-03 в CI-стенде отсутствовала миграция `07` — это исправлено
в `docker/postgres/Dockerfile`; триггер `push` дополнительно включает ветку
`test_lab_02`. Контейнерный прогон `test-runner bdd` после исправления: 10/10 PASSED.
Подробный разбор — [lr5-verification-report.md](lr5-verification-report.md).

---

## 5. Запуск и проверка

```bash
cd vidayapi

# Стенд (init-скрипты 01..07 выполняются только на пустом volume)
make stand-reset

# BDD (10 сценариев, пароль генерируется автоматически)
make test-bdd

# С реальным SMTP-провайдером — см. docs/lr5-real-email-setup.md
```

Проверенный результат на стенде `docker-compose.test.yml`:

```text
Двухфакторная аутентификация по email ..................... PASSED (2)
Ограничение попыток, CAPTCHA и блокировка .................. PASSED (3)
Плановая смена пароля ..................................... PASSED (1)
Восстановление доступа после блокировки ................... PASSED (2)
Повторная отправка кода ................................... PASSED (1)
Подготовка тестовых данных ................................ PASSED (1)
-------------------------------
ИТОГО: 10 сценариев, BUILD SUCCESSFUL
```

Android-сторона: email-поле при регистрации, экран 2FA с кнопкой повторной
отправки и таймером, экран CAPTCHA с картинкой. Сборка:
`cd viday && ./gradlew :app:assembleDebug`, установка: `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
Подробности — в [guide по реальной почте](lr5-real-email-setup.md).
