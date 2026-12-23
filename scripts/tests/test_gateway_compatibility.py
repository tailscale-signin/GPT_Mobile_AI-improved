"""Reject missing, stale, skipped and inconsistent platform compatibility evidence."""
import copy
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'validation'))
from qualify_gateway_compatibility import PYTHONS, SCHEMA, SUITES, SYSTEMS, aggregate


class CompatibilityEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.revision = 'a' * 40
        self.inputs = {'gateway/v14/mcp.py': 'b' * 64}
        self.ci = dict(repository='fixture/repository', run_id='7', run_attempt='2', workflow_ref='same')
        self.receipts = [dict(schema=SCHEMA, revision=self.revision, source_inputs=self.inputs,
            scope='PORTABLE_GATEWAY_CONTRACTS', source_normalization='CRLF_TO_LF', ci=self.ci,
            status='PASSED', source_stable=True, system=system, python=python + '.1',
            release_authority=False, suites=[dict(suite=suite, status='PASSED', tests=1,
                test_ids=[suite[:-3] + '.Fixture.test_case'], failures=0, errors=0, skipped=0,
                expected_failures=0, unexpected_successes=0) for suite in SUITES])
            for system in SYSTEMS for python in PYTHONS]

    def report(self, receipts=None):
        return aggregate(self.receipts if receipts is None else receipts, self.revision, self.inputs, self.ci)

    def test_only_complete_identical_runtime_matrix_passes_without_granting_release(self):
        report = self.report()
        self.assertEqual('PASSED', report['status'])
        self.assertEqual(6, len(report['cells']))
        self.assertEqual([], report['missing'])
        self.assertFalse(report['release_authority'])
        partial = self.report(self.receipts[:-1])
        self.assertEqual('INCOMPLETE', partial['status'])
        self.assertEqual([dict(system='Darwin', python='3.13')], partial['missing'])
        self.assertEqual('INCOMPLETE', self.report([])['status'])

    def test_source_run_scope_runtime_and_authority_changes_are_rejected(self):
        changes = dict(revision='c' * 40, source_inputs={}, ci={}, source_stable=False,
                       source_normalization='raw', system='Unknown', python='3.14.0',
                       status='PARTIAL', release_authority=True, scope='all platforms')
        for key, value in changes.items():
            with self.subTest(key=key):
                receipts = copy.deepcopy(self.receipts)
                receipts[0][key] = value
                with self.assertRaises(ValueError):
                    self.report(receipts)

    def test_rerun_of_failed_jobs_combines_attempts_of_the_same_run(self):
        receipts = copy.deepcopy(self.receipts)
        for receipt in receipts[:-1]:
            receipt['ci']['run_attempt'] = '1'
        self.assertEqual('PASSED', self.report(receipts)['status'])
        for field, value in (('run_attempt', '3'), ('run_attempt', ''), ('run_id', '8'), ('repository', 'other/repository')):
            with self.subTest(field=field, value=value):
                foreign = copy.deepcopy(receipts)
                foreign[0]['ci'][field] = value
                with self.assertRaises(ValueError):
                    self.report(foreign)

    def test_full_rerun_uses_the_newest_attempt_even_when_it_failed(self):
        older = copy.deepcopy(self.receipts)
        for receipt in older:
            receipt['ci']['run_attempt'] = '1'
        self.assertEqual('PASSED', self.report(older + self.receipts)['status'])
        newer = copy.deepcopy(self.receipts)
        newer[0]['status'] = 'FAILED'
        with self.assertRaises(ValueError):
            self.report(older + newer)

    def test_missing_skipped_failed_and_duplicated_test_results_cannot_pass(self):
        for field in ('failures', 'errors', 'skipped', 'expected_failures', 'unexpected_successes'):
            receipts = copy.deepcopy(self.receipts)
            receipts[0]['suites'][0][field] = 1
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.report(receipts)
        for change in (dict(tests=0, test_ids=[]), dict(tests=True), dict(test_ids=['foreign.test']),
                       dict(tests=2, test_ids=[SUITES[0][:-3] + '.Fixture.test_case'] * 2)):
            receipts = copy.deepcopy(self.receipts)
            receipts[0]['suites'][0].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.report(receipts)
        receipts = copy.deepcopy(self.receipts)
        receipts[0]['suites'].pop()
        with self.assertRaises(ValueError):
            self.report(receipts)

    def test_platforms_must_execute_same_cases_and_cannot_duplicate_a_cell(self):
        receipts = copy.deepcopy(self.receipts)
        receipts[0]['suites'][0]['test_ids'] = [SUITES[0][:-3] + '.Fixture.test_other']
        with self.assertRaisesRegex(ValueError, 'same compatibility'):
            self.report(receipts)
        with self.assertRaisesRegex(ValueError, 'Duplicate compatibility matrix'):
            self.report(self.receipts + [self.receipts[0]])


if __name__ == '__main__':
    unittest.main()
