"""LR8 VK Messages API test double, standard library only. Never forwards requests."""
import json
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs

TOKEN = 'lr8-mock-token'
VERSION = os.getenv('VK_MOCK_VERSION', '5.199')
LOCK = threading.Lock()
MESSAGES = {}
REQUESTS = []
# Test accounts with deterministic failure behavior; all other positive IDs accepted.
DENIED = 900001
RETRY = 900002

class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        # Do not log request URLs or form bodies (access_token).
        pass

    def reply(self, body, status=200):
        data = json.dumps(body, ensure_ascii=False).encode('utf-8')
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def error(self, code, message):
        self.reply({'error': {'error_code': code, 'error_msg': message}})

    def do_GET(self):
        if self.path == '/health':
            self.reply({'status': 'ok'})
        elif self.path == '/__admin/messages':
            with LOCK:
                self.reply({'messages': list(MESSAGES.values()), 'requests': list(REQUESTS)})
        else:
            self.reply({'error': 'not found'}, 404)

    def do_POST(self):
        if self.path != '/method/messages.send':
            return self.reply({'error': 'not found'}, 404)
        if self.headers.get_content_type() != 'application/x-www-form-urlencoded':
            return self.error(100, 'Invalid request content type')
        try:
            length = int(self.headers.get('Content-Length', '0'))
            if not 0 < length <= 100000:
                return self.error(100, 'Invalid request length')
            params = parse_qs(self.rfile.read(length).decode('utf-8'), strict_parsing=True)
            if any(len(values) != 1 for values in params.values()):
                return self.error(100, 'Duplicate parameter')
            form = {k: v[0] for k, v in params.items()}
            if form.get('access_token') != TOKEN:
                return self.error(5, 'User authorization failed')
            if form.get('v') != VERSION:
                return self.error(100, 'Invalid API version')
            user = int(form['user_id'])
            random_id = int(form['random_id'])
            message = form['message']
            if not 0 < user <= 9223372036854775807 or not 0 < random_id <= 2147483647 or not 0 < len(message) <= 9000:
                raise ValueError('invalid params')
        except (KeyError, ValueError, UnicodeError):
            return self.error(100, 'One of the parameters specified was missing or invalid')
        key = (user, random_id)
        with LOCK:
            REQUESTS.append({'user_id': user, 'random_id': random_id, 'message': message})
            if user == DENIED:
                return self.error(901, 'Cannot send messages to this user')
            if user == RETRY and sum((r['user_id'], r['random_id']) == key for r in REQUESTS) == 1:
                return self.error(6, 'Too many requests per second')
            if key not in MESSAGES:
                MESSAGES[key] = {'user_id': user, 'random_id': random_id, 'message': message,
                                 'message_id': len(MESSAGES) + 1}
            self.reply({'response': MESSAGES[key]['message_id']})

if __name__ == '__main__':
    ThreadingHTTPServer(('0.0.0.0', int(os.getenv('PORT', '8081'))), Handler).serve_forever()
