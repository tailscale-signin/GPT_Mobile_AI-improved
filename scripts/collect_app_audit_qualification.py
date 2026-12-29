#!/usr/bin/env python3
"""Bind named source-harness observations to real JUnit reports and this checkout.

This is a separate qualification artifact. It never imports results into an audit,
executes a target tool, or converts source inventory into execution coverage.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
CATALOG = Path('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/audit/AppAuditHarnessCatalog.kt')
INVENTORY = Path('app/src/main/assets/diagnostics/app-code-inventory.json')
APPLICATION_PREFIX = 'dev/chungjungsoo/gptmobile/'
MAX_REPORT_BYTES = 16 * 1024 * 1024
# JaCoCo aggregates the whole application. Keep an independent, bounded
# allowance for that report without widening per-suite JUnit input.
MAX_COVERAGE_REPORT_BYTES = 192 * 1024 * 1024


def digest(data):
    return hashlib.sha256(data).hexdigest()


def timestamp(value):
    parsed = datetime.fromisoformat(value.replace('Z', '+00:00'))
    return parsed.replace(tzinfo=timezone.utc) if parsed.tzinfo is None else parsed.astimezone(timezone.utc)


def catalog(root):
    source = (root / CATALOG).read_text()
    entries = re.findall(r'"([a-z_]+)" to listOf\((.*?)\n    \)', source, re.S)
    mapping = {area: re.findall(r'"([^"\n]+)"', paths) for area, paths in entries}
    areas = {area['id'] for area in json.loads((root / INVENTORY).read_text())['areas']}
    if set(mapping) != areas or len(mapping) != len(entries):
        raise ValueError('Harness catalog does not match the source inventory')
    for paths in mapping.values():
        for path in paths:
            candidate = Path(path)
            if candidate.is_absolute() or '..' in candidate.parts or not (root / candidate).is_file():
                raise ValueError('Harness catalog contains an unavailable source')
    return mapping


def read_xml(path, allow_doctype=False, max_bytes=MAX_REPORT_BYTES):
    with path.open('rb') as source:
        # Reject oversized files before allocating the buffer. The bounded
        # read and parse_xml check also catch growth after this size check.
        if os.fstat(source.fileno()).st_size > max_bytes:
            raise ValueError('REPORT_TOO_LARGE')
        data = source.read(max_bytes + 1)
    return parse_xml(data, allow_doctype, max_bytes)


def parse_xml(data, allow_doctype=False, max_bytes=MAX_REPORT_BYTES):
    if len(data) > max_bytes:
        raise ValueError('REPORT_TOO_LARGE')
    # Gradle and JaCoCo emit UTF-8. Reject NUL bytes before parsing so
    # Expat cannot auto-detect UTF-16 and bypass the byte-level checks.
    if b'\x00' in data:
        raise ValueError('UNSUPPORTED_XML_ENCODING')
    if b'<!ENTITY' in data or not allow_doctype and b'<!DOCTYPE' in data:
        raise ValueError('UNSUPPORTED_XML_DECLARATION')
    return ET.fromstring(data), digest(data)


def junit_observations(paths, since, now):
    def inputs():
        for path in sorted(paths):
            yield path.name, lambda: read_xml(path)

    return observe_junit_reports(inputs(), since, now)


def observe_junit_reports(reports, since, now):
    """Inspect leaf test cases, rather than trusting a suite's green count."""
    classes = {}
    errors = []
    for report_name, read_report in reports:
        try:
            report, report_hash = read_report()
            observations = []
            if report.tag not in ('testsuite', 'testsuites'):
                raise ValueError('NOT_A_JUNIT_REPORT')
            # Validate aggregates as well as leaves. A passing child cannot
            # erase a failure declared by its parent report.
            for node in report.iter():
                if node.tag not in ('testsuite', 'testsuites'):
                    continue
                descendants = list(node.iter('testcase'))
                if not descendants and any(int(node.get(key, '0')) for key in ('tests', 'failures', 'errors', 'skipped')):
                    raise ValueError('MISSING_TEST_CASES')
                if 'tests' in node.attrib and int(node.attrib['tests']) != len(descendants):
                    raise ValueError('TEST_COUNT_MISMATCH')
                for attribute, terminal in (('failures', 'failure'), ('errors', 'error'), ('skipped', 'skipped')):
                    if attribute in node.attrib and int(node.attrib[attribute]) != sum(case.find(terminal) is not None for case in descendants):
                        raise ValueError('TERMINAL_COUNT_MISMATCH')
            suites = list(report.iter('testsuite'))
            for suite in suites:
                cases = suite.findall('testcase')
                if not cases:
                    if not suite.findall('testsuite') and any(int(suite.get(key, '0')) for key in ('tests', 'failures', 'errors', 'skipped')):
                        raise ValueError('MISSING_TEST_CASES')
                    continue
                if not suite.findall('testsuite') and int(suite.get('tests', '-1')) != len(cases):
                    raise ValueError('TEST_COUNT_MISMATCH')
                try:
                    observed_at = timestamp(suite.get('timestamp', ''))
                    fresh = since is not None and since <= observed_at <= now
                except ValueError:
                    fresh = False
                outcomes = []
                for case in cases:
                    name, owner = case.get('name', ''), case.get('classname', '')
                    if not name or not owner or len(name) > 1000 or len(owner) > 500:
                        raise ValueError('MISSING_OR_UNBOUNDED_CASE_IDENTITY')
                    terminal = [node.tag for node in case if node.tag in ('failure', 'error', 'skipped')]
                    if len(terminal) > 1:
                        raise ValueError('CONFLICTING_CASE_OUTCOMES')
                    outcome = terminal[0].upper() if terminal else 'PASS'
                    outcomes.append((owner, name, outcome))
                for owner, name, outcome in outcomes:
                    observations.append({
                        'class_name': owner, 'name': name, 'outcome': outcome, 'current_run_timestamp': fresh,
                        'report_sha256': report_hash, 'report_name': report_name,
                    })
            for observation in observations:
                classes.setdefault(observation['class_name'], []).append(observation)
        except (OSError, ET.ParseError, ValueError) as error:
            # Do not copy a test's exception, stdout, credentials or payload into
            # the qualification report. Its original report remains a separate artifact.
            reason = str(error) if isinstance(error, ValueError) and str(error).isupper() else 'INVALID_JUNIT_REPORT'
            errors.append({'report_name': report_name, 'reason': reason})
    return classes, errors


