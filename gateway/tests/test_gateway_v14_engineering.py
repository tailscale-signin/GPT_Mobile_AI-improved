import asyncio
import copy
import json
import sqlite3
import sys
import tempfile
import threading
import unittest
import requests
from pathlib import Path
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.engineering import EngineeringStore, EngineeringService, EngineeringSupervisor, public_job, validate_request, principal_authorized, digest
from v14.engineering_defaults import DEFAULT_EXECUTION_BUDGET, LEGACY_EXECUTION_BUDGET
from v14.engineering_rejection import state_or_input_rejection
from v14.engineering_backend import prepare_changes, blob_sha
from v14.engineering_batch_policy import DEFAULTS as BATCH_POLICY_DEFAULTS
from v14.execution_binding import ExecutionBindingError, fingerprint
from v14.github_api_governor import GitHubApiRateWait


def bind_inventories(job, result):
    """Supply simulated provider inventories for an admitted successful test observation."""
    from v14.engineering_check_inventory import INVENTORY_SCHEMA
    from v14.pull_file_inventory import inventory_binding
    from v14.github_collection import digest as inventory_hash
    head, base, pr = result['head_sha'], result['base_sha'], result['pr']
    count, checks = len(result['changed_files']), len(result['checks'])
    binding = inventory_binding(job, pr, base, head, count)
    coverage = dict(complete=True, remote_revision_revalidated=True, head_sha=head, base_sha=base,
                    expected=count, observed_unique=count, missing=0, renamed={},
                    inventory_sha256=inventory_hash([binding, sorted((path, None) for path in result['changed_files'])]))
    receipt = dict(schema=INVENTORY_SCHEMA, status='COMPLETE', repository=job['request']['repository'],
                   pr=pr, head_sha=head, base_sha=base, expected_count=checks, observed_count=checks,
                   pages=1, contexts_sha256=digest(result['checks']))
    inventory = dict(completeness=receipt, first_page_revalidated=True, checks_passed=True, aggregate_conflict=False,
                     unsatisfied_count=0, blocked_count=0, policy_observed=True, projected_count=checks)
    result.update(check_inventory=inventory, changed_file_coverage=coverage)


class Backend:
    def __init__(self):
        self.calls = []
        self.evidence = {'pr': 7, 'head_sha': 'a' * 40, 'base_sha': 'b' * 40, 'state': 'OPEN', 'checks_passed': True,
                         'policy_verified': True, 'mergeable': True, 'reviews_satisfied': True, 'draft': False, 'checks': [{'name': 'tests', 'status': 'SUCCESS', 'required': True}], 'changed_files': ['file']}
        self.recovered = None

    def step(self, job, phase):
        self.calls.append(phase)
        return {'PLAN': {'head_sha': 'a' * 40}, 'READ': {'files': {}}, 'IMPLEMENT': {'changes': [{'path': 'file', 'content': 'new'}]},
                'REVIEW': {'review': {'approved': True, 'issues': []}, 'local_validation': {'patch_identity': 'fixture-patch',
                    'requirement_evidence': [{'requirement_id': 'build-fix', 'kind': 'behavior_test', 'name': 'build-fix', 'scope': 'behavior', 'status': 'PASSED'}]}}, 'COMMIT': {'head_sha': 'a' * 40},
                'OPEN_PR': {'pr': 7, 'pr_url': 'https://github.com/owner/repo/pull/7'}, 'VERIFY': {'post_merge': {'status': 'PASSED'}, 'result': {'merged': True, 'merge_sha': 'c' * 40}}}[phase]

    def inspect(self, job):
        self.calls.append('inspect')
        result = copy.deepcopy(self.evidence)
        if (job['data'].get('admission', {}).get('policy_sha256') and result.get('checks_passed')
                and 'check_inventory' not in result and result.get('changed_file_coverage', {'complete': True}) == {'complete': True}):
            bind_inventories(job, result)
        return result

    def merge(self, job, evidence):
        self.calls.append('merge')
        return {'merge_sha': 'c' * 40}

    def reconcile(self, job, phase):
        self.calls.append('reconcile:' + phase)
        return self.recovered


