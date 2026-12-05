# Как потестить ЛР5 со своей реальной почтой (практическое руководство)

Этот документ — пошаговая инструкция: **создать аккаунт со своим email, реально получить код письмом и пройти весь сценарий** (вход, CAPTCHA, повторная отправка, блокировка, восстановление).

Содержание:

1. [Что должно получиться](#1-что-должно-получиться)
2. [Шаг 1. Получить SMTP-пароль приложения](#2-шаг-1-получить-smtp-пароль-приложения)
3. [Шаг 2. Задать переменные окружения](#3-шаг-2-задать-переменные-окружения)
4. [Шаг 3. Поднять стенд и backend в SMTP-режиме](#4-шаг-3-поднять-стенд-и-backend-в-smtp-режиме)
5. [Шаг 4. Проверить доставку через curl (быстрый smoke-тест)](#5-шаг-4-проверить-доставку-через-curl)
6. [Шаг 5. Пройти сценарий в Android-приложении](#6-шаг-5-пройти-сценарий-в-android-приложении)
7. [Шаг 6. Проверить CAPTCHA, cooldown и блокировку](#7-шаг-6-проверить-captcha-cooldown-и-блокировку)
8. [Шаг 7. Убрать тестовый аккаунт](#8-шаг-7-убрать-тестовый-аккаунт)
9. [Если нет реальных SMTP-учёток](#9-если-нет-реальных-smtp-учёток)
10. [Диагностика](#10-диагностика)
11. [Безопасность](#11-безопасность)

---

## 1. Что должно получиться

```text
Регистрация (логин + пароль + ваш email)
        │
        ▼
POST /api/auth/login → 202 {challengeId, emailMasked}
        │
        ▼
Реальное письмо на ваш email: «Код для входа в аккаунт: 123456»
        │
        ▼
POST /api/auth/2fa/verify → 200 {token} → вы внутри приложения
```

Если пароль неверный **3 раза**, приложение показывает CAPTCHA. Если неверный
**5 раз**, аккаунт блокируется на 15 минут и снимается кодом восстановления
из письма. Повторную отправку кода можно требовать не чаще, чем раз в 60 секунд —
сервер вернёт `429` с заголовком `Retry-After`, даже если клиентский таймер обмануть.

---

## 2. Шаг 1. Получить SMTP-пароль приложения

**Не используйте пароль от аккаунта почты.** Почтовые сервисы при включённой
двухфакторной защите отклоняют обычный пароль для SMTP. Нужен отдельный
«пароль приложения» / «app password».

### Gmail

1. Зайдите в [Google Account](https://myaccount.google.com/) → **Безопасность**.
2. Включите **Двухэтапную аутентификацию** (если ещё не включена).
3. Найдите **Пароли приложений** (App passwords) → создайте новый → скопируйте
   16-символьный пароль (пробелы в выводе можно убрать).
4. Параметры: `SMTP_HOST=smtp.gmail.com`, `SMTP_PORT=587`, `SMTP_STARTTLS=true`,
   `SMTP_SSL=false`, `SMTP_USERNAME=<ваш>@gmail.com`, `SMTP_PASSWORD=<app password>`.

### Yandex Почта

1. Почта → **Настройки** → **Безопасность** → включите доступ по SMTP для
   сторонних приложений и/или создайте **пароль для приложений**.
2. Параметры: `SMTP_HOST=smtp.yandex.ru`, `SMTP_PORT=587`,
   `SMTP_STARTTLS=true`, `SMTP_SSL=false`, `SMTP_USERNAME=<логин>@yandex.ru`.
   Для порта 465 задайте `SMTP_PORT=465`, `SMTP_SSL=true`, `SMTP_STARTTLS=false`.

### Mail.ru

1. Настройки почты → **Безопасность** → создайте пароль для приложения.
2. Параметры: `SMTP_HOST=smtp.mail.ru`, `SMTP_PORT=587`, `SMTP_STARTTLS=true`,
   `SMTP_SSL=false`, `SMTP_USERNAME=<логин>@mail.ru`.

### Корпоративная почта

Уточните у администратора: хост SMTP, порт, тип шифрования и логин. Часто
требуется VPN или обращение только из внутренней сети.

> **Совет:** для тестов лучше завести отдельный ящик (например, dedicated Gmail)
> и не светить основной почтой в логах и скриншотах.

---

## 3. Шаг 2. Задать переменные окружения

Создайте файл **вне репозитория**, например `/tmp/viday-smtp.env`, и заполните его:

```bash
cat > /tmp/viday-smtp.env <<'EOF'
# Почтовый провайдер: smtp — реальная отправка, outbox — только в БД (тесты)
VIDAY_AUTH_EMAIL_PROVIDER=smtp

# SMTP-подключение (пример для Gmail; для Yandex/Mail.ru замените хост)
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USERNAME=your.address@gmail.com
SMTP_PASSWORD=xxxxxxxxxxxxxxxx   # <<< app password, НЕ пароль аккаунта
SMTP_AUTH=true
SMTP_STARTTLS=true
SMTP_SSL=false

# Отправитель письма. ДОЛЖЕН совпадать с SMTP_USERNAME (особенно mail.ru).
# Опечатка здесь — письма тихо не приходят, хотя API вернёт 202.
VIDAY_AUTH_EMAIL_FROM=your.address@gmail.com
VIDAY_AUTH_EMAIL_FROM_NAME=VIDAY

# Тестовый стенд (порты docker-compose.test.yml)
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:55432/viday
SPRING_DATASOURCE_USERNAME=viday_admin_user
SPRING_DATASOURCE_PASSWORD=admin_password_change_me
SPRING_DATA_REDIS_HOST=localhost
SPRING_DATA_REDIS_PORT=56380
MINIO_ENDPOINT=http://localhost:59002
MINIO_PUBLIC_ENDPOINT=http://127.0.0.1:59002
VIDAY_CONSOLE_ENABLED=false
EOF

# Права только владельцу — файл содержит секрет
chmod 600 /tmp/viday-smtp.env
```

Политика безопасности при желании ужесточается теми же переменными:

```bash
VIDAY_AUTH_TWO_FACTOR_RESEND_COOLDOWN_SECONDS=60   # минимум 1 минута (не уменьшайте в проде)
VIDAY_AUTH_CAPTCHA_AFTER_ATTEMPTS=3
VIDAY_AUTH_MAX_LOGIN_ATTEMPTS=5
VIDAY_AUTH_TWO_FACTOR_TTL_MINUTES=5
JWT_SECRET='some-long-random-secret-32-bytes-minimum'
```

> **Внимание:** `JWT_SECRET` задавайте один и тот же для всех рестартов backend,
> иначе выданные токены перестанут действовать. В CI он хранится в secrets.

> **Важнее всего:** файл надо **`source` в том же самом терминале**, где потом
> запускается backend. Если запустить `make run-lr5` в другом терминале (или через
> IDE), env не подхватится, приложение останется в режиме `outbox` и письма
> будут только ложиться в таблицу БД — на почту не придёт ничего.
> Проверить перед запуском:
>
> ```bash
> echo "$VIDAY_AUTH_EMAIL_PROVIDER"        # должно быть: smtp
> echo "$SMTP_USERNAME"                    # полный адрес почтового ящика
> echo "$VIDAY_AUTH_EMAIL_FROM"            # тот же адрес, без опечаток
> ```

> Для Mail.ru дополнительно: используйте **пароль приложения**, а не пароль
> аккаунта; `SMTP_HOST=smtp.mail.ru`, `SMTP_PORT=587`, STARTTLS=true, SSL=false.
> Отправитель обязан совпадать с тем ящиком, под которым вы логинитесь в SMTP.

---

## 4. Шаг 3. Поднять стенд и backend в SMTP-режиме

### 4.1. Стенд (PostgreSQL / Redis / MinIO)

```bash
cd vidayapi

# Если стенд уже был раньше, пересоздаём volume: миграции 01..07
# выполняются только на пустом data-каталоге
make stand-reset

# Либо, если стенд не менялся: make stand-up
make stand-ps
```

### 4.2. Освободить порт 8080

Проверьте, не занят ли порт dev-фронтендом:

```bash
ss -ltnp | grep :8080
make free-api-port   # = docker stop viday-web-1 (из соседнего проекта), обратно: docker start viday-web-1
```

Android-приложение обращается к `http://127.0.0.1:8080/` через `adb reverse`,
поэтому backend **обязан** слушать 8080.

### 4.3. Запуск backend

Вариант А — Gradle (удобно для разработки):

```bash
cd vidayapi
set -a; source /tmp/viday-smtp.env; set +a
make run-lr5
# (эквивалентно ./gradlew :presentation:bootRun, но с адресами тестового стенда
#  55432/56380/59002 по умолчанию; уже заданные env-переменные не перетираются)
```

Вариант Б — готовый jar (стабильнее для демо):

```bash
cd vidayapi
./gradlew :presentation:bootJar
set -a; source /tmp/viday-smtp.env; set +a
java -jar presentation/build/libs/viday-application-1.0.0.jar
```

Лог должен содержать запуск на порту 8080 и не содержать ошибок SMTP. Проверка:

```bash
curl -i http://localhost:8080/api/health
```

После первого же логина в логе должна появиться строка:

```text
INFO  c.v.email.SmtpEmailSender - Auth email sent via SMTP: recipient=..., purpose=LOGIN_2FA, challenge=...
```

Если вместо неё видите `INFO c.v.email.JdbcEmailOutboxSender - Auth email queued: ...`,
значит env не подхватился — приложение работает в режиме `outbox` и письмо легло
только в БД. Перезапустите backend в том же терминале, где сделали `source`.

> Если приложение падает на старте с `SMTP_HOST must be set ...` — значит
> `VIDAY_AUTH_EMAIL_PROVIDER=smtp` задан, а переменные окружения не подхватились
> (забулькали `source`/`export`).

> Если в логе предупреждение `VIDAY_AUTH_EMAIL_FROM (...) differs from SMTP_USERNAME (...)`,
> исправьте `VIDAY_AUTH_EMAIL_FROM` в `/tmp/viday-smtp.env` на полный адрес ящика
> без опечаток и перезапустите backend.

---

## 5. Шаг 4. Проверить доставку через curl

Это самый быстрый способ убедиться, что письма **реально уходят**, ещё до работы с телефоном.

### 5.1. Регистрация с вашим email

```bash
BASE=http://localhost:8080
USER="lr5_manual_$(date +%s)"
PASS='Lr5Test9x'
EMAIL='your.address@gmail.com'   # <<< ваш реальный ящик

curl -i -X POST "$BASE/api/auth/register" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\",\"email\":\"$EMAIL\"}"
```

Ожидаемо: `201 Created`, тело `{"id":...,"username":"...","role":"USER","token":null}`.
Если `409` — такое имя или email уже заняты.

### 5.2. Вход: сервер требует второй фактор

```bash
curl -i -X POST "$BASE/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"$PASS\"}"
```

Ожидаемо:

```json
{
  "twoFactorRequired": true,
  "challengeId": "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx",
  "channel": "EMAIL",
  "emailMasked": "y***@gmail.com",
  "resendAvailableInSeconds": 60,
  "codeExpiresInSeconds": 300
}
```

Сохраните `challengeId`:

```bash
CHALLENGE='<скопируйте challengeId из ответа>'
```

### 5.3. Смотрим почту

Письмо придёт на ваш ящик (иногда в «Спам», особенно при первом отправлении):

```text
Тема: Viday: код подтверждения входа

Здравствуйте, lr5_manual_...!

Код для входа в аккаунт: 123456

Код действует ограниченное время. Если вы не запрашивали код,
просто проигнорируйте письмо. Никому не сообщайте этот код.
```

### 5.4. Подтверждаем код

```bash
curl -i -X POST "$BASE/api/auth/2fa/verify" \
  -H 'Content-Type: application/json' \
  -d "{\"challengeId\":\"$CHALLENGE\",\"code\":\"123456\"}"
```

Ожидаемо: `200 OK` и `{"token":"eyJhbGciOiJIUzUxMiJ9..."}`. Это и есть конец полного цикла 2FA.

> Код в логах backend не появляется: отключено логирование тел запросов,
> а `SmtpEmailSender` пишет только получателя, purpose и challengeId.

---

## 6. Шаг 5. Пройти сценарий в Android-приложении

### 6.1. Подключение телефона

```bash
cd viday
./gradlew :app:assembleDebug

adb devices                         # устройство должно быть в списке (device)
adb reverse tcp:8080 tcp:8080       # телефон → localhost:8080 хоста
adb reverse tcp:59002 tcp:59002     # MinIO для превью видео
adb reverse --list

adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Если `adb devices` пуст — подключите телефон по USB, включите «Отладку по USB»
и подтвердите отпечаток/разрешение на экране телефона.

### 6.2. Регистрация с email

1. Откройте Viday → **Создать аккаунт**.
2. Введите:
   - имя пользователя (латиницей, например `lr5_phone_<ваши инициалы>`);
   - **свой реальный email** — под полем есть подсказка, что на него придёт код;
   - пароль: минимум 8 символов, хотя бы одна буква и одна цифра.
3. Нажмите **Создать аккаунт**.
4. Сразу откроется экран **«Двухфакторная аутентификация»** с замаскированным
   адресом вида `y***@gmail.com`.
5. Подождите письмо, введите шестизначный код, нажмите **Подтвердить**.
6. После успеха приложение попадает на главный экран.

### 6.3. Повторная отправка кода

На экране 2FA кнопка **«Отправить код повторно»** превращается в таймер
`Повторно через 60 с`. Это только UX; настоящая проверка делается сервером.
Если нажать раньше — придёт `429`, а приложение покажет сообщение и обновит таймер.
Каждый новый код делает предыдущий недействительным.

### 6.4. Вход после перезапуска

Приложение больше не автологинится (это нельзя сделать без второго фактора)
и не хранит пароль в открытом виде. При запуске подставляется сохранённое имя
пользователя; введите пароль → код из письма → вы внутри.

---

## 7. Шаг 6. Проверить CAPTCHA, cooldown и блокировку

### 7.1. CAPTCHA после трёх неверных паролей

**В приложении:** выйдите из аккаунта, введите свой логин и три раза неверный
пароль. На третий раз появится экран «Проверка безопасности» с картинкой.
Введите символы (регистр не важен), нажмите **Войти**. Кнопка
«Обновить картинку» получает новую CAPTCHA, «Вернуться к входу» — откат к логину.

**Через curl** (удобно для проверки статусов):

```bash
USER='lr5_manual_...'
for i in 1 2 3; do
  curl -s -i -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
    -d "{\"username\":\"$USER\",\"password\":\"wrongpass1\"}" | head -1
done
# 1 и 2 → 401 с attemptsRemaining; 3 → 401 с "captchaRequired":true
```

Получить картинку и сохранить её:

```bash
curl -s "$BASE/api/auth/captcha?username=$USER" > /tmp/captcha.json
python3 - <<'PY'
import base64, json
d = json.load(open('/tmp/captcha.json'))
print({k: v for k, v in d.items() if k != 'imageBase64'})
open('/tmp/captcha.png', 'wb').write(base64.b64decode(d['imageBase64']))
PY
file /tmp/captcha.png          # PNG image data, 220 x 80
```

Откройте `/tmp/captcha.png`, введите символы и повторите логин:

```bash
CAPTCHA_ID=$(python3 -c "import json;print(json.load(open('/tmp/captcha.json'))['captchaId'])")
curl -i -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\",\"password\":\"wrongpass1\", \
       \"captchaId\":\"$CAPTCHA_ID\",\"captchaAnswer\":\"ABCD12\"}"
```

Без CAPTCHA сервер ответит `400 {"captchaRequired":true,...}`.
С неверным ответом — тоже `400`; CAPTCHA одноразовая, поэтому после ошибки
нужно запросить новую.

### 7.2. Cooldown повторной отправки

```bash
# Сразу после 202 на логин:
curl -i -X POST "$BASE/api/auth/2fa/resend" -H 'Content-Type: application/json' \
  -d "{\"challengeId\":\"$CHALLENGE\"}"
# → 429, заголовок Retry-After: 53, {"retryAfterSeconds":53}

sleep 65
curl -i -X POST "$BASE/api/auth/2fa/resend" -H 'Content-Type: application/json' \
  -d "{\"challengeId\":\"$CHALLENGE\"}"
# → 202, новое письмо; старый код больше не подходит
```

### 7.3. Блокировка и восстановление

Пять неверных паролей (3, 4 и 5 — с CAPTCHA) дают `423` и `lockedUntil`.
Восстановление:

```bash
curl -i -X POST "$BASE/api/auth/recovery/request" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\"}"
# → 202 (одинаковый ответ для существующего и несуществующего пользователя)

# Из письма «Viday: восстановление доступа» берём код:
curl -i -X POST "$BASE/api/auth/recovery/confirm" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USER\",\"code\":\"123456\",\"newPassword\":\"NewLr5Pass9\"}"
# → 200; блокировка снята, старый пароль не работает
```

---

## 8. Шаг 7. Убрать тестовый аккаунт

Если аккаунт создан через UI/curl и больше не нужен:

```bash
docker exec -i viday-test-postgres-test-1 psql -U viday_admin_user -d viday \
  -c "DELETE FROM viday.\"user\" WHERE username = 'lr5_manual_...';"
```

Связанные записи `user_auth`, `auth_challenge`, `auth_email_outbox`,
`auth_captcha` удалятся каскадом. Для BDD-сценариев уборка выполняется
автоматически хуком `@After` (см. `TechnicalUserHooks.kt`).

---

## 9. Если нет реальных SMTP-учёток

Можно проверять весь HTTP/UI-флоу с локальным SMTP-приёмником. Код всё равно
реально отправляется по SMTP — просто почта оседает на вашей машине.

### Вариант А: Mailpit в Docker

```bash
docker run -d --name viday-mailpit -p 1025:1025 -p 8025:8025 axllent/mailpit
# Web UI: http://localhost:8025
```

```bash
VIDAY_AUTH_EMAIL_PROVIDER=smtp SMTP_HOST=127.0.0.1 SMTP_PORT=1025 \
SMTP_AUTH=false SMTP_STARTTLS=false SMTP_SSL=false \
VIDAY_AUTH_EMAIL_FROM=no-reply@viday.local \
java -jar presentation/build/libs/viday-application-1.0.0.jar
```

Письма видны в UI Mailpit или через `curl http://localhost:8025/api/v1/messages`.

### Вариант Б: минимальный SMTP-сервер на Python

Если Docker-образ не скачивается, в репозитории есть готовый скрипт
[`scripts/fake-smtp.py`](../scripts/fake-smtp.py):

```bash
python3 vidayapi/scripts/fake-smtp.py
# слушает 127.0.0.1:1025, письма складывает в /tmp/opencode/maildrop/*.eml
```

Его полный текст (для понимания):

```python
import asyncio, os, time
DROP_DIR = "/tmp/opencode/maildrop"
os.makedirs(DROP_DIR, exist_ok=True)

async def handle(r, w):
    w.write(b"220 localhost ESMTP fake-smtp\r\n"); await w.drain()
    in_data, data = False, bytearray()
    while True:
        line = await r.readline()
        if not line: break
        if in_data:
            if line == b".\r\n":
                open(f"{DROP_DIR}/mail-{int(time.time()*1000)}.eml", "wb").write(bytes(data))
                data.clear(); in_data = False
                w.write(b"250 queued\r\n"); await w.drain(); continue
            data.extend(line); continue
        cmd = line.decode(errors="replace").strip().upper()
        if cmd.startswith(("EHLO", "HELO")):
            w.write(b"250-localhost\r\n250-8BITMIME\r\n250 OK\r\n")
        elif cmd.startswith(("MAIL FROM", "RCPT TO")):
            w.write(b"250 OK\r\n")
        elif cmd == "DATA":
            w.write(b"354 End with <CRLF>.<CRLF>\r\n"); in_data = True
        elif cmd == "QUIT":
            w.write(b"221 Bye\r\n"); await w.drain(); break
        else:
            w.write(b"250 OK\r\n")
        await w.drain()
    w.close()

async def main():
    server = await asyncio.start_server(handle, "127.0.0.1", 1025)
    print("fake SMTP on 127.0.0.1:1025", flush=True)
    async with server:
        await server.serve_forever()

asyncio.run(main())
```

Письма оседают в `/tmp/opencode/maildrop/*.eml`. Извлечь код:

```bash
python3 - <<'PY'
import email, glob, os, re
path = max(glob.glob('/tmp/opencode/maildrop/*.eml'), key=os.path.getmtime)
body = email.message_from_file(open(path, encoding='utf-8')).get_payload(decode=True).decode()
print(re.search(r'Код для [^:]+:\s*(\d{6})', body).group(1))
PY
```

---

## 10. Диагностика

| Симптом | Причина | Что делать |
|---|---|---|
| `SMTP_HOST must be set when VIDAY_AUTH_EMAIL_PROVIDER=smtp` | не подхватились env | `set -a; source /tmp/viday-smtp.env; set +a` перед запуском |
| `535 Authentication failed` | неверный логин/пароль | используйте **пароль приложения**, `SMTP_USERNAME` — полный email |
| `535 5.7.8 Username and Password not accepted` (Gmail) | обычный пароль вместо app password | создайте App password, включите 2FA в Google Account |
| Таймаут при отправке | неверный порт/шифрование | для 587: STARTTLS=true, SSL=false; для 465: SSL=true, STARTTLS=false |
| Письма нет | режим `outbox` | проверьте `VIDAY_AUTH_EMAIL_PROVIDER=smtp`; в outbox письма лежат в `viday.auth_email_outbox` |
| Письмо в Спам | первый отправитель | добавьте отправителя в контакты, отправьте тестовое письмо ещё раз |
| `429` на resend | cooldown 60 секунд | подождите `Retry-After` (заголовок ответа) |
| `400 Verification challenge expired` | код старше 5 минут или уже использован | залогиньтесь заново, возьмите самый свежий код |
| `400 captchaRequired` | CAPTCHA неверна/просрочена | запросите новую через `GET /api/auth/captcha`, введите за 120 секунд |
| `423 Account locked` | 5 неверных паролей | дождитесь 15 минут или восстановите доступ по коду из письма |
| Телефон не видит API | нет `adb reverse` | `adb reverse tcp:8080 tcp:8080`, backend должен слушать 8080 |
| В BDD письма не приходят | это нормально | BDD использует `outbox` и читает код из БД |

---

## 11. Безопасность

- Открытые коды и ответы CAPTCHA в БД **не хранятся** — только BCrypt-хеши.
- Новый код делает недействительными предыдущие active challenge: старые записи
  помечаются `consumed_at`.
- Cooldown повторной отправки проверяется **сервером**; клиентский таймер нужен
  только для удобства.
- Лимит: 5 неверных паролей → блокировка 15 минут; 5 неверных кодов → challenge
  отклоняется; 3 неверные CAPTCHA → CAPTCHA сгорает; 5 повторных отправок → лимит.
- `recovery/request` и `GET /api/auth/captcha` не раскрывают существование аккаунта.
- Тела запросов не логируются (`spring.mvc.log-request-details: false`),
  SMTP-логгер не пишет код.
- Реальные SMTP-пароли и `JWT_SECRET` хранятся только в переменных окружения /
  секретах CI; в репозитории — только пароли тестового PostgreSQL/Redis/MinIO.
- На телефоне пароль в открытом виде не сохраняется: после 2FA хранится только
  имя пользователя, каждый вход требует свежий код из письма.

> Если вы нашли в логах пароль или код — это баг: проверьте, что
> `spring.mvc.log-request-details: false` и кастомный `RequestLoggingFilter`
> не логирует тела запросов.
