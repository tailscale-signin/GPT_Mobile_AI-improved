"""Exclusive admission is fail-closed and uses the canonical durable journal."""
import copy
import importlib
import json
import sqlite3
import unittest
from unittest.mock import patch
import requests

import test_gateway_v14_jobs as fixtures
from gateway_capability_fixture import running_capability_gateway
from v14.exclusive_contract import (admit, verify, before_dispatch, observe_response, physical_observer,
                                    recover_unstarted, text_round_settings, DEFAULT_REASONING)
from v14.execution_binding import ExecutionBindingError
from v14.inference_execution import before_physical_dispatch, observe_physical_response


def payload():
    return {'model': 'local', 'stream': False,
            'messages': [{'role': 'user', 'content': 'Explain the result'}],
            'gateway': {'client_conversation_id': 'chat', 'command_id': 'command',
                        'profile_id': 'profile', 'store_conversation': True,
                        'exclusive_execution': {'version': 2, 'level': 'pro'}}}


class ExclusiveContractTests(unittest.TestCase):
    def admit(self, data, **kw):
        return admit(data, kw.get('principal', 'local:single-user'), kw.get('installation', 'gateway'),
                     durable=kw.get('durable', True), can_chat=kw.get('can_chat', True))

    def test_frozen_contract_binds_identity_and_rejects_tampering(self):
        data = payload()
        contract = self.admit(data)
        self.assertEqual('none', data['tool_choice'])
        verify(contract, principal='local:single-user', installation='gateway', model='local')
        for field, value in [('principal', 'other'), ('installation', 'other'), ('model', 'other')]:
            args = dict(principal='local:single-user', installation='gateway', model='local')
            args[field] = value
            with self.assertRaises(ExecutionBindingError):
                verify(contract, **args)
        changed = copy.deepcopy(contract)
        changed['permissions']['tools'] = ['github']
        with self.assertRaises(ExecutionBindingError):
            verify(changed, principal='local:single-user', installation='gateway', model='local')

    def test_text_round_preserves_explicit_controls_and_uses_level_defaults(self):
        self.assertEqual({'instant', 'fast', 'medium', 'high', 'extra_high', 'pro', 'ultra'}, set(DEFAULT_REASONING))
        self.assertEqual(DEFAULT_REASONING['pro'], DEFAULT_REASONING['ultra'])
        self.assertEqual(5, len(set(DEFAULT_REASONING.values())))
        for level, effort in DEFAULT_REASONING.items():
            data = payload()
            data['gateway']['exclusive_execution']['level'] = level
            contract = self.admit(data)
            token = physical_observer.set((contract, lambda *args: None))
            try:
                self.assertEqual(effort, text_round_settings(data)['client_reasoning_effort'])
                data['reasoning_effort'] = 'low'
                self.assertEqual('low', text_round_settings(data)['client_reasoning_effort'])
                data.pop('reasoning_effort')
                data['reasoning_budget_tokens'] = 256
                settings = text_round_settings(data)
                self.assertIsNone(settings['client_reasoning_effort'])
                self.assertEqual(256, settings['client_thinking_budget_tokens'])
            finally:
                physical_observer.reset(token)

    def test_rejects_untrusted_privileges_and_unavailable_storage(self):
        for options in ({'principal': 'network:shared'}, {'durable': False}, {'can_chat': False},
                        {'installation': None}):
            with self.subTest(options=options), self.assertRaises(ExecutionBindingError):
                self.admit(payload(), **options)
        for field, value in [('version', True), ('level', []), ('permissions', {'tools': ['all']})]:
            data = payload()
            data['gateway']['exclusive_execution'][field] = value
            with self.subTest(field=field), self.assertRaises(ExecutionBindingError):
                self.admit(data)

    def test_rejects_client_tools_and_multimodal_input(self):
        for change in (lambda p: p.update(tools=[{'function': {'name': 'write'}}]),
                       lambda p: p['messages'].append({'role': 'tool', 'content': 'result'}),
                       lambda p: p['messages'][0].update(content=[{'type': 'image_url'}]),
                       lambda p: p.update(_gateway_performance={'delegated_worker': False})):
            data = payload()
            change(data)
            with self.assertRaises(ExecutionBindingError):
                self.admit(data)

    def test_cumulative_reasoning_reservations_and_request_isolation(self):
        from v14.reasoning_policy import POLICIES, ReasoningLedger, ReasoningLimitError
        for level, policy in POLICIES.items():
            ledger = ReasoningLedger(level)
            wire = {'reasoning_budget_tokens': 9000, 'max_tokens': 4096}
            reserved = ledger.reserve('first', wire)
            self.assertEqual(min(policy.ceiling, 4096), reserved)
            self.assertEqual(policy.ceiling - reserved, ledger.remaining)
        ledger = ReasoningLedger('fast', [{'reasoning_tokens': None, 'reasoning_reserved_tokens': 4000}])
        with self.assertRaises(ReasoningLimitError):
            ledger.reserve('next', {'max_tokens': 4096})
        self.assertEqual(4000, ReasoningLedger('fast').remaining)

    def test_physical_boundary_fences_model_and_tools_and_records_unknown_usage(self):
        contract = self.admit(payload())
        records = []
        token = physical_observer.set((contract, lambda kind, record: records.append((kind, record))))
        try:
            for request in ({'model': 'other'}, {'model': 'local', 'tools': [{'name': 'write'}]},
                            {'model': 'local', 'tool_choice': 'auto'}):
                with self.assertRaises(ExecutionBindingError):
                    before_dispatch('http://backend', request)
            request = {'model': 'local'}
            before_dispatch('http://backend', request)
            self.assertEqual('none', request['tool_choice'])
            observe_response({'model': 'local', 'usage': {'prompt_tokens': 4, 'completion_tokens': 2}}, None)
            self.assertEqual('DISPATCH_RESERVED', records[0][1]['state'])
            self.assertEqual(4, records[1][1]['input_tokens'])
            self.assertIsNone(records[1][1]['reasoning_tokens'])
            with self.assertRaises(ExecutionBindingError):
                observe_response({'model': 'different'}, None)
        finally:
            physical_observer.reset(token)

    def test_restart_only_requeues_proven_unstarted_work(self):
        data = payload()
        contract = self.admit(data)
        public = dict(job_id='job', execution_mode='GATEWAY_EXCLUSIVE', status='running',
                      gateway_id='gateway', principal_id='local:single-user', model='local',
                      policy_hash=contract['hash'], execution_contract=contract)
        with sqlite3.connect(':memory:') as db:
            db.row_factory = sqlite3.Row
            db.execute('CREATE TABLE gateway_generation_admissions '
                       '(job_id TEXT, principal TEXT, payload_json TEXT, dispatch_state TEXT, deadline REAL)')
            db.execute('CREATE TABLE gateway_installation (key TEXT, value TEXT)')
            db.execute("INSERT INTO gateway_installation VALUES('gateway_id','gateway')")
            db.execute('INSERT INTO gateway_generation_admissions VALUES(?,?,?,?,?)',
                       ('job', 'local:single-user', json.dumps(data), 'dispatched', 100))
            for changes in ({'model_invocations': [{'state': 'DISPATCH_RESERVED'}]},
                            {'cancellation_requested': True}, {'policy_hash': 'changed'}):
                self.assertFalse(recover_unstarted(db, dict(public, **changes), 50))
            self.assertFalse(recover_unstarted(db, dict(public), 101))
            self.assertTrue(recover_unstarted(db, public, 50))
            self.assertEqual('queued', public['status'])
            self.assertEqual('queued', db.execute('SELECT dispatch_state FROM gateway_generation_admissions').fetchone()[0])
            self.assertFalse(recover_unstarted(db, dict(public, status='running'), 50))

    def test_checkpoint_recovery_requires_exact_completed_stage(self):
        from v14.exclusive_contract import save_text_checkpoint, load_text_checkpoint, recover_text_checkpoint
        from types import SimpleNamespace
        data = payload()
        contract = self.admit(data)
        public = dict(job_id='job', execution_mode='GATEWAY_EXCLUSIVE', status='running',
                      gateway_id='gateway', principal_id='local:single-user', model='local',
                      policy_hash=contract['hash'], execution_contract=contract,
                      model_invocations=[{'invocation_id': 'first', 'state': 'RESPONSE_OBSERVED'}])
        with sqlite3.connect(':memory:') as db:
            db.row_factory = sqlite3.Row
            db.execute('CREATE TABLE gateway_generation_admissions '
                       '(job_id TEXT, principal TEXT, payload_json TEXT, dispatch_state TEXT, deadline REAL)')
            db.execute('CREATE TABLE gateway_installation (key TEXT, value TEXT)')
            db.execute('CREATE TABLE gateway_reasoning_checkpoints '
                       '(job_id TEXT PRIMARY KEY, contract_hash TEXT, invocation_hash TEXT, draft_json TEXT)')
            db.execute("INSERT INTO gateway_installation VALUES('gateway_id','gateway')")
            db.execute('INSERT INTO gateway_generation_admissions VALUES(?,?,?,?,?)',
                       ('job', 'local:single-user', json.dumps(data), 'dispatched', 100))
            journal = SimpleNamespace(tx=lambda operation: operation(db))
            result = {'choices': [{'message': {'content': 'Visible draft', 'reasoning_content': 'private'}}]}
            save_text_checkpoint(journal, public, result)
            self.assertNotIn('private', db.execute('SELECT draft_json FROM gateway_reasoning_checkpoints').fetchone()[0])
            self.assertEqual('Visible draft', load_text_checkpoint(db, public)['choices'][0]['message']['content'])
            changed = dict(public, model_invocations=public['model_invocations'] + [{'state': 'DISPATCH_RESERVED'}])
            self.assertFalse(recover_text_checkpoint(db, changed, 50))
            self.assertFalse(recover_text_checkpoint(db, dict(public, cancellation_requested=True), 50))
            self.assertFalse(recover_text_checkpoint(db, dict(public), 101))
            self.assertTrue(recover_text_checkpoint(db, public, 50))
            self.assertEqual('queued', public['status'])
            self.assertTrue(public['reasoning_resume_checkpoint'])


