"""Retry-delay controls for the packaged public graph qualifier."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'validation'))
from qualify_gateway_graph_http import gateway_environment, provider_wait_seconds, status_delay
from qualify_gateway_output_paging import startup_evidence


class GraphQualificationWaitTests(unittest.TestCase):
    def test_startup_failure_classification_never_exposes_log_text(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / 'service.log'
            self.assertEqual('startup_log_unavailable', startup_evidence(path))
            for line, expected in [('ValueError: Package hash mismatch: desktop/manager.py', 'package_hash_mismatch'),
                                   ('ValueError: Incomplete or incompatible v14 manifest', 'package_manifest_incomplete'),
                                   ('ModuleNotFoundError: private-token-and-path', 'ModuleNotFoundError'),
                                   ('UnknownError: private-token-and-path', 'startup_failure')]:
                path.write_text(line, encoding='utf-8')
                self.assertEqual(expected, startup_evidence(path))

    def test_status_poll_tracks_progress_and_persisted_worker_wait(self):
        self.assertEqual([15, 30, 60, 120, 120], [status_delay({}, 15, n, 100) for n in range(5)])
        self.assertEqual(300, status_delay({'retry_at': 400}, 15, 2, 100))
        self.assertEqual(15, status_delay({'retry_at': 90}, 15, 0, 100))
        self.assertEqual(180, status_delay({}, 180, 200, 100))
        for bad in [True, '400', float('nan')]:
            with self.assertRaises(ValueError):
                status_delay({'retry_at': bad}, 15, 0, 100)
        with self.assertRaises(ValueError):
            status_delay({}, 0, 0, 100)

    def test_initial_wait_respects_provider_and_minimum(self):
        self.assertEqual(1, provider_wait_seconds(99, 100, 0))
        self.assertEqual(25, provider_wait_seconds(125, 100, 0))

    def test_repeated_throttles_increase_local_delay_without_early_retry(self):
        self.assertEqual([25, 60, 120, 240, 300, 300],
                         [provider_wait_seconds(125, 100, n) for n in range(6)])
        self.assertEqual(900, provider_wait_seconds(1000, 100, 20))

    def test_rejects_malformed_or_nonfinite_deadlines(self):
        for value in (True, None, '125', float('nan'), float('inf')):
            with self.subTest(value=value), self.assertRaises(ValueError):
                provider_wait_seconds(value, 100, 0)

    def test_only_the_explicit_read_only_access_reaches_the_gateway(self):
        host = {'PATH': '/bin', 'GITHUB_TOKEN': 'job', 'GH_TOKEN': 'cli', 'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'engineering'}
        self.assertEqual(({'PATH': '/bin'}, 'anonymous GitHub queries, anonymous source download'), gateway_environment(host))
        self.assertEqual(({'PATH': '/bin', 'GATEWAY_PUBLIC_GITHUB_TOKEN': 'read-only'},
                          'signed-in read-only GitHub queries, anonymous source download'),
                         gateway_environment({**host, 'QUALIFICATION_GITHUB_TOKEN': 'read-only'}))


if __name__ == '__main__':
    unittest.main()