def current_junit_receipt(classes, errors):
    cases = [case for cases in classes.values() for case in cases]
    if (not cases or errors or not all(case['current_run_timestamp'] for case in cases)
            or len({(case['class_name'], case['name']) for case in cases}) != len(cases)
            or not any(case['outcome'] != 'SKIPPED' for case in cases)):
        return None
    reports = sorted({(case['report_name'], case['report_sha256']) for case in cases})
    if len({name for name, _ in reports}) != len(reports):
        return None
    return {'content_sha256': digest(json.dumps(reports, separators=(',', ':')).encode()),
            'report_count': len(reports), 'case_count': len(cases)}


# Fixed, named app behaviors. Physical and remote observations have independent collectors.
PREMIUM_JOURNEYS = {
    'uncertain_github_write': 'data.agent.tool.GitHubSchemaRepairTest.unknownMergeOutcomeIsStillFencedAndNeverTreatedAsAnArgumentCorrection',
    'model_capacity': 'data.context.CapacityReconciliationTest.verifiedDiscoveryDoesNotBypassTheSmallerProfileOrTransportOutputCeiling',
    'chat_follow': 'presentation.ui.chat.ChatBottomIndicatorTest.manualBottomArrivalAndButtonHaveTheSameIndicatorAndFollowBehavior',
    'reduced_motion': 'presentation.ui.chat.PreviewTaskFeedViewTest.reducedMotionShowsTheSameInformationWithoutMovement',
    'narration': 'presentation.ui.chat.UniversalChatActivityFeedTest.counterTicksCoalesceWithoutRewritingDistinctMilestones',
    'grounded_chart': 'presentation.ui.chat.UniversalChatActivityFeedTest.receiptChartNeedsThreeRealToolCallsAndNeverParsesResultText',
    'metric_card': 'data.model.AnswerDatasetTest.metricCardsRequireDistinctLabelsAndFiniteBoundedValues',
    'reported_model_identity': 'data.network.OpenAICompletionDecoderTest.modelIdentityComesFromTheResponseBodyOnly',
    'reported_model_stream_isolation': 'data.agent.provider.ProviderEventAssemblerTest.responsesModelIsLimitedToThePhysicalStreamThatReportedIt',
    'first_message_route': 'presentation.ui.home.ChatRouteChoiceTest.firstMessageMatchesReasoningResearchAndQuickTasksLocally',
    'first_message_draft': 'presentation.ui.home.SharedMultiChatCreationTest.creatingFromTheFirstMessageKeepsItAsAnUnsentDraft',
    'fast_research_route': 'presentation.ui.home.ChatRouteChoiceTest.fastUsesSuccessfulLatencyAndPreservesResearchEligibility',
    'project_copy': 'data.knowledge.WorkspaceIntegrationTest.copiesAndEditedBranchesKeepProjectMemoryAndItsPersonalOptOut',
    'claim_grounding': 'data.research.delivery.ResearchNumericalGroundingTest.orderedGroupComparisonCannotBeReversed',
    'resume_research': 'data.research.delivery.ResearchReportContinuationTest.transportFailureKeepsTheDraftAndReceiptWithoutStartingSemanticRepair',
    'scan_attachment': 'util.DocumentTextExtractorTest.imageOnlyPdfKeepsTheOriginalOnANativeRouteAndRequiresVisionOnATextOnlyRoute',
    'provider_context_recovery': 'data.network.FreeProviderBudgetRecoveryTest.conflictingContextEvidenceUsesTheSmallerVerifiedCeiling',
    'image_output': 'data.agent.provider.GeminiImageOutputTest.blockedOrPrivateImagesNeverReachStorage',
    'voice_interruption': 'data.voice.VoicePlaybackFailureReportingTest.kokoroWaitsForDelayedFocusAndStartsTheQueuedReplyOnce',
    'caption_timing': 'presentation.ui.voice.VoiceCaptionTest.lateRangesInLongRepliesKeepSupplementaryLetters',
    'privacy': 'data.privacy.PrivacyProfileEligibilityTest.masterOn_rejectsUnverifiedRemoteGateway',
    'billing_recovery': 'data.accounting.InvocationLedgerTest.provenUnsentDnsAttemptRefundsReservationButAmbiguousDisconnectDoesNot',
    'scoped_autonomy': 'data.github.GitHubAutonomousEngineeringPolicyTest.disabledChangedOrUnselectedProfilesCannotInheritLocalAutonomy',
}


