"""Worker admission, binding and fallback. Docker itself is exercised only by desktop preparation."""
import base64
from contextlib import nullcontext
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from v14 import crawler_worker as host


ID = 'sha256:' + 'a' * 64
OTHER = 'sha256:' + 'b' * 64
BODY = b'<html><body>Page content</body></html>'


def reader_module():
    spec = importlib.util.spec_from_file_location('test_snapshot_reader', host.RECIPES / 'worker.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class CrawlerWorkerTests(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        env = patch.dict(os.environ, {'GATEWAY_DESKTOP_ROOT': root.name, 'GATEWAY_AUTOMATIC': '1'})
        env.start()
        self.addCleanup(env.stop)
        self.directory = host._directory()
        observations = patch.object(host, '_observations', {})
        observations.start()
        self.addCleanup(observations.stop)

    def test_approval_and_unavailable_paths_never_build(self):
        with patch.object(host, 'command', side_effect=AssertionError('unexpected command')):
            self.assertIsNone(host.extract(BODY))
            self.assertFalse(host.readiness()['ready'])
            self.assertEqual(host.prepare()['state'], 'approval_required')
            self.assertEqual(host.prepare(confirmed=1)['state'], 'approval_required')
            self.assertEqual(host.prepare(profile='--privileged', confirmed=True)['state'], 'unsupported_profile')
            host._save(self.directory, 'core', 'mutable-name:latest')
            self.assertIsNone(host.extract(BODY))
            host._save(self.directory, 'core', ID)
            self.assertIsNone(host.extract(BODY, cancelled=lambda: True))
            self.assertIsNone(host.extract(BODY, deadline=time.monotonic()))
            self.assertIsNone(host.extract(BODY * 100000))
            with patch.dict(os.environ, {'GATEWAY_AUTOMATIC': '0'}):
                self.assertIsNone(host.extract(BODY))

    def test_failed_probe_keeps_original_selection(self):
        host._save(self.directory, 'core', ID)

        def build(args, **kwargs):
            self.assertEqual(args[0:2], ['docker', 'build'])
            self.assertEqual(set(p.name for p in Path(args[-1]).iterdir()), set(host.FILES))
            Path(args[args.index('--iidfile') + 1]).write_text(OTHER, encoding='ascii')
            return subprocess.CompletedProcess(args, 0)

        def probe(profile, image, payload, *args):
            return {'profile': profile, 'challenge': json.loads(payload)['challenge'],
                    'engines': list(host.PROFILES[profile])}

        with patch.object(host, 'command', side_effect=nullcontext), patch.object(host.subprocess, 'run', side_effect=build):
            with patch.object(host, '_invoke', return_value={'challenge': 'stale'}):
                self.assertEqual(host.prepare(confirmed=True)['state'], 'verification_failed')
                self.assertEqual(host._selection(self.directory, 'core'), ID)
            with patch.object(host, '_invoke', side_effect=probe):
                self.assertTrue(host.prepare(confirmed=True)['ok'])
                self.assertEqual(host._selection(self.directory, 'core'), OTHER)
                self.assertTrue(host.probe()['ready'])
                self.assertFalse(host.readiness()['browserReady'])

    def test_no_credentials_and_only_validated_result(self):
        host._save(self.directory, 'core', ID)
        result = {'text': 'hello', 'title': '', 'links': ['/next'], 'backend': 'trafilatura',
                  'engines': ['scrapy', 'trafilatura'], 'partial': False,
                  'artifactHash': hashlib.sha256(BODY).hexdigest()}
        with patch.object(host, '_invoke', return_value=result) as run:
            page = host.extract(BODY, url='https://example.org/private?token=example')
            self.assertEqual(page['backend'], 'docker.trafilatura')
            self.assertEqual(page['imageId'], ID)
            self.assertEqual(json.loads(run.call_args.args[2]), {
                'operation': 'extract', 'data': base64.b64encode(BODY).decode('ascii')})
            self.assertIsNone(host.extract(b'other bytes'))
            result.update(backend='unknown', engines=['unknown'])
            self.assertIsNone(host.extract(BODY))
            result.update(backend='scrapling', engines=['scrapling'], text='')
            self.assertIsNone(host.extract(BODY))

    def test_cooldown_and_container_isolation(self):
        host._save(self.directory, 'core', ID)
        with patch.object(host, '_invoke', side_effect=OSError('Docker unavailable')) as invoke:
            self.assertIsNone(host.extract(BODY))
            self.assertIsNone(host.extract(BODY))
            invoke.assert_called_once()
        for profile in host.PROFILES:
            run = host._args(profile, ID, 'worker', 'tx')
            self.assertEqual(run[-2:], [ID, profile])
            for flag in ('--network=none', '--cap-drop=ALL', '--pull=never', '--read-only',
                         '--user=65534:65534', '--security-opt=no-new-privileges', '--log-driver=none'):
                self.assertIn(flag, run)
            self.assertFalse(set(run).intersection({'--privileged', '--volume', '-v', '--mount', '--env'}))

    def test_parser_fallback_reuses_exact_body(self):
        worker = reader_module()
        with patch.object(worker, '_metadata', return_value=('Article', ['/a'])), \
                patch.object(worker, '_article', side_effect=['', 'paragraph ' * 30]) as extract:
            reply = worker.run('core', {'operation': 'extract', 'data': base64.b64encode(BODY).decode()})
            self.assertEqual(reply['backend'], 'readability')
            self.assertEqual(reply['engines'], ['scrapy', 'readability'])
            self.assertEqual([call.args[1] for call in extract.call_args_list], [BODY, BODY])
            self.assertEqual(reply['artifactHash'], hashlib.sha256(BODY).hexdigest())

    def test_no_result_and_partial_document(self):
        worker = reader_module()
        self.assertEqual(worker.documents(b'not pdf'), {})
        with patch.object(worker, '_pdf_text', return_value=''), patch.object(worker, '_lines', return_value=''), \
                patch.object(worker, '_ocr', return_value='scanned'):
            reply = worker.documents(worker._sample_pdf('Photo'))
            self.assertTrue(reply['partial'])
            self.assertEqual(reply['backend'], 'tesseract')
        self.assertEqual(worker._receipt('playwright', ' ', ['playwright']), {})


if __name__ == '__main__':
    unittest.main()
