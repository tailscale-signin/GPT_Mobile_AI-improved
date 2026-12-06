import copy
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location(
    'check_intelligence_architecture',
    Path(__file__).resolve().parents[1] / 'check_intelligence_architecture.py',
)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class IntelligenceArchitectureTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / 'owner.kt').write_text('production')
        (self.root / 'owner_test.kt').write_text('test contract')
        (self.root / 'receipt.json').write_text('{}')
        self.document = {
            'schema_version': 1,
            'reviewed_revision': 'a' * 40,
            'evidence': {},
            'requirements': [self.row(1), self.row(2)],
        }

    def row(self, number):
        return {
            'number': number, 'id': f'IE-{number:03d}', 'state': 'PARTIAL',
            'area': 'Context', 'title': f'Requirement {number}', 'change': 'Retain sources',
            'acceptance': 'Exact required sources are present', 'owner': 'Existing context owner',
            'concrete_gap': 'Device qualification pending', 'next_action': 'Run actual device case',
            'qualification_limit': 'Source review is not execution evidence',
            'priority': 'P0', 'phase': 1, 'production_paths': ['owner.kt'],
            'test_paths': ['owner_test.kt'], 'prerequisites': [],
            'qualification': {stage: {'state': 'NOT_RUN', 'evidence': []} for stage in MODULE.STAGES},
            'acceptance_satisfied': False,
        }

    def check(self, document=None):
        MODULE.validate(document or self.document, self.root, expected_count=2)

    def test_complete_ordered_inventory_does_not_claim_tests_passed(self):
        self.check()
        text = MODULE.markdown(self.document)
        self.assertIn('1. IE-001', text)
        self.assertIn('2. IE-002', text)
        self.assertIn('host: NOT_RUN', text)
        self.assertIn('No full-acceptance or release claim', text)
        self.assertEqual(3, len(MODULE.csv_text(self.document).splitlines()))

    def test_missing_duplicate_and_reordered_requirements_are_rejected(self):
        for rows in ([self.row(1)], [self.row(1), self.row(1)], [self.row(2), self.row(1)]):
            with self.subTest(ids=[row['id'] for row in rows]):
                document = copy.deepcopy(self.document)
                document['requirements'] = rows
                with self.assertRaisesRegex(ValueError, 'complete, ordered and unique'):
                    self.check(document)

    def test_dependency_cycles_and_unknown_dependencies_are_rejected(self):
        self.document['requirements'][0]['prerequisites'] = ['IE-002']
        self.document['requirements'][1]['prerequisites'] = ['IE-001']
        with self.assertRaisesRegex(ValueError, 'Cyclic'):
            self.check()
        self.document['requirements'][1]['prerequisites'] = ['IE-999']
        with self.assertRaisesRegex(ValueError, 'unknown'):
            self.check()

    def test_source_paths_cannot_escape_or_point_to_missing_files(self):
        for path in ('../owner.kt', '/tmp/owner.kt', 'missing.kt', 'sub/../owner.kt', 'sub\\owner.kt'):
            with self.subTest(path=path):
                self.document['requirements'][0]['production_paths'] = [path]
                with self.assertRaises(ValueError):
                    self.check()

    def test_implementation_claim_needs_an_existing_owner(self):
        row = self.document['requirements'][0]
        row['state'] = 'IMPLEMENTED_THIS_RUN'
        row['production_paths'] = []
        with self.assertRaisesRegex(ValueError, 'production owner'):
            self.check()

    def test_passing_claim_needs_recorded_passing_evidence(self):
        self.document['requirements'][0]['qualification']['host']['state'] = 'SCOPED_PASS'
        with self.assertRaisesRegex(ValueError, 'lacks passing evidence'):
            self.check()

    def test_host_evidence_cannot_qualify_device_or_release(self):
        self.document['evidence']['host-result'] = {
            'stage': 'host', 'result': 'PASS', 'scope': 'One pure helper',
            'limitations': 'No device execution', 'receipt': 'receipt.json',
            'source_binding': {'owner.kt': hashlib.sha256((self.root / 'owner.kt').read_bytes()).hexdigest()},
        }
        result = self.document['requirements'][0]['qualification']['device']
        result.update(state='PASS', evidence=['host-result'])
        with self.assertRaisesRegex(ValueError, 'another qualification stage'):
            self.check()
        result.update(state='NOT_RUN', evidence=[])
        self.document['requirements'][0]['qualification']['host'].update(state='SCOPED_PASS', evidence=['host-result'])
        self.check()
        (self.root / 'owner.kt').write_text('changed production')
        with self.assertRaisesRegex(ValueError, 'Stale source evidence'):
            self.check()

    def test_scoped_inventory_does_not_promote_full_acceptance(self):
        self.document['requirements'][0]['acceptance_satisfied'] = True
        with self.assertRaisesRegex(ValueError, 'cannot certify full acceptance'):
            self.check()

    def test_failing_claim_needs_a_failure_receipt(self):
        self.document['requirements'][0]['qualification']['host']['state'] = 'FAIL'
        with self.assertRaisesRegex(ValueError, 'no failure receipt'):
            self.check()

    def test_serialized_views_preserve_every_requirement_and_dependency(self):
        self.document['requirements'][1]['prerequisites'] = ['IE-001']
        self.check()
        text = MODULE.markdown(self.document)
        self.assertIn('Prerequisites: IE-001', text)
        self.assertEqual(1, text.count('#### 1. IE-001'))
        self.assertEqual(1, text.count('#### 2. IE-002'))
        self.assertIn('IE-001', MODULE.csv_text(self.document))


if __name__ == '__main__':
    unittest.main()
