# ЛР5 «на пальцах»: outcome, SMTP, как код отправляется и как сверяется

Этот файл — для того, чтобы стало понятно **без сложных слов**. Просто держим в голове
картинку: сервер — это охранник, письмо — записка, код — одноразовый ключ, а
`outcome` — это то, что охранник ответил.

Если нужны подробности и доказательства — есть [большой отчёт](lr5-verification-report.md).

---

## 1. Словарик (одной фразой на слово)

| Слово | По-простому |
|---|---|
| **outcome** | «исход»: что получилось в итоге. Например: «пусти», «дай код», «не пущу, ты ошибся», «ты заблокирован». |
| **challenge** | «задание»: сервер создал записку с кодом и запомнил её номер (`challengeId`). Пока не покажешь код — не пройдёшь. |
| **hash (хеш)** | «запечатанный отпечаток». По нему нельзя прочитать код, но можно проверить, подходит он или нет. У нас это BCrypt. |
| **SMTP** | «почтальон для программ». Сервер не пишет письмо рукой, а отдаёт его почтовому серверу, и тот доставляет его человеку. |
| **outbox** | «ящик вместо почтальона». Письмо не уходит наружу, а просто ложится в таблицу БД. Нужно для тестов. |
| **JWT / token** | «пропуск». После удачной проверки кода сервер выдаёт пропуск, и приложение показывает данные. |

---

## 2. Outcome — это просто ответ сервера

Представьте, что вы подходите к охраннику. Он может ответить только одним из
нескольких вариантов. Вот эти варианты и называются **outcome**.

В коде они перечислены в [AuthOutcomes.kt](../application/src/main/kotlin/com/vidayapi/service/AuthOutcomes.kt):

```kotlin
sealed interface LoginOutcome {          // ответ на «ввожу пароль»
    data class Authenticated(...)          // «пустил, вот пропуск»
    data class TwoFactorRequired(...)      // «пароль верный, но дай ещё код из письма»
    data class InvalidCredentials(...)     // «пароль не подошёл, осталось N попыток»
    data class CaptchaRequired(...)        // «хватит угадывать — сначала покажи картинку»
    data class Locked(...)                 // «ты заблокирован до такого-то времени»
    data class PasswordChangeRequired(...) // «пароль старый, сначала смени его»
}
```

`sealed interface` — это просто «закрытый список вариантов». Сервер **не может**
вернуть что-то шестое, чего в списке нет. Поэтому забыть какой-то случай невозможно.

### Зачем это нужно

Outcome — это «внутренний ответ». Контроллер берёт его и превращает в обычный HTTP-ответ:

| Что сказал сервер внутри (outcome) | Что видит приложение | Что видит человек |
|---|---|---|
| `Authenticated` | `200 + token` | «Вы внутри» |
| `TwoFactorRequired` | `202 + challengeId` | «Проверьте почту» |
| `InvalidCredentials` | `401 + attemptsRemaining` | «Неверный пароль, осталось 2 попытки» |
| `CaptchaRequired` | `400 + captchaRequired=true` | «Введите символы с картинки» |
| `Locked` | `423 + lockedUntil` | «Аккаунт заблокирован до …» |
| `TwoFactorOutcome.InvalidCode` | `401 + attemptsRemaining` | «Неверный код» |
| `ResendOutcome.TooSoon` | `429 + Retry-After` | «Подождите перед повторной отправкой» |

