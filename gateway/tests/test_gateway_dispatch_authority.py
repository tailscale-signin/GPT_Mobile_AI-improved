"""Regression cases at production authorization, credential and receipt boundaries."""
import json
import os
from pathlib import Path
import sys
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_github_credential_suspension as suspension
import test_gateway_generated_secret_scan as scan
import test_gateway_managed_credentials as managed
import test_gateway_v14_engineering as engineering
from v14.engineering_backend import PROMOTE_DRAFT, require_mutation_target
from v14.engineering_merge_queue import ENQUEUE
from v14.engineering_report import build_report
from v14.engineering_secret_scan import model_projection


class DispatchAuthorityTests(suspension.HostPolicyFixture):
    def test_unowned_writes_cannot_use_an_installed_token_or_actor_alone(self):
        backend = self.backend()
        with patch('v14.engineering_backend.requests.get', return_value=self.response({'id': 17})), \
                patch('v14.engineering_backend.requests.request') as target:
            for method in ('PATCH', 'DELETE', 'POST', 'PUT'):
                with self.subTest(method), self.assertRaises(ValueError):
                    backend.api('/repos/owner/repo/issues', method, {})
            with self.assertRaises(PermissionError):
                backend.api('/repos/owner/repo/issues', 'POST', {}, expected_actor=17)
            target.assert_not_called()

    def test_resumed_credentials_cannot_reactivate_a_queued_dispatch(self):
        backend = self.backend()
        def rotate():
            self.suspend()
            self.suspend(False)
        with patch('v14.engineering_backend.requests.get', return_value=self.response({'id': 17})), \
                patch('v14.engineering_backend.requests.request') as target, \
                self.assertRaisesRegex(PermissionError, 'GITHUB_CREDENTIAL_POLICY_CHANGED'):
            backend.api('/repos/owner/repo/issues', 'POST', {}, expected_actor=17, before_dispatch=rotate)
        target.assert_not_called()

    def test_branch_mutation_is_pinned_to_authorized_target_and_never_forced(self):
        head = 'a' * 40
        job = {'state': 'COMMIT', 'request': {'repository': 'owner/repo', 'branch': 'topic/A', 'base': 'main',
                                              'task_scope': 'implement'}, 'data': {'actor_id': 17, 'head_sha': head}}
        path = '/repos/owner/repo/git/refs/heads/topic%2FA'
        body = {'sha': 'b' * 40, 'force': False}
        def check(path, body):
            require_mutation_target(job, 'PATCH', path, body, actor=17, fence=None)
        check(path, body)
        for other, payload in [(path.lower(), body), (path.replace('repo/', 'other/'), body), (path, dict(body, force=True)),
                               (path, dict(body, force=0)), (path, dict(body, sha='main')), (path, dict(body, hidden=True))]:
            with self.subTest(other), self.assertRaises(PermissionError):
                check(other, payload)
        for scope in ('plan', 'read'):
            job['request']['task_scope'] = scope
            with self.assertRaises(PermissionError):
                check(path, body)

    def test_graphql_and_merge_targets_require_the_same_stage_revision_and_pull(self):
        head = 'a' * 40
        job = {'state': 'PROMOTE', 'request': {'repository': 'owner/repo', 'task_scope': 'implement'},
               'data': {'pr': 7, 'head_sha': head, 'actor_id': 17, 'readiness': {'node_id': 'review'}}}
        def submit(body):
            require_mutation_target(job, 'POST', '/graphql', body, actor=17, fence=None)
        promotion = {'query': PROMOTE_DRAFT, 'variables': {'id': 'review'}}
        submit(promotion)
        queue = {'query': ENQUEUE, 'variables': {'id': 'review', 'head': head}}
        with self.assertRaises(PermissionError):
            submit(queue)
        job['state'] = 'MERGE'
        submit(queue)
        for payload in (promotion, dict(queue, query=ENQUEUE + ' mutation { other }'),
                        dict(queue, variables={'id': 'other', 'head': head}), dict(queue, variables={'id': 'review', 'head': 'b' * 40})):
            with self.assertRaises(PermissionError):
                submit(payload)
        for pr, sha in [(7, head), (8, head), (7, 'b' * 40)]:
            def merge():
                require_mutation_target(job, 'PUT', f'/repos/owner/repo/pulls/{pr}/merge',
                                        {'sha': sha, 'merge_method': 'squash'}, actor=17, fence=None)
            if pr == 7 and sha == head:
                merge()
            else:
                with self.assertRaises(PermissionError):
                    merge()


