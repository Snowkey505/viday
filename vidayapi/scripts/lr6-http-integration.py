#!/usr/bin/env python3
"""CI integration: real application JVM, four configurations, identical read-only HTTP requests."""
import argparse
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import time
import urllib.request
import uuid


def snapshot(pid):
    fields = Path(f'/proc/{pid}/stat').read_text().rsplit(')', 1)[1].split()
    return ((int(fields[11]) + int(fields[12])) / os.sysconf('SC_CLK_TCK'),
            int(fields[21]) * os.sysconf('SC_PAGE_SIZE'))


def http(url, trace_id=None):
    headers = {'traceparent': f'00-{trace_id}-1234567890abcdef-01'} if trace_id else {}
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=5) as response:
        if response.status != 200:
            raise RuntimeError(f'HTTP {response.status}')
        response.read()


def run(jar, out, mode, tracing, requests):
    label = f'{mode}-{str(tracing).lower()}'
    trace = out / f'traces-{label}.ndjson'
    log = out / f'application-{label}.log'
    console = out / f'console-{label}.log'
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    env = os.environ.copy()
    env.update(SPRING_PROFILES_ACTIVE=f'lr6-{mode}' + ('' if tracing else ',lr6-no-tracing'),
               VIDAY_TRACING_ENABLED=str(tracing).lower(), VIDAY_TRACING_SAMPLING='1.0',
               VIDAY_TRACING_FILE=str(trace), LOGGING_FILE_NAME=str(log),
               SERVER_PORT=str(port), SERVER_ADDRESS='127.0.0.1', VIDAY_CONSOLE_ENABLED='false',
               SPRING_DATASOURCE_URL=env.get('VIDAY_TEST_JDBC_URL', 'jdbc:postgresql://localhost:55432/viday'),
               SPRING_DATASOURCE_USERNAME=env.get('VIDAY_TEST_DB_USER', 'viday_admin_user'),
               SPRING_DATASOURCE_PASSWORD=env.get('VIDAY_TEST_DB_PASSWORD', 'admin_password_change_me'),
               SPRING_DATA_REDIS_HOST=env.get('VIDAY_TEST_REDIS_HOST', 'localhost'),
               SPRING_DATA_REDIS_PORT=env.get('VIDAY_TEST_REDIS_PORT', '56380'),
               MINIO_ENDPOINT=env.get('VIDAY_TEST_MINIO_ENDPOINT', 'http://localhost:59002'),
               MINIO_PUBLIC_ENDPOINT=env.get('VIDAY_TEST_MINIO_ENDPOINT', 'http://localhost:59002'))
    url = f'http://127.0.0.1:{port}/api/videos?page=0&size=1'
    ids = {uuid.uuid4().hex for _ in range(requests)}
    with console.open('w') as stream:
        proc = subprocess.Popen(['java', '-Xms128m', '-Xmx512m', '-jar', str(jar)],
                                env=env, stdout=stream, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 120
            while True:
                if proc.poll() is not None or time.monotonic() >= deadline:
                    raise RuntimeError(f'{label}: API not ready; see {console}')
                try:
                    http(url)
                    break
                except (OSError, RuntimeError):
                    time.sleep(1)
            for _ in range(10):
                http(url)
            cpu0, rss0 = snapshot(proc.pid)
            started = time.monotonic()
            rss = [rss0]
            for tid in sorted(ids):
                http(url, tid)
                rss.append(snapshot(proc.pid)[1])
            # Include equal quiet interval to allow asynchronous batch export.
            time.sleep(2)
            cpu1, rss1 = snapshot(proc.pid)
            rss.append(rss1)
            wall = time.monotonic() - started
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=30)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
                raise RuntimeError(f'{label}: JVM did not shut down cleanly')
    spans = [json.loads(line) for line in trace.read_text().splitlines() if line.strip()] if trace.exists() else []
    actual = {s.get('traceId') for s in spans if s.get('kind') == 'SERVER'} & ids
    if tracing and actual != ids:
        raise RuntimeError(f'{label}: only {len(actual)}/{len(ids)} HTTP traces exported')
    if not tracing and spans:
        raise RuntimeError(f'{label}: tracing OFF but {len(spans)} spans exported')
    lines = [line for line in log.read_text().splitlines() if 'lr6.request method=' in line]
    if mode == 'default' and lines:
        raise RuntimeError(f'{label}: request logging unexpectedly enabled')
    if mode == 'extended':
        if len(lines) < requests:
            raise RuntimeError(f'{label}: missing request logs')
        log_ids = {m.group(1) for line in lines if (m := re.search(r'\btraceId=([0-9a-f]{32})\b', line))}
        if tracing and not ids <= log_ids:
            raise RuntimeError(f'{label}: HTTP trace/log correlation failed')
        if not tracing and log_ids:
            raise RuntimeError(f'{label}: OFF still has trace context')
    result = dict(label=label, requests=requests, wall_seconds=wall, cpu_seconds=cpu1-cpu0,
                  cpu_ms_per_request=(cpu1-cpu0)*1000/requests,
                  cpu_percentage_of_one_core=(cpu1-cpu0)/wall*100,
                  rss_max_bytes=max(rss), rss_mean_bytes=sum(rss)/len(rss),
                  spans_in_file=len(spans), http_traces_matched=len(actual),
                  request_log_lines=len(lines), exit_code=0,
                  measurement_scope='application JVM only; HTTP requests + 2s batch drain; RSS sampled')
    (out / f'resources-{label}.json').write_text(json.dumps(result, indent=2)+'\n')
    print(f'{label}: OK ({len(actual)} HTTP traces, {len(lines)} request log lines)', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--requests', type=int, default=100)
    args = parser.parse_args()
    if args.requests <= 0:
        parser.error('--requests must be positive')
    for mode in ('default', 'extended'):
        for tracing in (False, True):
            run(args.jar.resolve(), args.out.resolve(), mode, tracing, args.requests)


if __name__ == '__main__':
    main()
