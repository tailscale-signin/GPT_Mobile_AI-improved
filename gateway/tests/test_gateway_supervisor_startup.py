from pathlib import Path
import json
import sys
import tempfile
import unittest
from unittest.mock import Mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.dashboard_model import read_snapshot
from desktop.manager import Supervisor, StartupConfirmationError, startup_failure


def response(status=200, body=None):
    result = Mock(status_code=status)
    result.json.return_value = body or {}
    return result


class SupervisorStartupTest(unittest.TestCase):
    def setUp(self):
        self.manager = Supervisor.__new__(Supervisor)
        self.manager.cfg = {'bind_host': '127.0.0.1', 'port': 8090}
        self.manager.token = 'local-test'
        self.manager.http = Mock()

    def test_startup_uses_small_authenticated_endpoint(self):
        reply = response(body={'runtimeHealthy': True})
        self.manager.http.get.return_value = reply
        self.assertTrue(self.manager.control()['runtimeHealthy'])
        args, kwargs = self.manager.http.get.call_args
        self.assertTrue(args[0].endswith('/gateway/admin/startup'))
        self.assertEqual('local-test', kwargs['headers']['X-Gateway-Management'])
        self.assertFalse(kwargs['allow_redirects'])
        reply.close.assert_called_once()

    def test_older_runtime_falls_back_only_on_404(self):
        old, full = response(404), response(body={'protocol': 1})
        self.manager.http.get.side_effect = [old, full]
        self.assertEqual(1, self.manager.control()['protocol'])
        self.assertTrue(self.manager.http.get.call_args.args[0].endswith('/gateway/admin/maintenance'))
        old.close.assert_called_once()
        full.close.assert_called_once()

    def test_manager_heartbeat_is_independent_of_dashboard(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'status.json').write_text(json.dumps({'state': 'recovering', 'updatedAt': 100}))
            (root / 'dashboard.json').write_text(json.dumps({'capturedAt': 50}))
            snapshot = read_snapshot(root, now=110)
            self.assertTrue(snapshot['managerFresh'])
            self.assertFalse(snapshot['fresh'])
            self.assertFalse(read_snapshot(root, now=121)['managerFresh'])

    def test_startup_failure_preserves_specific_recovery_cause(self):
        self.assertEqual('RUNTIME_JOURNAL_UNAVAILABLE',
                         startup_failure(StartupConfirmationError('RUNTIME_JOURNAL_UNAVAILABLE')))


if __name__ == '__main__':
    unittest.main()
