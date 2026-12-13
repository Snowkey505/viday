#!/usr/bin/env python3
"""ЛР6 — импорт ресурсов средств мониторинга в PostgreSQL Grafana.

Читает уже собранные scripts/lr6-monitoring-sampler.py файлы и кладёт их в
таблицы lt_lr6_monitoring_samples / lt_lr6_monitoring_summary. Тесты не
перезапускаются: данные берутся из docs/lr6-results/<run-id>/.

Использование:
  python3 scripts/import-lr6-monitoring.py --run-id lr6-final-ramp-on-default \
      --sql /tmp/lr6_monitoring.sql
  python3 scripts/import-lr6-monitoring.py --sql /tmp/lr6_monitoring.sql  # все прогоны
"""
import argparse
import glob
import json
import os


def q(value):
    if value is None:
        return "NULL"
    if isinstance(value, bool):
        return "TRUE" if value else "FALSE"
    if isinstance(value, (int, float)):
        return str(value)
    return "'" + str(value).replace("'", "''") + "'"


def num(value, default=0.0):
    try:
        return float(value)
    except (TypeError, ValueError):
        return default


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--results-dir", default="docs/lr6-results")
    parser.add_argument("--run-id", default=None)
    parser.add_argument("--sql", default="/tmp/lr6_monitoring.sql")
    parser.add_argument("--schema", default="docker/grafana/init/02_loadtest_schema.sql")
    args = parser.parse_args()

    pattern = os.path.join(args.results_dir, args.run_id or "*", "monitoring-summary.json")
    summaries = sorted(glob.glob(pattern))
    if not summaries:
        print(f"нет monitoring-summary.json по шаблону {pattern}")
        return 0

    lines = ["BEGIN;"]
    with open(args.schema, encoding="utf-8") as fh:
        lines.append(fh.read())

    total_runs = 0
    total_rows = 0
    for path in summaries:
        run_id = os.path.basename(os.path.dirname(path))
        with open(path, encoding="utf-8") as fh:
            summary = json.load(fh)
        # run_id из файла приоритетнее имени каталога (защита от копирования).
        run_id = summary.get("run_id") or run_id
        containers = summary.get("containers") or {}
        if not containers:
            continue

        lines.append(f"DELETE FROM lt_lr6_monitoring_summary WHERE run_id = {q(run_id)};")
        lines.append(f"DELETE FROM lt_lr6_monitoring_samples WHERE run_id = {q(run_id)};")
        for container, stats in sorted(containers.items()):
            cpu = stats.get("cpu_percent") or {}
            ram = stats.get("memory_mib") or {}
            lines.append(
                "INSERT INTO lt_lr6_monitoring_summary "
                "(run_id, container, samples, cpu_min, cpu_median, cpu_max, cpu_mean, "
                "ram_min_mib, ram_median_mib, ram_max_mib, ram_mean_mib) VALUES ("
                f"{q(run_id)}, {q(container)}, {int(stats.get('samples') or 0)}, "
                f"{q(num(cpu.get('min')))}, {q(num(cpu.get('median')))}, "
                f"{q(num(cpu.get('max')))}, {q(num(cpu.get('mean')))}, "
                f"{q(num(ram.get('min')))}, {q(num(ram.get('median')))}, "
                f"{q(num(ram.get('max')))}, {q(num(ram.get('mean')))});"
            )
            total_rows += 1

        samples_path = os.path.join(os.path.dirname(path), "monitoring-samples.jsonl")
        if os.path.exists(samples_path):
            with open(samples_path, encoding="utf-8") as fh:
                for line in fh:
                    line = line.strip()
                    if not line:
                        continue
                    row = json.loads(line)
                    for container, values in sorted((row.get("containers") or {}).items()):
                        lines.append(
                            "INSERT INTO lt_lr6_monitoring_samples "
                            "(run_id, ts, container, cpu_percent, ram_bytes, pids) VALUES ("
                            f"{q(run_id)}, {q(row.get('ts'))}, {q(container)}, "
                            f"{q(num(values.get('cpu_percent')))}, "
                            f"{q(num(values.get('memory_bytes')))}, "
                            f"{q(int(values.get('pids') or 0))});"
                        )
                        total_rows += 1
        total_runs += 1
    lines.append("COMMIT;")

    with open(args.sql, "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    print(f"OK: {args.sql}: {total_runs} прогонов, {total_rows} строк")


if __name__ == "__main__":
    main()
