#!/usr/bin/env python3
"""ЛР6: измерение процессорного времени и памяти произвольной команды.

Запускает команду, каждые ``--interval`` секунд читает /proc=<pid> (включая
дочерние процессы, например test-JVM, которую fork'ует Gradle) и пишет JSON:
  cpu_seconds   — сумма utime+stime всех процессов (процессорное время),
  wall_seconds  — время от старта до выхода,
  rss_*_bytes   — резидентная память (VmRSS).

Используется в CI и локально, чтобы отдельно сравнить ресурсы тестов с
трассировкой и без, а также с разным логированием. Только stdlib.
"""
import argparse
import json
import os
import signal
import subprocess
import sys
import time

TICKS = os.sysconf("SC_CLK_TCK")
DIGITS = str.maketrans("", "", "0123456789")


def pid_stat(pid):
    try:
        with open(f"/proc/{pid}/stat", "r", encoding="utf-8") as fh:
            data = fh.read()
        # comm может содержать пробелы и скобки — берём всё после последней ')'.
        fields = data[data.rfind(")") + 2:].split()
        # поля 14/15 (utime/stime) — индексы 11/12 после смещения на state (индекс 0)
        return int(fields[11]), int(fields[12]), int(fields[1])
    except (OSError, ValueError, IndexError):
        return 0, 0, -1


def process_tree(root_pid):
    """Все PID в дереве потомков + корень."""
    try:
        names = [n for n in os.listdir("/proc") if n.isdigit()]
    except OSError:
        return [root_pid]
    parents = {}
    for name in names:
        pid = int(name)
        try:
            parts = pid_stat(pid)
            parents[pid] = parts[2]
        except Exception:
            continue
    result = {root_pid}
    changed = True
    while changed:
        changed = False
        for pid, parent in parents.items():
            if parent in result and pid not in result:
                result.add(pid)
                changed = True
    return sorted(result)


def snapshot(root_pid):
    total_ticks = 0
    total_rss = 0
    for pid in process_tree(root_pid):
        try:
            with open(f"/proc/{pid}/status", "r", encoding="utf-8") as fh:
                for line in fh:
                    if line.startswith("VmRSS:"):
                        total_rss += int(line.split()[1]) * 1024
                        break
        except (OSError, ValueError, IndexError):
            pass
        utime, stime, _ = pid_stat(pid)
        total_ticks += utime + stime
    return total_ticks / TICKS, total_rss


def split_argv(argv):
    """Разделяет аргументы на «наши опции» и «команду после --».

    ``argparse`` с ``nargs=REMAINDER`` некорректно обрабатывает явный ``--``
    (съедает и разделитель, и следующую за ним команду), поэтому режем argv
    вручную по первому отдельному ``--``. Так ``--out ... -- cmd arg`` и
    ``--out ... cmd arg`` работают одинаково надёжно.
    """
    if "--" in argv:
        idx = argv.index("--")
        return argv[:idx], argv[idx + 1:]
    return argv, []


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, help="файл JSON-отчёта")
    parser.add_argument("--interval", type=float, default=0.25)
    parser.add_argument("--label", default="")
    parser.add_argument("--env", action="append", default=[], help="KEY=VALUE (дублируется для каждого) ")
    own_argv, command = split_argv(sys.argv[1:])
    args = parser.parse_args(own_argv)
    if not command:
        parser.error("нужно указать команду после --")

    env = os.environ.copy()
    for item in args.env:
        if "=" in item:
            key, value = item.split("=", 1)
            env[key] = value

    start_wall = time.monotonic()
    started_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    child = subprocess.Popen(command, env=env)
    samples = []
    last_cpu = 0.0
    while child.poll() is None:
        try:
            cpu, rss = snapshot(child.pid)
            samples.append({
                "t": round(time.monotonic() - start_wall, 3),
                "cpu_s": round(cpu, 3),
                "rss_bytes": rss,
            })
            last_cpu = cpu
        except Exception as exc:  # /proc может исчезнуть между чтениями
            samples.append({"error": str(exc)})
        time.sleep(max(0.05, args.interval))
    wall = time.monotonic() - start_wall
    # Финальный снимок делать не обязательно: процесс уже исчез.
    rss_values = [s["rss_bytes"] for s in samples if s.get("rss_bytes", 0) > 0]
    report = {
        "label": args.label,
        "command": command,
        "started_at": started_at,
        "exit_code": child.returncode,
        "wall_seconds": round(wall, 3),
        "cpu_seconds": round(max(last_cpu, 0.0), 3),
        "cpu_percentage_of_one_core": round(100.0 * last_cpu / wall, 2) if wall else 0,
        "rss_max_bytes": max(rss_values) if rss_values else 0,
        "rss_mean_bytes": round(sum(rss_values) / len(rss_values)) if rss_values else 0,
        "samples": len(samples),
    }
    out_dir = os.path.dirname(os.path.abspath(args.out))
    os.makedirs(out_dir, exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print(f"[lr6-measure] {args.label or 'command'}: exit={report['exit_code']} "
          f"wall={report['wall_seconds']}s cpu={report['cpu_seconds']}s "
          f"rss_max={report['rss_max_bytes'] // (1024 * 1024)}MiB -> {args.out}")
    return child.returncode


if __name__ == "__main__":
    sys.exit(main())
