#!/usr/bin/env python3
"""ЛР6, требование 6: учёт ресурсов средств мониторинга (ЛР4-стенд).

Опрашивает `docker stats --no-stream` для Prometheus, Grafana, exporter и
benchmark-db (и любых дополнительных контейнеров через --containers), пишет
JSONL и компактный JSON-summary. Запускается на всё время нагрузочного прогона:

    python3 scripts/lr6-monitoring-sampler.py --out m.jsonl --run-id LR6_ID &
    ... прогон ...
    kill -TERM $!   # или --duration

Docker CPU% здесь "как есть" (100% = одно ядро хоста) — мониторинг изолирован
на отдельных cpuset, поэтому это значение сопоставимо между прогонами.
"""
import argparse
import json
import os
import re
import signal
import subprocess
import sys
import time
from datetime import datetime, timezone

DEFAULT_CONTAINERS = (
    "viday_prometheus,viday_grafana,viday_loadtest_exporter,viday_bench_postgres"
)
STOP = False


def on_stop(_signum, _frame):
    global STOP
    STOP = True


def parse_size(text):
    m = re.match(r"^\s*([0-9.]+)\s*([KMGTP]?i?B)\s*$", text, re.IGNORECASE)
    if not m:
        return 0
    value = float(m.group(1))
    unit = m.group(2).lower().replace("ib", "b").replace("i", "")
    factors = {"b": 1, "kb": 1024, "mb": 1024 ** 2, "gb": 1024 ** 3, "tb": 1024 ** 4}
    return int(value * factors.get(unit, 1))


def docker_stats():
    fmt = "{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}\t{{.PIDs}}"
    result = subprocess.run(
        ["docker", "stats", "--no-stream", "--format", fmt],
        capture_output=True, text=True, timeout=30, check=False,
    )
    rows = {}
    for line in result.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) < 4:
            continue
        name, cpu, mem, pids = parts[0], parts[1], parts[2], parts[3]
        used = mem.split("/")[0].strip() if "/" in mem else mem.strip()
        rows[name] = {
            "cpu_percent": float(re.sub("[^0-9.]", "", cpu) or 0),
            "memory_bytes": parse_size(used),
            "pids": int(re.sub("[^0-9]", "", pids) or 0),
        }
    return rows


def summarize(samples):
    out = {}
    for name in sorted({k for row in samples for k in row["containers"]}):
        cpu = [row["containers"][name]["cpu_percent"] for row in samples if name in row["containers"]]
        mem = [row["containers"][name]["memory_bytes"] for row in samples if name in row["containers"]]
        if not cpu:
            continue
        cpu_sorted = sorted(cpu)
        mem_sorted = sorted(mem)
        out[name] = {
            "samples": len(cpu),
            "cpu_percent": {
                "min": round(cpu_sorted[0], 3),
                "median": round(cpu_sorted[len(cpu_sorted) // 2], 3),
                "max": round(cpu_sorted[-1], 3),
                "mean": round(sum(cpu) / len(cpu), 3),
            },
            "memory_mib": {
                "min": round(mem_sorted[0] / 1048576, 2),
                "median": round(mem_sorted[len(mem_sorted) // 2] / 1048576, 2),
                "max": round(mem_sorted[-1] / 1048576, 2),
                "mean": round(sum(mem) / len(mem) / 1048576, 2),
            },
        }
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True)
    parser.add_argument("--summary", default="")
    parser.add_argument("--run-id", default="")
    parser.add_argument("--interval", type=float, default=5.0)
    parser.add_argument("--duration", type=float, default=0.0)
    parser.add_argument("--containers", default=DEFAULT_CONTAINERS)
    args = parser.parse_args()

    signal.signal(signal.SIGTERM, on_stop)
    signal.signal(signal.SIGINT, on_stop)
    wanted = set(filter(None, (x.strip() for x in args.containers.split(","))))
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    samples = []
    started = time.monotonic()
    print(f"[lr6-monitor] watching: {', '.join(sorted(wanted))} -> {args.out}", flush=True)
    while not STOP:
        ts = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        try:
            all_rows = docker_stats()
            selected = {k: v for k, v in all_rows.items() if k in wanted}
            samples.append({"ts": ts, "t": round(time.monotonic() - started, 3),
                            "run_id": args.run_id, "containers": selected})
        except Exception as exc:
            samples.append({"ts": ts, "error": str(exc), "containers": {}})
        if args.duration and time.monotonic() - started >= args.duration:
            break
        time.sleep(max(0.5, args.interval))
    with open(args.out, "w", encoding="utf-8") as fh:
        for sample in samples:
            fh.write(json.dumps(sample, ensure_ascii=False, separators=(",", ":")) + "\n")
    summary = {"run_id": args.run_id, "samples": len(samples),
               "containers": summarize(samples)}
    summary_path = args.summary or args.out.replace(".jsonl", "-summary.json")
    with open(summary_path, "w", encoding="utf-8") as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print(f"[lr6-monitor] {len(samples)} samples -> {summary_path}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
