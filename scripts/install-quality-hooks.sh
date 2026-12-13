#!/usr/bin/env bash
# ЛР7 — установка git-хука статического анализа для этого репозитория.
set -euo pipefail
cd "$(dirname "$0")/.."

chmod +x .githooks/pre-commit
git config core.hooksPath .githooks
echo "Готово: pre-commit hook установлен (.githooks/pre-commit)."
echo "Проверка: git config --get core.hooksPath"
echo "Обход (только осознанно): git commit --no-verify"
