"""Real store/validator ownership with Docker supplied as an explicit host port fixture."""
import json
import subprocess
import sys
import threading
import time
import unittest
from contextlib import nullcontext
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import test_gateway_engineering_pause as fixtures
from v14 import engineering_pause, engineering_validation, engineering_validation_resources as resources
from v14.engineering import EngineeringStore
from v14.execution_binding import ExecutionBindingError
from v14.workspace_resources import GIB, ResourcePool, WorkspaceCapacityError


class ValidationPauseResourceTests(unittest.TestCase):
    setUp = fixtures.EngineeringPauseTests.setUp
    tearDown = fixtures.EngineeringPauseTests.tearDown
    created = fixtures.EngineeringPauseTests.created
    pause = fixtures.EngineeringPauseTests.pause
    authority = fixtures.EngineeringPauseTests.authority
    resume = fixtures.EngineeringPauseTests.resume

    def rows(self, job):
        return self.store.read(lambda db: [dict(state=row[0], **json.loads(row[1])) for row in db.execute(
            'SELECT state,payload FROM engineering_validation_resources WHERE job_id=? ORDER BY rowid', (job['id'],))])

    def validator(self, job, *, retire, during_dispatch=lambda: None, cancel=None):
        policy = {'commands': [['python', '-V']], 'timeout_seconds': 30}
        pool = ResourcePool(observe=lambda: dict(observed_monotonic=time.monotonic(),
            memory={'origin': 'MEASURED', 'total_bytes': 8 * GIB, 'available_bytes': 8 * GIB, 'reserve_bytes': 0},
            cpu={'origin': 'MEASURED', 'capacity_millis': 4000}))
        self.validation_pool = pool
        def checkout(job, mirror, changes, root, cancel):
            selected = root / 'checkout'
            selected.mkdir()
            (selected / 'fixture.txt').write_text('Declared checkout transport fixture.\n')
            return selected
        original_run = engineering_validation.run_bounded
        def execute(argv, cwd, timeout, **kwargs):
            self.assertEqual('docker', argv[0])
            resource = self.rows(job)[-1]
            self.assertEqual('DISPATCH_PENDING', resource['state'])
            self.assertIn('--name=' + resource['name'], argv)
            self.assertFalse(resource['producer_returned'])
            during_dispatch()
            # The original bounded subprocess owner executes a harmless real
            # host command; this does not claim a Docker/device qualification.
            return original_run([sys.executable, '-c', 'print("validation ownership fixture")'], cwd, timeout, **kwargs)
        with patch('v14.engineering_validation.time.time', lambda: self.time), \
                patch('v14.engineering_validation.load_policy', return_value=(policy, Path(self.temp.name), 'python@sha256:' + 'a' * 64, policy['commands'], [])), \
                patch('v14.engineering_validation.materialize_checkout', side_effect=checkout), \
                patch('v14.engineering_validation.host_pool', pool), \
                patch('v14.engineering_validation.run_bounded', side_effect=execute), \
                patch('v14.engineering_validation.remove_validation_container', return_value=retire):
            result = engineering_validation.validate(job, [], cancel=cancel)
        return result, pool

    def test_actual_validator_cleanup_failure_stays_pending_through_restart_until_exact_absence(self):
        job = self.created('REVIEW', 'a' * 40)
        reports = []
        def review(claimed, phase):
            self.assertEqual('REVIEW', phase)
            report, pool = self.validator(claimed, retire=False, during_dispatch=lambda: self.pause(self.store.get(job['id'])))
            reports.append(report)
            self.assertEqual(1, pool.snapshot()['held_for_cleanup'])
            self.assertNotIn('_validation_resource_owner', claimed)
            return {'review': {'approved': False}, 'local_validation': report}
        with patch.object(self.backend, 'step', side_effect=review):
            self.service.tick(job['id'])
        pending = self.store.get(job['id'])
        self.assertEqual('NEEDS_INPUT', pending['state'])
        self.assertEqual('REQUESTED', pending['_pause']['status'])
        self.assertEqual('VALIDATION_WORK_UNCONFIRMED', pending['_pause']['reason'])
        self.assertEqual('VALIDATION_CLEANUP_UNCONFIRMED', reports[0]['resource_admission']['reason_code'])
        self.assertEqual([self.rows(job)[0]['resource_id']], reports[0]['resource_admission']['resource_ids'])
        self.assertIsNone(resources.current_owner())
        reopened = EngineeringStore(self.runtime, lambda: self.time)
        reopened.recover()
        self.store, self.service.store = reopened, reopened
        with patch('v14.engineering_validation_resources.container_absent', return_value=False) as absent:
            self.service.tick(job['id'])
            self.assertEqual('REQUESTED', self.store.get(job['id'])['_pause']['status'])
            resource = self.rows(job)[0]
            absent.assert_called_once_with(resource['name'], resource['resource_id'])
        self.time += 31
        with patch('v14.engineering_validation_resources.container_absent', return_value=True):
            self.service.tick(job['id'])
        paused = self.store.get(job['id'])
        self.assertEqual('PAUSED', paused['_pause']['status'])
        self.assertEqual('NEEDS_INPUT', paused['state'])
        self.assertEqual(job['deadline'], paused['deadline'])
        self.assertEqual(job['request']['execution_budget'], paused['request']['execution_budget'])
        self.assertEqual('EXACT_CONTAINER_ABSENCE', self.rows(job)[0]['retirement_source'])
        self.assertEqual([], self.backend.calls)

    def test_confirmed_validator_retirement_allows_pause_without_inventing_test_success(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, lease, _ = self.store.claim(job['id'])
        with resources.owner_scope(self.store, claimed):
            report, pool = self.validator(claimed, retire=True, during_dispatch=lambda: self.pause(self.store.get(job['id'])))
        self.assertEqual('PASSED', report['status'])
        self.assertEqual(0, pool.snapshot()['active'])
        claimed['data']['local_validation'] = report
        self.store.complete(claimed, lease, 'REVIEW', {'local_validation': report})
        self.assertEqual('PAUSED', self.store.get(job['id'])['_pause']['status'])
        self.assertEqual('ORIGINAL_PRODUCER', self.rows(job)[0]['retirement_source'])

    def test_lost_dispatch_receipt_cannot_be_retired_from_absence_or_replayed_after_restart(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        original = resources.ValidationResourceOwner(self.store, claimed).for_validation(claimed)
        original.container_started('b' * 32, 'gpt-validation-' + 'b' * 32)
        self.pause(job)
        self.store.recover()
        with patch('v14.engineering_validation_resources.container_absent', return_value=True) as absent:
            self.service.tick(job['id'])
            absent.assert_not_called()
        pending = self.store.get(job['id'])
        self.assertEqual('REQUESTED', pending['_pause']['status'])
        self.assertEqual('DISPATCH_PENDING', self.rows(job)[0]['state'])
        self.authority()
        withdrawn = self.resume(pending)
        self.assertEqual('WITHDRAWN', withdrawn['_pause']['status'])
        self.service.tick(job['id'])
        self.assertEqual([], self.backend.calls)
        self.assertEqual('DISPATCH_PENDING', self.rows(job)[0]['state'])
        next_job, _, _ = self.store.claim(job['id'])
        replacement = resources.ValidationResourceOwner(self.store, next_job).for_validation(next_job)
        with self.assertRaises(WorkspaceCapacityError):
            replacement.container_started('c' * 32, 'gpt-validation-' + 'c' * 32)
        with self.assertRaises(ExecutionBindingError):
            original.container_started('d' * 32, 'gpt-validation-' + 'd' * 32)

    def test_parallel_commands_share_only_the_same_validation_attempt(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        root = resources.ValidationResourceOwner(self.store, claimed)
        first = root.for_validation(claimed)
        first.container_started('b' * 32, 'gpt-validation-' + 'b' * 32)
        first.container_started('c' * 32, 'gpt-validation-' + 'c' * 32)
        with self.assertRaises(WorkspaceCapacityError):
            root.for_validation(claimed).container_started('d' * 32, 'gpt-validation-' + 'd' * 32)
        first.container_finished('b' * 32, 'gpt-validation-' + 'b' * 32, retired=True, dispatched=True)
        first.container_finished('c' * 32, 'gpt-validation-' + 'c' * 32, retired=False, dispatched=True)
        with self.assertRaises(WorkspaceCapacityError):
            first.container_started('e' * 32, 'gpt-validation-' + 'e' * 32)
        self.assertTrue(self.store.read(lambda db: resources.pending(db, claimed)))

    def test_cancelled_or_replaced_owner_may_finish_only_its_original_physical_receipt(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        original = resources.ValidationResourceOwner(self.store, claimed).for_validation(claimed)
        original.container_started('b' * 32, 'gpt-validation-' + 'b' * 32)
        cancelled = self.store.control(job['id'], job['principal'], 'cancel', job['revision'])
        self.assertEqual('CANCELLING', cancelled['state'])
        with self.assertRaises(ExecutionBindingError):
            original.container_started('c' * 32, 'gpt-validation-' + 'c' * 32)
        with self.assertRaises(ValueError):
            resources.ValidationResourceOwner(self.store, claimed).container_finished('b' * 32, 'gpt-validation-' + 'b' * 32, retired=True, dispatched=True)
        original.container_finished('b' * 32, 'gpt-validation-' + 'b' * 32, retired=True, dispatched=True)
        original.container_finished('b' * 32, 'gpt-validation-' + 'b' * 32, retired=False, dispatched=True)
        self.assertEqual('RETIRED', self.rows(job)[0]['state'])
        self.assertEqual('CANCELLING', self.store.get(job['id'])['state'])
        self.assertIsNone(self.store.claim(job['id']))

    def test_legacy_cleanup_failure_without_an_identity_stays_unconfirmed(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, lease, _ = self.store.claim(job['id'])
        self.pause(job)
        with patch('v14.engineering_validation._validate', side_effect=WorkspaceCapacityError('VALIDATION_CLEANUP_UNCONFIRMED')):
            report = engineering_validation.validate(claimed, [])
        claimed['data']['local_validation'] = report
        self.store.complete(claimed, lease, 'NEEDS_INPUT', {'local_validation': report})
        with patch('v14.engineering_validation_resources.container_absent', return_value=True) as absent:
            self.service.tick(job['id'])
            absent.assert_not_called()
        self.assertEqual('VALIDATION_WORK_UNCONFIRMED', self.store.get(job['id'])['_pause']['reason'])
        self.assertEqual('REQUESTED', self.store.get(job['id'])['_pause']['status'])

    def test_read_only_absence_requires_successful_empty_exact_inventory(self):
        resource_id, name = 'b' * 32, 'gpt-validation-' + 'b' * 32
        for result, expected in [(SimpleNamespace(returncode=0, stdout=b''), True),
                                 (SimpleNamespace(returncode=0, stdout=b'c' * 64 + b'\n'), False),
                                 (SimpleNamespace(returncode=1, stdout=b''), False),
                                 (SimpleNamespace(returncode=0, stdout=b' ' * 4097), False)]:
            with patch('v14.validation_host.command', side_effect=lambda argv: nullcontext(argv)), \
                    patch('v14.validation_host.environment', return_value={}), \
                    patch('v14.engineering_validation_resources.subprocess.run', return_value=result) as execute:
                self.assertEqual(expected, resources.container_absent(name, resource_id))
                self.assertEqual(['docker', 'ps', '-aq', '--no-trunc', '--filter', 'name=^/' + name + '$'], execute.call_args.args[0])
        with self.assertRaises(ValueError):
            resources.container_absent('another-container', resource_id)
        with patch('v14.validation_host.command', side_effect=lambda argv: nullcontext(argv)), \
                patch('v14.validation_host.environment', return_value={}), \
                patch('v14.engineering_validation_resources.subprocess.run', side_effect=subprocess.TimeoutExpired('docker', 10)):
            self.assertFalse(resources.container_absent(name, resource_id))

    def test_owner_registration_failure_prevents_physical_dispatch_and_releases_pool(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        with resources.owner_scope(self.store, claimed), \
                patch.object(resources.ValidationResourceOwner, 'container_started', side_effect=OSError('journal unavailable')):
            with self.assertRaisesRegex(OSError, 'journal unavailable'):
                self.validator(claimed, retire=True, during_dispatch=lambda: self.fail('No Docker dispatch is allowed without durable ownership'))
        self.assertEqual([], self.rows(job))
        self.assertEqual(0, self.validation_pool.snapshot()['active'])

    def test_cancellation_between_registered_intent_and_dispatch_records_proven_absence(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        cancel = threading.Event()
        started = resources.ValidationResourceOwner.container_started
        def register(owner, identity, name):
            started(owner, identity, name)
            self.store.control(job['id'], job['principal'], 'cancel', job['revision'])
            cancel.set()
        with resources.owner_scope(self.store, claimed), patch.object(resources.ValidationResourceOwner, 'container_started', register):
            with self.assertRaises(InterruptedError):
                self.validator(claimed, retire=False, cancel=cancel, during_dispatch=lambda: self.fail('Cancelled work must not start Docker'))
        saved = self.rows(job)[0]
        self.assertEqual('RETIRED', saved['state'])
        self.assertFalse(saved['dispatched'])
        self.assertEqual('CANCELLING', self.store.get(job['id'])['state'])
        self.assertEqual(0, self.validation_pool.snapshot()['active'])

    def test_bounded_retention_preserves_cleanup_proof_still_named_by_the_current_report(self):
        job = self.created('REVIEW', 'a' * 40)
        claimed, _, _ = self.store.claim(job['id'])
        root = resources.ValidationResourceOwner(self.store, claimed)
        original = root.for_validation(claimed)
        identity = 'b' * 32
        original.container_started(identity, 'gpt-validation-' + identity)
        original.container_finished(identity, 'gpt-validation-' + identity, retired=False, dispatched=True)
        with patch('v14.engineering_validation_resources.container_absent', return_value=True):
            self.assertTrue(resources.observe(self.store, claimed))
        report = {'status': 'BLOCKED', 'source_sha': 'a' * 40,
                  'resource_admission': {'reason_code': 'VALIDATION_CLEANUP_UNCONFIRMED', 'resource_ids': [identity]}}
        self.store._checkpoint_data(claimed, {'local_validation': report})
        for number in range(132):
            current = root.for_validation(claimed)
            selected = format(number, '032x')
            current.container_started(selected, 'gpt-validation-' + selected)
            current.container_finished(selected, 'gpt-validation-' + selected, retired=True, dispatched=True)
        self.assertFalse(self.store.read(lambda db: resources.blocked(db, claimed)))
        retained = self.rows(job)
        self.assertEqual('RETIRED', next(row for row in retained if row['resource_id'] == identity)['state'])
        self.assertLessEqual(len(retained), 130)


if __name__ == '__main__':
    unittest.main()
