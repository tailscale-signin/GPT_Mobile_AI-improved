#!/usr/bin/env python3
"""Execute and reconcile revision-bound portable Gateway compatibility cases.

This scope exercises the actual protocol, plugin, worker and local Git owners.
It does not establish installed desktop, Android, GPU or live-provider support.
Aggregate only artifacts from the same trusted workflow run; receipt JSON alone
is not a signature or a grant of release authority.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SCHEMA = 'gateway.compatibility.v1'
SYSTEMS = ('Linux', 'Windows', 'Darwin')
PYTHONS = ('3.12', '3.13')
SUITES = (
    'test_gateway_v14_contracts.py',
    'test_gateway_signed_mcp_manifest.py',
    'test_gateway_worker_contracts.py',
    'test_gateway_agent_execution_qualification.py',
    'test_gateway_local_repository.py',
    'test_gateway_desktop_windows_service.py',
    'test_gateway_publication_ownership.py',
    'test_gateway_managed_credentials.py',
    'test_gateway_dispatch_authority.py',
    'test_gateway_github_surface.py',
    'test_gateway_github_children.py',
    'test_gateway_github_catalog.py',
)
WORKFLOW = '.github/workflows/gateway-stability.yml'


def source_inputs(root=ROOT):
    """Bind transitive runtime/test inputs, with explicit checkout LF normalization."""
    paths = set(root.glob('gateway/**/*.py'))
    paths.update(root / name for name in (
        'gateway/requirements.txt', 'scripts/sign_gateway_mcp_manifest.py',
        'scripts/validation/qualify_gateway_compatibility.py', WORKFLOW,
    ))
    return {path.relative_to(root).as_posix(): hashlib.sha256(
        path.read_bytes().replace(b'\r\n', b'\n')).hexdigest() for path in sorted(paths)}


def revision(root=ROOT):
    value = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    if not re.fullmatch('[0-9a-f]{40}', value):
        raise ValueError('An immutable Git revision is required')
    return value


def ci_identity():
    return {field: os.environ.get(variable, '') for field, variable in (
        ('repository', 'GITHUB_REPOSITORY'), ('run_id', 'GITHUB_RUN_ID'),
        ('run_attempt', 'GITHUB_RUN_ATTEMPT'), ('workflow_ref', 'GITHUB_WORKFLOW_REF'))}


class RecordedResult(unittest.TextTestResult):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.executed = []

    def startTest(self, test):
        self.executed.append(test.id())
        super().startTest(test)


def execute_suite(pattern, output):
    if pattern not in SUITES:
        raise ValueError('Only the fixed compatibility suites may qualify this scope')
    sys.path.insert(0, str(ROOT / 'gateway'))
    suite = unittest.defaultTestLoader.discover(str(ROOT / 'gateway/tests'), pattern=pattern)
    result = unittest.TextTestRunner(verbosity=2, resultclass=RecordedResult).run(suite)
    complete = (result.testsRun > 0 and result.wasSuccessful() and not result.skipped
                and not result.expectedFailures and len(set(result.executed)) == result.testsRun)
    row = dict(suite=pattern, status='PASSED' if complete else 'FAILED', tests=result.testsRun,
               test_ids=result.executed, failures=len(result.failures), errors=len(result.errors),
               skipped=len(result.skipped), expected_failures=len(result.expectedFailures),
               unexpected_successes=len(result.unexpectedSuccesses))
    output.write_text(json.dumps(row, sort_keys=True) + '\n', encoding='utf-8')
    return complete


def collect(output):
    before = source_inputs()
    source_revision = revision()
    rows = []
    with tempfile.TemporaryDirectory(prefix='gateway-compatibility-') as directory:
        for index, pattern in enumerate(SUITES):
            result_file = Path(directory) / (str(index) + '.json')
            command = [sys.executable, str(Path(__file__).resolve()), '--suite', pattern,
                       '--output', str(result_file)]
            try:
                result = subprocess.run(command, cwd=ROOT, timeout=180, check=False,
                    env={key: value for key, value in os.environ.items() if not key.upper().startswith('GIT_')})
                row = json.loads(result_file.read_text(encoding='utf-8')) if result_file.exists() else {}
                if result.returncode or row.get('suite') != pattern:
                    row = dict(suite=pattern, status='FAILED', reason='suite_process_failed')
            except subprocess.TimeoutExpired:
                row = dict(suite=pattern, status='FAILED', reason='suite_deadline_exceeded')
            rows.append(row)
    stable = before == source_inputs() and source_revision == revision()
    supported = platform.system() in SYSTEMS and platform.python_version().rsplit('.', 1)[0] in PYTHONS
    receipt = dict(schema=SCHEMA, revision=source_revision, scope='PORTABLE_GATEWAY_CONTRACTS',
        system=platform.system(), python=platform.python_version(), machine=platform.machine(),
        source_normalization='CRLF_TO_LF', source_inputs=before, ci=ci_identity(),
        status='PASSED' if stable and supported and all(row['status'] == 'PASSED' for row in rows) else 'FAILED',
        source_stable=stable, suites=rows, release_authority=False)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(receipt, indent=2, sort_keys=True) + '\n', encoding='utf-8')
    return receipt


def same_run(observed, current):
    """A rerun of only the failed jobs keeps passed receipts from earlier attempts of the same run."""
    if not isinstance(observed, dict) or observed.keys() != current.keys():
        return False
    if any(observed[field] != current[field] for field in current if field != 'run_attempt'):
        return False
    if observed['run_attempt'] == current['run_attempt']:
        return True
    attempts = observed['run_attempt'], current['run_attempt']
    return all(isinstance(value, str) and re.fullmatch(r'[1-9][0-9]{0,5}', value) for value in attempts) \
        and int(attempts[0]) < int(attempts[1])


def latest_attempts(receipts):
    """Keep only the newest receipt of each runtime when all jobs ran again. Newer failures replace older passes."""
    newest = {}
    for receipt in receipts:
        attempt = (receipt.get('ci') or {}).get('run_attempt') if isinstance(receipt, dict) else None
        if not isinstance(attempt, str) or not attempt.isdigit():
            return receipts
        python = receipt.get('python')
        cell = receipt.get('system'), python.rsplit('.', 1)[0] if isinstance(python, str) else python
        newest.setdefault(cell, {}).setdefault(int(attempt), []).append(receipt)
    return [receipt for attempts in newest.values() for receipt in attempts[max(attempts)]]


def validate(receipt, source_revision, inputs, ci):
    if (not isinstance(receipt, dict) or receipt.get('schema') != SCHEMA
            or receipt.get('scope') != 'PORTABLE_GATEWAY_CONTRACTS'
            or receipt.get('revision') != source_revision or receipt.get('source_inputs') != inputs
            or receipt.get('source_normalization') != 'CRLF_TO_LF' or not same_run(receipt.get('ci'), ci)
            or receipt.get('status') != 'PASSED' or receipt.get('source_stable') is not True
            or receipt.get('release_authority') is not False):
        raise ValueError('Compatibility receipt is failed, foreign or bound to different source inputs')
    python = receipt.get('python')
    if not isinstance(python, str) or not re.fullmatch(r'3\.(12|13)\.[0-9]+', python):
        raise ValueError('Unqualified Python runtime')
    cell = receipt.get('system'), python.rsplit('.', 1)[0]
    if cell[0] not in SYSTEMS:
        raise ValueError('Unqualified operating system')
    rows = receipt.get('suites')
    if (not isinstance(rows, list) or len(rows) != len(SUITES)
            or [row.get('suite') for row in rows if isinstance(row, dict)] != list(SUITES)):
        raise ValueError('The full ordered compatibility scope is required')
    cases = []
    for row in rows:
        count, identities = row.get('tests'), row.get('test_ids')
        if (row.get('status') != 'PASSED' or type(count) is not int or count < 1
                or not isinstance(identities, list) or len(identities) != count
                or any(not isinstance(identity, str) or not identity.startswith(row['suite'][:-3] + '.')
                       for identity in identities)
                or any(type(row.get(field)) is not int or row[field] != 0 for field in (
                    'failures', 'errors', 'skipped', 'expected_failures', 'unexpected_successes'))):
            raise ValueError('Every compatibility case must execute and pass without skips')
        cases.extend(identities)
    if len(set(cases)) != len(cases):
        raise ValueError('Duplicated compatibility cases cannot qualify a matrix cell')
    return cell, tuple(sorted(cases))


def aggregate(receipts, source_revision, inputs, ci):
    expected = {(system, python) for system in SYSTEMS for python in PYTHONS}
    observed, identities = {}, None
    for receipt in latest_attempts(receipts):
        cell, cases = validate(receipt, source_revision, inputs, ci)
        if cell in observed:
            raise ValueError('Duplicate compatibility matrix cell')
        if identities is not None and identities != cases:
            raise ValueError('Operating systems did not execute the same compatibility cases')
        identities = cases
        observed[cell] = len(cases)
    missing = sorted(expected - observed.keys())
    return dict(schema=SCHEMA + '.matrix', revision=source_revision, ci=ci,
        scope='PORTABLE_GATEWAY_CONTRACTS', status='PASSED' if not missing else 'INCOMPLETE',
        cells=[dict(system=cell[0], python=cell[1], tests=count) for cell, count in sorted(observed.items())],
        missing=[dict(system=cell[0], python=cell[1]) for cell in missing],
        release_authority=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--suite', choices=SUITES, help=argparse.SUPPRESS)
    parser.add_argument('--aggregate', type=Path, help='Directory containing same-run downloaded compatibility artifacts')
    args = parser.parse_args()
    if args.suite:
        return not execute_suite(args.suite, args.output)
    if args.aggregate:
        paths = sorted(args.aggregate.glob('**/compatibility.json'))
        attempts = int(ci_identity()['run_attempt'] or 1)
        if len(paths) > len(SYSTEMS) * len(PYTHONS) * attempts:
            raise ValueError('Unexpected duplicate compatibility artifact inventory')
        receipts = [json.loads(path.read_text(encoding='utf-8')) for path in paths]
        report = aggregate(receipts, revision(), source_inputs(), ci_identity())
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf-8')
    else:
        report = collect(args.output)
    print(json.dumps({key: value for key, value in report.items() if key not in {'source_inputs', 'suites'}}))
    return report['status'] != 'PASSED'


if __name__ == '__main__':
    sys.exit(main())
