# ЛР5. Формальное описание аутентификации

**Статус:** документ описывает **фактическое состояние кода** на ветке `lab_07`
(состояние на 2026-12-08). Обсуждавшиеся изменения по устойчивости второго фактора
(капча на кодах, pre-auth-сессии, одноразовость кода при параллельных входах)
**в коде не реализованы** и в этот документ не входят; они вынесены в раздел 11 как план работ.

---

## 1. Назначение и область

Документ фиксирует:

- состав компонентов аутентификации и их ответственность;
- модель данных и политику паролей/кодов;
- HTTP-контракт и коды ответов;
- сценарии входа, блокировки, восстановления и ротации пароля;
- набор BDD-сценариев и источники тестовых паролей.

Область: `vidayapi` (BACKEND) и клиент `viday` (Android). Нормативные исходники:

| Компонент | Файл |
|---|---|
| Сервис аутентификации | `application/.../service/AuthenticationService.kt` |
| исходы операций | `application/.../service/AuthOutcomes.kt` |
| генерация кодов | `application/.../service/OneTimeCodeService.kt` |
| CAPTCHA | `application/.../service/CaptchaService.kt` |
| JWT | `application/.../service/JwtService.kt` |
| DTO | `application/.../dto/requests/AuthRequests.kt`, `dto/responses/AuthResponses.kt` |
| Порт хранения | `domain/.../port/AuthRepository.kt` |
| JDBC-реализация | `infrastructure/.../repository/JdbcAuthRepository.kt` |
| Контроллер | `presentation/.../controller/AuthController.kt` |
| Конфигурация | `infrastructure/src/main/resources/application.yml`, `presentation/src/main/resources/application.yml` |
| Миграции | `docker/postgres/init/06_auth_lr5.sql`, `07_auth_captcha_and_resend.sql` |
| BDD | `presentation/src/test/resources/features/*.feature`, `presentation/src/test/kotlin/com/vidayapi/bdd/*.kt` |
| Клиент | `viday/data/.../repository/AuthRepositoryImpl.kt`, `viday/app/.../loginScreen/LoginViewModel.kt` |

---

## 2. Термины

| Термин | Определение |
|---|---|
| `AuthAccount` | запись `viday.user_auth`: email, флаг 2FA, счётчик неудачных входов, `locked_until`, дата смены пароля. Наличие записи включает расширенный сценарий ЛР5. |
| Legacy-аккаунт | пользователь `viday."user"` без записи `user_auth`; входит по одному паролю (совместимость ЛР2/ЛР4). |
| Challenge (`auth_challenge`) | одноразовое «задание»: хеш кода, назначение (`LOGIN_2FA` / `PASSWORD_RECOVERY`), лимит попыток, TTL, `consumed_at`, `last_sent_at`, `resend_count`. Идентификатор — `challengeId` (UUID). |
| CAPTCHA | одноразовая картинка; в БД хранится только BCrypt-хеш ответа; привязана к нормализованному username. |
| Outcome | внутренний результат сервиса (`LoginOutcome`, `TwoFactorOutcome`, `ResendOutcome`), который контроллер преобразует в HTTP-ответ. |
| Access token | JWT с `purpose=access`, TTL 24 ч по умолчанию, подписан `JWT_SECRET`. |
| Password-change token | JWT с `purpose=password_change`, TTL 10 мин; принимается только `/api/auth/password/change`. |
| RLS | анонимные `/api/auth/**` выполняются под ограниченной ролью PostgreSQL `viday_auth`, а не `viday_admin`. |

---

## 3. Модель данных

### 3.1. `viday.user_auth`

| Поле | Тип | Назначение |
|---|---|---|
| `user_id` | INTEGER PK, FK → `viday."user"` | владелец учётных данных |
| `email` | VARCHAR(255), unique lower(email) | канал второго фактора и восстановления |
| `two_factor_enabled` | BOOLEAN, default TRUE | флаг 2FA |
| `failed_login_attempts` | INTEGER ≥ 0 | неудачные попытки **пароля** |
| `locked_until` | TIMESTAMPTZ | временная блокировка (за неверные пароли) |
| `password_changed_at` | TIMESTAMPTZ | дата ротации пароля |
| `created_at` | TIMESTAMPTZ | служебное |

### 3.2. `viday.auth_challenge`

