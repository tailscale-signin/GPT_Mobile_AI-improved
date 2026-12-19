"""Drive real update-cycle decisions with controlled catalog and staging completion."""
from concurrent.futures import Future
from contextlib import closing
from pathlib import Path
from types import SimpleNamespace
import hashlib
import json
import os
import sqlite3
import sys
import tempfile
import time
import unittest
from unittest.mock import Mock, patch

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import atomic_json
from desktop.manager import Supervisor, UpdateCycle


class UpdateCycleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        atomic_json(root / 'current.json', {'version': '17.0.2'})
        atomic_json(root / 'settings.json', {
            'schema': 1, 'port': 8090, 'backend': 'http://127.0.0.1:8080', 'workers': 2,
            'active_chats': 8, 'shutdown_seconds': 30, 'update_mode': 'notify',
            'update_interval_hours': 24, 'start_at_login': True, 'access': 'loopback',
            'tailnet_host': '', 'tailnet_user': '', 'engineering': False, 'mcp_config': '',
            'bind_host': '127.0.0.1', 'network_hostnames': '', 'debug_mode': False,
        })
        self.host = SimpleNamespace(root=root, status={}, _request_payload={}, respond=Mock(), log=Mock(),
                                    notify=Mock(), stage=Mock(), activate=Mock(return_value=True))
        self.host.publish = self.host.status.update
        self.worker = Mock()
        self.future = Future()
        self.worker.submit.return_value = self.future
        self.cycle = UpdateCycle(self.host, self.worker)
        self.cfg = {'update_mode': 'notify', 'update_interval_hours': 24}

    def tick(self, action=None):
        return self.cycle.tick(action, 'receipt' if action else None, self.cfg, False)

    def test_update_backup_closes_the_live_database_on_success_and_failure(self):
        source = self.host.root / 'data' / 'benchmarks.sqlite3'
        source.parent.mkdir()
        with closing(sqlite3.connect(source)) as db:
            db.execute('create table runs(id integer)')
        from v14.journal import backup_database
        for fails in (False, True):
            with self.subTest(fails=fails):
                with patch('desktop.manager.backup_database', wraps=backup_database,
                           side_effect=OSError('disk full') if fails else None) as backup:
                    if fails:
                        with self.assertRaises(OSError):
                            Supervisor.backup(self.host)
                    else:
                        Supervisor.backup(self.host)
                live = backup.call_args.args[0]
                with self.assertRaises(sqlite3.ProgrammingError):
                    live.execute('select 1')

    def test_failed_multi_database_backup_is_not_published(self):
        from v14.journal import backup_database
        data = self.host.root / 'data'
        data.mkdir()
        for name in ('first', 'second'):
            with closing(sqlite3.connect(data / (name + '.sqlite3'))) as db:
                db.execute('create table runs(id integer)')
        root = data / 'backups'
        previous = root / 'before-update-previous'
        previous.mkdir(parents=True)
        atomic_json(previous / 'backup-complete.json', {'version': '17.0.1', 'databases': []})

        def fail_second(db, destination):
            if destination.name == 'second.sqlite3':
                raise OSError('disk full')
            return backup_database(db, destination)

        with patch('desktop.manager.backup_database', side_effect=fail_second):
            with self.assertRaisesRegex(OSError, 'disk full'):
                Supervisor.backup(self.host)
        self.assertEqual([previous], list(root.iterdir()))

    def test_update_backup_is_not_visible_until_all_databases_are_copied(self):
        from v14.journal import backup_database
        data = self.host.root / 'data'
        data.mkdir()
        for index, name in enumerate(('first', 'second')):
            with closing(sqlite3.connect(data / (name + '.sqlite3'))) as db:
                db.execute('create table runs(id integer)')
                db.execute('insert into runs values (?)', (index,))
                db.commit()
        root = data / 'backups'

        def observe(db, destination):
            result = backup_database(db, destination)
            self.assertEqual([], list(root.glob('before-update-*')))
            return result

        with patch('desktop.manager.backup_database', side_effect=observe):
            Supervisor.backup(self.host)
        snapshot, = root.glob('before-update-*')
        self.assertEqual([], list(root.glob('.before-update-*')))
        settings = (self.host.root / 'settings.json').read_bytes()
        self.assertEqual({'version': '17.0.2', 'databases': ['first.sqlite3', 'second.sqlite3'],
                          'configuration': {'path': 'settings.json', 'bytes': len(settings),
                                            'sha256': hashlib.sha256(settings).hexdigest()}},
                         json.loads((snapshot / 'backup-complete.json').read_text(encoding='utf-8')))
        self.assertEqual(settings, (snapshot / 'settings.json').read_bytes())
        for index, name in enumerate(('first', 'second')):
            with closing(sqlite3.connect(snapshot / (name + '.sqlite3'))) as db:
                self.assertEqual([(index,)], db.execute('select id from runs').fetchall())

    def test_snapshot_retention_preserves_unmarked_legacy_backups(self):
        data = self.host.root / 'data'
        root = data / 'backups'
        legacy = root / 'before-update-legacy'
        legacy.mkdir(parents=True)
        os.utime(legacy, (1, 1))
        for index in range(3):
            snapshot = root / ('before-update-complete-' + str(index))
            snapshot.mkdir()
            with closing(sqlite3.connect(snapshot / 'runs.sqlite3')) as db:
                db.execute('create table runs(id integer)')
            atomic_json(snapshot / 'backup-complete.json', {'version': '17.0.1', 'databases': ['runs.sqlite3']})
            os.utime(snapshot, (index + 2, index + 2))
        with closing(sqlite3.connect(data / 'runs.sqlite3')) as db:
            db.execute('create table runs(id integer)')
        Supervisor.backup(self.host)
        self.assertTrue(legacy.is_dir())
        self.assertFalse((root / 'before-update-complete-0').exists())
        self.assertEqual(3, sum((path / 'backup-complete.json').is_file() for path in root.iterdir()))

    def _retention_snapshot(self, name, age, names=None, *, missing=False):
        snapshot = self.host.root / 'data' / 'backups' / name
        snapshot.mkdir(parents=True)
        if not missing:
            with closing(sqlite3.connect(snapshot / 'runs.sqlite3')) as db:
                db.execute('create table runs(id integer)')
        atomic_json(snapshot / 'backup-complete.json', {
            'version': '17.0.1',
            'databases': ['runs.sqlite3'] if names is None else names,
        })
        os.utime(snapshot, (age, age))
        return snapshot

    def test_settings_only_source_creates_a_recovery_point_and_applies_retention(self):
        snapshots = [self._retention_snapshot(f'before-update-{i}', i + 1) for i in range(3)]
        Supervisor.backup(self.host)
        self.assertFalse(snapshots[0].exists())
        self.assertTrue(all(path.exists() for path in snapshots[1:]))
        retained = list(snapshots[0].parent.iterdir())
        self.assertEqual(3, len(retained))
        newest, = [path for path in retained if path not in snapshots]
        marker = json.loads((newest / 'backup-complete.json').read_text(encoding='utf-8'))
        self.assertEqual([], marker['databases'])
        self.assertEqual('settings.json', marker['configuration']['path'])

    def test_malformed_or_incomplete_marked_snapshots_are_not_pruned(self):
        invalid = [
            self._retention_snapshot('before-update-missing', 1, missing=True),
            self._retention_snapshot('before-update-empty', 2, []),
            self._retention_snapshot('before-update-traversal', 3, ['../runs.sqlite3']),
            self._retention_snapshot('before-update-duplicate', 4, ['runs.sqlite3', 'runs.sqlite3']),
            self._retention_snapshot('before-update-backslash', 5, ['bad\\runs.sqlite3']),
        ]
        malformed = self._retention_snapshot('before-update-malformed', 6)
        (malformed / 'backup-complete.json').write_text('not-json', encoding='utf-8')
        os.utime(malformed, (6, 6))
        invalid.append(malformed)
        valid = [self._retention_snapshot(f'before-update-valid-{i}', i + 10) for i in range(3)]
        with closing(sqlite3.connect(self.host.root / 'data' / 'runs.sqlite3')) as db:
            db.execute('create table runs(id integer)')
        Supervisor.backup(self.host)
        self.assertTrue(all(path.exists() for path in invalid))
        self.assertFalse(valid[0].exists())
        self.assertTrue(all(path.exists() for path in valid[1:]))
        self.assertEqual(len(invalid) + 3, len(list(valid[0].parent.iterdir())))

    def test_settings_only_snapshot_restores_after_failed_update(self):
        original = json.loads((self.host.root / 'settings.json').read_text(encoding='utf-8'))
        Supervisor.backup(self.host)
        snapshot, = (self.host.root / 'data' / 'backups').glob('before-update-*')
        marker = json.loads((snapshot / 'backup-complete.json').read_text(encoding='utf-8'))
        self.assertEqual([], marker['databases'])
        changed = dict(original, port=8092, workers=1)
        atomic_json(self.host.root / 'settings.json', changed)
        self.assertTrue(Supervisor.restore_update_configuration(self.host, '17.0.2'))
        self.assertEqual(original, json.loads((self.host.root / 'settings.json').read_text(encoding='utf-8')))

    def test_power_loss_rollback_restores_settings_before_restart(self):
        original = json.loads((self.host.root / 'settings.json').read_text(encoding='utf-8'))
        Supervisor.backup(self.host)
        atomic_json(self.host.root / 'settings.json', dict(original, port=8092))
        atomic_json(self.host.root / 'current.json', {
            'version': '18.0.0', 'previous': '17.0.2', 'pending': True, 'attempted': True,
        })
        self.host.restore_update_configuration_safely = lambda version: Supervisor.restore_update_configuration_safely(self.host, version)
        self.host.restore_update_configuration = lambda version: Supervisor.restore_update_configuration(self.host, version)
        self.assertEqual(75, Supervisor.boot(self.host))
        self.assertEqual(original, json.loads((self.host.root / 'settings.json').read_text(encoding='utf-8')))
        self.assertEqual({'version': '17.0.2', 'failedVersion': '18.0.0'},
                         json.loads((self.host.root / 'current.json').read_text(encoding='utf-8')))

    def test_damaged_settings_snapshot_is_never_restored(self):
        Supervisor.backup(self.host)
        snapshot, = (self.host.root / 'data' / 'backups').glob('before-update-*')
        (snapshot / 'settings.json').write_text('{"schema": 1}', encoding='utf-8')
        current = json.loads((self.host.root / 'settings.json').read_text(encoding='utf-8'))
        self.assertFalse(Supervisor.restore_update_configuration(self.host, '17.0.2'))
        self.assertEqual(current, json.loads((self.host.root / 'settings.json').read_text(encoding='utf-8')))

    def test_manual_install_waits_for_catalog_staging_and_idle_without_second_click(self):
        self.tick('install')
        self.assertEqual('checking', self.host.status['updateState'])
        self.tick()
        self.host.respond.assert_called_once()
        self.worker.submit.assert_called_once()
        self.future.set_result({'version': '18.0.0'})
        staged = Future()
        self.worker.submit.return_value = staged
        self.tick()
        self.assertEqual('downloading', self.host.status['updateState'])
        self.host.activate.assert_not_called()
        (self.host.root / 'releases/18.0.0').mkdir(parents=True)
        staged.set_result(None)
        self.host.activate.side_effect = [False, True]
        self.assertFalse(self.tick())
        self.assertFalse(self.tick())
        self.cycle.next_activate = 0
        self.assertTrue(self.tick())
        self.assertEqual(2, self.host.activate.call_count)
        self.host.respond.assert_called_once()

    def test_queued_install_survives_restart_with_automatic_checks_off(self):
        atomic_json(self.host.root / 'pending-update.json', {'from': '17.0.2', 'target': '18.0.0'})
        self.cycle = UpdateCycle(self.host, self.worker)
        self.cfg['update_mode'] = 'off'
        self.tick()
        self.assertEqual('checking', self.host.status['updateState'])
        self.future.set_result({'version': '18.0.0'})
        self.worker.submit.return_value = Future()
        self.tick()
        self.assertEqual('downloading', self.host.status['updateState'])

    def test_phone_target_change_requires_new_selection_in_notify_mode(self):
        self.host._request_payload = {'target': '18.0.0'}
        self.tick('install')
        self.future.set_result({'version': '18.0.1'})
        self.tick()
        self.tick()
        self.assertEqual('available', self.host.status['updateState'])
        self.worker.submit.assert_called_once()
        self.host.activate.assert_not_called()

    def test_queued_install_survives_network_failure_and_rechecks_digest_after_restart(self):
        target = {'version': '18.1.6', 'sha256': 'a' * 64}
        self.host._request_payload = {'target': target['version']}
        self.cfg['update_mode'] = 'off'
        self.tick('install')
        self.future.set_result(target)
        transfer = Future()
        self.worker.submit.return_value = transfer
        self.tick()
        transfer.set_exception(requests.ConnectionError('private-download-url'))
        self.tick()
        self.assertEqual('retrying', self.host.status['updateState'])
        self.assertNotIn('private-download-url', str(self.host.status))
        saved = json.loads(self.cycle.ticket.read_text())
        self.assertEqual((1, target['sha256']), (saved['retries'], saved['sha256']))
        self.cycle = UpdateCycle(self.host, self.worker)
        self.tick()
        self.assertEqual(2, self.worker.submit.call_count)
        self.cycle.next_check = 0
        refresh = Future()
        self.worker.submit.return_value = refresh
        self.tick()
        refresh.set_result(dict(target, sha256='b' * 64))
        self.tick()
        self.assertEqual('error', self.host.status['updateState'])
        self.assertIn('package changed', self.host.status['updateError'])
        self.assertFalse(self.cycle.ticket.exists())
        self.assertEqual(3, self.worker.submit.call_count)
        self.host.activate.assert_not_called()

    def test_transient_rate_limit_keeps_the_retry_bound_and_honors_server_delay(self):
        self.host._request_payload = {'target': '20.0.0'}
        self.cfg['update_mode'] = 'off'
        self.tick('install')
        response = requests.Response()
        response.status_code = 429
        response.headers['Retry-After'] = '600'
        for index in range(3):
            self.worker.submit.return_value.set_exception(requests.HTTPError('private', response=response))
            self.tick()
            self.assertEqual('retrying', self.host.status['updateState'])
            self.assertGreaterEqual(self.cycle.next_check, time.monotonic() + 599)
            self.cycle = UpdateCycle(self.host, self.worker)
            self.tick('check')
            self.assertEqual(index + 1, self.worker.submit.call_count)
            self.cycle.next_check = 0
            self.worker.submit.return_value = Future()
            self.tick()
        self.worker.submit.return_value.set_exception(requests.Timeout('private'))
        self.tick()
        self.assertEqual('error', self.host.status['updateState'])
        self.assertNotIn('private', self.host.status['updateError'])
        self.assertFalse(self.cycle.ticket.exists())
        self.host.activate.assert_not_called()

    def test_duplicate_install_at_retry_deadline_preserves_the_selected_digest_and_retry_count(self):
        saved = {'from': '17.0.2', 'target': '18.1.6', 'sha256': 'c' * 64,
                 'retries': 3, 'retry_at': int(time.time()) - 1}
        atomic_json(self.cycle.ticket, saved)
        self.cycle = UpdateCycle(self.host, self.worker)
        self.host._request_payload = {'target': saved['target']}
        self.tick('install')
        self.assertEqual(saved, json.loads(self.cycle.ticket.read_text()))
        self.future.set_exception(requests.Timeout())
        self.tick('install')
        self.assertEqual('error', self.host.status['updateState'])
        self.assertFalse(self.cycle.ticket.exists())
        self.worker.submit.assert_called_once()
        self.host.activate.assert_not_called()

    def test_network_retry_can_finish_an_unchanged_release_and_never_replays_activation(self):
        self.host._request_payload = {'target': '18.1.6'}
        self.tick('install')
        self.future.set_exception(requests.Timeout())
        self.tick()
        self.assertEqual('retrying', self.host.status['updateState'])
        self.cycle.next_check = 0
        second = self.worker.submit.return_value = Future()
        self.tick()
        second.set_result({'version': '18.1.6', 'sha256': 'd' * 64})
        staging = self.worker.submit.return_value = Future()
        self.tick()
        (self.host.root / 'releases/18.1.6').mkdir(parents=True)
        self.host.activate.side_effect = requests.Timeout()
        staging.set_result(None)
        self.tick()
        self.tick()
        self.assertEqual('error', self.host.status['updateState'])
        self.assertFalse(self.cycle.ticket.exists())
        self.host.activate.assert_called_once_with('18.1.6')

    def test_tls_failure_and_target_change_during_staging_never_retry_or_activate(self):
        self.host._request_payload = {'target': '18.1.6'}
        self.tick('install')
        self.future.set_result({'version': '18.1.6', 'sha256': 'c' * 64})
        staging = self.worker.submit.return_value = Future()
        self.tick()
        self.host._request_payload = {'target': '20.0.0'}
        with self.assertRaisesRegex(ValueError, 'already being staged'):
            self.tick('install')
        self.assertEqual('18.1.6', self.cycle.target)
        staging.set_exception(requests.exceptions.SSLError('private'))
        self.tick()
        self.assertEqual('error', self.host.status['updateState'])
        self.assertFalse(self.cycle.ticket.exists())
        self.host.activate.assert_not_called()

    def test_failed_lookup_reports_retryable_error_and_releases_slot(self):
        self.tick('check')
        self.future.set_exception(ValueError('Incomplete catalog'))
        self.tick()
        self.assertEqual('error', self.host.status['updateState'])
        self.worker.submit.return_value = Future()
        self.tick('check')
        self.assertEqual('checking', self.host.status['updateState'])
        self.assertIsNone(self.host.status['updateError'])
