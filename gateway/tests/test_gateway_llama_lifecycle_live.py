"""Opt-in test for a dedicated loopback llama.cpp router with idle sleep enabled.

Set GATEWAY_TEST_LLAMA_BASE and GATEWAY_TEST_LLAMA_MODEL only for a disposable
router. The test loads the model and sends two small generations.
"""
import os
import sys
import time
import threading
import unittest
from pathlib import Path
from urllib.parse import urlsplit

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from test_gateway_model_preparation import runtime
from v14.inference_capabilities import InferenceCapabilities
from v14.model_lifecycle import TransientPreparation
from v14.queued_model_readiness import await_queued_model


@unittest.skipUnless(os.getenv('GATEWAY_TEST_LLAMA_BASE') and os.getenv('GATEWAY_TEST_LLAMA_MODEL'),
                     'Requires a dedicated llama.cpp router with idle sleep enabled')
class LiveLlamaLifecycleTests(unittest.TestCase):
    def test_sleep_then_generate_without_replaying(self):
        base = os.environ['GATEWAY_TEST_LLAMA_BASE'].rstrip('/')
        parsed = urlsplit(base)
        self.assertIn(parsed.hostname, ('127.0.0.1', 'localhost', '::1'))
        self.assertEqual('http', parsed.scheme)
        model = os.environ['GATEWAY_TEST_LLAMA_MODEL']
        rt = runtime(requests.get, requests.post)
        rt.LLAMA_BASE = base + '/v1'
        rt.gateway_model_preparation = TransientPreparation(InferenceCapabilities(rt))

        def generate(job):
            outcome = await_queued_model(rt, job, model, 'live-test', time.time() + 180,
                authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())
            self.assertIsNone(outcome, outcome)
            response = requests.post(base + '/v1/chat/completions', json={
                'model': model, 'messages': [{'role': 'user', 'content': 'Reply OK.'}],
                'max_tokens': 8, 'stream': False}, timeout=180)
            response.raise_for_status()
            self.assertTrue(response.json().get('choices'))

        generate('before-idle')
        deadline = time.monotonic() + int(os.getenv('GATEWAY_TEST_LLAMA_IDLE_TIMEOUT', '420'))
        while time.monotonic() < deadline:
            response = requests.get(base + '/props', params={'model': model, 'autoload': 'false'}, timeout=5)
            response.raise_for_status()
            if response.json().get('is_sleeping') is True:
                break
            time.sleep(3)
        else:
            self.fail('The dedicated router did not enter idle sleep before the deadline')
        generate('after-idle')
