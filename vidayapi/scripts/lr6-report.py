#!/usr/bin/env python3
"""ЛР6: сводный отчёт по матрице прогонов (трассировка × логирование).

Собирает в один JSON/Markdown:
  * latency/RPS/отказы из отчёта ЛР4 (report.json);
  * CPU/RAM компонентов из resource-summary.json;
  * число спанов, их длительности и интенсивность из trace-summary.json;
  * ресурсы Prometheus/Grafana/exporter/benchmark-db из monitoring-summary.json;
  * микро-замер CPU/памяти непосредственно операций трассировки (tracing-overhead.json).

    python3 scripts/lr6-report.py --results-dir docs/lr6-results \
        --out docs/lr6-results/report.json --markdown docs/lr6-results/report.md
"""
import argparse
import json
import os
from datetime import datetime, timezone

VARIANTS = ("off-default", "on-default", "off-extended", "on-extended")


def load_json(path):
    try:
        with open(path, "r", encoding="utf-8") as fh:
            return json.load(fh)
    except (OSError, ValueError):
        return None


def median_of(values):
    values = [float(v) for v in values if v is not None]
    if not values:
        return None
    values.sort()
    mid = len(values) // 2
    return values[mid] if len(values) % 2 else (values[mid - 1] + values[mid]) / 2


def main_phase(report):
    phases = report.get("phases") or []
    # Прогон soak-errors имеет одну фазу; ramp/stress — несколько. Для сравнения
    # берём фазу с максимальным числом запросов (основной режим нагрузки).
    if not phases:
        return {}
    return max(phases, key=lambda p: p.get("requests", 0))


def mib_to_mb(value):
    return value * 1.048576 if value is not None else None


def memory_mb(raw_bytes, legacy_mib):
    return raw_bytes / 1_000_000 if raw_bytes is not None else mib_to_mb(legacy_mib)


def displayed_mb(row, key):
    # Also render already saved aggregate JSON reports correctly.
    legacy = {"rss_max_mb": "rss_max_mib", "api_ram_median_mb": "api_ram_median_mib",
              "api_ram_median_mb_delta": "api_ram_median_mib_delta",
              "monitoring_ram_mean_mb_sum": "monitoring_ram_mean_mib_sum"}
    if key == "rss_max_mb" and row.get("rss_max_bytes") is not None:
        return row["rss_max_bytes"] / 1_000_000
    return row[key] if key in row else mib_to_mb(row.get(legacy[key]))


