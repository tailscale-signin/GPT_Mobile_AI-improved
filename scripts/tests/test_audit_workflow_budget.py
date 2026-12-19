"""Keep the complete diagnostic workflow inside its bounded Actions lifetime."""
from pathlib import Path
import re
import unittest


class AuditWorkflowBudgetTest(unittest.TestCase):
    def test_all_bounded_stages_leave_time_for_setup_and_evidence(self):
        workflow = (Path(__file__).resolve().parents[2] / '.github/workflows/audit-workspace.yml').read_text()
        android = workflow.split('\n  android:\n', 1)[1]
        job_minutes = int(re.search(r'(?m)^    timeout-minutes: (\d+)$', android)[1])
        step_minutes = [int(value) for value in re.findall(r'(?m)^        timeout-minutes: (\d+)$', android)]
        self.assertGreaterEqual(job_minutes, sum(step_minutes) + 10)
        self.assertLessEqual(job_minutes, 300)
        uploads = [step for step in re.split(r'(?m)^      - ', android) if 'actions/upload-artifact@' in step]
        self.assertTrue(any('if: always()' in step and 'audit-android-results-' in step for step in uploads))

    def test_full_unit_suite_retires_before_step_deadline_without_retrying_test_failures(self):
        workflow = (Path(__file__).resolve().parents[2] / '.github/workflows/audit-workspace.yml').read_text()
        unit = workflow.split('      - name: Android unit tests\n', 1)[1].split('      - uses:', 1)[0]
        step_minutes = int(re.search(r'(?m)^        timeout-minutes: (\d+)$', unit)[1])
        process_seconds = int(re.search(r'--timeout-seconds (\d+)', unit)[1])
        self.assertGreater(process_seconds, 30 * 60)
        self.assertLessEqual(process_seconds + 120, step_minutes * 60)
        self.assertIn(':app:testDebugUnitTest', unit)
        self.assertIn('scripts/gradle_retry.py', unit)
        self.assertIn('set -o pipefail', unit)
        for bypass in ('--tests', 'continue-on-error:', '|| true', ' -x ', '--continue'):
            self.assertNotIn(bypass, unit)


if __name__ == '__main__':
    unittest.main()
