#!/usr/bin/env python3
"""ЛР6 — проверить все SQL-панели дашборда loadtest-lr6 через Grafana API.

Имитирует подстановку переменных $mode/$scenario/$variant/$run и показывает
панели с ошибкой SQL или без строк. Панели чужого режима ожидаемо пусты.

Использование:
  python3 scripts/probe-lr6-dashboard.py compare soak '*'
  python3 scripts/probe-lr6-dashboard.py detail ramp off-default lr6-final-ramp-off-default
"""
import json
import subprocess
import sys
import time

URL = "http://localhost:3000/api/ds/query"
CREDS = "admin:admin"
FROM = "now-90d"
DASH = "docker/grafana/provisioning/dashboards/lr6.json"


def query(sql, fmt):
    payload = {
        "queries": [{
            "refId": "A",
            "datasource": {"type": "grafana-postgresql-datasource", "uid": "benchmark_pg"},
            "editorMode": "code", "format": fmt, "rawQuery": True,
            "rawSql": sql, "maxDataPoints": 4000,
        }],
        "from": FROM, "to": "now",
    }
    # Grafana/Postgres plugin иногда отвечает 500 при частых запросах.
    time.sleep(0.6)
    data = None
    for _ in range(3):
        p = subprocess.run(
            ["curl", "-s", "-u", CREDS, "-H", "Content-Type: application/json",
             "-d", json.dumps(payload), URL],
            capture_output=True, text=True, timeout=90)
        try:
            data = json.loads(p.stdout)
        except Exception:
            data = None
        if isinstance(data, dict) and "results" in data:
            break
    if not isinstance(data, dict):
        return "BADJSON", 0, (p.stdout or "")[:200]
    if "results" not in data:
        return "ERROR", 0, str(data.get("message") or data)[:400]
    result = data.get("results", {}).get("A", {})
    if result.get("error"):
        return "ERROR", 0, result["error"][:400]
    frames = result.get("frames", [])
    rows = 0
    for frame in frames:
        values = (frame.get("data") or {}).get("values", [])
        if values:
            rows = max(rows, len(values[0]))
    return "OK", rows, ""


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else "compare"
    scenario = sys.argv[2] if len(sys.argv) > 2 else "*"
    variant = sys.argv[3] if len(sys.argv) > 3 else "*"
    run = sys.argv[4] if len(sys.argv) > 4 else "__auto__"
    series = sys.argv[5] if len(sys.argv) > 5 else "__latest__"
    dash = json.load(open(DASH, encoding="utf-8"))["dashboard"]
    print(f"=== series={series} mode={mode} scenario={scenario} variant={variant} run={run} ===")
    errors = 0
    filled = 0
    for panel in dash["panels"]:
        for t in panel.get("targets", []):
            sql = t.get("rawSql", "")
            for name, value in dict(mode=mode, scenario=scenario, variant=variant, run=run, series=series).items():
                sql = sql.replace("${" + name + ":sqlstring}", "'" + value.replace("'", "''") + "'")
            status, rows, err = query(sql, t.get("format", "table"))
            if status != "OK":
                errors += 1
                flag = "  <<< ERROR"
            elif rows > 0:
                filled += 1
                flag = ""
            else:
                flag = "  (пусто)"
            print(f"  [{panel['id']:2d}] {panel['type']:10s} {status:5s} rows={rows:4d} "
                  f"{panel['title'][:65]}{flag}")
            if err:
                print(f"       err: {err}")
    print(f"заполнено панелей: {filled}, ошибок SQL: {errors}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