`id UUID PK`, `user_id`, `purpose` (`LOGIN_2FA` | `PASSWORD_RECOVERY`), `code_hash` (BCrypt),
`attempts` (default 0), `max_attempts` (default 5), `expires_at`, `consumed_at`,
`last_sent_at` (cooldown resend), `resend_count`, `created_at`.

### 3.3. `viday.auth_captcha`

`id UUID PK`, `username_normalized`, `answer_hash` (BCrypt), `attempts`, `max_attempts` (3),
`expires_at`, `consumed_at`, `created_at`.

### 3.4. `viday.auth_email_outbox`

Тестовый транспорт писем: `challenge_id`, `recipient`, `subject`, `body`, `created_at`.
В CI и локальных тестах используется вместо SMTP. Открытый код существует только в теле письма.

---

## 4. Политика паролей и источников секретов

### 4.1. Правила пароля пользователя

| Операция | Проверка | Источник |
|---|---|---|
| Регистрация `POST /api/auth/register` | только `username` и `password` не пустые; длина/состав **не проверяются** | `RegisterUserUseCase.execute` |
| Смена пароля `POST /api/auth/password/change` | ≥ 8 символов, хотя бы одна буква и одна цифра | `AuthenticationService.validatePassword` |
| Восстановление `POST /api/auth/recovery/confirm` | те же правила | `AuthenticationService.validatePassword` |

Пароль хешируется `BCryptPasswordEncoder` (`PasswordEncoderConfig`); в открытом виде в БД не хранится.
Ответы сервера не раскрывают, правильный пароль или нет (одинаковый `401`), за исключением счётчика
attemptsRemaining.

### 4.2. Какие пароли существуют в проекте

| Категория | Значение / источник | Комментарий |
|---|---|---|
| Пароль обычного пользователя | задаётся пользователем при регистрации | сервер хранит только BCrypt |
| Пароль технического пользователя BDD | `VIDAY_LR5_TECH_PASSWORD` (system property или env); если не задан — `Passwords.generate()` | формат: `Lr5` + 12 случайных символов алфавита `ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789` + `9`. Удовлетворяет правилам ≥8 + буква + цифра. Никогда не печатается в логи/Allure/feature-файлы. |
| Неверный пароль в BDD | `currentPassword + "-wrong"` | `LoginSteps` |
| Верный код 2FA в BDD | читается из `auth_email_outbox`regexp `Код для [^:\r\n]+:\s*(\d{6})` | `BddSupport.extractCode` |
| Гарантированно неверный код 2FA | `000000` (или `000001`, если текущий код равен `000000`) | `Passwords.wrongCode` |
| Пароль БД приложения | `app_password_change_me` (env `SPRING_DATASOURCE_PASSWORD`) | только тестовый/стендовый дефолт |
| Пароль администратора БД стенда | `admin_password_change_me` (env `VIDAY_TEST_DB_PASSWORD`, `POSTGRES_PASSWORD`) | только тестовый стенд |
| Пароль роли `viday_admin_user` | `admin` | миграция `03_roles.sql`, только стенд |
| MinIO | `minioadmin` / `minioadmin` | только стенд |
| Нагрузочный тест | `VidayLoadTest!42` (env `LOADTEST_PASSWORD`) | дефолт k6/ Kotlin loadtest |
| Пример в документации | `Lr5Test9x` | **пример**, не рабочий секрет |
| Ключ подписи JWT | `JWT_SECRET`; при пустом значении генерируется эфемерный ключ на процесс | в CI — GitHub Actions secret; в репозитории не хранится |
| SMTP | `SMTP_PASSWORD`, `SMTP_USERNAME` из env | только при `VIDAY_AUTH_EMAIL_PROVIDER=smtp` |

**Вывод:** единственный «пароль ЛР5» как секрет — `VIDAY_LR5_TECH_PASSWORD` (для технического
пользователя BDD). Все остальные значения — дефолты тестового стенда или примеры.

### 4.3. Защита секретов

- `spring.mvc.log-request-details: false` — тела запросов с паролями и кодами не пишутся в логи.
- `RequestResponseBodyMethodProcessor` переведён в `WARN`.
- `SmtpEmailSender` логирует только recipient/purpose/challengeId, не код.
- Код подтверждения хранится только как BCrypt (`AuthChallenge.codeHash`), CAPTCHA-ответ — только как
  BCrypt (`AuthCaptcha.answerHash`).
