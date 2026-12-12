"""Drive real update-cycle decisions with controlled catalog and staging completion."""
from concurrent.futures import Future
from contextlib import closing
from pathlib import Path
from types import SimpleNamespace
import json
import os
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import atomic_json
from desktop.manager import Supervisor, UpdateCycle


class UpdateCycleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        atomic_json(root / 'current.json', {'version': '17.0.2'})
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
        self.assertEqual({'version': '17.0.2', 'databases': ['first.sqlite3', 'second.sqlite3']},
                         json.loads((snapshot / 'backup-complete.json').read_text(encoding='utf-8')))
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
            atomic_json(snapshot / 'backup-complete.json', {'version': '17.0.1', 'databases': []})
            os.utime(snapshot, (index + 2, index + 2))
        with closing(sqlite3.connect(data / 'runs.sqlite3')) as db:
            db.execute('create table runs(id integer)')
        Supervisor.backup(self.host)
        self.assertTrue(legacy.is_dir())
        self.assertFalse((root / 'before-update-complete-0').exists())
        self.assertEqual(3, sum((path / 'backup-complete.json').is_file() for path in root.iterdir()))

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

    def test_failed_lookup_reports_retryable_error_and_releases_slot(self):
        self.tick('check')
        self.future.set_exception(ValueError('Incomplete catalog'))
        self.tick()
        self.assertEqual('error', self.host.status['updateState'])
        self.worker.submit.return_value = Future()
        self.tick('check')
        self.assertEqual('checking', self.host.status['updateState'])
        self.assertIsNone(self.host.status['updateError'])
