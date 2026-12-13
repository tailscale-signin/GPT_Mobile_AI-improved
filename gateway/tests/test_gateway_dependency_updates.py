"""Actual offline resolver and compatibility execution through production ownership."""
import copy
import json
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

import test_gateway_workspace_checks as fixture
from v14.engineering import EngineeringStore
from v14.engineering_artifacts import EngineeringArtifacts
from v14.engineering_backend import blob_sha
from v14.engineering_validation import validate, verify_full_validation
from v14.engineering_validation_resources import owner_scope
from v14.engineering_workspace import record_model_exposure
from v14.engineering_workspace_checks import retained_candidate


class DependencyUpdateTests(unittest.TestCase):
    setUp = fixture.WorkspaceChecksTests.setUp
    execute = fixture.WorkspaceChecksTests.execute
    action = fixture.WorkspaceChecksTests.action
    write_policy = fixture.WorkspaceChecksTests.write_policy
    enable_private_artifacts = fixture.WorkspaceChecksTests.enable_private_artifacts

    def candidate(self, *, resolver_suffix='', compatibility_suffix=''):
        source = Path(self.policy['mirror']).parent
        manifest, lock = '{"dependency": "1"}\n', '{"resolved": "1"}\n'
        # The fixture declares exact Git blob and resolver-output bytes. Native
        # Windows newline conversion must not change those declared identities.
        (source / 'package.json').write_bytes(manifest.encode('utf-8'))
        (source / 'package-lock.json').write_bytes(lock.encode('utf-8'))
        subprocess.run(['git', '-C', str(source), 'add', 'package.json', 'package-lock.json'], check=True, capture_output=True)
        subprocess.run(['git', '-C', str(source), '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                        '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Dependency fixture'], check=True, capture_output=True)
        self.head = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
        self.job['data']['head_sha'] = self.head
        resolver = ('import json; from pathlib import Path; '
                    'manifest=json.loads(Path("package.json").read_text()); '
                    'Path("package-lock.json").write_bytes((json.dumps({"resolved":manifest["dependency"]})+"\\n").encode("utf-8"))')
        compatibility = ('import json; from pathlib import Path; '
                         'assert json.loads(Path("package-lock.json").read_text())["resolved"] == '
                         'json.loads(Path("package.json").read_text())["dependency"]; '
                         'assert Path("file.py").read_text() == "answer = 1\\n"')
        self.policy['commands'] = [[sys.executable, '-c', resolver + resolver_suffix],
                                   [sys.executable, '-c', compatibility + compatibility_suffix]]
        self.policy['dependency_updates'] = [{'id': 'dependency-lock', 'manifests': ['package.json'],
            'lockfiles': ['package-lock.json'], 'resolver_index': 0, 'compatibility_indices': [1]}]
        self.write_policy()
        sources = {'file.py': 'answer = 1\n', 'package.json': manifest, 'package-lock.json': lock}
        self.job['data'].update(tree={path: dict(mode='100644', sha=blob_sha(text)) for path, text in sources.items()},
            files={path: dict(content=text, sha=blob_sha(text), preview_characters=0) for path, text in sources.items()})
        record_model_exposure(self.job['data'], {'messages': [{'content': json.dumps({'evidence': {
            'head_sha': self.head, 'files': {path: dict(sha=blob_sha(text), content=text) for path, text in sources.items()}}})}]})
        self.store = self.enable_private_artifacts()
        proposal = {'changes': [dict(path='package.json', expected_blob_sha=blob_sha(manifest), content='{"dependency": "2"}\n')]}
        result = self.action(action='check', check_index=1, proposal=proposal)
        self.assertEqual('FAILED', result['status'])
        return dict(action='dependency_update', operation='resolve', update_id='dependency-lock',
                    candidate_check_id=result['check_id'], attempt_id='resolution-1')

    def durable(self):
        self.job.update(state='IMPLEMENT', revision=0, _execution_lease='original-lease', _owner_epoch=1)
        def seed(db):
            db.execute('UPDATE engineering_jobs SET data=?,lease=? WHERE id=?',
                       (json.dumps(self.job), self.job['_execution_lease'], self.job['id']))
            db.execute('INSERT INTO engineering_owner_epochs VALUES(?,?)', (self.job['id'], 1))
        self.store.tx(seed)

    def reopen(self):
        self.store = EngineeringStore(self.store.runtime)
        self.backend.private_artifacts = EngineeringArtifacts(self.store)
        self.job = self.store.tx(lambda db: json.loads(db.execute('SELECT data FROM engineering_jobs WHERE id=?',
                                                                (self.job['id'],)).fetchone()[0]))

    def test_resolver_produces_lockfile_and_checks_exact_combined_candidate(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            self.durable()
            with owner_scope(self.store, self.job):
                result = self.action(**action)
            self.assertEqual('READY_FOR_REVIEW', result['state'])
            self.assertEqual(['package-lock.json'], result['generated_lockfile_changes'])
            self.assertTrue(result['full_validation_required'])
            self.assertFalse(result['publication_authority'])
            combined = retained_candidate(self.backend, self.job, result['candidate_check_id'])
            self.assertEqual({'package.json', 'package-lock.json'}, {row['path'] for row in combined})
            self.assertEqual('{"resolved": "2"}\n', next(row['content'] for row in combined if row['path'] == 'package-lock.json'))
            self.assertEqual(3, len(self.calls))
            self.reopen()
            replay = self.action(**action)
            self.assertEqual(result, replay)
            self.assertEqual(3, len(self.calls))
            with owner_scope(self.store, self.job):
                final = validate(self.job, combined)
            self.assertEqual('PASSED', final['status'])
            self.assertEqual(2, verify_full_validation(self.job, combined, final)['command_count'])
            incomplete = copy.deepcopy(final)
            incomplete['commands'][1].pop('dependency_candidate_integrity')
            with self.assertRaisesRegex(ValueError, 'Every command must preserve'):
                verify_full_validation(self.job, combined, incomplete)
            final['commands'][0].pop('dependency_resolution')
            with self.assertRaisesRegex(ValueError, 'lockfiles have not been verified'):
                verify_full_validation(self.job, combined, final)
        self.assertEqual('{"resolved": "1"}\n', (Path(self.policy['mirror']).parent / 'package-lock.json').read_text())

    def test_reopen_after_resolution_resumes_compatibility_without_regenerating(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            self.durable()
            with owner_scope(self.store, self.job), patch('v14.engineering_workspace_checks.act', side_effect=InterruptedError('before compatibility')):
                with self.assertRaises(InterruptedError):
                    self.action(**action)
            self.assertEqual(2, len(self.calls))
            self.reopen()
            self.assertEqual('GENERATED', next(iter(self.job['data']['workspace_dependency_updates'].values()))['state'])
            with owner_scope(self.store, self.job):
                result = self.action(**action)
            self.assertEqual('READY_FOR_REVIEW', result['state'])
            self.assertEqual(3, len(self.calls))

    def test_unknown_resolver_outcome_blocks_replacement_attempts(self):
        from v14.engineering_branch_review import has_open_leases
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            self.durable()
            with patch('v14.workspace_dependency_updates.validate', side_effect=TimeoutError('resolver outcome unknown')):
                with self.assertRaises(TimeoutError):
                    self.action(**action)
            self.reopen()
            result = self.action(**action)
            self.assertEqual('RECONCILIATION_REQUIRED', result['state'])
            self.assertTrue(has_open_leases(self.job['data']))
            with self.assertRaisesRegex(ValueError, 'Reconcile the previous resolver outcome'):
                self.action(**dict(action, attempt_id='replacement'))
            self.store.tx(lambda db: db.execute('INSERT INTO engineering_validation_resources VALUES(?,?,?,?,?)',
                ('physical-fixture', self.job['id'], self.job['principal'], 'DISPATCH_PENDING', '{}')))
            still_pending = self.action(**dict(action, operation='reconcile'))
            self.assertEqual('RECONCILIATION_REQUIRED', still_pending['state'])
            self.store.tx(lambda db: db.execute("UPDATE engineering_validation_resources SET state='RETIRED' WHERE id='physical-fixture'"))
            retired = self.action(**dict(action, operation='reconcile'))
            self.assertEqual('RETIRED_UNVERIFIED', retired['state'])
            self.assertFalse(has_open_leases(self.job['data']))
            self.assertNotIn('candidate_check_id', retired)
            with owner_scope(self.store, self.job):
                retried = self.action(**dict(action, attempt_id='replacement'))
            self.assertEqual('READY_FOR_REVIEW', retried['state'])
        self.assertEqual(3, len(self.calls))

    def test_full_validation_rejects_a_manifest_with_unresolved_lock_drift(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            changes = retained_candidate(self.backend, self.job, action['candidate_check_id'])
            result = validate(self.job, changes)
            self.assertEqual('FAILED', result['status'])
            self.assertEqual('LOCKFILE_DRIFT', result['commands'][0]['dependency_resolution']['status'])
            with self.assertRaises(ValueError):
                verify_full_validation(self.job, changes, result)

    def test_resolver_cannot_change_manifest_and_compatibility_failure_stays_failed(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate(resolver_suffix='; Path("package.json").write_text("{}")')
            with self.assertRaisesRegex(ValueError, 'changed an admitted manifest'):
                self.action(**action)
            self.assertNotIn('generated_candidate_check_id', next(iter(self.job['data']['workspace_dependency_updates'].values())))

    def test_failed_compatibility_does_not_return_ready_or_repeat_the_resolver(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate(compatibility_suffix='; raise ValueError("incompatible")')
            result = self.action(**action)
            self.assertEqual('FAILED', result['state'])
            self.assertEqual('COMPATIBILITY_CHECK_FAILED', result['failure'])
            self.assertNotIn('candidate_check_id', result)
            self.assertEqual(result, self.action(**action))
        self.assertEqual(3, len(self.calls))

    def test_compatibility_cannot_pass_after_rewriting_candidate_dependencies(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate(compatibility_suffix='; Path("package-lock.json").write_text("{}")')
            result = self.action(**action)
            self.assertEqual('FAILED', result['state'])
            self.assertEqual('COMPATIBILITY_CHECK_FAILED', result['failure'])
            self.assertNotIn('candidate_check_id', result)
            check = self.job['data']['workspace_checks'][result['compatibility_checks'][0]['check_id']]
            self.assertEqual('FAILED', check['status'])
            self.assertEqual(result, self.action(**action))
        self.assertEqual(3, len(self.calls))

    def test_parallel_compatibility_retains_integrity_for_each_separate_checkout(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            result = self.action(**self.candidate())
            changes = retained_candidate(self.backend, self.job, result['candidate_check_id'])
            self.policy['commands'].append(list(self.policy['commands'][1]))
            self.policy['commands'][1][-1] += '; Path("package-lock.json").write_text("{}")'
            self.policy['parallel_command_groups'] = [[1, 2]]
            self.write_policy()
            self.job['request']['execution_mode'] = 'full'
            self.job['data']['integration_batch'] = {'controls': {'local_validation_workers': 2}}
            final = validate(self.job, changes)
            self.assertEqual('FAILED', final['status'])
            self.assertEqual(2, final['validation_workers'])
            self.assertTrue(all(row['exit_code'] == 0 for row in final['commands']))
            self.assertEqual(['INTACT', 'DEPENDENCY_INPUT_DRIFT', 'INTACT'],
                [row['dependency_candidate_integrity'][0]['status'] for row in final['commands']])
            with self.assertRaises(ValueError):
                verify_full_validation(self.job, changes, final)

    def test_recipe_changes_and_worker_scope_cannot_acquire_resolver_authority(self):
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            listed = self.action(action='dependency_update')
            self.assertEqual('dependency-lock', listed['recipes'][0]['id'])
            self.job['_workspace_scoped_worker'] = True
            with self.assertRaises(PermissionError):
                self.action(**action)
            self.job.pop('_workspace_scoped_worker')
            self.policy['dependency_updates'][0]['lockfiles'].append('other.lock')
            self.policy_path.write_text(json.dumps({'owner/repo': self.policy}))
            with self.assertRaisesRegex(ValueError, 'unchanged admitted host policy'):
                self.action(**action)
        self.assertEqual(1, len(self.calls))

    def test_branch_refresh_protects_resolver_paths_and_retires_revision_bound_candidates(self):
        from v14.engineering_backend import safe_path
        from v14.engineering_branch_review import protected_paths, invalidate
        with patch('v14.engineering_source.prepare_source'), patch('v14.engineering_validation.run_bounded', side_effect=self.execute):
            action = self.candidate()
            self.action(**action)
            self.job['data']['files'] = {}
            self.assertIn('package-lock.json', protected_paths(self.job, safe_path))
            before = self.job['data']['workspace_check_executions']
            invalidate(self.job['data'], adopted=True)
            self.assertNotIn('workspace_dependency_updates', self.job['data'])
            self.assertNotIn('workspace_checks', self.job['data'])
            self.assertEqual(before, self.job['data']['workspace_check_executions'])


if __name__ == '__main__':
    unittest.main()