class CredentialProjectionTests(unittest.TestCase):
    def test_failed_account_key_roundtrip_never_replaces_existing_configuration(self):
        case = managed.ManagedCredentialTests()
        self.addCleanup(case.doCleanups)
        case.setUp()
        prior = case.path.read_bytes()
        with patch.object(managed.addons, '_protect', side_effect=[b'wrapped', b'wrong']), self.assertRaises(ValueError):
            case.migrate()
        self.assertEqual(prior, case.path.read_bytes())

    def test_nested_gateway_sign_ins_are_withheld_in_final_reports_and_model_inputs(self):
        private = 'synthetic-sensitive-data'
        self.enterContext(patch.dict(os.environ, {'GATEWAY_MANAGEMENT_TOKEN': private}))
        data = {'headers': [['Authorization', private], {'name': 'Set-Cookie', 'value': private}],
                'env': {'AWS_SESSION_TOKEN': private, 'OPENAI_API_KEY': private, 'github_personal_access_token': private},
                'receipt': json.dumps({'installationToken': private}), 'ok': 'retained', 'password': 'content'}
        result = model_projection(data)
        self.assertNotIn(private, json.dumps(result))
        self.assertEqual(('retained', 'content'), (result['ok'], result['password']))
        self.assertEqual(result, model_projection(result))
        case = engineering.DurableEngineeringTests()
        self.addCleanup(case.doCleanups)
        case.setUp()
        try:
            job = case.store.create('owner', case.request)
            job['data']['latest_evidence'] = data
            report = build_report(job, 'NEEDS_INPUT', {'passed': False})
            self.assertEqual(result, report['latest_evidence'])
            self.assertNotIn(private, json.dumps(report))
            self.assertEqual(private, data['env']['AWS_SESSION_TOKEN'])
        finally:
            case.tearDown()


