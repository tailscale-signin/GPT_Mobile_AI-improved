"""Actual journal/read/notification boundaries; no model or remote services."""
import asyncio
from contextlib import closing
from concurrent.futures import ThreadPoolExecutor
import gc
import json
import sqlite3
import threading
import unittest
import weakref
from unittest.mock import patch

import test_gateway_v14_jobs as journal_fixtures
from v14.events import EventCursorIndex, EventNotifications, replay_snapshot
from v14.jobs import DurableCommitError


class JournalScalabilityTests(unittest.TestCase):
    setUpClass = journal_fixtures.JournalTests.__dict__['setUpClass']
    setUp = journal_fixtures.JournalTests.setUp
    client = journal_fixtures.JournalTests.client

    def register(self):
        self.runtime.register_gateway_job('scalability', 'local', 'interactive', threading.Event(), threading.Event())
        self.store.claim('scalability', 'local:single-user')

    def test_progress_changes_do_not_rewrite_saved_result_or_conversation(self):
        self.register()
        statements = []
        original = self.runtime._durable_connect
        def observed():
            db = original()
            db.set_trace_callback(statements.append)
            return db
        with patch.object(self.runtime, '_durable_connect', side_effect=observed):
            for sequence in range(1, 4):
                self.runtime.update_gateway_job('scalability', {'sequence': sequence, 'event': 'tool_started', 'phase': 'work', 'message': str(sequence)})
        self.assertEqual(3, self.runtime.durable_job_metrics['incremental_writes'])
        self.assertFalse(any('result_json=' in value or 'gateway_messages' in value or 'CREATE TABLE' in value for value in statements))
        with closing(sqlite3.connect(self.db)) as db, db:
            public = json.loads(db.execute("SELECT public_json FROM gateway_jobs WHERE job_id='scalability'").fetchone()[0])
            self.assertEqual(3, public['last_sequence'])
            self.assertEqual('3', public['message'])
            self.assertEqual(3, db.execute('SELECT COUNT(*) FROM gateway_events').fetchone()[0])
        # Terminal transitions retain their original durable full-projection path.
        result = {'choices': [{'message': {'content': 'done'}}]}
        self.runtime.finish_gateway_job('scalability', 200, result)
        self.runtime.job_registry.clear()
        saved = self.runtime.ensure_gateway_job_loaded('scalability')
        self.assertEqual('completed', saved['status'])
        self.assertEqual(result, saved['_result'])

    def test_reader_does_not_wait_for_writer_lock_or_observe_uncommitted_values(self):
        self.register()
        journal = self.runtime.gateway_conversations
        journal.tx(lambda db: db.execute("INSERT INTO gateway_installation VALUES('scalability','before')"))
        held, release = threading.Event(), threading.Event()
        def writer():
            with self.runtime.durable_job_lock, closing(self.runtime._durable_connect()) as db, db:
                db.execute('BEGIN IMMEDIATE')
                db.execute("UPDATE gateway_installation SET value='after' WHERE key='scalability'")
                held.set()
                self.assertTrue(release.wait(5))
        with ThreadPoolExecutor(max_workers=2) as pool:
            future = pool.submit(writer)
            self.assertTrue(held.wait(2))
            try:
                read = pool.submit(journal.read, lambda db: db.execute("SELECT value FROM gateway_installation WHERE key='scalability'").fetchone()[0])
                self.assertEqual('before', read.result(timeout=1))
            finally:
                release.set()
            future.result(timeout=2)
        self.assertEqual('after', journal.read(lambda db: db.execute("SELECT value FROM gateway_installation WHERE key='scalability'").fetchone()[0]))
        with self.assertRaises(sqlite3.OperationalError):
            journal.read(lambda db: db.execute("DELETE FROM gateway_installation WHERE key='scalability'"))

    def test_actual_sse_idles_without_polling_then_wakes_after_commit(self):
        self.register()
        class Request:
            headers = {}
            async def is_disconnected(self):
                return False
        async def scenario():
            response = await self.runtime.gateway_job_events(Request(), 'scalability', after_sequence=0)
            stream = response.body_iterator
            self.assertIn('retry:', await anext(stream))
            with patch.object(self.runtime, 'get_job_events_after', wraps=self.runtime.get_job_events_after) as reads:
                waiting = asyncio.create_task(anext(stream))
                try:
                    await asyncio.sleep(.6)
                    self.assertEqual(1, reads.call_count)
                    self.assertFalse(waiting.done())
                    self.runtime.update_gateway_job('scalability', {'sequence': 1, 'event': 'tool_started', 'message': 'committed'})
                    message = await asyncio.wait_for(waiting, .2)
                    self.assertIn('gateway_progress', message)
                    self.assertIn('committed', message)
                    self.runtime.finish_gateway_job('scalability', 200, {'choices': [{'message': {'content': 'done'}}]})
                    terminal = await asyncio.wait_for(anext(stream), .2)
                    self.assertIn('gateway_terminal', terminal)
                finally:
                    waiting.cancel()
                    await stream.aclose()
            self.assertNotIn('scalability', self.runtime.gateway_event_notifications.subscribers)
        asyncio.run(scenario())

    def test_sse_reconciles_reordered_history_without_replaying_acknowledged_events(self):
        self.register()
        for seq in range(1, 4):
            self.runtime.update_gateway_job('scalability', {'sequence': seq, 'event': 'tool_started', 'message': str(seq)})
        job = self.runtime.job_registry['scalability']
        events = list(job['_events'])
        job['_committed_event_index'] = EventCursorIndex(256, [events[0], events[2], events[1]])
        self.runtime.finish_gateway_job('scalability', 200, {'choices': [{'message': {'content': 'done'}}]})
        with self.client() as client:
            url = '/gateway/jobs/scalability/events'
            first = client.get(url, headers={'Last-Event-ID': '1'})
            self.assertEqual(200, first.status_code)
            self.assertIn('event: gateway_snapshot', first.text)
            self.assertNotIn('event: gateway_progress', first.text)
            acknowledged = client.get(url, headers={'Last-Event-ID': '3'})
            self.assertIn('event: gateway_terminal', acknowledged.text)
            self.assertNotIn('event: gateway_progress', acknowledged.text)

    def test_http_capacity_rejects_before_stream_headers_and_abandoned_response_releases(self):
        self.register()
        notifications = self.runtime.gateway_event_notifications
        class Request:
            headers = {}
            async def is_disconnected(self):
                return False
        async def reserved_response():
            return await self.runtime.gateway_job_events(Request(), 'scalability', after_sequence=0)
        with self.client() as client, patch.object(notifications, 'maximum', 1):
            held = asyncio.run(reserved_response())
            self.assertEqual(1, len(notifications.subscribers['scalability']))
            rejected = client.get('/gateway/jobs/scalability/events')
            self.assertEqual(429, rejected.status_code, rejected.text)
            self.assertEqual('2', rejected.headers['retry-after'])
            self.assertTrue(rejected.headers['content-type'].startswith('application/json'))
            self.assertEqual('gateway_event_capacity', rejected.json()['error']['code'])
            # Middleware can abandon a returned response before calling it;
            # its generator has never started and cannot run a finally block.
            reference = weakref.ref(held)
            del held
            gc.collect()
            self.assertIsNone(reference())
            self.assertNotIn('scalability', notifications.subscribers)
            self.runtime.finish_gateway_job('scalability', 200, {'choices': [{'message': {'content': 'done'}}]})
            resumed = client.get('/gateway/jobs/scalability/events')
            self.assertEqual(200, resumed.status_code, resumed.text)
            self.assertTrue(resumed.headers['content-type'].startswith('text/event-stream'))
            self.assertIn('gateway_terminal', resumed.text)
            self.assertNotIn('scalability', notifications.subscribers)

    def test_response_disconnect_releases_capacity_before_or_after_first_body_byte(self):
        from starlette.requests import ClientDisconnect
        self.register()
        notifications = self.runtime.gateway_event_notifications
        class Request:
            headers = {}
            async def is_disconnected(self):
                return False
        async def scenario():
            for phase in ('http.response.start', 'http.response.body'):
                with self.subTest(disconnect_at=phase):
                    response = await self.runtime.gateway_job_events(Request(), 'scalability', after_sequence=0)
                    self.assertEqual(1, len(notifications.subscribers['scalability']))
                    async def send(message):
                        if message['type'] == phase:
                            raise OSError('fixture disconnected')
                    async def receive():
                        return {'type': 'http.disconnect'}
                    with self.assertRaises(ClientDisconnect):
                        await response({'type': 'http', 'method': 'GET', 'asgi': {'spec_version': '2.4'}}, receive, send)
                    self.assertNotIn('scalability', notifications.subscribers)
                    self.assertFalse(self.runtime.job_registry['scalability']['_hard_cancel_event'].is_set())
        asyncio.run(scenario())

    def test_failed_progress_commit_rolls_back_cursor_and_never_notifies_observers(self):
        self.register()
        self.runtime.update_gateway_job('scalability', {'sequence': 1, 'event': 'tool_started', 'message': 'before'})
        async def scenario():
            async with self.runtime.gateway_event_notifications.subscribe('scalability') as changed:
                with closing(sqlite3.connect(self.db)) as db, db:
                    db.execute("CREATE TRIGGER refuse_progress BEFORE UPDATE ON gateway_jobs BEGIN SELECT RAISE(ABORT,'injected storage failure'); END")
                with self.assertRaises(DurableCommitError):
                    self.runtime.update_gateway_job('scalability', {'sequence': 2, 'event': 'tool_completed', 'message': 'uncommitted'})
                with self.assertRaises(asyncio.TimeoutError):
                    await asyncio.wait_for(changed.wait(), .03)
                public, events = self.runtime.get_job_events_after('scalability', 0)
                self.assertEqual(1, public['last_sequence'])
                self.assertEqual([1], [event['sequence'] for event in events])
        asyncio.run(scenario())


