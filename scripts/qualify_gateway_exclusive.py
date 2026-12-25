"""Run source-bound Gateway Exclusive checks. Fail closed for unqualified releases.

The registry distinguishes scoped evidence from full acceptance. Physical device,
Windows service and signing requirements need independent qualification adapters
before they can be promoted to verified.
"""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
CONTRACT = 'test_gateway_exclusive_contract.'
RESTART = 'test_gateway_exclusive_restart.ExclusiveRestartTests.test_restart_before_physical_dispatch_preserves_job'
HTTP = CONTRACT + 'ExclusiveHTTPTests.test_real_gateway_routes_only_text_to_backend'
JOURNAL = CONTRACT + 'ExclusiveJournalTests.'
POLICY = CONTRACT + 'ExclusiveContractTests.'

# Each entry is (acceptance requirement, scoped tests, full proof available).
# A passing host fixture cannot certify a physical-device or Windows scenario.
REQUIREMENTS = {
    'A1': ('Exclusive AI invocations use Gateway', [HTTP], False),
    'A2': ('Zero unauthorized direct provider requests', [], False),
    'A3': ('Zero unauthorized Android local inference', [], False),
    'A4': ('Zero phone-side substantive verification', [], False),
    'A5': ('Immutable accepted execution policy', [POLICY + 'test_frozen_contract_binds_identity_and_rejects_tampering'], True),
    'A6': ('Correlated evidence for every remote operation', [JOURNAL + 'test_worker_persists_physical_invocation_evidence'], False),
    'B1': ('Gateway URL normalization', [], False),
    'B2': ('Independent connectivity failure classification', [], False),
    'B3': ('Circuit breaker prevents request storms', [], False),
    'B4': ('Compatible metadata reads deduplicated', [], False),
    'B5': ('Reconnection preserves task identity', [JOURNAL + 'test_durable_receipt_replay_and_downgrade_rejection'], False),
    'B6': ('Bounded provider and tool outage recovery', [], False),
    'C1': ('Instant through Pro shared execution foundation', [], False),
    'C2': ('Actual inference distinguished from selected effort', [JOURNAL + 'test_worker_rejects_success_without_physical_evidence'], True),
    'C3': ('Discoverable prerequisites resolved', [], False),
    'C4': ('Context overflow recovery preserves objectives', [], False),
    'C5': ('Repository and PR revision pinning', [], False),
    'C6': ('Unknown token usage distinguished from zero', [POLICY + 'test_physical_boundary_fences_model_and_tools_and_records_unknown_usage'], True),
    'C7': ('Combined and multi-agent execution on Gateway', [], False),
    'D1': ('Accepted tasks continue in airplane mode', [], False),
    'D2': ('Accepted tasks continue after Android force-stop', [], False),
    'D3': ('Accepted tasks continue with phone powered off', [], False),
    'D4': ('Completed results synchronize after reconnection', [], False),
    'D5': ('Lost admission response cannot duplicate task', [JOURNAL + 'test_durable_receipt_replay_and_downgrade_rejection'], False),
    'D6': ('Eligible tasks recover after Gateway restart', [RESTART, POLICY + 'test_restart_only_requeues_proven_unstarted_work'], False),
    'E1': ('Fresh Windows installation succeeds', [], False),
    'E2': ('Windows upgrade preserves protected state', [], False),
    'E3': ('Connection repair identifies failing layer', [], False),
    'E4': ('Unattended service survives Windows logout', [], False),
    'E5': ('Service identity accesses approved resources', [], False),
    'E6': ('Failed update rolls back safely', [], False),
    'E7': ('Installer signatures and provenance verified', [], False),
    'F1': ('Existing Android interface preserved', [], False),
    'F2': ('Hybrid execution remains functional', [], False),
    'F3': ('Critical security and isolation tests pass', [POLICY + 'test_rejects_untrusted_privileges_and_unavailable_storage',
            POLICY + 'test_rejects_client_tools_and_multimodal_input'], False),
    'F4': ('Actual Android-to-Gateway acceptance passes', [], False),
    'F5': ('Gateway and Android release compatibility verified', [], False),
}


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, text=True).strip()


class Results(unittest.TextTestResult):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.outcomes = {}

    def addSuccess(self, test):
        super().addSuccess(test)
        self.outcomes[test.id()] = 'PASSED'

    def addFailure(self, test, err):
        super().addFailure(test, err)
        self.outcomes[test.id()] = 'FAILED'

    def addError(self, test, err):
        super().addError(test, err)
        self.outcomes[test.id()] = 'ERROR'

    def addSkip(self, test, reason):
        super().addSkip(test, reason)
        self.outcomes[test.id()] = 'SKIPPED'

    def addExpectedFailure(self, test, err):
        super().addExpectedFailure(test, err)
        self.outcomes[test.id()] = 'EXPECTED_FAILURE'

    def addUnexpectedSuccess(self, test):
        super().addUnexpectedSuccess(test)
        self.outcomes[test.id()] = 'UNEXPECTED_SUCCESS'


def assess(outcomes, clean, unchanged, successful):
    rows = {}
    for key, (description, tests, full) in REQUIREMENTS.items():
        observed = {test: outcomes.get(test, 'NOT_RUN') for test in tests}
        passed = bool(observed) and all(value == 'PASSED' for value in observed.values())
        status = ('VERIFIED' if passed and full and clean and unchanged and successful
                  else 'SCOPED_PASS' if passed else 'UNVERIFIED')
        rows[key] = {'requirement': description, 'status': status, 'tests': observed}
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--require-certified', action='store_true')
    args = parser.parse_args()
    revision = git('rev-parse', 'HEAD')
    clean = not git('status', '--porcelain', '--untracked-files=normal')
    sys.path[:0] = [str(ROOT / 'gateway'), str(ROOT / 'gateway/tests')]
    suite = unittest.defaultTestLoader.loadTestsFromNames(
        ['test_gateway_exclusive_contract', 'test_gateway_exclusive_restart'])
    result = unittest.TextTestRunner(verbosity=2, resultclass=Results).run(suite)
    unchanged = revision == git('rev-parse', 'HEAD') and clean and not git('status', '--porcelain', '--untracked-files=normal')
    rows = assess(result.outcomes, clean, unchanged, result.wasSuccessful())
    certified = len(rows) == 37 and all(row['status'] == 'VERIFIED' for row in rows.values())
    report = {'schema': 'gateway.exclusive.qualification.v1', 'source_revision': revision,
              'clean_source': clean, 'unchanged_source': unchanged, 'platform': sys.platform,
              'scope': 'host tests with simulated backend', 'test_outcomes': result.outcomes,
              'requirements': rows, 'certified': certified}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'Gateway Exclusive qualification: {sum(r["status"] == "VERIFIED" for r in rows.values())}/37 verified')
    return 1 if not result.wasSuccessful() or args.require_certified and not certified else 0


if __name__ == '__main__':
    raise SystemExit(main())
