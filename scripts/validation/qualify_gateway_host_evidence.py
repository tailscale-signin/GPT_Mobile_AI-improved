"""Execute selected declared host cases and bind their outcomes to unchanged inputs.

This does not run Android, a live provider, or a mandatory end-to-end scenario.
It never updates the architecture ledger or promotes qualification status.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import tempfile
import time
import traceback
import unittest

ROOT = Path(__file__).resolve().parents[2]
LEDGER = ROOT / 'docs/architecture/gateway-20-intelligence-10.json'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


RUNNER = Path(__file__).resolve()
RUNNER_SHA256 = digest(RUNNER)


def repository_modules():
    """Return loaded repository owners, including sibling fixtures and bytecode-only modules."""
    owners = {}
    for name, module in list(sys.modules.items()):
        origin = getattr(module, '__file__', None)
        if not isinstance(origin, str):
            continue
        path = Path(origin).resolve()
        if path.is_relative_to(ROOT):
            owners[name] = path
    return owners


def input_paths(records):
    # Git bounds this inventory to repository sources, excluding ignored environments.
    # Include sibling fixtures and Python owners outside gateway/v14 before importing
    # anything; a late imported repository owner outside this set cannot qualify.
    listed = subprocess.check_output(
        ['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', '*.py'], cwd=ROOT)
    paths = {os.fsdecode(path) for path in listed.split(b'\0') if path}
    paths.update(path for row in records.values() for path in row['sha256'])
    paths.update(row['test'] for row in records.values())
    paths.add(str(RUNNER.relative_to(ROOT)))
    result = {}
    for path in sorted(paths):
        target = (ROOT / path).resolve()
        if Path(path).is_absolute() or not target.is_relative_to(ROOT) or not target.is_file():
            raise ValueError(f'Missing or unsafe execution input: {path}')
        result[path] = target
    return result


def flatten(suite):
    for test in suite:
        if isinstance(test, unittest.TestSuite):
            yield from flatten(test)
        else:
            yield test


class RecordedResult(unittest.TextTestResult):
    def __init__(self, *args):
        super().__init__(*args)
        self.outcomes = {}

    def startTest(self, test):
        self.outcomes[test.id()] = 'STARTED'
        super().startTest(test)

    def addSuccess(self, test):
        self.outcomes[test.id()] = 'PASSED'
        super().addSuccess(test)

    def addFailure(self, test, error):
        self.outcomes[test.id()] = 'FAILED'
        super().addFailure(test, error)

    def addError(self, test, error):
        self.outcomes[test.id()] = 'ERROR'
        super().addError(test, error)

    def addSkip(self, test, reason):
        self.outcomes[test.id()] = 'SKIPPED'
        super().addSkip(test, reason)

    def addExpectedFailure(self, test, error):
        self.outcomes[test.id()] = 'EXPECTED_FAILURE'
        super().addExpectedFailure(test, error)

    def addUnexpectedSuccess(self, test):
        self.outcomes[test.id()] = 'UNEXPECTED_SUCCESS'
        super().addUnexpectedSuccess(test)

    def addSubTest(self, test, subtest, error):
        if error is not None:
            self.outcomes[test.id()] = 'FAILED'
        super().addSubTest(test, subtest, error)


def run(evidence_ids, output):
    output = output.resolve()
    if not output.is_relative_to(ROOT) or output.suffix != '.json':
        raise ValueError('Write the receipt to a JSON path inside this checkout')
    log = output.with_suffix('.log')
    if output.exists() or log.exists():
        raise ValueError('Execution receipts are immutable; choose a new output path for this run')

    started = datetime.now(timezone.utc).isoformat()
    timer = time.monotonic()
    revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    ledger_path = LEDGER.resolve()
    if not ledger_path.is_relative_to(ROOT):
        raise ValueError('The selection ledger must be inside this checkout')
    # The ledger is parsed from the exact bytes recorded here. Keep this binding
    # separate from runtime sources: attaching this receipt later changes the ledger.
    ledger_bytes = ledger_path.read_bytes()
    ledger_hash = hashlib.sha256(ledger_bytes).hexdigest()
    document = json.loads(ledger_bytes)
    records = {key: document['host_evidence'][key] for key in dict.fromkeys(evidence_ids)}
    if not records:
        raise ValueError('Select at least one declared host evidence record')
    for row in records.values():
        test_path = (ROOT / row['test']).resolve()
        if not test_path.is_relative_to(ROOT) or test_path.suffix != '.py':
            raise ValueError('This runner executes declared Python host cases only')
    paths = input_paths(records)
    before = {path: digest(target) for path, target in paths.items()}
    runner_path = str(RUNNER.relative_to(ROOT))
    if before[runner_path] != RUNNER_SHA256:
        raise ValueError('The runner source changed after import; start a fresh process')
    reused = sorted(name for name, path in repository_modules().items() if path != RUNNER)
    if reused:
        raise ValueError('Repository test/runtime modules are already imported; start a fresh process: ' + ', '.join(reused))

    selected, suites, result, discovery_error = {}, {}, None, None
    executed_owners = set()
    observing_execution = False

    def observe_execution(event, arguments):
        if not observing_execution or event != 'exec':
            return
        filename = getattr(arguments[0], 'co_filename', '')
        if Path(filename).is_absolute():
            path = Path(filename).resolve()
            if path.is_relative_to(ROOT):
                executed_owners.add(path)

    # An executed module can remove itself from sys.modules. Retain those owners
    # too. Python audit hooks cannot be removed; this hook is inactive after the
    # bounded discovery/execution window and cannot affect a later run.
    sys.addaudithook(observe_execution)
    output.parent.mkdir(parents=True, exist_ok=True)
    with log.open('x', encoding='utf-8', newline='\n') as stream, tempfile.TemporaryDirectory(prefix='gateway-host-pycache-') as cache:
        previous_cache, previous_write = sys.pycache_prefix, sys.dont_write_bytecode
        # An empty cache root prevents a same-mtime/size old .pyc from substituting
        # for the source bytes just admitted. This also applies to discovery imports.
        sys.pycache_prefix, sys.dont_write_bytecode = cache, True
        observing_execution = True
        try:
            for key, row in records.items():
                test_path = paths[row['test']]
                if test_path not in suites:
                    suite = unittest.TestLoader().discover(str(test_path.parent), pattern=test_path.name)
                    suites[test_path] = list(flatten(suite))
                matches = [test for test in suites[test_path] if test.id().rsplit('.', 1)[-1] == row['case']]
                if len(matches) != 1:
                    raise ValueError(f'{key} did not resolve to one executable test: {row["case"]}')
                selected[key] = matches[0]
            suite = unittest.TestSuite({test.id(): test for test in selected.values()}.values())
            result = unittest.TextTestRunner(stream=stream, verbosity=2, resultclass=RecordedResult).run(suite)
        except Exception as error:
            discovery_error = f'{type(error).__name__}: {error}'
            traceback.print_exc(file=stream)
        finally:
            observing_execution = False
            sys.pycache_prefix, sys.dont_write_bytecode = previous_cache, previous_write
    changed = [path for path, value in before.items() if not (ROOT / path).is_file() or digest(ROOT / path) != value]
    if not ledger_path.is_file() or digest(ledger_path) != ledger_hash:
        changed.append(str(ledger_path.relative_to(ROOT)))
    changed = sorted(set(changed))
    admitted = set(paths.values())
    observed_owners = executed_owners | set(repository_modules().values())
    unbound = sorted({str(path.relative_to(ROOT)) for path in observed_owners if path not in admitted})
    ending_revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    cases = {key: {'test': row['test'], 'case': row['case'],
                   'unittest_id': selected[key].id() if key in selected else None,
                   'outcome': result.outcomes.get(selected[key].id(), 'NOT_EXECUTED') if result is not None and key in selected else 'NOT_EXECUTED'}
             for key, row in records.items()}
    passed = (result is not None and result.wasSuccessful() and not changed and not unbound
              and ending_revision == revision and all(row['outcome'] == 'PASSED' for row in cases.values()))
    receipt = {'schema': 'gateway.host-evidence.v1', 'source_revision': revision,
        'source_state': 'The commit identifies the starting point; exact source hashes identify executed working files.',
        'ending_source_revision': ending_revision,
        'started_utc': started, 'elapsed_seconds': round(time.monotonic() - timer, 3),
        'environment': f'{platform.system()} Python {platform.python_version()}',
        'scope': 'Selected production Gateway host fixtures. Android, live provider, live GitHub authorization and mandatory end-to-end qualification are not executed.',
        'dependency_scope': 'Repository Python sources and declared inputs are hash-bound before discovery. External dependencies are outside this hash qualification; environment records only the operating system and Python version.',
        'selection_ledger': {'path': str(ledger_path.relative_to(ROOT)), 'sha256': ledger_hash},
        'runner': {'path': runner_path, 'sha256': before[runner_path]},
        'log': {'path': str(log.relative_to(ROOT)), 'sha256': digest(log)},
        'source_hashes': before, 'changed_inputs': changed, 'cases': cases,
        'unbound_repository_modules': unbound, 'discovery_error': discovery_error,
        'tests_run': result.testsRun if result is not None else 0, 'outcome': 'PASSED' if passed else 'FAILED'}
    with output.open('x', encoding='utf-8', newline='\n') as stream:
        stream.write(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'outcome': receipt['outcome'], 'tests_run': receipt['tests_run'],
                      'changed_inputs': changed, 'receipt': str(output.relative_to(ROOT))}))
    return 0 if passed else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--evidence-id', action='append', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    sys.exit(run(args.evidence_id, args.output))