def premium_journeys(classes, receipt):
    results = {}
    for scenario, path in PREMIUM_JOURNEYS.items():
        owner, method = ('dev.chungjungsoo.gptmobile.' + path).rsplit('.', 1)
        cases = [case for case in classes.get(owner, []) if case['name'] == method]
        record = {'case': owner + '.' + method, 'outcome': 'NOT_RUN'}
        if cases:
            record['outcome'] = 'UNVERIFIED'
            if len(cases) == 1 and receipt:
                record.update(outcome=cases[0]['outcome'], report_sha256=cases[0]['report_sha256'])
        results[scenario] = record
    return results


def engine_jvm_report(classes, errors, checkout, scenarios, package, engine=6):
    rows = {}
    for name, path in scenarios.items():
        owner, method = (package + path).rsplit('.', 1)
        matches = [row for row in classes.get(owner, ()) if row['name'] == method]
        record = {'case': owner + '.' + method, 'outcome': 'UNVERIFIED' if matches else 'NOT_RUN'}
        if not errors and checkout['tracked_files_clean'] and len(matches) == 1 and matches[0]['current_run_timestamp']:
            record.update(outcome=matches[0]['outcome'], report_sha256=matches[0]['report_sha256'])
        rows[name] = record
    return {'suite': f'github.engine{engine}.regression.v1', 'scenarios': rows,
            'tested_sha': checkout['commit'] if any(row['outcome'] in ('PASS', 'FAILURE', 'ERROR') for row in rows.values()) else None,
            'pull_request_event_parents': checkout['pull_request_event_parents'],
            'complete_pass': bool(rows) and all(row['outcome'] == 'PASS' for row in rows.values())}


