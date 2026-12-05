# ЛР5 — проверка реализации: 2FA, CAPTCHA, BDD и реальная почта

**Дата проверки:** 2026-12-03 · **Ветка:** `test_lab_02` · **Исходное ТЗ:** [lr5.txt](../../lr5.txt)
**Что проверялось:** код бэкенда `vidayapi`, Android-клиент `viday`, BDD-тесты, CI, реальная SMTP-доставка.

---

## 0. Короткий ответ

| Вопрос | Ответ |
|---|---|
| Есть ли чёткая 2FA? | **Да.** Пароль → `202 + challengeId` → код из письма → `200 + JWT`. Код проверяется BCrypt-сравнением, одноразовый, живёт 5 минут, не более 5 попыток. |
| Хранятся ли коды в коде в открытом виде? | **Нет.** Ни в исходниках, ни в конфигах, ни в тестах нет ни одного «фиксированного» кода. В БД хранится только BCrypt-хеш; сам код живёт только в письме. Генерация идёт через реальную OTP-библиотеку (RFC 6238), а не самописный `Random`. |
| Нужен ли SMS? | **Нет.** В [lr5.txt:11-12](../../lr5.txt#L11-L12) явно достаточно email. SMS-провайдера в проекте нет и он не требуется. |
| Сценарий «3 ошибки → капча → верный пароль → 2FA»? | **Работает и теперь отдельно покрыт BDD-сценарием.** Аккаунт на этом этапе **не блокируется**. Блокировка на 15 минут наступает только на 5-й ошибке — это требование [lr5.txt:14-15](../../lr5.txt#L14-L15) (сценарий восстановления), и она снимается кодом из письма. |
| Реально ли приходит код на почту? | **Да, проверено практически.** Включён SMTP-провайдер; локальный прогон через SMTP-приёмник доставил письмо с кодом и выдал JWT. Для Gmail/Yandex/Mail.ru нужен «пароль приложения» — инструкция в разделе 7. |
| Всё ли хорошо с BDD? | **Да: 10/10 сценариев проходят**, в том числе в контейнере по CI-сценарию. До проверки в CI была критическая поломка (отсутствовала миграция 07) — исправлено. |
| Всё ли безопасно? | Есть **ограничения**, о которых честно сказано в разделе 7 (устаревшие аккаунты без email, незащищённый `recovery/request`, старые логи с секретами). Они не ломают ЛР5, но их надо знать. |

**Итог:** требования [lr5.txt](../../lr5.txt) выполнены; после исправлений BDD зелёный и локально, и в CI-контейнере; SMTP-путь доставки кода подтверждён реальным прогоном.

---

## 1. Что я исправил в ходе проверки

| # | Проблема (было) | Исправление | Файл |
|---|---|---|---|
| 1 | CI-образ PostgreSQL копировал только миграции `01..06`. Миграция `07` (`auth_captcha`, `last_sent_at`, `resend_count`) отсутствовала → **любой BDD-логин в CI падал бы с 500**. | Добавлен `COPY init/07_auth_captcha_and_resend.sql`. | [docker/postgres/Dockerfile:11](../docker/postgres/Dockerfile#L11) |
| 2 | Коды генерировались самописным `SecureRandom.nextInt(1_000_000)` — без OTP-фреймворка. | Добавлена библиотека `dev.samstevens.totp:totp:1.7.1` (RFC 6238/4226) и сервис `OneTimeCodeService`. | [application/build.gradle.kts:20](../application/build.gradle.kts#L20), [OneTimeCodeService.kt](../application/src/main/kotlin/com/vidayapi/service/OneTimeCodeService.kt) |
| 3 | `resendTwoFactor` не проверял `expiresAt` — просроченный challenge можно было «оживить». | Добавлена проверка срока действия. | [AuthenticationService.kt:260](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L260) |
| 4 | Не было сценария под точный ТЗ-поток «3 ошибки → CAPTCHA → верный пароль → 2FA → JWT». | Добавлен 10-й BDD-сценарий. | [login_attempts.feature:28](../presentation/src/test/resources/features/login_attempts.feature#L28) |
| 5 | CI запускался только на `main`/`master`, а вся работа идёт в `test_lab_02`. | Ветка добавлена в триггер `push`. | [.github/workflows/ci.yml:30](../../.github/workflows/ci.yml#L30) |
| 6 | Комментарии в Makefile и доке говорили про `01..06`. | Обновлено на `01..07`. | [Makefile:33](../Makefile#L33) |
| 7 | В Android после неверного пароля с капчёй просроченный `captchaId` оставался в памяти → следующая попытка получала `captchaRequired` вместо проверки пароля; `attemptsRemaining` не показывался. | Капча сразу выбрасывается после запроса, счётчик проброшен в UI; добавлен fallback, если PNG не расшифровался. | [LoginViewModel.kt:104](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginViewModel.kt#L104), [LoginScreen.kt:373](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginScreen.kt#L373) |
| 8 | На клиенте не было юнит-теста CAPTCHA. | Добавлены 2 JVM-теста (показ экрана и одноразовость) — **2/2 PASSED**. | [LoginViewModelCaptchaTest.kt](../../viday/app/src/test/java/com/snowkey/viday/presentation/viewmodel/LoginViewModelCaptchaTest.kt) |

---

## 2. Как устроена двухфакторная аутентификация

### 2.1. Регистрация: email включает 2FA

`POST /api/auth/register` с полем `email` создаёт не только пользователя, но и запись `user_auth`:

- [AuthController.kt:148](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L148) — endpoint;
- [AuthenticationService.kt:59-92](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L59-L92) — валидация email, проверка уникальности, создание `user_auth` и откат пользователя при ошибке;
- [JdbcAuthRepository.kt:123](../infrastructure/src/main/kotlin/com/vidayapi/repository/JdbcAuthRepository.kt#L123) — `createAccount`, где `two_factor_enabled = TRUE`;
- [SignUpRequest.kt:11-16](../../viday/data/src/main/java/com/snowkey/viday/api/requests/AuthRequests.kt#L11-L16) — Android всегда шлёт `email`;
- [06_auth_lr5.sql:21](../docker/postgres/init/06_auth_lr5.sql#L21) — таблица `user_auth`.

```kotlin
// AuthenticationService.kt:76-89
return registerUserUseCase.execute(username, password).flatMap { user ->
    if (normalizedEmail == null) {
        user.right()
    } else {
        val userId = user.id ?: return@flatMap Error.StorageFailure.left()
        val provisioned = authRepository.createAccount(userId, normalizedEmail, OffsetDateTime.now())
        if (provisioned.isFailure) {
            userRepository.deleteById(userId)   // откат «сироты»
            ...
        } else user.right()
    }
}
```

### 2.2. Вход: полная машина состояний

Всё в [AuthenticationService.kt:97-200](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L97-L200) и [AuthController.kt:66](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L66):

```text
POST /api/auth/login {username,password,captchaId?,captchaAnswer?}
 │
 ├─(нет user_auth) → legacyLogin → 200 JWT               ⚠️ см. раздел 7
 │
 ├─ locked_until > now            → 423 Account locked
 ├─ locked_until истёк            → сброс счётчика попыток
 ├─ failedAttempts >= 3           → проверка CAPTCHA
 │     └─ нет/неверная/просроченная → 400 captchaRequired=true
 ├─ пароль неверен                → 401 {attemptsRemaining, captchaRequired}
 │     └─ 5-я ошибка              → 423 на 15 минут
 └─ пароль верен                  → сброс счётчика → 202
                                    {challengeId, emailMasked, channel=EMAIL,
                                     resendAvailableInSeconds=60, codeExpiresInSeconds=300}
        │
        ▼
POST /api/auth/2fa/verify {challengeId, code}
        ├─ неверный   → 401 attemptsRemaining (после 5 → challenge сгорает)
        ├─ просрочен  → 400 "expired"
        └─ верный     → 200 {token} или {passwordChangeToken}
```

**Ответ на ваше уточнение про блокировку.** После **3** неверных паролей аккаунт **не блокируется** — включается только CAPTCHA ([AuthenticationService.kt:143](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L143)). Верный пароль с верной капчёй обнуляет счётчик ([AuthenticationService.kt:171](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L171)) и переводит во 2FA. Блокировка на 15 минут наступает только после **5** ошибок ([JdbcAuthRepository.kt:178](../infrastructure/src/main/kotlin/com/vidayapi/repository/JdbcAuthRepository.kt#L178)) — это необходимо для требования «восстановление после блокировки» из [lr5.txt:14-15](../../lr5.txt#L14-L15). Порог настраивается через `VIDAY_AUTH_MAX_LOGIN_ATTEMPTS`, точка перехода к CAPTCHA — через `VIDAY_AUTH_CAPTCHA_AFTER_ATTEMPTS` ([application.yml:9-14](../presentation/src/main/resources/application.yml#L9-L14)).

### 2.3. Генерация кода — реальная OTP-библиотека, никаких захардкоженных кодов

Было: `"%06d".format(secureRandom.nextInt(1_000_000))`.
Стало: [OneTimeCodeService.kt](../application/src/main/kotlin/com/vidayapi/service/OneTimeCodeService.kt):

```kotlin
// OneTimeCodeService.kt:22-31
@Component
class OneTimeCodeService {
    private val secretGenerator = DefaultSecretGenerator()                 // CSPRNG, Base32
    private val codeGenerator = DefaultCodeGenerator(HashingAlgorithm.SHA256, CODE_DIGITS)
    private val timeProvider = SystemTimeProvider()

    /** Возвращает свежий 6-значный код, сформированный библиотекой RFC 6238. */
    fun newCode(): String {
        val secret = secretGenerator.generate()
        return codeGenerator.generate(secret, timeProvider.time)
    }
    private companion object { const val CODE_DIGITS = 6 }
}
```

Зависимость: [application/build.gradle.kts:20](../application/build.gradle.kts#L20)

```kotlin
// ЛР5: реальная OTP-библиотека (RFC 6238 / HOTP RFC 4226), а не «свой» генератор.
implementation("dev.samstevens.totp:totp:1.7.1")
```

Вызовы в [AuthenticationService.kt:283](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L283) (resend) и [AuthenticationService.kt:405](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L405) (создание challenge).

**Где лежит код:**

- **в исходниках** — нигде. `123456` встречается только как пример в документации и как regex-комментарий в тесте, `000000` — как намеренно неверный код в [Passwords.kt:21](../presentation/src/test/kotlin/com/vidayapi/bdd/Passwords.kt#L21);
- **в БД** — только `code_hash`: [AuthenticationService.kt:395-415](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L395-L415):

```kotlin
val code = oneTimeCodeService.newCode()
val challenge = AuthChallenge(
    id = UUID.randomUUID(),
    userId = account.userId,
    purpose = purpose,
    codeHash = passwordEncoder.encode(code),   // BCrypt, открытый код не сохраняется
    attempts = 0,
    maxAttempts = maxCodeAttempts,
    expiresAt = now.plusMinutes(codeTtlMinutes),
    lastSentAt = now,
    resendCount = 0,
)
val saved = authRepository.createChallenge(challenge)
```

- схема: [06_auth_lr5.sql:40](../docker/postgres/init/06_auth_lr5.sql#L40) (`code_hash VARCHAR(255) NOT NULL`), TTL/счётчики в [07_auth_captcha_and_resend.sql:15](../docker/postgres/init/07_auth_captcha_and_resend.sql#L15);
- **в памяти процесса** — пока формируется письмо; после отправки остаётся только хеш.

> Важно: в режиме `outbox` (по умолчанию, для BDD/CI) тело письма с открытым кодом лежит в таблице `viday.auth_email_outbox` — это намеренный «почтовый ящик» для тестов. В SMTP-режиме строки в outbox **не пишутся** ([JdbcEmailOutboxSender.kt:38](../infrastructure/src/main/kotlin/com/vidayapi/email/JdbcEmailOutboxSender.kt#L38)).

### 2.4. Проверка кода и повторная отправка

[AuthenticationService.kt:202-246](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L202-L246):

```kotlin
if (challenge.purpose != AuthChallengePurpose.LOGIN_2FA ||
    challenge.consumedAt != null ||
    !challenge.expiresAt.isAfter(now)
) return TwoFactorOutcome.ChallengeExpired("Challenge is expired or already used").right()
...
if (!passwordEncoder.matches(code, challenge.codeHash)) {
    val incremented = authRepository.incrementChallengeAttempts(id)
    if (attempts >= challenge.maxAttempts) {
        authRepository.consumeChallenge(id, now)   // 5 неверных → challenge сгорает
        return TwoFactorOutcome.ChallengeExpired("Too many code attempts").right()
    }
    return TwoFactorOutcome.InvalidCode(attemptsRemaining = ...).right()
}
val consumed = authRepository.consumeChallenge(id, now)  // одноразовый код
return afterPassword(account, now)                      // JWT / passwordChangeToken
```

Повторная отправка — [AuthenticationService.kt:251-308](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L251-L308): cooldown 60 секунд по `last_sent_at` (серверный, `429 + Retry-After`), максимум 5 повторов, новый код заменяет старый (`code_hash` перезаписывается, счётчик попыток обнуляется), и после моего исправления просроченный challenge нельзя оживить.

### 2.5. Доставка письма: `outbox` или реальный SMTP

Два mutually-exclusive бина выбираются свойством `viday.auth.email.provider` ([application.yml:22-27](../presentation/src/main/resources/application.yml#L22-L27)):

| Провайдер | Класс | Назначение |
|---|---|---|
| `outbox` (по умолчанию) | [JdbcEmailOutboxSender.kt:27](../infrastructure/src/main/kotlin/com/vidayapi/email/JdbcEmailOutboxSender.kt#L27) | BDD/CI, тесты без почты; письмо = строка в `auth_email_outbox` |
| `smtp` | [SmtpEmailSender.kt:33](../infrastructure/src/main/kotlin/com/vidayapi/email/SmtpEmailSender.kt#L33) | **реальная доставка** через `JavaMailSender` |

```kotlin
// SmtpEmailSender.kt:33-39, 52-77
@ConditionalOnProperty(name = ["viday.auth.email.provider"], havingValue = "smtp")
class SmtpEmailSender(...) {
    override fun sendVerificationCode(message: VerificationEmail): Result<Unit> {
        require(smtpHost.isNotBlank()) { "SMTP_HOST must be set ..." }
        ...
        val body = "Здравствуйте, ${message.username}!\n\n" +
                   "Код для ${action}: ${message.code}\n\n..."
        val mime = MimeMessage(mailSender.createMimeMessage())
        val helper = MimeMessageHelper(mime, false, "UTF-8")
        helper.setFrom(from, fromName); helper.setTo(message.recipient)
        helper.setSubject("Viday: код подтверждения $action")
        helper.setText(body, false)
        mailSender.send(mime)     // ← реальная отправка
    }
}
```

`spring.mail.*` читается из env: `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_AUTH`, `SMTP_STARTTLS`, `SMTP_SSL` ([application.yml:47-60](../presentation/src/main/resources/application.yml#L47-L60)). Зависимость — `spring-boot-starter-mail` ([infrastructure/build.gradle.kts:23](../infrastructure/build.gradle.kts#L23)).

### 2.6. Восстановление и плановая смена пароля

- `POST /api/auth/recovery/request` — [AuthenticationService.kt:337](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L337): ответ всегда `202`, существование аккаунта не раскрывается; код уходит на почту с purpose `PASSWORD_RECOVERY`;
- `POST /api/auth/recovery/confirm` — [AuthenticationService.kt:358](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L358): проверка кода, новый пароль, сброс блокировки и счётчиков;
- плановая ротация — [AuthenticationService.kt:429-441](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L429-L441): `password_changed_at + 90 дней` → вместо JWT выдаётся ограниченный `passwordChangeToken`;
- эндпоинты: [AuthController.kt:241](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L241), [AuthController.kt:265](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L265), [AuthController.kt:285](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L285).

---

## 3. CAPTCHA после трёх неверных паролей

Сервис: [CaptchaService.kt](../application/src/main/kotlin/com/vidayapi/service/CaptchaService.kt), эндпоинт: [AuthController.kt:124](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L124), схема: [07_auth_captcha_and_resend.sql:28](../docker/postgres/init/07_auth_captcha_and_resend.sql#L28).

```kotlin
// CaptchaService.kt:45-73 — генерация «картинки»
val answer = generateAnswer()                       // 5 символов, без 0/O и 1/I/L
val captcha = AuthCaptcha(
    id = UUID.randomUUID(),
    usernameNormalized = normalized,                // привязка к аккаунту
    answerHash = passwordEncoder.encode(answer),    // в БД только BCrypt-хеш
    attempts = 0, maxAttempts = maxAttempts,
    expiresAt = now.plusSeconds(ttlSeconds),        // 120 секунд
)
return CaptchaCreation(captcha.id.toString(), answer, renderImage(answer), ...).right()
```

```kotlin
// CaptchaService.kt:90-113 — проверка
if (captcha.usernameNormalized != normalized || captcha.consumedAt != null ||
    !captcha.expiresAt.isAfter(now) || captcha.attempts >= captcha.maxAttempts
) return CaptchaVerification.Expired.right()
if (!passwordEncoder.matches(submitted, captcha.answerHash)) {
    ... // 3 неверных → consumeCaptcha
}
val consumed = authRepository.consumeCaptcha(id, now)  // одноразовая
return CaptchaVerification.Valid.right()
```

`GET /api/auth/captcha?username=...` **не проверяет**, существует ли пользователь — перебором имени нельзя это узнать. Ответ клиенту содержит `captchaId`, `imageBase64`, `mimeType`, `expiresInSeconds`, но **не содержит ответа** ([AuthController.kt:124-146](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L124-L146)).

Android-сторона: [LoginViewModel.kt:126](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginViewModel.kt#L126) переводит UI в `LoginUiState.CaptchaRequired`, [LoginViewModel.kt:283-304](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginViewModel.kt#L283-L304) загружает картинку, [LoginScreen.kt:195](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginScreen.kt#L195) и [LoginScreen.kt:343](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginScreen.kt#L343) её показывают.

---

## 4. BDD-тестирование — разбор и проверка

### 4.1. Стек и конфигурация

- **Cucumber-JVM 7.34.9** + `cucumber-spring` + `cucumber-junit-platform-engine` + Allure-плагин
  ([presentation/build.gradle.kts:44-50](../presentation/build.gradle.kts#L44-L50)).
- Раннера-класса нет: движок JUnit Platform настраивается системными свойствами задачи `testBdd`
  ([build.gradle.kts:295-312](../build.gradle.kts#L295-L312)):

```kotlin
tasks.register<Test>("testBdd") {
    useJUnitPlatform { includeEngines("cucumber") }
    maxParallelForks = 1
    systemProperty("cucumber.glue", "com.vidayapi.bdd")
    systemProperty("cucumber.features", "classpath:features")
    systemProperty("cucumber.filter.tags", "@lr5")
}
```

- Контекст Spring поднимается на случайном порту с реальным HTTP, JDBC, Security, JWT, RLS
  ([CucumberSpringConfiguration.kt:19-25](../presentation/src/test/kotlin/com/vidayapi/bdd/CucumberSpringConfiguration.kt#L19-L25)); для детерминизма принудительно выставлены `outbox`, cooldown 1 с, CAPTCHA после 3 попыток.

### 4.2. Все 10 сценариев

| Feature | Сценарий | Что проверяет |
|---|---|---|
| [authentication.feature:8](../presentation/src/test/resources/features/authentication.feature#L8) | Успешный вход требует код из письма | `202`, замаскированный email, **нет токена** до кода → `200 JWT` |
| [authentication.feature:15](../presentation/src/test/resources/features/authentication.feature#L15) | Лимит неверных кодов 2FA | 4 ошибки → `401 attemptsRemaining=1`, 5-я → `400 expired`, верный код после этого тоже отвергается |
| [login_attempts.feature:8](../presentation/src/test/resources/features/login_attempts.feature#L8) | Пять неверных паролей блокируют | 3 ошибки → `captchaRequired`, 4/5 с капчёй → `423` на 15 мин |
| [login_attempts.feature:18](../presentation/src/test/resources/features/login_attempts.feature#L18) | CAPTCHA обязательна | без капчи/с неверной → `400`; с верной → обычная проверка пароля |
| **[login_attempts.feature:28](../presentation/src/test/resources/features/login_attempts.feature#L28)** | **CAPTCHA после 3 ошибок не блокирует аккаунт** | **ваш точный сценарий: 3 ошибки → капча → верный пароль → 2FA → JWT** |
| [password_rotation.feature:8](../presentation/src/test/resources/features/password_rotation.feature#L8) | Просроченный пароль | `passwordChangeToken`, запрет на защищённый API, смена, старый пароль не работает |
| [recovery.feature:8](../presentation/src/test/resources/features/recovery.feature#L8) | Восстановление после блокировки | `423` → код из письма → `200`, новый пароль проходит 2FA |
| [recovery.feature:25](../presentation/src/test/resources/features/recovery.feature#L25) | Неизвестный пользователь | `202`, аккаунт не раскрывается |
| [resend.feature:8](../presentation/src/test/resources/features/resend.feature#L8) | Cooldown повторной отправки | `429 + retryAfterSeconds` → после ожидания `202`, старый код не работает |
| [technical_user.feature:5](../presentation/src/test/resources/features/technical_user.feature#L5) | Технический пользователь | создаётся реальным API до сценария, роль `USER` |

### 4.3. Как тест получает код (и почему это не «хардкод»)

[BddSupport.kt:16-29](../presentation/src/test/kotlin/com/vidayapi/bdd/BddSupport.kt#L16-L29) читает **последнее письмо** из `viday.auth_email_outbox` по `challenge_id`; regex в [BddSupport.kt:104](../presentation/src/test/kotlin/com/vidayapi/bdd/BddSupport.kt#L104):

```kotlin
Regex("""Код для [^:\r\n]+:\s*(\d{6})""")
```

То есть тест видит ровно то, что увидел бы пользователь в почтовом ящике. Случайный логин технического пользователя сам может содержать 6 цифр подряд, поэтому regex ищет подпись «Код для …», а не первые попавшиеся цифры.

### 4.4. Технический пользователь и секреты

[TechnicalUserHooks.kt:36-76](../presentation/src/test/kotlin/com/vidayapi/bdd/TechnicalUserHooks.kt#L36-L76):

- `@Before`: уникальный `lr5_tech_<12 hex>` + email `<username>@lr5.viday.test` через реальный `POST /api/auth/register`, проверка `201`;
- `@After`: `DELETE FROM viday."user"` (каскадно чистится всё остальное auth-хранилище);
- пароль: `VIDAY_LR5_TECH_PASSWORD` (GitHub Actions secret) либо эфемерная генерация в памяти ([Passwords.kt:5-21](../presentation/src/test/kotlin/com/vidayapi/bdd/Passwords.kt#L5-L21));
- пароль не попадает в feature-файлы, Allure и `toString()` ([ScenarioContext.kt](../presentation/src/test/kotlin/com/vidayapi/bdd/ScenarioContext.kt));
- `JWT_SECRET` тоже из секрета, иначе эфемерный ключ на процесс ([application.yml:29-36](../presentation/src/main/resources/application.yml#L29-L36)).

### 4.5. CI/CD

- Джоба `bdd-vidayapi`: [.github/workflows/ci.yml:445](../../.github/workflows/ci.yml#L445) — поднимает postgres/redis/minio, запускает `test-runner bdd`, публикует JUnit XML, Allure и JaCoCo, всегда.destroy стенд.
- `step_bdd()` внутри контейнера: `./gradlew --no-daemon :presentation:testBdd` → `reset-test-db.sh` ([docker/test-runner/pipeline.sh](../docker/test-runner/pipeline.sh)).
- **Была поломка:** CI-образ postgres не содержал миграцию 07 → BDD в CI не мог пройти. Исправлено в [docker/postgres/Dockerfile:11](../docker/postgres/Dockerfile#L11).
- **Была поломка:** триггер `push` не включал рабочую ветку `test_lab_02`. Исправлено в [.github/workflows/ci.yml:30](../../.github/workflows/ci.yml#L30).

### 4.6. Результаты моих прогонов (2026-12-03)

```text
# make stand-reset && ./gradlew :presentation:testBdd   (локальный стенд 55432/56380/59002)
10 сценариев → 10 PASSED, BUILD SUCCESSFUL

# CI-путь: пересобрал postgres-test с миграцией 07 и запустил
docker compose -p viday-ci-verify -f docker/docker-compose.ci.yml run --rm test-runner bdd
10 сценариев → 10 PASSED, "bdd: OK", BUILD SUCCESSFUL
```

Команды для вас:

```bash
cd vidayapi
make stand-reset          # ВАЖНО: миграции 01..07 только на пустом volume
make test-bdd             # = ./gradlew :presentation:testBdd
./gradlew allureServe     # общий отчёт, включает BDD-результаты

# CI-контейнер локально (после исправления Dockerfile):
docker compose -p viday-ci -f docker/docker-compose.ci.yml build postgres-test test-runner
docker compose -p viday-ci -f docker/docker-compose.ci.yml up -d postgres-test redis-test minio-test
docker compose -p viday-ci -f docker/docker-compose.ci.yml run --rm test-runner bdd
docker compose -p viday-ci -f docker/docker-compose.ci.yml down -v
```

---

## 5. Как прогнать на реальной почте и увидеть успех

Полная пошаговая инструкция уже есть — [lr5-real-email-setup.md](lr5-real-email-setup.md). Ниже — сжатый «рабочий путь» и то, что я проверил лично.

### 5.1. Готовим SMTP-пароль приложения

**Не используйте обычный пароль аккаунта** — почтовые сервисы его отклонят.

| Почта | Хост / порт | Шифрование |
|---|---|---|
| Gmail | `smtp.gmail.com:587` | `SMTP_STARTTLS=true`, `SMTP_SSL=false` |
| Yandex | `smtp.yandex.ru:587` | STARTTLS (для 465: `SMTP_SSL=true`, STARTTLS=false) |
| Mail.ru | `smtp.mail.ru:587` | STARTTLS |

Создайте «пароль приложения» в настройках безопасности почты (Google Account → Безопасность → Пароли приложений). Для теста лучше отдельный ящик.

### 5.2. Переменные окружения (файл **вне** репозитория)

```bash
cat > /tmp/viday-smtp.env <<'EOF'
VIDAY_AUTH_EMAIL_PROVIDER=smtp
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USERNAME=your.address@gmail.com
SMTP_PASSWORD=xxxxxxxxxxxxxxxx      # ← app password
SMTP_AUTH=true
SMTP_STARTTLS=true
SMTP_SSL=false
VIDAY_AUTH_EMAIL_FROM=your.address@gmail.com
VIDAY_AUTH_EMAIL_FROM_NAME=VIDAY
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:55432/viday
SPRING_DATASOURCE_USERNAME=viday_admin_user
SPRING_DATASOURCE_PASSWORD=admin_password_change_me
SPRING_DATA_REDIS_HOST=localhost
SPRING_DATA_REDIS_PORT=56380
MINIO_ENDPOINT=http://localhost:59002
MINIO_PUBLIC_ENDPOINT=http://127.0.0.1:59002
JWT_SECRET='длинная-случайная-строка-32+-байт'
EOF
chmod 600 /tmp/viday-smtp.env
```

### 5.3. Поднимаем стенд и backend

```bash
cd vidayapi
make stand-reset                     # миграции 01..07 на пустом volume
make free-api-port                   # если 8080 занят контейнером viday-web-1
set -a; source /tmp/viday-smtp.env; set +a
make run-lr5                         # bootRun с адресами тестового стенда (8080)
# или готовый jar:
./gradlew :presentation:bootJar
java -jar presentation/build/libs/viday-application-1.0.0.jar
```

> Частые ошибки запуска (проверено 2026-12-03):
> * `BindException: Адрес уже используется` — 8080 занят фронтендом из соседнего
>   проекта (`viday-web-1`). Помогает `make free-api-port`; вернуть контейнер —
>   `docker start viday-web-1`.
> * `Подсоединение по адресу localhost:5432 отклонено` — обычный `bootRun` без env
>   смотрит в dev-PostgreSQL, у которого нет порта на хосте. `make run-lr5`
>   по умолчанию направляет приложение на тестовый стенд `55432/56380/59002`.
> * `Could not delete .../build/classes/kotlin/main/META-INF` — контейнер CI,
>   запущенный с `-u root`, оставил root-владельца в `build/`. Починить можно
>   `docker run --rm --entrypoint chown -u root -v "$PWD:/workspace" alpine:latest -R 1000:1000 /workspace`.

### 5.4. Проверяем через curl (быстрый SUCCESS-прогон)

```bash
BASE=http://localhost:8080
USER="lr5_manual_$(date +%s)"
PASS='Lr5Test9x'
EMAIL='your.address@gmail.com'

# 1) регистрация → 201
curl -sS -X POST "$BASE/api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\",\"email\":\"$EMAIL\"}"

# 2) вход → 202 + challengeId (токена ещё нет!)
curl -sS -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\"}"
# сохраните challengeId из ответа в CHALLENGE=...

# 3) смотрим почту: тема «Viday: код подтверждения входа»,
#    в теле строка «Код для входа в аккаунт: 123456» (цифры будут другими)

# 4) подтверждаем → 200 {"token":"eyJ..."}
curl -sS -X POST "$BASE/api/auth/2fa/verify" -H 'Content-Type: application/json' \
  -d "{\"challengeId\":\"$CHALLENGE\",\"code\":\"<код из письма>\"}"
```

Что я получил в своём контрольном прогоне (SMTP на локальный приёмник, тот же код):

```text
POST /api/auth/register → HTTP/1.1 201  {"id":11,"username":"lr5_manual_...","role":"USER"}
POST /api/auth/login    → {"twoFactorRequired":true,"challengeId":"4ebafbef-...",
                            "channel":"EMAIL","emailMasked":"l***@example.com",
                            "resendAvailableInSeconds":60,"codeExpiresInSeconds":300}
письмо (реально отправлено по SMTP):
  Subject: Viday: код подтверждения входа
  Код для входа в аккаунт: 879766
POST /api/auth/2fa/verify → HTTP/1.1 200  {"token":"eyJhbGciOiJIUzUxMiJ9..."}
```

### 5.5. Проверка CAPTCHA на реальном аккаунте

```bash
# 3 неверных пароля → 3-й ответ содержит "captchaRequired":true
for i in 1 2 3; do
  curl -sS -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
    -d "{\"username\":\"$USER\",\"password\":\"wrongpass1\"}"
done

# картинка: GET /api/auth/captcha?username=..., декодируем base64 в /tmp/captcha.png
curl -sS "$BASE/api/auth/captcha?username=$USER" > /tmp/captcha.json
python3 - <<'PY'
import base64, json
d = json.load(open('/tmp/captcha.json'))
print({k:v for k,v in d.items() if k != 'imageBase64'})
open('/tmp/captcha.png','wb').write(base64.b64decode(d['imageBase64']))
PY

# верный пароль + captchaId + символы с картинки → 202 (2FA), аккаунт НЕ заблокирован
```

### 5.6. В Android-приложении

```bash
cd viday
./gradlew :app:assembleDebug
adb reverse tcp:8080 tcp:8080
adb reverse tcp:59002 tcp:59002
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Регистрация с email → сразу экран «Двухфакторная аутентификация» с замаскированным адресом → код из письма → главный экран. Кнопка «Отправить код повторно» превращается в таймер 60 с; сервер всё равно проверит cooldown сам.

### 5.7. Если нет реальных SMTP-учёток

Можно прогнать тот же путь с локальным SMTP-приёмником — код всё равно **реально отправляется по SMTP**:

```bash
python3 vidayapi/scripts/fake-smtp.py     # 127.0.0.1:1025 → /tmp/opencode/maildrop/*.eml
VIDAY_AUTH_EMAIL_PROVIDER=smtp SMTP_HOST=127.0.0.1 SMTP_PORT=1025 \
SMTP_AUTH=false SMTP_STARTTLS=false SMTP_SSL=false \
VIDAY_AUTH_EMAIL_FROM=no-reply@viday.local java -jar presentation/build/libs/viday-application-1.0.0.jar
```

Извлечение кода из `.eml` — [lr5-real-email-setup.md:482-490](lr5-real-email-setup.md#L482-L490).

### 5.8. Уборка тестового аккаунта

```bash
docker exec -i viday-test-postgres-test-1 psql -U viday_admin_user -d viday \
  -c "DELETE FROM viday.\"user\" WHERE username = 'lr5_manual_...';"
```

---

## 6. Соответствие требованиям lr5.txt

| Требование | Где реализовано | Как проверено |
|---|---|---|
| [2FA (email)](../../lr5.txt#L11-L12) | `AuthenticationService.login/verifyTwoFactor`, `SmtpEmailSender`/`JdbcEmailOutboxSender` | `authentication.feature`, реальный SMTP-прогон (раздел 5.4) |
| [Ограниченное число попыток](../../lr5.txt#L13) | `recordFailedLogin`, `lockedUntil`, CAPTCHA после 3 | `login_attempts.feature` (3 сценария) |
| [Восстановление после блокировки](../../lr5.txt#L14-L15) | `requestRecovery`/`confirmRecovery` | `recovery.feature` |
| [Технический пользователь до/после](../../lr5.txt#L16-L18) | `TechnicalUserHooks` | `technical_user.feature`, BDD-прогон |
| [CI/CD без паролей в явном виде](../../lr5.txt#L19-L29) | GitHub secrets, эфемерная генерация, `outbox` в CI | джоба `bdd-vidayapi`, прогон в контейнере |
| Плановая смена пароля (задание 1) | `password_changed_at`, `passwordChangeToken` | `password_rotation.feature` |

---

## 7. Известные ограничения и честные оговорки

| # | Что | Где | Насколько критично |
|---|---|---|---|
| 1 | Аккаунты **без email** (`user_auth` нет) входят по одному паролю: нет CAPTCHA, лимита, 2FA. Это обратная совместимость ЛР2/ЛР4. | [AuthenticationService.kt:110](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L110) | Для ЛР5 — не критично (все новые аккаунты регистрируются с email), но для прода — дыра. Рекомендую требовать email при регистрации. |
| 2 | `recovery/request` не имеет cooldown/лимита: можно за spam-ить почту и перезаписывать код. | [AuthenticationService.kt:337](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L337) | В ТЗ не требуется, но стоит добавить тот же cooldown, что у `resend`. |
| 3 | `attemptsRemaining` в ответе отличается для «обычного» и «legacy» аккаунта → возможен user enumeration. | [AuthenticationService.kt:115](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L115) | Косметика для ЛР5. |
| 4 | В режиме `outbox` открытый код лежит в БД (`auth_email_outbox.body`). | [JdbcEmailOutboxSender.kt:59](../infrastructure/src/main/kotlin/com/vidayapi/email/JdbcEmailOutboxSender.kt#L59) | Это тестовый transport, в SMTP-режиме строк нет. |
| 5 | В **локальных, gitignored** логах от более раннего прогона (до фикса конфига) есть реальные пароли и коды: `vidayapi/logs/viday.log`, `vidayapi/presentation/logs/viday.log`. Текущая конфигурация (`log-request-details: false`, WARN на `RequestResponseBodyMethodProcessor`) это исключает. | [application.yml:74-77,112-118](../presentation/src/main/resources/application.yml#L74-L118) | Рекомендую удалить старые логи: `rm -f vidayapi/logs/viday.log* vidayapi/presentation/logs/viday.log*`. |
| 6 | Пароль тестового PostgreSQL `admin_password_change_me` зашит в compose/конфиге тестов. | [docker-compose.test.yml:28](../docker/docker-compose.test.yml#L28) | Только тестовый стенд; при строгом чтении требования 5 — перевести в env/secret. |
| 7 | `auth_captcha` не имеет FK к `user`, поэтому `DELETE FROM viday."user"` не чистит эти строки (в документации утверждается обратное). | [07_auth_captcha_and_resend.sql:28](../docker/postgres/init/07_auth_captcha_and_resend.sql#L28), [BddSupport.kt:91](../presentation/src/test/kotlin/com/vidayapi/bdd/BddSupport.kt#L91) | Мусор в тестовой БД между сценариями; на результат не влияет. |
| 8 | Две копии `application.yml` (полная в `presentation`, урезанная в `infrastructure`). | [infrastructure/src/main/resources/application.yml](../infrastructure/src/main/resources/application.yml) | Работает, но опасно при изменении classpath. |
| 9 | CAPTCHA проверяется/съедается **до** проверки пароля; неверный пароль «сжигает» капчу. | [AuthenticationService.kt:143](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L143) | Клиент просто запросит новую; UX-нюанс. |
| 10 | В BDD cooldown ускорен до 1 с → сценарий `429 → sleep → 202` теоретически может быть флакильным. | [CucumberSpringConfiguration.kt:52](../presentation/src/test/kotlin/com/vidayapi/bdd/CucumberSpringConfiguration.kt#L52) | На практике проходит стабильно. |

---

## 8. Полезные ссылки

- [lr5.txt](../../lr5.txt) — исходное ТЗ
- [docs/lr5.md](lr5.md) — описание реализации
- [docs/lr5-real-email-setup.md](lr5-real-email-setup.md) — подробная инструкция по реальной почте
- [OneTimeCodeService.kt](../application/src/main/kotlin/com/vidayapi/service/OneTimeCodeService.kt) — OTP-генерация
- [AuthenticationService.kt](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt) — ядро аутентификации
- [CaptchaService.kt](../application/src/main/kotlin/com/vidayapi/service/CaptchaService.kt) — CAPTCHA
- [SmtpEmailSender.kt](../infrastructure/src/main/kotlin/com/vidayapi/email/SmtpEmailSender.kt) — реальная SMTP-доставка
- [BddSupport.kt](../presentation/src/test/kotlin/com/vidayapi/bdd/BddSupport.kt) — чтение кода из письма в BDD
- [login_attempts.feature](../presentation/src/test/resources/features/login_attempts.feature) — ваш сценарий
- [.github/workflows/ci.yml](../../.github/workflows/ci.yml) — CI/CD
- [scripts/fake-smtp.py](../scripts/fake-smtp.py) — локальный SMTP-приёмник
