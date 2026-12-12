"""Actual authorization reads retain the persisted job phase and request trace."""
import json
import sqlite3
import tempfile
import threading
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.parse import urlsplit

import requests

from v14.engineering import EngineeringService, EngineeringStore
from v14.engineering_backend import GitHubEngineeringBackend
from v14.execution_binding import fingerprint
from v14.github_api_governor import GitHubApiGovernor


def response(value):
    result = requests.Response()
    result.status_code = 200
    result._content = json.dumps(value).encode()
    result._content_consumed = True
    return result


class EvidenceInspectionTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        path = Path(temporary.name) / 'jobs.db'
        runtime = SimpleNamespace(LLAMA_BASE='http://localhost:8080', GATEWAY_DURABLE_JOBS=True,
            durable_job_initialized=True, durable_job_lock=threading.RLock(),
            _durable_connect=lambda: sqlite3.connect(path))
        self.now = time.time()
        self.store = EngineeringStore(runtime, lambda: self.now)
        self.backend = GitHubEngineeringBackend(runtime)
        self.backend.github_governor = GitHubApiGovernor()
        self.backend.token = Mock(return_value='synthetic-read-credential')
        self.service = EngineeringService(self.store, self.backend)
        self.authorized = True
        self.service.authorized = lambda job: self.authorized
        self.service.capabilities._probe = lambda route, model: {
            'requested_model_id': model, 'reported_model_id': model, 'limits_verified': True,
            'context_tokens': 32768, 'max_output_tokens': 32768, 'model_revision': None,
            'template_digest': None, 'capability_revision': fingerprint([route, model]),
            'supported': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']}
        selected = self.service.prepare_binding('owner', {
            'profile_uid': 'profile', 'profile_revision': 'revision', 'provider_connection_id': 'connection',
            'provider_connection_revision': 'revision', 'provider_kind': 'LLAMA',
            'configured_endpoint': runtime.LLAMA_BASE, 'requested_model_id': 'local',
            'generation_parameters': {}, 'privacy_scope': 'private', 'tool_owner': 'GATEWAY',
            'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']})
        request = {'repository': 'owner/repo', 'branch': 'feature', 'base': 'main', 'objective': 'Repair source',
            'model': 'local', 'profile_id': 'profile', 'request_id': 'task', 'chat_id': 12,
            'execution_binding_id': selected['binding']['binding_id'],
            'acceptance': [{'id': 'repair', 'paths': ['a.py'], 'checks': ['tests']}]}
        created = self.store.create('owner', request)
        job, lease, _ = self.store.claim(created['id'])
        job['data'].update(head_sha='a' * 40, actor_id=12, execution_integrity='VERIFIED')
        self.store.complete(job, lease, 'IMPLEMENT', {})
        self.job, _, _ = self.store.claim(created['id'])
        self.actor = 12
        self.calls = []
        self.after_identity = None
        self.after_metadata = None
        self.pull = True
        identity = patch('requests.get', side_effect=lambda *args, **kwargs: response({'id': self.actor}))
        transport = patch('requests.request', side_effect=self.http)
        identity.start()
        transport.start()
        self.addCleanup(identity.stop)
        self.addCleanup(transport.stop)

    def http(self, method, url, **kwargs):
        self.calls.append((method, urlsplit(url).path))
        self.assertEqual('GET', method)
        if self.calls[-1][1] == '/user':
            result = response({'id': self.actor})
            if self.after_identity:
                self.after_identity()
            return result
        self.assertEqual('/repos/owner/repo', self.calls[-1][1])
        result = response({'permissions': {'pull': self.pull}})
        if self.after_metadata:
            self.after_metadata()
        return result

    def inspect(self):
        return self.service.evidence_access('owner', self.job['id'])

    def test_active_leased_owner_keeps_persisted_phase_identity_and_deadline(self):
        before = self.store.get(self.job['id'])
        observed = self.inspect()
        self.assertEqual(before['state'], observed['state'])
        self.assertEqual(before['revision'], observed['revision'])
        self.assertEqual(before['deadline'], observed['deadline'])
        self.assertNotIn('_evidence_inspection', observed)
        self.assertEqual(before['deadline'], self.store.get(self.job['id'])['deadline'])
        self.store.assert_claim(self.job)
        traces = self.store.tx(lambda db: [json.loads(row[0]) for row in db.execute(
            'SELECT observation FROM engineering_trace WHERE job_id=?', (self.job['id'],))])
        self.assertTrue(traces)
        self.assertTrue(all(row['phase'] == 'IMPLEMENT' for row in traces if row['kind'].startswith('GITHUB')))
        self.assertTrue(all(call.kwargs == {'read_only': True} for call in self.backend.token.call_args_list))
        self.assertEqual([], self.service.operations.page(self.job)['operations'])

    def test_expired_execution_can_be_read_without_renewing_execution_authority(self):
        self.now += 100000
        with patch('time.time', return_value=self.now):
            observed = self.inspect()
            self.assertLess(observed['deadline'], self.now)
            with self.assertRaises(InterruptedError):
                self.backend.api('/repos/owner/repo/issues/1', 'PATCH', {'state': 'closed'}, job=observed)
        self.assertEqual([('GET', '/user'), ('GET', '/repos/owner/repo')], self.calls)
        self.assertLess(self.store.get(self.job['id'])['deadline'], self.now)

    def test_paused_and_completed_inspections_retain_their_actual_phase(self):
        for state in ('NEEDS_INPUT', 'COMPLETED'):
            with self.subTest(state=state):
                # Match an actual persisted transition without claiming a
                # terminal job merely to inspect its retained results.
                owned = self.store.get(self.job['id'])
                owned['state'] = state
                self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET state=?,data=? WHERE id=?',
                    (state, json.dumps(owned), owned['id'])))
                self.assertEqual(state, self.inspect()['state'])
        phases = self.store.tx(lambda db: [record['phase'] for row in db.execute(
            'SELECT observation FROM engineering_trace WHERE job_id=?', (self.job['id'],))
            if (record := json.loads(row[0]))['kind'].startswith('GITHUB')])
        self.assertEqual({'NEEDS_INPUT', 'COMPLETED'}, set(phases))

    def test_cancelled_or_revoked_inspection_returns_no_result(self):
        self.authorized = False
        with self.assertRaises(PermissionError):
            self.inspect()
        self.assertEqual([], self.calls)
        self.authorized = True
        self.backend.cancelled = lambda key: True
        with self.assertRaises(InterruptedError):
            self.inspect()
        self.assertEqual([], self.calls)

    def test_revocation_or_cancellation_during_metadata_prevents_delivery(self):
        for change in (lambda: setattr(self, 'authorized', False), self.backend.stopping.set):
            with self.subTest(change=change):
                self.authorized = True
                self.backend.stopping.clear()
                self.after_metadata = change
                with self.assertRaises(PermissionError):
                    self.inspect()

    def test_original_account_and_repository_permission_remain_mandatory(self):
        self.actor = 99
        with self.assertRaises(ValueError):
            self.inspect()
        self.actor = 12
        self.backend.github_governor = GitHubApiGovernor()
        self.pull = False
        with self.assertRaises(PermissionError):
            self.inspect()

    def test_account_change_between_identity_and_metadata_is_rejected(self):
        self.after_identity = lambda: setattr(self, 'actor', 99)
        with self.assertRaisesRegex(PermissionError, 'GITHUB_ACCOUNT_CHANGED'):
            self.inspect()
        self.assertEqual([('GET', '/user')], self.calls)

    def test_private_read_deadline_is_bounded_and_owner_movement_stays_fenced(self):
        self.after_identity = lambda: setattr(self, 'now', self.now + 91)
        with patch('time.time', side_effect=lambda: self.now), self.assertRaises(InterruptedError):
            self.inspect()
        self.calls.clear()
        def move():
            self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET revision=revision+1 WHERE id=?',
                                               (self.job['id'],)))
        self.after_identity = move
        with self.assertRaisesRegex(Exception, 'ownership changed'):
            self.inspect()
        self.assertEqual([('GET', '/user')], self.calls)

    def test_inspection_deadline_and_read_scope_also_bind_publication_phases(self):
        for state in ('MERGE', 'VERIFY'):
            with self.subTest(state=state):
                owned = self.store.get(self.job['id'])
                owned['state'] = state
                self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET state=?,data=? WHERE id=?',
                    (state, json.dumps(owned), owned['id'])))
                self.after_identity = lambda: setattr(self, 'now', self.now + 91)
                with patch('time.time', side_effect=lambda: self.now), self.assertRaises(InterruptedError):
                    self.inspect()
                inspection = dict(owned, deadline=self.now + 90, _evidence_inspection=True)
                with self.assertRaisesRegex(PermissionError, 'cannot dispatch a write'):
                    self.backend.api('/repos/owner/repo/issues/1', 'PATCH', {'state': 'closed'}, job=inspection)


if __name__ == '__main__':
    unittest.main()
