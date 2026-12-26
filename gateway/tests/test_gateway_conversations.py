"""Behavioral regressions for durable browser, admission and detached execution."""
import asyncio
import copy
import contextvars
import hashlib
import importlib
import json
import os
import sqlite3
import threading
import time
import unittest
from contextlib import closing
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import httpx
from fastapi import FastAPI
from fastapi.testclient import TestClient

import test_gateway_v14_jobs as journal_fixtures
import test_gateway_v14_engineering as engineering_fixtures
from v14.conversations import Conversations, ConversationConflict, admission_context
from v14.job_catalog import catalog, install_routes
from v14.service import ServiceState
from v14.identity import Admission
from v14.config import Config
from v14.execution_binding import ExecutionBindingError


class ConversationJobStateTests(unittest.TestCase):
    def test_queue_monitor_requires_durable_jobs_and_joins_on_shutdown(self):
        async def scenario(enabled):
            state = ServiceState(1)
            started, stopped = asyncio.Event(), asyncio.Event()

            async def monitor(runtime):
                started.set()
                try:
                    await asyncio.Event().wait()
                finally:
                    stopped.set()

            runtime = SimpleNamespace(process_chat_payload=Mock(), start_gateway_background_services=Mock(),
                                      close_all_mcp_sessions=Mock(), startup_services_started=True)
            if enabled is not None:
                runtime.GATEWAY_DURABLE_JOBS = enabled
            if not enabled:
                runtime.gateway_conversations = Mock()
            state.install(runtime)
            with patch.object(state, '_monitor_queues', monitor):
                async with state.lifespan(runtime, 1)(None):
                    if enabled:
                        await asyncio.wait_for(started.wait(), 1)
                    else:
                        await asyncio.sleep(0)
                        runtime.gateway_conversations.pending_generation.assert_not_called()
                    self.assertEqual(bool(enabled), started.is_set())
            self.assertEqual(bool(enabled), stopped.is_set())
            runtime.close_all_mcp_sessions.assert_called_once()

        for enabled in (None, False, True):
            with self.subTest(enabled=enabled):
                asyncio.run(scenario(enabled))

    def test_saved_job_state_is_principal_scoped_and_distinguishes_terminal_work(self):
        with sqlite3.connect(':memory:') as db:
            db.row_factory = sqlite3.Row
            db.execute('CREATE TABLE gateway_jobs(job_id TEXT, status TEXT, public_json TEXT)')
            db.execute('CREATE TABLE engineering_jobs(id TEXT, state TEXT, principal TEXT)')
            db.execute('INSERT INTO gateway_jobs VALUES(?,?,?)', ('generation', 'completed', '{"principal_id":"owner"}'))
            db.execute('INSERT INTO engineering_jobs VALUES(?,?,?)', ('engineering', 'AWAITING_APPROVAL', 'owner'))
            generation = dict(active_job='generation', active_kind='generation', principal='owner')
            engineering = dict(active_job='engineering', active_kind='engineering', principal='owner')
            self.assertEqual('COMPLETED', Conversations.job_state(db, generation))
            self.assertEqual('AWAITING_APPROVAL', Conversations.job_state(db, engineering))
            self.assertIsNone(Conversations.job_state(db, dict(generation, principal='other')))
            self.assertIsNone(Conversations.job_state(db, dict(engineering, principal='other')))
            db.execute("UPDATE gateway_jobs SET status='running'")
            self.assertEqual('RUNNING', Conversations.job_state(db, generation))

    def test_active_conflict_actions_follow_owned_job_kind_and_state(self):
        with sqlite3.connect(':memory:') as db:
            db.row_factory = sqlite3.Row
            db.execute('CREATE TABLE gateway_jobs(job_id TEXT, status TEXT, public_json TEXT)')
            db.execute('CREATE TABLE engineering_jobs(id TEXT, state TEXT, principal TEXT)')
            public = {'principal_id': 'owner', 'pending_client_tool_call_ids': ['private-tool-call'], 'client_tool_handoff_sequence': 3}
            db.execute('INSERT INTO gateway_jobs VALUES(?,?,?)', ('generation', 'waiting_for_client_tool', json.dumps(public)))
            db.execute('INSERT INTO engineering_jobs VALUES(?,?,?)', ('engineering', 'READ', 'owner'))
            conversation = dict(id='owned-conversation', revision=7, active_job='generation', active_kind='generation', principal='owner')
            error = Conversations.active_conflict(db, conversation).error_payload()
            self.assertEqual('return_client_tool_results', error['recovery_action'])
            self.assertEqual('generation', error['active_job_id'])
            self.assertEqual('CONVERSATION_ACTIVE_JOB', error['active_job_provenance'])
            self.assertEqual('WAITING_FOR_CLIENT_TOOL', error['active_job_state'])
            self.assertEqual(1, error['pending_client_tool_count'])
            self.assertEqual('IDENTIFIED', error['pending_client_tool_state'])
            self.assertRegex(error['pending_client_tool_ids_hash'], r'^[a-f0-9]{64}$')
            self.assertEqual(3, error['client_tool_handoff_sequence'])
            self.assertEqual('NO', error['remote_acceptance'])
            self.assertNotIn('private-tool-call', json.dumps(error))
            self.assertNotIn('job_id', error)
            self.assertFalse(error['retryable_without_new_input'])
            db.execute("UPDATE gateway_jobs SET status='running'")
            self.assertEqual('wait_for_active_job', Conversations.active_conflict(db, conversation).error_payload()['recovery_action'])
            engineering = dict(conversation, active_job='engineering', active_kind='engineering')
            self.assertEqual('queue_instruction', Conversations.active_conflict(db, engineering).error_payload()['recovery_action'])
            for state in ('NEEDS_INPUT', 'MERGE_READY', 'CANCELLING'):
                db.execute('UPDATE engineering_jobs SET state=?', (state,))
                self.assertEqual('resolve_active_job', Conversations.active_conflict(db, engineering).error_payload()['recovery_action'])

    def test_pending_tool_evidence_distinguishes_missing_empty_and_invalid_identity(self):
        cases = [({}, 'MISSING', None), ({'pending_client_tool_call_ids': []}, 'EMPTY', 0)]
        for pending in (None, True, 'call', ['duplicate', 'duplicate'], [''], ['   '], ['secret\ncall'], ['secret\x7fcall'], ['x' * 257], ['call'] * 129, [{}]):
            cases.append(({'pending_client_tool_call_ids': pending}, 'INVALID', None))
        with sqlite3.connect(':memory:') as db:
            db.row_factory = sqlite3.Row
            db.execute('CREATE TABLE gateway_jobs(job_id TEXT, status TEXT, public_json TEXT)')
            conversation = dict(id='conversation', revision=8, active_job='job', active_kind='generation', principal='owner')
            for fields, state, count in cases:
                with self.subTest(state=state, fields=fields):
                    public = dict(fields, principal_id='owner')
                    db.execute('DELETE FROM gateway_jobs')
                    db.execute('INSERT INTO gateway_jobs VALUES(?,?,?)', ('job', 'waiting_for_client_tool', json.dumps(public)))
                    error = Conversations.active_conflict(db, conversation).error_payload()
                    self.assertEqual(state, error['pending_client_tool_state'])
                    self.assertEqual(count, error.get('pending_client_tool_count'))
                    self.assertNotIn('pending_client_tool_ids_hash', error)
                    self.assertNotIn('pending_client_tool_call_ids', error)
                    self.assertNotIn('client_tool_handoff_sequence', error)
                    self.assertNotIn('job_id', error)
                    self.assertFalse(error['retryable'])

    def test_pending_tool_fingerprint_is_order_independent_and_sequence_is_bounded(self):
        first = Conversations._client_tool_conflict_evidence({'pending_client_tool_call_ids': ['private-a', 'private-b'], 'client_tool_handoff_sequence': 1})
        reordered = Conversations._client_tool_conflict_evidence({'pending_client_tool_call_ids': ['private-b', 'private-a'], 'client_tool_handoff_sequence': 2})
        changed = Conversations._client_tool_conflict_evidence({'pending_client_tool_call_ids': ['private-c', 'private-b']})
        self.assertEqual(first['pending_client_tool_ids_hash'], reordered['pending_client_tool_ids_hash'])
        self.assertNotEqual(first['pending_client_tool_ids_hash'], changed['pending_client_tool_ids_hash'])
        self.assertEqual(2, reordered['client_tool_handoff_sequence'])
        self.assertNotIn('private', json.dumps(first))
        for sequence in (True, '1', 0, -1, 16_000_001):
            evidence = Conversations._client_tool_conflict_evidence({'pending_client_tool_call_ids': ['call'], 'client_tool_handoff_sequence': sequence})
            self.assertNotIn('client_tool_handoff_sequence', evidence)
        self.assertEqual({'pending_client_tool_state': 'UNAVAILABLE'}, Conversations._client_tool_conflict_evidence(None))

    def test_foreign_job_cannot_supply_client_tool_evidence(self):
        with sqlite3.connect(':memory:') as db:
            db.row_factory = sqlite3.Row
            db.execute('CREATE TABLE gateway_jobs(job_id TEXT, status TEXT, public_json TEXT)')
            public = {'principal_id': 'other-owner', 'pending_client_tool_call_ids': ['private-call'], 'client_tool_handoff_sequence': 4}
            db.execute('INSERT INTO gateway_jobs VALUES(?,?,?)', ('job', 'waiting_for_client_tool', json.dumps(public)))
            conversation = dict(id='conversation', revision=8, active_job='job', active_kind='generation', principal='owner')
            error = Conversations.active_conflict(db, conversation).error_payload()
            self.assertIsNone(error['active_job_state'])
            self.assertNotEqual('return_client_tool_results', error['recovery_action'])
            for key in ('pending_client_tool_count', 'pending_client_tool_ids_hash', 'client_tool_handoff_sequence'):
                self.assertNotIn(key, error)


class ConversationHTTPTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.gateway = importlib.import_module('gateway_v14')

    setUp = journal_fixtures.JournalTests.setUp
    client = journal_fixtures.JournalTests.client
    completion = journal_fixtures.JournalTests.completion

    @staticmethod
    def payload(command='turn-one', conversation='android-conversation', text='Inspect the repository', persistent=True):
        return {'model': 'local', 'stream': False,
                'gateway': {'client_conversation_id': conversation, 'command_id': command,
                            'profile_id': 'selected-profile', 'store_conversation': persistent},
                'messages': [{'role': 'user', 'content': text}]}

    def test_browser_retains_full_visible_turns_and_one_publication_per_command(self):
        payload = self.payload()
        payload['messages'] = [{'role': 'system', 'content': 'private control instruction'},
                               {'role': 'user', 'content': 'Earlier question'},
                               {'role': 'assistant', 'content': 'Earlier answer', 'reasoning_content': 'private reasoning'},
                               {'role': 'user', 'content': 'Current question'}]
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            first = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(200, first.status_code, first.text)
            conversation_id = first.headers['x-gateway-conversation-id']
            self.assertEqual('local:single-user', first.headers['x-gateway-principal-id'])
            receipt = client.get('/gateway/commands/turn-one').json()
            self.assertEqual(conversation_id, receipt['conversation_id'])
            replay = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(200, replay.status_code, replay.text)
            self.assertEqual(1, model.call_count)
            followup = self.payload('turn-two', text='The next question')
            second = client.post('/v1/chat/completions', json=followup)
            self.assertEqual(200, second.status_code, second.text)
            self.assertEqual(conversation_id, second.headers['x-gateway-conversation-id'])
            self.assertEqual(2, model.call_count)

            items = client.get('/gateway/conversations').json()['items']
            self.assertEqual([conversation_id], [item['conversation_id'] for item in items])
            self.assertEqual('selected-profile', items[0]['profile_id'])
            self.assertEqual('COMPLETED', items[0]['job_state'])
            self.assertIsNotNone(items[0]['active_job_id'])
            self.assertEqual('COMPLETED', client.get('/gateway/conversations/' + conversation_id).json()['job_state'])
            messages, cursor = [], None
            while True:
                page = client.get('/gateway/conversations/' + conversation_id + '/messages', params=dict(limit=2, **({'after_cursor': cursor} if cursor else {}))).json()
                messages.extend(page['messages'])
                if not page['has_more']:
                    break
                cursor = page['next_cursor']
            self.assertEqual(['Earlier question', 'Earlier answer', 'Current question', 'SQLite reply', 'The next question', 'SQLite reply'], [item['content'] for item in messages])
            self.assertEqual(6, len({item['message_id'] for item in messages}))
            serialized = json.dumps(messages)
            self.assertNotIn('private reasoning', serialized)
            self.assertNotIn('private control instruction', serialized)
            unchanged = client.get('/gateway/conversations/' + conversation_id + '/messages', params={'after_cursor': page['next_cursor']}).json()
            self.assertEqual([], unchanged['messages'])
            conflict = client.post('/v1/chat/completions', json=dict(payload, messages=[{'role': 'user', 'content': 'Changed same command'}]))
            self.assertEqual(409, conflict.status_code)
            self.assertEqual(2, model.call_count)

    def test_visible_primary_and_synthesis_retention_is_independent_of_tool_isolation(self):
        for role in ('primary', 'synthesis', 'follow_up_synthesis'):
            with self.subTest(role=role), self.client() as client:
                body = self.payload(command='isolated-' + role, conversation='isolated-chat-' + role)
                headers = {'X-Gateway-Request-Role': role, 'X-Gateway-Delegated-Worker': 'true',
                           'X-Gateway-Allow-Local-Tools': 'false'}
                with patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
                    response = client.post('/v1/chat/completions', json=body, headers=headers)
                self.assertEqual(200, response.status_code, response.text)
                self.assertEqual('true', response.headers['x-gateway-detach-safe'])
                conversation_id = response.headers['x-gateway-conversation-id']
                messages = client.get('/gateway/conversations/' + conversation_id + '/messages').json()['messages']
                self.assertEqual(['Inspect the repository', 'SQLite reply'], [message['content'] for message in messages])
                policy = model.call_args.args[0]['_gateway_performance']
                self.assertTrue(policy['delegated_worker'])
                self.assertFalse(policy['allow_gateway_local_tools'])
                with closing(sqlite3.connect(self.db)) as db:
                    admission = db.execute('SELECT dispatch_state FROM gateway_generation_admissions WHERE job_id=?',
                                           (response.headers['x-gateway-job-id'],)).fetchone()
                self.assertEqual(('finished',), admission)

    def test_temporary_chat_writes_no_conversation_prompt_result_or_events(self):
        payload = self.payload(persistent=False, text='Temporary private text')
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion):
            response = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(200, response.status_code, response.text)
            self.assertEqual('false', response.headers['x-gateway-detach-safe'])
            self.assertNotIn('x-gateway-conversation-id', response.headers)
            self.assertEqual([], client.get('/gateway/conversations').json()['items'])
            self.assertEqual([], client.get('/gateway/job-catalog').json()['items'])
            self.assertEqual(404, client.get('/gateway/commands/turn-one').status_code)
            with closing(sqlite3.connect(self.db)) as db:
                dump = '\n'.join(db.iterdump())
            self.assertNotIn('Temporary private text', dump)
            self.assertNotIn('SQLite reply', dump)

    def test_installation_identity_persists_without_reusing_process_epoch(self):
        with self.client() as client:
            saved = client.get('/gateway/conversations').json()['gateway_id']
        self.runtime.durable_job_initialized = False
        self.runtime.job_registry.clear()
        self.assertEqual(saved, Conversations(self.runtime).gateway_id())
        first, second = ServiceState(), ServiceState()
        self.assertNotEqual(first.instance_id, second.instance_id)

    def test_catalog_pages_are_scoped_bounded_and_keep_terminal_transcripts(self):
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            for index in range(3):
                value = self.payload('command-' + str(index), 'conversation-' + str(index), 'Question ' + str(index))
                self.assertEqual(200, client.post('/v1/chat/completions', json=value).status_code)
            first = client.get('/gateway/job-catalog?limit=2').json()
            self.assertEqual(3, first['counts']['recent'])
            self.assertTrue(first['has_more'])
            self.assertFalse(first['complete'])
            second = client.get('/gateway/job-catalog', params={'limit': 2, 'cursor': first['next_cursor']}).json()
            self.assertTrue(second['complete'])
            self.assertEqual(3, len({row['job_id'] for row in first['items'] + second['items']}))
            self.assertEqual(400, client.get('/gateway/job-catalog?limit=101').status_code)
            # A damaged snapshot owned by another principal must not break this phone's catalog.
            with closing(self.runtime._durable_connect()) as db, db:
                db.execute('INSERT INTO gateway_jobs(job_id,public_json,status,updated_at) VALUES(?,?,?,?)',
                           ('foreign-job', '{invalid-json', 'completed', time.time()))
            generation = client.get('/gateway/job-catalog', params={'kind': 'generation'})
            self.assertEqual(200, generation.status_code)
            self.assertEqual(3, len(generation.json()['items']))
            with patch.object(self.store, 'owned_job_ids', side_effect=AssertionError('unrelated generation read')):
                engineering = client.get('/gateway/job-catalog', params={'kind': 'engineering'})
                self.assertEqual(200, engineering.status_code)
                self.assertEqual([], engineering.json()['items'])
            # Reading both kinds of catalog never submits model work.
            self.assertEqual(3, model.call_count)
            with patch.object(self.runtime, 'DURABLE_JOB_RETENTION_SECONDS', -1):
                self.runtime.durable_cleanup_old_jobs()
            with closing(self.runtime._durable_connect()) as db:
                self.assertEqual([('foreign-job',)], [tuple(row) for row in db.execute('SELECT job_id FROM gateway_jobs')])
            self.assertEqual(3, len(client.get('/gateway/conversations').json()['items']))

    def test_active_registry_and_journal_entries_survive_terminal_cache_pressure(self):
        self.runtime.init_durable_job_store()
        soft, hard = threading.Event(), threading.Event()
        self.runtime.register_gateway_job('long-running', 'local', 'interactive', soft, hard)
        self.runtime.job_registry['long-running']['created_at'] = 1
        self.runtime.job_registry['long-running']['updated_at'] = 1
        self.runtime.durable_persist_job('long-running')
        for index in range(520):
            self.runtime.job_registry['done-' + str(index)] = {'job_id': 'done-' + str(index), 'status': 'completed', 'created_at': 2 + index, 'finished_at': time.time()}
        self.runtime.cleanup_job_registry()
        self.runtime.durable_cleanup_old_jobs()
        self.assertIn('long-running', self.runtime.job_registry)
        with closing(sqlite3.connect(self.db)) as db:
            self.assertIsNotNone(db.execute("SELECT job_id FROM gateway_jobs WHERE job_id='long-running'").fetchone())
        self.runtime.finish_gateway_job('long-running', 200, {'choices': [{'message': {'content': 'Retained final'}}]})
        self.runtime.finish_gateway_job('long-running', 500, None, error='late observer')
        with closing(sqlite3.connect(self.db)) as db:
            status, result = db.execute("SELECT status,result_json FROM gateway_jobs WHERE job_id='long-running'").fetchone()
        self.assertEqual('completed', status)
        self.assertIn('Retained final', result)

    def test_nonstream_observer_cancellation_does_not_own_final_commit(self):
        started, release = threading.Event(), threading.Event()
        async def run():
            loop = asyncio.get_running_loop()
            def completion(payload, cancel, progress, hard):
                started.set()
                # Admission performs real durable writes before creating this
                # worker. Cancel at model entry instead of timing those writes
                # with an unrelated executor-thread Event.wait deadline.
                loop.call_soon_threadsafe(request.cancel)
                self.assertTrue(release.wait(5))
                self.assertFalse(hard.is_set())
                return self.completion(payload, cancel, progress, hard)
            transport = httpx.ASGITransport(app=self.gateway.app, client=('127.0.0.1', 2222))
            with patch.object(self.runtime, 'process_chat_payload', side_effect=completion) as model:
                async with httpx.AsyncClient(transport=transport, base_url='http://127.0.0.1:8090') as client:
                    request = asyncio.create_task(client.post('/v1/chat/completions', json=self.payload()))
                    try:
                        with self.assertRaises(asyncio.CancelledError):
                            await request
                        self.assertTrue(started.is_set())
                    finally:
                        release.set()
                    worker = next(iter(self.runtime.singleflight_workers.values()))['task']
                    await asyncio.shield(worker)
                    result = await client.get('/gateway/commands/turn-one')
                    job_id = result.json()['job_id']
                    saved = await client.get('/gateway/jobs/' + job_id + '/result')
                    self.assertEqual('SQLite reply', saved.json()['result']['choices'][0]['message']['content'])
                    messages = (await client.get('/gateway/conversations/' + result.json()['conversation_id'] + '/messages')).json()['messages']
                    self.assertEqual(1, sum(message['role'] == 'assistant' and message['content'] == 'SQLite reply' for message in messages))
                    model.assert_called_once()
        with self.client():
            asyncio.run(run())

    def test_accepted_generation_waits_for_capacity_after_phone_disconnect(self):
        release, started, second_started = threading.Event(), threading.Event(), threading.Event()
        calls = []
        def model(payload, cancel, progress, hard):
            calls.append(payload['messages'][-1]['content'])
            if len(calls) == 1:
                started.set()
                self.assertTrue(release.wait(5))
            else:
                second_started.set()
            return self.completion(payload, cancel, progress, hard)
        async def run():
            transport = httpx.ASGITransport(app=self.gateway.app, client=('127.0.0.1', 2222))
            async with httpx.AsyncClient(transport=transport, base_url='http://127.0.0.1:8090') as client:
                first = asyncio.create_task(client.post('/v1/chat/completions', json=self.payload('first', 'one', 'First')))
                self.assertTrue(await asyncio.to_thread(started.wait, 5))
                second = asyncio.create_task(client.post('/v1/chat/completions', json=self.payload('second', 'two', 'Second')))
                receipt = None
                for _ in range(100):
                    response = await client.get('/gateway/commands/second')
                    if response.status_code == 200:
                        receipt = response.json()
                        break
                    await asyncio.sleep(.01)
                self.assertIsNotNone(receipt)
                rows = (await client.get('/gateway/job-catalog')).json()['items']
                queued = next(row for row in rows if row['job_id'] == receipt['job_id'])
                self.assertEqual('queued', queued['state'])
                self.assertIsNone(queued['started_at'])
                # The admission receipt may precede entry into the physical
                # worker queue; only that owner's observation grants a rank.
                for _ in range(100):
                    rows = (await client.get('/gateway/job-catalog')).json()['items']
                    queued = next(row for row in rows if row['job_id'] == receipt['job_id'])
                    if queued.get('queue_observation'):
                        break
                    await asyncio.sleep(.01)
                self.assertEqual(1, queued['queue_position'])
                self.assertEqual('generation_workers', queued['queue_observation']['scope'])
                self.assertEqual(capacity.instance_id, queued['queue_observation']['resource_id'])
                second.cancel()
                with self.assertRaises(asyncio.CancelledError):
                    await second
                self.assertFalse(second_started.is_set())
                release.set()
                await first
                self.assertTrue(await asyncio.to_thread(second_started.wait, 5))
                worker = self.runtime.singleflight_workers[receipt['job_id']]['task']
                await asyncio.shield(worker)
                saved = await client.get('/gateway/jobs/' + receipt['job_id'] + '/result')
                self.assertEqual(200, saved.status_code, saved.text)
                self.assertEqual('SQLite reply', saved.json()['result']['choices'][0]['message']['content'])
        original = self.runtime.process_chat_payload
        try:
            self.runtime.process_chat_payload = model
            capacity = ServiceState(max_workers=1)
            capacity.install(self.runtime)
            with patch.object(self.runtime, 'gateway_service', capacity), self.client():
                asyncio.run(run())
        finally:
            release.set()
            self.runtime.process_chat_payload = original
        self.assertEqual(['First', 'Second'], calls)

    def test_same_android_room_keeps_each_execution_profile_in_its_original_conversation(self):
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion):
            first = client.post('/v1/chat/completions', json=self.payload('one'))
            payload = self.payload('two')
            payload['gateway']['profile_id'] = 'another-profile'
            second = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(200, second.status_code, second.text)
            self.assertNotEqual(first.headers['x-gateway-conversation-id'], second.headers['x-gateway-conversation-id'])
            payload['gateway'].update(command_id='three', conversation_id=first.headers['x-gateway-conversation-id'])
            rejected = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(409, rejected.status_code, rejected.text)
            rows = client.get('/gateway/conversations').json()['items']
            self.assertEqual({'selected-profile', 'another-profile'}, {row['profile_id'] for row in rows})

    def test_admission_failure_rolls_back_command_and_transcript_together(self):
        with self.client() as client:
            with closing(sqlite3.connect(self.db)) as db, db:
                db.execute("CREATE TRIGGER reject_new_job BEFORE INSERT ON gateway_jobs BEGIN SELECT RAISE(ABORT,'disk failure'); END")
            with patch.object(self.runtime, 'process_chat_payload') as model:
                response = client.post('/v1/chat/completions', json=self.payload())
                self.assertEqual(503, response.status_code, response.text)
                model.assert_not_called()
            self.assertEqual(404, client.get('/gateway/commands/turn-one').status_code)
            self.assertEqual([], client.get('/gateway/conversations').json()['items'])
            with closing(sqlite3.connect(self.db)) as db:
                self.assertEqual(0, db.execute('SELECT COUNT(*) FROM gateway_messages').fetchone()[0])

    def test_failed_final_commit_never_publishes_a_completed_transcript(self):
        with self.client() as client:
            with closing(sqlite3.connect(self.db)) as db, db:
                db.execute("CREATE TRIGGER reject_final BEFORE UPDATE ON gateway_jobs WHEN NEW.status='completed' BEGIN SELECT RAISE(ABORT,'disk failure'); END")
            with patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion):
                response = client.post('/v1/chat/completions', json=self.payload())
                self.assertEqual(503, response.status_code, response.text)
            receipt = client.get('/gateway/commands/turn-one').json()
            page = client.get('/gateway/conversations/' + receipt['conversation_id'] + '/messages').json()
            assistant = next(row for row in page['messages'] if row['role'] == 'assistant')
            self.assertNotEqual('completed', assistant['status'])
            self.assertNotIn('SQLite reply', assistant['content'])

    def test_saved_browser_and_receipts_remain_readable_when_sqlite_rejects_writes(self):
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion):
            response = client.post('/v1/chat/completions', json=self.payload())
            self.assertEqual(200, response.status_code, response.text)
            conversation_id = response.headers['x-gateway-conversation-id']
            from v14.journal import read_connection
            original_connect, denied, read_connections = self.runtime._durable_connect, [], []
            reading = contextvars.ContextVar('retained_history_read_probe', default=False)
            def fence(db):
                belongs_to_read = reading.get()
                if belongs_to_read:
                    read_connections.append(True)
                def authorize(action, table, column, database, trigger):
                    if action in {sqlite3.SQLITE_INSERT, sqlite3.SQLITE_UPDATE, sqlite3.SQLITE_DELETE}:
                        # Supervisors legitimately try journal transactions while
                        # these reads run. Deny every write, but attribute the
                        # no-write assertion only to this caller's request context.
                        if belongs_to_read:
                            denied.append((action, table))
                        return sqlite3.SQLITE_DENY
                    return sqlite3.SQLITE_OK
                db.set_authorizer(authorize)
                return db
            def read_only_connect():
                return fence(original_connect())
            def read_only_snapshot(runtime):
                return fence(read_connection(runtime))
            with patch.object(self.runtime, '_durable_connect', side_effect=read_only_connect), patch('v14.journal.read_connection', side_effect=read_only_snapshot):
                background_errors = []
                def background_write():
                    try:
                        with closing(self.runtime._durable_connect()) as db, db:
                            db.execute('CREATE TABLE read_probe_must_not_exist (value TEXT)')
                    except sqlite3.DatabaseError as error:
                        background_errors.append(type(error))
                worker = threading.Thread(target=background_write)
                worker.start()
                worker.join(5)
                self.assertFalse(worker.is_alive())
                self.assertEqual([sqlite3.DatabaseError], background_errors)
                token = reading.set(True)
                try:
                    self.assertEqual(1, len(client.get('/gateway/conversations').json()['items']))
                    self.assertEqual(conversation_id, client.get('/gateway/conversations/' + conversation_id).json()['conversation_id'])
                    messages = client.get('/gateway/conversations/' + conversation_id + '/messages').json()['messages']
                    self.assertEqual('SQLite reply', messages[-1]['content'])
                    receipt = client.get('/gateway/commands/turn-one').json()
                    self.assertEqual(conversation_id, receipt['conversation_id'])
                    self.assertEqual(1, len(client.get('/gateway/job-catalog').json()['items']))
                    projection = self.runtime.gateway_conversations
                    self.assertEqual(receipt['gateway_id'], projection.gateway_id())
                    self.assertEqual([], projection.pending_generation())
                    self.assertFalse(projection.is_expired('local:single-user', 'generation', receipt['job_id']))
                finally:
                    reading.reset(token)
            self.assertGreaterEqual(len(read_connections), 8)
            self.assertEqual([], denied)

    def test_transcript_pages_budget_encoded_json_and_preserve_large_single_messages(self):
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion):
            response = client.post('/v1/chat/completions', json=self.payload())
            conversation_id = response.headers['x-gateway-conversation-id']
            contents = ['"\nπ' * 60000 for _ in range(6)] + ['"\n' * 600000]
            projection = self.runtime.gateway_conversations
            def publish(db):
                for index, content in enumerate(contents):
                    turn = 'large-' + str(index)
                    projection.message(db, conversation_id, turn, 'assistant', content, 'completed', turn + ':assistant')
            projection.tx(publish)
            received, cursor, pages = {}, None, 0
            while True:
                page = client.get('/gateway/conversations/' + conversation_id + '/messages', params={'after_cursor': cursor} if cursor else {})
                self.assertEqual(200, page.status_code, page.text[:200])
                value = page.json()
                self.assertLessEqual(len(page.content), 1_900_000)
                for item in value['messages']:
                    parts = received.setdefault(item['logical_message_id'], [])
                    self.assertEqual(len(parts), item['part_index'])
                    self.assertLessEqual(len(item['content'].encode('utf-8')), 256 * 1024)
                    parts.append(item)
                pages += 1
                self.assertLess(pages, 10)
                if not value['has_more']:
                    break
                cursor = value['next_cursor']
            self.assertGreater(pages, 2)
            restored = []
            for parts in received.values():
                content = ''.join(part['content'] for part in parts)
                self.assertEqual({len(parts)}, {part['part_count'] for part in parts})
                self.assertEqual({hashlib.sha256(content.encode('utf-8')).hexdigest()}, {part['content_sha256'] for part in parts})
                restored.append(content)
            self.assertEqual(['Inspect the repository', 'SQLite reply'] + contents, restored)

    def defer_generation(self, client, command, headers):
        body = self.payload(command, command)
        body['_gateway_performance'] = {'request_role': 'primary', 'allow_gateway_local_tools': True}
        with patch.object(self.runtime, 'process_chat_payload', return_value=(503, {
                '_gateway_deferred': True, 'error': {'code': 'gateway_restarting', 'message': 'Restarting'}})) as live:
            response = client.post('/v1/chat/completions', json=body, headers=headers)
            self.assertEqual(503, response.status_code, response.text)
            return response.headers['x-gateway-job-id'], live.call_args.args[0]

    def recover_deferred(self):
        self.runtime.job_registry.clear()
        self.runtime.singleflight_workers.clear()
        self.runtime.durable_job_initialized = False
        self.runtime.init_durable_job_store()
        self.runtime.gateway_draining = self.gateway.service.draining = False
        async def recover():
            restarted = ServiceState(1)
            await restarted.recover_queued(self.runtime)
            await asyncio.gather(*list(restarted.recovery_tasks))
        asyncio.run(recover())

    def test_restart_preserves_authenticated_local_only_and_client_owned_dispatch_policy(self):
        from v14.execution_telemetry import before_dispatch, observe, strict_http_session
        from v14.conversations import GenerationCheckpointChanged, generation_route
        headers = {'X-Gateway-Request-Role': 'github-final-explanation', 'X-Gateway-Delegated-Worker': 'true',
                   'X-Gateway-Allow-Local-Tools': 'false', 'X-Nexus-Execution-ID': 'a' * 32, 'X-Nexus-Local-Only': '1'}
        with self.client() as client:
            job_id, live = self.defer_generation(client, 'strict-deferred', headers)
        row = self.runtime.gateway_conversations.pending_generation(job_id)
        queued = json.loads(row['payload_json'])
        self.assertEqual(live['_gateway_performance'], queued['_gateway_performance'])
        self.assertTrue(queued['_gateway_local_only'])
        self.assertEqual('a' * 32, queued['_gateway_observation_id'])
        with self.assertRaises(GenerationCheckpointChanged):
            generation_route(row, dict(live, _gateway_performance={'allow_gateway_local_tools': True}))
        def delegate(incoming, policy, progress, cancel, hard):
            self.assertEqual('github-final-explanation', policy['request_role'])
            self.assertTrue(policy['delegated_worker'])
            self.assertTrue(policy['github_client_owned'])
            self.assertFalse(policy['allow_gateway_local_tools'])
            self.assertEqual(job_id, policy['affinity_key'])
            before_dispatch(strict_http_session().root + '/v1/chat/completions', incoming)
            observe({'model': 'local'}, final=True)
            return self.completion(incoming, cancel, progress, hard)
        with patch.object(self.runtime, '_v12_delegate_model_round', side_effect=delegate) as selected, \
                patch('v14.execution_telemetry._strict_weights') as weights:
            self.recover_deferred()
            selected.assert_called_once()
            weights.assert_called_once()
        self.assertEqual('completed', self.runtime.job_registry[job_id]['status'])

    def test_restart_legacy_only_restores_policy_proved_by_the_original_admission_digest(self):
        from v14.conversations import generation_binding, generation_route
        journal = self.runtime.gateway_conversations
        with self.client() as client:
            ordinary, live = self.defer_generation(client, 'legacy-ordinary', {})
            delegated, _ = self.defer_generation(client, 'legacy-isolated', {'X-Gateway-Request-Role': 'retrieval-review',
                'X-Gateway-Delegated-Worker': 'true', 'X-Gateway-Allow-Local-Tools': 'false'})
            damaged, _ = self.defer_generation(client, 'legacy-malformed', {})
        for job_id in (ordinary, delegated, damaged):
            row = journal.pending_generation(job_id)
            payload = json.loads(row['payload_json'])
            payload['_gateway_performance'] = {'allow_gateway_local_tools': True}
            for invalid in (dict(payload, gateway='damaged'), dict(payload, _gateway_local_only=True),
                            dict(payload, _gateway_observation_id='', _gateway_local_only=True), payload):
                self.assertFalse(journal.restore_generation_policy(row, invalid, None))
            if job_id == damaged:
                payload['gateway'] = 'damaged'
            raw = json.dumps(payload)
            guard = generation_binding(generation_route(row), job_id, row['principal'], row['deadline'], raw,
                                       version='gateway.generation.v1')
            journal.tx(lambda db: db.execute('UPDATE gateway_generation_admissions SET payload_json=?,binding_fingerprint=? WHERE job_id=?',
                                             (raw, guard, job_id)))
        original = self.runtime.process_chat_payload
        try:
            self.runtime.process_chat_payload = model = Mock(side_effect=self.completion)
            ServiceState(1).install(self.runtime)
            self.recover_deferred()
            model.assert_called_once()
            self.assertEqual(live['_gateway_performance'], model.call_args.args[0]['_gateway_performance'])
        finally:
            self.runtime.process_chat_payload = original
        self.assertEqual('completed', self.runtime.job_registry[ordinary]['status'])
        for job_id in (delegated, damaged):
            self.assertEqual(409, self.runtime.job_registry[job_id]['status_code'])
            self.assertEqual('queued_execution_policy_unavailable', self.runtime.job_registry[job_id]['_result']['error']['code'])

    def test_restart_dispatches_only_proved_undispatched_queue_records(self):
        self.runtime.init_durable_job_store()
        for name, dispatched in (('retained-queued', False), ('possibly-dispatched', True)):
            payload = self.payload(name, name)
            marker = admission_context.set({'principal': 'local:single-user', 'command_id': name, 'payload': payload})
            try:
                self.runtime.register_gateway_job(name, 'local', 'interactive', threading.Event(), threading.Event(), task_text='Inspect the repository')
                self.store.claim(name, 'local:single-user')
                if dispatched:
                    job = self.runtime.job_registry[name]
                    job.update(status='running', started_at=time.time(), _claim_dispatch=True)
                    self.runtime.durable_persist_job(name)
            finally:
                admission_context.reset(marker)
        self.runtime.job_registry.clear()
        self.runtime.singleflight_workers.clear()
        self.runtime.durable_job_initialized = False
        self.runtime.init_durable_job_store()
        self.assertEqual('queued', self.runtime.job_registry['retained-queued']['status'])
        self.assertEqual('failed', self.runtime.job_registry['possibly-dispatched']['status'])
        calls = []
        def model(payload, cancel, progress, hard):
            calls.append(payload['_gateway_job_id'])
            return self.completion(payload, cancel, progress, hard)
        original = self.runtime.process_chat_payload
        async def recover():
            capacity = ServiceState(1)
            capacity.install(self.runtime)
            await capacity.recover_queued(self.runtime)
            await asyncio.gather(*list(capacity.recovery_tasks))
            await capacity.recover_queued(self.runtime)
            self.assertFalse(capacity.recovery_tasks)
        try:
            self.runtime.process_chat_payload = model
            asyncio.run(recover())
        finally:
            self.runtime.process_chat_payload = original
        self.assertEqual(['retained-queued'], calls)
        receipt = self.runtime.gateway_conversations.command('local:single-user', 'possibly-dispatched')
        assistant = self.runtime.gateway_conversations.messages('local:single-user', receipt['conversation_id'])['messages'][-1]
        self.assertEqual('failed', assistant['status'])

    def register_pending_generation(self, job_id):
        self.runtime.init_durable_job_store()
        payload = self.payload(job_id, job_id)
        marker = admission_context.set({'principal': 'local:single-user', 'command_id': job_id,
                                        'payload': payload, 'retention': 'full'})
        try:
            self.runtime.register_gateway_job(job_id, 'local', 'interactive', threading.Event(), threading.Event(), task_text='Inspect')
            self.store.claim(job_id, 'local:single-user')
        finally:
            admission_context.reset(marker)
        return payload

    def test_live_queue_monitor_recovers_an_orphan_once_without_restarting_the_gateway(self):
        service = ServiceState(1)
        entered, release = threading.Event(), threading.Event()

        def complete(*args):
            entered.set()
            self.assertTrue(release.wait(5))
            return self.completion(*args)

        async def scenario():
            async with service.lifespan(self.runtime, 2)(None):
                # Simulate losing the submitting observer after durable admission,
                # before its worker is registered with the single-flight owner.
                payload = self.register_pending_generation('lost-worker')
                current = self.runtime.job_registry['lost-worker']
                original = current['_hard_cancel_event']
                try:
                    self.assertTrue(await asyncio.to_thread(entered.wait, 3))
                    await service.recover_queued(self.runtime, monitor=True)
                    self.assertEqual(1, len(service.recovery_tasks))
                    self.assertEqual(1, service.snapshot()['orphanedWorkersRescheduled'])
                    # A late caller still holds its original cancellation signal.
                    # It must neither generate again nor finish the recovered job.
                    code, result = self.runtime.process_chat_payload(
                        dict(payload, _gateway_job_id='lost-worker'), threading.Event(), None, original)
                    self.assertEqual('queued_worker_replaced', result['error']['code'])
                    self.runtime.finish_gateway_job('lost-worker', code, result, expected_generation=current['generation'])
                    self.assertEqual('running', current['status'])
                finally:
                    release.set()
                await asyncio.gather(*list(service.recovery_tasks))
                self.assertEqual('completed', self.runtime.job_registry['lost-worker']['status'])
                self.assertEqual('finished', self.runtime.gateway_conversations.pending_generation('lost-worker')['dispatch_state'])

        with patch.object(self.runtime, 'process_chat_payload', side_effect=complete) as model, \
                patch.object(service, 'QUEUE_MONITOR_INTERVAL', .02), patch.object(service, 'ORPHAN_GRACE', 0):
            service.install(self.runtime)
            asyncio.run(scenario())
            self.assertEqual(1, model.call_count)

    def test_live_monitor_fences_active_cancelled_unowned_and_unconfirmed_jobs(self):
        service = ServiceState(1)
        service.ORPHAN_GRACE = 0
        for name in ('live', 'uncertain', 'cancelled', 'wrong-owner', 'unconfirmed', 'new-request', 'stale', 'physical'):
            self.register_pending_generation(name)
        self.runtime.singleflight_workers['live'] = {'task': object()}
        self.runtime.singleflight_workers['uncertain'] = {'persistence_error': OSError()}
        self.runtime.cancel_gateway_job('cancelled')
        self.runtime.gateway_conversations.tx(lambda db: db.execute(
            "UPDATE gateway_generation_admissions SET dispatch_state='dispatched' WHERE job_id='unconfirmed'"))
        self.runtime.job_registry['new-request']['queued_at'] = time.time() + 100
        self.runtime.job_registry['stale']['generation'] = 'replacement'
        physical = self.runtime.job_registry['physical']
        physical['_queue_worker_entered'] = physical['_hard_cancel_event']
        owns = self.store.owns
        async def scenario():
            await service.recover_queued(self.runtime, monitor=True)
            self.assertFalse(service.recovery_tasks)

        with patch.object(self.store, 'owns', side_effect=lambda key, owner: key != 'wrong-owner' and owns(key, owner)), \
                patch.object(self.runtime, 'process_chat_payload') as model:
            service.install(self.runtime)
            asyncio.run(scenario())
            model.assert_not_called()
        self.assertEqual('cancelled', self.runtime.job_registry['cancelled']['status'])
        self.assertEqual('dispatched', self.runtime.gateway_conversations.pending_generation('unconfirmed')['dispatch_state'])

    def test_monitor_replaces_startup_observer_only_after_proof_of_abandonment_before_submission(self):
        service = ServiceState(1)
        service.ORPHAN_GRACE = 0
        self.register_pending_generation('before-submission')
        async def scenario():
            await service.recover_queued(self.runtime)
            observer = next(iter(service.recovery_tasks))
            observer.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await observer
            await asyncio.sleep(0)
            self.assertFalse(service.physical_calls)
            self.assertEqual('queued', self.runtime.job_registry['before-submission']['status'])
            await service.recover_queued(self.runtime, monitor=True)
            await asyncio.gather(*list(service.recovery_tasks))
            self.assertEqual('completed', self.runtime.job_registry['before-submission']['status'])
            self.assertEqual(1, service.snapshot()['orphanedWorkersRescheduled'])

        with patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            service.install(self.runtime)
            asyncio.run(scenario())
            self.assertEqual(1, model.call_count)

    def test_monitor_expires_only_undispatched_generation_even_when_recovery_lane_is_full(self):
        service = ServiceState(1)
        self.register_pending_generation('waiting')
        self.register_pending_generation('already-claimed')
        self.runtime.gateway_conversations.tx(lambda db: db.execute(
            "UPDATE gateway_generation_admissions SET dispatch_state='dispatched' WHERE job_id='already-claimed'"))
        hard = self.runtime.job_registry['waiting']['_hard_cancel_event']
        async def scenario():
            entered, release = threading.Event(), threading.Event()
            def block():
                entered.set()
                release.wait(5)
            busy = asyncio.create_task(service.recovery_lane.call(block))
            try:
                self.assertTrue(await asyncio.to_thread(entered.wait, 2))
                with patch('v14.service.time.time', return_value=time.time() + 1000):
                    await asyncio.wait_for(service.recover_queued(self.runtime, monitor=True), 1)
                    self.assertTrue(hard.is_set())
                    self.assertEqual('failed', self.runtime.job_registry['waiting']['status'])
                    self.assertEqual('queue_deadline_exceeded', self.runtime.job_registry['waiting']['_result']['error']['code'])
                    self.assertEqual('finished', self.runtime.gateway_conversations.pending_generation('waiting')['dispatch_state'])
                    self.assertEqual(1, service.snapshot()['undispatchedJobsExpired'])
                    self.assertEqual('queued', self.runtime.job_registry['already-claimed']['status'])
                    self.assertFalse(service.recovery_tasks)
            finally:
                release.set()
                await busy
        with patch.object(self.runtime, 'process_chat_payload') as model:
            service.install(self.runtime)
            asyncio.run(scenario())
            model.assert_not_called()

    def test_desktop_resume_wakes_queued_generations_once_and_result_polling_finishes(self):
        from v14.maintenance import install_maintenance
        job_id = 'desktop-queued'
        self.register_pending_generation(job_id)
        generation = self.runtime.job_registry[job_id]['generation']
        self.runtime.job_registry.clear()
        self.runtime.durable_job_initialized = False
        service = ServiceState(1)
        app = FastAPI(lifespan=service.lifespan(self.runtime, 2))
        install_maintenance(app, self.runtime, service, self.gateway.engineering)
        app.router.routes.extend(self.runtime.app.router.routes)
        app.add_middleware(Admission, config=Config(mode='loopback', host='127.0.0.1',
                           allowed_hosts=('testserver',), allowed_origins=(), management_token='fixture-control'))
        endpoint = '/gateway/jobs/' + job_id + '/result'
        entered, release = threading.Event(), threading.Event()

        def complete(*args):
            entered.set()
            if not release.wait(5):
                raise AssertionError('The test did not release the model')
            return self.completion(*args)

        with patch.dict(os.environ, GATEWAY_START_QUIESCED='1'), \
                patch.object(self.runtime, 'process_chat_payload', side_effect=complete) as model:
            service.install(self.runtime)
            with TestClient(app, client=('127.0.0.1', 2222)) as client:
                def resume():
                    response = client.post('/gateway/admin/maintenance', json={'action': 'resume'},
                                           headers={'X-Gateway-Management': 'fixture-control'})
                    self.assertEqual(200, response.status_code, response.text)

                before = client.get(endpoint)
                self.assertEqual(202, before.status_code, before.text)
                self.assertEqual('queued', before.json()['status'])
                self.assertEqual('2', before.headers['Retry-After'])
                model.assert_not_called()
                try:
                    resume()
                    self.assertTrue(entered.wait(3), 'A quiesced desktop restart stranded a saved job')
                    resume()  # A lost supervisor response must not launch a second worker.
                    running = client.get(endpoint)
                    self.assertEqual(202, running.status_code, running.text)
                    self.assertEqual('running', running.json()['status'])
                finally:
                    release.set()
                deadline = time.monotonic() + 3
                while (result := client.get(endpoint)).status_code == 202 and time.monotonic() < deadline:
                    time.sleep(.01)
                self.assertEqual(200, result.status_code, result.text)
                self.assertTrue(result.json()['terminal'])
                self.assertEqual('completed', result.json()['status'])
                self.assertEqual('SQLite reply', result.json()['content'])
                self.assertEqual(generation, result.json()['job']['generation'])
                resume()
                self.assertEqual('finished', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])
                model.assert_called_once()

    def test_quiesced_shutdown_and_stale_resume_preserve_undispatched_work(self):
        job_id = 'retire-before-resume'
        self.register_pending_generation(job_id)
        service = ServiceState(1)

        async def retire():
            async with service.lifespan(self.runtime, 1)(None):
                self.assertTrue(service.draining)
                self.assertIn(job_id, service.recovering_jobs)
                self.assertTrue(service.recovery_lane.idle())
                service.begin_drain()
                self.assertFalse(service.resume_admission(self.runtime))
            await asyncio.gather(*service.recovery_tasks)
            self.assertFalse(service.physical_calls)
            self.assertFalse(service.recovering_jobs)

        with patch.dict(os.environ, GATEWAY_START_QUIESCED='1'), \
                patch.object(self.runtime, 'process_chat_payload') as model:
            service.install(self.runtime)
            asyncio.run(retire())
            model.assert_not_called()
        self.assertEqual('queued', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])

    def test_resume_expires_overdue_work_and_skips_cancelled_jobs_before_next_chat(self):
        with patch('time.time', return_value=time.time() - 901):
            self.register_pending_generation('overdue')
        self.register_pending_generation('cancelled')
        self.register_pending_generation('ready')
        service = ServiceState(1)

        async def resume():
            async with service.lifespan(self.runtime, 2)(None):
                self.assertEqual({'overdue', 'cancelled', 'ready'}, service.recovering_jobs)
                self.assertTrue(self.runtime.cancel_gateway_job('cancelled')['canceled'])
                self.assertTrue(service.resume_admission(self.runtime))
                self.assertTrue(service.resume_admission(self.runtime))
                await asyncio.wait_for(asyncio.gather(*service.recovery_tasks), 5)

        with patch.dict(os.environ, GATEWAY_START_QUIESCED='1'), \
                patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            service.install(self.runtime)
            asyncio.run(resume())
            model.assert_called_once()
            self.assertEqual('ready', model.call_args.args[0]['_gateway_job_id'])
        self.assertEqual(504, self.runtime.job_registry['overdue']['status_code'])
        self.assertEqual('cancelled', self.runtime.job_registry['cancelled']['status'])
        self.assertEqual('completed', self.runtime.job_registry['ready']['status'])
        self.assertEqual([], self.runtime.gateway_conversations.pending_generation())

    def test_generation_contract_rejects_changed_client_input_before_preparation(self):
        job_id = 'changed-client'
        payload = self.register_pending_generation(job_id)
        payload['_gateway_job_id'] = job_id
        payload['messages'][0]['content'] = 'private altered message'
        with patch.object(self.runtime, 'process_chat_payload') as model, \
                patch('v14.queued_model_readiness.await_queued_model') as readiness:
            ServiceState(1).install(self.runtime)
            code, result = self.runtime.process_chat_payload(payload, threading.Event(), None, threading.Event())
            self.assertEqual(409, code)
            self.assertEqual('queued_task_changed', result['error']['code'])
            self.assertNotIn('private altered message', json.dumps(result))
            readiness.assert_not_called()
            model.assert_not_called()

    def test_generation_contract_guards_dispatch_during_preparation(self):
        job_id = 'changed-during-preparation'
        payload = self.register_pending_generation(job_id)
        payload['_gateway_job_id'] = job_id
        journal = self.runtime.gateway_conversations
        def change_deadline(*args, **kwargs):
            journal.tx(lambda db: db.execute('UPDATE gateway_generation_admissions SET deadline=deadline+1 WHERE job_id=?', (job_id,)))
        with patch.object(self.runtime, 'process_chat_payload') as model, \
                patch('v14.queued_model_readiness.await_queued_model', side_effect=change_deadline):
            ServiceState(1).install(self.runtime)
            code, result = self.runtime.process_chat_payload(payload, threading.Event(), None, threading.Event())
            self.assertEqual(409, code)
            self.assertEqual('queued_task_changed', result['error']['code'])
            self.assertEqual('queued', journal.pending_generation(job_id)['dispatch_state'])
            self.assertEqual('queued', self.runtime.job_registry[job_id]['status'])
            model.assert_not_called()

    def test_changed_or_damaged_saved_payload_does_not_prevent_independent_chat_recovery(self):
        journal = self.runtime.gateway_conversations
        for name in ('changed', 'damaged', 'intact'):
            self.register_pending_generation(name)
        journal.tx(lambda db: db.execute("UPDATE gateway_generation_admissions SET payload_json='{}' WHERE job_id='changed'"))
        journal.tx(lambda db: db.execute("UPDATE gateway_generation_admissions SET payload_json='{' WHERE job_id='damaged'"))
        async def recover():
            service = ServiceState(1)
            service.install(self.runtime)
            await service.recover_queued(self.runtime)
            await asyncio.gather(*list(service.recovery_tasks))
        with patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            asyncio.run(recover())
            self.assertEqual(1, model.call_count)
            self.assertEqual('intact', model.call_args.args[0]['_gateway_job_id'])
            for name in ('changed', 'damaged'):
                self.assertEqual(409, self.runtime.job_registry[name]['status_code'])
            self.assertEqual(200, self.runtime.job_registry['intact']['status_code'])

    def test_shutdown_during_model_preparation_retains_the_admission_for_one_restart(self):
        job_id = 'queued-restart-loading'
        payload = self.register_pending_generation(job_id)
        payload['_gateway_job_id'] = job_id
        job = self.runtime.job_registry[job_id]
        preparation = Mock()
        preparation.capabilities.selected_model.return_value = {'modelState': 'UNLOADED'}
        capacity = ServiceState(1)
        principal = SimpleNamespace(id='local:single-user', local_admin=True, scopes={'jobs'})
        def public_row():
            page = catalog(self.runtime.gateway_conversations, self.gateway.engineering, principal, self.store, kind='generation')
            return page['items'][0]
        def interrupted(*args, **kwargs):
            row = public_row()
            self.assertEqual('model_preparation', row['queue_reason'])
            self.assertEqual('preparing_model', row['phase'])
            self.assertIsNone(row['queue_position'])
            capacity.begin_drain()
            return {'state': 'WAITING_FOR_MODEL'}
        preparation.prepare.side_effect = interrupted
        with patch.object(self.runtime, 'process_chat_payload') as model, patch.object(self.runtime, 'gateway_service', capacity), \
                patch.object(self.runtime, 'gateway_model_preparation', preparation):
            capacity.install(self.runtime)
            code, result = self.runtime.process_chat_payload(payload, job['_cancel_event'], lambda event: None, job['_hard_cancel_event'])
            self.runtime.finish_gateway_job(job_id, code, result, expected_generation=job['generation'])
            self.assertTrue(result['_gateway_deferred'])
            self.assertEqual('queued', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])
            self.assertNotEqual('model_preparation', public_row()['queue_reason'])
            self.assertFalse(capacity.preparing_models)
            model.assert_not_called()

        self.runtime.job_registry.clear()
        self.runtime.singleflight_workers.clear()
        self.runtime.durable_job_initialized = False
        self.runtime.init_durable_job_store()
        restarted = ServiceState(1)
        async def recover():
            await restarted.recover_queued(self.runtime)
            await asyncio.gather(*list(restarted.recovery_tasks))
            await restarted.recover_queued(self.runtime)
        preparation.capabilities.selected_model.return_value = {'modelState': 'LOADED', 'limitsVerified': True}
        with patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model, \
                patch.object(self.runtime, 'gateway_model_preparation', preparation):
            restarted.install(self.runtime)
            asyncio.run(recover())
            model.assert_called_once()
        self.assertEqual('finished', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])
        self.assertEqual('completed', self.runtime.job_registry[job_id]['status'])

    def test_preparation_time_is_debited_before_the_inference_timer_starts(self):
        for seconds, status in ((30, 200), (2000, 504)):
            job_id = 'loading-budget-' + str(seconds)
            payload = self.register_pending_generation(job_id)
            payload['_gateway_job_id'] = job_id
            job = self.runtime.job_registry[job_id]
            budget = self.runtime.gateway_conversations.pending_generation(job_id)['deadline'] - time.time()
            clock = [time.monotonic()]
            def delayed(*args, **kwargs):
                clock[0] += seconds
            with patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model, \
                    patch('v14.queued_model_readiness.await_queued_model', side_effect=delayed), \
                    patch('v14.service.time.monotonic', side_effect=lambda: clock[0]), \
                    patch('v14.service.threading.Timer') as timer:
                capacity = ServiceState(1)
                capacity.install(self.runtime)
                code, result = self.runtime.process_chat_payload(payload, job['_cancel_event'], lambda event: None, job['_hard_cancel_event'])
                self.assertEqual(status, code, result)
                if status == 200:
                    self.assertAlmostEqual(budget - seconds, timer.call_args.args[0], delta=2)
                    model.assert_called_once()
                else:
                    model.assert_not_called()
                    timer.assert_not_called()
                    self.assertEqual('queued', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])
                self.assertFalse(capacity.workers)

    def test_queued_stop_commits_before_acknowledgment_and_never_runs_after_restart(self):
        job_id = 'queued-stop-before-restart'
        self.register_pending_generation(job_id)
        generation = self.runtime.job_registry[job_id]['generation']
        async def run():
            transport = httpx.ASGITransport(app=self.gateway.app, client=('127.0.0.1', 2222))
            async with httpx.AsyncClient(transport=transport, base_url='http://127.0.0.1:8090') as client:
                stopped = await client.post('/gateway/jobs/' + job_id + '/cancel')
                self.assertEqual(200, stopped.status_code, stopped.text)
                self.assertTrue(stopped.json()['canceled'])
                self.assertFalse(stopped.json()['cancellationRequested'])
                self.assertEqual('confirmed', stopped.json()['cancellationOutcome'])
                admission = self.runtime.gateway_conversations.pending_generation(job_id)
                self.assertEqual('finished', admission['dispatch_state'])
                self.assertIsNone(admission['payload_json'])
                self.runtime.job_registry.clear()
                self.runtime.singleflight_workers.clear()
                self.runtime.durable_job_initialized = False
                self.runtime.init_durable_job_store()
                capacity = ServiceState(1)
                capacity.install(self.runtime)
                await capacity.recover_queued(self.runtime)
                self.assertFalse(capacity.recovery_tasks)
                self.assertEqual('cancelled', self.runtime.job_registry[job_id]['status'])
                self.assertEqual(generation, self.runtime.job_registry[job_id]['generation'])
                receipt = (await client.get('/gateway/commands/' + job_id)).json()
                self.assertEqual(job_id, receipt['job_id'])
                page = (await client.get('/gateway/conversations/' + receipt['conversation_id'] + '/messages')).json()
                assistant = next(item for item in page['messages'] if item['role'] == 'assistant')
                self.assertEqual('cancelled', assistant['status'])
                repeated = await client.post('/gateway/jobs/' + job_id + '/cancel')
                self.assertEqual('confirmed', repeated.json()['cancellationOutcome'])
        with patch.object(self.runtime, 'process_chat_payload') as model:
            asyncio.run(run())
            model.assert_not_called()

    def test_queued_stop_fences_worker_between_capacity_reservation_and_dispatch(self):
        job_id = 'queued-stop-at-dispatch'
        payload = self.register_pending_generation(job_id)
        payload['_gateway_job_id'] = job_id
        job = self.runtime.job_registry[job_id]
        receipts = []
        with patch.object(self.runtime, 'process_chat_payload') as model:
            capacity = ServiceState(1)
            def stop_before_claim(principal):
                receipts.append(self.runtime.cancel_gateway_job(job_id))
                return True
            capacity.authorized = stop_before_claim
            capacity.install(self.runtime)
            code, result = self.runtime.process_chat_payload(payload, job['_cancel_event'], lambda event: None, job['_hard_cancel_event'])
            self.assertEqual(499, code, result)
            model.assert_not_called()
        self.assertEqual('confirmed', receipts[0]['cancellationOutcome'])
        self.assertEqual('cancelled', self.runtime.job_registry[job_id]['status'])
        self.assertEqual('finished', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])
        self.assertEqual({}, capacity.workers)

    def test_stop_after_durable_dispatch_retains_intent_without_claiming_confirmation(self):
        started, release = threading.Event(), threading.Event()
        calls = []
        def model(*args):
            calls.append(args[0]['_gateway_job_id'])
            started.set()
            self.assertTrue(release.wait(5))
            return self.completion(*args)
        async def run():
            transport = httpx.ASGITransport(app=self.gateway.app, client=('127.0.0.1', 2222))
            async with httpx.AsyncClient(transport=transport, base_url='http://127.0.0.1:8090') as client:
                request = asyncio.create_task(client.post('/v1/chat/completions', json=self.payload('dispatched-stop', 'dispatched-stop')))
                try:
                    self.assertTrue(await asyncio.to_thread(started.wait, 5))
                    receipt = (await client.get('/gateway/commands/dispatched-stop')).json()
                    job_id = receipt['job_id']
                    self.assertEqual('dispatched', self.runtime.gateway_conversations.pending_generation(job_id)['dispatch_state'])
                    stopped = await client.post('/gateway/jobs/' + job_id + '/cancel')
                    self.assertEqual(200, stopped.status_code, stopped.text)
                    self.assertFalse(stopped.json()['canceled'])
                    self.assertTrue(stopped.json()['cancellationRequested'])
                    self.assertEqual('requested', stopped.json()['cancellationOutcome'])
                    with closing(sqlite3.connect(self.db)) as db:
                        saved = json.loads(db.execute('SELECT public_json FROM gateway_jobs WHERE job_id=?', (job_id,)).fetchone()[0])
                    self.assertTrue(saved['cancellation_requested'])
                    self.assertEqual('running', saved['status'])
                finally:
                    release.set()
                    response = await request
                self.assertEqual(200, response.status_code, response.text)
                self.assertEqual([job_id], calls)
        try:
            with patch.object(self.runtime, 'process_chat_payload', side_effect=model):
                ServiceState(1).install(self.runtime)
                asyncio.run(run())
        finally:
            release.set()

    def test_queued_generation_rechecks_revoked_authority_before_first_dispatch(self):
        self.runtime.init_durable_job_store()
        payload = self.payload()
        payload['_gateway_job_id'] = 'revoked-queue'
        marker = admission_context.set({'principal': 'local:single-user', 'command_id': 'turn-one', 'payload': payload})
        try:
            self.runtime.register_gateway_job('revoked-queue', 'local', 'interactive', threading.Event(), threading.Event(), task_text='Inspect')
        finally:
            admission_context.reset(marker)
        original = self.runtime.process_chat_payload
        calls = []
        try:
            self.runtime.process_chat_payload = lambda *args: calls.append(args)
            capacity = ServiceState(1)
            capacity.authorized = lambda principal: False
            capacity.install(self.runtime)
            status, result = self.runtime.process_chat_payload(payload, threading.Event(), lambda event: None, threading.Event())
            self.assertEqual(403, status)
            self.assertEqual('principal_revoked', result['error']['code'])
            self.assertEqual([], calls)
            self.assertEqual('queued', self.runtime.gateway_conversations.pending_generation('revoked-queue')['dispatch_state'])
        finally:
            self.runtime.process_chat_payload = original

    def test_recovered_final_commit_failure_blocks_late_nonstream_reexecution(self):
        self.recovered_final_commit_failure(False)

    def test_recovered_final_commit_failure_blocks_late_stream_reexecution(self):
        self.recovered_final_commit_failure(True)

    def recovered_final_commit_failure(self, stream):
        from v14.jobs import DurableCommitError
        self.runtime.init_durable_job_store()
        job_id = 'retained-before-restart'
        payload = dict(self.payload('retained-command', 'retained-conversation'), stream=stream)
        marker = admission_context.set({'principal': 'local:single-user', 'command_id': 'retained-command',
                                        'payload': payload, 'retention': 'full'})
        try:
            admitted = self.runtime.register_gateway_job(job_id, 'local', 'interactive', threading.Event(), threading.Event(), task_text='Inspect')
            generation = admitted['generation']
            self.store.claim(job_id, 'local:single-user')
        finally:
            admission_context.reset(marker)
        self.runtime.job_registry.clear()
        self.runtime.singleflight_workers.clear()
        self.runtime.durable_job_initialized = False
        self.runtime.init_durable_job_store()
        self.assertEqual('queued', self.runtime.job_registry[job_id]['status'])
        with closing(sqlite3.connect(self.db)) as db, db:
            db.execute("CREATE TRIGGER reject_recovered_final BEFORE UPDATE ON gateway_jobs WHEN NEW.status='completed' BEGIN SELECT RAISE(ABORT,'disk failure'); END")
        original, calls = self.runtime.process_chat_payload, []
        def model(*args):
            calls.append(args[0]['_gateway_job_id'])
            return self.completion(*args)
        async def run():
            capacity = ServiceState(1)
            capacity.install(self.runtime)
            await capacity.recover_queued(self.runtime)
            outcomes = await asyncio.gather(*list(capacity.recovery_tasks), return_exceptions=True)
            self.assertEqual(1, len(outcomes))
            self.assertIsInstance(outcomes[0], DurableCommitError)
            worker = self.runtime.singleflight_workers[job_id]
            self.assertIsInstance(worker.get('persistence_error'), DurableCommitError)
            worker['finished_at'] = time.time() - self.runtime.SINGLEFLIGHT_COMPLETED_RESULT_TTL_SECONDS - 1
            self.runtime.cleanup_singleflight_state()
            self.assertIs(worker, self.runtime.singleflight_workers[job_id])
            with closing(sqlite3.connect(self.db)) as db, db:
                db.execute('DROP TRIGGER reject_recovered_final')
            transport = httpx.ASGITransport(app=self.gateway.app, client=('127.0.0.1', 2222))
            async with httpx.AsyncClient(transport=transport, base_url='http://127.0.0.1:8090') as client:
                response = await client.post('/v1/chat/completions', json=payload, headers={'X-Gateway-Job-ID': job_id})
                self.assertEqual(503, response.status_code, response.text)
                self.assertEqual('durable_commit_failed', response.json()['error']['code'])
                self.assertEqual('unknown', response.json()['error']['dispatch_state'])
                self.assertEqual(job_id, response.headers['x-gateway-job-id'])
                receipt = (await client.get('/gateway/commands/retained-command')).json()
                self.assertEqual(job_id, receipt['job_id'])
                page = (await client.get('/gateway/conversations/' + receipt['conversation_id'] + '/messages')).json()
                assistant = next(message for message in page['messages'] if message['role'] == 'assistant')
                self.assertNotEqual('completed', assistant['status'])
                self.assertNotIn('SQLite reply', assistant['content'])
            self.assertEqual(generation, self.runtime.job_registry[job_id]['generation'])
            self.assertEqual([job_id], calls)
        try:
            self.runtime.process_chat_payload = model
            asyncio.run(run())
        finally:
            self.runtime.process_chat_payload = original

    def test_stale_transcript_cursor_requests_hydration_without_execution(self):
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            response = client.post('/v1/chat/completions', json=self.payload())
            conversation = response.headers['x-gateway-conversation-id']
            url = '/gateway/conversations/' + conversation + '/messages'
            page = client.get(url).json()
            projection = self.runtime.gateway_conversations
            cursor = projection.read(lambda db: projection.decode_cursor(db, page['next_cursor']))
            cursor['after'] += 100
            response = client.get(url, params={'after_cursor': projection.read(lambda db: projection.encode_cursor(db, cursor))})
            self.assertEqual(409, response.status_code, response.text)
            self.assertEqual('cursor_expired', response.json()['error']['code'])
            hydrated = client.get(url).json()
            self.assertEqual(page['messages'], hydrated['messages'])
            self.assertEqual(1, model.call_count)

    def test_pending_generation_conflict_identifies_recovery_without_admitting_new_turn(self):
        call = {'id': 'pending-client-read', 'type': 'function',
                'function': {'name': 'client_lookup', 'arguments': '{}'}}
        handoff = {'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': None, 'tool_calls': [call]},
                               'finish_reason': 'tool_calls'}]}
        payload = self.payload('pending-first')
        payload['tools'] = [{'type': 'function', 'function': {'name': 'client_lookup', 'parameters': {'type': 'object'}}}]
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', return_value=(200, handoff)) as model:
            first = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(200, first.status_code, first.text)
            job_id, conversation_id = first.headers['x-gateway-job-id'], first.headers['x-gateway-conversation-id']
            blocked = client.post('/v1/chat/completions', json=self.payload('pending-new-turn', text='A separate instruction'))
            self.assertEqual(409, blocked.status_code, blocked.text)
            error = blocked.json()['error']
            self.assertEqual('conversation_conflict', error['code'])
            self.assertEqual(job_id, error['active_job_id'])
            self.assertEqual('generation', error['active_job_kind'])
            self.assertEqual('WAITING_FOR_CLIENT_TOOL', error['active_job_state'])
            self.assertEqual('CONVERSATION_ACTIVE_JOB', error['active_job_provenance'])
            self.assertEqual('IDENTIFIED', error['pending_client_tool_state'])
            self.assertEqual(1, error['pending_client_tool_count'])
            self.assertEqual(1, error['client_tool_handoff_sequence'])
            self.assertRegex(error['pending_client_tool_ids_hash'], r'^[a-f0-9]{64}$')
            self.assertNotIn('pending-client-read', json.dumps(error))
            self.assertEqual(conversation_id, error['conversation_id'])
            self.assertEqual('return_client_tool_results', error['recovery_action'])
            self.assertNotIn('queue_instruction', error['allowed_recovery_actions'])
            self.assertNotIn('job_id', error)
            self.assertEqual('not_dispatched', error['dispatch_state'])
            self.assertFalse(error['retryable'])
            self.assertEqual(1, model.call_count)
            self.assertEqual('waiting_for_client_tool', self.runtime.job_registry[job_id]['status'])
            self.assertEqual(404, client.get('/gateway/commands/pending-new-turn').status_code)
            transcript = client.get('/gateway/conversations/' + conversation_id + '/messages').json()['messages']
            self.assertNotIn('A separate instruction', [message['content'] for message in transcript])

    def test_tool_stage_commands_keep_one_visible_turn_and_one_assistant_publication(self):
        call = {'id': 'client-lookup', 'type': 'function', 'function': {'name': 'client_lookup', 'arguments': '{}'}}
        handoff = {'role': 'assistant', 'content': None, 'tool_calls': [call]}
        payload = self.payload('first-stage')
        payload['tools'] = [{'type': 'function', 'function': {'name': 'client_lookup', 'parameters': {'type': 'object'}}}]
        replies = iter([(200, {'choices': [{'index': 0, 'message': handoff, 'finish_reason': 'tool_calls'}]}),
                        (200, {'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': 'Final visible answer', 'reasoning_content': 'Private hidden reasoning'}, 'finish_reason': 'stop'}]})])
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=lambda *args: next(replies)) as model:
            ServiceState(2).install(self.runtime)
            first = client.post('/v1/chat/completions', json=payload)
            self.assertEqual(200, first.status_code, first.text)
            conversation_id, job_id = first.headers['x-gateway-conversation-id'], first.headers['x-gateway-job-id']
            before = client.get('/gateway/conversations/' + conversation_id + '/messages').json()['messages']
            self.assertEqual(2, len(before))
            assistant_id = next(row['message_id'] for row in before if row['role'] == 'assistant')
            followup = copy.deepcopy(payload)
            followup['gateway']['command_id'] = 'tool-result-stage'
            followup['messages'].extend([handoff, {'role': 'tool', 'tool_call_id': call['id'], 'content': 'Private client receipt'}])
            # Continuation commands respect the same bounded admission queue.
            # A rejection rolls back its publication and durably fences this
            # command. A repaired request uses a new segment command identity.
            projection = self.runtime.gateway_conversations
            projection.tx(lambda db: db.executemany('INSERT INTO gateway_generation_admissions VALUES(?,?,?,?,?,?,?)',
                [('occupied-' + str(index), 'local:single-user', '{}', 'queued', time.time(), time.time() + 60, '') for index in range(64)]))
            blocked = client.post('/v1/chat/completions', json=followup, headers={'X-Gateway-Job-ID': job_id})
            self.assertEqual(429, blocked.status_code, blocked.text)
            self.assertEqual(1, model.call_count)
            self.assertEqual(404, client.get('/gateway/commands/tool-result-stage').status_code)
            rejected = client.get('/gateway/commands/tool-result-stage?include_outcome=true').json()
            self.assertEqual('rejected', rejected['admission_state'])
            self.assertFalse(rejected['inference_attempted'])
            self.assertEqual(before, client.get('/gateway/conversations/' + conversation_id + '/messages').json()['messages'])
            self.assertNotIn('client_tool_acknowledgement', self.runtime.job_registry[job_id])
            projection.tx(lambda db: db.execute("DELETE FROM gateway_generation_admissions WHERE job_id LIKE 'occupied-%'"))
            self.assertEqual(409, client.post('/v1/chat/completions', json=followup, headers={'X-Gateway-Job-ID': job_id}).status_code)
            self.assertEqual(1, model.call_count)
            followup['gateway']['command_id'] = 'tool-result-after-capacity'
            second = client.post('/v1/chat/completions', json=followup, headers={'X-Gateway-Job-ID': job_id})
            self.assertEqual(200, second.status_code, second.text)
            receipt = client.get('/gateway/commands/tool-result-after-capacity').json()
            self.assertEqual(job_id, receipt['job_id'])
            self.assertEqual(conversation_id, receipt['conversation_id'])
            after = client.get('/gateway/conversations/' + conversation_id + '/messages').json()['messages']
            self.assertEqual(2, len(after))
            assistant = next(row for row in after if row['role'] == 'assistant')
            self.assertEqual(assistant_id, assistant['message_id'])
            self.assertEqual('first-stage:assistant', assistant['publication_id'])
            self.assertEqual('Final visible answer', assistant['content'])
            self.assertNotIn('Private', json.dumps(after))
            self.assertEqual(2, model.call_count)

    def test_retained_queue_never_silently_changes_its_selected_upstream_route(self):
        self.runtime.init_durable_job_store()
        payload = self.payload()
        payload['_gateway_job_id'] = 'bound-queue'
        marker = admission_context.set({'principal': 'local:single-user', 'command_id': 'turn-one', 'payload': payload})
        try:
            self.runtime.register_gateway_job('bound-queue', 'local', 'interactive', threading.Event(), threading.Event(), task_text='Inspect')
        finally:
            admission_context.reset(marker)
        original = self.runtime.process_chat_payload
        calls = []
        try:
            self.runtime.process_chat_payload = lambda *args: calls.append(args)
            ServiceState(1).install(self.runtime)
            with patch.object(self.runtime, 'LLAMA_BASE', 'http://different-provider.invalid'):
                status, result = self.runtime.process_chat_payload(payload, threading.Event(), lambda event: None, threading.Event())
            self.assertEqual(409, status)
            self.assertEqual('queued_execution_binding_changed', result['error']['code'])
            self.assertEqual([], calls)
        finally:
            self.runtime.process_chat_payload = original


