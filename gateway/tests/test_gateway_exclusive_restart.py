"""Kill a real Gateway before inference and recover its original durable job."""
from contextlib import closing
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest

import requests

from test_gateway_v14_http import Backend
from test_gateway_exclusive_contract import payload


class ExclusiveRestartTests(unittest.TestCase):
    def test_restart_before_physical_dispatch_preserves_job(self):
        root = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            backend = ThreadingHTTPServer(('127.0.0.1', 0), Backend)
            thread = threading.Thread(target=backend.serve_forever, daemon=True)
            thread.start()
            Backend.model_requests = 0
            with socket.socket() as reservation:
                reservation.bind(('127.0.0.1', 0))
                port = reservation.getsockname()[1]
            base = f'http://127.0.0.1:{port}'
            config = temp / 'mcp.json'
            config.write_text('{"mcpServers":{}}')
            env = dict(os.environ, GATEWAY_HOST='127.0.0.1', GATEWAY_PORT=str(port),
                       LLAMA_BASE=f'http://127.0.0.1:{backend.server_port}',
                       GATEWAY_AUTH_MODE='loopback', GATEWAY_DURABLE_JOBS='true',
                       GATEWAY_JOB_DB=str(temp / 'jobs.sqlite3'), GATEWAY_AUTH_DB=str(temp / 'auth.sqlite3'),
                       GATEWAY_DEBUG_LOG=str(temp / 'debug.jsonl'), GATEWAY_ACTIVITY_STATE=str(temp / 'activity.json'),
                       MCP_CONFIG_PATH=str(config), PYTHONPATH=str(root),
                       NO_PROXY='127.0.0.1,localhost', no_proxy='127.0.0.1,localhost',
                       EXCLUSIVE_TEST_MARKER=str(temp / 'entered'))
            for key in ('GATEWAY_ALLOWED_HOSTS', 'GATEWAY_ALLOWED_ORIGINS', 'GATEWAY_TRUSTED_USERS'):
                env.pop(key, None)
            blocked = """
import os, time
from pathlib import Path
import gateway_v14
def wait_before_dispatch(*args):
    Path(os.environ['EXCLUSIVE_TEST_MARKER']).write_text('entered')
    time.sleep(120)
gateway_v14.runtime._process_chat_payload_core = wait_before_dispatch
gateway_v14.main()
"""
            process = None
            def wait_for(predicate, seconds=20):
                deadline = time.monotonic() + seconds
                while time.monotonic() < deadline:
                    if process.poll() is not None:
                        self.fail('Gateway exited: ' + (temp / 'server.log').read_text(errors='replace')[-4000:])
                    try:
                        if predicate():
                            return
                    except requests.RequestException:
                        pass
                    time.sleep(.05)
                self.fail('Gateway qualification timed out: ' + (temp / 'server.log').read_text(errors='replace')[-4000:])
            def ready():
                return requests.get(base + '/gateway/live', timeout=.5).status_code == 200
            try:
                with (temp / 'server.log').open('w', encoding='utf-8') as log:
                    process = subprocess.Popen([sys.executable, '-c', blocked], env=env, stdout=log, stderr=subprocess.STDOUT)
                    wait_for(ready)
                    body = payload()
                    body['model'] = 'fixture'
                    def submit():
                        try:
                            requests.post(base + '/v1/chat/completions', json=body, timeout=30)
                        except requests.RequestException:
                            pass  # The first process is deliberately terminated.
                    request = threading.Thread(target=submit, daemon=True)
                    request.start()
                    wait_for(lambda: (temp / 'entered').exists())
                    with closing(sqlite3.connect(temp / 'jobs.sqlite3')) as db:
                        job_id, state, saved = db.execute(
                            "SELECT job_id,dispatch_state,payload_json FROM gateway_generation_admissions").fetchone()
                        self.assertEqual('dispatched', state)
                        self.assertIsNotNone(saved)
                    self.assertEqual(0, Backend.model_requests)
                    process.kill()
                    process.wait(timeout=10)
                    request.join(timeout=5)
                    process = subprocess.Popen([sys.executable, str(root / 'gateway.py')], env=env,
                                               stdout=log, stderr=subprocess.STDOUT)
                    wait_for(ready)
                    result = {}
                    def finished():
                        response = requests.get(base + '/gateway/jobs/' + job_id + '/result', timeout=1)
                        if response.status_code != 200:
                            return False
                        result.update(response.json())
                        return result.get('job', {}).get('status') == 'completed'
                    wait_for(finished)
                    self.assertEqual(job_id, result['job']['job_id'])
                    self.assertEqual('GATEWAY_EXCLUSIVE', result['job']['execution_mode'])
                    self.assertEqual(1, Backend.model_requests)
                    with closing(sqlite3.connect(temp / 'jobs.sqlite3')) as db:
                        self.assertIsNone(db.execute('SELECT payload_json FROM gateway_generation_admissions WHERE job_id=?',
                                                     (job_id,)).fetchone()[0])
            finally:
                if process is not None and process.poll() is None:
                    process.kill()
                    process.wait(timeout=10)
                backend.shutdown()
                backend.server_close()
                thread.join(timeout=2)
