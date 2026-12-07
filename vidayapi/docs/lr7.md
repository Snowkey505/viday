# ЛР7 — статический анализ, code style, pre-commit и CI

> Оба проекта: мобильное приложение `viday/` и бэкенд `vidayapi/`.
> Аналогичные лабораторные: [lr6-complete-guide.md](lr6-complete-guide.md),
> [lr6-tracing-explained.md](lr6-tracing-explained.md).

## 1. Что именно внедрено

| Требование ЛР7 | Реализация | Где |
|---|---|---|
| 1a. Cyclomatic Complexity | detekt 1.23.8, правило `CyclomaticComplexMethod`, `threshold: 10`. | `viday/config/detekt/detekt.yml`, `vidayapi/config/detekt/detekt.yml` |
| 1b. Halstead Complexity | Свой лексический анализатор: `n1/N1`, `n2/N2`, `V`, `D`, `E` **на каждую функцию**; порог `V <= 6200`. | `quality/halstead_check.py` (общий для обоих проектов) |
| 2. Code style | `detekt-formatting` 1.23.8 — встроенный ktlint 0.50.0 ruleset, официальный Kotlin style. | `build.gradle.kts` обоих проектов (`detektPlugins`) |
| 3. Проверки перед коммитом | git-hook `.githooks/pre-commit`, запускает `detekt halsteadCheck` в обоих проектах; `--no-verify` работает стандартно. | `.githooks/pre-commit`, `scripts/install-quality-hooks.sh` |
| 4. Проверки в CI до тестов | Джоб `static-analysis` без `needs`; `unit-viday`, `unit-vidayapi`, `integration-vidayapi`, `tracing-vidayapi` получили `needs: [..., static-analysis]`. | `.github/workflows/ci.yml` |

**Почему detekt и в бэкенд тоже:** это Kotlin/JVM, detekt полностью поддерживает
 JVM-модули, а `detekt-formatting` даёт тот же ktlint-стиль, что и в мобильном
 проекте. Один инструмент на оба проекта = одинаковые отчёты и пороги.

**Почему свой Halstead-анализатор:** у detekt 1.23.8 нет готового правила
 Холстеда. Скрипт считает метрики по токенам Kotlin (ключевые слова/пунктуация —
 операторы, идентификаторы/литералы — операнды; вызов `foo(...)` — оператор),
 группирует по функциям и падает при превышении порога. Порог 6200 выставлен
 по текущему коду (максимум: мобильный ~4997, бэкенд ~5871) — легаси проходит,
 а новая «раздутая» функция уже нет. В отчёте `build/reports/halstead.json`
 лежат все функции и их метрики.

## 2. Конфиги

`viday/config/detekt/detekt.yml` и `vidayapi/config/detekt/detekt.yml` идентичны по смыслу:

```yaml
build:
  maxIssues: 0            # любая находка = fail
config:
  validation: true
  warningsAsErrors: true
complexity:
  active: true
  CyclomaticComplexMethod:
    threshold: 10         # требование ЛР7
formatting:
  active: true            # ktlint style
```

Исключение в бэкенде: `InMemoryPostgresDataSource.kt` (unit-test fake JDBC)
исключён из Cyclomatic-правила — его `when`-диспетчеры на 20–26 методов
интерфейса не являются бизнес-логикой.

## 3. Что починено в коде (чтобы пройти порог 10)

Все изменения — рефакторинг без изменения поведения.

### Бэкенд `vidayapi`

| Файл | Было → стало | Приём |
|---|---|---|
| `application/.../AuthenticationService.kt` | register 10, authenticate 20, verifyTwoFactor 18, resend 13, confirmRecovery 13 | helper'ы `validateRegistrationEmail`, `captchaGate`, `wrongPasswordGate`, `twoFactorGate`, `completeTwoFactor`, `validateResendChallenge`, `validateRecoveryCode` |
| `application/.../CaptchaService.kt` | verify 15 | `parseCaptchaId`, `normalizeAnswer`, `isUsable`, `wrongAnswer` |
| `benchmark/.../BenchmarkRunner.kt` | fromArgs 25 | `consumeFlag`, `applyIntFlag`, `applyStringFlag`, `applyIntEnv`, `applyStringEnv` |
| `benchmark/.../Reporter.kt` | markdown 18, html 21 | `appendDirectionMarkdown`, `appendCaseMarkdown`, `appendScenarioHtml`, `appendCaseCardsHtml`, `appendChartPairHtml`, `appendOverlayHtml` |
| `infrastructure/.../FFmpegVideoProcessor.kt` | analyze 10 | `parseMetadata` |
| `loadtest/.../UserSession.kt` | execute 37 | `performAction`, `executeReadAction`, `executeWriteAction`, `injectErrors` |
| `loadtest/.../LoadRunner.kt` | run 12 | `launchWorker`, `launchScheduler` |
| `presentation/.../ConsoleUi.kt` | run 19, dispatch 15 | `printMenu`, `dispatchFirstHalf`, `dispatchSecondHalf` |
| `presentation/.../Lr6FileSpanExporter.kt` | spanToJson 10 | `appendAttributes`, `appendEvents` |