class ExclusiveJournalTests(unittest.TestCase):
    setUp = fixtures.JournalTests.setUp
    client = fixtures.JournalTests.client
    completion = fixtures.JournalTests.completion

    @classmethod
    def setUpClass(cls):
        cls.gateway = importlib.import_module('gateway_v14')

    def test_durable_receipt_replay_and_downgrade_rejection(self):
        with self.client() as client, patch.object(self.runtime, 'process_chat_payload', side_effect=self.completion) as model:
            first = client.post('/v1/chat/completions', json=payload())
            self.assertEqual(200, first.status_code, first.text)
            self.assertEqual('GATEWAY_EXCLUSIVE', first.headers['x-gateway-execution-mode'])
            self.assertTrue(first.headers['x-gateway-policy-hash'].startswith('sha256:'))
            again = client.post('/v1/chat/completions', json=payload())
            self.assertEqual(200, again.status_code, again.text)
            self.assertEqual(first.headers['x-gateway-job-id'], again.headers['x-gateway-job-id'])
            self.assertEqual(1, model.call_count)
            downgrade = payload()
            downgrade['gateway'].pop('exclusive_execution')
            downgrade['gateway']['command_id'] = 'next-command'
            result = client.post('/v1/chat/completions', json=downgrade)
            self.assertEqual(409, result.status_code, result.text)
            self.assertEqual(1, model.call_count)

    def test_worker_persists_physical_invocation_evidence(self):
        def backend(request, *args):
            before_physical_dispatch('http://localhost/v1/chat/completions', request)
            observe_physical_response({'model': 'local', 'usage': {'prompt_tokens': 7, 'completion_tokens': 3}}, None)
            return 200, {'model': 'local', 'choices': [{'message': {'role': 'assistant', 'content': 'Answer'}, 'finish_reason': 'stop'}]}
        with self.client() as client, patch.object(self.runtime, '_process_chat_payload_core', side_effect=backend):
            response = client.post('/v1/chat/completions', json=payload())
            self.assertEqual(200, response.status_code, response.text)
            saved = client.get('/gateway/jobs/' + response.headers['x-gateway-job-id'] + '/result').json()
            records = saved['job']['model_invocations']
            self.assertEqual(1, len(records))
            self.assertEqual('RESPONSE_OBSERVED', records[0]['state'])
            self.assertEqual(7, records[0]['input_tokens'])
            self.assertIsNone(records[0]['reasoning_tokens'])

    def test_worker_rejects_success_without_physical_evidence(self):
        with self.client() as client, patch.object(self.runtime, '_process_chat_payload_core', return_value=(
                200, {'choices': [{'message': {'role': 'assistant', 'content': 'Unverified'}}]})):
            response = client.post('/v1/chat/completions', json=payload())
            self.assertNotEqual(200, response.status_code)
            self.assertIn('EXCLUSIVE_INFERENCE_UNVERIFIED', response.text)


