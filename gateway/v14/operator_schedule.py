"""Local operator schedules. Due work and its receipt commit in a single transaction."""
import asyncio
from contextlib import asynccontextmanager, closing
from pathlib import Path
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
import re
import json
from v14.scheduled_publications import KIND, run_watch
from v14.scheduled_validation import KIND as TEST_KIND, admission, run_tests
from v14 import scheduled_engineering
import sqlite3
import threading
import time
import uuid


def schedule_zone(name):
    if not isinstance(name, str) or len(name) > 100:
        raise ValueError('Choose an installed IANA timezone such as America/Toronto or UTC.')
    if name == 'UTC':
        return timezone.utc
    try:
        return ZoneInfo(name)
    except (ValueError, ZoneInfoNotFoundError):
        raise ValueError('This timezone is unavailable. Install Gateway timezone data or choose UTC.') from None


def calendar_due(zone_name, local_time, weekdays, after):
    """One occurrence per local date; skip missing DST times and use the first fold."""
    zone = schedule_zone(zone_name)
    hour, minute = (int(value) for value in local_time.split(':'))
    first = datetime.fromtimestamp(after, zone).date()
    for offset in range(15):
        day = first + timedelta(days=offset)
        if day.weekday() not in weekdays:
            continue
        local = datetime(day.year, day.month, day.day, hour, minute)
        candidates = []
        for fold in (0, 1):
            stamp = int(local.replace(tzinfo=zone, fold=fold).timestamp())
            if datetime.fromtimestamp(stamp, zone).replace(tzinfo=None) == local:
                candidates.append(stamp)
        if candidates and min(candidates) > after:
            return min(candidates)
    raise ValueError('No valid local occurrence was found in the next two weeks.')


def schedule_policy(recurrence, zone_name, local_time, weekdays, missed_run_policy):
    schedule_zone(zone_name)
    if recurrence not in {'INTERVAL', 'DAILY'} or missed_run_policy not in {'COALESCE', 'SKIP'}:
        raise ValueError('Choose interval or local-time recurrence and a missed-run policy.')
    days = list(range(7)) if weekdays is None else weekdays
    if not isinstance(days, list) or not 1 <= len(days) <= 7 or any(type(day) is not int or not 0 <= day <= 6 for day in days) or len(set(days)) != len(days):
        raise ValueError('Choose distinct weekdays from Monday (0) through Sunday (6).')
    if recurrence == 'DAILY' and (not isinstance(local_time, str) or not re.fullmatch(r'(?:[01][0-9]|2[0-3]):[0-5][0-9]', local_time)):
        raise ValueError('Enter a local time in HH:MM format.')
    if recurrence == 'INTERVAL':
        local_time = None
    return recurrence, zone_name, local_time, json.dumps(sorted(days)), missed_run_policy


