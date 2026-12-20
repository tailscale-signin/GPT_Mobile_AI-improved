"""Exercise the real engineering selector, action verifier and recorded stall guard."""
import json
from pathlib import Path
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import Mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering_backend import GitHubEngineeringBackend, blob_sha
from v14.engineering_recovery import record_workspace_progress


class PageRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.head = 'a' * 40
        self.backend = GitHubEngineeringBackend(SimpleNamespace())
        self.backend.identity = Mock()
        self.backend.model = Mock()
        self.backend.record_evidence = Mock()
        self.backend.api = Mock(side_effect=AssertionError('must reuse pinned local bytes'))
        text = ''.join(f'row {i}\n' for i in range(240))
        blob = blob_sha(text)
        self.job = dict(revision=1, request=dict(repository='owner/repo', next_action_policy='ACTIVE',
                        execution_binding_id='bound', acceptance=[{'id': i} for i in range(8)]),
                        data=dict(head_sha=self.head, files={'file': {'sha': blob, 'content': text}}, plan={},
                                  tree={f'file{i or ""}': dict(mode='100644', sha=blob) for i in range(120)}))
        self.read = dict(action='read', path='file', head_sha=self.head, start_line=1, line_count=40)

    def step(self, action):
        self.backend.model.return_value = {'workspace_action': action}
        output = self.backend.step(self.job, 'IMPLEMENT')
        self.job['data'].update(output)
        self.blocked = record_workspace_progress(self.job, output)
        self.job['revision'] += 1
        return output['workspace_receipts'][-1]

    def repeat(self, action):
        for _ in range(3):
            self.step(action)
        self.job = json.loads(json.dumps(self.job))

    def test_repeated_page_advances_in_one_slot_only_after_new_bound_evidence(self):
        self.repeat(self.read)
        receipt = self.step(self.read)
        self.assertEqual((41, 80), (receipt['start_line'], receipt['end_line']))
        self.assertEqual('row 40', receipt['content'].splitlines()[0])
        self.assertEqual(4, self.job['data']['workspace_iterations'])
        self.assertEqual(4, self.backend.model.call_count)
        self.assertEqual(4, self.backend.identity.call_count)
        self.assertEqual(4, self.job['data']['workspace_source_reads']['total'])
        recovery = self.backend.record_evidence.call_args.args[1]['page_recovery']
        self.assertFalse(recovery['completion_authority'])
        self.assertFalse(self.blocked)
        self.assertEqual(0, self.job['data']['substantive_progress']['without_progress'])
        self.assertNotIn('source_exposure', self.job['data']['files']['file'])
        self.repeat(self.read)
        self.assertEqual(1, self.step(self.read)['start_line'])
        for _ in range(2):
            self.step(self.read)
        self.assertTrue(self.blocked)

    def test_accepted_requirements_and_paths_can_advance_without_reading_new_source(self):
        for kind, position in [('requirements', 4), ('paths', 80)]:
            action = dict(action=kind, head_sha=self.head)
            self.repeat(action)
            result = self.step(action)
            self.assertEqual(result['total'] - position, len(result[kind]))
            self.assertIsNone(result['next_offset'])
            self.assertEqual('NEW_OBSERVATION', self.job['data']['substantive_progress']['last_outcome'])

    def test_changed_binding_shadow_mode_changed_request_or_exhausted_page_do_not_redirect(self):
        for change in ({'next_action_policy': 'SHADOW'}, {'next_action_policy': 'LEGACY'},
                       {'execution_binding_id': 'other'}):
            with self.subTest(change=change):
                self.repeat(self.read)
                old = dict(self.job['request'])
                self.job['request'].update(change)
                self.assertEqual(1, self.step(self.read)['start_line'])
                self.job['request'] = old
        self.repeat(self.read)
        self.assertEqual(2, self.step(dict(self.read, start_line=2))['start_line'])
        last = dict(self.read, start_line=240)
        self.repeat(last)
        self.assertEqual(240, self.step(last)['start_line'])
        with self.assertRaisesRegex(ValueError, 'pinned head'):
            self.step(dict(self.read, head_sha='b' * 40))

    def test_iteration_budget_still_blocks_recovery(self):
        self.repeat(self.read)
        self.job['data']['workspace_iterations'] = 120
        with self.assertRaisesRegex(ValueError, 'iteration allowance'):
            self.step(self.read)
        self.assertEqual(3, len(self.job['data']['workspace_receipts']))
