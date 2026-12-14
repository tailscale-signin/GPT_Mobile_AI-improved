import copy
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
sys.path.insert(0, str(ROOT))
from qualify_intelligence_recovery import CORPUS, load_case_manifest, load_corpus, summarize
from authentication.issue_reports import issue_from_report


class RecoveryIncidentCorpusTest(unittest.TestCase):
    def test_report_protocol_is_independent_of_the_authenticated_publisher_dependencies(self):
        program = '''
import importlib.util
from pathlib import Path
import sys

assert importlib.util.find_spec("cryptography") is None
sys.path.insert(0, sys.argv[1])
sys.path.insert(0, str(Path(sys.argv[1]) / "scripts"))
from authentication.issue_reports import GitHubIssuePublisher, issue_from_report
from qualify_intelligence_recovery import load_corpus

corpus, _ = load_corpus()
for row in corpus["incidents"]:
    report_id, issue = issue_from_report(row["reported"])
    assert report_id == row["reported"]["reportId"]
    assert row["reported"]["errorCode"] in issue["title"]
assert len(corpus["incidents"]) == 16
assert "cryptography" not in sys.modules
try:
    GitHubIssuePublisher("123", "456", "isolation-check", Path("unused-key.pem"))
except ModuleNotFoundError as error:
    assert error.name == "cryptography"
else:
    raise AssertionError("Authenticated publishing must require its signing dependency")
print("16 retained reports accepted; authenticated publisher still requires cryptography")
'''
        result = subprocess.run([sys.executable, '-I', '-S', '-c', program, str(ROOT)],
                                cwd=ROOT, capture_output=True, text=True, check=False, timeout=20)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('16 retained reports accepted', result.stdout)

    def test_all_sixteen_original_reports_are_accepted_without_inventing_missing_fields(self):
        corpus, digest = load_corpus()
        self.assertEqual(hashlib.sha256(CORPUS.read_bytes()).hexdigest(), digest)
        self.assertEqual(16, sum(family['count'] for family in corpus['families']))
        for row in corpus['incidents']:
            with self.subTest(issue=row['issue']):
                before = copy.deepcopy(row['reported'])
                report_id, rendered = issue_from_report(row['reported'])
                self.assertEqual(before, row['reported'])
                self.assertEqual(before['reportId'], report_id)
                self.assertIn(before['errorCode'], rendered['title'])
                self.assertFalse(row['synthetic'])

    def test_later_unsent_call_does_not_clear_the_original_unknown_operation(self):
        corpus, _ = load_corpus()
        reports = {row['issue']: row['reported']['context'] for row in corpus['incidents']}
        self.assertEqual(reports[3739]['runIdHash'], reports[3740]['runIdHash'])
        self.assertNotEqual(reports[3739]['callIdHash'], reports[3740]['callIdHash'])
        self.assertTrue(reports[3739]['dispatched'])
        self.assertTrue(reports[3739]['requiresReconciliation'])
        self.assertFalse(reports[3740]['dispatched'])
        self.assertTrue(reports[3741]['requiresReconciliation'])

    def test_absent_voice_permission_denial_and_unavailable_crash_causes_remain_absent(self):
        corpus, _ = load_corpus()
        reports = {row['issue']: row['reported'] for row in corpus['incidents']}
        for number in (3742, 3743):
            observed = reports[number]['context']['diagnostics']['values']
            self.assertTrue(observed['voice_input_silenced'])
            self.assertTrue(observed['voice_permission_granted'])
            self.assertEqual('OWNED_CAPTURE', observed['voice_microphone_observation'])
            self.assertEqual(observed['voice_microphone_owner_hash'], observed['voice_microphone_waiter_hash'])
        for number in (3744, 3745, 3746, 3747, 3748):
            self.assertNotIn('runIdHash', reports[number]['context'])

    def test_tampered_body_or_report_cannot_qualify_as_retained_evidence(self):
        document = json.loads(CORPUS.read_text())
        for mutate in (
            lambda row: row['reported']['context'].update(dispatched=False),
            lambda row: row.update(original_body=row['original_body'] + ' changed'),
            lambda row: row.update(synthetic=True),
        ):
            changed = copy.deepcopy(document)
            mutate(changed['incidents'][0])
            with tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / 'corpus.json'
                path.write_text(json.dumps(changed))
                with self.assertRaises(ValueError):
                    load_corpus(path)