def collect_run(directory, run_id):
    meta = load_json(os.path.join(directory, "metadata.json")) or {}
    report = load_json(os.path.join(directory, "report.json")) or {}
    resources = load_json(os.path.join(directory, "resource-summary.json")) or {}
    traces = load_json(os.path.join(directory, "trace-summary.json")) or {}
    monitor = load_json(os.path.join(directory, "monitoring-summary.json")) or {}
    cfg = meta.get("config", {})
    lr6 = cfg.get("lr6", {})
    phase = main_phase(report)
    phases = report.get("phases") or []
    requests_total = sum(p["requests"] for p in phases) if phases else None
    cpu_seconds = meta.get("api_cpu_seconds_generator_window")
    valid = load_json(os.path.join(directory, "validation.json"))
    api = (resources.get("components") or {}).get("api", {})
    cpu = api.get("cpu_percent", {})
    ram = api.get("ram_mib", {})
    ram_bytes = api.get("ram_bytes", {})
    mon = monitor.get("containers", {})
    mon_cpu = [v.get("cpu_percent", {}).get("mean") for v in mon.values()]
    mon_mem = [v.get("memory_mib", {}).get("mean") for v in mon.values()]
    app_samples = report.get("app_samples") or []
    last_app = app_samples[-1] if app_samples else {}
    return {
        "run_id": run_id,
        "scenario": cfg.get("profile") or report.get("profile") or "-",
        "variant": lr6_variant(lr6, cfg),
        "tracing": enabled(lr6.get("tracing_enabled", False)),
        "logging": lr6.get("logging_profile", "unknown"),
        "validated": bool(valid and valid.get("ok")),
        "main_phase": phase.get("phase"),
        "requests_total": requests_total,
        "api_cpu_seconds_generator_window": cpu_seconds,
        "api_cpu_ms_per_request": cpu_seconds * 1000 / requests_total if cpu_seconds is not None and requests_total else None,
        "requests": phase.get("requests"),
        "rps": phase.get("rps"),
        "p50_ms": phase.get("p50_ms"),
        "p95_ms": phase.get("p95_ms"),
        "p99_ms": phase.get("p99_ms"),
        "unexpected_errors": phase.get("errors_unexpected"),
        "api_cpu_median_pct": cpu.get("median"),
        "api_cpu_mean_pct": cpu.get("mean"),
        "api_ram_median_mib": ram.get("median"),
        "api_ram_mean_mib": ram.get("mean"),
        "api_ram_median_mb": memory_mb(ram_bytes.get("median"), ram.get("median")),
        "api_ram_mean_mb": memory_mb(ram_bytes.get("mean"), ram.get("mean")),
        "spans_total": traces.get("spans_total"),
        "spans_per_second": traces.get("spans_per_second"),
        "span_p50_micros": (traces.get("duration_micros") or {}).get("p50"),
        "span_p95_micros": (traces.get("duration_micros") or {}).get("p95"),
        "trace_bytes": traces.get("file_bytes"),
        "monitoring_cpu_mean_pct_sum": round(sum(mon_cpu), 3) if mon_cpu and all(x is not None for x in mon_cpu) else None,
        "monitoring_ram_mean_mib_sum": round(sum(mon_mem), 3) if mon_mem and all(x is not None for x in mon_mem) else None,
        "monitoring_ram_mean_mb_sum": sum(mon_mem) * 1.048576 if mon_mem and all(x is not None for x in mon_mem) else None,
        "monitoring_containers": len(mon),
        "actuator_tracing_spans": last_app.get("tracing_spans_total"),
        "actuator_tracing_export_cpu_s": last_app.get("tracing_export_cpu_seconds") if last_app.get("tracing_export_cpu_unavailable") == 0 else None,
        "actuator_tracing_export_allocated_bytes": last_app.get("tracing_export_allocated_bytes") if last_app.get("tracing_export_allocation_unavailable") == 0 else None,
        "actuator_tracing_export_bytes": last_app.get("tracing_export_bytes"),
        "actuator_tracing_export_failures": last_app.get("tracing_export_failures"),
    }


def enabled(value):
    return str(value).lower() in ("true", "1", "yes")


def lr6_variant(lr6, cfg):
    if lr6:
        tracing = enabled(lr6.get("tracing_enabled"))
        profile = str(lr6.get("logging_profile", ""))
        extended = "extended" in profile
        return f"{'on' if tracing else 'off'}-{'extended' if extended else 'default'}"
    profile = str(cfg.get("logging_profile", ""))
    if "tracing_enabled" in cfg:
        tracing = enabled(cfg["tracing_enabled"])
        return f"{'on' if tracing else 'off'}-{'extended' if 'extended' in profile else 'default'}"
    return "unknown"


def collect_measurements(directory):
    out = []
    for name in sorted(os.listdir(directory)):
        if not (name.startswith("resources-") and name.endswith(".json")):
            continue
        res = load_json(os.path.join(directory, name))
        # Old CI measured Gradle and is not comparable; never reinterpret it.
        if not res or "measurement_scope" not in res:
            continue
        res["rss_max_mib"] = res["rss_max_bytes"] / 1048576
        res["rss_max_mb"] = res["rss_max_bytes"] / 1_000_000
        out.append(res)
    return out


def pct_change(value, baseline):
    if value is None or baseline is None or baseline == 0:
        return None
    return round((value - baseline) / baseline * 100.0, 2)


def delta(value, baseline):
    return round(value - baseline, 3) if value is not None and baseline is not None else None


def compare(runs):
    def pair(after, before):
        if not after or not before:
            return None
        return {
            "api_cpu_median_pct_delta": delta(after.get("api_cpu_median_pct"), before.get("api_cpu_median_pct")),
            "api_cpu_median_pct_change": pct_change(after.get("api_cpu_median_pct"), before.get("api_cpu_median_pct")),
            "api_ram_median_mib_delta": delta(after.get("api_ram_median_mib"), before.get("api_ram_median_mib")),
            "api_ram_median_mb_delta": delta(after.get("api_ram_median_mb"), before.get("api_ram_median_mb")),
            "api_cpu_ms_per_request_delta": delta(after.get("api_cpu_ms_per_request"), before.get("api_cpu_ms_per_request")),
            "rps_change": pct_change(after.get("rps"), before.get("rps")),
            "p95_ms_change": pct_change(after.get("p95_ms"), before.get("p95_ms")),
        }
    by_scenario = {}
    for run in runs:
        if not run["validated"]:
            continue  # historical/incomplete results do not enter new comparisons
        variants = by_scenario.setdefault(run["scenario"], {})
        if run["variant"] in variants:
            raise ValueError(f"Duplicate configuration {run['scenario']} / {run['variant']}")
        variants[run["variant"]] = run
    return [{"scenario": scenario,
             "tracing_cost_default": pair(v.get("on-default"), v.get("off-default")),
             "tracing_cost_extended": pair(v.get("on-extended"), v.get("off-extended")),
             "extended_logging_cost": pair(v.get("off-extended"), v.get("off-default")),
             "extended_logging_cost_tracing_on": pair(v.get("on-extended"), v.get("on-default")),
             "spans_exported_with_tracing": [v.get("on-default", {}).get("spans_total"), v.get("on-extended", {}).get("spans_total")]}
            for scenario, v in by_scenario.items()]