def checkout_identity(root, environment):
    def git(*args):
        return subprocess.check_output(['git', *args], cwd=root, text=True)

    commit = git('rev-parse', 'HEAD').strip()
    # A shallow graft masks parents in `git show --format=%P`, even though the
    # commit object contains the complete ordered list of parent headers.
    headers = git('cat-file', 'commit', commit).split('\n\n', 1)[0].splitlines()
    parents = [line.removeprefix('parent ') for line in headers if line.startswith('parent ')]
    if environment.get('GITHUB_SHA') not in (None, commit):
        raise ValueError('Checked-out commit differs from the workflow revision')
    event_parents = None
    if environment.get('GITHUB_EVENT_NAME') == 'pull_request':
        try:
            event = json.loads(Path(environment['GITHUB_EVENT_PATH']).read_text())['pull_request']
            event_parents = [event['base']['sha'], event['head']['sha']]
        except (KeyError, TypeError) as error:
            raise ValueError('Pull request event lacks base/head revision identity') from error
        if parents != event_parents:
            raise ValueError('Tested merge parents differ from the pull request base/head revisions')
    return {
        'commit': commit, 'parents': parents, 'pull_request_event_parents': event_parents,
        'tracked_files_clean': not git('status', '--porcelain', '--untracked-files=no').strip(),
        'identity_meaning': 'Observed checkout and source hashes; not independent APK or deployed-service attestation.',
    }


def harness_observation(root, relative, classes, report_errors):
    source = (root / relative).read_bytes()
    item = {'harness': relative, 'source_sha256': digest(source), 'status': 'NOT_OBSERVED', 'cases': []}
    if not relative.endswith('Test.kt'):
        item['reason'] = 'EXTERNAL_COMMAND_OR_DEVICE_REPORT_REQUIRED'
        return item
    package = re.search(r'^package\s+([\w.]+)', source.decode(), re.M)
    if package is None:
        item['reason'] = 'TEST_CLASS_IDENTITY_UNAVAILABLE'
        return item
    owner = package[1] + '.' + Path(relative).stem
    item['test_class'] = owner
    expected_instrumented = '/androidTest/' in relative
    item['environment'] = 'ANDROID_INSTRUMENTATION' if expected_instrumented else 'JVM_TEST'
    # A local JVM report cannot stand in for a named device/instrumented test.
    if expected_instrumented:
        item['reason'] = 'DEVICE_HARNESS_REPORT_REQUIRED'
        return item
    cases = [case for name, values in classes.items() if name == owner or name.startswith(owner + '$') for case in values]
    item['cases'] = cases
    if not cases:
        item['reason'] = 'NAMED_TEST_CASES_NOT_REPORTED'
    elif report_errors:
        item['status'], item['reason'] = 'UNVERIFIED', 'REPORT_SET_HAS_PARSE_ERRORS'
    elif len({(case['class_name'], case['name']) for case in cases}) != len(cases):
        item['status'], item['reason'] = 'UNVERIFIED', 'DUPLICATE_TEST_CASES'
    elif any(not case['current_run_timestamp'] for case in cases):
        item['status'], item['reason'] = 'UNVERIFIED', 'CURRENT_RUN_EXECUTION_NOT_ESTABLISHED'
    elif any(case['outcome'] in ('FAILURE', 'ERROR') for case in cases):
        item['status'] = 'FAIL'
    elif all(case['outcome'] == 'SKIPPED' for case in cases):
        item['status'] = 'SKIPPED'
    elif any(case['outcome'] == 'SKIPPED' for case in cases):
        item['status'] = 'PARTIAL'
    else:
        item['status'] = 'PASS'
    return item


