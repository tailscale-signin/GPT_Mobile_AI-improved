"""Execute combined implementation/test candidates through the real validator."""
import copy
import json
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

import test_gateway_workspace_checks as fixture
from v14.engineering_backend import blob_sha
from v14.engineering_workspace import record_model_exposure
from v14.engineering_workspace_checks import retained_candidate
from v14.workspace_workers import advance


class TestUpdateTests(unittest.TestCase):
    setUp = fixture.WorkspaceChecksTests.setUp
    execute = fixture.WorkspaceChecksTests.execute
    action = fixture.WorkspaceChecksTests.action
    write_policy = fixture.WorkspaceChecksTests.write_policy
    enable_private_artifacts = fixture.WorkspaceChecksTests.enable_private_artifacts

    def candidate(self):
        source = Path(self.policy['mirror']).parent
        test = 'import unittest\nfrom file import answer\nclass AnswerTest(unittest.TestCase):\n    def test_answer(self):\n        self.assertEqual(1, answer)\n'
        (source / 'test_file.py').write_text(test)
        subprocess.run(['git', '-C', str(source), 'add', 'test_file.py'], check=True, capture_output=True)
        subprocess.run(['git', '-C', str(source), '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                        '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Test fixture'], check=True, capture_output=True)
        self.head = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
        self.job['data']['head_sha'] = self.head
        self.policy['commands'][1] = [sys.executable, '-m', 'unittest', 'test_file']
        self.write_policy()
        sources = {'file.py': 'answer = 1\n', 'test_file.py': test}
        self.job['data'].update(tree={path: dict(mode='100644', sha=blob_sha(text)) for path, text in sources.items()},
            files={path: dict(content=text, sha=blob_sha(text), preview_characters=0) for path, text in sources.items()})
        record_model_exposure(self.job['data'], {'messages': [{'content': json.dumps({'evidence': {
            'head_sha': self.head, 'files': {path: dict(sha=blob_sha(text), content=text) for path, text in sources.items()}}})}]})
        self.enable_private_artifacts()
        proposal = {'changes': [dict(path='file.py', expected_blob_sha=blob_sha(sources['file.py']), content='answer = 2\n')]}
        receipt = self.action(action='check', check_index=1, proposal=proposal)
        self.assertEqual('FAILED', receipt['status'])
        selected = self.action(action='affected_tests', candidate_check_id=receipt['check_id'])
        return dict(action='test_update', candidate_check_id=receipt['check_id'], selection_id=selected['selection_id'],
                    check_index=1, proposal={'changes': [dict(path='test_file.py', expected_blob_sha=blob_sha(test),
                        edits=[{'old': 'self.assertEqual(1, answer)', 'new': 'self.assertEqual(2, answer)'}])]})

    def test_updates_preserve_implementation_and_execute_combined_bytes(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            before = retained_candidate(self.backend, self.job, action['candidate_check_id'])
            result = self.action(**action)
            self.assertEqual('PASSED', result['status'])
            changes = retained_candidate(self.backend, self.job, result['check_id'])
            self.assertEqual(before[0], next(row for row in changes if row['path'] == 'file.py'))
            self.assertEqual(['test_file.py'], result['test_update']['updated_test_paths'])
            self.assertFalse(result['complete_validation'])
            self.assertEqual('NOT_ESTABLISHED', result['test_update']['behavior_coverage'])
            self.job = copy.deepcopy(self.job)
            replay = self.action(**action)
        self.assertEqual(result, replay)
        self.assertEqual(2, len(self.calls))
        self.assertEqual('answer = 1\n', (Path(self.policy['mirror']).parent / 'file.py').read_text())

    def test_changed_selection_production_edits_or_non_test_command_cannot_run(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            count = len(self.calls)
            bad = copy.deepcopy(action)
            bad['proposal']['changes'][0] = dict(path='file.py', expected_blob_sha=blob_sha('answer = 1\n'), content='answer = 3\n')
            for candidate in (dict(action, selection_id='f' * 64), dict(action, check_index=0), bad):
                with self.subTest(candidate=candidate), self.assertRaises(ValueError):
                    self.action(**candidate)
                self.assertEqual(count, len(self.calls))

    def test_test_update_cannot_select_companion_extension_or_dispatch_another_check(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            retained = copy.deepcopy(self.job['data']['workspace_checks'])
            executions = self.job['data']['workspace_check_executions']
            for extension in (True, False):
                with self.subTest(extend_candidate=extension), self.assertRaisesRegex(ValueError, 'never both'):
                    self.action(**dict(action, extend_candidate=extension))
                self.assertEqual(retained, self.job['data']['workspace_checks'])
                self.assertEqual(executions, self.job['data']['workspace_check_executions'])
                self.assertEqual(1, len(self.calls))

    def test_test_worker_cannot_edit_production_or_use_unbound_patch_action(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
        from unittest.mock import Mock
        self.backend.model = Mock(return_value={'workspace_action': dict(action, action='run_test', head_sha=self.head)})
        with self.assertRaisesRegex(ValueError, 'test worker proposes only test updates'):
            advance(self.backend, self.job, dict(worker_id='tests', role='test worker', objective='Update affected tests',
                paths=['file.py', 'test_file.py']))
        worker = self.job['data']['workspace_workers']['tests']
        self.assertEqual('RELEASED', worker['write_lease']['state'])
        self.assertEqual('ACTION_FAILED', worker['state'])
        self.assertEqual(1, len(self.calls))

    def test_overlapping_existing_test_changes_require_explicit_reconciliation(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            self.action(**action)
            combined = next(row for row in self.job['data']['workspace_checks'].values() if row.get('test_update'))
            selection = self.action(action='affected_tests', candidate_check_id=combined['check_id'])
            with self.assertRaisesRegex(ValueError, 'already changes these tests'):
                self.action(**dict(action, candidate_check_id=combined['check_id'], selection_id=selection['selection_id']))
        self.assertEqual(2, len(self.calls))


if __name__ == '__main__':
    unittest.main()
