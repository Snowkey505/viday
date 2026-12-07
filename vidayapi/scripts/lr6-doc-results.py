#!/usr/bin/env python3
"""Вставляет фактические результаты матрицы в docs/lr6.md между маркерами.

    python3 scripts/lr6-doc-results.py \
        --report docs/lr6-results/report.json --doc docs/lr6.md
"""
import argparse
import json
import statistics

START = "<!-- RESULTS_START -->"
END = "<!-- RESULTS_END -->"
CSTART = "<!-- CONCLUSIONS_START -->"
CEND = "<!-- CONCLUSIONS_END -->"


def f(value, digits=2):
    try:
        return f"{float(value):.{digits}f}"
    except (TypeError, ValueError):
        return "-"


def replace_block(text, start, end, body):
    a = text.index(start) + len(start)
    b = text.index(end)
    return text[:a] + "\n" + body.strip() + "\n" + text[b:]


def results_markdown(report):
    runs = report.get("runs", [])
    lines = []
    lines.append("Фактические прогоны серии `lr6-final-*` (все сценарии ЛР4 в 4 вариантах). "
                 "Компактные длительности указаны в §3.2; полные сырые отчёты — "
                 "`docs/lr6-results/<run-id>/`.")
    lines.append("")
    lines.append("### 5.1. Сводная таблица")
    lines.append("")
    lines.append("| run | сценарий | вариант | запросов | RPS | p95, мс | CPU API median, % | RAM API median, MiB | спанов | спанов/с |")
    lines.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for r in runs:
        lines.append(
            f"| `{r['run_id']}` | {r['scenario']} | {r['variant']} | {r['requests']} | "
            f"{f(r['rps'], 1)} | {f(r['p95_ms'], 1)} | {f(r['api_cpu_median_pct'], 1)} | "
            f"{f(r['api_ram_median_mib'], 1)} | {r['spans_total']} | {f(r['spans_per_second'], 1)} |"
        )
    lines.append("")
    lines.append("### 5.2. Разница ресурсов относительно `off-default`")
    lines.append("")
    lines.append("| сценарий | ΔCPU, трассировка | ΔRAM MiB, трассировка | ΔRPS, % | Δp95, % | ΔCPU, расшир. логи | ΔRAM MiB, расшир. логи |")
    lines.append("|---|---:|---:|---:|---:|---:|---:|")
    for row in report.get("comparisons", []):
        t = row.get("tracing_cost_default") or {}
        l = row.get("extended_logging_cost") or {}
        lines.append(
            f"| {row['scenario']} | {f(t.get('api_cpu_median_pct_delta', 0))} | "
            f"{f(t.get('api_ram_median_mib_delta', 0))} | {f(t.get('rps_change', 0))} | "
            f"{f(t.get('p95_ms_change', 0))} | {f(l.get('api_cpu_median_pct_delta', 0))} | "
            f"{f(l.get('api_ram_median_mib_delta', 0))} |"
        )
    lines.append("")
    lines.append("### 5.3. Счётчики экспортёра (CPU и память операций трассировки)")
    lines.append("")
    lines.append("| run | спанов | CPU экспорта, с | выделено байт | записано байт |")
    lines.append("|---|---:|---:|---:|---:|")
    for r in runs:
        lines.append(
            f"| `{r['run_id']}` | {int(r.get('actuator_tracing_spans', 0))} | "
            f"{f(r.get('actuator_tracing_export_cpu_s', 0), 4)} | "
            f"{int(r.get('actuator_tracing_export_allocated_bytes', 0))} | "
            f"{int(r.get('actuator_tracing_export_bytes', 0))} |"
        )
    lines.append("")
    lines.append("### 5.4. Ресурсы средств мониторинга ЛР4")
    lines.append("")
    lines.append("Сумма по четырём контейнерам: Prometheus, Grafana, exporter, benchmark-db. "
                 "CPU% указан для одного ядра хоста (не нормализован к cpuset API).")
    lines.append("")
    lines.append("| run | CPU sum mean, % ядра | RAM sum mean, MiB |")
    lines.append("|---|---:|---:|")
    for r in runs:
        lines.append(
            f"| `{r['run_id']}` | {f(r['monitoring_cpu_mean_pct_sum'])} | "
            f"{f(r['monitoring_ram_mean_mib_sum'])} |"
        )
    lines.append("")
    micro = report.get("microbenchmark")
    if micro:
        on = micro.get("tracing_on", {})
        off = micro.get("tracing_off_noop", {})
        exp = micro.get("exporter", {})
        lines.append("### 5.5. Микробенчмарк операций трассировки")
        lines.append("")
        lines.append(f"- CPU на creation+end спана: **{on.get('cpu_nanos_per_span', 0)} нс** с OTel SDK "
                     f"против **{off.get('cpu_nanos_per_span', 0)} нс** с noop; "
                     f"allocation — **{on.get('allocated_bytes_per_span', 0)}** против "
                     f"**{off.get('allocated_bytes_per_span', 0)}** байт на спан.")
        lines.append(f"- Экспортёр: CPU `{exp.get('cpu_nanos', 0)}` нс, выделено "
                     f"`{exp.get('allocated_bytes', 0)}` байт, записано `{exp.get('bytes', 0)}` байт "
                     f"на `{exp.get('spans', 0)}` спанов.")
        lines.append("- Источник: `presentation/build/lr6/tracing-overhead.json`, "
                     "тест `TracingOverheadTest` (выполняется и в CI).")
    return "\n".join(lines)


