#!/usr/bin/env bash
# =============================================================================
# Обёртка над ./gradlew с повторами — устойчивость к транзиентным сетевым сбоям
# при скачивании артефактов/плагинов с Maven Central / gradlePluginPortal
# (HTTP 429 "Too Many Requests", обрывы соединения) на общих IP CI-раннеров.
#
# Почему не только Gradle-свойства: org.gradle.internal.repository.max.tentatives
# покрывает резолвинг зависимостей, но НЕ резолвинг плагинов (buildscript
# classpath), который падает с 429 ещё до применения этих настроек.
#
# Повторяем ТОЛЬКО при сетевых/429-ошибках — реальные падения тестов НЕ
# перезапускаются. Число попыток: GRADLE_RETRY_MAX (по умолчанию 6),
# пауза: GRADLE_RETRY_DELAY секунд (по умолчанию 30, растёт на +15с за
# каждую следующую попытку). 429 от Maven Central на общих IP CI-раннеров
# может держаться 2-5 минут.
#
# Используется контейнером test-runner (docker/test-runner/pipeline.sh).
# =============================================================================
set -uo pipefail

max="${GRADLE_RETRY_MAX:-6}"
delay="${GRADLE_RETRY_DELAY:-30}"
net_re='429|Too Many Requests|Could not (GET|HEAD|download|resolve|parse|load)|Connection (reset|refused)|Read timed out|SocketTimeout|Unable to load|Temporary failure in name resolution'

attempt=1
while true; do
  log="$(mktemp)"
  ./gradlew --no-daemon --console=plain "$@" 2>&1 | tee "$log"
  rc="${PIPESTATUS[0]}"
  if [ "$rc" -eq 0 ]; then
    rm -f "$log"
    exit 0
  fi
  # Повторяем только сетевые/429-сбои и только пока не исчерпаны попытки.
  if [ "$attempt" -ge "$max" ] || ! grep -Eqi "$net_re" "$log"; then
    rm -f "$log"
    exit "$rc"
  fi
  rm -f "$log"
  attempt=$((attempt + 1))
  echo "gradlew failed (transient network/429); retry ${attempt}/${max} in ${delay}s: $*" >&2
  sleep "$delay"
  # Экспоненциальное увеличение паузы: 30с, 45с, 60с, 75с, 90с…
  delay=$((delay + 15))
done