def current_coverage_sessions(report, since, now, junit_current):
    sessions = report.findall('sessioninfo')
    if since is None or not junit_current or not sessions:
        raise ValueError('CURRENT_EXECUTION_NOT_ESTABLISHED')
    for session in sessions:
        started = datetime.fromtimestamp(int(session.attrib['start']) / 1000, timezone.utc)
        dumped = datetime.fromtimestamp(int(session.attrib['dump']) / 1000, timezone.utc)
        if not since <= started <= dumped <= now:
            raise ValueError('COVERAGE_SESSION_OUTSIDE_EXECUTION_WINDOW')
    return sessions


def instrumented_coverage(path, since, now, junit_current):
    if path is None or not path.is_file():
        return {'available': False, 'reason': 'INSTRUMENTED_REPORT_NOT_AVAILABLE'}
    try:
        report, report_hash = read_xml(path, allow_doctype=True, max_bytes=MAX_COVERAGE_REPORT_BYTES)
        if report.tag != 'report':
            raise ValueError('NOT_A_JACOCO_REPORT')
        sessions = current_coverage_sessions(report, since, now, junit_current)
        totals = {kind: {'covered': 0, 'missed': 0} for kind in ('LINE', 'BRANCH')}
        source_files = set()
        for package in report.findall('package'):
            name = package.get('name', '')
            if name != APPLICATION_PREFIX.rstrip('/') and not name.startswith(APPLICATION_PREFIX):
                continue
            for source in package.findall('sourcefile'):
                key = (package.get('name'), source.get('name'))
                if key in source_files:
                    raise ValueError('DUPLICATE_COVERAGE_SOURCE')
                source_files.add(key)
                for kind, total in totals.items():
                    counters = [counter for counter in source.findall('counter') if counter.get('type') == kind]
                    if len(counters) > 1:
                        raise ValueError('DUPLICATE_COVERAGE_COUNTER')
                    for counter in counters:
                        for field in total:
                            value = int(counter.attrib[field])
                            if value < 0:
                                raise ValueError('NEGATIVE_COVERAGE_COUNTER')
                            total[field] += value
        if not source_files or totals['LINE']['covered'] == 0:
            raise ValueError('NO_EXECUTED_APPLICATION_LINES')
        for total in totals.values():
            denominator = total['covered'] + total['missed']
            total['percent'] = 100 * total['covered'] / denominator if denominator else None
        return {'available': True, 'report_sha256': report_hash, 'source_files': len(source_files), 'counters': totals, 'current_run_sessions': len(sessions),
                'scope': 'Application source files present in this JaCoCo report; excludes native, script and resource inventory.'}
    except (OSError, ET.ParseError, KeyError, ValueError, OverflowError) as error:
        if isinstance(error, ValueError) and str(error) == 'REPORT_TOO_LARGE':
            return {'available': False, 'reason': 'INSTRUMENTED_REPORT_TOO_LARGE', 'report_limit_bytes': MAX_COVERAGE_REPORT_BYTES}
        return {'available': False, 'reason': 'INVALID_OR_UNEXECUTED_INSTRUMENTED_REPORT'}


