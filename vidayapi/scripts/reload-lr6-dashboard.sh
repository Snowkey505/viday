#!/usr/bin/env bash
# Update only the LR6 dashboard, without restarting containers or touching PostgreSQL.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
url="${GRAFANA_URL:-http://localhost:3000}"
user="${GRAFANA_USER:-admin}"
password="${GRAFANA_PASSWORD:-admin}"
python3 scripts/generate-lr6-dashboard.py
curl -fsS --connect-timeout 5 --max-time 30 -u "$user:$password" \
  -H 'Content-Type: application/json' \
  --data-binary @docker/grafana/provisioning/dashboards/lr6.json \
  "$url/api/dashboards/db"
printf '\nLR6 dashboard updated: %s/d/loadtest-lr6\n' "$url"
