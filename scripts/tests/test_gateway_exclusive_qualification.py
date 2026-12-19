import unittest

from scripts.qualify_gateway_exclusive import REQUIREMENTS, POLICY, assess


class ExclusiveQualificationTests(unittest.TestCase):
    def test_all_37_requirements_remain_accounted_for(self):
        self.assertEqual(37, len(REQUIREMENTS))
        rows = assess({}, True, True, True)
        self.assertTrue(all(row['status'] == 'UNVERIFIED' for row in rows.values()))

    def test_skips_dirty_source_and_failed_runs_cannot_certify(self):
        test = POLICY + 'test_frozen_contract_binds_identity_and_rejects_tampering'
        for outcome in ('SKIPPED', 'ERROR', 'FAILED', 'EXPECTED_FAILURE', 'NOT_RUN'):
            self.assertEqual('UNVERIFIED', assess({test: outcome}, True, True, True)['A5']['status'])
        for clean, unchanged, success in ((False, True, True), (True, False, True), (True, True, False)):
            self.assertEqual('SCOPED_PASS', assess({test: 'PASSED'}, clean, unchanged, success)['A5']['status'])
        self.assertEqual('VERIFIED', assess({test: 'PASSED'}, True, True, True)['A5']['status'])

    def test_host_success_never_certifies_physical_or_windows_requirements(self):
        outcomes = {test: 'PASSED' for _, tests, _ in REQUIREMENTS.values() for test in tests}
        rows = assess(outcomes, True, True, True)
        for key in ('D1', 'D2', 'D3', 'E1', 'E4', 'E7', 'F4', 'F5'):
            self.assertNotEqual('VERIFIED', rows[key]['status'])
