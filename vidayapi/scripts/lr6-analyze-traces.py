#!/usr/bin/env python3
"""ЛР6: сводка по NDJSON-спанам OpenTelemetry (выход Lr6FileSpanExporter).

    python3 scripts/lr6-analyze-traces.py --input traces.ndjson --out trace-summary.json

Считаем не только "сколько спанов", но и распределение длительностей, долю
дочерних спанов, ошибки, уникальные traceId и интенсивность экспорта — эти
цифры нужны и для отчёта, и для проверки, что трассировка реально работала.
"""
import argparse
import collections
import json
import statistics
from datetime import datetime, timezone

QUANTILES = (0.5, 0.75, 0.9, 0.95, 0.99)


def percentile(sorted_values, q):
    if not sorted_values:
        return 0.0
    pos = (len(sorted_values) - 1) * q
    low = int(pos)
    high = min(low + 1, len(sorted_values) - 1)
    return sorted_values[low] + (sorted_values[high] - sorted_values[low]) * (pos - low)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True)
    parser.add_argument("--out", required=True)
    args = parser.parse_args()

    spans = []
    malformed = 0
    with open(args.input, "r", encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except ValueError:
                malformed += 1
                continue
            if "traceId" in obj and "spanId" in obj:
                spans.append(obj)

    durations = sorted(int(s.get("durationMicros", 0)) for s in spans)
    names = collections.Counter(s.get("name", "-") for s in spans)
    kinds = collections.Counter(s.get("kind", "-") for s in spans)
    statuses = collections.Counter(s.get("status", "-") for s in spans)
    services = collections.Counter(s.get("service", "-") for s in spans)
    traces = collections.Counter(s.get("traceId", "") for s in spans)
    child_spans = sum(
        1 for s in spans if s.get("parentSpanId", "0") not in ("", "0" * 16)
    )
    start_ns = min((int(s.get("startEpochNanos", 0)) for s in spans), default=0)
    end_ns = max((int(s.get("endEpochNanos", 0)) for s in spans), default=0)
    window_s = max((end_ns - start_ns) / 1e9, 0.0)
    file_bytes = 0
    try:
        file_bytes = __import__("os").path.getsize(args.input)
    except OSError:
        pass

    summary = {
        "generated_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "input": args.input,
        "spans_total": len(spans),
        "malformed_lines": malformed,
        "unique_traces": len(traces),
        "unique_span_ids": len({s.get("spanId") for s in spans}),
        "child_spans": child_spans,
        "root_spans": len(spans) - child_spans,
        "traces_with_multiple_spans": sum(1 for n in traces.values() if n > 1),
        "status_counts": dict(statuses),
        "kind_counts": dict(kinds),
        "service_counts": dict(services),
        "top_span_names": [{"name": k, "count": v} for k, v in names.most_common(15)],
        "duration_micros": {
            "min": durations[0] if durations else 0,
            "p50": percentile(durations, 0.5),
            "p75": percentile(durations, 0.75),
            "p90": percentile(durations, 0.9),
            "p95": percentile(durations, 0.95),
            "p99": percentile(durations, 0.99),
            "max": durations[-1] if durations else 0,
            "mean": round(statistics.fmean(durations), 3) if durations else 0,
        },
        "export_window_seconds": round(window_s, 3),
        "spans_per_second": round(len(spans) / window_s, 3) if window_s else 0,
        "file_bytes": file_bytes,
    }
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print(f"[lr6-traces] {len(spans)} spans, {len(traces)} traces -> {args.out}")
    return 0 if spans and not malformed else 1


if __name__ == "__main__":
    raise SystemExit(main())