Перевод делает [AuthController.kt](../presentation/src/main/kotlin/com/vidayapi/controller/AuthController.kt#L66).
То есть **outcome — это «что решили», а HTTP-код — это «как это передали по сети»**.

Есть ещё `Result<...>` — это обёртка: либо «получилось, вот outcome», либо «ошибка» (БД недоступна,
почта не отправилась). Проще: `Result` — это конверт, `outcome` — письмо внутри.

---

## 3. SMTP — это просто почтальон

Когда сервер хочет отправить код, он **не отправляет письмо сам**. Он отдаёт его
почтовому серверу по протоколу SMTP. Это как сдать письмо в почтовый ящик:
дальше его везёт почтальон.

Чтобы это работало, нужны 4 вещи ([application.yml:47-60](../presentation/src/main/resources/application.yml#L47-L60)):

| Что | Пример | Зачем |
|---|---|---|
| `SMTP_HOST` | `smtp.gmail.com` | адрес почтового сервера |
| `SMTP_PORT` | `587` | дверь, через которую отдаём письмо |
| `SMTP_USERNAME` | `vasya@gmail.com` | логин |
| `SMTP_PASSWORD` | **пароль приложения** | не обычный пароль аккаунта! |

Плюс `SMTP_STARTTLS=true` — это «шифрованная машина»: письмо не видно по дороге.

Отправляет письмо [SmtpEmailSender.kt](../infrastructure/src/main/kotlin/com/vidayapi/email/SmtpEmailSender.kt#L52):

```kotlin
helper.setFrom(from, fromName)          // от кого
helper.setTo(message.recipient)        // кому
helper.setSubject("Viday: код подтверждения входа")
helper.setText(body, false)            // текст с кодом
mailSender.send(mime)                  // ← отдать почтальону
```

### Важное отличие: `smtp` против `outbox`

Включено переключателем `VIDAY_AUTH_EMAIL_PROVIDER`:

- `outbox` (по умолчанию) — письмо **не уходит**, а ложится в таблицу `viday.auth_email_outbox`.
  Так делают тесты: тест заходит в БД и читает код оттуда, как из почтового ящика.
- `smtp` — письмо **реально уходит** на вашу почту. Включите его, чтобы увидеть код в Gmail/Yandex.

В `smtp`-режиме в `outbox` ничего не пишется. Оба варианта — разные реализации
одного и того же «порта» `EmailSenderPort`, то есть серверу всё равно, кто именно доставляет.

---

## 4. Как код ОТПРАВЛЯЕТСЯ (по шагам)

Допустим, вы зарегистрировались с email и нажали «Войти».

**Шаг 1.** Сервер понимает, что у аккаунта есть email → значит нужен второй фактор.
В БД есть запись `user_auth` с полем `two_factor_enabled = true`
([JdbcAuthRepository.kt:123](../infrastructure/src/main/kotlin/com/vidayapi/repository/JdbcAuthRepository.kt#L123)).

**Шаг 2.** Сервер создаёт «задание» (`challenge`) с номером `challengeId`.
Внутри задания: когда истечёт (5 минут), сколько раз можно ошибиться (5), и **хеш кода**.

**Шаг 3.** Сам код придумывает не человек и не константа в коде, а библиотека
`dev.samstevens.totp` (реальный RFC 6238) — [OneTimeCodeService.kt](../application/src/main/kotlin/com/vidayapi/service/OneTimeCodeService.kt#L28):

```kotlin
val secret = secretGenerator.generate()                       // случайный секрет
return codeGenerator.generate(secret, timeProvider.time)      // 6 цифр
```

**Шаг 4.** Код **не сохраняется в открытом виде**. В БД уходит только отпечаток:

```kotlin
codeHash = passwordEncoder.encode(code)   // BCrypt-хеш
```

То есть даже если кто-то откроет БД, он не увидит код — увидит набор символов,
из которого код нельзя прочитать.

**Шаг 5.** Код кладут в «конверт» `VerificationEmail` и отдают почтовому провайдеру
([AuthenticationService.kt:395](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L395)):

```kotlin
emailSender.sendVerificationCode(
    VerificationEmail(recipient = account.email, username = ..., code = code, ...)
)
```

**Шаг 6.** Почтальон (SMTP) доставляет письмо:

```text
Тема: Viday: код подтверждения входа

Здравствуйте, vasya!

Код для входа в аккаунт: 483912

Никому не сообщайте этот код.
```

**Шаг 7.** Приложение получает ответ `202` и показывает экран:
«Код отправлен на в***@gmail.com», поле для 6 цифр и кнопку «Отправить повторно»
([LoginUiState.kt:10](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginUiState.kt#L10),
[LoginScreen.kt:240](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginScreen.kt#L240)).

**Шаг 8.** Если письмо не пришло — кнопка «Отправить повторно». Сервер не верит
клиентскому таймеру: он сам смотрит, прошло ли 60 секунд, и вернёт `429`, если рано.

---

## 5. Как код СВЕРЯЕТСЯ

Вы вводите 6 цифр и нажимаете «Подтвердить». Дальше сервер делает 6 проверок
([AuthenticationService.kt:202](../application/src/main/kotlin/com/vidayapi/service/AuthenticationService.kt#L202)):

| Проверка | Если плохо |
|---|---|
| 1. Есть ли задание с таким `challengeId`? | `400 Challenge expired` |
| 2. Это задание именно для входа (не для смены пароля)? | `400` |
| 3. Не использовано ли оно уже? | `400` |
| 4. Не прошло ли 5 минут? | `400` |
| 5. Не ошиблись ли 5 раз? | `400` |
| 6. Подходит ли код? Сравнение идёт **с хешем**, не с открытым кодом: `passwordEncoder.matches(code, codeHash)` | `401`, осталось N попыток |

Если всё хорошо:

```kotlin
authRepository.consumeChallenge(id, now)   // задание сгорает — код больше не работает
return TwoFactorOutcome.Authenticated(jwtService.generateToken(...))
```

Ключевые моменты простыми словами:

- **Код одноразовый.** После успеха задание помечается «израсходованным».
- **Код не лежит в исходниках.** Нет строчки `val CODE = "123456"`. Генератор создаёт новые цифры каждый раз.
- **В БД не лежит открытый код.** Лежит только BCrypt-отпечаток.
- **5 неверных → задание сгорает.** Даже правильный код после этого уже не пройдёт.
- **Новый код убивает старый.** При повторной отправке отпечаток перезаписывается.

---

## 6. CAPTCHA — та же идея, только картинка

CAPTCHA нужна, чтобы злоумышленник не мог просто перебрать 5 паролей и
заблокировать чужой аккаунт.

Как это выглядит для человека:

```text
1. Три раза неверный пароль
   → сервер: 401, в ответе captchaRequired = true
2. Приложение само загружает картинку (GET /api/auth/captcha)
   → показывает экран «Проверка безопасности» с PNG и полем ввода
3. человек вводит 5 символов с картинки и свой пароль
4. сервер: картинка верная → проверяет пароль → 202 → код из письма → 200 JWT
```

Внутри картинки — тот же «отпечаток»: в БД лежит `answer_hash` (BCrypt),
а открытый ответ живет только в картинке и в памяти процесса
([CaptchaService.kt](../application/src/main/kotlin/com/vidayapi/service/CaptchaService.kt#L45)).
Картинка одноразовая, живёт 120 секунд, даёт 3 попытки.

### Где это в приложении

| Что | Файл |
|---|---|
| Решение «показать капчу» | [LoginViewModel.kt:126](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginViewModel.kt#L126) |
| Загрузка картинки | [LoginViewModel.kt:283](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginViewModel.kt#L283) |
| Рисует картинку на экране | [LoginScreen.kt:325](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginScreen.kt#L325) |
| HTTP-вызовы | [ApiService.kt:19](../../viday/data/src/main/java/com/snowkey/viday/api/ApiService.kt#L19) |
| Разбор `captchaRequired` из ответа | [AuthRepositoryImpl.kt:190](../../viday/data/src/main/java/com/snowkey/viday/repository/AuthRepositoryImpl.kt#L190) |

Небольшая деталь, которую я исправил: после неверного пароля с верной капчёй
теперь нельзя случайно отправить ту же капчу второй раз — она сразу выбрасывается
из памяти [LoginViewModel.kt:104](../../viday/app/src/main/java/com/snowkey/viday/presentation/loginScreen/LoginViewModel.kt#L104).

---

## 7. Почему аккаунт не блокируется на капче

Потому что это разные ступени:

```text
ошибка 1 → «неверный пароль», можно ещё
ошибка 2 → «неверный пароль», можно ещё
ошибка 3 → «теперь только с картинкой», но аккаунт живой
верный пароль + картинка → обнуляем счётчик → 2FA → код → пропуск
ошибка 4 и 5 (уже с картинкой) → временная блокировка на 15 минут
```

То есть на третьей ошибке включается **дополнительная проверка**, а не тюрьма.
Если же человек всё-таки ошибся 5 раз, блокировка **временная** и снимается кодом
восстановления из письма. Это ровно то, что требует [lr5.txt](../../lr5.txt).

---

## 8. Как потрогать руками за 2 минуты

```bash
# 1. Включить реальную почту (env-файл вне репозитория)
VIDAY_AUTH_EMAIL_PROVIDER=smtp SMTP_HOST=smtp.gmail.com SMTP_PORT=587 \
SMTP_USERNAME=you@gmail.com SMTP_PASSWORD='пароль-приложения' \
VIDAY_AUTH_EMAIL_FROM=you@gmail.com java -jar presentation/build/libs/viday-application-1.0.0.jar

# 2. Зарегистрироваться
curl -X POST localhost:8080/api/auth/register -H 'Content-Type: application/json' \
  -d '{"username":"vasya_test","password":"Lr5Test9x","email":"you@gmail.com"}'

# 3. Войти → 202 challengeId (пропуска ещё нет!)
curl -X POST localhost:8080/api/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"vasya_test","password":"Lr5Test9x"}'

# 4. Взять 6 цифр из письма и подтвердить → 200 token
curl -X POST localhost:8080/api/auth/2fa/verify -H 'Content-Type: application/json' \
  -d '{"challengeId":"...","code":"..."}'
```

Подробная инструкция для Gmail/Yandex/Mail.ru и для телефона —
[lr5-real-email-setup.md](lr5-real-email-setup.md).

---

## 9. Частые вопросы

**«А если я потерял код?»** — нажмите «Отправить повторно». Старый код перестанет
действовать, новый придёт на ту же почту. Не чаще раза в 60 секунд.

**«А если письмо в спаме?»** — проверьте папку «Спам» и добавьте отправителя в контакты.

**«Почему не пускает после 3 ошибок, хотя пароль верный?»** — потому что теперь
нужна картинка. Введите символы с неё и нажмите «Войти» ещё раз.

**«Код хранится где-то на сервере?»** — только в виде BCrypt-отпечатка;
открытый код был лишь в письме и в памяти на момент отправки.

**«Зачем BDD-тесты, если всё и так понятно?»** — чтобы проверять именно описанные
сценарии автоматически: 3 ошибки → капча → верный пароль → 2FA → JWT,
а также лимит попыток, блокировку и восстановление. Список сценариев —
в [большом отчёте](lr5-verification-report.md#42-все-10-сценариев).
