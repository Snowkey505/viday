#!/usr/bin/env bash
# =============================================================================
# Установка Android SDK в CI (GitHub Actions, джобы build/unit приложения viday).
#
# Образ eclipse-temurin (JDK) НЕ содержит Android SDK, а :app:testDebugUnitTest
# и :data:testDebugUnitTest требуют android.jar (platforms;android-36) и
# build-tools. Скрипт идемпотентен: если cmdline-tools уже установлены —
# повторная загрузка не выполняется (ускоряет прогоны, SDK кэшируется через
# actions/cache: viday/.android-sdk/).
#
# Переменные (значения по умолчанию соответствуют .github/workflows/ci.yml):
#   ANDROID_HOME        — каталог SDK (по умолчанию $HOME/.android-sdk);
#   ANDROID_PLATFORM    — платформа (по умолчанию android-36);
#   ANDROID_BUILD_TOOLS — build-tools (по умолчанию 36.0.0).
# =============================================================================
set -euo pipefail

ANDROID_HOME="${ANDROID_HOME:-$HOME/.android-sdk}"
export ANDROID_HOME
export ANDROID_SDK_ROOT="$ANDROID_HOME"

PLATFORM="${ANDROID_PLATFORM:-android-36}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-36.0.0}"
CMDLINE_VERSION="11076708" # commandlinetools-linux-11076708_latest.zip

# curl/unzip могут отсутствовать в минимальном JDK-образе
command -v curl >/dev/null 2>&1 || { apt-get update && apt-get install -y --no-install-recommends curl unzip; }
command -v unzip >/dev/null 2>&1 || { apt-get update && apt-get install -y --no-install-recommends unzip; }

# Повторяем сетевые операции: раннеры GitHub периодически ловят транзиентные
# обрывы при скачивании с dl.google.com (curl (92), HTTP/2 INTERNAL_ERROR и т.п.).
retry() {
  local attempt=1 max=5
  until "$@"; do
    if [ "$attempt" -ge "$max" ]; then
      echo "Command failed after ${attempt} attempts: $*" >&2
      return 1
    fi
    attempt=$((attempt + 1))
    echo "Retry ${attempt}/${max} in 5s: $*" >&2
    sleep 5
  done
}

mkdir -p "$ANDROID_HOME/cmdline-tools"

if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "==> Downloading Android cmdline-tools (${CMDLINE_VERSION})..."
  # --http1.1: dl.google.com иногда рвёт HTTP/2-поток
  #   ("curl: (92) HTTP/2 stream ... INTERNAL_ERROR").
  # --retry*: гасим транзиентные сетевые сбои раннера.
  curl -fsSL \
    --http1.1 \
    --retry 5 --retry-all-errors --retry-delay 5 \
    --connect-timeout 30 \
    "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_VERSION}_latest.zip" \
    -o /tmp/android-cmdline-tools.zip
  unzip -q /tmp/android-cmdline-tools.zip -d "$ANDROID_HOME/cmdline-tools"
  mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -f /tmp/android-cmdline-tools.zip
fi

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

echo "==> Accepting SDK licenses..."
yes | "$SDKMANAGER" --licenses >/dev/null || true

echo "==> Installing platform-tools, platforms;${PLATFORM}, build-tools;${BUILD_TOOLS}..."
retry "$SDKMANAGER" --install "platform-tools" "platforms;${PLATFORM}" "build-tools;${BUILD_TOOLS}"

# ---- Эмулятор + системный образ (только для device-джобы, INSTALL_EMULATOR=1) ----
# Требование 7: instrumented-тесты гоняются на эмуляторе. Образ ставим ЗДЕСЬ,
# а не внутри reactivecircus/android-emulator-runner: установка идемпотентна,
# кэшируется вместе с SDK (actions/cache: viday/.android-sdk/) и не съедает
# boot-таймаут эмулятора первичной загрузкой ~1.7 ГБ.
if [ "${INSTALL_EMULATOR:-0}" = "1" ]; then
  EMULATOR_API="${ANDROID_EMULATOR_API:-30}"
  # aosp_atd (Android Test Device) — облегчённый образ для headless-CI: на
  # GitHub-hosted Linux-раннерах нет KVM, и только ATD реально загружается
  # в программном режиме (TCG) в пределах boot-таймаута.
  EMULATOR_TARGET="${ANDROID_EMULATOR_TARGET:-aosp_atd}"
  echo "==> Installing emulator + system-images;android-${EMULATOR_API};${EMULATOR_TARGET};x86_64..."
  yes | "$SDKMANAGER" --licenses >/dev/null || true
  retry "$SDKMANAGER" --install "emulator" "system-images;android-${EMULATOR_API};${EMULATOR_TARGET};x86_64"
fi

echo "==> Android SDK ready at $ANDROID_HOME"