class OperatorSchedule:
    HISTORY_LIMIT = 128

    def __init__(self, directory, now=time.time):
        self.directory = Path(directory)
        self.path = self.directory / 'operator-schedules.sqlite3'
        self.now = now

    def connect(self):
        self.directory.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(self.path, timeout=2)
        db.row_factory = sqlite3.Row
        db.execute("""CREATE TABLE IF NOT EXISTS schedule (
            id TEXT PRIMARY KEY, title TEXT NOT NULL, kind TEXT NOT NULL, due INTEGER,
            period INTEGER NOT NULL, last_due INTEGER, result TEXT)""")
        db.execute('PRAGMA foreign_keys=ON')
        additions = [('enabled', 'INTEGER NOT NULL DEFAULT 1'), ('revision', 'INTEGER NOT NULL DEFAULT 0'),
                     ('recurrence', "TEXT NOT NULL DEFAULT 'INTERVAL'"), ('timezone', "TEXT NOT NULL DEFAULT 'UTC'"),
                     ('local_time', 'TEXT'), ('weekdays', "TEXT NOT NULL DEFAULT '[0,1,2,3,4,5,6]'"),
                     ('missed_run_policy', "TEXT NOT NULL DEFAULT 'COALESCE'"),
                     ('cancel_requested', 'INTEGER NOT NULL DEFAULT 0')]
        if any(name not in {row[1] for row in db.execute('PRAGMA table_info(schedule)')} for name, _ in additions):
            with db:
                db.execute('BEGIN IMMEDIATE')
                columns = {row[1] for row in db.execute('PRAGMA table_info(schedule)')}
                for name, definition in additions:
                    if name not in columns:
                        db.execute(f'ALTER TABLE schedule ADD COLUMN {name} {definition}')
        db.execute("""CREATE TABLE IF NOT EXISTS publication_watch (
            id TEXT PRIMARY KEY REFERENCES schedule(id) ON DELETE CASCADE, query TEXT NOT NULL,
            token TEXT, lease_until INTEGER NOT NULL DEFAULT 0, results TEXT, seen TEXT NOT NULL DEFAULT '[]')""")
        db.execute("""CREATE TABLE IF NOT EXISTS repository_test (
            id TEXT PRIMARY KEY REFERENCES schedule(id) ON DELETE CASCADE, repository TEXT NOT NULL,
            policy_hash TEXT NOT NULL, token TEXT, expires INTEGER, head TEXT)""")
        db.execute("""CREATE TABLE IF NOT EXISTS test_receipt (
            id TEXT NOT NULL REFERENCES schedule(id) ON DELETE CASCADE, due INTEGER NOT NULL,
            receipt TEXT NOT NULL, PRIMARY KEY(id,due))""")
        db.execute("""CREATE TABLE IF NOT EXISTS schedule_notice (
            id TEXT NOT NULL REFERENCES schedule(id) ON DELETE CASCADE, due INTEGER NOT NULL,
            message TEXT NOT NULL, PRIMARY KEY(id,due))""")
        db.execute("""CREATE TABLE IF NOT EXISTS schedule_occurrence (
            id TEXT NOT NULL REFERENCES schedule(id) ON DELETE CASCADE, due INTEGER NOT NULL,
            token TEXT, status TEXT NOT NULL, result TEXT, PRIMARY KEY(id,due))""")
        scheduled_engineering.schema(db)
        # Older databases retain only the final state of an occurrence. Preserve
        # those observations with unknown timestamps exactly once, including when
        # worker and desktop open the same legacy database concurrently.
        if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='schedule_transition'").fetchone():
            with db:
                db.execute('BEGIN IMMEDIATE')
                if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='schedule_transition'").fetchone():
                    db.execute("""CREATE TABLE schedule_transition (
                        seq INTEGER PRIMARY KEY, id TEXT NOT NULL REFERENCES schedule(id) ON DELETE CASCADE,
                        due INTEGER, status TEXT NOT NULL, recorded_at INTEGER, schedule_revision INTEGER,
                        origin TEXT NOT NULL)""")
                    db.execute('CREATE INDEX schedule_transition_recent ON schedule_transition(id,seq)')
                    db.execute("""INSERT INTO schedule_transition (id,due,status,origin)
                                  SELECT id,due,status,'retained_occurrence' FROM schedule_occurrence ORDER BY id,due""")
                    db.execute("""INSERT INTO schedule_transition (id,status,schedule_revision,origin)
                                  SELECT id,'CANCEL_REQUESTED',revision,'retained_schedule' FROM schedule WHERE cancel_requested=1""")
        return db

    @staticmethod
    def next_due(row, now):
        if row['recurrence'] == 'DAILY':
            return calendar_due(row['timezone'], row['local_time'], json.loads(row['weekdays']), now)
        period, due = row['period'], row['due']
        return due + ((now - due) // period + 1) * period if period else None

    def record_transition(self, db, key, due, status):
        db.execute("""INSERT INTO schedule_transition (id,due,status,recorded_at,schedule_revision,origin)
                      SELECT id,?,?,?,revision,'observed' FROM schedule WHERE id=?""",
                   (due, status, int(self.now()), key))
        db.execute("""DELETE FROM schedule_transition WHERE id=? AND seq <= (
                      SELECT seq FROM schedule_transition WHERE id=? ORDER BY seq DESC LIMIT 1 OFFSET ?)""",
                   (key, key, self.HISTORY_LIMIT))

    def record_occurrence(self, db, key, due, status, result=None, token=None):
        self.record_transition(db, key, due, status)
        db.execute('INSERT INTO schedule_occurrence VALUES(?,?,?,?,?) ON CONFLICT(id,due) DO UPDATE SET '
                   'status=excluded.status,result=excluded.result,token=excluded.token', (key, due, token, status, result))
        db.execute('DELETE FROM schedule_occurrence WHERE id=? AND due NOT IN '
                   '(SELECT due FROM schedule_occurrence WHERE id=? ORDER BY due DESC LIMIT 32)', (key, key))

    def skip_missed(self, db, row, now):
        if row['missed_run_policy'] != 'SKIP' or now - row['due'] <= 300:
            return False
        result = 'Skipped · missed scheduled occurrence'
        db.execute('UPDATE schedule SET due=?,last_due=?,result=? WHERE id=?',
                   (self.next_due(row, now), row['due'], result, row['id']))
        self.record_occurrence(db, row['id'], row['due'], 'SKIPPED', result)
        return True

    def add(self, title, kind, delay_minutes, period_hours, query=None, *, recurrence='INTERVAL',
            timezone_name='UTC', local_time=None, weekdays=None, missed_run_policy='COALESCE', target=None):
        if not isinstance(title, str) or not 1 <= len(title.strip()) <= 160 or any(ord(c) < 32 for c in title):
            raise ValueError('Enter a title of 1–160 characters.')
        if kind not in ('Reminder', 'Check saved job storage', KIND, TEST_KIND, *scheduled_engineering.KINDS) or type(delay_minutes) is not int or not 1 <= delay_minutes <= 525600:
            raise ValueError('Choose a supported task and a delay of 1–525600 minutes.')
        if type(period_hours) is not int or not 0 <= period_hours <= 8784:
            raise ValueError('Use 0 for one occurrence or a repeat interval in hours.')
        if kind == KIND and (not isinstance(query, str) or not 2 <= len(query.strip()) <= 200 or any(ord(c) < 32 for c in query)):
            raise ValueError('Enter 2–200 public search characters to send to Crossref.')
        test = admission(self.directory.parent, query) if kind == TEST_KIND else None
        policy = schedule_policy(recurrence, timezone_name, local_time, weekdays, missed_run_policy)
        first = int(self.now()) + delay_minutes * 60
        due = calendar_due(timezone_name, local_time, json.loads(policy[3]), first - 1) if recurrence == 'DAILY' else first
        engineering = scheduled_engineering.admit(self.directory.parent, kind, target) if kind in scheduled_engineering.KINDS else None
        key = uuid.uuid4().hex
        with closing(self.connect()) as db, db:
            db.execute('BEGIN IMMEDIATE')
            if db.execute('SELECT COUNT(*) FROM schedule').fetchone()[0] >= 128:
                raise ValueError('Remove an old schedule before adding another.')
            db.execute('INSERT INTO schedule(id,title,kind,due,period,recurrence,timezone,local_time,weekdays,missed_run_policy) VALUES (?,?,?,?,?,?,?,?,?,?)',
                       (key, title.strip(), kind, due, period_hours * 3600, *policy))
            if kind == KIND:
                db.execute('INSERT INTO publication_watch(id,query) VALUES (?,?)', (key, query.strip()))
            if test:
                db.execute('INSERT INTO repository_test(id,repository,policy_hash) VALUES (?,?,?)', (key, *test))
            if engineering:
                scheduled_engineering.save_binding(db, key, engineering)
        return key

    def rows(self):
        with closing(self.connect()) as db:
            return [dict(row) for row in db.execute('''SELECT s.*, 'NO_OVERLAP' AS overlap_policy,
                CASE WHEN s.cancel_requested=1 AND (w.token IS NOT NULL OR t.token IS NOT NULL OR e.token IS NOT NULL) THEN 'Cancelling'
                     WHEN s.cancel_requested=1 THEN 'Cancelled'
                     WHEN w.token IS NOT NULL AND w.lease_until > :now THEN 'Running'
                     WHEN t.token IS NOT NULL AND t.expires > :now THEN 'Running'
                     WHEN e.token IS NOT NULL AND e.lease_until > :now THEN 'Running'
                     WHEN w.token IS NOT NULL THEN 'Unverified'
                     WHEN t.token IS NOT NULL THEN 'Unverified'
                     WHEN e.token IS NOT NULL THEN 'Unverified'
                     WHEN s.enabled=0 THEN 'Disabled'
                     WHEN s.result LIKE 'Blocked%' THEN 'Blocked'
                     WHEN s.result LIKE 'Failed%' THEN 'Failed'
                     WHEN s.result LIKE 'Partial%' THEN 'Partial'
                     WHEN s.result LIKE 'Deferred%' THEN 'Deferred'
                     WHEN s.result LIKE 'Interrupted%' OR s.result LIKE 'Unverified%' THEN 'Unverified'
                     WHEN s.due IS NOT NULL THEN 'Waiting'
                     WHEN s.last_due IS NOT NULL THEN 'Completed'
                     ELSE 'Unverified' END AS state,
                (SELECT COUNT(*) FROM schedule_notice n WHERE n.id=s.id) AS unread
                FROM schedule s LEFT JOIN publication_watch w USING(id) LEFT JOIN repository_test t USING(id)
                LEFT JOIN engineering_schedule_bindings e USING(id)
                ORDER BY s.due IS NULL, s.due, s.id''', {'now': int(self.now())})]

    def change(self, key, revision, *, enabled=None, title=None, period_hours=None, recurrence=None,
               timezone_name=None, local_time=None, weekdays=None, missed_run_policy=None):
        if type(revision) is not int or revision < 0:
            raise ValueError('Reload the schedule before editing.')
        if enabled is not None and type(enabled) is not bool:
            raise ValueError('Choose an enabled state.')
        if title is not None and (not isinstance(title, str) or not 1 <= len(title.strip()) <= 160 or any(ord(c) < 32 for c in title)):
            raise ValueError('Enter a title of 1–160 characters.')
        if period_hours is not None and (type(period_hours) is not int or not 0 <= period_hours <= 8784):
            raise ValueError('Enter a repeat interval of 0–8784 hours.')
        with closing(self.connect()) as db, db:
            db.execute('BEGIN IMMEDIATE')
            row = db.execute('SELECT * FROM schedule WHERE id=?', (key,)).fetchone()
            if not row or row['revision'] != revision:
                raise ValueError('Schedule changed. Reload the current revision before applying edits.')
            active = db.execute('SELECT token FROM publication_watch WHERE id=? UNION ALL SELECT token FROM repository_test WHERE id=? '
                                'UNION ALL SELECT token FROM engineering_schedule_bindings WHERE id=?', (key, key, key)).fetchall()
            recurrence_changed = any(value is not None for value in (period_hours, recurrence, timezone_name, local_time, weekdays, missed_run_policy))
            if (recurrence_changed or enabled and row['cancel_requested']) and any(item[0] for item in active):
                raise ValueError('Change the recurrence after the current occurrence finishes.')
            policy = schedule_policy(row['recurrence'] if recurrence is None else recurrence,
                                     row['timezone'] if timezone_name is None else timezone_name,
                                     local_time if local_time is not None else row['local_time'],
                                     weekdays if weekdays is not None else json.loads(row['weekdays']),
                                     row['missed_run_policy'] if missed_run_policy is None else missed_run_policy)
            due, now = row['due'], int(self.now())
            period = row['period'] if period_hours is None else period_hours * 3600
            if enabled and not row['enabled'] and due is not None and due <= now and not any(item[0] for item in active):
                due = self.next_due(dict(row, period=period), now)
            if recurrence_changed and policy[0] == 'DAILY':
                due = calendar_due(policy[1], policy[2], json.loads(policy[3]), now)
            db.execute('UPDATE schedule SET enabled=?,title=?,period=?,due=?,recurrence=?,timezone=?,local_time=?,weekdays=?,missed_run_policy=?,cancel_requested=?,revision=revision+1 WHERE id=?',
                       (row['enabled'] if enabled is None else int(enabled), title.strip() if title else row['title'], period, due, *policy,
                        0 if enabled else row['cancel_requested'], key))
            if enabled is not None and int(enabled) != row['enabled']:
                self.record_transition(db, key, due, 'ENABLED' if enabled else 'PAUSED')
            return dict(db.execute('SELECT * FROM schedule WHERE id=?', (key,)).fetchone())

    def cancel(self, key, revision):
        if type(revision) is not int or revision < 0:
            raise ValueError('Reload the schedule before cancelling.')
        with closing(self.connect()) as db, db:
            db.execute('BEGIN IMMEDIATE')
            row = db.execute('SELECT * FROM schedule WHERE id=?', (key,)).fetchone()
            if row is None or row['revision'] != revision:
                raise ValueError('Schedule changed. Reload before cancelling.')
            # Retain physical-worker tokens until their original callable retires.
            # A cancelled generation can never publish an in-flight result.
            db.execute("UPDATE schedule SET enabled=0,cancel_requested=1,result='Cancellation requested · schedule disabled',revision=revision+1 WHERE id=?", (key,))
            active = db.execute("SELECT due FROM schedule_occurrence WHERE id=? AND status IN ('RUNNING','CLEANUP_PENDING') ORDER BY due DESC LIMIT 1", (key,)).fetchone()
            self.record_transition(db, key, active['due'] if active else row['due'], 'CANCEL_REQUESTED')
            return dict(db.execute('SELECT * FROM schedule WHERE id=?', (key,)).fetchone())

    def occurrences(self, key):
        with closing(self.connect()) as db:
            return [dict(row) for row in db.execute('SELECT due,status,result FROM schedule_occurrence WHERE id=? ORDER BY due DESC LIMIT 32', (key,))]

    def history(self, key):
        with closing(self.connect()) as db:
            return [dict(row) for row in db.execute(
                """SELECT due,status,recorded_at,schedule_revision,origin FROM schedule_transition
                   WHERE id=? ORDER BY seq DESC LIMIT ?""", (key, self.HISTORY_LIMIT))]

    @staticmethod
    def notify(db, key, due, message):
        # Store the alert in the occurrence transaction, including when the desktop is closed.
        db.execute('INSERT OR IGNORE INTO schedule_notice VALUES (?,?,?)', (key, due, message))
        db.execute('DELETE FROM schedule_notice WHERE id=? AND due NOT IN '
                   '(SELECT due FROM schedule_notice WHERE id=? ORDER BY due DESC LIMIT 32)', (key, key))

    def notices(self, key):
        with closing(self.connect()) as db:
            return [dict(row) for row in db.execute(
                'SELECT due,message FROM schedule_notice WHERE id=? ORDER BY due DESC', (key,))]

    def acknowledge(self, key, through_due):
        with closing(self.connect()) as db, db:
            db.execute('DELETE FROM schedule_notice WHERE id=? AND due<=?', (key, through_due))

    def publications(self, key):
        with closing(self.connect()) as db:
            row = db.execute('SELECT results FROM publication_watch WHERE id=?', (key,)).fetchone()
            return json.loads(row['results']) if row and row['results'] else []

    def test_history(self, key):
        with closing(self.connect()) as db:
            return [(row['due'], json.loads(row['receipt'])) for row in db.execute(
                'SELECT due,receipt FROM test_receipt WHERE id=? ORDER BY due DESC LIMIT 10', (key,))]

    def engineering_history(self, key):
        return scheduled_engineering.preview_history(self, key)

    def engineering_evidence(self, key, due):
        if type(due) is not int or due < 0:
            raise ValueError('Select an observed schedule occurrence.')
        records = scheduled_engineering.history(self, key, due=due)
        if not records:
            raise ValueError('The selected scheduled evidence is unavailable.')
        return records[0]

    def remove(self, key):
        with closing(self.connect()) as db, db:
            db.execute('BEGIN IMMEDIATE')
            if db.execute('SELECT 1 FROM schedule s JOIN engineering_schedule_bindings e USING(id) '
                          'WHERE s.id=? AND s.kind=? AND e.token IS NOT NULL', (key, scheduled_engineering.SUITE_KIND)).fetchone():
                raise ValueError('Cancel and wait for the original validation cleanup before removing this schedule.')
            db.execute('DELETE FROM schedule WHERE id=?', (key,))

    def tick(self, jobs_path):
        if not self.path.exists():
            return
        now = int(self.now())
        with closing(self.connect()) as db, db:
            db.execute('BEGIN IMMEDIATE')
            for row in db.execute('SELECT * FROM schedule WHERE enabled=1 AND due<=? AND kind IN (?,?) ORDER BY due LIMIT 8',
                                  (now, 'Reminder', 'Check saved job storage')).fetchall():
                if self.skip_missed(db, row, now):
                    continue
                result = 'Reminder due'
                if row['kind'] == 'Check saved job storage':
                    result = inspect_jobs(jobs_path)
                period, due = row['period'], row['due']
                # Catch up once after downtime, keeping the original cadence.
                next_due = self.next_due(row, now)
                db.execute('UPDATE schedule SET last_due=?, result=?, due=? WHERE id=?',
                           (due, result, next_due, row['id']))
                self.record_occurrence(db, row['id'], due, 'COMPLETED', result)
                if row['kind'] == 'Reminder' or (result.startswith('Blocked') and result != row['result']):
                    self.notify(db, row['id'], due, result)
        run_watch(self, now)


def inspect_jobs(path):
    try:
        with closing(sqlite3.connect(Path(path).resolve().as_uri() + '?mode=ro', uri=True, timeout=1)) as db:
            # A single bounded schema read never starts an agent or exposes a conversation.
            db.execute('SELECT job_id FROM gateway_jobs LIMIT 1').fetchone()
            return 'Passed · saved job table readable'
    except sqlite3.Error:
        return 'Blocked · saved job table unavailable'


def schedule_lifespan(existing, root, jobs_path, state=None):
    @asynccontextmanager
    async def lifespan(app):
        async with existing(app):
            if not root:
                yield
                return
            store = OperatorSchedule(Path(root) / 'data')
            stop = asyncio.Event()

            shutdown = threading.Event()

            async def worker(callback, *args):
                while not stop.is_set():
                    try:
                        from v14.state_lock import state_to_thread
                        await state_to_thread(state, callback, *args)
                    except (OSError, sqlite3.Error):
                        # An uncommitted occurrence remains due on the next tick.
                        pass
                    try:
                        await asyncio.wait_for(stop.wait(), 15)
                    except asyncio.TimeoutError:
                        pass

            tasks = [asyncio.create_task(worker(store.tick, jobs_path)), asyncio.create_task(worker(run_tests, store, shutdown)),
                     asyncio.create_task(worker(scheduled_engineering.run_scheduled, store, shutdown, 'read')),
                     asyncio.create_task(worker(scheduled_engineering.run_scheduled, store, shutdown, 'validation'))]
            try:
                yield
            finally:
                stop.set()
                shutdown.set()
                await asyncio.gather(*tasks)
    return lifespan
