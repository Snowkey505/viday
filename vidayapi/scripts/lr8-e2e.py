#!/usr/bin/env python3
"""E2E: VIDAY HTTP API -> PostgreSQL outbox -> real VK or HTTP mock.
Run only against isolated LR8 environment (test DB). No secrets written to results.
"""
import argparse
import json
import os
import pathlib
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[1]
PASSWORD = 'VidayLab8!42'


def http(base, method, path, body=None, token=None, expected=200, content_type='application/json'):
    headers = {'Content-Type': content_type}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    if body is not None and not isinstance(body, bytes):
        body = json.dumps(body).encode()
    req = urllib.request.Request(base + path, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as response:
            status, data = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, data = error.code, error.read()
    if status != expected:
        raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
    return json.loads(data) if data else None


class Stand:
    def __init__(self, base, db_container=None, mode='mock'):
        self.base = base
        self.db_container = db_container
        self.mode = mode
        self.suffix = uuid.uuid4().hex[:12]

    def api(self, *args, **kwargs):
        return http(self.base, *args, **kwargs)

    def sql(self, query):
        if self.db_container:
            command = ['docker', 'exec', '-i', self.db_container]
        else:
            command = [str(ROOT / 'scripts/lr8-env.sh'), self.mode, 'exec', '-T', 'postgres-test']
        return subprocess.check_output(command + ['psql', '-X', '-qAt', '-v', 'ON_ERROR_STOP=1',
                                                   '-U', 'viday_admin_user', '-d', 'viday', '-c', query],
                                       text=True, cwd=ROOT).strip()

    def user(self, label):
        name = f'lr8_{label}_{self.suffix}'
        user = self.api('POST', '/api/auth/register', {'username': name, 'password': PASSWORD}, expected=201)
        return int(user['id']), name, self.login(name)

    def login(self, name):
        return self.api('POST', '/api/auth/login', {'username': name, 'password': PASSWORD})['token']

    def creator(self):
        uid, name, token = self.user('creator')
        self.api('POST', '/api/users/me/channel/activate', token=token)
        return uid, name, self.login(name)

    def admin(self):
        uid, name, _ = self.user('admin')
        # Bootstrap test admin through DB, same as conventional test fixture setup.
        self.sql(f'UPDATE viday."user" SET role_id=(SELECT id FROM viday.role WHERE name=\'ADMIN\') WHERE id={uid}')
        return self.login(name)

    def link(self, admin_token, user_id, vk_id):
        self.api('PUT', f'/api/admin/users/{user_id}/vk-profile',
                 {'vkUserId': vk_id, 'consentConfirmed': True}, admin_token, 204)

    def follow(self, token, creator_id):
        self.api('POST', f'/api/users/{creator_id}/follow', token=token)

    def upload(self, token, name, access='PUBLIC'):
        with tempfile.TemporaryDirectory() as tmp:
            video, preview = pathlib.Path(tmp) / 'video.mp4', pathlib.Path(tmp) / 'preview.jpg'
            subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'lavfi', '-i',
                            'color=c=blue:s=128x72:r=10:d=1', '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
                            str(video)], check=True)
            subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'lavfi', '-i',
                            'color=c=blue:s=128x72', '-frames:v', '1', '-threads', '1', str(preview)], check=True)
            boundary = uuid.uuid4().hex
            parts = []
            for key, value in {'name': name, 'accessType': access}.items():
                parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode())
            for key, file, kind in [('file', video, 'video/mp4'), ('preview', preview, 'image/jpeg')]:
                parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"; filename="{file.name}"\r\nContent-Type: {kind}\r\n\r\n'.encode() + file.read_bytes() + b'\r\n')
            parts.append(f'--{boundary}--\r\n'.encode())
            result = self.api('POST', '/api/videos/upload', b''.join(parts), token,
                              content_type='multipart/form-data; boundary=' + boundary)
            return int(result['id'])

    def rows(self, content_id):
        return json.loads(self.sql(f"SELECT coalesce(json_agg(row_to_json(n) ORDER BY n.recipient_id),'[]'::json) FROM (SELECT recipient_id,vk_user_id,state,attempts,random_id,vk_message_id,error_code,message FROM viday.vk_notification WHERE content_id={int(content_id)}) n"))

    def wait(self, content_id, expected):
        deadline = time.monotonic() + 100
        while time.monotonic() < deadline:
            rows = self.rows(content_id)
            if {r['vk_user_id']: r['state'] for r in rows} == expected:
                return rows
            if any(r['state'] in ('FAILED','SKIPPED') and expected.get(r['vk_user_id']) != r['state'] for r in rows):
                raise AssertionError(f'unexpected terminal state: {rows}')
            time.sleep(1)
        raise AssertionError(f'outbox not delivered: {self.rows(content_id)}')

    def stream(self, token, name, access='PUBLIC'):
        return int(self.api('POST', '/api/streams', {'name': name, 'accessType': access, 'source': 'https://example.invalid/lr8-stream'}, token, 201)['contentId'])