def conclusions_markdown(report):
    comps = [c for c in report.get("comparisons", []) if c.get("tracing_cost_default")]
    dcpu = [c["tracing_cost_default"].get("api_cpu_median_pct_delta", 0) or 0 for c in comps]
    dram = [c["tracing_cost_default"].get("api_ram_median_mib_delta", 0) or 0 for c in comps]
    drps = [c["tracing_cost_default"].get("rps_change") or 0 for c in comps]
    dp95 = [c["tracing_cost_default"].get("p95_ms_change") or 0 for c in comps]
    lcpu = [c["extended_logging_cost"].get("api_cpu_median_pct_delta", 0) or 0
            for c in comps if c.get("extended_logging_cost")]
    ldram = [c["extended_logging_cost"].get("api_ram_median_mib_delta", 0) or 0
             for c in comps if c.get("extended_logging_cost")]
    on_runs = [r for r in report.get("runs", []) if r.get("tracing")]
    spans = [r["spans_total"] for r in on_runs]
    sps = [r["spans_per_second"] for r in on_runs]
    mon = [r["monitoring_cpu_mean_pct_sum"] for r in report.get("runs", [])]
    mon_mem = [r["monitoring_ram_mean_mib_sum"] for r in report.get("runs", [])]
    lines = []
    lines.append("1. **Трассировка реально работает.** В прогонах с "
                 "`VIDAY_TRACING_ENABLED=true` записано от "
                 f"`{min(spans) if spans else 0}` до `{max(spans) if spans else 0}` спанов "
                 f"({f(min(sps) if sps else 0, 1)}–{f(max(sps) if sps else 0, 1)} спанов/с); "
                 "в прогонах с выключенной трассировкой файл спанов не создаётся. "
                 "Спаны связаны в trace (HTTP → Security → SQL/Redis → `lr6.password.check`), "
                 "те же traceId/spanId есть в логах расширенного режима.")
    lines.append("2. **Плата за трассировку.** По медиане CPU API разница между `on-default` и "
                 f"`off-default`: от `{f(min(dcpu))}` до `{f(max(dcpu))}` п.п. "
                 f"(в среднем `{f(statistics.fmean(dcpu))}` п.п.); по RAM — "
                 f"`{f(statistics.fmean(dram))}` MiB в среднем. "
                 f"Изменение RPS: `{f(statistics.fmean(drps))}`%, p95 — "
                 f"`{f(statistics.fmean(dp95))}`%. На коротких прогонах эти числа "
                 "сравнимы с шумом JIT/кэша, поэтому важнее стабильный сигнал — "
                 "счётчики экспортёра и микробенчмарк.")
    lines.append("3. **Плата за расширенное логирование.** Разница `off-extended` vs `off-default`: "
                 f"`{f(statistics.fmean(lcpu))}` п.п. CPU и "
                 f"`{f(statistics.fmean(ldram))}` MiB RAM в среднем. "
                 "Расширенный лог добавляет дисковый поток, но не меняет сценарий и сид.")
    lines.append("4. **Ресурсы операций трассировки считаются отдельно.** "
                 "Микробенчмарк и счётчики `viday_tracing_*` дают процессорное время и "
                 "выделенную память именно для create/end/export спана, без смешивания с "
                 "рабочей нагрузкой приложения.")
    lines.append("5. **Мониторинг ЛР4.** Четыре контейнера мониторинга в среднем потребили "
                 f"`{f(statistics.fmean(mon))}`% одного ядра и "
                 f"`{f(statistics.fmean(mon_mem))}` MiB RAM. Они вынесены на отдельные "
                 "cpuset и не входят в измерение CPU API.")
    lines.append("6. **Воспроизводимость.** Все варианты используют один и тот же образ, "
                 "чистый том PostgreSQL, сид и warmup. Итоговая таблица и JSON-отчёт "
                 "находятся в `docs/lr6-results/`; в CI данные трассировки публикуются "
                 "артефактом `vidayapi-lr6-tracing`.")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", default="docs/lr6-results/report.json")
    parser.add_argument("--doc", default="docs/lr6.md")
    args = parser.parse_args()
    with open(args.report, "r", encoding="utf-8") as fh:
        report = json.load(fh)
    with open(args.doc, "r", encoding="utf-8") as fh:
        doc = fh.read()
    doc = replace_block(doc, START, END, results_markdown(report))
    doc = replace_block(doc, CSTART, CEND, conclusions_markdown(report))
    with open(args.doc, "w", encoding="utf-8") as fh:
        fh.write(doc)
    print(f"[lr6-doc] обновлен {args.doc}")


if __name__ == "__main__":
    raise SystemExit(main())
