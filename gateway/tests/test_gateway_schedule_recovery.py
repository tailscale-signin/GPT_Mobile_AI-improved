import json
import sqlite3
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Event
from unittest import TestCase
from unittest.mock import patch
from zoneinfo import ZoneInfoNotFoundError

from desktop.workspace_actions import schedules
from v14.operator_schedule import OperatorSchedule, calendar_due
from v14.scheduled_publications import KIND, run_watch
from v14.scheduled_validation import Cancellation, KIND as TEST_KIND, run_tests


def stamp(value):
    return int(datetime.fromisoformat(value).replace(tzinfo=timezone.utc).timestamp())


class ScheduleRecoveryTests(TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.now = 100

    def store(self):
        return OperatorSchedule(self.root / 'data', now=lambda: self.now)

    def test_daily_timezone_preserves_local_time_across_dst_and_selected_weekdays(self):
        before = stamp('2026-03-07T14:00:00')  # 09:00 Toronto, before the spring change.
        after = calendar_due('America/Toronto', '09:00', list(range(7)), before)
        self.assertEqual(stamp('2026-03-08T13:00:00'), after)
        self.assertEqual(23 * 3600, after - before)
        # Friday after work goes to Monday, in the selected timezone.
        self.assertEqual(stamp('2026-03-09T13:00:00'),
                         calendar_due('America/Toronto', '09:00', list(range(5)), stamp('2026-03-06T15:00:00')))

    def test_missing_dst_time_skips_date_and_repeated_time_runs_only_once(self):
        self.assertEqual(stamp('2026-03-09T06:30:00'),
                         calendar_due('America/Toronto', '02:30', list(range(7)), stamp('2026-03-08T05:00:00')))
        first_fold = calendar_due('America/Toronto', '01:30', list(range(7)), stamp('2026-11-01T04:00:00'))
        self.assertEqual(stamp('2026-11-01T05:30:00'), first_fold)
        self.assertEqual(stamp('2026-11-02T06:30:00'),
                         calendar_due('America/Toronto', '01:30', list(range(7)), first_fold))

    def test_missing_zone_database_is_precise_and_utc_still_works(self):
        with patch('v14.operator_schedule.ZoneInfo', side_effect=ZoneInfoNotFoundError('unavailable')):
            with self.assertRaisesRegex(ValueError, 'timezone is unavailable'):
                self.store().add('Daily', 'Reminder', 1, 0, recurrence='DAILY', timezone_name='America/Toronto', local_time='09:00')
            self.store().add('UTC daily', 'Reminder', 1, 0, recurrence='DAILY', timezone_name='UTC', local_time='09:00')
        self.assertEqual('UTC', self.store().rows()[0]['timezone'])

    def test_upgrade_existing_schedule_retains_identity_cadence_and_cancellation(self):
        self.store().directory.mkdir()
        with closing(sqlite3.connect(self.store().path)) as db, db:
            db.execute('CREATE TABLE schedule (id TEXT PRIMARY KEY,title TEXT NOT NULL,kind TEXT NOT NULL,due INTEGER,period INTEGER NOT NULL,last_due INTEGER,result TEXT)')
            db.execute("INSERT INTO schedule VALUES('old','Old reminder','Reminder',160,3600,NULL,NULL)")
        self.assertEqual(('old', 160, 'INTERVAL', 'NO_OVERLAP'),
                         tuple(self.store().rows()[0][key] for key in ('id', 'due', 'recurrence', 'overlap_policy')))
        self.store().cancel('old', 0)
        self.now = 10000
        self.store().tick(self.root / 'jobs.db')
        self.assertEqual('Cancelled', self.store().rows()[0]['state'])
        self.assertEqual([], self.store().notices('old'))

    def test_restart_coalesces_once_or_skips_according_to_persisted_policy(self):
        coalesced = self.store().add('Catch up', 'Reminder', 1, 1)
        skipped = self.store().add('Skip old', 'Reminder', 1, 1, missed_run_policy='SKIP')
        self.now = 8000
        with ThreadPoolExecutor(max_workers=2) as pool:
            list(pool.map(lambda _: self.store().tick(self.root / 'jobs.db'), range(2)))
        self.assertEqual(['COMPLETED'], [row['status'] for row in self.store().occurrences(coalesced)])
        self.assertEqual(['SKIPPED'], [row['status'] for row in self.store().occurrences(skipped)])
        self.assertEqual(1, len(self.store().notices(coalesced)))
        self.assertEqual([], self.store().notices(skipped))
        self.assertTrue(all(row['due'] == 10960 for row in self.store().rows()))

    def test_claimed_publication_is_not_replayed_after_restart(self):
        key = self.store().add('One public read', KIND, 1, 0, 'public topic')
        def crash(_):
            raise SystemExit('simulate lost owner after durable dispatch')
        self.now = 160
        with self.assertRaises(SystemExit):
            run_watch(self.store(), self.now, crash)
        self.assertEqual('RUNNING', self.store().occurrences(key)[0]['status'])
        self.assertIsNone(self.store().rows()[0]['due'])
        self.now = 400
        with patch('v14.scheduled_publications.literature') as fetch:
            run_watch(self.store(), self.now, fetch)
            fetch.assert_not_called()
        self.assertEqual('INTERRUPTED', self.store().occurrences(key)[0]['status'])

    def test_upgrade_interrupted_publication_does_not_repeat_original_due_slot(self):
        key = self.store().add('Legacy read', KIND, 1, 0, 'public topic')
        with closing(self.store().connect()) as db, db:
            db.execute('UPDATE publication_watch SET token=?,lease_until=200 WHERE id=?', ('legacy-token', key))
        self.now = 400
        run_watch(self.store(), self.now, lambda _: self.fail('old uncertain occurrence was replayed'))
        self.assertIsNone(self.store().rows()[0]['due'])
        self.assertEqual((160, 'INTERRUPTED'), tuple(self.store().occurrences(key)[0][x] for x in ('due', 'status')))

    def test_cancel_active_watch_fences_late_results_and_reenable_until_worker_retires(self):
        key = self.store().add('Watch', KIND, 1, 1, 'public topic')
        self.now = 160
        entered, resume = Event(), Event()
        def fetch(_):
            entered.set()
            self.assertTrue(resume.wait(3))
            return [{'title': 'Late result', 'doi': '10.1234/late'}]
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(run_watch, self.store(), self.now, fetch)
            self.assertTrue(entered.wait(3))
            try:
                self.store().cancel(key, 0)
                self.assertEqual('Cancelling', self.store().rows()[0]['state'])
                with self.assertRaisesRegex(ValueError, 'current occurrence finishes'):
                    self.store().change(key, 1, enabled=True)
                run_watch(self.store(), self.now, lambda _: self.fail('overlapping dispatch'))
            finally:
                resume.set()
            future.result(3)
        self.assertEqual([], self.store().publications(key))
        self.assertEqual('CANCELLED', self.store().occurrences(key)[0]['status'])
        self.now += 7200
        run_watch(self.store(), self.now, lambda _: self.fail('cancelled schedule resumed after restart'))
        self.assertEqual('Cancelled', self.store().rows()[0]['state'])

    def test_validation_pause_is_distinct_from_cancel_and_cancel_survives_owner_loss(self):
        with patch('v14.operator_schedule.admission', return_value=('repo/test', 'policy')):
            key = self.store().add('Tests', TEST_KIND, 1, 1, 'repo/test')
        with closing(self.store().connect()) as db, db:
            db.execute('UPDATE repository_test SET token=?,expires=200 WHERE id=?', ('running', key))
            db.execute('UPDATE schedule SET due=3760,last_due=160 WHERE id=?', (key,))
        self.store().change(key, 0, enabled=False)
        self.assertFalse(Cancellation(self.store(), key, 'running', Event()).is_set())
        self.store().cancel(key, 1)
        self.assertTrue(Cancellation(self.store(), key, 'running', Event()).is_set())
        self.now = 300
        with patch('v14.scheduled_validation.validate') as validate:
            run_tests(self.store(), Event())
            validate.assert_not_called()
        self.assertEqual('CANCELLED', self.store().occurrences(key)[0]['status'])

    def test_operator_dispatch_persists_calendar_policy_and_cas_cancel(self):
        key = schedules(self.root, 'schedule-add', dict(title='Weekday', kind='Reminder', delay=1, hours=0,
                recurrence='DAILY', timezone='UTC', local_time='09:15', weekdays=[0, 1, 2, 3, 4], missed_run_policy='SKIP'))['id']
        row = schedules(self.root, 'schedule-list', {})['items'][0]
        self.assertEqual(('DAILY', 'UTC', '09:15', 'SKIP'), tuple(row[k] for k in ('recurrence', 'timezone', 'local_time', 'missed_run_policy')))
        self.assertEqual(list(range(5)), json.loads(row['weekdays']))
        schedules(self.root, 'schedule-cancel', dict(id=key, revision=0))
        with self.assertRaisesRegex(ValueError, 'Schedule changed'):
            schedules(self.root, 'schedule-change', dict(id=key, revision=0, enabled=True))
        self.assertIn('occurrences', schedules(self.root, 'schedule-results', dict(id=key)))

    def test_calendar_policy_is_strict_and_frozen_during_active_occurrence(self):
        key = self.store().add('Daily', 'Reminder', 1, 0)
        for changes in ({'recurrence': ''}, {'timezone_name': ''}, {'missed_run_policy': ''},
                        {'recurrence': 'DAILY', 'local_time': '24:00'}, {'weekdays': [0, 0]}, {'weekdays': [True]}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.store().change(key, 0, **changes)

    def test_control_and_worker_transitions_survive_reopen_without_exposing_worker_tokens(self):
        store = self.store()
        key = store.add('Scheduled check', 'Reminder', 1, 0)
        self.now = 160
        with closing(store.connect()) as db, db:
            store.record_occurrence(db, key, self.now, 'RUNNING', token='private-worker-token')
        self.now = 161
        store.cancel(key, 0)
        with self.assertRaisesRegex(ValueError, 'Schedule changed'):
            store.cancel(key, 0)
        self.assertEqual(['CANCEL_REQUESTED', 'RUNNING'], [r['status'] for r in self.store().history(key)])
        self.assertEqual('RUNNING', self.store().occurrences(key)[0]['status'])
        self.now = 162
        with closing(store.connect()) as db, db:
            store.record_occurrence(db, key, 160, 'CANCELLED')
        public = schedules(self.root, 'schedule-results', {'id': key})
        history = public['history']
        self.assertEqual(['CANCELLED', 'CANCEL_REQUESTED', 'RUNNING'], [r['status'] for r in history])
        self.assertEqual([162, 161, 160], [r['recorded_at'] for r in history])
        self.assertEqual([1, 1, 0], [r['schedule_revision'] for r in history])
        self.assertTrue(all(r['due'] == 160 for r in history))
        self.assertNotIn('private-worker-token', json.dumps(public))
        self.assertEqual(['CANCELLED'], [r['status'] for r in public['occurrences']])

    def test_history_upgrade_is_idempotent_and_does_not_invent_old_times(self):
        store = self.store()
        key = store.add('Legacy', 'Reminder', 1, 0)
        with closing(store.connect()) as db, db:
            db.execute('DROP TABLE schedule_transition')
            db.execute("INSERT INTO schedule_occurrence VALUES(?,?,NULL,'COMPLETED','done')", (key, 90))
            db.execute('UPDATE schedule SET cancel_requested=1,enabled=0,revision=3 WHERE id=?', (key,))
        with ThreadPoolExecutor(2) as pool:
            first, second = pool.map(lambda _: self.store().history(key), range(2))
        self.assertEqual(first, second)
        self.assertEqual(['CANCEL_REQUESTED', 'COMPLETED'], [row['status'] for row in first])
        self.assertTrue(all(row['recorded_at'] is None for row in first))
        self.assertEqual(['retained_schedule', 'retained_occurrence'], [row['origin'] for row in first])
        self.assertEqual(first, self.store().history(key))

    def test_history_is_bounded_per_schedule_and_rolls_back_with_failed_updates(self):
        store = self.store()
        key = store.add('Frequent', 'Reminder', 1, 0)
        other = store.add('Other', 'Reminder', 1, 0)
        with closing(store.connect()) as db, db:
            store.record_occurrence(db, other, 1, 'COMPLETED')
            for due in range(store.HISTORY_LIMIT + 3):
                store.record_occurrence(db, key, due, 'COMPLETED')
        with self.assertRaises(RuntimeError), closing(store.connect()) as db, db:
            store.record_occurrence(db, key, 9999, 'RUNNING')
            raise RuntimeError('interrupt transaction')
        self.assertEqual(list(range(store.HISTORY_LIMIT + 2, 2, -1)), [r['due'] for r in store.history(key)])
        self.assertEqual([1], [r['due'] for r in store.history(other)])
        store.remove(key)
        self.assertEqual([], store.history(key))
        self.assertEqual([1], [r['due'] for r in store.history(other)])
