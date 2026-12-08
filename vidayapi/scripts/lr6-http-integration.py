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
from urllib.parse import urlsplit
import sys
import uuid

HTTP_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def snapshot(pid):
    fields = Path(f'/proc/{pid}/stat').read_text().rsplit(')', 1)[1].split()
    return ((int(fields[11]) + int(fields[12])) / os.sysconf('SC_CLK_TCK'),
            int(fields[21]) * os.sysconf('SC_PAGE_SIZE'))


def stand_environment():
    env = os.environ.copy()
    env.update(
        SPRING_DATASOURCE_URL=env.get('VIDAY_TEST_JDBC_URL', 'jdbc:postgresql://localhost:55432/viday'),
        SPRING_DATASOURCE_USERNAME=env.get('VIDAY_TEST_DB_USER', 'viday_admin_user'),
        SPRING_DATASOURCE_PASSWORD=env.get('VIDAY_TEST_DB_PASSWORD', 'admin_password_change_me'),
        SPRING_DATA_REDIS_HOST=env.get('VIDAY_TEST_REDIS_HOST', 'localhost'),
        SPRING_DATA_REDIS_PORT=env.get('VIDAY_TEST_REDIS_PORT', '56380'),
        MINIO_ENDPOINT=env.get('VIDAY_TEST_MINIO_ENDPOINT', 'http://localhost:59002'),
        MINIO_PUBLIC_ENDPOINT=env.get('VIDAY_TEST_MINIO_ENDPOINT', 'http://localhost:59002'),
    )
    return env


def check_stand():
    env = stand_environment()
    jdbc = env['SPRING_DATASOURCE_URL']
    if not jdbc.startswith('jdbc:postgresql://'):
        raise RuntimeError('LR6: expected a PostgreSQL JDBC URL')
    db = urlsplit(jdbc.removeprefix('jdbc:'))
    db_env = dict(env, PGPASSWORD=env['SPRING_DATASOURCE_PASSWORD'], PGCONNECT_TIMEOUT='5')
    try:
        check = subprocess.run(
            ['psql', '-X', '-w', '-h', db.hostname, '-p', str(db.port or 5432),
             '-U', env['SPRING_DATASOURCE_USERNAME'], '-d', db.path.lstrip('/'),
             '-v', 'ON_ERROR_STOP=1', '-Atc',
             "SELECT to_regclass('viday.role') IS NOT NULL AND "
             "to_regclass('viday.auth_preauth_session') IS NOT NULL"],
            env=db_env, capture_output=True, text=True, timeout=10,
        )
        if check.returncode != 0 or check.stdout.strip() != 't':
            raise RuntimeError('PostgreSQL connection or schema check failed: ' + check.stderr.strip())
    except (OSError, subprocess.TimeoutExpired, RuntimeError) as exc:
        raise RuntimeError(f'LR6: PostgreSQL at {db.hostname}:{db.port or 5432} is not ready; '
                           f'run test-runner via docker compose (not standalone docker run): {exc}') from exc
    try:
        with socket.create_connection((env['SPRING_DATA_REDIS_HOST'], int(env['SPRING_DATA_REDIS_PORT'])), timeout=5) as conn:
            conn.sendall(b'*1\r\n$4\r\nPING\r\n')
            with conn.makefile('rb') as reply:
                if reply.readline() != b'+PONG\r\n':
                    raise RuntimeError('Redis did not return PONG')
        http(env['MINIO_ENDPOINT'].rstrip('/') + '/minio/health/live')
    except (OSError, RuntimeError) as exc:
        raise RuntimeError(f'LR6: Redis/MinIO not ready: {exc}') from exc
    print('LR6: PostgreSQL schema, Redis and MinIO ready', flush=True)


def log_tail(path, lines=100):
    if path.is_file():
        # Read only the end even if extended logging produced a large file.
        with path.open('rb') as stream:
            stream.seek(max(0, path.stat().st_size - 65536))
            tail = stream.read().decode('utf-8', errors='replace').splitlines()[-lines:]
        print(f'--- {path.name} (tail) ---', file=sys.stderr, flush=True)
        print('\n'.join(tail), file=sys.stderr, flush=True)


def http(url, trace_id=None):
    headers = {'traceparent': f'00-{trace_id}-1234567890abcdef-01'} if trace_id else {}
    with HTTP_OPENER.open(urllib.request.Request(url, headers=headers), timeout=5) as response:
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
    env = stand_environment()
    env.update(SPRING_PROFILES_ACTIVE=f'lr6-{mode}' + ('' if tracing else ',lr6-no-tracing'),
               VIDAY_TRACING_ENABLED=str(tracing).lower(), VIDAY_TRACING_SAMPLING='1.0',
               VIDAY_TRACING_FILE=str(trace), LOGGING_FILE_NAME=str(log),
               SERVER_PORT=str(port), SERVER_ADDRESS='127.0.0.1', VIDAY_CONSOLE_ENABLED='false')
    url = f'http://127.0.0.1:{port}/api/videos?page=0&size=1'
    readiness = f'http://127.0.0.1:{port}/actuator/health/readiness'
    ids = {uuid.uuid4().hex for _ in range(requests)}
    print(f'{label}: starting application JVM on port {port}', flush=True)
    with console.open('w') as stream:
        proc = subprocess.Popen(['java', '-Xms128m', '-Xmx512m', '-jar', str(jar)],
                                env=env, stdout=stream, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 120
            last_error = 'no response yet'
            while True:
                if proc.poll() is not None:
                    raise RuntimeError(f'{label}: JVM exited with code {proc.returncode}; last HTTP check: {last_error}')
                if time.monotonic() >= deadline:
                    raise RuntimeError(f'{label}: API not ready after 120s; last HTTP check: {last_error}')
                try:
                    http(readiness)
                    http(url)
                    break
                except (OSError, RuntimeError) as exc:
                    last_error = str(exc)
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
            if proc.poll() is None:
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
    parser.add_argument('--check-stand', action='store_true')
    parser.add_argument('--jar', type=Path)
    parser.add_argument('--out', type=Path)
    parser.add_argument('--requests', type=int, default=100)
    args = parser.parse_args()
    if args.check_stand:
        check_stand()
        return
    if args.jar is None or args.out is None:
        parser.error('--jar and --out are required for HTTP integration')
    if not args.jar.is_file():
        parser.error(f'JAR does not exist: {args.jar}')
    args.out.mkdir(parents=True, exist_ok=True)
    if args.requests <= 0:
        parser.error('--requests must be positive')
    for mode in ('default', 'extended'):
        for tracing in (False, True):
            label = f'{mode}-{str(tracing).lower()}'
            try:
                run(args.jar.resolve(), args.out.resolve(), mode, tracing, args.requests)
            except Exception:
                log_tail(args.out / f'console-{label}.log')
                # Console usually duplicates application logs. Fallback if console is empty.
                console = args.out / f'console-{label}.log'
                if not console.exists() or console.stat().st_size == 0:
                    log_tail(args.out / f'application-{label}.log')
                raise


if __name__ == '__main__':
    main()