def run(mode, stand, mock):
    admin = stand.admin()
    creator_id, creator, creator_token = stand.creator()
    # Real mode deliberately targets only the owner-provided, consented test account.
    vk_id = int(os.environ['VK_E2E_USER_ID']) if mode == 'real' else 900010
    if vk_id <= 0:
        raise ValueError('VK_E2E_USER_ID must be positive')
    follower_id, _, follower_token = stand.user('follower')
    stand.follow(follower_token, creator_id)
    stand.api('PUT', f'/api/admin/users/{follower_id}/vk-profile',
              {'vkUserId': vk_id, 'consentConfirmed': True}, follower_token, 403)
    stand.link(admin, follower_id, vk_id)
    assert stand.api('GET', '/api/users/me/vk-profile', token=follower_token)['vkUserId'] == vk_id
    _, _, no_vk_token = stand.user('no_vk')
    stand.follow(no_vk_token, creator_id)
    expected = {vk_id: 'SENT'}
    if mode == 'mock':
        for label, vk, state in [('second', 900011, 'SENT'), ('denied', 900001, 'FAILED'), ('retry', 900002, 'SENT')]:
            uid, _, token = stand.user(label)
            stand.link(admin, uid, vk)
            stand.follow(token, creator_id)
            expected[vk] = state
        uid, _, _ = stand.user('outsider')
        stand.link(admin, uid, 900012)  # Not subscribed, must not receive.
    title = 'LR8 видео ' + stand.suffix
    content = stand.upload(creator_token, title)
    rows = stand.wait(content, expected)
    message = f'У автора {creator} новое видео: {title}'
    assert len(rows) == len(expected) and all(row['message'] == message for row in rows)
    assert all(row['vk_message_id'] > 0 for row in rows if row['state'] == 'SENT')
    private = stand.upload(creator_token, 'private ' + stand.suffix, 'PRIVATE')
    assert stand.rows(private) == [], 'Private video generated notifications'
    if mode == 'mock':
        assert next(row for row in rows if row['vk_user_id'] == 900001)['error_code'] == 'VK_901'
        assert next(row for row in rows if row['vk_user_id'] == 900002)['attempts'] == 2
        captured = http(mock, 'GET', '/__admin/messages')
        sent = [r for r in captured['messages'] if r['message'] == message]
        assert {r['user_id'] for r in sent} == {900010, 900011, 900002}
        requests = [r for r in captured['requests'] if r['message'] == message and r['user_id'] == 900002]
        assert len(requests) == 2 and requests[0]['random_id'] == requests[1]['random_id']
        stream_name = 'LR8 live ' + stand.suffix
        stream_id = stand.stream(creator_token, stream_name, 'FOLLOWERS')
        assert stand.rows(stream_id) == [], 'Scheduled stream generated notifications'
        # Revoke before start; this recipient must not receive the next event.
        stand.api('DELETE', '/api/users/me/vk-profile', token=follower_token, expected=204)
        stand.api('GET', '/api/users/me/vk-profile', token=follower_token, expected=404)
        stand.api('POST', f'/api/streams/{stream_id}/start', token=creator_token)
        stream_rows = stand.wait(stream_id, {k: v for k, v in expected.items() if k != vk_id})
        assert all(r['message'] == f'У автора {creator} новая трансляция: {stream_name}' for r in stream_rows)
        stand.api('POST', f'/api/streams/{stream_id}/start', token=creator_token, expected=409)
        assert stand.rows(stream_id) == stream_rows
    # Do not publish a real account identifier in CI artifacts.
    return {'mode': mode, 'video_content_id': content, 'private_content_id': private,
            'sent': sum(r['state'] == 'SENT' for r in rows), 'failed': sum(r['state'] == 'FAILED' for r in rows),
            'attempts': sorted(r['attempts'] for r in rows), 'status': 'PASS',
            'vk_acknowledged': True, 'delivery_scope': 'VK API acceptance, not read receipt'}


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('mode', choices=['mock', 'real'])
    parser.add_argument('--output', default='lr8-results/e2e.json')
    args = parser.parse_args()
    result = run(args.mode, Stand(os.getenv('LR8_API_URL', 'http://127.0.0.1:18080'), mode=args.mode),
                 os.getenv('LR8_MOCK_URL', 'http://127.0.0.1:18081'))
    output = pathlib.Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + '\n')
    print(json.dumps(result, ensure_ascii=False))
