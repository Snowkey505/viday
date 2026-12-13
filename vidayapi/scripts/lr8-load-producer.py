#!/usr/bin/env python3
"""A low, fixed-rate publication stream concurrent with the unchanged LR4 soak.
Creates new test accounts, links one synthetic VK ID, starts/stops a new stream
at each interval, and waits for all outbox deliveries at shutdown.
"""
import argparse
import importlib.util
import json
import pathlib
import signal
import time

spec = importlib.util.spec_from_file_location('e2e', pathlib.Path(__file__).with_name('lr8-e2e.py'))
e2e = importlib.util.module_from_spec(spec)
spec.loader.exec_module(e2e)

stop = False

def stop_handler(*_):
    global stop
    stop = True


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--db-container', required=True)
    parser.add_argument('--api', default='http://127.0.0.1:18082')
    parser.add_argument('--mock', default='http://127.0.0.1:18083')
    parser.add_argument('--interval', type=float, default=5.0)
    parser.add_argument('--output', type=pathlib.Path, required=True)
    args = parser.parse_args()
    assert args.interval > 0
    signal.signal(signal.SIGTERM, stop_handler)
    signal.signal(signal.SIGINT, stop_handler)
    stand = e2e.Stand(args.api, args.db_container)
    admin = stand.admin()
    creator_id, creator, creator_token = stand.creator()
    follower_id, _, follower_token = stand.user('follower')
    stand.follow(follower_token, creator_id)
    stand.link(admin, follower_id, 990008)
    ids = []
    start = time.monotonic()
    next_at = start
    while not stop:
        if time.monotonic() < next_at:
            time.sleep(min(.2, next_at - time.monotonic()))
            continue
        name = f'LR8 load {stand.suffix} {len(ids)+1}'
        content_id = stand.stream(creator_token, name)
        stand.api('POST', f'/api/streams/{content_id}/start', token=creator_token)
        ids.append(content_id)
        stand.api('POST', f'/api/streams/{content_id}/stop', token=creator_token)
        next_at += args.interval
        # Do not burst if the backend is slower than the target interval.
        next_at = max(next_at, time.monotonic())
    duration = time.monotonic() - start
    assert ids, 'No publications made during LR4 load'
    all_rows = []
    for content_id in ids:
        rows = stand.wait(content_id, {990008: 'SENT'})
        all_rows.extend(rows)
    captured = e2e.http(args.mock, 'GET', '/__admin/messages')
    messages = [m for m in captured['messages'] if stand.suffix in m['message']]
    assert len(messages) == len(ids), 'Lost or duplicated VK notifications'
    assert {m['random_id'] for m in messages} == {r['random_id'] for r in all_rows}
    result = {'status': 'PASS', 'publications': len(ids), 'sent': len(messages),
              'attempts': sum(r['attempts'] for r in all_rows), 'failed': 0,
              'target_interval_seconds': args.interval, 'producer_duration_seconds': round(duration, 2),
              'mode': 'mock', 'creator': creator}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(result))

if __name__ == '__main__':
    main()
