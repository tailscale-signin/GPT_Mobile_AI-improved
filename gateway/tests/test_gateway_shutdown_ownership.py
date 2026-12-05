"""Actual cross-process ownership through bounded shutdown and physical commits."""
import asyncio
import gc
from contextlib import asynccontextmanager, closing
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import EngineeringService
from v14.execution_lanes import control_call
from v14.service import ServiceState
from v14.state_lock import StateDirectoryAlreadyOwned, StateDirectoryLock, state_to_thread
import test_gateway_v14_state_lock as state_lock_fixtures


class ShutdownOwnershipTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.addCleanup(gc.collect)
        self.database = Path(self.temp.name) / 'jobs.db'
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('CREATE TABLE evidence(value TEXT)')
        self.state = ServiceState(1)
        self.runtime = SimpleNamespace(GATEWAY_JOB_DB_PATH=str(self.database), GATEWAY_DURABLE_JOBS=False,
            start_gateway_background_services=lambda: None, close_all_mcp_sessions=lambda: None,
            process_chat_payload=lambda *args: (200, {}), startup_services_started=True)
        self.state.install(self.runtime)
        self.runtime.gateway_service = self.state
        self.addCleanup(self.state.recovery_lane.executor.shutdown)

    def assert_other_process_blocked(self):
        result = state_lock_fixtures.StateDirectoryLockTests._child_try_lock(str(self.database))
        self.assertEqual(23, result.returncode, result.stdout + result.stderr)

    async def assert_other_process_eventually_acquires(self):
        deadline = time.monotonic() + 2
        while True:
            probe = StateDirectoryLock(self.database)
            try:
                probe.acquire()
            except StateDirectoryAlreadyOwned:
                if time.monotonic() >= deadline:
                    self.fail('State ownership was not released after physical completion')
                await asyncio.sleep(.01)
            else:
                probe.release()
                break
        result = await asyncio.to_thread(state_lock_fixtures.StateDirectoryLockTests._child_try_lock, str(self.database))
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def commit(self, value):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('INSERT INTO evidence VALUES(?)', (value,))

    def test_shutdown_timeout_retains_real_lock_until_uncooperative_worker_returns(self):
        async def scenario():
            entered, release = threading.Event(), threading.Event()
            def blocked(*args):
                entered.set()
                release.wait(5)
                self.commit('worker finished')
                return 200, {}
            runtime = self.runtime
            runtime.process_chat_payload = blocked
            self.state.install(runtime)
            worker = None
            try:
                async with self.state.lifespan(runtime, .01)(None):
                    worker = threading.Thread(target=runtime.process_chat_payload, args=({},))
                    worker.start()
                    self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                    closing = time.monotonic()
                self.assertLess(time.monotonic() - closing, 1)
                self.assertTrue(worker.is_alive())
                self.assert_other_process_blocked()
                release.set()
                await asyncio.to_thread(worker.join, 1)
                self.assertFalse(worker.is_alive())
                await self.assert_other_process_eventually_acquires()
            finally:
                release.set()
                if worker:
                    await asyncio.to_thread(worker.join, 2)
        asyncio.run(scenario())
        with closing(sqlite3.connect(self.database)) as db, db:
            self.assertEqual([('worker finished',)], db.execute('SELECT value FROM evidence').fetchall())

    def test_cancelled_observer_retains_owner_through_final_commit_after_model_worker_returned(self):
        async def scenario():
            entered, release, finished = threading.Event(), threading.Event(), threading.Event()
            def finalize():
                self.runtime.process_chat_payload({})
                entered.set()
                release.wait(5)
                try:
                    self.commit('finalized once')
                finally:
                    finished.set()
            try:
                async with self.state.lifespan(self.runtime, .01)(None):
                    observer = asyncio.create_task(state_to_thread(self.state, finalize))
                    self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                    self.assertEqual(0, self.state.snapshot()['activeWorkers'])
                    observer.cancel()
                    with self.assertRaises(asyncio.CancelledError):
                        await observer
                self.assert_other_process_blocked()
                release.set()
                self.assertTrue(await asyncio.to_thread(finished.wait, 1))
                await self.assert_other_process_eventually_acquires()
                with self.assertRaises(RuntimeError):
                    await state_to_thread(self.state, self.commit, 'late writer')
            finally:
                release.set()
                await asyncio.to_thread(finished.wait, 2)
        asyncio.run(scenario())
        with closing(sqlite3.connect(self.database)) as db, db:
            self.assertEqual([('finalized once',)], db.execute('SELECT value FROM evidence').fetchall())

    def test_nested_engineering_shutdown_keeps_owner_for_supervisor_and_outer_finalizer(self):
        async def scenario():
            entered, release, finished = threading.Event(), threading.Event(), threading.Event()
            class SlowSupervisor(threading.Thread):
                # Exercise the production finite-join branch without a 15s test.
                def join(self, timeout=None):
                    return super().join(min(timeout, .01) if timeout is not None else None)
            engineering = SimpleNamespace(store=SimpleNamespace(runtime=self.runtime),
                stop=threading.Event(), wake=threading.Event(), thread=None,
                backend=SimpleNamespace(cancel=lambda: None), copilot=SimpleNamespace(close=lambda: None),
                graph=None, public_graph=None)
            self.runtime.gateway_engineering = engineering
            def supervise():
                entered.set()
                release.wait(5)
                try:
                    self.commit('engineering finalized')
                finally:
                    finished.set()
            def start():
                self.assert_other_process_blocked()
                engineering.thread = SlowSupervisor(target=supervise)
                engineering.thread.start()
            engineering.start = start
            nested = EngineeringService.lifecycle(engineering, self.state.lifespan(self.runtime, .01))
            @asynccontextmanager
            async def outer(app):
                async with nested(app):
                    yield
                # Production debug shutdown occurs outside the inner service.
                self.assert_other_process_blocked()
                self.commit('outer finalized')
            try:
                async with self.state.ownership_lifespan(self.runtime, outer)(None):
                    self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                    closing = time.monotonic()
                self.assertLess(time.monotonic() - closing, 1)
                self.assert_other_process_blocked()
                release.set()
                self.assertTrue(await asyncio.to_thread(finished.wait, 1))
                await self.assert_other_process_eventually_acquires()
            finally:
                release.set()
                if engineering.thread:
                    await asyncio.to_thread(threading.Thread.join, engineering.thread, 2)
        asyncio.run(scenario())
        with closing(sqlite3.connect(self.database)) as db, db:
            self.assertEqual({'outer finalized', 'engineering finalized'}, {row[0] for row in db.execute('SELECT value FROM evidence')})

    def test_cancelled_control_call_keeps_owner_until_its_physical_write_returns(self):
        async def scenario():
            entered, release, finished = threading.Event(), threading.Event(), threading.Event()
            def control():
                entered.set()
                release.wait(5)
                try:
                    self.commit('control finalized')
                finally:
                    finished.set()
            try:
                async with self.state.lifespan(self.runtime, .01)(None):
                    observer = asyncio.create_task(control_call(control))
                    self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                    observer.cancel()
                    with self.assertRaises(asyncio.CancelledError):
                        await observer
                self.assert_other_process_blocked()
                release.set()
                self.assertTrue(await asyncio.to_thread(finished.wait, 1))
                await self.assert_other_process_eventually_acquires()
            finally:
                release.set()
                await asyncio.to_thread(finished.wait, 2)
        asyncio.run(scenario())

    def test_index_heartbeat_retains_owner_after_its_coordinator_has_stopped(self):
        from v14.code_graph.index_jobs import GraphIndexJobs
        from v14.engineering import EngineeringStore

        runtime = self.runtime
        runtime.GATEWAY_DURABLE_JOBS = True
        runtime.durable_job_initialized = True
        runtime.durable_job_lock = threading.RLock()
        runtime._durable_connect = lambda: sqlite3.connect(self.database)
        store = EngineeringStore(runtime)
        jobs = GraphIndexJobs(SimpleNamespace(store=SimpleNamespace(store=store), public=False))
        runtime.gateway_engineering = SimpleNamespace(graph=SimpleNamespace(_index_jobs=jobs))
        entered, release, finished = threading.Event(), threading.Event(), threading.Event()
        heartbeat_threads = []

        def late_lease_commit(claimed, done):
            # Pause a heartbeat which already passed its ownership observation,
            # immediately before the normal revision-fenced lease transaction.
            heartbeat_threads.append(threading.current_thread())
            entered.set()
            release.wait(5)
            try:
                jobs._finish(claimed, state='RUNNING', lease_until=time.time() + 300)
                self.commit('index heartbeat finished')
            finally:
                finished.set()

        def finish_batch(claimed):
            self.assertTrue(entered.wait(1))
            jobs.stop.set()

        jobs._heartbeat = late_lease_commit
        jobs._step = finish_batch

        @asynccontextmanager
        async def existing(app):
            yield

        async def scenario():
            try:
                async with self.state.ownership_lifespan(runtime, existing)(None):
                    job = {'id': 'index-shutdown', 'namespace': 'private-owner', 'kind': jobs.kind,
                           'state': 'QUEUED', 'updated_at': time.time(), 'next_at': 0,
                           'deadline': time.time() + 300, 'batches': 0}
                    jobs._transaction(lambda db: jobs._write(db, job))
                    jobs.start()
                    self.assertTrue(await asyncio.to_thread(entered.wait, 1))
                    await state_to_thread(self.state, jobs.close)
                    self.assertFalse(jobs.thread.is_alive())
                    self.assertTrue(heartbeat_threads[0].is_alive())
                self.assert_other_process_blocked()
                release.set()
                self.assertTrue(await asyncio.to_thread(finished.wait, 1))
                await self.assert_other_process_eventually_acquires()
                retained = jobs._transaction(lambda db: jobs._read(db, job['id']))
                self.assertEqual('INTERRUPTED', retained['state'])
                self.assertIsNone(retained['lease'])
            finally:
                release.set()
                for thread in [jobs.thread, *heartbeat_threads]:
                    if thread is not None:
                        await asyncio.to_thread(thread.join, 2)

        asyncio.run(scenario())
        with closing(sqlite3.connect(self.database)) as db, db:
            self.assertEqual([('index heartbeat finished',)], db.execute('SELECT value FROM evidence').fetchall())


if __name__ == '__main__':
    unittest.main()