class EngineeringConversationTests(unittest.TestCase):
    tearDown = engineering_fixtures.DurableEngineeringTests.tearDown

    def setUp(self):
        engineering_fixtures.DurableEngineeringTests.setUp(self)
        original_connect = self.runtime._durable_connect
        def connect():
            db = original_connect()
            # Match the production runtime, rather than tuple-only fixtures.
            db.row_factory = sqlite3.Row
            return db
        self.runtime._durable_connect = connect

    def test_next_action_mode_is_frozen_for_followup_and_legacy_jobs(self):
        for mode in ('LEGACY', 'SHADOW', 'ACTIVE', None):
            req = dict(self.request, request_id='policy-' + str(mode), client_conversation_id='policy-chat-' + str(mode))
            if mode:
                req['next_action_policy'] = mode
            job = self.store.create('owner', req)
            snapshot = self.store.conversations.snapshot('owner', job['conversation_id'])
            expected_mode = mode or 'ACTIVE'
            self.assertEqual(expected_mode, snapshot['next_action_policy'])
            claimed, lease, _ = self.store.claim(job['id'])
            self.assertTrue(self.store.complete(claimed, lease, 'COMPLETED', {}))
            snapshot = self.store.conversations.snapshot('owner', job['conversation_id'])
            followup = dict(req, request_id='wrong-policy-' + str(mode), conversation_id=job['conversation_id'],
                            expected_revision=snapshot['revision'], next_action_policy='ACTIVE' if expected_mode != 'ACTIVE' else 'SHADOW')
            with self.assertRaisesRegex(ConversationConflict, 'next action policy'):
                self.store.create('owner', followup)

    def test_repository_context_variant_is_frozen_in_conversation_snapshot(self):
        self.request.update(context_variant='reference', client_conversation_id='same-context')
        job = self.store.create('owner', self.request)
        snapshot = self.store.conversations.snapshot('owner', job['conversation_id'])
        self.assertEqual('REFERENCE', snapshot['context_variant'])
        claimed, lease, _ = self.store.claim(job['id'])
        self.assertTrue(self.store.complete(claimed, lease, 'COMPLETED', {}))
        snapshot = self.store.conversations.snapshot('owner', job['conversation_id'])
        followup = dict(self.request, request_id='changed-context', conversation_id=job['conversation_id'],
                        expected_revision=snapshot['revision'], context_variant='TASK')
        with self.assertRaisesRegex(ConversationConflict, 'context variant'):
            self.store.create('owner', followup)
        followup.update(request_id='same-context-followup', context_variant='REFERENCE')
        self.assertEqual(job['conversation_id'], self.store.create('owner', followup)['conversation_id'])

    def test_production_row_factory_accepts_current_owner_and_fences_stale_dispatch(self):
        job = self.store.create('owner', self.request)
        claimed, lease, _ = self.store.claim(job['id'])
        self.store.assert_claim(claimed)
        attempt = {'attempt_id': 'first-attempt', 'binding_id': self.request['execution_binding_id'],
                   'state': 'DISPATCHED', 'dispatched': True, 'reserved_tokens': 100, 'role': 'planner'}
        self.store.record_model_attempt(claimed, attempt)
        self.assertEqual([attempt], self.store.model_attempts(job['id']))
        self.assertTrue(self.store.complete(claimed, lease, 'COMMIT', {}))
        current = self.store.claim(job['id'])[0]
        current['data']['execution_integrity'] = 'VERIFIED'
        operation = self.service.operations.prepare(current, 'PATCH', '/repos/owner/repo/git/refs/heads/feature/job', {'sha': 'a' * 40})
        self.service.operations.dispatch(current, operation)
        self.assertTrue(self.service.operations.page(current)['operations'][0]['dispatched'])
        stale = dict(current, _owner_epoch=current['_owner_epoch'] - 1)
        with self.assertRaises(ExecutionBindingError):
            self.store.assert_claim(stale)
        with self.assertRaises(ExecutionBindingError):
            self.store.record_model_attempt(stale, dict(attempt, attempt_id='stale-attempt'))
        with self.assertRaises(ExecutionBindingError):
            self.service.operations.save(stale, dict(operation, operation_id='stale-operation'))

    def test_old_worker_cannot_confirm_cancellation_of_its_replacement(self):
        job = self.store.create('owner', self.request)
        old, old_lease, _ = self.store.claim(job['id'])
        self.store.recover()
        current, current_lease, _ = self.store.claim(job['id'])
        self.assertNotEqual(old['_owner_epoch'], current['_owner_epoch'])
        self.store.control(job['id'], 'owner', 'cancel', current['revision'])
        self.assertFalse(self.store.complete(old, old_lease, 'READ', {'ignored': True}))
        self.store.confirm_cancellation(job['id'], old['_owner_epoch'])
        self.assertEqual('CANCELLING', self.store.get(job['id'])['state'])
        self.assertFalse(self.store.complete(current, current_lease, 'READ', {'ignored': True}))
        self.assertEqual('CANCELLED', self.store.get(job['id'])['state'])

    def test_read_scope_completes_after_inspection_without_writes_or_merge_claim(self):
        self.request.update(task_scope='read', branch='main', client_conversation_id='same-chat')
        step = self.backend.step
        def read(job, phase):
            result = step(job, phase)
            if phase == 'READ':
                result['answer'] = 'The source uses the selected model. See app/Example.kt.'
            return result
        self.backend.step = read
        job = self.store.create('owner', self.request)
        self.service.tick(job['id'])
        self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('COMPLETED', saved['state'])
        self.assertEqual(['PLAN', 'READ'], self.backend.calls)
        self.assertFalse(saved['data']['final_report']['repository_writes_authorized'])
        self.assertEqual('COMPLETED', saved['data']['final_report']['status'])
        messages = self.store.conversations.messages('owner', saved['conversation_id'])['messages']
        self.assertEqual(['Repair the build', 'The source uses the selected model. See app/Example.kt.'], [row['content'] for row in messages])
        self.assertIsNone(self.store.conversations.snapshot('other', saved['conversation_id']))
        self.assertIsNone(self.store.conversations.command('other', self.request['request_id']))

    def test_instruction_waits_for_a_safe_checkpoint_and_deduplicates(self):
        self.request['client_conversation_id'] = 'same-chat'
        job = self.store.create('owner', self.request)
        store = self.store.conversations
        revision = store.snapshot('owner', job['conversation_id'])['revision']
        instruction = {'kind': 'instruction', 'command_id': 'new-instruction', 'content': 'Also preserve the selected model', 'expected_revision': revision}
        first = store.instruction('owner', job['conversation_id'], instruction)
        self.assertEqual(first, store.instruction('owner', job['conversation_id'], instruction))
        self.assertEqual([], self.backend.calls)
        self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual([{'command_id': 'new-instruction', 'content': instruction['content']}], saved['data']['user_instructions'])
        messages = store.messages('owner', job['conversation_id'])['messages']
        self.assertEqual(1, sum(row['content'] == instruction['content'] for row in messages))
        self.assertEqual('delivered', next(row['status'] for row in messages if row['content'] == instruction['content']))
        with self.assertRaises(ConversationConflict):
            store.instruction('owner', job['conversation_id'], dict(instruction, content='Conflicting change'))

    def test_batch_completion_with_queued_instruction_preserves_large_checkpoint(self):
        self.request.update(execution_mode='full', batch_policy_version=1)
        with patch('v14.engineering.authorize_request', return_value='full'):
            job = self.store.create('owner', self.request)
        claimed, lease, _ = self.store.claim(job['id'])
        raw_result = 'result' * 24000
        claimed['data']['raw_result'] = raw_result
        conversations = self.store.conversations
        conversation_id = job['conversation_id']
        snapshot = conversations.snapshot('owner', conversation_id)
        self.assertEqual('full', snapshot['execution_mode'])
        conversations.instruction('owner', conversation_id, {
            'kind': 'instruction', 'command_id': 'last-instruction',
            'content': 'Inspect one more file', 'expected_revision': snapshot['revision']})

        self.assertTrue(self.store.complete(claimed, lease, 'COMPLETED', {}))

        saved = self.store.get(job['id'])
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('needs_attention', saved['data']['integration_batch']['state'])
        self.assertEqual(raw_result, self.service.artifacts.json_value(saved, saved['data']['raw_result']))

    def test_paused_jobs_do_not_admit_instructions_that_cannot_be_consumed(self):
        job = self.store.create('owner', self.request)
        projection = self.store.conversations
        for phase in ('NEEDS_INPUT', 'MERGE_READY'):
            with self.subTest(phase=phase):
                self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET state=? WHERE id=?', (phase, job['id'])))
                revision = projection.snapshot('owner', job['conversation_id'])['revision']
                instruction = {'kind': 'instruction', 'command_id': 'paused-' + phase, 'content': 'Continue with a changed objective', 'expected_revision': revision}
                with self.assertRaises(ConversationConflict):
                    projection.instruction('owner', job['conversation_id'], instruction)
                self.assertIsNone(projection.command('owner', instruction['command_id']))
                self.assertEqual(2, len(projection.messages('owner', job['conversation_id'])['messages']))
        self.assertEqual([], self.backend.calls)

    def test_scope_and_branch_binding_survive_recreated_store_and_followup_conflict(self):
        self.request.update(task_scope='plan', branch='main', client_conversation_id='same-chat')
        job = self.store.create('owner', self.request)
        receipt = self.store.conversations.command('owner', self.request['request_id'])
        self.assertEqual(job['id'], receipt['job_id'])
        self.assertEqual(job, self.store.create('owner', self.request))
        changed = dict(self.request, request_id='next', command_id='next', branch='other')
        with self.assertRaises(ConversationConflict):
            self.store.create('owner', changed)
        # A read-only persisted job cannot acquire write authority from a phase.
        self.store.tx(lambda db: db.execute("UPDATE engineering_jobs SET state='COMMIT' WHERE id=?", (job['id'],)))
        self.service.tick(job['id'])
        self.assertEqual([], self.backend.calls)
        self.assertEqual('NEEDS_INPUT', self.store.get(job['id'])['state'])

    def test_active_engineering_stop_is_confirmed_by_worker_and_rejects_new_instructions(self):
        job = self.store.create('owner', self.request)
        observed = []
        def cancel_during_work(current, phase):
            pending = self.store.control(current['id'], 'owner', 'cancel', current['revision'])
            observed.append(pending['state'])
            self.assertTrue(pending['cancellation_requested'])
            self.assertIsNone(self.store.get(job['id']).get('finished_at'))
            conversation = self.store.conversations.snapshot('owner', current['conversation_id'])
            with self.assertRaises(ConversationConflict):
                self.store.conversations.instruction('owner', current['conversation_id'], {'kind': 'instruction', 'command_id': 'too-late', 'content': 'Continue anyway', 'expected_revision': conversation['revision']})
            return {'head_sha': 'a' * 40}
        self.backend.step = cancel_during_work
        self.service.tick(job['id'])
        self.assertEqual(['CANCELLING'], observed)
        final = self.store.get(job['id'])
        self.assertEqual('CANCELLED', final['state'])
        self.assertFalse(final['cancellation_requested'])
        self.assertEqual('confirmed', final['cancellation_outcome'])
        self.assertIsNotNone(final['finished_at'])
        assistant = self.store.conversations.messages('owner', job['conversation_id'])['messages'][-1]
        self.assertEqual('cancelled', assistant['status'])

    def test_transcript_snapshot_paging_recovers_a_concurrent_publication_update(self):
        job = self.store.create('owner', self.request)
        store = self.store.conversations
        page = store.messages('owner', job['conversation_id'], limit=1)
        self.assertTrue(page['has_more'])
        stable = store.messages('owner', job['conversation_id'])['messages'][-1]['message_id']
        store.tx(lambda db: store.message(db, job['conversation_id'], self.request['request_id'], 'assistant', 'Finished while pages were loading', 'completed', self.request['request_id'] + ':assistant'))
        # The original watermark does not invent an intermediate assistant.
        last = store.messages('owner', job['conversation_id'], page['next_cursor'], limit=1)
        update = store.messages('owner', job['conversation_id'], last['next_cursor'], limit=1)
        self.assertEqual([stable], [row['message_id'] for row in update['messages']])
        self.assertEqual('Finished while pages were loading', update['messages'][0]['content'])


