import copy
import json
import unittest
import subprocess
import tempfile
from pathlib import Path
from unittest.mock import patch

from scripts.check_gateway_generation import LEDGER, ROOT, require_release_qualification, validate


class QualificationReceiptTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.ledger = json.loads(LEDGER.read_text())

    def test_unqualified_scenario_blocks_release_before_comparing_revisions(self):
        with patch('scripts.check_gateway_generation.subprocess.run') as compare:
            with self.assertRaisesRegex(ValueError, 'Terminate Android during work'):
                document = copy.deepcopy(self.ledger)
                row = next(r for r in document['mandatory_scenarios'] if r['scenario'] == 'Terminate Android during work')
                row.pop('end_to_end_receipt', None)
                row['end_to_end_status'] = 'NOT_QUALIFIED'
                require_release_qualification(document, ROOT)
            compare.assert_not_called()

    def test_partial_implementation_blocks_release_even_after_all_scenarios_pass(self):
        document = copy.deepcopy(self.ledger)
        for row in document['mandatory_scenarios']:
            row['end_to_end_status'] = 'PASSED'
        # Isolate the release policy from independent scenario-receipt integrity validation.
        with patch('scripts.check_gateway_generation.validate'), patch('scripts.check_gateway_generation.subprocess.run') as compare:
            for status in ('PARTIAL', 'MISSING'):
                document['areas']['A']['requirements'][0]['status'] = status
                with self.subTest(status=status), self.assertRaisesRegex(ValueError, 'implementation requirements outstanding: A01'):
                    require_release_qualification(document, ROOT)
            compare.assert_not_called()

    def test_release_accepts_evidence_commit_but_rejects_changed_runtime(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                return subprocess.check_output(['git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                                                *args], cwd=root, text=True).strip()
            git('init', '-q')
            receipt_path = 'docs/architecture/qualification/result.json'
            scope = {'qualification': 'scoped', 'allowedPaths': ['runtime.py']}
            (root / 'release-scope.json').write_text(json.dumps(scope))
            (root / 'runtime.py').write_text('value = 1')
            git('add', '.')
            git('commit', '-qm', 'candidate')
            revision = git('rev-parse', 'HEAD')
            (root / receipt_path).parent.mkdir(parents=True)
            (root / receipt_path).write_text('{}')
            scope['allowedPaths'].append(receipt_path)
            (root / 'release-scope.json').write_text(json.dumps(scope))
            git('add', '.')
            git('commit', '-qm', 'record result')
            document = {'areas': {'A': {'requirements': [{'id': 'A01', 'status': 'IMPLEMENTATION_IDENTIFIED'}]}},
                        'mandatory_scenarios': [{'end_to_end_status': 'PASSED', 'end_to_end_receipt': {'revision': revision, 'path': receipt_path}}]}
            # Ledger shape and receipt integrity have separate validation cases.
            with patch('scripts.check_gateway_generation.validate'):
                require_release_qualification(document, root)
                scope['allowedPaths'].append('unreviewed.py')
                (root / 'release-scope.json').write_text(json.dumps(scope))
                git('commit', '-qam', 'widen publication scope')
                with self.assertRaisesRegex(ValueError, 'source differs'):
                    require_release_qualification(document, root)
                scope['allowedPaths'].pop()
                (root / 'release-scope.json').write_text(json.dumps(scope))
                (root / 'runtime.py').write_text('value = 2')
                git('commit', '-qam', 'later code')
                with self.assertRaisesRegex(ValueError, 'source differs'):
                    require_release_qualification(document, root)

    def test_integration_and_historical_receipts_remain_bound_to_their_observations(self):
        for name, field, key, value in [
                ('Receive concurrent branch update', 'previous_live_integration_receipts', 'sha256', '0' * 64),
                ('Interrupt local inference', 'live_integration_receipt', 'scope', ''),
                ('Exhaust model context', 'previous_end_to_end_attempts', 'revision', '0' * 40),
                ('Diagnose CI on failing revision', 'previous_end_to_end_attempts', 'qualifier_sha256', '0' * 64)]:
            with self.subTest(name=name, key=key):
                ledger = copy.deepcopy(self.ledger)
                row = next(r for r in ledger['mandatory_scenarios'] if r['scenario'] == name)
                receipt = row[field][0] if isinstance(row[field], list) else row[field]
                receipt[key] = value
                with self.assertRaises(ValueError):
                    validate(ledger, ROOT)

    def test_valid_receipt_cannot_certify_a_different_or_unexecuted_scenario(self):
        ledger = copy.deepcopy(self.ledger)
        rows = {r['scenario']: r for r in ledger['mandatory_scenarios']}
        concurrent = rows['Receive concurrent branch update']
        concurrent['live_integration_receipt'] = rows['Interrupt local inference']['live_integration_receipt']
        with self.assertRaisesRegex(ValueError, 'different scenario'):
            validate(ledger, ROOT)
        del concurrent['live_integration_receipt']
        concurrent['end_to_end_receipt'] = rows['Disconnect Gateway during investigation']['end_to_end_receipt']
        with self.assertRaisesRegex(ValueError, 'unqualified scenario'):
            validate(ledger, ROOT)

    def test_file_observation_cannot_stand_in_for_a_directory_receipt(self):
        ledger = copy.deepcopy(self.ledger)
        row = next(r for r in ledger['areas']['AL']['requirements'] if r['id'] == 'AL03')
        row['directory_integration_receipt'] = row['live_integration_receipt']
        with self.assertRaisesRegex(ValueError, 'Invalid provider directory_integration_receipt'):
            validate(ledger, ROOT)

    def test_github_timing_receipt_cannot_certify_another_requirement_or_revision(self):
        for change in ('requirement', 'revision'):
            with self.subTest(change=change):
                ledger = copy.deepcopy(self.ledger)
                rows = ledger['areas']['K']['requirements']
                row = next(r for r in rows if r['id'] == 'K10')
                if change == 'requirement':
                    rows[0]['request_timing_receipt'] = row.pop('request_timing_receipt')
                else:
                    row['request_timing_receipt']['revision'] = '0' * 40
                with self.assertRaisesRegex(ValueError, 'Invalid GitHub timing receipt'):
                    validate(ledger, ROOT)