def microbenchmark(results_dir):
    candidates = [
        os.path.join(results_dir, "tracing-overhead.json"),
    ]
    for path in candidates:
        data = load_json(path)
        if data:
            data["source"] = path
            return data
    return None


def fmt(value, digits=2):
    return "—" if value is None else f"{float(value):.{digits}f}"


def markdown(report):
    lines = []
    lines.append("# ЛР6 — сводный отчёт по ресурсам (трассировка и логирование)")
    lines.append("")
    lines.append(f"Сформирован: {report['generated_at']}")
    lines.append("\nПамять: MB = 1 000 000 байт. Исходные байты и совместимые поля MiB в JSON не изменяются.")
    lines.append("")
    measurements = report.get("measurements") or []
    if measurements:
        lines.append("## 0. Замеры тестов трассировки (CI-режим)")
        lines.append("")
        lines.append("Один bootJar, четыре свежих JVM; одинаковое число HTTP GET + одинаковая пауза экспорта. CPU/RSS только JVM приложения, не Gradle. RSS — максимум наблюдаемых отсчётов.")
        lines.append("")
        lines.append("| label | HTTP requests | wall, с | CPU, с | CPU мс/запрос | RSS max, MB | спанов всего | HTTP traceId совпало | request logs |")
        lines.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
        for m in measurements:
            lines.append(f"| {m['label']} | {m['requests']} | {fmt(m['wall_seconds'], 2)} | {fmt(m['cpu_seconds'], 2)} | {fmt(m['cpu_ms_per_request'], 3)} | {fmt(displayed_mb(m, 'rss_max_mb'), 1)} | {m['spans_in_file']} | {m['http_traces_matched']} | {m['request_log_lines']} |")
        lines.append("")
    lines.append("## 1. Все прогоны")
    lines.append("")
    lines.append("RPS/p95 и `запросов в фазе` относятся к фазе с максимальным числом запросов; CPU/RAM и CPU на запрос — к целому прогону. CPU time включает окно запуска генератора; не точный таймер каждого HTTP-запроса.")
    lines.append("")
    lines.append("| run | сценарий | вариант | фаза | запросов в фазе | всего запросов | RPS | p95, мс | CPU API median, % | RAM API median, MB | CPU с | CPU мс/запрос | спанов | проверен |")
    lines.append("|---|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|")
    for run in report["runs"]:
        lines.append(f"| {run['run_id']} | {run['scenario']} | {run['variant']} | {run['main_phase']} | {run['requests']} | {run['requests_total']} | {fmt(run['rps'], 1)} | {fmt(run['p95_ms'], 1)} | {fmt(run['api_cpu_median_pct'], 1)} | {fmt(displayed_mb(run, 'api_ram_median_mb'), 1)} | {fmt(run['api_cpu_seconds_generator_window'])} | {fmt(run['api_cpu_ms_per_request'], 3)} | {run['spans_total']} | {run['validated']} |")
    lines.append("")
    lines.append("## 2. Попарные сравнения (только проверенные прогоны)")
    lines.append("")
    lines.append("| сценарий | сравнение | ΔCPU п.п. | ΔRAM MB | ΔCPU мс/запрос | ΔRPS % | Δp95 % |")
    lines.append("|---|---|---:|---:|---:|---:|---:|")
    for row in report["comparisons"]:
        for key in ("tracing_cost_default", "tracing_cost_extended", "extended_logging_cost", "extended_logging_cost_tracing_on"):
            d = row[key]
            if d is None:
                continue
            lines.append(f"| {row['scenario']} | {key} | {fmt(d['api_cpu_median_pct_delta'])} | {fmt(displayed_mb(d, 'api_ram_median_mb_delta'))} | {fmt(d['api_cpu_ms_per_request_delta'], 3)} | {fmt(d['rps_change'])} | {fmt(d['p95_ms_change'])} |")
    lines.append("")
    lines.append("## 3. Ресурсы средств мониторинга ЛР4")
    lines.append("")
    lines.append("| run | контейнеров | CPU sum mean, % ядра | RAM sum mean, MB |")
    lines.append("|---|---:|---:|---:|")
    for run in report["runs"]:
        lines.append(
            f"| {run['run_id']} | {run['monitoring_containers']} | "
            f"{fmt(run['monitoring_cpu_mean_pct_sum'])} | {fmt(displayed_mb(run, 'monitoring_ram_mean_mb_sum'))} |"
        )
    lines.append("")
    lines.append("## 4. Счётчики экспортёра из Actuator (непосредственно трассировка)")
    lines.append("")
    lines.append("| run | спанов | CPU экспорта, с | выделено байт | записано байт |")
    lines.append("|---|---:|---:|---:|---:|")
    for run in report["runs"]:
        lines.append(
            f"| {run['run_id']} | {run['actuator_tracing_spans']} | "
            f"{fmt(run['actuator_tracing_export_cpu_s'], 4)} | "
            f"{run['actuator_tracing_export_allocated_bytes']} | {run['actuator_tracing_export_bytes']} |"
        )
    lines.append("")
    lines.append("## 5. Микро-замер операций трассировки")
    lines.append("")
    micro = report.get("microbenchmark")
    if micro:
        on = micro.get("tracing_on", {})
        off = micro.get("tracing_off_noop", {})
        exp = micro.get("exporter", {})
        lines.append(f"- CPU на спан (ON): {on.get('cpu_nanos_per_span', 0)} нс; OFF (noop): {off.get('cpu_nanos_per_span', 0)} нс")
        lines.append(f"- Выделено байт на спан (ON): {on.get('allocated_bytes_per_span', 0)}; OFF: {off.get('allocated_bytes_per_span', 0)}")
        lines.append(f"- Экспортёром: CPU {exp.get('cpu_nanos', 0)} нс, выделено {exp.get('allocated_bytes', 0)} байт, "
                     f"записано {exp.get('bytes', 0)} байт, спанов {exp.get('spans', 0)}")
        lines.append(f"- Источник: `{micro.get('source', '')}`")
    else:
        lines.append("- Микро-замер не найден (запустите `:presentation:testLr6Overhead`).")
    lines.append("")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--results-dir", default="docs/lr6-results")
    parser.add_argument("--out", default="docs/lr6-results/report.json")
    parser.add_argument("--markdown", default="docs/lr6-results/report.md")
    parser.add_argument("--ci", action="store_true", help="Require all four HTTP integration results and the microbenchmark")
    args = parser.parse_args()

    runs = []
    if os.path.isdir(args.results_dir):
        for name in sorted(os.listdir(args.results_dir)):
            path = os.path.join(args.results_dir, name)
            if not os.path.isdir(path):
                continue
            if not os.path.exists(os.path.join(path, "metadata.json")):
                continue
            runs.append(collect_run(path, name))
    report = {
        "generated_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "results_dir": args.results_dir,
        "runs": runs,
        "measurements": collect_measurements(args.results_dir),
        "comparisons": compare(runs),
        "microbenchmark": microbenchmark(args.results_dir),
        "notes": [
            "CPU API нормализован к эффективному лимиту контейнера (100% = все доступные ядра). При насыщении сравнивайте CPU time на запрос и RPS.",
            "Мониторинг изолирован на отдельных cpuset; его CPU% — доля одного ядра хоста; замеры включают подготовку и завершение стенда. Actuator-счётчики накопительные и могут включать прогрев.",
            "Для сопоставимости все варианты используют один образ, сид и warmup. Allocation не равен RSS. Потери очереди OTel не измеряются файловым экспортёром.",
        ],
    }
    if args.ci:
        expected = {f"{m}-{t}" for m in ("default", "extended") for t in ("false", "true")}
        if {m["label"] for m in report["measurements"] if m["exit_code"] == 0} != expected or not report["microbenchmark"]:
            raise SystemExit("Incomplete LR6 CI results")
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    with open(args.markdown, "w", encoding="utf-8") as fh:
        fh.write(markdown(report))
    print(f"[lr6-report] {len(runs)} runs -> {args.out}, {args.markdown}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
