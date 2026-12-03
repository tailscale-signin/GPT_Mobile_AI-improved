#!/usr/bin/env python3
"""Run the Engine 5 regression scenarios once against a clean checkout and export per-scenario JUnit evidence."""
import argparse
import datetime
import json
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'dev.chungjungsoo.gptmobile.data.'
SCENARIOS = {
    'large_pr_2233': 'github.GitHubReviewInventoryTest.largeInventoryReturnsMetadataAndCountsDistinctPathsIndependentlyOfSourceReview',
    'changing_inventory': 'github.GitHubReviewInventoryTest.duplicatePagesFailAndDoNotPoisonResume',
    'interruption_and_missing_evidence': 'github.GitHubReviewInventoryTest.resumeReacquiresMissingOrAlteredPagesAndChecksCurrentAuthority',
    'moving_head': 'github.GitHubReviewInventoryTest.movingHeadCannotPublishPageAndOversizedInventoryCannotClaimCoverage',
    'malformed_arguments': 'github.GitHubReviewBaselineTest.malformedOrUnsupportedExplicitSelectorsCannotAuthorizeAnotherComparison',
    'restricted_schema': 'agent.GitHubSchemaBudgetWireTest.reportedSmallSlotRejectsIrreducibleInputAndAcceptsCompactScaffolding',
    'authorization_revision': 'agent.tool.GitHubEngineeringAuthorizationTest.approvalBindsExactPatchTaskAccountBranchAndRevision',
    'concurrent_publication': 'agent.tool.GitHubEngineeringRemoteReconciliationTest.mismatchedTreeIsConflict',
    'tested_sha_and_required_app': 'agent.tool.GitHubEngineeringCiPolicyTest.latestAttemptFromPinnedAppReplacesOldFailureWithoutTrustingAnotherApp',
    'receipt_backed_completion': 'github.ConversationCompletionReplayTest.conversationMeasurementRequiresVerifiedDeliveryAndKeepsProviderWaitsAndPartialWorkDistinct',
}


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, text=True).strip()


def outcome(selector, started):
    name, method = (PACKAGE + selector).rsplit('.', 1)
    path = ROOT / 'app/build/test-results/testDebugUnitTest' / ('TEST-' + name + '.xml')
    if not path.is_file() or path.stat().st_mtime_ns < started:
        return 'NOT_EXECUTED'
    matches = [case for case in ET.parse(path).getroot().iter('testcase')
               if case.get('classname') == name and case.get('name') == method]
    if len(matches) != 1:
        return 'NOT_VERIFIED'
    case = matches[0]
    if any(case.find(tag) is not None for tag in ('failure', 'error')):
        return 'FAILED'
    return 'SKIPPED' if case.find('skipped') is not None else 'PASSED'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--gradle', default=str(ROOT / 'gradlew'))
    args = parser.parse_args()
    sha = git('rev-parse', 'HEAD')
    if git('status', '--porcelain'):
        parser.error('A clean checkout is required to bind the run to its tested revision.')
    started = time.time_ns()
    command = [args.gradle, ':app:testDebugUnitTest', '--rerun']
    for selector in SCENARIOS.values():
        command += ['--tests', PACKAGE + selector]
    run = subprocess.run(command, cwd=ROOT, check=False)
    stable = git('rev-parse', 'HEAD') == sha and not git('status', '--porcelain')
    results = {name: outcome(selector, started) if stable else 'SOURCE_CHANGED' for name, selector in SCENARIOS.items()}
    report = {'suite': 'github.engine5.regression.v1', 'capture_id': str(uuid.uuid4()),
              'captured_at': datetime.datetime.now(datetime.timezone.utc).isoformat(), 'repository': 'tailscale-signin/GPT_Mobile_AI-improved',
              'source_sha': sha, 'tested_sha': sha if stable and any(s in ('PASSED', 'FAILED') for s in results.values()) else None,
              'scope': 'ANDROID_JVM_FIXTURES', 'gradle_exit_code': run.returncode, 'scenarios': results,
              'completeness': 'COMPLETE' if stable and all(s in ('PASSED', 'FAILED') for s in results.values()) else 'PARTIAL',
              'provider_tokens': None, 'live_github_calls': None}
    args.output.write_text(json.dumps(report, indent=2) + '\n')
    return 0 if run.returncode == 0 and all(s == 'PASSED' for s in results.values()) else 1


if __name__ == '__main__':
    raise SystemExit(main())