- Email в ответе маскируется (`a***@domain`), `token` на стадии 2FA не выдаётся.

---

## 5. HTTP-контракт

| Метод и путь | Тело | Успех | Ошибки |
|---|---|---|---|
| `POST /api/auth/register` | `{username, password, email}` | `201 UserResponse` | `400 ValidationFailed`, `409 AlreadyExists`, `500` |
| `POST /api/auth/login` | `{username, password, captchaId?, captchaAnswer?}` | `200 {token}`, `200 {passwordChangeToken}`, `202 TwoFactorChallengeResponse` | `401 InvalidCredentialsResponse`, `400 CaptchaRequiredResponse`, `423 AccountLockedResponse`, `502` |
| `GET /api/auth/captcha?username=` | — | `200 CaptchaResponse` | `400`, `500` |
| `POST /api/auth/2fa/verify` | `{challengeId, code}` | `200 {token}` / `200 {passwordChangeToken}` | `401 InvalidCredentialsResponse` (неверный код), `400 ChallengeExpired` |
| `POST /api/auth/2fa/resend` | `{challengeId}` | `202 ResendTwoFactorResponse` | `429 + Retry-After`, `429 limit`, `400 ChallengeExpired`, `502` |
| `POST /api/auth/password/change` | `{passwordChangeToken, newPassword}` | `200 MessageResponse` | `401`, `400`, `404`, `500` |
| `POST /api/auth/recovery/request` | `{username}` | `202 MessageResponse` (всегда, даже для неизвестного пользователя) | `500` |
| `POST /api/auth/recovery/confirm` | `{username, code, newPassword}` | `200 MessageResponse` | `401` (неверный код), `400`, `500` |

Все auth-эндпоинты анонимные; доступ к БД идёт под ролью `viday_auth`.

---

## 6. Сценарии аутентификации

### 6.1. Регистрация с 2FA

1. Клиент отправляет `{username, password, email}`.
2. `AuthenticationService.register` нормализует email, проверяет формат и уникальность
   (без учёта регистра), вызывает `RegisterUserUseCase`, затем создаёт `user_auth`.
3. При ошибке создания `user_auth` созданный пользователь удаляется (откат).
4. Пользователь без email остаётся legacy-аккаунтом (вход по одному паролю).

### 6.2. Успешный вход с.second фактором

1. `POST /login` с верным паролем.
2. Сервер сбрасывает счётчик неудач, создаёт challenge `LOGIN_2FA`, отправляет письмо и отвечает
   `202 {challengeId, channel=EMAIL, emailMasked, resendAvailableInSeconds=60, codeExpiresInSeconds=300}`.
3. Клиент показывает поле кода; JWT ещё нет.
4. `POST /2fa/verify {challengeId, code}` → BCrypt-сравнение → `consumeChallenge` → `200 {token}`.
5. Если пароль просрочен (> 90 дней) — вместо.access token выдаётся `passwordChangeToken` (TTL 10 мин),
   который не пускает к защищённым API.

### 6.3. Неверный пароль, CAPTCHA, блокировка

| Номер ошибки | Ответ | Действие |
|---|---|---|
| 1–2 | `401`, `attemptsRemaining` 4, 3 | счётчик инкрементится |
| 3 | `401`, `captchaRequired=true`, `attemptsRemaining=2` | следующие попытки принимаются только с CAPTCHA |
| 4 | `400` без/с неверной CAPTCHA; с верной — `401`, `attemptsRemaining=1` | CAPTCHA одноразовая, живёт 120 с, 3 попытки ввода |
| 5 | `423 {lockedUntil}` | `failed_login_attempts=5`, `locked_until=now+15 мин` |
| после блокировки | `423` даже с верным паролем | до истечения `locked_until` |

CAPTCHA привязана к нормализованному username; `GET /captcha` не проверяет существование аккаунта.

### 6.4. Неверный код второго фактора

1. Каждый неверный код инкрементит `auth_challenge.attempts` (атомарный `UPDATE ... RETURNING`).
2. Пока попыток < 5 — `401 {error: "Invalid verification code", attemptsRemaining: N}`.
3. На 5-й ошибке сервер вызывает `consumeChallenge()` и возвращает `400 ChallengeExpired`.
4. Повторный ввод правильного кода по этому `challengeId` тоже отклоняется.
5. **Блокировка `user_auth` при этом не наступает** — трогается только счётчик пароля.

