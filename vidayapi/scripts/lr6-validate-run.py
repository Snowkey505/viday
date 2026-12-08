#!/usr/bin/env python3
"""Fail rather than silently accepting missing or inconsistent LR6 results."""
import gzip
import json
from pathlib import Path
import re
import sys


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def main():
    dest, raw = map(Path, sys.argv[1:3])
    tracing, mode = sys.argv[3:5]
    def read(name):
        return json.loads((dest / name).read_text())
    report, meta, resources, monitor, traces = map(read, ('report.json', 'metadata.json', 'resource-summary.json', 'monitoring-summary.json', 'trace-summary.json'))
    require(meta['generator_exit_code'] == 0 and not report.get('early_stopped'), 'Generator failed or stopped early')
    require(sum(p['requests'] for p in report['phases']) > 0, 'No measured requests')
    require(meta.get('api_cpu_seconds_generator_window') is not None, 'No container CPU time')
    require(resources.get('components', {}).get('api', {}).get('samples', 0) > 0, 'Missing API resource samples')
    require(len(monitor.get('containers', {})) == 4, 'Missing monitoring resource samples (expected four containers)')
    require((traces['spans_total'] > 0) == (tracing == '1'), 'Unexpected span count')
    if tracing == '1':
        require(traces.get('kind_counts', {}).get('SERVER', 0) > 0, 'No HTTP server spans')
        require(not traces.get('malformed_lines'), 'Malformed NDJSON')
        samples = report.get('app_samples') or []
        require(samples and samples[-1].get('tracing_export_failures') == 0, 'Exporter failure or missing exporter counters')
    log = raw / 'application.log'
    require(log.exists(), 'Application log missing')
    files = [log, *sorted((raw / 'log-archives').glob('*'))]
    count, valid = 0, 0
    for path in files:
        opener = gzip.open if path.suffix == '.gz' else open
        with opener(path, 'rt', encoding='utf-8', errors='replace') as stream:
            for line in stream:
                if 'lr6.request method=' in line:
                    count += 1
                    valid += bool(re.search(r'\btraceId=[0-9a-f]{32}\b', line))
    require((count > 0) == (mode == 'extended'), 'Wrong logging profile')
    if mode == 'extended':
        require((valid > 0) == (tracing == '1'), 'Wrong trace context in request logs')
    (dest / 'validation.json').write_text(json.dumps({'request_log_lines': count, 'request_logs_with_trace_id': valid, 'ok': True}, indent=2)+'\n')


if __name__ == '__main__':
    main()
