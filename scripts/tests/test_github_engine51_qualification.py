import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from qualify_github_engine51 import ENGINE6_TARGETS, TARGETS, qualify


class EngineeringQualificationTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.sha = 'a' * 40
        self.units = {}
        self.source = hashlib.sha256(b'test evidence').hexdigest()
        (self.root / (self.source + '.evidence')).write_bytes(b'test evidence')

    def add(self, name, key, eligible, positive):
        *_, eligibility, observation = TARGETS[name]
        row = dict(schema='github.engine51.review.v1', metric=name, unit_id=key, tested_sha=self.sha,
                   evidence_sha256=[self.source], **{eligibility: eligible, observation: positive})
        data = json.dumps(row).encode()
        digest = hashlib.sha256(data).hexdigest()
        (self.root / (digest + '.json')).write_bytes(data)
        self.units.setdefault(name, {})[key] = digest
        return digest

    def report(self):
        path = self.root / 'manifest.json'
        path.write_text(json.dumps(dict(schema='github.engine51.cohort.v1', tested_sha=self.sha, units=self.units)))
        return qualify(path, self.sha)['metrics']

    def test_engine6_costs_use_all_frozen_tasks_and_do_not_invent_missing_timing(self):
        units = {}
        for unit, proofs, calls, latency in [('a', 0, 7, 20), ('b', 2, 3, 100)]:
            row = dict(schema='github.engine6.resources.v1', tested_sha=self.sha, unit_id=unit,
                       scenario='large_pr', device='android16', evidence_sha256=[self.source],
                       verified_requirements=proofs, dispatched_calls=calls, time_to_verdict_ms=latency,
                       pages_refetched=0)
            body = json.dumps(row).encode()
            digest = hashlib.sha256(body).hexdigest()
            (self.root / (digest + '.json')).write_bytes(body)
            units[unit] = digest
        manifest = self.root / 'manifest.json'
        def measure():
            manifest.write_text(json.dumps(dict(schema='github.engine6.cohort.v1', tested_sha=self.sha,
                units={}, resource_strata=[dict(scenario='large_pr', device='android16', units=units)])))
            return qualify(manifest, self.sha)['resource_scorecard'][0]
        row = measure()
        self.assertEqual((5, 100, 0), (row['calls_per_verified_requirement'], row['p95_verdict_ms'], row['pages_refetched']))
        self.assertIsNone(row['p95_first_evidence_ms'])
        self.assertIsNone(row['tokens_per_verified_requirement'])
        units['missing'] = None
        row = measure()
        self.assertIsNone(row['p95_verdict_ms'])
        self.assertEqual(2, row['observed_units']['dispatched_calls'])
        self.assertEqual(3, row['frozen_units'])

    def test_engine6_requires_its_own_review_and_cannot_promote_unmeasured_gates(self):
        manifest = self.root / 'manifest.json'
        manifest.write_text(json.dumps(dict(schema='github.engine6.cohort.v1', tested_sha=self.sha, units={})))
        report = qualify(manifest, self.sha)
        self.assertEqual('github.engine6.qualification.v1', report['schema'])
        self.assertEqual(set(ENGINE6_TARGETS), set(report['metrics']))
        self.assertTrue(all(row['status'] == 'NOT_MEASURED' for row in report['metrics'].values()))
        self.add('duplicate_mutations', 'wrong-version', True, False)
        manifest.write_text(json.dumps(dict(schema='github.engine6.cohort.v1', tested_sha=self.sha, units=self.units)))
        with self.assertRaises(ValueError):
            qualify(manifest, self.sha)

    def test_thresholds_inclusively_and_no_vacuous_success(self):
        for index in range(5):
            self.add('repeated_discovery', str(index), True, index == 0)
        for name, (_, _, target, _, _) in TARGETS.items():
            if name != 'repeated_discovery':
                self.add(name, 'task', True, target > 0)
        self.assertTrue(all(row['status'] == 'MET' for row in self.report().values()))
        self.add('status_completion', 'ineligible', False, True)
        self.add('status_completion', 'failed', True, False)
        self.assertEqual(50, self.report()['status_completion']['value'])
        self.units.pop('criterion_retention')
        self.assertEqual('NOT_MEASURED', self.report()['criterion_retention']['status'])

    def test_missing_evidence_cannot_hide_a_known_duplicate_or_prove_a_rate(self):
        self.add('duplicate_mutations', 'first', True, True)
        self.units['duplicate_mutations']['pending'] = None
        self.add('criterion_retention', 'a', True, True)
        self.units['criterion_retention']['b'] = 'c' * 64
        measured = self.report()
        self.assertEqual('MISSED', measured['duplicate_mutations']['status'])
        self.assertIsNone(measured['criterion_retention']['value'])

    def test_missing_or_altered_original_does_not_qualify(self):
        self.add('status_completion', 'a', True, True)
        path = self.root / (self.source + '.evidence')
        path.unlink()
        self.assertEqual('NOT_MEASURED', self.report()['status_completion']['status'])
        path.write_bytes(b'changed')
        with self.assertRaises(ValueError):
            self.report()

    def test_tampered_or_reassigned_observations_rejected(self):
        digest = self.add('budget_violations', 'saved', True, False)
        self.units['budget_violations']['alias'] = digest
        with self.assertRaises(ValueError):
            self.report()
        self.units['budget_violations'].pop('alias')
        with (self.root / (digest + '.json')).open('a') as file:
            file.write(' ')
        with self.assertRaises(ValueError):
            self.report()