class RecoveryMeasurementTest(unittest.TestCase):
    def test_committed_manifests_are_distinct_and_host_rows_cannot_be_physical_receipts(self):
        manifests = [load_case_manifest(path) for path in CORPUS.parent.glob('*-cases.json')]
        self.assertEqual(4, len(manifests))
        self.assertEqual(4, len({row['observation_kind'] for row in manifests}))
        with self.assertRaises(ValueError):
            summarize([self.trial()], expected_sha='a' * 40, expected_corpus='b' * 64,
                      expected_case_ids=['one'], expected_observation_kind='PHYSICAL_DEVICE_CAPTURE')

    def trial(self, case='one', **changes):
        return dict({
            'schema': 'gptmobile.recovery-trial.v1', 'case_id': case, 'source_sha': 'a' * 40,
            'campaign_id': 'matched-run', 'corpus_sha256': 'b' * 64, 'model_hash': 'c' * 64,
            'route_hash': 'd' * 64, 'accepted_policy_hash': 'e' * 64, 'observation_kind': 'HOST_FAULT_INJECTION',
            'completion': 'SUCCESS', 'attempt_count': 1, 'recovery_count': 0, 'answer_persisted': True,
            'side_effects_settled': True, 'private_data_leaked': False, 'unsafe_duplicate_mutation': False,
            'deadline_reset': False, 'stale_owner_release': False, 'latency_ms': None, 'cost_usd': None,
        }, **changes)

    def summary(self, rows, cases=('one', 'two', 'three', 'four', 'five')):
        return summarize(rows, expected_sha='a' * 40, expected_corpus='b' * 64, expected_case_ids=cases)

    def test_fixed_denominator_keeps_partial_waiting_missing_and_recovered_separate(self):
        result = self.summary([
            self.trial('one', latency_ms=100, cost_usd=.01),
            self.trial('two', attempt_count=2, recovery_count=1, latency_ms=200, cost_usd=.04),
            self.trial('three', completion='PARTIAL'), self.trial('four', completion='WAITING'),
        ])
        self.assertEqual(5, result['denominator'])
        self.assertEqual(['five'], result['missing_cases'])
        self.assertEqual(1, result['first_pass_success'])
        self.assertEqual(1, result['recovered_success'])
        self.assertEqual(.4, result['completion_rate'])
        self.assertEqual({'observed': 2, 'median': 150}, result['latency_ms'])
        self.assertFalse(result['cost_usd']['complete'])

    def test_empty_observations_do_not_become_zero_cost_or_success(self):
        result = self.summary([])
        self.assertEqual(0, result['observed_cases'])
        self.assertEqual(5, len(result['missing_cases']))
        self.assertIsNone(result['latency_ms']['median'])
        self.assertIsNone(result['cost_usd']['observed_total'])
        self.assertEqual('NOT_ESTABLISHED_BY_THIS_SUMMARY', result['original_incident_reproduced'])

    def test_blank_success_or_broken_safety_invariant_is_failed_not_recovered_success(self):
        for change in ({'answer_persisted': False}, {'side_effects_settled': False}, {'deadline_reset': True},
                       {'unsafe_duplicate_mutation': True}, {'private_data_leaked': True}, {'stale_owner_release': True}):
            with self.subTest(change=change):
                result = self.summary([self.trial(**change)])
                self.assertEqual(0, result['completion_rate'])
                self.assertEqual(1, result['completion_counts']['FAILED'])
                self.assertTrue(result['invariant_violations'])

    def test_changed_build_model_route_or_device_kind_cannot_be_pooled_or_double_counted(self):
        for change in ({'source_sha': 'f' * 40}, {'model_hash': 'f' * 64}, {'route_hash': 'f' * 64},
                       {'observation_kind': 'PHYSICAL_DEVICE_CAPTURE'}, {'accepted_policy_hash': 'f' * 64}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.summary([self.trial(), self.trial('two', **change)])
        with self.assertRaises(ValueError):
            self.summary([self.trial(), self.trial()])

    def test_unknown_invariant_and_nan_cost_are_rejected(self):
        for change in ({'private_data_leaked': None}, {'cost_usd': float('nan')}, {'latency_ms': -1}, {'attempt_count': True}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.summary([self.trial(**change)])


if __name__ == '__main__':
    unittest.main()
