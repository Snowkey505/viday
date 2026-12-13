#!/usr/bin/env python3
"""Executable isolated contract tests for the HTTP mock (no Docker, no network services)."""
import importlib.util
import json
import pathlib
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request

MOCK = pathlib.Path(__file__).resolve().parents[1] / 'docker/vk-mock/server.py'
spec = importlib.util.spec_from_file_location('vk_mock', MOCK)
mock = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mock)


class Contract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = mock.ThreadingHTTPServer(('127.0.0.1', 0), mock.Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f'http://127.0.0.1:{cls.server.server_port}'

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def setUp(self):
        with mock.LOCK:
            mock.MESSAGES.clear()
            mock.REQUESTS.clear()

    def call(self, params=None, path='/method/messages.send'):
        req = urllib.request.Request(self.base + path, data=urllib.parse.urlencode(params).encode() if params is not None else None)
        with urllib.request.urlopen(req, timeout=5) as response:
            self.assertEqual(response.status, 200)
            return json.load(response)

    def form(self, **changes):
        return dict({'user_id': 123, 'random_id': 456, 'message': 'У автора тест & + новое видео: а',
                     'v': '5.199', 'access_token': 'lr8-mock-token'}, **changes)

    def test_success_and_deduplication(self):
        form = self.form()
        first = self.call(form)
        self.assertGreater(first['response'], 0)
        self.assertEqual(first, self.call(form))
        state = self.call(path='/__admin/messages')
        self.assertEqual(len(state['messages']), 1)
        self.assertEqual(len(state['requests']), 2)
        self.assertEqual(state['messages'][0]['message'], form['message'])
        self.assertNotIn('access_token', str(state))

    def test_denied(self):
        self.assertEqual(self.call(self.form(user_id=900001))['error']['error_code'], 901)
        self.assertEqual(self.call(path='/__admin/messages')['messages'], [])

    def test_rate_limit_and_retry(self):
        form = self.form(user_id=900002)
        self.assertEqual(self.call(form)['error']['error_code'], 6)
        self.assertGreater(self.call(form)['response'], 0)
        self.assertEqual(len(self.call(path='/__admin/messages')['messages']), 1)

    def test_validation(self):
        for form, error in [(self.form(access_token='not-a-token'), 5), (self.form(v='0'), 100),
                            (self.form(random_id=0), 100), (self.form(user_id=-1), 100),
                            (self.form(message=''), 100)]:
            with self.subTest(error=error, keys=list(form)):
                self.assertEqual(self.call(form)['error']['error_code'], error)
        missing = self.form()
        del missing['random_id']
        self.assertEqual(self.call(missing)['error']['error_code'], 100)

    def test_health(self):
        self.assertEqual(self.call(path='/health'), {'status': 'ok'})

if __name__ == '__main__':
    unittest.main(verbosity=2)