class ScopedConversationRouteTests(unittest.TestCase):
    setUp = engineering_fixtures.DurableEngineeringTests.setUp
    tearDown = engineering_fixtures.DurableEngineeringTests.tearDown

    def test_unified_catalog_and_transcript_reads_keep_principal_and_engineering_scopes(self):
        engineering_fixtures.DurableEngineeringTests.admit(self, 'tailnet:owner')
        self.request['client_conversation_id'] = 'shared-client-key'
        job = self.store.create('tailnet:owner', self.request)
        self.store.tx(lambda db: db.execute('CREATE TABLE IF NOT EXISTS gateway_jobs(job_id TEXT PRIMARY KEY,public_json TEXT NOT NULL)'))
        permissions = {'owner@example.test': {'principalId': 'owner', 'scopes': ['chat', 'jobs', 'tools', 'engineering']},
                       'other@example.test': {'principalId': 'other', 'scopes': ['chat', 'jobs', 'tools', 'engineering']},
                       'reader@example.test': {'principalId': 'owner', 'scopes': ['chat', 'jobs', 'tools']}}
        app = FastAPI()
        app.add_middleware(Admission, config=Config(mode='trusted_proxy', allowed_hosts=('testserver',), allowed_origins=(), trusted_users=permissions))
        install_routes(app, self.store.conversations, self.service, ServiceState(), SimpleNamespace(owned_job_ids=lambda ids, owner: set()))
        with TestClient(app, client=('127.0.0.1', 12000)) as client:
            headers = {'Tailscale-User-Login': 'owner@example.test'}
            listed = client.get('/gateway/job-catalog', headers=headers).json()
            self.assertEqual([job['id']], [row['job_id'] for row in listed['items']])
            self.assertEqual(1, listed['counts']['queued'])
            urls = ['/gateway/conversations/' + job['conversation_id'], '/gateway/conversations/' + job['conversation_id'] + '/messages', '/gateway/commands/' + self.request['request_id']]
            for url in urls:
                self.assertEqual(200, client.get(url, headers=headers).status_code)
                for login in ('other@example.test', 'reader@example.test'):
                    self.assertEqual(404, client.get(url, headers={'Tailscale-User-Login': login}).status_code)
            for login in ('other@example.test', 'reader@example.test'):
                scoped = {'Tailscale-User-Login': login}
                self.assertEqual([], client.get('/gateway/conversations', headers=scoped).json()['items'])
                self.assertEqual([], client.get('/gateway/job-catalog', headers=scoped).json()['items'])
            self.assertEqual([], self.backend.calls)

    def test_read_only_scope_cannot_reach_host_mutation_transport(self):
        from v14.engineering_backend import GitHubEngineeringBackend
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = lambda: 'fixture-token'
        job = {'id': 'read-job', 'principal': 'owner', 'revision': 1, 'state': 'COMMIT', 'deadline': time.time() + 60,
               'request': {'repository': 'owner/repo', 'task_scope': 'read'}, 'data': {}}
        with patch('v14.engineering_backend.requests.request') as mutation, patch('v14.engineering_backend.requests.get') as identity:
            with self.assertRaises(PermissionError):
                backend.api('/repos/owner/repo/git/refs', 'POST', {'ref': 'refs/heads/feature'}, job)
            mutation.assert_not_called()
            identity.assert_not_called()