class SharedStorageTests(unittest.TestCase):
    def test_checkout_growth_is_scoped_to_the_volume_and_held_until_cleanup(self):
        from types import SimpleNamespace
        import test_gateway_workspace_resources as fixture
        from v14.workspace_resources import ResourcePool, GIB, WorkspaceCapacityError
        pool = ResourcePool(observe=fixture.measurement)
        one, two, three = (pool.acquire(memory_bytes=GIB, cpus=1) for _ in range(3))
        volume, other = Mock(), Mock()
        volume.stat.return_value.st_dev = 1
        other.stat.return_value.st_dev = 2
        with patch('v14.workspace_resources.shutil.disk_usage', return_value=SimpleNamespace(free=GIB + GIB // 4)):
            self.assertEqual(GIB // 2 + 1024, pool.reserve_checkout(one, volume, 1024, GIB))
            pool.defer_release(one, lambda: False)
            self.assertEqual(GIB // 4, pool.reserve_checkout(two, volume, 0, GIB))
            self.assertEqual(GIB // 2, pool.reserve_checkout(three, other, 0, GIB))
            with self.assertRaises(ValueError):
                pool.reserve_checkout(two, volume, 0, GIB)
        self.assertEqual(5 * GIB // 4, pool.snapshot()['reserved_checkout_growth_bytes'])
        for ticket in (one, two, three):
            pool.release(ticket)
        self.assertEqual(0, pool.snapshot()['reserved_checkout_growth_bytes'])
        lease = pool.acquire(memory_bytes=GIB, cpus=1)
        with patch('v14.workspace_resources.shutil.disk_usage', side_effect=OSError()), self.assertRaises(WorkspaceCapacityError):
            pool.reserve_checkout(lease, volume, 0, GIB)
        self.assertIsNone(lease.volume)
        pool.release(lease)


class CapabilityMatrixTests(unittest.TestCase):
    def test_every_advertised_inspection_accepts_its_contract_and_rejects_write_overrides(self):
        from v14 import workspace_github_surface as surface
        catalog = surface.capabilities()
        names = [row['operation'] for row in catalog['operations']]
        self.assertEqual('READ_ONLY', catalog['mode'])
        self.assertCountEqual([*surface.REST_OPERATIONS, *surface.GRAPH_OPERATIONS], names)
        self.assertEqual(len(names), len(set(names)))
        for entry in catalog['operations']:
            name = entry['operation']
            with self.subTest(name):
                payload = {'operation': name}
                key = entry['required_identifier']
                if key:
                    with self.assertRaises(ValueError):
                        surface._parameters(payload)
                    if 'parent_operation' in entry:
                        self.assertIn(entry['parent_operation'], names)
                        payload.update({key: 'node-1', 'parent_capture_id': 'capture-1'})
                    else:
                        payload[key] = 17
                accepted, path, _ = surface._parameters(payload)
                self.assertEqual(name, accepted['operation'])
                self.assertEqual(name in surface.REST_OPERATIONS, path is not None)
                for state in entry['state_filters']:
                    self.assertEqual(state, surface._parameters(dict(payload, state=state))[0]['state'])
                for field in ('method', 'path', 'query', 'repository', 'token', 'variables'):
                    with self.assertRaises(ValueError):
                        surface._parameters(dict(payload, **{field: 'override'}))
        for workflow in catalog['workflows']:
            self.assertTrue(workflow['steps'])
            self.assertTrue(set(workflow['steps']).issubset(names))

    def test_specialists_receive_only_their_assigned_review_and_cannot_mutate(self):
        import test_gateway_engineering_specialists as specialists
        fixture = specialists.SpecialistTests()
        fixture.setUp()
        roles = ['CI debugger', 'security reviewer', 'patch reviewer', 'regression reviewer']
        tasks = [dict(role=role, evidence={'private_review': role}) for role in roles]
        def model(job, role, evidence):
            self.assertEqual({'private_review': role}, evidence['task'])
            self.assertNotIn('reviewed_by', job['data'])
            job['data']['reviewed_by'] = role
            if role == 'security reviewer':
                return {'workspace_action': {'action': 'edit', 'path': 'file.py'}}
            return {'findings': [role], 'paths': ['file.py']}
        fixture.backend.model.side_effect = model
        result = specialists.investigate(fixture.backend, fixture.job, tasks)
        self.assertEqual(roles, [row['role'] for row in result])
        for row in result:
            self.assertEqual('SUGGESTIONS_ONLY', row['authority'])
            if row['role'] == 'security reviewer':
                self.assertEqual('ACTION_REJECTED', row['status'])
            else:
                self.assertEqual('COMPLETED', row['status'])
                self.assertEqual('a' * 40, row['references'][0]['head_sha'])
        self.assertNotIn('reviewed_by', fixture.job['data'])

    def test_two_files_share_one_checked_commit_and_one_nonforced_branch_update(self):
        backend, job, calls = scan.GeneratedSecretScanTests().fixture()
        data = job['data']
        data['changes'].append(dict(data['changes'][0], path='src/second.py', content='second = True'))
        data['local_validation']['patch_identity'] = scan.patch_identity(data['head_sha'], data['changes'])
        result = backend.step(job, 'COMMIT')
        writes = [(path, method, body) for path, method, body in calls if method != 'GET']
        self.assertEqual(['POST', 'POST', 'PATCH'], [row[1] for row in writes])
        self.assertEqual(['src/main.py', 'src/second.py'], [row['path'] for row in writes[0][2]['tree']])
        self.assertEqual([data['head_sha']], writes[1][2]['parents'])
        self.assertEqual('d' * 40, writes[1][2]['tree'])
        self.assertEqual({'force': False, 'sha': result['head_sha']}, writes[2][2])
        self.assertEqual(3, backend.ref.call_count)
        data.update(result)
        data['changed_paths'] = [row['path'] for row in data['changes']]
        job['request']['request_id'] = 'summary'
        report = build_report(job, 'NEEDS_INPUT', {'passed': False})
        self.assertEqual(result['head_sha'], report['head_sha'])
        self.assertEqual(data['changed_paths'], report['changed_paths'])
        self.assertEqual('PARTIAL_UNVERIFIED', report['status'])

    def test_shared_read_metrics_count_joins_and_hits_without_extra_fetches(self):
        from concurrent.futures import ThreadPoolExecutor
        import threading
        from v14.github import ImmutableGitHubReads
        reads = ImmutableGitHubReads()
        started, release = threading.Event(), threading.Event()
        def original():
            started.set()
            self.assertTrue(release.wait(10))
            return {'sha': 'a' * 40}
        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(reads.execute, 'same', original)
            self.assertTrue(started.wait(10))
            try:
                with reads.lock:
                    event = reads.flights['same']['event']
                    joined = threading.Event()
                    wait = event.wait
                    def observe(seconds):
                        joined.set()
                        return wait(seconds)
                    event.wait = observe
                second = pool.submit(reads.execute, 'same', lambda: self.fail('duplicate read'))
                self.assertTrue(joined.wait(10))
            finally:
                release.set()
            self.assertEqual(first.result(), second.result())
        self.assertEqual(first.result(), reads.execute('same', lambda: self.fail('cache miss')))
        observed = reads.snapshot()
        self.assertEqual((1, 1, 1), tuple(observed[key] for key in ('misses', 'joinedReads', 'cacheHits')))