### 6.5. Повторная отправка кода

1. `POST /2fa/resend {challengeId}` проверяет: challenge активен, `resend_count < 5`, прошло
   ≥ `resendCooldownSeconds` (60 с в проде, 1 с в BDD) с `last_sent_at`.
2. При нарушении cooldown — `429 + Retry-After: N`.
3. Иначе генерируется новый код, обновляется `code_hash`, `attempts=0`, `expires_at=now+5 мин`,
   `last_sent_at=now`, `resend_count+1`; старый код перестаёт действовать.
4. Ответ `202 {challengeId, emailMasked, resendAvailableInSeconds, codeExpiresInSeconds}`.

### 6.6. Восстановление после блокировки

1. `POST /recovery/request {username}` — всегда `202`; для аккаунта без `user_auth` письмо не шлётся.
2. Создаётся challenge `PASSWORD_RECOVERY`, код уходит на email.
3. `POST /recovery/confirm {username, code, newPassword}` — проверяет код (до 5 попыток),
   validates password, обновляет пароль, снимает блокировку и обнуляет счётчики, снимает активные
   challenge `LOGIN_2FA`, помечает challenge восстановления использованным.

### 6.7. Legacy-аккаунт

Если `user_auth` нет, `AuthenticationService.login` переходит в `legacyLogin`: по паролю сразу
выдаётся JWT без второго фактора, лимитов и ротации.

---

## 7. BDD-сценарии (10 сценариев, тег `@lr5`)

| # | Feature | Сценарий | Проверка |
|---|---|---|---|
| 1 | `authentication.feature` | Успешный вход требует код из письма | `202` → `200 {token}`, JWT только после кода |
| 2 | `authentication.feature` | Число неверных кодов второго фактора ограничено | 4×401 с attemptsRemaining=1, 5-й → 400 expired, верный код после лимита тоже 400 |
| 3 | `login_attempts.feature` | Пять неверных паролей блокируют аккаунт | 3×401+captchaRequired, 4-я и 5-я с CAPTCHA, 5-я → 423 на 15 мин |
| 4 | `login_attempts.feature` | После трех неверных паролей обязательна CAPTCHA | 400 без CAPTCHA и с неверной, 401 с верной |
| 4a | `login_attempts.feature` | CAPTCHA после трех ошибок не блокирует аккаунт | верный пароль + CAPTCHA → 202 → 2FA → JWT |
| 5 | `password_rotation.feature` | Просроченный пароль требует смены после второго фактора | 91 день → passwordChangeToken → 401 на `/api/users/1` → смена → старый пароль не работает |
| 6 | `recovery.feature` | Код восстановления снимает блокировку и задаёт новый пароль | 423 → request 202 → confirm 200 → вход по новому паролю |
| 7 | `recovery.feature` | Запрос восстановления для неизвестного пользователя не раскрывает аккаунт | всегда 202 |
| 8 | `resend.feature` | Код можно отправить повторно только после cooldown | 429 + retryAfterSeconds → ждём 2 с → 202 → JWT по новому коду |
| 9 | `technical_user.feature` | Технический пользователь создаётся до сценария | 201, роль `USER`, удаление после сценария |

Прогон: `cd vidayapi && make test-bdd` (задача `:presentation:testBdd`, `maxParallelForks=1`).
В BDD принудительно выставлены `viday.auth.email.provider=outbox`,
`two-factor-resend-cooldown-seconds=1`, `captcha-after-attempts=3`, `captcha-max-attempts=3`.

---

## 8. Параметры политики (env → default)