def collect(root, reports, since, now, coverage_path=None, *, junit=None):
    mapping = catalog(root)
    classes, errors = junit if junit is not None else junit_observations(reports, since, now)
    areas = []
    for area, paths in mapping.items():
        harnesses = [harness_observation(root, path, classes, errors) for path in paths]
        statuses = {harness['status'] for harness in harnesses}
        status = 'FAIL' if 'FAIL' in statuses else 'PASS' if statuses == {'PASS'} else 'PARTIAL' if 'PASS' in statuses or 'PARTIAL' in statuses else 'NOT_QUALIFIED'
        areas.append({'source_area': area, 'named_harness_status': status, 'harnesses': harnesses})
    junit_receipt = current_junit_receipt(classes, errors)
    return {
        'schema_version': 1, 'kind': 'APP_AUDIT_SOURCE_HARNESS_OBSERVATIONS',
        'collected_at': now.isoformat(), 'execution_window_start': since.isoformat() if since else None,
        'source_inventory_sha256': digest((root / INVENTORY).read_bytes()),
        'historical_audit_mutation': False, 'grants_execution': False, 'promotes_audit_score': False,
        'scope': 'Only listed named assertions reported in the current execution window. Area PASS is not complete subsystem, live-service, model or device qualification.',
        'report_errors': errors, 'areas': areas, 'junit_receipt': junit_receipt,
        'premium_jvm_journeys': premium_journeys(classes, junit_receipt),
        'coverage': instrumented_coverage(coverage_path, since, now, junit_receipt is not None),
    }


