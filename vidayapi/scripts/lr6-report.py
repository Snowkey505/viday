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
        return 0.0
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


def collect_run(directory, run_id):
    meta = load_json(os.path.join(directory, "metadata.json")) or {}
    report = load_json(os.path.join(directory, "report.json")) or {}
    resources = load_json(os.path.join(directory, "resource-summary.json")) or {}
    traces = load_json(os.path.join(directory, "trace-summary.json")) or {}
    monitor = load_json(os.path.join(directory, "monitoring-summary.json")) or {}
    cfg = meta.get("config", {})
    lr6 = cfg.get("lr6", {})
    phase = main_phase(report)
    api = (resources.get("components") or {}).get("api", {})
    cpu = api.get("cpu_percent", {})
    ram = api.get("ram_mib", {})
    mon = monitor.get("containers", {})
    mon_cpu = [v.get("cpu_percent", {}).get("mean", 0) for v in mon.values()]
    mon_mem = [v.get("memory_mib", {}).get("mean", 0) for v in mon.values()]
    app_samples = report.get("app_samples") or []
    last_app = app_samples[-1] if app_samples else {}
    return {
        "run_id": run_id,
        "scenario": cfg.get("profile") or report.get("profile") or "-",
        "variant": lr6_variant(lr6, cfg),
        "tracing": enabled(lr6.get("tracing_enabled", False)),
        "logging": lr6.get("logging_profile", "unknown"),
        "requests": phase.get("requests", 0),
        "rps": phase.get("rps", 0),
        "p50_ms": phase.get("p50_ms", 0),
        "p95_ms": phase.get("p95_ms", 0),
        "p99_ms": phase.get("p99_ms", 0),
        "unexpected_errors": phase.get("errors_unexpected", 0),
        "api_cpu_median_pct": cpu.get("median", 0),
        "api_cpu_mean_pct": cpu.get("mean", 0),
        "api_ram_median_mib": ram.get("median", 0),
        "api_ram_mean_mib": ram.get("mean", 0),
        "spans_total": traces.get("spans_total", 0),
        "spans_per_second": traces.get("spans_per_second", 0),
        "span_p50_micros": (traces.get("duration_micros") or {}).get("p50", 0),
        "span_p95_micros": (traces.get("duration_micros") or {}).get("p95", 0),
        "trace_bytes": traces.get("file_bytes", 0),
        "monitoring_cpu_mean_pct_sum": round(sum(mon_cpu), 3),
        "monitoring_ram_mean_mib_sum": round(sum(mon_mem), 3),
        "monitoring_containers": len(mon),
        "actuator_tracing_spans": last_app.get("tracing_spans_total", 0),
        "actuator_tracing_export_cpu_s": last_app.get("tracing_export_cpu_seconds", 0),
        "actuator_tracing_export_allocated_bytes": last_app.get("tracing_export_allocated_bytes", 0),
        "actuator_tracing_export_bytes": last_app.get("tracing_export_bytes", 0),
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
    """Замеры CI-режима (`resources-*.json` + `tracing-overhead-*.json`).

    Джоба `tracing-vidayapi` не запускает нагрузочный стенд ЛР4: она гоняет
    `TracingOverheadTest` в четырёх режимах и кладёт рядом `resources-<label>.json`
    (CPU/RAM процесса теста), `tracing-overhead-<label>.json` (ресурсы
    create/end/export спана) и `traces-<label>.ndjson`. Эти файлы не содержат
    `metadata.json`, поэтому для них отдельная сводка, а не матричные прогоны.
    """
    out = []
    if not os.path.isdir(directory):
        return out
    for name in sorted(os.listdir(directory)):
        if not (name.startswith("resources-") and name.endswith(".json")):
            continue
        label = name[len("resources-"):-len(".json")]
        res = load_json(os.path.join(directory, name)) or {}
        overhead = load_json(os.path.join(directory, f"tracing-overhead-{label}.json")) or {}
        trace_file = os.path.join(directory, f"traces-{label}.ndjson")
        spans_in_file = 0
        if os.path.exists(trace_file):
            with open(trace_file, "r", encoding="utf-8") as fh:
                spans_in_file = sum(1 for line in fh if line.strip())
        on = overhead.get("tracing_on", {})
        off = overhead.get("tracing_off_noop", {})
        exporter = overhead.get("exporter", {})
        out.append({
            "label": label,
            "wall_seconds": res.get("wall_seconds", 0),
            "cpu_seconds": res.get("cpu_seconds", 0),
            "cpu_percentage_of_one_core": res.get("cpu_percentage_of_one_core", 0),
            "rss_max_mib": round(res.get("rss_max_bytes", 0) / (1024 * 1024), 1),
            "rss_mean_mib": round(res.get("rss_mean_bytes", 0) / (1024 * 1024), 1),
            "exit_code": res.get("exit_code", None),
            "spans_in_file": spans_in_file,
            "span_cpu_nanos_on": on.get("cpu_nanos_per_span", 0),
            "span_cpu_nanos_off": off.get("cpu_nanos_per_span", 0),
            "span_alloc_bytes_on": on.get("allocated_bytes_per_span", 0),
            "span_alloc_bytes_off": off.get("allocated_bytes_per_span", 0),
            "export_cpu_nanos": exporter.get("cpu_nanos", 0),
            "export_allocated_bytes": exporter.get("allocated_bytes", 0),
            "export_bytes": exporter.get("bytes", 0),
        })
    return out


def pct_change(value, baseline):
    if not baseline:
        return None
    return round((value - baseline) / baseline * 100.0, 2)


def compare(runs):
    out = []
    by_scenario = {}
    for run in runs:
        by_scenario.setdefault(run["scenario"], {})[run["variant"]] = run
    for scenario, variants in by_scenario.items():
        base = variants.get("off-default", {})
        on = variants.get("on-default", {})
        off_ext = variants.get("off-extended", {})
        on_ext = variants.get("on-extended", {})
        out.append({
            "scenario": scenario,
            "tracing_cost_default": {
                "api_cpu_median_pct_delta": round(on.get("api_cpu_median_pct", 0) - base.get("api_cpu_median_pct", 0), 3),
                "api_cpu_median_pct_change": pct_change(on.get("api_cpu_median_pct", 0), base.get("api_cpu_median_pct", 0)),
                "api_ram_median_mib_delta": round(on.get("api_ram_median_mib", 0) - base.get("api_ram_median_mib", 0), 3),
                "rps_change": pct_change(on.get("rps", 0), base.get("rps", 0)),
                "p95_ms_change": pct_change(on.get("p95_ms", 0), base.get("p95_ms", 0)),
            } if on and base else None,
            "tracing_cost_extended": {
                "api_cpu_median_pct_delta": round(on_ext.get("api_cpu_median_pct", 0) - off_ext.get("api_cpu_median_pct", 0), 3),
                "api_ram_median_mib_delta": round(on_ext.get("api_ram_median_mib", 0) - off_ext.get("api_ram_median_mib", 0), 3),
            } if on_ext and off_ext else None,
            "extended_logging_cost": {
                "api_cpu_median_pct_delta": round(off_ext.get("api_cpu_median_pct", 0) - base.get("api_cpu_median_pct", 0), 3),
                "api_ram_median_mib_delta": round(off_ext.get("api_ram_median_mib", 0) - base.get("api_ram_median_mib", 0), 3),
                "rps_change": pct_change(off_ext.get("rps", 0), base.get("rps", 0)),
            } if off_ext and base else None,
            "spans_exported_with_tracing": [on.get("spans_total", 0), on_ext.get("spans_total", 0)],
        })
    return out


def microbenchmark(results_dir):
    candidates = [
        os.path.join(results_dir, "tracing-overhead.json"),
        os.path.join("presentation", "build", "lr6", "tracing-overhead.json"),
    ]
    for path in candidates:
        data = load_json(path)
        if data:
            data["source"] = path
            return data
    return None


def fmt(value, digits=2):
    return f"{float(value):.{digits}f}"


def markdown(report):
    lines = []
    lines.append("# ЛР6 — сводный отчёт по ресурсам (трассировка и логирование)")
    lines.append("")
    lines.append(f"Сформирован: {report['generated_at']}")
    lines.append("")
    measurements = report.get("measurements") or []
    if measurements:
        lines.append("## 0. Замеры тестов трассировки (CI-режим)")
        lines.append("")
        lines.append("`TracingOverheadTest` в четырёх режимах: CPU/RAM процесса теста "
                     "и ресурсы create/end/export спана.")
        lines.append("")
        lines.append("| label | wall, с | CPU, с | CPU, % 1 ядра | RSS max, MiB | спанов в файле | CPU/спан ON, нс | CPU/спан OFF, нс | alloc/спан ON, байт |")
        lines.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
        for m in measurements:
            lines.append(
                f"| {m['label']} | {fmt(m['wall_seconds'], 1)} | {fmt(m['cpu_seconds'], 1)} | "
                f"{fmt(m['cpu_percentage_of_one_core'], 1)} | {fmt(m['rss_max_mib'], 1)} | "
                f"{m['spans_in_file']} | {m['span_cpu_nanos_on']} | {m['span_cpu_nanos_off']} | "
                f"{m['span_alloc_bytes_on']} |"
            )
        lines.append("")
    lines.append("## 1. Все прогоны")
    lines.append("")
    lines.append("| run | сценарий | вариант | запросов | RPS | p95, мс | CPU API median, % | RAM API median, MiB | спанов | спанов/с |")
    lines.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for run in report["runs"]:
        lines.append(
            "| {run_id} | {scenario} | {variant} | {requests} | {rps} | {p95} | {cpu} | {ram} | {spans} | {sps} |".format(
                run_id=run["run_id"], scenario=run["scenario"], variant=run["variant"],
                requests=run["requests"], rps=fmt(run["rps"], 1), p95=fmt(run["p95_ms"], 1),
                cpu=fmt(run["api_cpu_median_pct"], 1), ram=fmt(run["api_ram_median_mib"], 1),
                spans=run["spans_total"], sps=fmt(run["spans_per_second"], 1),
            )
        )
    lines.append("")
    lines.append("## 2. Различия относительно `off-default`")
    lines.append("")
    lines.append("| сценарий | ΔCPU (трассировка) | ΔRAM MiB (трассировка) | ΔRPS % | Δp95 % | ΔCPU (расш. логи) | ΔRAM MiB (расш. логи) |")
    lines.append("|---|---:|---:|---:|---:|---:|---:|")
    for row in report["comparisons"]:
        tracing = row.get("tracing_cost_default") or {}
        logging = row.get("extended_logging_cost") or {}
        lines.append(
            "| {s} | {dcpu} | {dram} | {drps} | {dp95} | {lcpu} | {ldram} |".format(
                s=row["scenario"],
                dcpu=fmt(tracing.get("api_cpu_median_pct_delta", 0), 2),
                dram=fmt(tracing.get("api_ram_median_mib_delta", 0), 2),
                drps=fmt(tracing.get("rps_change", 0) or 0, 2),
                dp95=fmt(tracing.get("p95_ms_change", 0) or 0, 2),
                lcpu=fmt(logging.get("api_cpu_median_pct_delta", 0), 2),
                ldram=fmt(logging.get("api_ram_median_mib_delta", 0), 2),
            )
        )
    lines.append("")
    lines.append("## 3. Ресурсы средств мониторинга ЛР4")
    lines.append("")
    lines.append("| run | контейнеров | CPU sum mean, % ядра | RAM sum mean, MiB |")
    lines.append("|---|---:|---:|---:|")
    for run in report["runs"]:
        lines.append(
            f"| {run['run_id']} | {run['monitoring_containers']} | "
            f"{fmt(run['monitoring_cpu_mean_pct_sum'])} | {fmt(run['monitoring_ram_mean_mib_sum'])} |"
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
        lines.append("- Микро-замер не найден (запустите `:presentation:test --tests com.vidayapi.lr6.TracingOverheadTest`).")
    lines.append("")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--results-dir", default="docs/lr6-results")
    parser.add_argument("--out", default="docs/lr6-results/report.json")
    parser.add_argument("--markdown", default="docs/lr6-results/report.md")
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
            "CPU API нормализован к эффективному лимиту контейнера (100% = все доступные ядра).",
            "Мониторинг изолирован на отдельных cpuset; его CPU% — доля одного ядра хоста.",
            "Для сопоставимости все варианты используют один образ, сид и warmup.",
        ],
    }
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
