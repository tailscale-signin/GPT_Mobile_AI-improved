"""Real Git fixtures exercised through the production workspace dispatcher."""
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from v14.engineering import EngineeringService, EngineeringStore
from v14.engineering_workspace import act
from v14.execution_binding import fingerprint
from v14 import workspace_git


class NativeGitWorkspaceTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / 'source'
        self.source.mkdir()
        self.git('init', '--quiet', '-b', 'main')
        self.git('config', 'user.name', 'Fixture')
        self.git('config', 'user.email', 'fixture@localhost')
        (self.source / 'a.txt').write_text('base\n')
        self.git('add', '.')
        self.git('commit', '--quiet', '-m', 'base')
        self.base = self.git('rev-parse', 'HEAD')
        self.git('checkout', '--quiet', '-b', 'feature')
        (self.source / 'feature.txt').write_text('feature\n')
        self.git('add', '.')
        self.git('commit', '--quiet', '-m', 'feature')
        self.head = self.git('rev-parse', 'HEAD')
        self.git('checkout', '--quiet', 'main')
        (self.source / 'target.txt').write_text('target\n')
        self.git('add', '.')
        self.git('commit', '--quiet', '-m', 'target')
        self.target = self.git('rev-parse', 'HEAD')
        self.mirror = self.root / 'mirror.git'
        subprocess.run(['git', 'clone', '--bare', str(self.source), str(self.mirror)], check=True, capture_output=True)
        subprocess.run(['git', '--git-dir=' + str(self.mirror), 'remote', 'set-url', 'origin',
                        'https://github.com/owner/repo.git'], check=True, capture_output=True)
        self.cancel = threading.Event()
        self.revoked = False
        self.refs = {'feature': self.head, 'main': self.target}
        runtime = SimpleNamespace(LLAMA_BASE='http://localhost:8080', GATEWAY_DURABLE_JOBS=True,
                                  durable_job_initialized=True, durable_job_lock=threading.RLock(),
                                  _durable_connect=lambda: sqlite3.connect(self.root / 'jobs.db'))
        self.store = EngineeringStore(runtime)
        self.backend = SimpleNamespace(cancellation=lambda job: self.cancel, token=lambda: 'fixture-token',
                                       root=lambda job: '/repos/owner/repo',
                                       ref=lambda job, branch: self.refs[branch], api=Mock(side_effect=self.api))
        self.service = EngineeringService(self.store, self.backend)
        self.service.capabilities._probe = lambda route, model: {
            'requested_model_id': model, 'reported_model_id': model, 'limits_verified': True,
            'context_tokens': 32768, 'max_output_tokens': 32768, 'model_revision': None,
            'template_digest': None, 'capability_revision': fingerprint([route, model]),
            'supported': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']}
        binding = self.service.prepare_binding('owner', {
            'profile_uid': 'profile', 'profile_revision': 'revision', 'provider_connection_id': 'connection',
            'provider_connection_revision': 'revision', 'provider_kind': 'LLAMA',
            'configured_endpoint': runtime.LLAMA_BASE, 'requested_model_id': 'local',
            'generation_parameters': {}, 'privacy_scope': 'private', 'tool_owner': 'GATEWAY',
            'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']})
        request = {'repository': 'owner/repo', 'branch': 'feature', 'base': 'main', 'objective': 'Repair source',
                   'model': 'local', 'profile_id': 'profile', 'request_id': 'initial', 'chat_id': 12,
                   'execution_binding_id': binding['binding']['binding_id'],
                   'acceptance': [{'id': 'repair', 'paths': ['a.txt'], 'checks': ['tests']}]}
        created = self.store.create('owner', request)
        first, lease, _ = self.store.claim(created['id'])
        self.policy_sha = hashlib.sha256(b'{}').hexdigest()
        first['data'].update(head_sha=self.head, tree=self.tree(self.head), files={},
                             admission={'policy_sha256': self.policy_sha})
        self.store.complete(first, lease, 'IMPLEMENT', {})
        self.job, self.lease, _ = self.store.claim(created['id'])
        self.service.validate_execution = self.authorize
        self.sequence = 0
        for target in ('v14.workspace_git.load_policy', 'v14.engineering_source.load_policy',
                       'v14.engineering_workspace_checks.load_policy'):
            patcher = patch(target, return_value=({}, self.mirror, None, [], []))
            patcher.start()
            self.addCleanup(patcher.stop)

    def git(self, *args, cwd=None):
        return subprocess.run(['git', *args], cwd=cwd or self.source, check=True, capture_output=True).stdout.decode().strip()

    def tree(self, head):
        rows = {}
        for row in self.git('ls-tree', '-r', head).splitlines():
            metadata, path = row.split('\t', 1)
            mode, _, sha = metadata.split()
            rows[path] = {'sha': sha, 'mode': mode}
        return rows

    def api(self, path, **kwargs):
        head = path.rsplit('/', 1)[-1]
        return {'sha': head, 'tree': {'sha': self.git('rev-parse', head + '^{tree}')}}

    def authorize(self, job):
        self.store.assert_claim(job)
        self.store.assert_intent(job)
        if self.revoked:
            raise PermissionError('Revoked')

    def invoke(self, action='git_merge', operation_id='operation', *, request_id=None, **kwargs):
        self.sequence += 1
        command = request_id or 'command-' + str(self.sequence)
        self.job['_workspace_user_command_id'] = command
        try:
            return act(self.backend, self.job, dict(action=action, operation_id=operation_id,
                      request_id=command, head_sha=self.head, **kwargs))
        finally:
            self.job.pop('_workspace_user_command_id', None)

    def start(self, action='git_merge', operation_id='operation', **kwargs):
        return self.invoke(action, operation_id, target_sha=self.target, target_branch='main',
                           **({'upstream_sha': self.base} if action == 'git_rebase' else {}), **kwargs)

    def checkout(self, operation_id='operation'):
        return workspace_git._root(self.mirror, self.job, operation_id) / 'checkout'

    def conflict(self):
        for branch, text in [('feature', 'feature\n'), ('main', 'main\n')]:
            self.git('checkout', '--quiet', branch)
            (self.source / 'a.txt').write_text(text)
            self.git('add', '.')
            self.git('commit', '--quiet', '-m', branch + ' conflict')
        self.head, self.target = self.git('rev-parse', 'feature'), self.git('rev-parse', 'main')
        self.refs.update(feature=self.head, main=self.target)
        subprocess.run(['git', '--git-dir=' + str(self.mirror), 'fetch', '--quiet', str(self.source),
                        'feature:refs/heads/feature', 'main:refs/heads/main'], check=True, capture_output=True)
        self.job['data'].update(head_sha=self.head, tree=self.tree(self.head))
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?',
                                           (json.dumps(self.job), self.job['id'])))

    def restart(self):
        self.store.recover()
        self.job, self.lease, _ = self.store.claim(self.job['id'])

    def refresh_feature(self):
        self.head = self.git('rev-parse', 'feature')
        self.refs['feature'] = self.head
        subprocess.run(['git', '--git-dir=' + str(self.mirror), 'fetch', '--quiet', str(self.source),
                        'feature:refs/heads/feature'], check=True, capture_output=True)
        self.job['data'].update(head_sha=self.head, tree=self.tree(self.head))
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?',
                                           (json.dumps(self.job), self.job['id'])))

    def test_merge_creates_private_candidate_and_preserves_mirror_and_remote_source(self):
        mirror_before = self.git('--git-dir=' + str(self.mirror), 'show-ref')
        result = self.start()
        self.assertEqual('COMPLETED', result['state'])
        self.assertEqual([self.head, self.target], self.git('show', '-s', '--format=%P', result['result_sha'],
                                                         cwd=self.checkout()).split())
        imported = self.invoke('git_import')
        self.assertEqual('UNVERIFIED', imported['candidate']['status'])
        self.assertFalse(imported['candidate']['complete_validation'])
        changes = self.service.artifacts.json_value(self.job, imported['candidate']['candidate_ref'])
        self.assertEqual([('target.txt', 'target\n')], [(row['path'], row['content']) for row in changes])
        self.assertEqual(self.head, self.job['data']['head_sha'])
        self.assertEqual(mirror_before, self.git('--git-dir=' + str(self.mirror), 'show-ref'))
        self.assertFalse(result['remote_mutation'])
        self.assertFalse(result['publication_authority'])
        self.assertTrue(all(len(call.args) == 1 for call in self.backend.api.call_args_list))

    def test_rebase_replays_linear_commits_on_exact_target_and_imports_unverified_changes(self):
        result = self.start('git_rebase')
        self.assertEqual('COMPLETED', result['state'])
        self.assertEqual(self.target, self.git('show', '-s', '--format=%P', result['result_sha'], cwd=self.checkout()))
        self.assertEqual('feature', self.git('show', 'HEAD:feature.txt', cwd=self.checkout()))
        self.assertEqual('target', self.git('show', 'HEAD:target.txt', cwd=self.checkout()))
        self.assertNotEqual(self.head, result['result_sha'])
        self.assertEqual('UNVERIFIED', self.invoke('git_import')['candidate']['status'])

    def test_conflicted_merge_restores_owner_then_resolves_and_continues_exact_snapshot(self):
        self.conflict()
        result = self.start()
        self.assertEqual('CONFLICTED', result['state'])
        self.restart()
        current = self.invoke('git_status')
        self.assertEqual(result['observation'], current['observation'])
        conflict = current['observation']['conflicts'][0]
        with self.assertRaises(ValueError):
            self.invoke('git_continue', snapshot_sha256=current['observation']['snapshot_sha256'])
        resolved = self.invoke('git_resolve', snapshot_sha256=current['observation']['snapshot_sha256'],
                              resolutions=[{'path': 'a.txt', 'working_sha256': conflict['working_sha256'],
                                            'content': 'combined\n'}])
        self.assertEqual('AWAITING_CONTINUE', resolved['state'])
        complete = self.invoke('git_continue', snapshot_sha256=resolved['observation']['snapshot_sha256'])
        self.assertEqual('COMPLETED', complete['state'])
        self.assertEqual('combined', self.git('show', 'HEAD:a.txt', cwd=self.checkout()))

    def test_conflicted_rebase_can_be_resolved_and_continued_without_restarting_it(self):
        self.conflict()
        result = self.start('git_rebase')
        self.assertEqual('CONFLICTED', result['state'])
        conflict = result['observation']['conflicts'][0]
        resolved = self.invoke('git_resolve', snapshot_sha256=result['observation']['snapshot_sha256'],
                              resolutions=[{'path': 'a.txt', 'working_sha256': conflict['working_sha256'],
                                            'content': 'rebased\n'}])
        complete = self.invoke('git_continue', snapshot_sha256=resolved['observation']['snapshot_sha256'])
        self.assertEqual('COMPLETED', complete['state'])
        self.assertEqual('rebased', self.git('show', 'HEAD:a.txt', cwd=self.checkout()))
        self.assertEqual('feature', self.git('show', 'HEAD:feature.txt', cwd=self.checkout()))

    def test_abort_restores_exact_source_without_changing_mirror_refs(self):
        self.conflict()
        result = self.start('git_rebase')
        aborted = self.invoke('git_abort', snapshot_sha256=result['observation']['snapshot_sha256'])
        self.assertEqual('ABORTED', aborted['state'])
        self.assertEqual(self.head, self.git('rev-parse', 'HEAD', cwd=self.checkout()))
        self.assertEqual('', self.git('status', '--porcelain', cwd=self.checkout()))
        self.assertEqual('ABORTED', self.start('git_rebase')['state'])

    def test_conflict_source_pages_preserve_exact_snapshot_and_complete_text(self):
        self.conflict()
        started = self.start()
        expected = (self.checkout() / 'a.txt').read_text()
        cursor, pages = 1, []
        while cursor is not None:
            result = self.invoke('git_conflict', path='a.txt', start_line=cursor, line_count=2)
            self.assertEqual(started['observation']['snapshot_sha256'], result['snapshot_sha256'])
            self.assertEqual(hashlib.sha256(expected.encode()).hexdigest(), result['working_sha256'])
            self.assertTrue(result['present'])
            self.assertFalse(result['complete'])
            self.assertLessEqual(len(result['content'].splitlines()), 2)
            self.assertTrue(result['next_line'] is None or result['next_line'] > cursor)
            pages.append(result['content'])
            cursor = result['next_line']
        self.assertEqual(expected, ''.join(pages))
        complete = self.invoke('git_conflict', path='a.txt')
        self.assertTrue(complete['complete'])
        self.assertEqual(expected, complete['content'])
        self.assertEqual(started['observation'], self.invoke('git_status')['observation'])
        for invalid in ({'path': '../a.txt'}, {'path': 'feature.txt'}, {'path': 'a.txt', 'line_count': 201},
                        {'path': 'a.txt', 'start_line': True}):
            with self.assertRaises(ValueError):
                self.invoke('git_conflict', **invalid)

    def test_conflict_read_rechecks_authority_and_rejects_changed_worktree(self):
        self.conflict()
        self.start()
        original = workspace_git._owner
        def revoked_after_admission(backend, job):
            result = original(backend, job)
            self.revoked = True
            return result
        with patch.object(workspace_git, '_owner', side_effect=revoked_after_admission):
            with self.assertRaises(PermissionError):
                self.invoke('git_conflict', path='a.txt')
        self.revoked = False
        (self.checkout() / 'a.txt').write_text('unapproved edit\n')
        with self.assertRaises(ValueError):
            self.invoke('git_conflict', path='a.txt')

    def test_waiting_job_can_observe_and_abort_retained_conflict_without_new_transformation(self):
        self.conflict()
        started = self.start()
        job_id = self.job['id']
        self.store.complete(self.job, self.lease, 'NEEDS_INPUT', {})
        self.service.evidence_access = lambda principal, identifier: self.store.get(identifier, principal)
        for action in ('git_status', 'git_abort'):
            current = self.store.get(job_id)
            arguments = {'operation_id': 'operation'}
            if action == 'git_abort':
                arguments['snapshot_sha256'] = started['observation']['snapshot_sha256']
            payload = {'command_id': 'waiting-' + action, 'revision': current['revision'], 'head_sha': self.head,
                       'action': action, 'arguments': arguments}
            self.service.workspace_commands.enqueue('owner', job_id, payload)
            self.job, self.lease, _ = self.store.claim(job_id)
            result = self.service.workspace_commands.process(self.job, maintenance=True)
            self.assertEqual('COMPLETED', result['status'])
            self.store.complete(self.job, self.lease, 'NEEDS_INPUT', result)
            observed = self.service.workspace_commands.read('owner', job_id, payload['command_id'])
            self.assertEqual('ABORTED' if action == 'git_abort' else 'CONFLICTED', observed['result']['state'])
        self.assertEqual('NEEDS_INPUT', self.store.get(job_id)['state'])
        self.assertEqual(self.head, self.git('rev-parse', 'HEAD', cwd=self.checkout()))
        current = self.store.get(job_id)
        with self.assertRaises(ValueError):
            self.service.workspace_commands.enqueue('owner', job_id, dict(payload,
                command_id='not-a-new-merge', revision=current['revision'], action='git_merge'))

    def test_lost_merge_response_reconciles_ancestry_without_second_dispatch(self):
        with patch.object(workspace_git, '_reconcile', side_effect=RuntimeError('lost response')):
            with self.assertRaises(RuntimeError):
                self.start(request_id='original')
        self.restart()
        with patch.object(workspace_git, '_git', wraps=workspace_git._git) as git:
            result = self.start(request_id='original')
        self.assertEqual('COMPLETED', result['state'])
        self.assertFalse(any(call.args[1][0] == 'merge' for call in git.call_args_list))

    def test_rebase_lost_before_acknowledgement_stays_unknown_and_can_be_explicitly_aborted(self):
        original = workspace_git._git
        def lost(root, args, **kwargs):
            result = original(root, args, **kwargs)
            if args[0] == 'rebase':
                raise RuntimeError('lost child result before durable acknowledgement')
            return result
        with patch.object(workspace_git, '_git', side_effect=lost):
            with self.assertRaises(RuntimeError):
                self.start('git_rebase')
        self.restart()
        with patch.object(workspace_git, '_git', wraps=original) as git:
            result = self.invoke('git_status')
            replay = self.start('git_rebase')
        self.assertEqual('UNKNOWN', result['state'])
        self.assertEqual('UNKNOWN', replay['state'])
        self.assertNotEqual(self.head, result['observation']['head_sha'])
        self.assertFalse(any(call.args[1][0] == 'rebase' for call in git.call_args_list))
        aborted = self.invoke('git_abort', snapshot_sha256=result['observation']['snapshot_sha256'])
        self.assertEqual('ABORTED', aborted['state'])
        self.assertEqual(self.head, self.git('rev-parse', 'HEAD', cwd=self.checkout()))

    def test_preparation_crash_retains_request_and_never_recreates_the_same_checkout(self):
        original = workspace_git._git
        def interrupted(root, args, **kwargs):
            if args[0] == 'index-pack':
                raise RuntimeError('interrupted object preparation')
            return original(root, args, **kwargs)
        with patch.object(workspace_git, '_git', side_effect=interrupted):
            with self.assertRaises(RuntimeError):
                self.start()
        self.restart()
        with patch.object(workspace_git, '_prepare') as prepare:
            result = self.start()
        prepare.assert_not_called()
        self.assertEqual('PREPARATION_INCOMPLETE', result['state'])
        observed = self.invoke('git_status')
        self.assertEqual('ABORTED', self.invoke('git_abort', snapshot_sha256=observed['observation']['snapshot_sha256'])['state'])

    def test_admitted_but_undispatched_merge_remains_unknown_until_explicit_abort(self):
        original = workspace_git._git
        def interrupted(root, args, **kwargs):
            if args[0] == 'merge':
                raise RuntimeError('process died before child launch')
            return original(root, args, **kwargs)
        with patch.object(workspace_git, '_git', side_effect=interrupted):
            with self.assertRaises(RuntimeError):
                self.start(request_id='original')
        self.restart()
        with patch.object(workspace_git, '_git', wraps=original) as git:
            result = self.start(request_id='another')
        self.assertEqual('UNKNOWN', result['state'])
        self.assertFalse(any(call.args[1][0] == 'merge' for call in git.call_args_list))
        self.assertEqual('ABORTED', self.invoke('git_abort', snapshot_sha256=result['observation']['snapshot_sha256'])['state'])

    def test_model_text_stale_heads_and_revoked_execution_cannot_start(self):
        with self.assertRaises(PermissionError):
            act(self.backend, self.job, {'action': 'git_merge', 'head_sha': self.head, 'operation_id': 'untrusted',
                                        'request_id': 'invented', 'target_branch': 'main', 'target_sha': self.target})
        self.revoked = True
        with self.assertRaises(PermissionError):
            self.start(operation_id='revoked')
        self.revoked = False
        self.refs['main'] = 'f' * 40
        with self.assertRaises(ValueError):
            self.start(operation_id='stale')
        self.assertFalse(self.checkout('stale').exists())

    def test_revocation_after_preparation_prevents_the_physical_merge(self):
        original = workspace_git._prepare
        def revoke(*args, **kwargs):
            result = original(*args, **kwargs)
            self.revoked = True
            return result
        with patch.object(workspace_git, '_prepare', side_effect=revoke), \
                patch.object(workspace_git, '_git', wraps=workspace_git._git) as git:
            with self.assertRaises(PermissionError):
                self.start()
        self.assertFalse(any(call.args[1][0] == 'merge' for call in git.call_args_list))
        self.assertEqual(self.head, self.git('rev-parse', 'HEAD', cwd=self.checkout()))

    def test_operation_identity_conflict_and_unjournaled_source_changes_are_rejected(self):
        self.conflict()
        result = self.start()
        with self.assertRaises(ValueError):
            self.invoke('git_merge', target_branch='feature', target_sha=self.head)
        with self.assertRaises(ValueError):
            self.invoke('git_resolve', snapshot_sha256='0' * 64, resolutions=[])
        (self.checkout() / 'a.txt').write_text('out of band\n')
        with self.assertRaises(ValueError):
            self.invoke('git_abort', snapshot_sha256=result['observation']['snapshot_sha256'])

    def test_copied_config_hooks_and_shared_object_store_are_never_imported(self):
        marker = self.root / 'executed'
        hook = self.mirror / 'hooks' / 'post-merge'
        hook.write_text('#!/bin/sh\ntouch ' + str(marker) + '\n')
        hook.chmod(0o755)
        result = self.start()
        self.assertEqual('COMPLETED', result['state'])
        self.assertFalse(marker.exists())
        self.assertFalse((self.checkout() / '.git' / 'objects' / 'info' / 'alternates').exists())
        self.assertEqual('', self.git('remote', cwd=self.checkout()))
        (self.checkout() / '.git' / 'config').write_text('[core]\n hooksPath = /outside\n')
        with self.assertRaises(ValueError):
            self.invoke('git_import')

    def test_tracked_gitconfig_cannot_become_the_child_global_configuration(self):
        self.git('checkout', '--quiet', 'feature')
        (self.source / '.gitconfig').write_text('[malformed configuration that would stop Git\n')
        self.git('add', '.')
        self.git('commit', '--quiet', '-m', 'repository data is not host config')
        self.refresh_feature()
        result = self.start()
        self.assertEqual('COMPLETED', result['state'])
        self.assertTrue((self.checkout() / '.gitconfig').exists())

    def test_repository_cannot_shorten_conflict_markers_to_bypass_resolution(self):
        self.conflict()
        self.git('checkout', '--quiet', 'feature')
        (self.source / '.gitattributes').write_text('* conflict-marker-size=4\n')
        self.git('add', '.')
        self.git('commit', '--quiet', '-m', 'untrusted conflict marker policy')
        self.refresh_feature()
        result = self.start()
        self.assertEqual('CONFLICTED', result['state'])
        raw = (self.checkout() / 'a.txt').read_text()
        self.assertIn('<<<<<<<', raw)
        with self.assertRaises(ValueError):
            self.invoke('git_resolve', snapshot_sha256=result['observation']['snapshot_sha256'],
                        resolutions=[{'path': 'a.txt', 'working_sha256': result['observation']['conflicts'][0]['working_sha256'],
                                      'content': raw}])
        self.assertEqual(self.head, self.git('rev-parse', 'HEAD', cwd=self.checkout()))

    def test_admitted_primary_worker_uses_existing_host_workspace_authority_without_extra_command(self):
        policy = {'workspace_terminal': True}
        digest = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
        self.job['data']['admission']['policy_sha256'] = digest
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=? WHERE id=?',
                                           (json.dumps(self.job), self.job['id'])))
        action = {'action': 'git_merge', 'head_sha': self.head, 'operation_id': 'worker',
                  'target_branch': 'main', 'target_sha': self.target}
        from contextlib import ExitStack
        with ExitStack() as contexts:
            for target in ('v14.workspace_git.load_policy', 'v14.engineering_source.load_policy',
                           'v14.engineering_workspace_checks.load_policy'):
                contexts.enter_context(patch(target, return_value=(policy, self.mirror, None, [], [])))
            from v14.workspace_discovery import tools
            self.assertIn('git_merge', tools(self.job)['actions'])
            self.job['data']['workspace_tool_profile'] = {'head_sha': self.head, 'profile': 'edit'}
            self.assertIn('git_rebase', tools(self.job)['actions'])
            result = act(self.backend, self.job, action)
            self.assertEqual('COMPLETED', result['state'])
            with patch.object(workspace_git, '_git', wraps=workspace_git._git) as git:
                repeated = act(self.backend, self.job, action)
            self.assertEqual(result['result_sha'], repeated['result_sha'])
            self.assertFalse(any(call.args[1][0] == 'merge' for call in git.call_args_list))
            self.job['_workspace_scoped_worker'] = True
            with self.assertRaises(PermissionError):
                act(self.backend, self.job, dict(action, operation_id='child'))

    def test_nonportable_source_paths_fail_before_checkout(self):
        # On NTFS a colon names an alternate data stream, not a tracked
        # filename. Construct the malicious tree through Git plumbing so the
        # fixture contains the same unsafe path on every host.
        parent = self.git('rev-parse', 'feature')
        blob = self.git('rev-parse', parent + ':a.txt')
        entries = self.git('ls-tree', parent) + '\n' + f'100644 blob {blob}\tstream:alternate\n'
        tree = subprocess.run(['git', 'mktree'], cwd=self.source, input=entries.encode(),
                              check=True, capture_output=True).stdout.decode().strip()
        commit = self.git('commit-tree', tree, '-p', parent, '-m', 'unsafe Windows path')
        self.git('update-ref', 'refs/heads/feature', commit, parent)
        self.refresh_feature()
        self.assertEqual(blob, self.tree(self.head)['stream:alternate']['sha'])
        with self.assertRaisesRegex(ValueError, 'portable source paths'):
            self.start()
        self.assertFalse((self.checkout() / 'stream:alternate').exists())

    def test_native_runner_retires_descendants_before_releasing_a_timed_out_owner(self):
        from v14.engineering_validation import run_bounded
        marker = self.root / 'descendant-write'
        child = 'import time; from pathlib import Path; time.sleep(0.8); Path(' + repr(str(marker)) + ').write_text("escaped")'
        parent = 'import subprocess,sys,time; subprocess.Popen([sys.executable,"-c",' + repr(child) + ']); time.sleep(5)'
        with self.assertRaises(TimeoutError):
            run_bounded([sys.executable, '-c', parent], self.root, .2, isolate_git_config=True)
        time.sleep(1)
        self.assertFalse(marker.exists())

    def test_native_runner_retires_descendants_after_parent_reports_success(self):
        from v14.engineering_validation import run_bounded
        marker = self.root / 'late-success-write'
        child = 'import time; from pathlib import Path; time.sleep(0.8); Path(' + repr(str(marker)) + ').write_text("escaped")'
        parent = ('import subprocess,sys; subprocess.Popen([sys.executable,"-c",' + repr(child) + '], '
                  'stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)')
        result = run_bounded([sys.executable, '-c', parent], self.root, 5, isolate_git_config=True)
        self.assertEqual(0, result['exit_code'])
        time.sleep(1)
        self.assertFalse(marker.exists())

    def test_windows_launch_gate_cannot_start_git_before_job_attachment(self):
        from v14.engineering_validation import NATIVE_CHILD_GATE
        gate, marker = self.root / 'attached', self.root / 'started'
        child = 'from pathlib import Path; Path(' + repr(str(marker)) + ').write_text("started")'
        process = subprocess.Popen([sys.executable, '-I', '-c', NATIVE_CHILD_GATE, str(gate),
                                    sys.executable, '-c', child], stdin=subprocess.DEVNULL,
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            time.sleep(.1)
            self.assertFalse(marker.exists())
            gate.write_bytes(b'ATTACHED')
            self.assertEqual(0, process.wait(timeout=5))
            self.assertEqual('started', marker.read_text())
        finally:
            if process.poll() is None:
                process.kill()
            process.wait(timeout=5)

    def test_windows_launch_gate_preserves_the_actual_git_exit_status(self):
        from v14.engineering_validation import NATIVE_CHILD_GATE
        gate = self.root / 'attached-exit'
        gate.write_bytes(b'ATTACHED')
        result = subprocess.run([sys.executable, '-I', '-c', NATIVE_CHILD_GATE, str(gate),
                                 sys.executable, '-c', 'raise SystemExit(23)'],
                                stdin=subprocess.DEVNULL, capture_output=True, timeout=5)
        self.assertEqual(23, result.returncode)

    def test_authenticated_workspace_queue_reaches_the_native_dispatcher(self):
        job_id = self.job['id']
        self.store.complete(self.job, self.lease, 'IMPLEMENT', {})
        current = self.store.get(job_id)
        self.service.evidence_access = lambda principal, identifier: self.store.get(identifier, principal)
        payload = {'command_id': 'queued-merge', 'revision': current['revision'], 'head_sha': self.head,
                   'action': 'git_merge', 'arguments': {'operation_id': 'queued', 'target_branch': 'main', 'target_sha': self.target}}
        self.assertEqual('QUEUED', self.service.workspace_commands.enqueue('owner', job_id, payload)['status'])
        self.job, self.lease, _ = self.store.claim(job_id)
        result = self.service.workspace_commands.process(self.job)
        self.assertEqual('COMPLETED', result['status'])
        self.store.complete(self.job, self.lease, 'IMPLEMENT', result)
        saved = self.service.workspace_commands.read('owner', job_id, 'queued-merge')
        self.assertEqual('COMPLETED', saved['result']['state'])
        self.assertFalse(saved['result']['remote_mutation'])

    def removal(self):
        from v14.retained_work_control import RetainedWorkControl
        self.assertTrue(self.store.complete(self.job, self.lease, 'COMPLETED', {}))
        control = RetainedWorkControl(self.store.runtime, self.service)
        payload = dict(control.read(self.job['id'])['control_target'], command_id='remove-native-fixture',
                       confirmation='delete-terminal-task')
        return control, payload

    def test_terminal_removal_retires_only_original_native_root_after_policy_moves(self):
        from v14 import workspace_git_retention as retention
        self.start()
        root = self.checkout().parent
        other = dict(self.job, id='eng_' + 'f' * 32)
        other_root = workspace_git._root(self.mirror, other, 'operation')
        (other_root / 'private.txt').write_text('preserve another job')
        mirror_before = self.git('--git-dir=' + str(self.mirror), 'show-ref')
        control, payload = self.removal()
        with patch.object(workspace_git, 'load_policy', side_effect=ValueError('Policy removed')):
            removed = control.remove(self.job['id'], payload)
        self.assertFalse(root.exists())
        self.assertEqual('preserve another job', (other_root / 'private.txt').read_text())
        self.assertEqual(mirror_before, self.git('--git-dir=' + str(self.mirror), 'show-ref'))
        self.assertTrue(removed['deleted'])
        cleanup = removed['receipt']['native_workspace_cleanup']
        self.assertEqual(('COMPLETE', 1, 1), (cleanup['state'], cleanup['registered_workspaces'], cleanup['absent_workspaces']))
        self.assertFalse(cleanup['storage_media_erasure_guaranteed'])
        self.assertNotIn(str(self.root), json.dumps(removed['receipt']))
        self.assertIsNone(self.store.get(self.job['id']))
        with patch.object(retention, 'remove_workspaces', side_effect=AssertionError('Must use exact deletion receipt')):
            self.assertEqual(cleanup, control.remove(self.job['id'], payload)['receipt']['native_workspace_cleanup'])

    def test_failed_physical_cleanup_keeps_task_plan_and_original_retry_identity(self):
        from v14 import workspace_git_retention as retention
        from v14.retained_work_control import RetainedWorkControl, RetainedWorkError
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        original = retention.shutil.rmtree
        def interrupted(path, *args, **kwargs):
            original(path, *args, **kwargs)
            raise OSError('Interrupted after one physical removal')
        with patch.object(retention.shutil, 'rmtree', side_effect=interrupted):
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(self.job['id'], payload)
        self.assertEqual('retained_work_native_cleanup_incomplete', failure.exception.code)
        self.assertTrue(root.exists())
        self.assertIsNotNone(self.store.get(self.job['id']))
        status = control.read(self.job['id'])['removal_cleanup']
        self.assertEqual('FAILED', status['state'])
        self.assertFalse(status['logical_rows_removed'])
        self.assertEqual(payload['command_id'], status['command_id'])
        with self.assertRaises(RetainedWorkError):
            control.remove(self.job['id'], dict(payload, command_id='replacement-command'))
        restarted = RetainedWorkControl(self.store.runtime, self.service)
        self.assertTrue(restarted.remove(self.job['id'], payload)['deleted'])
        self.assertFalse(root.exists())

    def test_crash_between_physical_cleanup_and_sql_purge_retries_durable_plan(self):
        from v14 import workspace_git_retention as retention
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        original = retention.remove_workspaces
        def lost(plan):
            original(plan)
            raise KeyboardInterrupt('Lost before SQL purge')
        with patch.object(retention, 'remove_workspaces', side_effect=lost):
            with self.assertRaises(KeyboardInterrupt):
                control.remove(self.job['id'], payload)
        self.assertFalse(root.exists())
        self.assertIsNotNone(self.store.get(self.job['id']))
        self.assertEqual('PENDING', control.read(self.job['id'])['removal_cleanup']['state'])
        self.assertTrue(control.remove(self.job['id'], payload)['deleted'])

    def test_deletion_refuses_native_physical_owner_even_when_os_lock_is_available(self):
        from v14.retained_work_control import RetainedWorkError
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        def orphaned(db):
            raw = db.execute('SELECT payload FROM engineering_native_workspaces WHERE job_id=?', (self.job['id'],)).fetchone()[0]
            value = json.loads(raw)
            value.update(state='UNCONFIRMED', process_state='DISPATCH_PENDING')
            db.execute('UPDATE engineering_native_workspaces SET payload=? WHERE job_id=?', (json.dumps(value), self.job['id']))
        self.store.tx(orphaned)
        with workspace_git._locked(root):
            pass  # The old Gateway lock is free; this is not retirement proof.
        with self.assertRaises(RetainedWorkError) as failure:
            control.remove(self.job['id'], payload)
        self.assertEqual('retained_work_native_cleanup_unconfirmed', failure.exception.code)
        self.assertTrue(root.exists())
        self.assertTrue(control.read(self.job['id'])['reconciliation_required'])
        self.assertIsNotNone(self.store.get(self.job['id']))

    def test_terminal_removal_refuses_uncertain_validation_and_live_native_lock(self):
        from v14.retained_work_control import RetainedWorkError
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        self.store.tx(lambda db: db.execute('INSERT INTO engineering_validation_resources VALUES(?,?,?,?,?)',
                                            ('a' * 32, self.job['id'], 'owner', 'CLEANUP_PENDING', '{}')))
        with self.assertRaises(RetainedWorkError) as failure:
            control.remove(self.job['id'], payload)
        self.assertEqual('retained_work_reconciliation_required', failure.exception.code)
        self.store.tx(lambda db: db.execute("UPDATE engineering_validation_resources SET state='RETIRED'"))
        with workspace_git._locked(root):
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(self.job['id'], payload)
        self.assertEqual('retained_work_native_cleanup_incomplete', failure.exception.code)
        self.assertTrue(root.exists())
        self.assertTrue(control.remove(self.job['id'], payload)['deleted'])

    def test_terminal_removal_rejects_root_symlink_but_unlinks_child_symlink_only(self):
        from v14.retained_work_control import RetainedWorkError
        self.start()
        root = self.checkout().parent
        external = self.root / 'external'
        external.mkdir()
        (external / 'keep.txt').write_text('outside private checkout')
        control, payload = self.removal()
        moved = root.with_name(root.name + '-moved')
        root.rename(moved)
        try:
            root.symlink_to(external, target_is_directory=True)
        except OSError:
            moved.rename(root)
            self.skipTest('This host cannot create filesystem symlinks')
        try:
            with self.assertRaises(RetainedWorkError):
                control.remove(self.job['id'], payload)
            self.assertIsNotNone(self.store.get(self.job['id']))
            self.assertEqual('outside private checkout', (external / 'keep.txt').read_text())
        finally:
            root.unlink()
            moved.rename(root)
        (root / 'checkout' / 'external-link').symlink_to(external, target_is_directory=True)
        self.assertTrue(control.remove(self.job['id'], payload)['deleted'])
        self.assertEqual('outside private checkout', (external / 'keep.txt').read_text())

    def test_workspace_location_is_journaled_before_first_directory_creation(self):
        original = workspace_git._root
        def creating(mirror, job, identity):
            row = self.store.read(lambda db: db.execute('SELECT payload FROM engineering_native_workspaces '
                'WHERE job_id=? AND operation_id=?', (job['id'], identity)).fetchone())
            self.assertIsNotNone(row)
            captured = json.loads(row[0])
            self.assertEqual(str(self.mirror), captured['mirror'])
            self.assertEqual('ACTIVE', captured['state'])
            self.assertEqual(job['_owner_epoch'], captured['owner_epoch'])
            return original(mirror, job, identity)
        with patch.object(workspace_git, '_root', side_effect=creating):
            self.start()
        value = json.loads(self.store.read(lambda db: db.execute('SELECT payload FROM engineering_native_workspaces '
            'WHERE job_id=?', (self.job['id'],)).fetchone()[0]))
        self.assertEqual(('RETIRED', 'RETIRED'), (value['state'], value['process_state']))
        self.assertIsNotNone(value['root_identity'])

    def test_legacy_native_operation_cannot_be_deleted_without_original_location_proof(self):
        from v14.retained_work_control import RetainedWorkError
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        self.store.tx(lambda db: db.execute('DELETE FROM engineering_native_workspaces WHERE job_id=?', (self.job['id'],)))
        with self.assertRaises(RetainedWorkError) as failure:
            control.remove(self.job['id'], payload)
        self.assertEqual('retained_work_native_cleanup_unconfirmed', failure.exception.code)
        self.assertTrue(root.exists())
        self.assertIsNotNone(self.store.get(self.job['id']))

    def test_lost_original_process_retirement_receipt_cannot_be_cleared_by_a_retry(self):
        from v14.workspace_git_retention import NativeWorkspaceOwner
        from v14.retained_work_control import RetainedWorkError
        with patch.object(NativeWorkspaceOwner, 'process_retired', side_effect=OSError('Lost retirement receipt')):
            with self.assertRaises(OSError):
                self.start()
        value = json.loads(self.store.read(lambda db: db.execute('SELECT payload FROM engineering_native_workspaces '
            'WHERE job_id=?', (self.job['id'],)).fetchone()[0]))
        self.assertEqual(('UNCONFIRMED', 'DISPATCH_PENDING'), (value['state'], value['process_state']))
        with self.assertRaisesRegex(ValueError, 'unconfirmed'):
            self.invoke('git_status')
        root = self.checkout().parent
        control, payload = self.removal()
        with self.assertRaises(RetainedWorkError):
            control.remove(self.job['id'], payload)
        self.assertTrue(root.exists())
        self.assertIsNotNone(self.store.get(self.job['id']))

    def test_original_producer_can_retire_after_cancellation_but_cannot_dispatch_again(self):
        from v14.engineering_validation import run_bounded
        from v14.execution_binding import ExecutionBindingError
        from v14.workspace_git_retention import NativeWorkspaceOwner
        from v14.retained_work_control import RetainedWorkControl
        with NativeWorkspaceOwner(self.store, self.job, 'retirement', self.mirror, self.policy_sha) as owner:
            root = workspace_git._root(self.mirror, self.job, 'retirement')
            owner.created(root)
            original = owner.process_retired
            def cancelled(identity):
                self.store.control(self.job['id'], 'owner', 'cancel', self.job['revision'])
                original(identity)
            with patch.object(owner, 'process_retired', side_effect=cancelled):
                self.assertEqual(0, run_bounded(['git', '--version'], root, 10, isolate_git_config=True)['exit_code'])
            with self.assertRaises(ExecutionBindingError):
                run_bounded(['git', '--version'], root, 10, isolate_git_config=True)
        self.store.confirm_cancellation(self.job['id'], self.job['_owner_epoch'])
        control = RetainedWorkControl(self.store.runtime, self.service)
        payload = dict(control.read(self.job['id'])['control_target'], command_id='remove-retired-producer',
                       confirmation='delete-terminal-task')
        self.assertTrue(control.remove(self.job['id'], payload)['deleted'])
        self.assertFalse(root.exists())

    def test_actual_producer_crash_leaves_live_child_fenced_after_os_lock_is_released(self):
        import multiprocessing
        import os
        import signal
        from v14.engineering_validation import run_bounded
        from v14.retained_work_control import RetainedWorkError
        from v14.workspace_git_retention import NativeWorkspaceOwner
        if 'fork' not in multiprocessing.get_all_start_methods():
            self.skipTest('This crash regression requires POSIX fork')
        ready = self.root / 'orphan-child-ready'
        child = ('import os,time; from pathlib import Path; Path(' + repr(str(ready))
                 + ').write_text(str(os.getpid())); time.sleep(30)')
        def invoke():
            with NativeWorkspaceOwner(self.store, self.job, 'crashed-producer', self.mirror, self.policy_sha) as owner:
                root = workspace_git._root(self.mirror, self.job, 'crashed-producer')
                owner.created(root)
                with workspace_git._locked(root):
                    run_bounded([sys.executable, '-I', '-c', child], root, 35, isolate_git_config=True)
        producer = multiprocessing.get_context('fork').Process(target=invoke)
        child_pid = None
        producer.start()
        try:
            deadline = time.monotonic() + 10
            while child_pid is None:
                text = ready.read_text() if ready.exists() else ''
                if text.isdecimal():
                    child_pid = int(text)
                    break
                self.assertTrue(producer.is_alive() and time.monotonic() < deadline, 'The isolated child did not start')
                time.sleep(.01)
            producer.kill()
            producer.join(5)
            self.assertFalse(producer.is_alive())
            os.kill(child_pid, 0)  # Its isolated session survived the producer.
            root = self.checkout('crashed-producer').parent
            with workspace_git._locked(root):
                pass
            value = json.loads(self.store.read(lambda db: db.execute('SELECT payload FROM engineering_native_workspaces '
                'WHERE job_id=? AND operation_id=?', (self.job['id'], 'crashed-producer')).fetchone()[0]))
            self.assertEqual(('ACTIVE', 'DISPATCH_PENDING'), (value['state'], value['process_state']))
            control, payload = self.removal()
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(self.job['id'], payload)
            self.assertEqual('retained_work_native_cleanup_unconfirmed', failure.exception.code)
            self.assertTrue(root.exists())
            self.assertIsNotNone(self.store.get(self.job['id']))
        finally:
            if child_pid is not None:
                try:
                    os.killpg(child_pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            if producer.is_alive():
                producer.kill()
                producer.join(5)

    def set_retention(self, control, *, hold=False, days=0):
        current = control.retention_policy()
        return control.set_retention_policy(dict(gateway_id=current['gateway_id'], expected_revision=current['revision'],
            confirmation='set-engineering-retention', hold=hold, minimum_days=days))

    def assert_retention_change_after_cleanup_intent(self, *, hold, days, reason):
        from v14 import workspace_git_retention as retention
        from v14.retained_work_control import RetainedWorkError
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        original_tx, installed = self.store.tx, False
        def interleave(operation):
            nonlocal installed
            result = original_tx(operation)
            if not installed:
                intent = self.store.read(lambda db: db.execute('SELECT plan_json FROM gateway_job_deletion_intents '
                    'WHERE job_id=?', (self.job['id'],)).fetchone())
                if intent:
                    self.assertEqual(1, len(json.loads(intent[0])))
                    installed = True
                    self.set_retention(control, hold=hold, days=days)
            return result
        # The plan has committed, but no physical removal has started. A new
        # supervisor policy must fence this already-admitted deletion command.
        with patch.object(self.store, 'tx', side_effect=interleave), \
                patch.object(retention, 'remove_workspaces', side_effect=AssertionError('Retention must precede removal')) as remove:
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(self.job['id'], payload)
            remove.assert_not_called()
        self.assertTrue(installed)
        self.assertEqual(reason, failure.exception.code)
        self.assertEqual('target\n', (root / 'checkout' / 'target.txt').read_text())
        self.assertIsNotNone(self.store.get(self.job['id']))
        saved = control.read(self.job['id'])
        self.assertFalse(saved['removal_available'])
        self.assertEqual(reason, saved['retention']['reason'])
        self.assertEqual('PENDING', saved['removal_cleanup']['state'])
        self.assertEqual(payload['command_id'], saved['removal_cleanup']['command_id'])
        self.set_retention(control)
        removed = control.remove(self.job['id'], payload)
        self.assertEqual(2, removed['receipt']['retention_revision'])
        self.assertEqual(0, removed['receipt']['minimum_days'])
        self.assertEqual('COMPLETE', removed['receipt']['native_workspace_cleanup']['state'])
        self.assertFalse(root.exists())
        self.assertIsNone(self.store.get(self.job['id']))

    def test_retention_hold_after_intent_commit_blocks_native_filesystem_deletion(self):
        self.assert_retention_change_after_cleanup_intent(hold=True, days=0, reason='retention_hold')

    def test_retention_age_extension_after_intent_commit_blocks_native_filesystem_deletion(self):
        self.assert_retention_change_after_cleanup_intent(hold=False, days=1, reason='minimum_retention_period')

    def test_retention_hold_after_partial_cleanup_preserves_original_retry_plan(self):
        from v14 import workspace_git_retention as retention
        from v14.retained_work_control import RetainedWorkError
        self.start()
        root = self.checkout().parent
        control, payload = self.removal()
        original = retention.shutil.rmtree
        def interrupted(path, *args, **kwargs):
            original(path, *args, **kwargs)
            raise OSError('Interrupted after one physical removal')
        with patch.object(retention.shutil, 'rmtree', side_effect=interrupted):
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(self.job['id'], payload)
        self.assertEqual('retained_work_native_cleanup_incomplete', failure.exception.code)
        plan = self.store.read(lambda db: db.execute('SELECT plan_json FROM gateway_job_deletion_intents '
            'WHERE job_id=?', (self.job['id'],)).fetchone()[0])
        self.set_retention(control, hold=True)
        with patch.object(retention, 'remove_workspaces', side_effect=AssertionError('Hold must precede retry')) as remove:
            with self.assertRaises(RetainedWorkError) as failure:
                control.remove(self.job['id'], payload)
            remove.assert_not_called()
        self.assertEqual('retention_hold', failure.exception.code)
        self.assertTrue(root.exists())
        self.assertIsNotNone(self.store.get(self.job['id']))
        self.assertEqual('FAILED', control.read(self.job['id'])['removal_cleanup']['state'])
        self.assertEqual(plan, self.store.read(lambda db: db.execute('SELECT plan_json FROM gateway_job_deletion_intents '
            'WHERE job_id=?', (self.job['id'],)).fetchone()[0]))
        self.set_retention(control)
        removed = control.remove(self.job['id'], payload)
        self.assertEqual(2, removed['receipt']['retention_revision'])
        self.assertEqual('COMPLETE', removed['receipt']['native_workspace_cleanup']['state'])
        self.assertFalse(root.exists())


# Keep the original test class and IDs, but give each bounded native lifecycle
# cohort its own ordinary 120-second discovery process. No command deadline or
# physical-owner assertion changes when Windows process startup is slower.
WORKSPACE_GIT_PARTITIONS = {
    'transformations': (
        'test_merge_creates_private_candidate_and_preserves_mirror_and_remote_source',
        'test_rebase_replays_linear_commits_on_exact_target_and_imports_unverified_changes',
        'test_abort_restores_exact_source_without_changing_mirror_refs',
        'test_lost_merge_response_reconciles_ancestry_without_second_dispatch',
        'test_rebase_lost_before_acknowledgement_stays_unknown_and_can_be_explicitly_aborted',
    ),
    'conflicts': (
        'test_conflicted_merge_restores_owner_then_resolves_and_continues_exact_snapshot',
        'test_conflicted_rebase_can_be_resolved_and_continued_without_restarting_it',
        'test_conflict_source_pages_preserve_exact_snapshot_and_complete_text',
        'test_conflict_read_rechecks_authority_and_rejects_changed_worktree',
        'test_waiting_job_can_observe_and_abort_retained_conflict_without_new_transformation',
    ),
    'authority': (
        'test_preparation_crash_retains_request_and_never_recreates_the_same_checkout',
        'test_admitted_but_undispatched_merge_remains_unknown_until_explicit_abort',
        'test_model_text_stale_heads_and_revoked_execution_cannot_start',
        'test_revocation_after_preparation_prevents_the_physical_merge',
        'test_operation_identity_conflict_and_unjournaled_source_changes_are_rejected',
        'test_copied_config_hooks_and_shared_object_store_are_never_imported',
        'test_tracked_gitconfig_cannot_become_the_child_global_configuration',
        'test_repository_cannot_shorten_conflict_markers_to_bypass_resolution',
        'test_admitted_primary_worker_uses_existing_host_workspace_authority_without_extra_command',
        'test_nonportable_source_paths_fail_before_checkout',
    ),
    'ownership': (
        'test_native_runner_retires_descendants_before_releasing_a_timed_out_owner',
        'test_native_runner_retires_descendants_after_parent_reports_success',
        'test_windows_launch_gate_cannot_start_git_before_job_attachment',
        'test_windows_launch_gate_preserves_the_actual_git_exit_status',
        'test_authenticated_workspace_queue_reaches_the_native_dispatcher',
        'test_workspace_location_is_journaled_before_first_directory_creation',
        'test_legacy_native_operation_cannot_be_deleted_without_original_location_proof',
        'test_lost_original_process_retirement_receipt_cannot_be_cleared_by_a_retry',
        'test_original_producer_can_retire_after_cancellation_but_cannot_dispatch_again',
        'test_actual_producer_crash_leaves_live_child_fenced_after_os_lock_is_released',
    ),
    'retention': (
        'test_terminal_removal_retires_only_original_native_root_after_policy_moves',
        'test_failed_physical_cleanup_keeps_task_plan_and_original_retry_identity',
        'test_crash_between_physical_cleanup_and_sql_purge_retries_durable_plan',
        'test_deletion_refuses_native_physical_owner_even_when_os_lock_is_available',
        'test_terminal_removal_refuses_uncertain_validation_and_live_native_lock',
        'test_terminal_removal_rejects_root_symlink_but_unlinks_child_symlink_only',
        'test_retention_hold_after_intent_commit_blocks_native_filesystem_deletion',
        'test_retention_age_extension_after_intent_commit_blocks_native_filesystem_deletion',
        'test_retention_hold_after_partial_cleanup_preserves_original_retry_plan',
    ),
}


def workspace_git_tests(partition):
    return unittest.TestSuite(NativeGitWorkspaceTests(name) for name in WORKSPACE_GIT_PARTITIONS[partition])


def load_tests(_loader, _tests, _pattern):
    return workspace_git_tests('transformations')


if __name__ == '__main__':
    unittest.main()
