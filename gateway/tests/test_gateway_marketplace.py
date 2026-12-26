"""Cross-device Marketplace operations exercise the real lock, worker selection and receipts."""
from contextlib import nullcontext
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from desktop import marketplace as market
from desktop.control_store import ControlError
from desktop.native_bridge import dispatch
from v14 import crawler_worker as workers


class GatewayMarketplaceTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.installation = 'studio'
        self.allowed = True
        self.job = {'confirmed': True, 'profile': 'core'}
        self.image = 'sha256:' + 'a' * 64
        self.folder = workers._directory(self.root)
        observed = patch.object(workers, '_observations', {})
        observed.start()
        self.addCleanup(observed.stop)

    def snapshot(self, principal):
        self.assertEqual('owner', principal)
        if not self.allowed:
            raise ControlError('access_revoked', 401)
        return {'role': 'owner', 'installation_id': self.installation,
                'writable_fields': ['update_mode'], 'capabilities': {'marketplace.v1': True}}

    def phone(self, command=None):
        return market.marketplace(self, 'owner', command)

    def native(self, command='gateway-marketplace-status', args=None):
        return dispatch(self.root, command, args or {}, None)

    def settled(self):
        for _ in range(150):
            report = self.native()
            if not report['busy']:
                return report
            time.sleep(.02)
        self.fail('The installation did not finish')

    def build(self, args, **kwargs):
        self.assertEqual(['docker', 'build'], args[:2])
        Path(args[args.index('--iidfile') + 1]).write_text(self.image)
        return subprocess.CompletedProcess(args, 0)

    def verify(self, profile, image, payload, *args):
        return {'challenge': json.loads(payload)['challenge'], 'profile': profile,
                'engines': list(workers.PROFILES[profile])}

    def test_one_phone_download_visible_on_windows_and_immutable_image_rechecked_without_downloading(self):
        testing, proceed = threading.Event(), threading.Event()

        def wait_for_test(*args):
            testing.set()
            proceed.wait(4)
            return self.verify(*args)

        with patch.object(workers, 'command', side_effect=nullcontext), \
                patch.object(workers.subprocess, 'run', side_effect=self.build) as build, \
                patch.object(workers, '_invoke', side_effect=wait_for_test):
            accepted = self.phone(self.job)
            try:
                self.assertTrue(testing.wait(3))
                current = self.native()
                self.assertEqual('accepted', accepted['outcome'])
                self.assertNotIn('outcome', current)
                self.assertEqual('testing', current['packages']['core'])
                self.assertEqual('core', current['active'])
                self.assertEqual(accepted['receipt'], current['receipt'])
                duplicate = self.native('gateway-crawler-prepare', self.job)
                self.assertEqual('busy', duplicate['state'])
                self.assertEqual('already_running', duplicate['outcome'])
                self.assertEqual(accepted['receipt'], self.phone(self.job)['receipt'])
                other = dict(self.job, profile='documents')
                self.assertEqual('busy', self.native('gateway-crawler-prepare', other)['outcome'])
                self.assertEqual('busy', self.native('gateway-crawler-probe')['outcome'])
                self.assertEqual('busy', self.phone(dict(self.job, action='test'))['outcome'])
                self.assertEqual('already_running', self.phone(self.job)['outcome'])
            finally:
                proceed.set()
            self.assertEqual('ready', self.settled()['packages']['core'])
            workers._observations.clear()  # WPF opens a new adapter process per bridge read.
            self.assertEqual('ready', self.native()['packages']['core'])
            existing = self.phone(self.job)
            self.assertFalse(existing['busy'])
            self.assertEqual('already_installed', existing['outcome'])
            self.assertEqual('ready', self.native('gateway-crawler-prepare', self.job)['state'])
            self.assertTrue(self.phone(dict(self.job, action='test'))['busy'])
            self.assertEqual('ready', self.settled()['packages']['core'])
            build.assert_called_once()
            workers._save(self.folder, 'core', 'sha256:' + 'b' * 64)
            self.assertEqual('installed', self.phone()['packages']['core'])

    def test_phone_revocation_or_replaced_pc_before_activation_keeps_previous_image(self):
        old = 'sha256:' + 'b' * 64
        workers._save(self.folder, 'core', old)
        for change in ('revoke', 'replace'):
            self.allowed, self.installation = True, 'studio'
            workers._observe('core', old, False)

            def revoke(*args):
                if change == 'revoke':
                    self.allowed = False
                else:
                    self.installation = 'other'
                return self.verify(*args)

            with self.subTest(change=change), patch.object(workers, 'command', side_effect=nullcontext), \
                    patch.object(workers.subprocess, 'run', side_effect=self.build), \
                    patch.object(workers, '_invoke', side_effect=revoke):
                self.assertTrue(self.phone(self.job)['busy'])
                result = self.settled()
                self.assertNotEqual('ready', result['packages']['core'])
                self.assertEqual(old, workers._selection(self.folder, 'core'))
                receipt = json.loads((self.root / 'native-crawler-setup' / 'installation.json').read_text())
                self.assertEqual('access_revoked', receipt['state'])

    def test_native_install_is_observable_and_its_test_cannot_start_a_second_build(self):
        started, proceed = threading.Event(), threading.Event()

        def wait_for_build(*args, **kwargs):
            started.set()
            proceed.wait(4)
            return self.build(*args, **kwargs)

        with patch.object(workers, 'command', side_effect=nullcontext), \
                patch.object(workers.subprocess, 'run', side_effect=wait_for_build) as build, \
                patch.object(workers, '_invoke', side_effect=self.verify):
            worker = threading.Thread(target=self.native, args=('gateway-crawler-prepare', self.job))
            worker.start()
            try:
                self.assertTrue(started.wait(3))
                self.assertEqual('installing', self.phone()['packages']['core'])
                matching = self.phone(self.job)
                self.assertTrue(matching['busy'])
                self.assertEqual('already_running', matching['outcome'])
                dropped = self.phone(dict(self.job, profile='documents'))
                self.assertEqual('busy', dropped['outcome'])
                self.assertEqual('core', dropped['active'])
                self.assertEqual(matching['receipt'], dropped['receipt'])
                self.assertEqual('not_prepared', dropped['packages']['documents'])
            finally:
                proceed.set()
                worker.join(4)
            self.assertFalse(self.phone()['busy'])
            self.assertEqual('not_prepared', self.phone()['packages']['documents'])
            self.native('gateway-crawler-probe')
            workers._observations.clear()
            self.assertEqual('ready', self.phone()['packages']['core'])
            build.assert_called_once()

    def test_verification_in_progress_is_not_a_matching_install_and_never_queues_it(self):
        testing, proceed = threading.Event(), threading.Event()

        def pause_test(*args):
            testing.set()
            proceed.wait(4)
            return self.verify(*args)

        workers._save(self.folder, 'core', self.image)
        command = dict(self.job, action='test')
        with patch.object(workers, 'prepare') as build, patch.object(workers, '_invoke', side_effect=pause_test):
            accepted = self.phone(command)
            try:
                self.assertTrue(testing.wait(3))
                self.assertEqual('accepted', accepted['outcome'])
                self.assertEqual('already_running', self.phone(command)['outcome'])
                self.assertEqual('busy', self.phone(self.job)['outcome'])
                self.assertEqual('busy', self.native('gateway-crawler-prepare', self.job)['outcome'])
            finally:
                proceed.set()
            self.assertEqual('ready', self.settled()['packages']['core'])
            build.assert_not_called()

    def test_abandoned_build_and_invalid_test_do_not_replay_download(self):
        path = self.root / 'native-crawler-setup' / 'installation.json'
        market._new_job(path, 'core', False)
        with patch.object(workers, 'prepare', side_effect=AssertionError('unexpected download')):
            self.assertEqual('interrupted', self.phone()['packages']['core'])
            self.assertEqual('interrupted', self.native()['packages']['core'])
            for command in (dict(self.job, action='execute'), dict(self.job, url='bad'),
                            dict(self.job, action='test', profile='browser')):
                with self.assertRaises(ControlError):
                    self.phone(command)
