"""Real Uvicorn process + local simulated llama backend, with real journal I/O."""
import json
import os
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlsplit

import requests


class Backend(BaseHTTPRequestHandler):
    model_requests = 0

    def log_message(self, *args):
        pass

    def respond(self, body, content_type='application/json'):
        content = body.encode() if isinstance(body, str) else json.dumps(body).encode()
        self.send_response(200)
        self.send_header('Content-Type', content_type)
        self.send_header('Content-Length', str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def do_GET(self):
        path = urlsplit(self.path).path
        if path == '/':
            return self.respond('<html><head></head><body>Local fixture</body></html>', 'text/html')
        if path == '/v1/models':
            return self.respond({'object': 'list', 'data': [{'id': 'fixture', 'meta': {'n_ctx_train': 1048576}}]})
        if path == '/props':
            props = {'model_path': 'fixture.gguf'} if getattr(self.server, 'report_timings', False) else {}
            return self.respond({'model_alias': 'fixture', **props, 'max_output_tokens': 1024,
                                 'default_generation_settings': {'n_ctx': 32768}, 'total_slots': 1})
        self.respond({'status': 'ok'})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get('Content-Length', '0'))) or b'{}')
        if self.path == '/tokenize':
            return self.respond({'tokens': [1, 2, 3]})
        if self.path == '/v1/chat/completions':
            type(self).model_requests += 1
            type(self).last_payload = body
            metadata = dict(model='fixture', timings={'prompt_n': 2, 'prompt_ms': 10,
                                                       'predicted_n': 3, 'predicted_ms': 60})
            if not getattr(self.server, 'report_timings', False):
                # The shared exclusive-mode fixture deliberately omits streamed model identity.
                metadata = {} if body.get('stream') else {'model': 'fixture'}
            if body.get('stream'):
                chunks = [
                    {**metadata, 'choices': [{'index': 0, 'delta': {'role': 'assistant', 'content': 'Live HTTP reply'}, 'finish_reason': 'stop'}]},
                    {'choices': [], 'usage': {'prompt_tokens': 3, 'completion_tokens': 3, 'total_tokens': 6}}]
                return self.respond(''.join('data: ' + json.dumps(c) + '\n\n' for c in chunks) + 'data: [DONE]\n\n', 'text/event-stream')
            return self.respond({'id': 'fixture', **metadata, 'choices': [
                {'index': 0, 'message': {'role': 'assistant', 'content': 'Live HTTP reply'}, 'finish_reason': 'stop'}],
                'usage': {'prompt_tokens': 3, 'completion_tokens': 3, 'total_tokens': 6}})
        self.respond({})