### Мобильное `viday`

| Файл | Было → стало | Приём |
|---|---|---|
| `app/.../toErrorMessageId.kt` | 13 | таблица `AUTH_ERROR_MESSAGES` вместо `when` |
| `app/.../VidayBottomNavigationBar.kt` | 12 | `isDestinationSelected`, `navigateTo`, `navigationIcon` |
| `app/.../VideoScreen.kt` | 13 | `VideoStatePlaceholder` |
| `app/.../VideosScreen.kt`, `PlaylistScreen.kt` | 10 | `showErrorSnackbar` |
| `app/.../LoginViewModel.kt`, `SignUpViewModel.kt` | 12–14 | `enterTwoFactor`, `handleVerifyResponse`, `handleResendResponse`, `applyResendOk` |
| `data/.../AuthRepositoryImpl.kt`, `PlaylistRepositoryImpl.kt`, `UserRepositoryImpl.kt` | 10–16 | `authFailure`, `loginResult`, `loginSuccess`, `loginHttpError`, `resendResult`, `resendTooSoon`, `verifySuccess`, `playlistFailure`, `userFailure` |

## 4. Как запускать

```bash
cd viday
./gradlew --no-daemon detekt halsteadCheck
cd ../vidayapi
./gradlew --no-daemon detekt halsteadCheck
```

Установка хука (один раз на клоне):

```bash
cd /home/ps/Git/viday
bash scripts/install-quality-hooks.sh
# проверка: git config --get core.hooksPath  →  .githooks
```

Обход хука — только осознанно: `git commit --no-verify`.

## 5. CI

Джоб `static-analysis` (`.github/workflows/ci.yml`):

1. checkout + кэш Gradle;
2. Install Android SDK (нужен для конфигурации AGP в мобильном проекте);
3. `cd viday && ./gradlew detekt halsteadCheck`;
4. `cd vidayapi && ./gradlew detekt halsteadCheck`;
5. загрузка артефакта `lr7-static-analysis` (HTML/XML/SARIF отчёты detekt + `halstead.json`).

Тестовые джобы (`unit-viday`, `unit-vidayapi`, `integration-vidayapi`,
`tracing-vidayapi`) зависят от `static-analysis`, то есть **не запускаются, если
статический анализ не прошёл**. Остальные джобы зависят от них транзитивно.

**Нюанс ветки:** workflow триггерится на push в `main`/`master`/`test_lab_02`,
на **PR в `main` из любой ветки** и на `workflow_dispatch`. У `pull_request`
убрал `paths`-фильтр: он пропускал ПР, где менялись только `quality/`,
`.githooks/`, `scripts/` или `README.md`. Типы события: `opened`, `synchronize`,
`reopened`, `ready_for_review` — повторный push в ветку ПР тоже перезапускает CI.

## 6. Отчёты

- `viday/**/build/reports/detekt/detekt.{html,xml,md,sarif}`
- `vidayapi/**/build/reports/detekt/detekt.{html,xml,md,sarif}`
- `viday/build/reports/halstead.json`, `vidayapi/build/reports/halstead.json`

## 7. Проверено локально

- `./gradlew detekt` в обоих проектах — BUILD SUCCESSFUL, 0 finding'ов.
- `./gradlew halsteadCheck` в обоих проектах — BUILD SUCCESSFUL (791 функция в бэке, 270 в мобильном).
- `.githooks/pre-commit` — полный прогон прошёл, коммит разрешён.
- `.github/workflows/ci.yml` — YAML валиден, 13 джоб, зависимости без циклов.
- `--no-verify` обрабатывается самим Git: hook не вызывается.