class ExclusiveHTTPTests(unittest.TestCase):
    def test_level_controls_reach_physical_dispatch(self):
        with running_capability_gateway() as (base, backend):
            for level, effort in DEFAULT_REASONING.items():
                data = payload()
                data['model'] = 'fixture'
                data['gateway'].update(command_id='command-' + level, client_conversation_id='chat-' + level)
                data['gateway']['exclusive_execution']['level'] = level
                response = requests.post(base + '/v1/chat/completions', json=data, timeout=15)
                self.assertEqual(200, response.status_code, response.text)
                saved = requests.get(base + '/gateway/jobs/' + response.headers['X-Gateway-Job-ID'] + '/result', timeout=5).json()
                controls = saved['job']['model_invocations'][0]['serialized_reasoning_controls']
                self.assertEqual(effort, controls.get('reasoning_effort'))
                self.assertEqual(1, len(saved['job']['model_invocations']), level)
            self.assertEqual(len(DEFAULT_REASONING), backend.model_requests)

    def test_real_gateway_routes_only_text_to_backend(self):
        with running_capability_gateway() as (base, backend):
            data = payload()
            data['model'] = 'fixture'
            response = requests.post(base + '/v1/chat/completions', json=data, timeout=15)
            self.assertEqual(200, response.status_code, response.text)
            self.assertEqual('GATEWAY_EXCLUSIVE', response.headers['X-Gateway-Execution-Mode'])
            saved = requests.get(base + '/gateway/jobs/' + response.headers['X-Gateway-Job-ID'] + '/result', timeout=5).json()
            records = saved['job']['model_invocations']
            self.assertEqual(1, backend.model_requests)
            self.assertEqual('RESPONSE_OBSERVED', records[0]['state'])
            # The fixture's streaming response omits model identity.
            self.assertIsNone(records[0]['reported_model'])
            self.assertEqual(3, records[0]['input_tokens'])
