"""Opt-in real llama.cpp router test. See the environment variables below."""
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.health import BackendReadiness
from v14.inference_capabilities import InferenceCapabilities
from v14.model_lifecycle import TransientPreparation
from v14.queued_model_readiness import await_queued_model
from test_gateway_model_preparation import runtime


@unittest.skipUnless(all(os.getenv(k) for k in (
    'LLAMA_TEST_SERVER', 'LLAMA_TEST_MODELS_DIR', 'LLAMA_TEST_MODEL'
)), 'Set LLAMA_TEST_SERVER, LLAMA_TEST_MODELS_DIR and LLAMA_TEST_MODEL for live testing')
class LiveRouterLifecycleTests(unittest.TestCase):
    def test_load_sleep_wake_and_restart(self):
        binary = os.environ['LLAMA_TEST_SERVER']
        models_dir = os.environ['LLAMA_TEST_MODELS_DIR']
        model = os.environ['LLAMA_TEST_MODEL']
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
        root = f'http://127.0.0.1:{port}'
        session = requests.Session()
        session.trust_env = False
        self.addCleanup(session.close)
        with tempfile.TemporaryFile() as log:
            def start():
                process = subprocess.Popen([binary, '--host', '127.0.0.1', '--port', str(port),
                    '--models-dir', models_dir, '--models-max', '1', '--sleep-idle-seconds', '2'],
                    stdout=log, stderr=subprocess.STDOUT)
                deadline = time.monotonic() + 120
                while time.monotonic() < deadline and process.poll() is None:
                    try:
                        if session.get(root + '/models', timeout=1).status_code == 200:
                            return process
                    except requests.RequestException:
                        pass
                    time.sleep(.25)
                process.terminate()
                process.wait(timeout=15)
                self.fail('llama.cpp router did not start')

            def stop(process):
                process.terminate()
                try:
                    process.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=10)

            rt = runtime(session.get, session.post)
            rt.LLAMA_BASE = root + '/v1'
            rt.gateway_model_preparation = TransientPreparation(InferenceCapabilities(rt))
            def prepare(index):
                return await_queued_model(rt, str(index), model, 'test', time.time() + 180,
                    authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())

            process = start()
            try:
                with ThreadPoolExecutor(max_workers=2) as pool:
                    self.assertEqual([None, None], list(pool.map(prepare, range(2))))
                deadline = time.monotonic() + 30
                while time.monotonic() < deadline:
                    props = session.get(root + '/props', params={'model': model, 'autoload': 'false'}, timeout=3)
                    if props.ok and props.json().get('is_sleeping') is True:
                        break
                    time.sleep(.5)
                else:
                    self.fail('Router did not enter idle sleep')
                self.assertFalse(BackendReadiness().inspect(rt, model)['generationReady'])
                self.assertIsNone(prepare('wake'))
                response = session.post(root + '/v1/chat/completions', json={'model': model,
                    'messages': [{'role': 'user', 'content': 'Reply OK.'}], 'max_tokens': 8},
                    timeout=(5, 180))
                response.raise_for_status()
                self.assertTrue(response.json().get('choices'))
            finally:
                stop(process)
            process = start()
            try:
                rt.gateway_model_preparation = TransientPreparation(InferenceCapabilities(rt))
                self.assertIsNone(prepare('restart'))
            finally:
                stop(process)
