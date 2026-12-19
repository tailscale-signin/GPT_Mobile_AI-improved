"""Startup admission observes the journal without calling model or dashboard services."""
from contextlib import closing
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.startup_health import startup_health, journal_status


class StartupHealthTest(unittest.TestCase):
    def setUp(self):
        self.state = SimpleNamespace(lock=threading.RLock(), draining=True, instance_id='original')
        self.runtime = SimpleNamespace(GATEWAY_VERSION='1.0.0', GATEWAY_DURABLE_JOBS=False,
                                       durable_job_initialized=False, durable_job_lock=threading.Lock())

    def test_disabled_journal_is_healthy_and_never_probes_backend(self):
        result = startup_health(self.runtime, self.state)
        self.assertTrue(result['runtimeHealthy'])
        self.assertEqual({'draining': True}, result['service'])
        self.assertEqual('unchecked', result['checks']['backend'])
        self.assertEqual('original', result['instanceId'])

    def test_uninitialized_and_busy_journals_do_not_grant_admission(self):
        self.runtime.GATEWAY_DURABLE_JOBS = True
        self.assertEqual('unavailable', journal_status(self.runtime))
        self.runtime.durable_job_initialized = True
        with self.runtime.durable_job_lock:
            self.assertEqual('busy', journal_status(self.runtime))
        self.runtime.GATEWAY_JOB_DB_PATH = Path('/nonexistent-gateway-test-directory/journal.sqlite3')
        self.assertFalse(startup_health(self.runtime, self.state)['runtimeHealthy'])
        self.assertTrue(self.runtime.durable_job_lock.acquire(blocking=False))
        self.runtime.durable_job_lock.release()

    def test_initialized_journal_checks_schema_and_write_health(self):
        with tempfile.TemporaryDirectory() as directory:
            path = str(Path(directory) / 'journal.sqlite3')
            with closing(sqlite3.connect(path)) as conn, conn:
                conn.execute('CREATE TABLE gateway_schema (id INTEGER PRIMARY KEY, version INTEGER NOT NULL)')
                conn.execute('INSERT INTO gateway_schema VALUES (1, 1)')
                conn.execute('CREATE TABLE gateway_jobs (job_id TEXT PRIMARY KEY)')
            self.runtime.GATEWAY_DURABLE_JOBS = True
            self.runtime.durable_job_initialized = True
            self.runtime.GATEWAY_JOB_DB_PATH = Path(path)
            self.assertEqual('ready', journal_status(self.runtime))
            self.runtime.durable_write_healthy = False
            self.assertEqual('write_failed', journal_status(self.runtime))

    def test_missing_journal_is_not_created_by_startup_check(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'missing.sqlite3'
            self.runtime.GATEWAY_DURABLE_JOBS = True
            self.runtime.durable_job_initialized = True
            self.runtime.GATEWAY_JOB_DB_PATH = path
            self.assertEqual('unavailable', journal_status(self.runtime))
            self.assertFalse(path.exists())
