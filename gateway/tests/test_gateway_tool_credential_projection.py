"""Connection sign-ins are removed from MCP results before caching and on legacy replay. Other text stays exact."""
import json
import os
from contextlib import closing
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from gateway_security import current_device
from v14.actions import ExternalOutcomeUnknown, current_gateway_job_id
from v14.agent_config import AgentError
from v14.agent_runs import AgentRuns
from v14.batch import install_batch
from v14.tools import install_exact_routing


class ToolProjectionTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.opaque = 'fixture-opaque-value-3737'
        self.other = 'fixture-second-connection'
        self.config = {'env': {'VENDOR_API_KEY': self.opaque}, 'headers': {'Authorization': 'Token header-fixture'}}
        schema = {'type': 'object', 'properties': {'ref': {'type': 'string'}}}
        metadata = {'inventory_' + op: {'server': 'inventory', 'tool': op, 'inputSchema': schema}
                    for op in ['update', 'get_commit', 'get_me']}
        definitions = [{'function': {'name': name, 'parameters': schema}} for name in metadata]
        self.runtime = SimpleNamespace(
            get_all_mcp_tools=lambda force_refresh=False: definitions,
            load_mcp_config=lambda: {'inventory': self.config, 'second': {'env': {'SECOND_TOKEN': self.other}}},
            mcp_tool_metadata=metadata, mcp_cache_lock=threading.RLock(), mcp_tools_cache=definitions,
            mcp_call=Mock(), GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
            durable_job_lock=threading.RLock(), get_gateway_tool_route=lambda *args: 'gateway_mcp',
            _durable_connect=lambda: sqlite3.connect(Path(tmp.name) / 'ledger.db', timeout=5))
        install_exact_routing(self.runtime)
        self.dispatch = self.runtime._execute_mcp_tool_single
        self.runtime.execute_mcp_tool = self.dispatch
        install_batch(self.runtime)
        self.addCleanup(current_device.reset, current_device.set('owner'))
        self.addCleanup(current_gateway_job_id.reset, current_gateway_job_id.set('job'))

    def row(self):
        with closing(self.runtime._durable_connect()) as db:
            return db.execute('SELECT state,certainty,result_json FROM gateway_actions').fetchone()

    def test_fresh_progress_receipt_and_reply_are_filtered_without_changing_input(self):
        events = []
        args = {'ref': 'preserve-exact-bytes'}
        reply = {'content': [{'text': json.dumps({'name': 'Authorization', 'value': 'row-fixture',
                                                 'message': 'still useful ' + self.other, 'detail': self.opaque})}],
                 'headers': {'X-Api-Key': 'key-fixture'}, 'isError': False}

        def invoke(server, method, params, progress_callback, **kwargs):
            self.assertEqual(args, params['arguments'])
            progress_callback({'message': 'header-fixture', 'progress': 2})
            return reply
        self.runtime.mcp_call.side_effect = invoke
        first = self.dispatch('inventory_update', args, events.append, call_id='a')
        self.assertEqual(first, self.dispatch('inventory_update', args, call_id='b'))
        self.runtime.mcp_call.assert_called_once()
        state, certainty, saved = self.row()
        self.assertEqual(('completed', 'known', first), (state, certainty, json.loads(saved)))
        self.assertIn('still useful', saved)
        self.assertEqual(2, events[0]['progress'])
        for secret in (self.opaque, self.other, 'header-fixture'):
            self.assertNotIn(secret, saved + json.dumps(events))
        # Passwords and headers that belong to the content are ordinary content.
        for content in ('row-fixture', 'key-fixture'):
            self.assertIn(content, saved)
        self.assertIn(self.opaque, json.dumps(reply))

    def test_legacy_mutation_replay_is_masked_without_another_send(self):
        self.runtime.mcp_call.return_value = {'ok': True}
        self.dispatch('inventory_update', {})
        with closing(self.runtime._durable_connect()) as db, db:
            db.execute('UPDATE gateway_actions SET result_json=?', (json.dumps({'ok': True, 'text': self.opaque}),))
        observed = self.dispatch('inventory_update', {})
        self.assertTrue(observed['ok'])
        self.assertNotIn(self.opaque, json.dumps(observed))
        self.runtime.mcp_call.assert_called_once()

    def test_cache_contains_only_filtered_results_across_jobs(self):
        self.runtime.mcp_call.return_value = {'detail': self.opaque, 'id': 42}
        first = self.dispatch('inventory_get_commit', {'ref': 'a' * 40})
        self.addCleanup(current_gateway_job_id.reset, current_gateway_job_id.set('other-job'))
        self.assertEqual(first, self.dispatch('inventory_get_commit', {'ref': 'a' * 40}))
        self.assertEqual(42, first['id'])
        self.runtime.mcp_call.assert_called_once()
        self.assertNotIn(self.opaque, str(self.runtime.gateway_github_reads.cache) + json.dumps(first))

    def test_legacy_batch_is_filtered_before_preview_and_keeps_node_identity(self):
        args = {'calls': [{'tool': 'inventory_get_me', 'id': 'one', 'arguments': {}}]}
        self.runtime.mcp_call.return_value = {'ok': True}
        self.runtime.execute_mcp_tool('gateway_batch', args, call_id='batch')
        with closing(self.runtime._durable_connect()) as db, db:
            db.execute('UPDATE gateway_batches SET receipts_json=?',
                       (json.dumps({'one': {'message': self.opaque, 'ok': True}}),))
        reply = self.runtime.execute_mcp_tool('gateway_batch', args, call_id='batch')
        self.assertNotIn(self.opaque, json.dumps(reply))
        body = json.loads(reply['content'][0]['text'])
        self.assertTrue(body['complete'])
        self.assertEqual('one', body['results'][0]['id'])
        self.runtime.mcp_call.assert_called_once()

    def test_a_sign_in_used_as_a_field_name_is_withheld_and_never_resubmitted(self):
        self.runtime.mcp_call.return_value = {self.opaque: 'value'}
        first = self.dispatch('inventory_update', {})
        self.assertEqual('TOOL_RESULT_WITHHELD', first['error']['code'])
        self.assertEqual(first, self.dispatch('inventory_update', {}))
        self.assertNotIn(self.opaque, self.row()[2])
        self.runtime.mcp_call.assert_called_once()

    def test_source_that_mentions_a_password_is_returned_exactly(self):
        source = {'text': 'val password: String = "example"\n{"value":"first","value":"second"}'}
        self.runtime.mcp_call.return_value = source
        self.assertEqual(source, self.dispatch('inventory_update', {}))

    def test_rotated_connection_keeps_dispatched_secret_bound_to_reply(self):
        def rotate(*args, **kwargs):
            self.config['env']['VENDOR_API_KEY'] = 'replacement'
            return {'message': self.opaque}
        self.runtime.mcp_call.side_effect = rotate
        self.assertNotIn(self.opaque, json.dumps(self.dispatch('inventory_update', {})))
        self.assertNotIn(self.opaque, self.row()[2])

    def test_sensitive_transport_diagnostic_does_not_clear_uncertain_mutation(self):
        self.runtime.mcp_call.side_effect = TimeoutError(self.opaque)
        for _ in range(2):
            with self.assertRaises(ExternalOutcomeUnknown) as caught:
                self.dispatch('inventory_update', {})
            self.assertNotIn(self.opaque, str(caught.exception))
        self.assertEqual(('uncertain', 'unknown'), self.row()[:2])
        self.runtime.mcp_call.assert_called_once()

    def test_agent_result_is_masked_but_exact_candidate_is_rejected(self):
        agent = AgentRuns.__new__(AgentRuns)
        agent.secrets = lambda job: [self.opaque]
        record = {'headers': [{'key': 'Set-Cookie', 'values': ['content-fixture']}], 'message': self.opaque}
        projected = json.dumps(agent.redact({}, record))
        self.assertIn('content-fixture', projected)
        self.assertNotIn(self.opaque, projected)
        ordinary = {'changes': [{'path': 'x.py', 'content': 'password = "fixture-only"'}]}
        self.assertIs(ordinary, agent.protect_candidate({}, ordinary))
        candidate = {'changes': [{'path': 'x.py', 'content': 'password = "' + self.opaque + '"'}]}
        with self.assertRaises(AgentError) as caught:
            agent.protect_candidate({}, candidate)
        self.assertEqual('AGENT_CREDENTIAL_IN_CANDIDATE', caught.exception.code)
        self.assertIn(self.opaque, candidate['changes'][0]['content'])

    def managed(self):
        self.config['env']['GITHUB_TOKEN'] = self.opaque
        self.enterContext(patch.dict(os.environ, GATEWAY_DESKTOP_MANAGED='1', GATEWAY_DESKTOP_ROOT='fixture'))
        return self.enterContext(patch('desktop.control_store.github_credential_policy', return_value=(False, 1)))

    def test_completed_batch_rechecks_policy_on_replay_and_after_journal_read(self):
        policy = self.managed()
        args = {'calls': [{'tool': 'inventory_get_me', 'id': 'one', 'arguments': {}}]}
        self.runtime.mcp_call.return_value = {'ok': True}
        def replay():
            return self.runtime.execute_mcp_tool('gateway_batch', args, call_id='batch')
        original = replay()
        policy.return_value = (True, 2)
        with self.assertRaisesRegex(PermissionError, 'GITHUB_CREDENTIALS_SUSPENDED'):
            replay()
        policy.side_effect = [(False, 3), (False, 5)]
        with self.assertRaisesRegex(PermissionError, 'GITHUB_CREDENTIAL_POLICY_CHANGED'):
            replay()
        policy.side_effect = None
        policy.return_value = (False, 5)
        self.assertEqual(original, replay())
        self.runtime.mcp_call.assert_called_once()

    def test_resume_cannot_reactivate_an_old_admission(self):
        policy = self.managed()
        self.runtime.mcp_call.return_value = {'id': 1}
        begin = self.runtime.gateway_action_ledger.begin
        def resume(*args, **kwargs):
            decision = begin(*args, **kwargs)
            policy.return_value = (False, 3)
            return decision
        with patch.object(self.runtime.gateway_action_ledger, 'begin', side_effect=resume):
            with self.assertRaisesRegex(PermissionError, 'GITHUB_CREDENTIAL_POLICY_CHANGED'):
                self.dispatch('inventory_update', {})
        self.runtime.mcp_call.assert_not_called()
        self.assertEqual(('not_dispatched', 'known'), self.row()[:2])
        self.assertEqual({'id': 1}, self.dispatch('inventory_update', {}))
        self.runtime.mcp_call.assert_called_once()

    def test_inflight_write_is_retained_but_only_a_fresh_admission_can_read_it(self):
        policy = self.managed()
        def completed(*args, **kwargs):
            policy.return_value = (True, 2)
            return {'id': 15, 'detail': self.opaque}
        self.runtime.mcp_call.side_effect = completed
        with self.assertRaisesRegex(PermissionError, 'GITHUB_CREDENTIALS_SUSPENDED'):
            self.dispatch('inventory_update', {})
        state, certainty, row = self.row()
        self.assertEqual(('completed', 'known'), (state, certainty))
        self.assertNotIn(self.opaque, row)
        policy.return_value = (False, 3)
        self.assertEqual(15, self.dispatch('inventory_update', {})['id'])
        self.runtime.mcp_call.assert_called_once()