def ci_junit_report(classes, errors, checkout, env, root):
    failures = [case for owner in sorted(classes) for case in classes[owner]
                if case['outcome'] in ('FAILURE', 'ERROR') and case['current_run_timestamp']]
    owners = {case['class_name'].split('$')[0] for case in failures[:30]}
    sources = {}
    if owners and checkout['tracked_files_clean']:
        # A shared filename can represent different packages or source sets. Keep only
        # a unique tracked declaration for the class that actually produced the JUnit row.
        tracked = subprocess.check_output(['git', 'ls-files', '-z', '--', '*.kt', '*.java'], cwd=root).decode().split('\0')
        simple_names = {owner.rpartition('.')[2] for owner in owners}
        for relative in tracked:
            file = Path(relative)
            if file.stem not in simple_names or not any(part in ('test', 'jvmTest', 'commonTest') for part in file.parts):
                continue
            source = (root / file).read_text()
            package = re.search(r'^\s*package\s+([\w.]+)', source, re.M)
            owner = (package[1] + '.' if package else '') + file.stem
            if owner in owners and re.search(r'\bclass\s+' + re.escape(file.stem) + r'\b', source):
                sources.setdefault(owner, []).append(relative)
    rows = []
    for case in failures[:30]:
        row = {key: case[key] for key in ('class_name', 'name', 'report_sha256', 'outcome')}
        paths = sources.get(case['class_name'].split('$')[0], [])
        if len(paths) == 1:
            row['source_path'] = paths[0]
        rows.append(row)
    parents = checkout['pull_request_event_parents']
    return {'schema_version': 1, 'tested_sha': checkout['commit'],
            'tracked_files_clean': checkout['tracked_files_clean'],
            'head_sha': parents[1] if parents else checkout['commit'],
            'run_id': env.get('GITHUB_RUN_ID'), 'run_attempt': env.get('GITHUB_RUN_ATTEMPT'),
            'job': env.get('GITHUB_JOB'), 'repository': env.get('GITHUB_REPOSITORY'),
            'partial': bool(errors or len(failures) > len(rows) or not classes or
                            any(not case['current_run_timestamp'] for cases in classes.values() for case in cases)),
            'failures': rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--junit-dir', type=Path, action='append', help='Repeat for independent current-run JVM report directories.')
    parser.add_argument('--started-at-file', type=Path)
    parser.add_argument('--coverage', type=Path)
    parser.add_argument('--output', type=Path, default=Path('app-audit-source-qualification.json'))
    parser.add_argument('--ci-failure-output', type=Path, help='Compact current JUnit failures for the GitHub CI diagnosis tool.')
    parser.add_argument('--ci-failure-subset', action='store_true', help='Publish only partial failure evidence for an explicitly selected early suite, never qualification.')
    parser.add_argument('--require-engine6', action='store_true', help='Require a current, checkout-bound result for every 6.0 JVM regression.')
    parser.add_argument('--require-engine7', action='store_true', help='Include the 7.0 settings, recovery and evidence gates.')
    args = parser.parse_args()
    if (args.require_engine6 or args.require_engine7) and (args.ci_failure_subset or not args.junit_dir or not args.started_at_file):
        parser.error('Engine qualification requires a full JUnit directory and its start time')
    if args.ci_failure_subset and not (args.ci_failure_output and args.junit_dir and args.started_at_file):
        parser.error('--ci-failure-subset requires explicit JUnit directories, start time and CI failure output')
    try:
        since = timestamp(args.started_at_file.read_text().strip()) if args.started_at_file and args.started_at_file.is_file() else None
        directories = args.junit_dir or [ROOT / 'app/build/test-results/testDebugUnitTest']
        reports = [report for directory in directories for report in directory.glob('TEST-*.xml')]
        if len(reports) > 4096:
            raise ValueError('JUnit report count exceeds the collection bound')
        now = datetime.now(timezone.utc)
        junit = junit_observations(reports, since, now)
        if args.ci_failure_subset:
            # The early gate is not the full suite. Preserve exact observed failures
            # without emitting an application qualification or measured coverage.
            report = ci_junit_report(*junit, checkout_identity(ROOT, os.environ), os.environ, ROOT)
            report['partial'] = True
            args.ci_failure_output.parent.mkdir(parents=True, exist_ok=True)
            args.ci_failure_output.write_text(json.dumps(report) + '\n')
            return bool(junit[1])
        result = collect(ROOT, reports, since, now, args.coverage, junit=junit)
        try:
            runtime = subprocess.run(['java', '-version'], capture_output=True, text=True, timeout=10, check=True)
            java_version = (runtime.stderr or runtime.stdout).splitlines()[0][:200]
        except (OSError, subprocess.SubprocessError, IndexError):
            java_version = None
        result['execution_environment'] = {
            'os': platform.system(), 'architecture': platform.machine(),
            'collector_python': sys.version.split()[0], 'java_runtime': java_version,
            'github_run_id': os.environ.get('GITHUB_RUN_ID'),
            'github_run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
            'github_job': os.environ.get('GITHUB_JOB'),
            'github_repository': os.environ.get('GITHUB_REPOSITORY'),
            'scope': 'Collector and CI job environment; not Android device or remote-service identity.',
        }
        result['checkout'] = checkout_identity(ROOT, os.environ)
        engine_failed = False
        if args.require_engine6 or args.require_engine7:
            from benchmark_github_engine5 import ENGINE6_SCENARIOS, ENGINE7_SCENARIOS, PACKAGE
            for engine, scenarios in ((6, ENGINE6_SCENARIOS), (7, ENGINE7_SCENARIOS)):
                if engine == 7 and not args.require_engine7:
                    continue
                report = engine_jvm_report(*junit, result['checkout'], scenarios, PACKAGE, engine)
                result[f'github_engine{engine}_jvm'] = report
                engine_failed |= not report['complete_pass']
        if args.ci_failure_output:
            report = ci_junit_report(*junit, result['checkout'], os.environ, ROOT)
            args.ci_failure_output.parent.mkdir(parents=True, exist_ok=True)
            args.ci_failure_output.write_text(json.dumps(report) + '\n')
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, indent=2) + '\n')
        print(json.dumps({'output': str(args.output), 'source_areas': len(result['areas']), 'reports': len(reports), 'report_errors': len(result['report_errors'])}))
        return engine_failed or bool(result['report_errors'])
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f'Qualification collection failed: {error}\n')


if __name__ == '__main__':
    raise SystemExit(main())