class LiveHTTPTests(unittest.TestCase):
    def test_launcher_browser_admission_stream_and_saved_result_over_http(self):
        self._exercise_listener('loopback')

    def test_shared_lan_receipt_requires_an_independent_observation_key(self):
        self._exercise_listener('open_network')

    def _exercise_shared_turn(self, base):
        trace, key = str(uuid.uuid4()), uuid.uuid4().hex
        monitor = {'X-Nexus-Execution-ID': trace}
        endpoint = base + '/gateway/telemetry'
        self.assertEqual(400, requests.get(endpoint, headers=monitor, timeout=4).status_code)
        monitor['X-Nexus-Observation-Key'] = key
        idle = requests.get(endpoint, headers=monitor, timeout=4).json()
        self.assertEqual('IDLE', idle['state'])
        body = dict(model='fixture', stream=False, max_tokens=128, messages=[dict(role='user', content='Hello')])
        answer = requests.post(base + '/chat/completions', json=body,
                               headers={**monitor, 'X-Nexus-Local-Only': '1'}, timeout=(3, 30))
        self.assertEqual(200, answer.status_code, answer.text)
        self.assertEqual(1, Backend.model_requests)
        self.assertEqual(idle['gatewayId'], answer.headers['X-Nexus-Gateway-ID'])
        self.assertNotIn(key, str(Backend.last_payload))
        sample = requests.get(endpoint, headers=monitor, timeout=4).json()
        self.assertEqual('VERIFIED', sample['state'], sample)
        self.assertEqual('fixture', sample['model'])
        self.assertEqual(50, sample['generationTps'])
        self.assertTrue(sample['localOnly'])
        self.assertNotIn('gpuScope', sample)
        monitor['X-Nexus-Observation-Key'] = uuid.uuid4().hex
        keys = [key, monitor['X-Nexus-Observation-Key']]
        other = requests.get(endpoint, headers=monitor, timeout=4).json()
        self.assertEqual('IDLE', other['state'])
        self.assertNotIn('model', other)
        # A new turn can repeat the exact prompt. Its observation must belong to fresh
        # inference, while reconnecting that attempt must still coalesce.
        attempt = str(uuid.uuid4())
        for attempt_number in range(2):
            headers = {'X-Nexus-Execution-ID': str(uuid.uuid4()), 'X-Nexus-Observation-Key': uuid.uuid4().hex,
                       'X-Gateway-Attempt-ID': attempt, 'X-Nexus-Local-Only': '1'}
            keys.append(headers['X-Nexus-Observation-Key'])
            repeat = requests.post(base + '/v1/chat/completions', json=dict(body, stream=True),
                                   headers=headers, timeout=(3, 30))
            self.assertEqual(200, repeat.status_code, repeat.text)
            self.assertIn('Live HTTP reply', repeat.text)
            self.assertEqual(2, Backend.model_requests)
            read = {k: v for k, v in headers.items() if k in ('X-Nexus-Execution-ID', 'X-Nexus-Observation-Key')}
            observed = requests.get(endpoint, headers=read, timeout=4)
            self.assertEqual(200, observed.status_code, observed.text)
            self.assertEqual('VERIFIED' if attempt_number == 0 else 'IDLE', observed.json()['state'])
        return keys

    @staticmethod
    def _observation_files(root):
        return (path for path in root.rglob('*') if path.is_file())

    def test_observation_storage_detects_a_key_in_a_nested_journal(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'data').mkdir()
            keys = [uuid.uuid4().hex for _ in range(4)]
            journal = root / 'data' / 'fixture.db-wal'
            journal.write_bytes(b'before' + keys[-1].encode() + b'after')
            self.assertEqual([journal], list(self._observation_files(root)))
            with self.assertRaisesRegex(AssertionError, 'Observation key persisted'):
                self._assert_no_observation_keys(journal, keys)

    def _assert_no_observation_keys(self, file, keys):
        data = file.read_bytes()
        for key in keys:
            self.assertFalse(key.encode() in data, f'Observation key persisted in {file.name}')

    @patch.dict(os.environ, {'NO_PROXY': '127.0.0.1,localhost', 'no_proxy': '127.0.0.1,localhost'})
    def _exercise_listener(self, mode):
        root = Path(__file__).resolve().parents[1]
        Backend.model_requests = 0
        with tempfile.TemporaryDirectory() as temp:
            temp = Path(temp)
            config = temp / 'mcp.json'
            config.write_text('{"mcpServers":{}}')
            backend = ThreadingHTTPServer(('127.0.0.1', 0), Backend)
            backend.report_timings = True
            backend_thread = threading.Thread(target=backend.serve_forever, daemon=True)
            backend_thread.start()
            with socket.socket() as reservation:
                reservation.bind(('127.0.0.1', 0))
                port = reservation.getsockname()[1]
            base = f'http://127.0.0.1:{port}'
            backend_url = f'http://127.0.0.1:{backend.server_port}' + ('/v1' if mode == 'open_network' else '')
            env = dict(os.environ, GATEWAY_PORT=str(port), LLAMA_BASE=backend_url,
                       GATEWAY_AUTH_MODE=mode, GATEWAY_JOB_DB=str(temp/'jobs.sqlite3'),
                       GATEWAY_AUTH_DB=str(temp/'auth.sqlite3'), MCP_CONFIG_PATH=str(config))
            for name in ('GATEWAY_ALLOWED_HOSTS', 'GATEWAY_ALLOWED_ORIGINS', 'GATEWAY_TRUSTED_USERS'):
                env.pop(name, None)
            with (temp/'server.log').open('w+') as log:
                process = subprocess.Popen([sys.executable, str(root/'gateway.py')], env=env,
                                           stdout=log, stderr=subprocess.STDOUT)
                observation_keys = []
                locked_files = set()
                try:
                    deadline = time.monotonic() + 15
                    while True:
                        if process.poll() is not None:
                            log.seek(0)
                            self.fail(log.read())
                        try:
                            if requests.get(base + '/gateway/live', timeout=0.3).status_code == 200:
                                break
                        except requests.RequestException:
                            pass
                        if time.monotonic() > deadline:
                            self.fail('Gateway startup deadline exceeded')
                        time.sleep(0.05)
                    self.assertEqual(requests.get(base+'/gateway/ready', timeout=4).status_code, 200)
                    capabilities = requests.get(base+'/v1/gateway/capabilities', params={'model': 'fixture'}, timeout=4)
                    self.assertEqual(200, capabilities.status_code, capabilities.text)
                    self.assertTrue(capabilities.json()['features']['execution_telemetry_v1'])
                    if mode == 'open_network':
                        observation_keys = self._exercise_shared_turn(base)
                        self.assertEqual(4, len(observation_keys))
                        for file in self._observation_files(temp):
                            try:
                                self._assert_no_observation_keys(file, observation_keys)
                            except PermissionError:
                                # Windows enforces live SQLite byte-range locks.
                                if os.name != 'nt':
                                    raise
                                locked_files.add(file)
                        return
                    limits = capabilities.json()['selectedModel']
                    self.assertTrue(limits['limitsVerified'])
                    self.assertEqual('fixture', limits['requestedModel'])
                    self.assertEqual('fixture', limits['reportedModel'])
                    self.assertEqual(32768, limits['contextTokens'])
                    self.assertEqual(1024, limits['maxOutputTokens'])
                    self.assertEqual('provider_reported', limits['outputLimitSource'])
                    self.assertEqual(0, Backend.model_requests)
                    invalid = requests.get(base+'/gateway/capabilities', params={'model': ' fixture '}, timeout=4)
                    self.assertEqual(400, invalid.status_code)
                    self.assertEqual('invalid_model_identifier', invalid.json()['error']['code'])
                    absent = requests.get(base+'/gateway/capabilities', params={'model': 'another'}, timeout=4).json()['selectedModel']
                    self.assertFalse(absent['limitsVerified'])
                    self.assertNotIn('reportedModel', absent)
                    self.assertEqual(0, Backend.model_requests)
                    self.assertIn('/gateway/browser-bootstrap.js', requests.get(base+'/', timeout=4).text)
                    headers = {'Origin': base}
                    self.assertEqual(requests.post(base+'/v1/chat/completions', json={}, headers=headers, timeout=4).status_code, 403)
                    headers['X-Gateway-CSRF'] = requests.get(base+'/gateway/session', headers=headers, timeout=4).json()['csrfToken']

                    def complete(payload):
                        # The non-streaming response includes the FULL-sync job and result commits.
                        # Bound connection setup separately from model execution and durable I/O.
                        before = Backend.model_requests
                        try:
                            return requests.post(base+'/v1/chat/completions', headers=headers,
                                                 timeout=(3, 30), json=payload)
                        except requests.Timeout as error:
                            jobs_db = (temp/'jobs.sqlite3').as_uri() + '?mode=ro'
                            try:
                                with closing(sqlite3.connect(jobs_db, uri=True, timeout=0.25)) as db:
                                    states = db.execute(
                                        "SELECT status, json_extract(public_json, '$.last_sequence') "
                                        'FROM gateway_jobs ORDER BY updated_at DESC LIMIT 2'
                                    ).fetchall()
                            except sqlite3.Error as journal_error:
                                states = type(journal_error).__name__
                            self.fail(f'{type(error).__name__} during chat (stream={payload["stream"]}, '
                                      f'backend calls this round={Backend.model_requests - before}, '
                                      f'latest journal states and sequences={states})')

                    result = complete({
                        'model': 'fixture', 'stream': True, 'messages': [{'role': 'user', 'content': 'Hi'}], 'max_tokens': 128})
                    self.assertEqual(result.status_code, 200, result.text)
                    self.assertIn('Live HTTP reply', result.text)
                    self.assertEqual(result.text.count('data: [DONE]'), 1)
                    saved = requests.get(base+'/gateway/jobs/'+result.headers['X-Gateway-Job-ID']+'/result', timeout=4)
                    self.assertEqual(saved.status_code, 200)
                    self.assertIn('Live HTTP reply', saved.text)
                    before_github = Backend.model_requests
                    github = complete({
                        'model': 'fixture', 'stream': False,
                        'messages': [{'role': 'user', 'content': 'Continue'}], 'max_tokens': 128,
                        'tools': [{'type': 'function', 'function': {'name': 'github_ci__github_api',
                                   'parameters': {'type': 'object', 'properties': {}}}}]})
                    self.assertEqual(200, github.status_code, github.text)
                    self.assertEqual('Live HTTP reply', github.json()['choices'][0]['message']['content'])
                    self.assertEqual(before_github + 1, Backend.model_requests)
                    stats = requests.get(base+'/gateway/admin/status', timeout=4).json()['github']
                    self.assertEqual(1, stats['modelRounds']['counts']['requests'])
                    self.assertEqual(1, stats['modelRounds']['counts']['catalogDiscoverySkipped'])
                    self.assertEqual(0, stats['modelRounds']['counts']['active'])
                    self.assertEqual(0, stats['immutableReads']['automaticRetries'])

                    for stream, endpoint in ((True, '/v1/chat/completions'), (False, '/chat/completions')):
                        trace = ('a' if stream else 'b') * 32
                        monitor = {'X-Nexus-Execution-ID': trace}
                        idle = requests.get(base+'/gateway/telemetry', headers=monitor, timeout=4).json()
                        self.assertEqual('IDLE', idle['state'])
                        self.assertTrue(idle['localBackend'])
                        selected = dict(headers, **monitor, **{'X-Nexus-Local-Only': '1'})
                        body = {'model': 'fixture', 'stream': stream, 'max_tokens': 128,
                                'messages': [{'role': 'user', 'content': 'Trace round ' + str(stream)}]}
                        if not stream:
                            body['tools'] = [{'type': 'function', 'function': {
                                'name': 'github_ci__github_api', 'parameters': {'type': 'object', 'properties': {}}}}]
                        before = Backend.model_requests
                        answer = requests.post(base+endpoint, json=body, headers=selected, timeout=(3, 30))
                        self.assertEqual(200, answer.status_code, answer.text)
                        self.assertIn('Live HTTP reply', answer.text)
                        self.assertEqual(before + 1, Backend.model_requests)
                        self.assertNotIn('_gateway_observation_id', Backend.last_payload)
                        self.assertNotIn('_gateway_local_only', Backend.last_payload)
                        sample = requests.get(base+'/v1/gateway/telemetry', headers=monitor, timeout=4).json()
                        self.assertEqual(idle['gatewayId'], answer.headers['X-Nexus-Gateway-ID'])
                        self.assertEqual(idle['gatewayId'], sample['gatewayId'])
                        self.assertEqual('VERIFIED', sample['state'], sample)
                        self.assertEqual('fixture', sample['model'])
                        self.assertEqual(trace, sample['executionId'])
                        self.assertEqual(3, sample['inputTokens'])
                        self.assertEqual(3, sample['outputTokens'])
                        self.assertEqual(200, sample['promptTps'])
                        self.assertEqual(50, sample['generationTps'])
                        self.assertNotIn('Live HTTP reply', str(sample))
                        self.assertNotIn('Trace round', str(sample))
                    wrong = dict(body, model='other-model')
                    selected['X-Nexus-Execution-ID'] = 'c' * 32
                    before = Backend.model_requests
                    denied = requests.post(base+'/chat/completions', json=wrong, headers=selected, timeout=15)
                    self.assertGreaterEqual(denied.status_code, 400)
                    self.assertEqual(before, Backend.model_requests)
                    sample = requests.get(base+'/gateway/telemetry',
                                          headers={'X-Nexus-Execution-ID': 'c' * 32}, timeout=4).json()
                    self.assertEqual('FAILED', sample['state'])
                finally:
                    process.terminate()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill(); process.wait(timeout=5)
                    backend.shutdown()
                    backend.server_close()
                    backend_thread.join(timeout=2)
                    # Always inspect every file after the child releases its locks.
                    if observation_keys:
                        log.flush()
                        for file in locked_files.union(self._observation_files(temp)):
                            self._assert_no_observation_keys(file, observation_keys)


if __name__ == '__main__':
    unittest.main()