class CursorSubscriptionTests(unittest.IsolatedAsyncioTestCase):
    async def test_notification_between_snapshot_and_wait_is_not_lost_and_detach_is_local(self):
        notifications = EventNotifications()
        async with notifications.subscribe('job') as first, notifications.subscribe('job') as second:
            first.clear()
            second.clear()
            notifications.publish('job')
            await asyncio.wait_for(first.wait(), .1)
            await asyncio.wait_for(second.wait(), .1)
        self.assertEqual({}, notifications.subscribers)
        notifications.publish('job')
        self.assertEqual({}, notifications.subscribers)

    async def test_burst_notifications_are_conflated_before_cross_thread_callback_scheduling(self):
        notifications = EventNotifications()
        async with notifications.subscribe('job') as changed:
            loop = asyncio.get_running_loop()
            with patch.object(loop, 'call_soon_threadsafe', wraps=loop.call_soon_threadsafe) as enqueue:
                for _ in range(10000):
                    notifications.publish('job')
                self.assertEqual(1, enqueue.call_count)
            await asyncio.wait_for(changed.wait(), .1)
            self.assertEqual(set(), notifications.pending)
        self.assertEqual({}, notifications.subscribers)

    async def test_paged_cursor_does_not_claim_undelivered_suffix_is_a_gap(self):
        index = EventCursorIndex(2048, ({'sequence': value} for value in range(1, 601)))
        cursor = 0
        delivered = []
        while True:
            events, more = index.after(cursor)
            job = {'last_sequence': 600, 'generation': 'same'}
            if more:
                job['_replay_through_sequence'] = events[-1]['sequence']
            self.assertIsNone(replay_snapshot('job', job, events, cursor, 'protocol', 'same'))
            delivered.extend(event['sequence'] for event in events)
            cursor = events[-1]['sequence']
            if not more:
                break
        self.assertEqual(list(range(1, 601)), delivered)
        self.assertEqual(([], False), index.after(cursor))
        # Eviction still reports missing evidence and requires result reconciliation.
        small = EventCursorIndex(3, ({'sequence': value} for value in range(1, 8)))
        events, _ = small.after(0)
        self.assertTrue(replay_snapshot('job', {'last_sequence': 7}, events, 0, 'protocol')['replayGap'])