| Переменная | Default | Смысл |
|---|---|---|
| `VIDAY_AUTH_MAX_LOGIN_ATTEMPTS` | 5 | лимит неверных паролей |
| `VIDAY_AUTH_CAPTCHA_AFTER_ATTEMPTS` | 3 | после скольких ошибок нужна CAPTCHA |
| `VIDAY_AUTH_CAPTCHA_TTL_SECONDS` | 120 | время жизни CAPTCHA |
| `VIDAY_AUTH_CAPTCHA_MAX_ATTEMPTS` | 3 | попытки ввода CAPTCHA |
| `VIDAY_AUTH_LOCK_DURATION_MINUTES` | 15 | длительность блокировки |
| `VIDAY_AUTH_PASSWORD_ROTATION_DAYS` | 90 | ротация пароля |
| `VIDAY_AUTH_TWO_FACTOR_TTL_MINUTES` | 5 | время жизни кода |
| `VIDAY_AUTH_TWO_FACTOR_MAX_ATTEMPTS` | 5 | попытки ввода кода |
| `VIDAY_AUTH_TWO_FACTOR_RESEND_COOLDOWN_SECONDS` | 60 | cooldown повторной отправки |
| `VIDAY_AUTH_TWO_FACTOR_MAX_RESENDS` | 5 | лимит повторных отправок |
| `VIDAY_AUTH_PASSWORD_CHANGE_TTL_MINUTES` | 10 | TTL токена смены пароля |
| `VIDAY_AUTH_EMAIL_PROVIDER` | `outbox` | `outbox` или `smtp` |
| `VIDAY_AUTH_EMAIL_FROM` | `no-reply@viday.local` | адрес отправителя |
| `JWT_SECRET` | пусто → эфемерный ключ | подпись JWT |
| `JWT_EXPIRATION_MS` | 86400000 (24 ч) | TTL access token |

---

## 9. Клиент (Android)

- `AuthRepositoryImpl` разбирает HTTP-коды: 200 → OK / passwordChange, 202 → `TWO_FACTOR_REQUIRED`,
  400 → `CHALLENGE_EXPIRED` или CAPTCHA, 401 → invalid credentials/код, 423 → ACCOUNT_LOCKED,
  429 → RESEND_TOO_SOON, 502 → EMAIL_DELIVERY_FAILED.
- `LoginViewModel` держит `challengeId`, `captchaId`, счётчик resend; CAPTCHA очищается сразу после
  отправки запроса (одноразовость); пароль в `PreferencesLocalDataSource` не сохраняется.
- Экран 2FA показывает замаскированный email, поле кода, кнопку повторной отправки и таймер.
- При `CHALLENGE_EXPIRED` клиент переходит в `LoginUiState.Idle` (возврат к вводу пароля).

---

## 10. Меры безопасности

1. Анонимные auth-эндпоинты работают под ролью `viday_auth` (минимальные права, RLS).
2. Пароли и коды — только BCrypt-хеши; открытые значения не логируются.
3. `emailMasked` не раскрывает полный адрес; `recovery/request` всегда `202`.
4. CAPTCHA одноразовая, привязана к username, имеет 3 попытки и TTL 120 с.
5. Resend имеет серверный cooldown и лимит; новый код делает предыдущий недействительным.
6. `password_change` JWT не проходит на обычные защищённые эндпоинты (проверка `purpose`).

---

## 11. Известные ограничения текущей реализации (план работ, НЕ сделано)

| # | Ограничение | Последствие | Предлагаемое решение |
|---|---|---|---|
| 1 | `createChallenge()` вызывает `invalidateActiveChallenges(userId, LOGIN_2FA)` на весь аккаунт | paralleльный вход/атака со знанием пароля аннулирует чужой свежий код | инвалидация по pre-auth сессии, а не по аккаунту |
| 2 | 5 неверных кодов → `consumeChallenge()` + `ChallengeExpired` → клиент уходит в `Idle` | пользователь ощущает блокировку и тупик, хотя `locked_until` не выставлен | капча после 3 ошибок кода, сброс счётчика, resend без выхода из сценария, soft-lock сессии |
| 3 | `consumeChallenge()` после проверки хеша; параллельные verify с одним кодом дают `500 StorageFailure` второму | нет второго JWT, но ответ неинформативен; нет гарантии уникальности цифр между двумя живыми challenge | `SELECT … FOR UPDATE` + atomic consume + реестр одноразовых кодов (HMAC-отпечаток) + идемпотентный вход по cookie |

Эти пункты являются предметом отдельного предложения и **не описаны здесь как реализованные**.

---

## 12. Проверка

```bash
cd vidayapi
make stand-reset     # миграции 01..07 применяются только на пустом volume
make test-bdd        # 10 сценариев ЛР5
```

Android: `cd viday && ./gradlew :app:assembleDebug`, установка
`adb install -r app/build/outputs/apk/debug/app-debug.apk`.

Связанные документы: `lr5.md`, `lr5-verification-report.md`, `lr5-real-email-setup.md`,
`lr5-prostymy-slova.md`.