class DurableEngineeringTests(unittest.TestCase):
    def test_completion_race_publishes_one_effective_state_revision_and_summary(self):
        from v14.engineering_report import build_report

        created = self.store.create('owner', self.request)
        job, lease, _ = self.store.claim(created['id'])
        verification = {'passed': True, 'requirements': [{'status': 'BEHAVIOR_VERIFIED'}]}
        job['data']['completion_verification'] = verification
        job['data']['final_report'] = build_report(job, 'COMPLETED', verification)
        self.store.tx(lambda db: db.execute(
            'INSERT INTO gateway_pending_instructions VALUES(?,?,?,?,?)',
            ('late', job['conversation_id'], 'Also cover failure recovery.', 'pending', self.store.now())))
        self.assertTrue(self.store.complete(job, lease, 'COMPLETED', {}))
        retained = self.store.get(job['id'])
        report = retained['data']['final_report']
        message = self.store.tx(lambda db: db.execute(
            "SELECT content,status FROM gateway_messages WHERE conversation_id=? AND role='assistant'",
            (job['conversation_id'],)).fetchone())
        output = self.store.tx(lambda db: db.execute(
            'SELECT output_json FROM engineering_receipts WHERE job_id=? AND revision=?',
            (job['id'], job['revision'])).fetchone())
        self.assertEqual('NEEDS_INPUT', retained['state'])
        self.assertEqual('PARTIAL_UNVERIFIED', report['status'])
        self.assertEqual('BLOCKED', report['terminal_receipt']['status'])
        self.assertEqual(retained['revision'], report['terminal_receipt']['checkpoint_revision'])
        self.assertEqual(report['terminal_receipt'], json.loads(output[0])['terminal_receipt'])
        self.assertEqual((report['summary'], 'needs_attention'), tuple(message))

    def test_post_merge_completion_receipt_retains_the_final_qualification(self):
        for verdict in ('PENDING', 'FAILED', 'BLOCKED', 'PASSED'):
            with self.subTest(verdict=verdict):
                job = self.store.create('owner', dict(self.request, request_id='merge-' + verdict))
                claimed, lease, _ = self.store.claim(job['id'])
                self.store.complete(claimed, lease, 'VERIFY', {'readiness': self.backend.evidence, 'merge_sha': 'c' * 40})
                receipts = []
                original_append = self.service.evidence.append
                def append(job, kind, payload, *args, **kwargs):
                    if kind == 'completion_gate':
                        receipts.append(copy.deepcopy(payload))
                    return original_append(job, kind, payload, *args, **kwargs)
                output = {'post_merge': {'status': verdict, 'reason': 'FIXTURE_' + verdict},
                          'result': {'merged': True, 'merge_sha': 'c' * 40}}
                with patch.object(self.backend, 'step', return_value=output), patch.object(self.service.evidence, 'append', side_effect=append):
                    self.service.tick(job['id'])
                saved = self.store.get(job['id'])
                self.assertEqual(saved['data']['completion_verification'], receipts[-1])
                if verdict != 'PASSED':
                    self.assertFalse(receipts[-1]['passed'])
                if verdict in ('FAILED', 'BLOCKED'):
                    self.assertIn('FIXTURE_' + verdict, receipts[-1]['failures'])
                    self.assertEqual('NEEDS_INPUT', saved['state'])
                if verdict == 'PENDING':
                    self.assertEqual('VERIFY', saved['state'])

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.time = 1000.
        self.runtime = SimpleNamespace(LLAMA_BASE='http://localhost:8080', GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(),
                                       _durable_connect=lambda: sqlite3.connect(Path(self.temp.name) / 'jobs.db'))
        self.store = EngineeringStore(self.runtime, lambda: self.time)
        self.backend = Backend()
        self.service = EngineeringService(self.store, self.backend)
        self.request = {'repository': 'owner/repo', 'branch': 'feature/job', 'base': 'main', 'objective': 'Repair the build',
                        'model': 'local', 'profile_id': 'test-profile', 'request_id': 'request', 'chat_id': 12,
                        'acceptance': [{'id': 'build-fix', 'paths': ['file'], 'checks': ['tests']}]}
        # These tests exercise durable state transitions, not a model runtime.
        # Actual metadata/HTTP/queue/repair integration has separate socket tests.
        self.service.capabilities._probe = lambda route, model: {
            'requested_model_id': model, 'reported_model_id': model, 'limits_verified': True,
            'context_tokens': 32768, 'max_output_tokens': 32768, 'model_revision': None,
            'template_digest': None, 'capability_revision': fingerprint([route, model]),
            'supported': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']}
        DurableEngineeringTests.admit(self)

    def admit(self, principal='owner'):
        result = self.service.prepare_binding(principal, {
            'profile_uid': 'test-profile', 'profile_revision': 'test-1', 'provider_connection_id': 'test-connection',
            'provider_connection_revision': 'test-1', 'provider_kind': 'LLAMA', 'configured_endpoint': self.runtime.LLAMA_BASE,
            'requested_model_id': 'local', 'generation_parameters': {}, 'privacy_scope': 'test-scope', 'tool_owner': 'GATEWAY',
            'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']})
        self.request['execution_binding_id'] = result['binding']['binding_id']

    def tearDown(self):
        for graph in (self.service.graph, self.service.public_graph):
            jobs = getattr(graph, '_index_jobs', None)
            if jobs is not None:
                jobs.close()
        self.temp.cleanup()

    def test_lifecycle_recovers_both_index_providers_and_closes_before_reader(self):
        events = []
        self.service = EngineeringService(self.store, self.backend, public_repository_maps=True)
        for name, graph in [('authenticated', self.service.graph), ('public', self.service.public_graph)]:
            graph._index_jobs = SimpleNamespace(start=lambda name=name: events.append('start:' + name),
                                                close=lambda name=name: events.append('close:' + name))
        self.service.public_graph.backend.close = lambda: events.append('reader:close')
        self.backend.cancel = lambda: events.append('backend:cancel')
        @asynccontextmanager
        async def parent(app):
            events.append('parent:start')
            yield
            events.append('parent:close')
        async def run():
            async with self.service.lifecycle(parent)(None):
                self.assertEqual(['parent:start', 'start:authenticated', 'start:public'], events)
                self.assertIs(self.service.graph.public_service, self.service.public_graph)
        asyncio.run(run())
        self.assertEqual(['parent:start', 'start:authenticated', 'start:public', 'backend:cancel',
                          'close:authenticated', 'close:public', 'reader:close', 'parent:close'], events)
        self.assertFalse(self.service.thread.is_alive())

    def test_independent_branches_progress_while_one_stage_is_blocked(self):
        first = self.store.create('owner', self.request)
        second = self.store.create('owner', dict(self.request, request_id='second', branch='feature/second', chat_id=13))
        entered = {first['id']: threading.Event(), second['id']: threading.Event()}
        release = threading.Event()
        def tick(job_id):
            entered[job_id].set()
            release.wait(3)
        self.service.tick = tick
        self.service.start()
        try:
            self.assertTrue(entered[first['id']].wait(2))
            self.assertTrue(entered[second['id']].wait(2))
        finally:
            self.service.stop.set()
            release.set()
            self.service.wake.set()
            self.service.thread.join(4)
        self.assertFalse(self.service.thread.is_alive())

    def test_queued_occupied_branch_does_not_hide_independent_work(self):
        jobs = [self.store.create('owner', dict(self.request, request_id='queued-' + str(index), chat_id=12 + index,
                                               branch='feature/independent' if index == 3 else self.request['branch']))
                for index in range(4)]
        entered = {job['id']: threading.Event() for job in jobs}
        release = threading.Event()
        for index, job in enumerate(jobs):
            self.store.tx(lambda db, index=index, job=job: db.execute(
                'UPDATE engineering_jobs SET next_at=? WHERE id=?', (self.time - 10 + index, job['id'])))
        def tick(job_id):
            # Claim through the real journal so due() excludes the running job.
            self.assertIsNotNone(self.store.claim(job_id))
            entered[job_id].set()
            release.wait(4)
        self.service.tick = tick
        with patch.dict('os.environ', {'GATEWAY_ENGINEERING_WORKERS': '2'}):
            self.service.start()
            try:
                self.assertTrue(entered[jobs[0]['id']].wait(2))
                self.assertTrue(entered[jobs[3]['id']].wait(2), 'An independent branch was hidden by occupied-branch queue entries')
                self.assertFalse(entered[jobs[1]['id']].is_set())
                self.assertFalse(entered[jobs[2]['id']].is_set())
            finally:
                self.service.stop.set()
                release.set()
                self.service.wake.set()
                self.service.thread.join(4)
        self.assertFalse(self.service.thread.is_alive())

    def test_disabled_durable_lifecycle_does_not_create_index_workers_or_storage(self):
        self.runtime.GATEWAY_DURABLE_JOBS = False
        self.backend.cancel = lambda: None
        @asynccontextmanager
        async def parent(app):
            yield
        async def run():
            async with self.service.lifecycle(parent)(None):
                self.assertIsNone(self.service.graph._index_jobs)
        asyncio.run(run())
        self.assertIsNone(self.service.graph._index_jobs)

    def ready(self):
        job = self.store.create('owner', self.request)
        for _ in range(7):
            self.service.tick(job['id'])
        job = self.store.get(job['id'])
        self.assertEqual('MERGE_READY', job['state'])
        return job

    def test_durable_job_runs_to_ready_without_an_android_connection_and_waits(self):
        job = self.ready()
        self.assertNotIn('merge', self.backend.calls)
        self.assertEqual([], self.store.due())
        self.service.tick(job['id'])
        self.assertNotIn('merge', self.backend.calls)
        reopened = EngineeringStore(self.runtime, lambda: self.time).get(job['id'], 'owner')
        self.assertEqual(job, reopened)
        self.assertIsNone(self.store.get(job['id'], 'someone_else'))
        updates = self.store.updates(job['id'], 2)
        self.assertTrue(all(update['revision'] > 2 for update in updates))
        self.assertEqual(job['revision'], updates[-1]['revision'])
        self.assertTrue(public_job(job)['merge_ready'])

    def test_journey_projects_only_accepted_current_inventory_names(self):
        job = self.ready()
        data = job['data']
        job['request']['acceptance'] = [{'id': 'task', 'checks': ['compile', 'test']}]
        readiness = data['readiness']
        receipt = {'schema': 'gateway.ci-context-inventory.v1', 'status': 'COMPLETE',
                   'repository': job['request']['repository'], 'pr': data['pr'], 'head_sha': data['head_sha'],
                   'base_sha': 'a' * 40, 'expected_count': 250, 'observed_count': 250,
                   'pages': 3, 'contexts_sha256': 'f' * 64}
        readiness.update(pr=data['pr'], head_sha=data['head_sha'], base_sha=receipt['base_sha'],
                         check_inventory={'completeness': receipt, 'rejected_names': ['compile', 'unrelated'],
                                          'pending_names': ['test', 'unrelated']})
        observation = public_job(job)['ci_observation']
        self.assertEqual(['compile'], observation['failed_requirement_checks'])
        self.assertEqual(['test'], observation['pending_requirement_checks'])
        receipt['observed_count'] = 249
        self.assertNotIn('pending_requirement_checks', public_job(job)['ci_observation'] or {})
        data['head_sha'] = 'e' * 40
        self.assertIsNone(public_job(job)['ci_observation'])

    def test_every_material_checkpoint_reconstructs_deterministically_without_authority(self):
        created = self.store.create('owner', self.request)
        origin = self.store.reconstruct(created['id'], 'owner')
        self.assertTrue(origin['reconstruction']['history_complete'])
        self.assertEqual(0, origin['reconstruction']['sequence'])
        self.assertEqual('PLAN', origin['task']['state'])

        claimed, lease, _ = self.store.claim(created['id'])
        claimed_state = self.store.reconstruct(created['id'], 'owner')
        self.assertEqual(1, claimed_state['reconstruction']['sequence'])
        self.assertTrue(claimed_state['reconstruction']['lease_active_observed'])
        self.assertNotIn('_execution_lease', claimed_state['task'])

        self.store.save_adaptive_planning(claimed, {'complexity': 'high'})
        checkpoint = self.store.reconstruct(created['id'], 'owner')
        self.assertEqual(2, checkpoint['reconstruction']['sequence'])
        self.assertEqual(claimed['revision'], checkpoint['task']['revision'])
        self.assertEqual({'complexity': 'high'}, checkpoint['task']['data']['adaptive_planning'])
        self.assertFalse(checkpoint['reconstruction']['execution_authority_restored'])

        self.assertTrue(self.store.complete(claimed, lease, 'READ', {'head_sha': 'a' * 40}))
        completed = self.store.reconstruct(created['id'], 'owner')
        self.assertEqual(3, completed['reconstruction']['sequence'])
        self.assertEqual('READ', completed['task']['state'])
        self.assertFalse(completed['reconstruction']['lease_active_observed'])
        historical = self.store.reconstruct(created['id'], 'owner', 2)
        self.assertEqual(checkpoint, historical)

        reopened = EngineeringStore(self.runtime, lambda: self.time)
        self.assertEqual(completed, reopened.reconstruct(created['id'], 'owner'))
        self.assertIsNone(reopened.reconstruct(created['id'], 'someone-else'))

    def test_state_reconstruction_rejects_a_missing_transition(self):
        created = self.store.create('owner', self.request)
        claimed, _lease, _ = self.store.claim(created['id'])
        self.store.save_adaptive_planning(claimed, {'complexity': 'high'})
        self.store.tx(lambda db: db.execute(
            'DELETE FROM engineering_state_history WHERE job_id=? AND sequence=1', (created['id'],)))
        with self.assertRaisesRegex(ValueError, 'history is incomplete'):
            self.store.reconstruct(created['id'], 'owner')

    def test_existing_task_migrates_as_an_honest_incomplete_baseline(self):
        created = self.store.create('owner', self.request)
        def remove_new_schema(db):
            db.execute('DROP TRIGGER engineering_state_history_insert')
            db.execute('DROP TRIGGER engineering_state_history_update')
            db.execute('DROP TABLE engineering_state_history')
            db.execute("DELETE FROM gateway_installation WHERE key='engineering_state_history_schema'")
        self.store.tx(remove_new_schema)
        reopened = EngineeringStore(self.runtime, lambda: self.time)
        retained = reopened.reconstruct(created['id'], 'owner')
        self.assertEqual(created['id'], retained['task']['id'])
        self.assertFalse(retained['reconstruction']['history_complete'])
        self.assertTrue(retained['reconstruction']['migrated_baseline'])
        self.assertEqual(1, retained['reconstruction']['transition_count'])

    def test_existing_revision_job_does_not_adopt_a_new_green_head(self):
        request = dict(self.request, source_sha='a' * 40,
                       acceptance=[dict(self.request['acceptance'][0], type='BEHAVIOR_VERIFICATION')])
        created = self.store.create('owner', request)
        job, lease, _ = self.store.claim(created['id'])
        job['data'].update(head_sha='a' * 40, pr=7)
        self.store.complete(job, lease, 'CI', {})
        self.backend.evidence['head_sha'] = 'c' * 40
        with patch.object(self.backend, 'reconcile_ci_head', create=True) as reconcile:
            self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        reconcile.assert_not_called()
        self.assertEqual('NEEDS_INPUT', saved['state'])
        self.assertEqual('a' * 40, saved['data']['head_sha'])
        self.assertNotIn('readiness', saved['data'])
        self.assertEqual(['inspect'], self.backend.calls)

    def test_github_intent_precedes_transport_survives_interruption_and_fences_old_owners(self):
        clock = patch("v14.engineering_backend.time.time", side_effect=lambda: self.time)
        clock.start()
        self.addCleanup(clock.stop)
        from v14.engineering_backend import GitHubEngineeringBackend
        from v14.engineering_trace import history
        backend = GitHubEngineeringBackend(self.runtime)
        backend.token = Mock(return_value='private-fixture')
        backend.record_request_start = self.backend.record_request_start
        backend.record_evidence = self.backend.record_evidence
        job_id = self.store.create('owner', self.request)['id']
        job, _, _ = self.store.claim(job_id)
        def interrupted(*args, **kwargs):
            current = history(self.store, 'owner', job_id)
            self.assertEqual(1, current['window']['github_unresolved_intents'])
            self.assertEqual(0, current['window']['github_requests'])
            self.assertEqual('READ', current['events'][0]['request_role'])
            raise SystemExit('simulated process termination')
        with patch('v14.engineering_backend.requests.request', side_effect=interrupted), self.assertRaises(SystemExit):
            backend.api('/repos/owner/repo', job=job)
        self.time += 300
        reopened = EngineeringStore(self.runtime, lambda: self.time)
        reopened.recover()
        active, _, _ = reopened.claim(job_id)
        self.assertIsNone(history(reopened, 'another-owner', job_id))
        with patch('v14.engineering_backend.requests.request') as transport:
            with self.assertRaises(ExecutionBindingError):
                backend.api('/repos/owner/repo', job=job)
            transport.assert_not_called()
            response = transport.return_value.__enter__.return_value
            response.status_code = 204
            response.headers = {}
            backend.api('/repos/owner/repo', job=active)
            transport.assert_called_once()
        page = history(reopened, 'owner', job_id)
        self.assertEqual((1, 1), (page['window']['github_requests'], page['window']['github_unresolved_intents']))
        old, retry, observed = [row for row in page['events'] if row['kind'].startswith('GITHUB')]
        self.assertNotEqual(old['physical_request_id'], retry['physical_request_id'])
        self.assertEqual(observed['physical_request_id'], retry['physical_request_id'])
        self.assertNotIn('private-fixture', json.dumps(page))
        self.assertNotIn('/repos/', json.dumps(page))
        for index, role in enumerate(('ACTOR_CHECK', 'LOG_DOWNLOAD', 'ARTIFACT_REDIRECT', 'ARTIFACT_DOWNLOAD')):
            backend.record_request_start(active, f'ghr_{index:032x}', role, None)
        self.assertEqual(5, history(reopened, 'owner', job_id)['window']['github_unresolved_intents'])

    def test_checkpoint_timing_stays_with_winning_lease_and_is_removed_with_job(self):
        from v14.engineering_trace import history
        job_id = self.store.create('owner', self.request)['id']
        old, old_lease, _ = self.store.claim(job_id)
        self.time += 300
        self.store.recover()
        active, lease, _ = self.store.claim(job_id)
        self.assertFalse(self.store.complete(old, old_lease, 'READ', {}))
        self.assertEqual([], history(self.store, 'owner', job_id)['events'])
        self.assertTrue(self.store.complete(active, lease, 'READ', {'private-value': 'hidden'}))
        page = history(self.store, 'owner', job_id)
        row, = page['events']
        self.assertEqual(('CHECKPOINT', 'PLAN', active['revision']), (row['kind'], row['phase'], row['revision']))
        for key in ('serialize_us', 'prepare_us', 'write_us'):
            self.assertGreaterEqual(row[key], 0)
            self.assertEqual({'count': 1, 'total': row[key]}, page['window']['checkpoint_' + key])
        self.assertGreater(row['saved_bytes'], 0)
        self.assertNotIn('hidden', json.dumps(page))
        self.assertIsNone(page['window']['github_transport_ms']['total'])
        self.store.tx(lambda db: db.execute('DELETE FROM engineering_jobs WHERE id=?', (job_id,)))
        self.assertEqual(0, self.store.tx(lambda db: db.execute(
            'SELECT COUNT(*) FROM engineering_trace WHERE job_id=?', (job_id,)).fetchone()[0]))

    def test_phase_timing_separates_eligible_queue_delay_and_measured_execution(self):
        created = self.store.create('owner', self.request)
        self.assertEqual({}, public_job(created)['phase_timings'])
        job_id = created['id']
        self.time += 2.5
        with patch('v14.engineering.time.monotonic_ns',
                   side_effect=[1_000_000_000, 1_075_000_000, 4_000_000_000, 4_015_000_000]):
            first, lease, _ = self.store.claim(job_id)
            self.assertTrue(self.store.complete(first, lease, 'READ', {}, delay=120))
            self.time += 123
            second, lease, _ = self.store.claim(job_id)
            self.assertTrue(self.store.complete(second, lease, 'READ', {}))
        result = public_job(self.store.get(job_id))['phase_timings']
        self.assertEqual({'PLAN': {'executions': 1, 'execution_ms': 75, 'queue_observations': 1, 'queue_wait_ms': 2500},
                          'READ': {'executions': 1, 'execution_ms': 15, 'queue_observations': 1, 'queue_wait_ms': 3000}},
                         result)

    def test_reclaimed_phase_only_counts_new_owner_and_omits_unknown_queue_wait(self):
        job_id = self.store.create('owner', self.request)['id']
        with patch('v14.engineering.time.monotonic_ns',
                   side_effect=[1_000_000_000, 9_000_000_000, 9_009_000_000, 9_030_000_000,
                                12_000_000_000, 12_012_000_000]):
            old, old_lease, _ = self.store.claim(job_id)
            self.time += 300
            self.store.recover()
            active, lease, recovering = self.store.claim(job_id)
            self.assertTrue(recovering)
            self.assertFalse(self.store.complete(old, old_lease, 'READ', {}))
            self.assertTrue(self.store.complete(active, lease, 'PLAN', {}))
            self.assertEqual({'PLAN': {'executions': 1, 'execution_ms': 30}},
                             public_job(self.store.get(job_id))['phase_timings'])
            # Jobs can wake early or the host clock can move backwards.
            self.time -= 10
            early, lease, _ = self.store.claim(job_id)
            self.assertTrue(self.store.complete(early, lease, 'READ', {}))
        self.assertEqual({'PLAN': {'executions': 2, 'execution_ms': 42}},
                         public_job(self.store.get(job_id))['phase_timings'])
        self.assertNotIn('_phase_start_ns', self.store.get(job_id))

    def test_unchanged_verification_reaches_ci_when_the_selected_model_is_down(self):
        from v14.engineering_backend import GitHubEngineeringBackend
        from v14.engineering_validation import patch_identity

        head, base, tree = 'a' * 40, 'b' * 40, 'c' * 40
        branch = self.request['branch']
        request = dict(self.request, source_branch=branch, source_sha=head,
                       adopt_pr={'number': 7, 'head_sha': head, 'base_sha': base},
                       acceptance=[dict(self.request['acceptance'][0], type='BEHAVIOR_VERIFICATION')])
        created = self.store.create('owner', request)
        job, lease, _ = self.store.claim(created['id'])
        job['data'].update(head_sha=head, base_sha=base, pr=7, changes=[], files={})
        self.assertTrue(self.store.complete(job, lease, 'REVIEW', {}))
        backend = GitHubEngineeringBackend(self.runtime)
        backend.identity = Mock(return_value={'id': 1})
        backend.token = Mock(return_value='fixture')
        unavailable = ExecutionBindingError('EXECUTION_BACKEND_UNAVAILABLE', 'Selected inference is down')
        backend.model = Mock(side_effect=unavailable)
        self.service.capabilities._probe = Mock(side_effect=unavailable)
        repo = {'full_name': request['repository']}
        pull = {'number': 7, 'state': 'open', 'html_url': 'https://github.com/owner/repo/pull/7',
                'head': {'sha': head, 'ref': branch, 'repo': repo},
                'base': {'sha': base, 'ref': request['base'], 'repo': repo}}
        backend.api = Mock(side_effect=[pull, {'sha': head, 'tree': {'sha': tree}}])
        self.backend.step = backend.step
        validation = {'status': 'PASSED', 'scope': 'complete', 'source_sha': head,
                      'patch_identity': patch_identity(head, []),
                      'requirement_evidence': [{'requirement_id': 'build-fix', 'kind': 'behavior_test',
                                                'status': 'PASSED', 'scope': 'behavior'}]}
        with patch('v14.engineering_source.prepare_source', return_value={'status': 'READY'}) as prepare, \
                patch('v14.engineering_backend.validate_checkout', return_value=validation) as validate:
            self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('CI', saved['state'], saved['message'])
        self.assertEqual('review', saved['data']['last_completed_stage'])
        self.assertEqual(validation, saved['data']['local_validation'])
        self.assertTrue(saved['data']['requirement_evidence_refs'])
        self.assertNotIn('review', saved['data'])
        self.assertEqual([], saved['data']['changes'])
        self.assertEqual(['/repos/owner/repo/pulls/7', '/repos/owner/repo/git/commits/' + head],
                         [call.args[0] for call in backend.api.call_args_list])
        self.assertEqual(tree, prepare.call_args.args[2])
        self.assertEqual([], validate.call_args.args[1])
        backend.model.assert_not_called()
        self.service.capabilities._probe.assert_not_called()

    def test_adopted_head_runs_new_local_checks_before_another_ci_observation(self):
        from v14.engineering_validation import patch_identity
        created = self.store.create('owner', self.request)
        job, lease, _ = self.store.claim(created['id'])
        old, new = 'a' * 40, 'c' * 40
        job['data'].update(head_sha=old, pr=7, local_validation={'status': 'PASSED', 'source_sha': old})
        self.store.complete(job, lease, 'CI', {})
        self.backend.evidence['head_sha'] = new
        def validate(current):
            self.assertEqual(new, current['data']['head_sha'])
            return {'status': 'PASSED', 'source_sha': new, 'scope': 'complete',
                    'patch_identity': patch_identity(new, []),
                    'requirement_evidence': [{'requirement_id': 'build-fix', 'kind': 'behavior_test',
                                              'name': 'build-fix', 'scope': 'behavior', 'status': 'PASSED'}]}
        with patch.object(self.backend, 'reconcile_ci_head', return_value={'head_sha': new}, create=True), \
                patch.object(self.backend, 'validate_reconciled_head', side_effect=validate, create=True) as rerun:
            self.service.tick(job['id'])
            adopted = self.store.get(job['id'])
            self.assertEqual(new, adopted['data']['head_sha'])
            self.assertNotIn('local_validation', adopted['data'])
            rerun.assert_not_called()
            self.service.tick(job['id'])
            revalidated = self.store.get(job['id'])
            self.assertEqual('CI', revalidated['state'])
            self.assertEqual(new, revalidated['data']['branch_validated_head'])
            self.service.tick(job['id'])
        rerun.assert_called_once()
        self.assertEqual('MERGE_READY', self.store.get(job['id'])['state'])
        self.assertEqual(['inspect', 'inspect', 'inspect'], self.backend.calls)

    def test_duplicate_creation_returns_original_and_conflicting_payload_rejected(self):
        first = self.store.create('owner', self.request)
        self.assertEqual(first['id'], self.store.create('owner', self.request)['id'])
        with self.assertRaises(ValueError):
            self.store.create('owner', dict(self.request, objective='different'))

    def test_full_history_preserves_original_request_reconciliation_and_rejects_new_jobs(self):
        created = self.store.create('owner', self.request)
        with patch('v14.engineering.ENGINEERING_HISTORY_LIMIT', 1):
            self.assertEqual(created['id'], self.store.create('owner', self.request)['id'])
            with self.assertRaises(ExecutionBindingError) as rejected:
                self.store.create('owner', dict(self.request, request_id='new-request'))
            self.assertEqual('ENGINEERING_HISTORY_CAPACITY', rejected.exception.code)
            self.assertEqual(409, rejected.exception.status)
        self.assertEqual(created['id'], self.store.get(created['id'], 'owner')['id'])
        self.assertEqual(1, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))
        self.assertEqual([], self.backend.calls)

    def test_registered_history_releases_admission_slots_without_losing_request_identity(self):
        from v14.engineering_backup import backup, register_history_archive, history_capacity
        from v14.engineering_crypto import EngineeringCipher

        first = self.store.create('owner', self.request)
        cancelled = self.store.control(first['id'], 'owner', 'cancel', first['revision'])
        self.assertEqual('CANCELLED', cancelled['state'])
        before_events = self.store.updates(first['id'])
        self.store.tx(lambda db: EngineeringCipher.key(db, create=True))
        database = Path(self.temp.name) / 'jobs.db'
        archive = Path(self.temp.name) / 'history.enc'
        backup(database, archive, 'long private password')
        with patch('v14.engineering.ENGINEERING_HISTORY_LIMIT', 1):
            with self.assertRaises(ExecutionBindingError):
                self.store.create('owner', dict(self.request, request_id='new-request'))
            registered = register_history_archive(archive, database, 'long private password')
            self.assertEqual(1, registered['registered_terminal_jobs'])
            second = self.store.create('owner', dict(self.request, request_id='new-request'))
            self.assertNotEqual(first['id'], second['id'])
            self.assertEqual(first['id'], self.store.create('owner', self.request)['id'])
            with self.assertRaises(ValueError):
                self.store.create('owner', dict(self.request, objective='changed'))
            self.assertIsNone(self.store.claim(first['id']))
            self.assertIsNone(self.store.get(first['id'], 'other'))
            self.assertEqual(before_events, self.store.updates(first['id']))
        with patch('v14.engineering.ENGINEERING_RETAINED_HISTORY_LIMIT', 2):
            with self.assertRaises(ExecutionBindingError):
                self.store.create('owner', dict(self.request, request_id='third-request'))
        self.assertEqual({'retained': 2, 'credited': 1, 'uncredited': 1}, self.store.tx(history_capacity))

    def test_android_wire_contract_requires_explicit_scope_and_derives_only_an_owned_branch(self):
        fixture = json.loads((Path(__file__).resolve().parents[1] / 'contracts/engineering-request-scope-v1.json').read_text())
        request = fixture['request']
        accepted = validate_request(request)
        self.assertEqual(fixture['expected_working_branch'], accepted['branch'])
        self.assertEqual('main', accepted['source_branch'])
        self.assertEqual(request['source_sha'], accepted['source_sha'])
        self.assertNotEqual(accepted['base'], accepted['branch'])
        cases = [
            ({key: value for key, value in request.items() if key != 'task_scope'}, 'ENGINEERING_TASK_SCOPE_REQUIRED', 'task_scope'),
            ({key: value for key, value in request.items() if key != 'source_sha'}, 'ENGINEERING_SOURCE_REVISION_REQUIRED', 'source_sha'),
            (dict(request, source_sha='private-invalid-sha'), 'ENGINEERING_SOURCE_REVISION_INVALID', 'source_sha'),
        ]
        for invalid, reason, field in cases:
            with self.subTest(reason=reason), self.assertRaises(ValueError) as rejected:
                validate_request(invalid)
            details = state_or_input_rejection(rejected.exception)
            self.assertEqual(reason, details['reasonCode'])
            self.assertEqual([field], details['invalid_fields'])
            self.assertEqual('request_validation', details['failed_stage'])
            self.assertNotIn('private-invalid-sha', json.dumps(details))
        for scope in ('read', 'plan'):
            read_request = {key: value for key, value in dict(request, task_scope=scope).items() if key != 'source_sha'}
            scoped = validate_request(read_request)
            self.assertEqual('main', scoped['branch'])
            self.assertEqual(scope, scoped['task_scope'])

    def test_explicit_default_scope_reconciles_legacy_job_without_rewriting_accepted_bytes(self):
        self.assertNotIn('task_scope', self.request)
        job = self.store.create('owner', self.request)
        before = self.store.tx(lambda db: db.execute('SELECT data,request_digest FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone())
        restored = self.store.create('owner', dict(self.request, task_scope='implement'))
        self.assertEqual(job, restored)
        self.assertNotIn('task_scope', restored['request'])
        after = self.store.tx(lambda db: db.execute('SELECT data,request_digest FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone())
        self.assertEqual(before, after)
        for scope in ('read', 'plan'):
            with self.subTest(scope=scope), self.assertRaises(ValueError):
                self.store.create('owner', dict(self.request, task_scope=scope))
        self.assertEqual(1, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))
        self.assertEqual([], self.backend.calls)

    def test_legacy_scope_compatibility_never_erases_explicit_accepted_authority(self):
        for scope in ('read', 'plan', 'implement'):
            with self.subTest(scope=scope):
                request = dict(self.request, request_id='explicit-' + scope, task_scope=scope)
                job = self.store.create('owner', request)
                omitted = {key: value for key, value in request.items() if key != 'task_scope'}
                with self.assertRaises(ValueError):
                    self.store.create('owner', omitted)
                for changed_scope in {'read', 'plan', 'implement'} - {scope}:
                    with self.assertRaises(ValueError):
                        self.store.create('owner', dict(request, task_scope=changed_scope))
                self.assertEqual(scope, self.store.get(job['id'])['request']['task_scope'])
        self.assertEqual(3, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))
        self.assertEqual([], self.backend.calls)

    def test_new_default_is_frozen_ultra_and_explicit_smaller_limits_remain_authoritative(self):
        original = copy.deepcopy(self.request)
        job = self.store.create('owner', self.request)
        self.assertEqual(24 * 3600, job['deadline'] - job['created_at'])
        self.assertEqual(DEFAULT_EXECUTION_BUDGET, job['request']['execution_budget'])
        self.assertEqual(original, self.request)
        self.assertEqual(job['id'], self.store.create('owner', self.request)['id'])
        public = public_job(job)
        self.assertEqual(24, public['duration_hours'])
        self.assertEqual(DEFAULT_EXECUTION_BUDGET, public['execution_budget'])
        small = self.store.create('owner', dict(self.request, request_id='smaller', duration_hours=3,
                                              execution_budget={'model_calls': 8, 'model_tokens': 4096}))
        self.assertEqual(3 * 3600, small['deadline'] - small['created_at'])
        self.assertEqual(8, small['request']['execution_budget']['model_calls'])
        self.assertEqual(4096, small['request']['execution_budget']['model_tokens'])
        with self.assertRaises(ValueError):
            self.store.create('owner', dict(self.request, execution_budget={'model_calls': 8}))
        with self.assertRaises(ValueError):
            validate_request(dict(self.request, execution_budget={'model_calls': 513}))

    def test_legacy_lost_response_reconciles_without_upgrading_frozen_budget_or_dispatching(self):
        job = self.store.create('owner', self.request)
        legacy = copy.deepcopy(job)
        legacy['request'] = validate_request(self.request)
        legacy['deadline'] = legacy['created_at'] + 3 * 3600
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET data=?,request_digest=? WHERE id=?',
                                           (json.dumps(legacy), digest(legacy['request']), job['id'])))
        restored = self.store.create('owner', self.request)
        self.assertEqual(job['id'], restored['id'])
        self.assertEqual(3, restored['request']['duration_hours'])
        self.assertNotIn('execution_budget', restored['request'])
        self.assertEqual(legacy['deadline'], restored['deadline'])
        self.assertEqual(LEGACY_EXECUTION_BUDGET, public_job(restored)['execution_budget'])
        with self.assertRaises(ValueError):
            self.store.create('owner', dict(self.request, duration_hours=24))
        self.assertEqual(1, self.store.tx(lambda db: db.execute('SELECT COUNT(*) FROM engineering_jobs').fetchone()[0]))
        self.assertEqual([], self.backend.calls)

    def test_worker_matches_admission_and_revoked_permissions_stop_execution(self):
        devices = SimpleNamespace(list_devices=lambda: [('paired', 'phone', 0, 1000), ('revoked', 'old', 1, 1000)])
        config = SimpleNamespace(mode='loopback', legacy_bearer=True)
        self.assertTrue(principal_authorized(config, 'local:single-user', devices))
        self.assertTrue(principal_authorized(config, 'paired', devices))
        self.assertFalse(principal_authorized(config, 'revoked', devices))
        config = SimpleNamespace(mode='trusted_proxy', trusted_users={'user': {'principalId': 'owner', 'scopes': ['engineering']}})
        self.assertTrue(principal_authorized(config, 'tailnet:owner', devices))
        config.trusted_users['user']['scopes'] = ['chat', 'jobs', 'tools']
        self.assertFalse(principal_authorized(config, 'tailnet:owner', devices))
        job = self.store.create('owner', self.request)
        self.service.authorized = lambda job: False
        self.service.tick(job['id'])
        self.assertEqual('NEEDS_INPUT', self.store.get(job['id'])['state'])
        self.assertEqual([], self.backend.calls)

    def test_exact_user_approval_merges_once_and_verifies(self):
        job = self.ready()
        self.service.approve(job['id'], 'owner', job['revision'], 7, 'a' * 40)
        self.service.tick(job['id'])
        self.service.tick(job['id'])
        self.service.tick(job['id'])
        self.assertEqual(1, self.backend.calls.count('merge'))
        self.assertEqual('COMPLETED', self.store.get(job['id'])['state'])

    def enable_full_batch(self):
        policy = patch(
            'v14.engineering.load_batch_policy',
            return_value=dict(BATCH_POLICY_DEFAULTS, default_mode='full', full_enabled=True),
        )
        policy.start()
        self.addCleanup(policy.stop)
        self.request.update(execution_mode='full', batch_policy_version=1)

    def test_full_batch_tracks_approval_through_verified_completion(self):
        self.enable_full_batch()
        job = self.ready()
        self.service.approve(job['id'], 'owner', job['revision'], 7, 'a' * 40)
        approved = self.store.get(job['id'])
        self.assertEqual('MERGE', public_job(approved)['batch_progress']['current_phase'])
        self.service.tick(job['id'])
        self.service.tick(job['id'])
        reopened = EngineeringStore(self.runtime, lambda: self.time).get(job['id'], 'owner')
        self.assertEqual('COMPLETED', reopened['state'])
        self.assertEqual('completed', public_job(reopened)['batch_progress']['status'])
        self.assertEqual('VERIFY', public_job(reopened)['batch_progress']['current_phase'])
        self.assertEqual(1, self.backend.calls.count('merge'))

    def test_full_batch_tracks_cancel_without_accepting_late_worker_output(self):
        self.enable_full_batch()
        job = self.store.create('owner', self.request)
        claimed, lease, _ = self.store.claim(job['id'])
        self.assertEqual('running', public_job(self.store.get(job['id']))['batch_progress']['current_state'])
        cancelled = self.store.control(job['id'], 'owner', 'cancel', job['revision'])
        self.assertEqual('cancelling', public_job(cancelled)['batch_progress']['status'])
        self.assertFalse(self.store.complete(claimed, lease, 'READ', {'ok': True}))
        stored = self.store.get(job['id'])
        self.assertEqual('CANCELLED', stored['state'])
        self.assertEqual('cancelled', public_job(stored)['batch_progress']['status'])
        self.assertEqual(0, public_job(stored)['batch_progress']['completed'])

    def test_full_batch_tracks_changed_readiness_and_request_changes(self):
        self.enable_full_batch()
        job = self.ready()
        self.backend.evidence['checks_passed'] = False
        with self.assertRaises(ValueError):
            self.service.approve(job['id'], 'owner', job['revision'], 7, 'a' * 40)
        waiting = self.store.get(job['id'])
        self.assertEqual('CI', waiting['state'])
        self.assertEqual('CI', public_job(waiting)['batch_progress']['current_phase'])
        changed = self.store.control(job['id'], 'owner', 'request_changes', waiting['revision'])
        self.assertEqual('needs_attention', public_job(changed)['batch_progress']['status'])
        cancelled = self.store.control(job['id'], 'owner', 'cancel', changed['revision'])
        self.assertEqual('cancelled', public_job(cancelled)['batch_progress']['status'])
        self.assertNotIn('merge', self.backend.calls)

    def test_full_batch_model_wait_is_visible_and_claimed_as_running_when_due(self):
        self.enable_full_batch()
        self.backend.step = lambda *args: (_ for _ in ()).throw(ExecutionBindingError('EXECUTION_MODEL_LOADING', 'Loading'))
        job = self.store.create('owner', self.request)
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual('waiting_model', public_job(waiting)['batch_progress']['current_state'])
        self.assertIsNone(self.store.claim(job['id']))
        self.time = waiting['provider_wait']['retry_at'] + 1
        claimed, _, _ = self.store.claim(job['id'])
        self.assertEqual('running', public_job(claimed)['batch_progress']['current_state'])
        self.assertEqual(0, public_job(claimed)['batch_progress']['completed'])

    def test_head_base_policy_and_expiry_invalidate_approval(self):
        for key, value in [('head_sha', 'd' * 40), ('base_sha', 'd' * 40), ('policy_verified', False), ('reviews_satisfied', False), ('draft', True), ('checks_passed', False), ('expired', True)]:
            with self.subTest(key=key):
                self.request['request_id'] = key
                self.backend.evidence.update(head_sha='a' * 40, base_sha='b' * 40, policy_verified=True, reviews_satisfied=True, draft=False, checks_passed=True)
                job = self.ready()
                self.service.approve(job['id'], 'owner', job['revision'], 7, 'a' * 40)
                if key == 'expired':
                    self.time += 1801
                else:
                    self.backend.evidence[key] = value
                self.service.tick(job['id'])
                self.assertEqual('CI', self.store.get(job['id'])['state'])
                self.assertIsNone(self.store.get(job['id'])['approval'])
        self.assertNotIn('merge', self.backend.calls)

    def test_model_cannot_approve_and_wrong_owner_or_sha_is_rejected(self):
        job = self.ready()
        for principal, sha in [('other', 'a' * 40), ('owner', 'd' * 40)]:
            with self.assertRaises(ValueError):
                self.service.approve(job['id'], principal, job['revision'], 7, sha)
        self.assertNotIn('merge', self.backend.calls)

    def test_crash_after_dispatch_reconciles_without_repeating_write(self):
        job = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(job['id'])
        self.assertEqual('COMMIT', self.store.get(job['id'])['state'])
        self.assertIsNotNone(self.store.claim(job['id']))  # Simulate process death during I/O.
        self.store.recover()
        self.backend.recovered = {'head_sha': 'a' * 40}
        EngineeringService(self.store, self.backend).tick(job['id'])
        self.assertEqual('OPEN_PR', self.store.get(job['id'])['state'])
        self.assertNotIn('COMMIT', self.backend.calls)
        self.assertIn('reconcile:COMMIT', self.backend.calls)

    def test_restart_reconciliation_restores_original_publication_receipt_from_durable_journal(self):
        created = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(created['id'])
        job, _, _ = self.store.claim(created['id'])
        job['data']['execution_integrity'] = 'VERIFIED'
        self.backend.physical_operation_journal = True
        operations = self.service.operations
        head = 'c' * 40
        operation = operations.prepare(job, 'PATCH', '/repos/owner/repo/git/refs/heads/feature%2Fjob',
                                       {'sha': head, 'force': False})
        operations.dispatch(job, operation)
        # Crash before a stage checkpoint publishes latest_operation.
        self.assertNotIn('latest_operation', self.store.get(job['id'])['data'])
        self.store.recover()
        self.backend.recovered = {'head_sha': head}
        restored = EngineeringService(self.store, self.backend)
        restored.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('OPEN_PR', saved['state'])
        self.assertEqual(operation['operation_id'], saved['data']['latest_operation']['operation_id'])
        proof = saved['data']['mutation_reconciliations'][0]
        self.assertEqual('gateway.mutation-reconciliation.v2', proof['schema'])
        self.assertEqual(operation['revision'], proof['operation_revision'])
        self.assertEqual({'head_sha': head}, restored.artifacts.json_value(saved, proof['remote_result_ref']))
        self.assertEqual(operation['operation_id'], proof['operation_id'])
        self.assertEqual('DISPATCHED', proof['original_state'])
        self.assertEqual(head, proof['verified_head_sha'])
        self.assertTrue(proof['remote_state_verified'])
        self.assertFalse(proof['replay_performed'])
        self.assertEqual('DISPATCHED', restored.operations.page(saved)['operations'][0]['state'])
        self.assertNotIn('COMMIT', self.backend.calls)

    def test_restart_does_not_attribute_remote_commit_to_tree_or_wrong_ref_intent(self):
        for kind in ('tree', 'wrong-ref-sha', 'failed-ref'):
            with self.subTest(kind=kind):
                # An unconfirmed ref dispatch must keep its branch reserved.
                # Give the independent failure cases separate real targets.
                branch = 'feature/' + kind
                created = self.store.create('owner', dict(self.request, request_id='reconcile-' + kind, branch=branch))
                for _ in range(4):
                    self.service.tick(created['id'])
                job, _, _ = self.store.claim(created['id'])
                job['data']['execution_integrity'] = 'VERIFIED'
                self.backend.physical_operation_journal = True
                operations = self.service.operations
                head = 'c' * 40
                if kind == 'tree':
                    operation = operations.prepare(job, 'POST', '/repos/owner/repo/git/trees', {'tree': []})
                else:
                    operation = operations.prepare(job, 'PATCH', '/repos/owner/repo/git/refs/heads/feature%2F' + kind,
                                                   {'sha': 'd' * 40 if kind == 'wrong-ref-sha' else head, 'force': False})
                operations.dispatch(job, operation)
                if kind == 'failed-ref':
                    operations.finish(job, operation, {'http_status': 422}, 422)
                self.store.recover()
                self.backend.recovered = {'head_sha': head}
                self.service.tick(job['id'])
                saved = self.store.get(job['id'])
                self.assertEqual('NEEDS_INPUT', saved['state'])
                self.assertFalse(saved['data'].get('mutation_reconciliations'))
                self.assertNotIn('COMMIT', self.backend.calls)

    def test_unknown_mutation_stops_for_reconciliation(self):
        job = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(job['id'])
        self.store.claim(job['id'])
        self.store.recover()
        self.service.tick(job['id'])
        self.assertEqual('NEEDS_INPUT', self.store.get(job['id'])['state'])
        self.assertNotIn('COMMIT', self.backend.calls)

    def test_cancellation_wins_over_late_completion(self):
        job = self.store.create('owner', self.request)
        claimed, lease, _ = self.store.claim(job['id'])
        self.store.control(job['id'], 'owner', 'cancel', job['revision'])
        self.assertFalse(self.store.complete(claimed, lease, 'READ', {'ok': True}))
        self.assertEqual('CANCELLED', self.store.get(job['id'])['state'])

    def test_network_interruption_waits_durably_beyond_twelve_attempts_and_recovers(self):
        job = self.store.create('owner', self.request)
        original_step = self.backend.step
        failures = [0]

        def temporarily_offline(current, phase):
            if failures[0] < 16:
                failures[0] += 1
                raise requests.ConnectionError('offline')
            return original_step(current, phase)

        self.backend.step = temporarily_offline
        for attempt in range(1, 17):
            self.service.tick(job['id'])
            waiting = self.store.get(job['id'])
            self.assertEqual('PLAN', waiting['state'])
            self.assertEqual(0, waiting['stalls'])
            self.assertEqual(attempt, waiting['connection_retries'])
            self.assertEqual('TRANSIENT_TRANSPORT', waiting['provider_wait']['source'])
            self.assertEqual(waiting['revision'], waiting['provider_wait']['checkpoint_revision'])
            self.assertEqual('PLAN', waiting['provider_wait']['stage'])
            self.assertGreater(waiting['provider_wait']['retry_at'], self.time)
            self.assertNotIn(job['id'], self.store.due())
            # Even an explicit tick must honor the saved retry deadline.
            self.service.tick(job['id'])
            self.assertEqual(attempt, failures[0])
            self.time = waiting['provider_wait']['retry_at'] + .1
        self.store.recover()
        self.service.tick(job['id'])
        recovered = self.store.get(job['id'])
        self.assertEqual('READ', recovered['state'])
        self.assertEqual(0, recovered['connection_retries'])
        self.assertNotIn('provider_wait', recovered)
        self.assertEqual(16, failures[0])

    def test_public_job_reports_sanitized_retry_source_attempts_and_deadline(self):
        job = self.store.create('owner', self.request)
        job['provider_wait'] = {'retry_at': self.time + 120, 'source': 'TRANSIENT_TRANSPORT', 'attempts': 16}
        snapshot = public_job(job)
        self.assertEqual(self.time + 120, snapshot['provider_retry_at'])
        self.assertEqual('TRANSIENT_TRANSPORT', snapshot['provider_retry_source'])
        self.assertEqual(16, snapshot['provider_retry_attempts'])
        job['provider_wait'].update(source='unsafe private error text', attempts=-2)
        redacted = public_job(job)
        self.assertIsNone(redacted['provider_retry_source'])
        self.assertIsNone(redacted['provider_retry_attempts'])

    def test_gateway_suite_watchdogs_preserve_windows_durability_coverage(self):
        from check_gateway import suite_timeout
        self.assertEqual(480, suite_timeout('test_gateway_v14_engineering.py', 'win32'))
        self.assertEqual(120, suite_timeout('test_gateway_v14_engineering.py', 'linux'))
        self.assertEqual(600, suite_timeout('test_gateway_diagnostic_stress.py', 'win32'))
        self.assertEqual(600, suite_timeout('test_gateway_diagnostic_stress.py', 'linux'))
        self.assertEqual(120, suite_timeout('test_gateway_v14_debug.py', 'win32'))
        self.assertEqual(120, suite_timeout('test_gateway_v14_engineering_extended.py', 'win32'))

    def test_until_complete_checkpoints_one_thousand_steps_without_resetting_authority(self):
        job = self.store.create('owner', dict(self.request, duration_hours=0))
        self.service.tick(job['id'])
        self.service.tick(job['id'])
        start = self.store.get(job['id'])
        # Session renewal requires real progress. Empty successful callbacks
        # must exercise the separate no-progress guard, not renew indefinitely.
        self.backend.step = lambda current, phase: {'workspace_continue': True, 'workspace_receipts': [
            {'action': 'read', 'head_sha': current['data']['head_sha'], 'path': 'file',
             'blob_sha': 'd' * 40, 'start_line': current['steps'] + 1, 'end_line': current['steps'] + 1,
             'content_sha256': digest(str(current['steps']))}]}
        for index in range(1000):
            if index in (254, 510, 766):
                self.store.recover()
            self.service.tick(job['id'])
        current = self.store.get(job['id'])
        self.assertEqual('IMPLEMENT', current['state'])
        self.assertEqual(1002, current['steps'])
        self.assertEqual(4, current['execution_session']['number'])
        self.assertEqual(start['deadline'], current['deadline'])
        self.assertEqual(start['request'], current['request'])
        self.assertEqual(start['execution_binding'], current['execution_binding'])

    def test_continuous_ci_repair_renews_aggregate_budget_without_resetting_fingerprint(self):
        job = self.store.create('owner', dict(self.request, duration_hours=0))
        for index in range(25):
            self.assertTrue(EngineeringSupervisor.repair(job, str(index)))
        self.assertEqual(2, job['execution_session']['number'])
        self.assertTrue(all(EngineeringSupervisor.repair(job, '0') for _ in range(4)))
        self.assertFalse(EngineeringSupervisor.repair(job, '0'))

    def test_server_cooldown_is_preserved_in_the_durable_schedule(self):
        job = self.store.create('owner', self.request)
        response = requests.Response()
        response.status_code = 429
        response.headers['Retry-After'] = '90'
        self.backend.step = lambda *args: (_ for _ in ()).throw(requests.HTTPError('fixture limit', response=response))
        self.service.tick(job['id'])
        self.assertEqual('PLAN', self.store.get(job['id'])['state'])
        self.time += 89
        self.assertNotIn(job['id'], self.store.due())
        self.time += 2
        self.assertIn(job['id'], self.store.due())
        reopened = EngineeringStore(self.runtime, lambda: self.time)
        self.assertIn(job['id'], reopened.due())

    def test_long_provider_cooldown_resumes_same_stage_after_store_recovery(self):
        job = self.store.create('owner', self.request)
        original_step = self.backend.step
        response = requests.Response()
        response.status_code = 429
        response.headers['Retry-After'] = '600'
        attempts = []
        def step(current, phase):
            attempts.append((current['id'], phase))
            if len(attempts) == 1:
                raise requests.HTTPError('fixture rate limit', response=response)
            return original_step(current, phase)
        self.backend.step = step
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual('PLAN', waiting['state'])
        self.assertEqual('RETRY_AFTER', waiting['provider_wait']['source'])
        self.assertGreaterEqual(waiting['provider_wait']['retry_at'], self.time + 600)
        self.assertEqual(0, waiting['stalls'])
        self.store.recover()
        self.time += 599
        self.assertNotIn(job['id'], self.store.due())
        self.service.tick(job['id'])
        self.assertEqual([(job['id'], 'PLAN')], attempts)
        self.time += 2
        self.service.tick(job['id'])
        resumed = self.store.get(job['id'])
        self.assertEqual('READ', resumed['state'])
        self.assertNotIn('provider_wait', resumed)
        self.assertEqual([(job['id'], 'PLAN'), (job['id'], 'PLAN')], attempts)

    def test_repeated_provider_cooldowns_keep_the_durable_job_until_its_deadline(self):
        job = self.store.create('owner', self.request)
        response = requests.Response()
        response.status_code = 429
        response.headers['Retry-After'] = '1'
        self.backend.step = lambda *args: (_ for _ in ()).throw(requests.HTTPError('fixture rate limit', response=response))
        for attempt in range(1, 11):
            self.service.tick(job['id'])
            waiting = self.store.get(job['id'])
            self.assertEqual('PLAN', waiting['state'])
            self.assertEqual(attempt, waiting['provider_wait']['attempts'])
            self.assertEqual('RETRY_AFTER', waiting['provider_wait']['source'])
            self.assertEqual(0, waiting['stalls'])
            self.time = waiting['provider_wait']['retry_at'] + .1
        self.assertNotIn('blocked_reason', self.store.get(job['id'])['data'])

    def test_secondary_provider_limit_uses_the_same_durable_wait(self):
        job = self.store.create('owner', self.request)
        response = requests.Response()
        response.status_code = 403
        response.headers['X-RateLimit-Remaining'] = '0'
        response.headers['Retry-After'] = '45'
        self.backend.step = lambda *args: (_ for _ in ()).throw(requests.HTTPError('fixture secondary limit', response=response))

        self.service.tick(job['id'])

        waiting = self.store.get(job['id'])
        self.assertEqual('PLAN', waiting['state'])
        self.assertEqual('RETRY_AFTER', waiting['provider_wait']['source'])
        self.assertGreaterEqual(waiting['provider_wait']['retry_at'], self.time + 45)
        self.assertEqual(0, waiting['stalls'])
        self.assertNotIn('blocked_reason', waiting['data'])

    def test_selected_model_readiness_wait_resumes_the_same_bound_stage(self):
        job = self.store.create('owner', self.request)
        original_probe = self.service.capabilities._probe

        def not_loaded(*_args, **_kwargs):
            error = ExecutionBindingError(
                'EXECUTION_MODEL_NOT_LOADED',
                'The exact selected model is advertised but not loaded.',
                503,
            )
            error.retryable = True
            raise error

        self.service.capabilities._probe = not_loaded
        self.service.capabilities.cache.clear()
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual('PLAN', waiting['state'])
        self.assertEqual('MODEL_READINESS', waiting['provider_wait']['source'])
        self.assertIn('exact selected model', waiting['message'])
        self.assertNotIn('blocked_reason', waiting['data'])
        self.assertEqual(0, waiting['stalls'])
        self.assertEqual([], self.backend.calls)

        self.time = waiting['provider_wait']['retry_at'] + .1
        self.service.capabilities._probe = original_probe
        self.service.capabilities.cache.clear()
        self.service.tick(job['id'])
        resumed = self.store.get(job['id'])
        self.assertEqual('READ', resumed['state'])
        self.assertNotIn('provider_wait', resumed)
        self.assertEqual(['PLAN'], self.backend.calls)

    def test_stop_during_provider_cooldown_prevents_due_dispatch(self):
        job = self.store.create('owner', self.request)
        response = requests.Response()
        response.status_code = 429
        self.backend.step = lambda *args: (_ for _ in ()).throw(requests.HTTPError('fixture rate limit', response=response))
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual('APP_BACKOFF', waiting['provider_wait']['source'])
        self.store.control(job['id'], 'owner', 'cancel', waiting['revision'])
        self.time += 120
        self.assertNotIn(job['id'], self.store.due())
        self.assertEqual('CANCELLED', self.store.get(job['id'])['state'])

    def test_retryable_selected_backend_outage_retains_deadline_binding_and_due_stage(self):
        job = self.store.create('owner', self.request)
        original_probe = self.service.capabilities._probe
        attempts = []
        def unavailable(*args, **kwargs):
            attempts.append(1)
            error = ExecutionBindingError('EXECUTION_BACKEND_UNAVAILABLE', 'Selected backend temporarily unavailable.', 503)
            error.retryable = True
            error.observation = {'failureCategory': 'connection_refused', 'reasonCode': 'BACKEND_CONNECTION_REFUSED',
                                 'dependency': 'backend_models', 'retryable': True}
            raise error
        self.service.capabilities._probe = unavailable
        self.service.capabilities.cache.clear()
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual('PLAN', waiting['state'])
        self.assertEqual('BACKEND_READINESS', waiting['provider_wait']['source'])
        self.assertEqual('EXECUTION_BACKEND_UNAVAILABLE', waiting['provider_wait']['reason_code'])
        self.assertEqual(job['deadline'], waiting['deadline'])
        self.assertEqual(job['request']['execution_binding_id'], waiting['request']['execution_binding_id'])
        self.assertEqual(0, waiting['stalls'])
        self.assertEqual([], self.backend.calls)
        self.service.tick(job['id'])
        self.assertEqual(1, len(attempts))
        # A host restart retains the pending time and cannot dispatch early.
        reopened = EngineeringStore(self.runtime, lambda: self.time)
        reopened.recover()
        self.assertEqual(waiting['provider_wait'], reopened.get(job['id'])['provider_wait'])
        self.assertNotIn(job['id'], reopened.due())
        self.time = waiting['provider_wait']['retry_at'] + .1
        self.service.capabilities._probe = original_probe
        self.service.capabilities.cache.clear()
        self.service.tick(job['id'])
        resumed = self.store.get(job['id'])
        self.assertEqual('READ', resumed['state'])
        self.assertNotIn('provider_wait', resumed)
        self.assertEqual(['PLAN'], self.backend.calls)
        self.assertEqual(job['request']['execution_binding_id'], resumed['request']['execution_binding_id'])

    def test_selected_backend_wait_obeys_deadline_cancel_and_full_batch_policy(self):
        original_step = self.backend.step
        def unavailable(*args):
            error = ExecutionBindingError('EXECUTION_BACKEND_UNAVAILABLE', 'Selected backend unavailable.', 503)
            error.retryable = True
            raise error
        self.backend.step = unavailable
        job = self.store.create('owner', self.request)
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.store.control(job['id'], 'owner', 'cancel', waiting['revision'])
        self.time = waiting['provider_wait']['retry_at'] + 1
        self.assertNotIn(job['id'], self.store.due())
        self.assertEqual('CANCELLED', self.store.get(job['id'])['state'])
        deadline_job = self.store.create('owner', dict(self.request, request_id='backend-deadline'))
        self.time = deadline_job['deadline'] - deadline_job['request']['execution_budget']['final_seconds'] - 1
        self.service.tick(deadline_job['id'])
        blocked = self.store.get(deadline_job['id'])
        self.assertEqual('NEEDS_INPUT', blocked['state'])
        self.assertFalse(blocked['data']['blocked_reason']['retryable'])
        self.assertNotIn('provider_wait', blocked)
        self.enable_full_batch()
        self.request['batch_preferences'] = {'resume_after_transient_limits': False}
        full_job = self.store.create('owner', dict(self.request, request_id='backend-no-autoresume'))
        self.service.tick(full_job['id'])
        self.assertEqual('NEEDS_INPUT', self.store.get(full_job['id'])['state'])
        self.assertNotIn('provider_wait', self.store.get(full_job['id']))
        self.backend.step = original_step

    def test_typed_backend_recovery_never_replays_unknown_writes_or_denied_metadata(self):
        for code, retryable in [('EXECUTION_BACKEND_UNAVAILABLE', False), ('EXECUTION_METADATA_DENIED', False),
                                ('EXECUTION_MODEL_MISMATCH', True)]:
            with self.subTest(code=code):
                error = ExecutionBindingError(code, 'Selected route cannot be used.', 403)
                error.retryable = retryable
                self.backend.step = lambda *args: (_ for _ in ()).throw(error)
                job = self.store.create('owner', dict(self.request, request_id=code))
                self.service.tick(job['id'])
                self.assertEqual('NEEDS_INPUT', self.store.get(job['id'])['state'])
                self.assertNotIn('provider_wait', self.store.get(job['id']))
        self.backend.step = Backend.step.__get__(self.backend, Backend)
        mutation = self.store.create('owner', dict(self.request, request_id='unknown-mutation'))
        for _ in range(4):
            self.service.tick(mutation['id'])
        self.assertEqual('COMMIT', self.store.get(mutation['id'])['state'])
        error = ExecutionBindingError('EXECUTION_BACKEND_UNAVAILABLE', 'Lost mutation outcome.', 503)
        error.retryable = True
        error.dispatched = True
        self.backend.step = lambda *args: (_ for _ in ()).throw(error)
        self.service.tick(mutation['id'])
        self.assertEqual('NEEDS_INPUT', self.store.get(mutation['id'])['state'])
        self.assertIn('reconcile:COMMIT', self.backend.calls)
        self.assertNotIn('COMMIT', self.backend.calls)
        self.assertNotIn('provider_wait', self.store.get(mutation['id']))

    def test_host_shutdown_preserves_a_nonmutating_stage(self):
        job = self.store.create('owner', self.request)
        original_step = self.backend.step
        def interrupt(*args):
            self.service.stop.set()
            raise InterruptedError('gateway shutdown')
        self.backend.step = interrupt
        self.service.tick(job['id'])
        saved = self.store.get(job['id'])
        self.assertEqual('PLAN', saved['state'])
        self.assertEqual(0, saved['stalls'])
        self.service.stop.clear()
        self.store.recover()
        self.backend.step = original_step
        self.service.tick(job['id'])
        self.assertEqual('READ', self.store.get(job['id'])['state'])

    def test_tls_failures_and_excessive_cooldowns_pause_without_replaying_stages(self):
        response = requests.Response()
        response.status_code = 503
        response.headers['Retry-After'] = '300000'
        errors = (requests.exceptions.SSLError('fixture TLS secret'), requests.HTTPError('fixture cooldown secret', response=response))
        for index, error in enumerate(errors):
            self.request['request_id'] = f'safe-stop-{index}'
            job = self.store.create('owner', self.request)
            calls = []
            def fail(*args):
                calls.append('PLAN')
                raise error
            self.backend.step = fail
            self.service.tick(job['id'])
            current = self.store.get(job['id'])
            self.assertEqual('NEEDS_INPUT', current['state'])
            self.assertFalse(current['data']['blocked_reason']['retryable'])
            self.assertNotIn('secret', str(current))
            self.time += 1000
            self.service.tick(job['id'])
            self.assertEqual(['PLAN'], calls)

    def test_long_503_retry_after_uses_the_server_deadline(self):
        job = self.store.create('owner', self.request)
        original_step = self.backend.step
        response = requests.Response()
        response.status_code = 503
        response.headers['Retry-After'] = '600'
        self.backend.step = lambda *args: (_ for _ in ()).throw(requests.HTTPError(response=response))
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual(self.time + 600, waiting['provider_wait']['retry_at'])
        self.assertEqual('PLAN', waiting['state'])
        self.time += 599
        self.service.tick(job['id'])
        self.assertEqual(waiting['revision'], self.store.get(job['id'])['revision'])
        self.time += 1
        self.backend.step = original_step
        self.service.tick(job['id'])
        recovered = self.store.get(job['id'])
        self.assertEqual('READ', recovered['state'])
        self.assertEqual('RESUMED', recovered['data']['latest_retry']['outcome'])

    def test_definitive_http_failures_pause_without_repeating_the_backend_request(self):
        for phase in ('PLAN', 'CI'):
            for status in (400, 401, 402, 403, 404, 409, 422):
                with self.subTest(phase=phase, status=status):
                    self.request['request_id'] = f'blocked-{phase}-{status}'
                    job = self.store.create('owner', self.request)
                    claimed, lease, _ = self.store.claim(job['id'])
                    claimed['data']['retained_evidence'] = 'confirmed-before-failure'
                    self.store.complete(claimed, lease, phase, {})
                    calls = []
                    def fail(*args):
                        calls.append(phase)
                        response = requests.Response()
                        response.status_code = status
                        response.url = 'https://private.invalid/?token=secret'
                        raise requests.HTTPError('private upstream detail', response=response)
                    self.backend.step = fail
                    self.backend.inspect = fail
                    self.service.tick(job['id'])
                    current = self.store.get(job['id'])
                    self.assertEqual('NEEDS_INPUT', current['state'])
                    self.assertEqual('confirmed-before-failure', current['data']['retained_evidence'])
                    self.assertFalse(current['data']['blocked_reason']['retryable'])
                    self.assertEqual(status, current['data']['blocked_reason']['http_status'])
                    expected = ('ENGINEERING_AUTHENTICATION_REQUIRED' if status == 401 else
                                'ENGINEERING_PROVIDER_CREDITS_REQUIRED' if status == 402 else
                                'ENGINEERING_ACCESS_DENIED' if status == 403 else 'ENGINEERING_VALIDATION_REJECTED')
                    self.assertEqual(expected, current['data']['blocked_reason']['code'])
                    for _ in range(5):
                        self.time += 600
                        self.assertNotIn(job['id'], self.store.due())
                        self.service.tick(job['id'])
                    self.assertEqual([phase], calls)
                    self.assertNotIn('secret', str(self.store.get(job['id'])))
                    self.assertNotIn('private upstream detail', str(self.store.get(job['id'])))

    def test_permission_validation_and_interruption_pause_after_one_stage_attempt(self):
        for error in (PermissionError('private authority'), ValueError('invalid immutable contract'),
                      TypeError('invalid selected input shape'), InterruptedError('private capture revoked')):
            with self.subTest(error=type(error).__name__):
                self.request['request_id'] = type(error).__name__
                job = self.store.create('owner', self.request)
                calls = []
                def fail(*args):
                    calls.append('PLAN')
                    raise error
                self.backend.step = fail
                self.service.tick(job['id'])
                self.assertEqual('NEEDS_INPUT', self.store.get(job['id'])['state'])
                for _ in range(5):
                    self.time += 600
                    self.assertNotIn(job['id'], self.store.due())
                    self.service.tick(job['id'])
                self.assertEqual(['PLAN'], calls)
                self.assertFalse(self.store.get(job['id'])['data']['blocked_reason']['retryable'])

    def test_physical_operation_dispatch_has_one_atomic_winner(self):
        created = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(created['id'])
        job, _, _ = self.store.claim(created['id'])
        job['data']['execution_integrity'] = 'VERIFIED'
        operations = self.service.operations
        path = '/repos/owner/repo/git/refs/heads/feature/job'
        body = {'sha': 'a' * 40}
        first = operations.prepare(job, 'PATCH', path, body)
        second = operations.prepare(job, 'PATCH', path, body)
        self.assertEqual(first['operation_id'], second['operation_id'])
        operations.dispatch(job, first)
        with self.assertRaises(ExecutionBindingError) as rejected:
            operations.dispatch(job, second)
        self.assertEqual('EXECUTION_OPERATION_UNKNOWN_OUTCOME', rejected.exception.code)
        self.assertTrue(rejected.exception.dispatched)
        self.assertFalse(second['dispatched'])
        operations.failed(job, second, RuntimeError('loser must not overwrite the winner'))
        operations.finish(job, first, {'sha': 'a' * 40}, 200)
        saved = operations.page(job)['operations']
        self.assertEqual(1, len(saved))
        self.assertEqual('COMPLETED', saved[0]['state'])
        self.assertEqual({'sha': 'a' * 40}, self.service.artifacts.json_value(job, saved[0]['response_ref']))
        replay = operations.prepare(job, 'PATCH', path, body)
        self.assertEqual(saved[0], replay)

    def test_physical_operation_freezes_context_and_terminal_response(self):
        created = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(created['id'])
        job, _, _ = self.store.claim(created['id'])
        job['data']['execution_integrity'] = 'VERIFIED'
        operations = self.service.operations
        path = '/repos/owner/repo/git/refs/heads/feature/job'
        body = {'sha': 'a' * 40}
        original = operations.prepare(job, 'PATCH', path, body, context={'base': 'b' * 40})
        with self.assertRaises(ExecutionBindingError):
            operations.prepare(job, 'PATCH', path, body, context={'base': 'c' * 40})
        operations.dispatch(job, original)
        stale = copy.deepcopy(original)
        operations.finish(job, original, {'sha': 'a' * 40}, 200)
        with self.assertRaises(ExecutionBindingError):
            operations.finish(job, stale, {'sha': 'c' * 40}, 200)
        with self.assertRaises(ExecutionBindingError):
            operations.prepare(job, 'PATCH', path, body, context={'base': 'c' * 40})
        self.assertEqual(original, operations.page(job)['operations'][0])

    def test_http_timeout_receipt_is_uncertain_and_not_replay_authority(self):
        created = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(created['id'])
        job, _, _ = self.store.claim(created['id'])
        job['data']['execution_integrity'] = 'VERIFIED'
        operations = self.service.operations
        path = '/repos/owner/repo/git/refs/heads/feature/job'
        body = {'sha': 'a' * 40}
        operation = operations.prepare(job, 'PATCH', path, body)
        operations.dispatch(job, operation)
        operations.finish(job, operation, {'http_status': 408}, 408)
        self.assertEqual('UNKNOWN_OUTCOME', operation['state'])
        with self.assertRaises(ExecutionBindingError) as rejected:
            operations.prepare(job, 'PATCH', path, body)
        self.assertEqual('EXECUTION_OPERATION_UNKNOWN_OUTCOME', rejected.exception.code)
        self.assertEqual(operation, operations.page(job)['operations'][0])

    def test_api_cooldown_before_dispatch_preserves_the_mutation_stage(self):
        job = self.store.create('owner', self.request)
        for _ in range(4):
            self.service.tick(job['id'])
        self.assertEqual('COMMIT', self.store.get(job['id'])['state'])
        self.backend.physical_operation_journal = True
        original_step = self.backend.step

        def wait_for_capacity(claimed, phase):
            self.assertEqual('COMMIT', phase)
            claimed['data']['execution_integrity'] = 'VERIFIED'
            self.service.operations.prepare(claimed, 'PATCH', '/repos/owner/repo/git/refs/heads/feature/job', {'sha': 'a' * 40})
            raise GitHubApiRateWait(60)

        self.backend.step = wait_for_capacity
        self.service.tick(job['id'])
        waiting = self.store.get(job['id'])
        self.assertEqual('COMMIT', waiting['state'])
        self.assertEqual('PREPARED', waiting['data']['latest_operation']['state'])
        self.assertFalse(waiting['data']['latest_operation']['dispatched'])
        self.assertEqual('RETRY_AFTER', waiting['provider_wait']['source'])
        self.assertNotIn(job['id'], self.store.due())

        self.time = waiting['provider_wait']['retry_at'] + .1
        self.backend.step = original_step
        self.service.tick(job['id'])
        self.assertEqual('OPEN_PR', self.store.get(job['id'])['state'])
        self.assertNotIn('reconcile:COMMIT', self.backend.calls)

    def test_validation_failure_after_dispatch_preserves_unknown_outcome_and_never_replays_write(self):
        original_step = self.backend.step
        for reconciliation_raises in (False, True):
            with self.subTest(reconciliation_raises=reconciliation_raises):
                self.backend.step = original_step
                branch = 'feature/lost-raising' if reconciliation_raises else 'feature/lost-empty'
                job = self.store.create('owner', dict(self.request, branch=branch, request_id='lost-write-' + str(reconciliation_raises)))
                for _ in range(4):
                    self.service.tick(job['id'])
                self.assertEqual('COMMIT', self.store.get(job['id'])['state'])
                self.backend.physical_operation_journal = True
                writes, reconciliations = [], []
                def fail(claimed, phase):
                    self.assertEqual('COMMIT', phase)
                    claimed['data']['execution_integrity'] = 'VERIFIED'
                    claimed['data']['blocked_reason'] = {'code': 'ENGINEERING_DURABLE_STORAGE_UNAVAILABLE',
                                                        'recovery_action': 'RESTORE_DURABLE_STORAGE'}
                    operation = self.service.operations.prepare(claimed, 'PATCH', '/repos/owner/repo/git/refs/heads/' + branch, {'sha': 'a' * 40})
                    self.service.operations.dispatch(claimed, operation)
                    writes.append(operation['operation_id'])
                    error = ValueError('Unparseable private reply after physical dispatch')
                    self.service.operations.failed(claimed, operation, error)
                    raise error
                def reconcile(claimed, phase):
                    reconciliations.append((claimed['id'], phase))
                    if reconciliation_raises:
                        raise RuntimeError('Private reconciliation failure')
                    return None
                self.backend.step = fail
                with patch.object(self.backend, 'reconcile', side_effect=reconcile):
                    self.service.tick(job['id'])
                    current = self.store.get(job['id'])
                    self.assertEqual('NEEDS_INPUT', current['state'])
                    operation = copy.deepcopy(current['data']['latest_operation'])
                    self.assertEqual('UNKNOWN_OUTCOME', operation['state'])
                    self.assertTrue(operation['dispatched'])
                    self.assertIn('reconcile', current['message'].lower())
                    reason = current['data']['blocked_reason']
                    self.assertEqual({
                        'code': 'EXECUTION_OPERATION_UNKNOWN_OUTCOME', 'failed_stage': 'COMMIT',
                        'recovery_action': 'RECONCILE_REMOTE_OUTCOME', 'requires_reconciliation': True,
                        'retryable': False, 'resume_allowed': False, 'request_replay_allowed': False,
                        'failure_classification': {
                            'schema_version': 1, 'category': 'MUTATION_OUTCOME', 'condition': 'UNKNOWN',
                            'recovery_action': 'RECONCILE_REMOTE_OUTCOME', 'requires_reconciliation': True,
                            'authorizes_retry': False, 'requires_original_criterion_verification': True}}, reason)
                    # This is the actual serialized public-job shape Android
                    # decodes; latest_operation/last_failure are not required.
                    public = json.loads(json.dumps(public_job(current)))
                    self.assertEqual(job['id'], public['id'])
                    self.assertEqual('NEEDS_INPUT', public['state'])
                    self.assertEqual(reason, public['blocked_reason'])
                    self.assertNotIn('private', json.dumps(reason).lower())
                    for _ in range(5):
                        self.time += 600
                        self.assertNotIn(job['id'], self.store.due())
                        self.service.tick(job['id'])
                    self.assertEqual(1, len(writes))
                    self.assertEqual([(job['id'], 'COMMIT')], reconciliations)
                    retained = self.store.get(job['id'])
                    self.assertEqual(operation, retained['data']['latest_operation'])
                    self.assertEqual(reason, public_job(retained)['blocked_reason'])

    def test_rate_limit_after_physical_write_retains_response_and_never_replays(self):
        original_step = self.backend.step
        for http_status in (429, 403):
            with self.subTest(status=http_status):
                self.backend.step = original_step
                job = self.store.create('owner', dict(self.request, request_id='write-limit-' + str(http_status)))
                for _ in range(4):
                    self.service.tick(job['id'])
                self.assertEqual('COMMIT', self.store.get(job['id'])['state'])
                self.backend.physical_operation_journal = True
                writes = []
                def limited(claimed, phase):
                    claimed['data']['execution_integrity'] = 'VERIFIED'
                    operation = self.service.operations.prepare(claimed, 'PATCH', '/repos/owner/repo/git/refs/heads/feature/job', {'sha': 'a' * 40})
                    self.service.operations.dispatch(claimed, operation)
                    writes.append(operation['operation_id'])
                    self.service.operations.finish(claimed, operation, {'http_status': http_status, 'error': 'fixture rate limit'}, http_status)
                    response = requests.Response()
                    response.status_code = http_status
                    response.headers.update({'Retry-After': '60', 'X-RateLimit-Remaining': '0'})
                    raise requests.HTTPError('fixture rate limit after dispatch', response=response)
                self.backend.step = limited
                self.service.tick(job['id'])
                retained = self.store.get(job['id'])
                operation = retained['data']['latest_operation']
                self.assertEqual('NEEDS_INPUT', retained['state'])
                self.assertEqual('FAILED', operation['state'])
                self.assertTrue(operation['dispatched'])
                self.assertEqual(http_status, operation['http_status'])
                self.assertEqual(http_status, self.service.artifacts.json_value(retained, operation['response_ref'])['http_status'])
                self.assertIn('reconcile', retained['message'].lower())
                self.assertNotIn('provider_wait', retained)
                for _ in range(3):
                    self.time += 600
                    self.assertNotIn(job['id'], self.store.due())
                    self.service.tick(job['id'])
                self.assertEqual(1, len(writes))
        self.backend.step = original_step

    def test_stale_prompt_is_retired_and_unchanged_ci_polls_do_not_duplicate_updates(self):
        job = self.ready()
        self.backend.evidence['checks_passed'] = False
        with self.assertRaises(ValueError):
            self.service.approve(job['id'], 'owner', job['revision'], 7, 'a' * 40)
        self.assertEqual('CI', self.store.get(job['id'])['state'])
        self.service.tick(job['id'])
        count = len(self.store.updates(job['id']))
        for _ in range(10):
            self.service.tick(job['id'])
        self.assertEqual(count, len(self.store.updates(job['id'])))

    def test_supervisor_bounds_duration_repairs_and_until_complete(self):
        job = self.store.create('owner', dict(self.request, duration_hours=0))
        self.assertEqual(72 * 3600, job['deadline'] - job['created_at'])
        self.assertIsNotNone(EngineeringSupervisor.limit(job, job['deadline']))
        self.assertTrue(all(EngineeringSupervisor.repair(job, 'same failure') for _ in range(5)))
        self.assertFalse(EngineeringSupervisor.repair(job, 'same failure'))
        for change in ({'duration_hours': -1}, {'repair_attempts': 6}, {'branch': 'main'}, {'branch': '../main'}):
            with self.assertRaises(ValueError):
                validate_request(dict(self.request, **change))

    def test_anchored_edits_sha_conflicts_and_partial_file_protection(self):
        text = 'start\nunique anchor\n' + 'large file\n' * 2000
        sha = blob_sha(text)
        files = {'src/file': {'sha': sha, 'content': text, 'visible_characters': 16000}}
        tree = {'src/file': {'sha': sha, 'mode': '100644'}}
        change = {'path': 'src/file', 'expected_blob_sha': sha, 'edits': [{'old': 'unique anchor', 'new': 'fixed anchor'}]}
        result = prepare_changes({'changes': [change]}, files, tree)
        self.assertEqual(text.replace('unique anchor', 'fixed anchor'), result[0]['content'])
        for invalid in (dict(change, expected_blob_sha='d' * 40), {'path': '../escape', 'content': 'oops'},
                        {'path': 'src/file', 'expected_blob_sha': sha, 'content': 'partial replacement'},
                        dict(change, edits=[{'old': 'large file', 'new': 'ambiguous'}])):
            with self.assertRaises(ValueError):
                prepare_changes({'changes': [invalid]}, files, tree)
