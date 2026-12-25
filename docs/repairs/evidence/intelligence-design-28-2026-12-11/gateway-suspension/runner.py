"""Scoped local Gateway suspension/ledger test receipt; no release qualification."""
from pathlib import Path
from datetime import datetime, timezone
import argparse
import hashlib
import json
import os
import subprocess
import sys
import time
import unittest


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class Recorded(unittest.TextTestResult):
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

    def addSubTest(self, test, subtest, error):
        if error is not None:
            self.outcomes[test.id()] = 'FAILED'
        super().addSubTest(test, subtest, error)


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
out.mkdir(parents=True, exist_ok=True)
log, receipt = out / 'focused.log', out / 'receipt.json'
if log.exists() or receipt.exists():
    raise SystemExit('Immutable evidence path already exists')
runner = Path(__file__).resolve()
runner_hash = sha(runner)
listed = subprocess.check_output(['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', '*.py'], cwd=root)
paths = {os.fsdecode(path) for path in listed.split(b'\0') if path}
paths.add('gateway/manifest-v14.json')
before = {path: sha(root / path) for path in sorted(paths)}
revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
started, clock = datetime.now(timezone.utc).isoformat(), time.monotonic()
sys.path[:0] = [str(root / 'gateway/tests'), str(root / 'gateway'), str(root)]
modules = ['test_gateway_v14_actions', 'test_gateway_github_credential_suspension',
           'test_gateway_github_credential_suspension_desktop', 'test_gateway_v14_upgrade']
suite = unittest.defaultTestLoader.loadTestsFromNames(modules)
with log.open('x') as stream:
    result = unittest.TextTestRunner(stream=stream, verbosity=2, resultclass=Recorded).run(suite)
from v14.package import validate_package
manifest = validate_package(root / 'gateway')
changed = [path for path, digest in before.items() if sha(root / path) != digest]
if sha(runner) != runner_hash:
    changed.append(str(runner))
owners = {str(Path(module.__file__).resolve().relative_to(root)) for module in list(sys.modules.values())
          if isinstance(getattr(module, '__file__', None), str) and Path(module.__file__).resolve().is_relative_to(root)}
unbound = sorted(owners - set(before))
ending = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
passed = (result.wasSuccessful() and not result.skipped and not changed and not unbound and revision == ending
          and all(outcome == 'PASSED' for outcome in result.outcomes.values()))
record = {
    'schema': 'gateway.suspension-intent-host.v1',
    'scope': 'Current-source Gateway fixtures with local SQLite, native host controls and mocked MCP transport. No live GitHub, Android/device, production or release qualification.',
    'dependency_scope': 'Repository Python sources are bound before imports. External packages are outside source qualification.',
    'started_utc': started, 'elapsed_seconds': round(time.monotonic() - clock, 3),
    'source_revision': revision, 'ending_source_revision': ending,
    'source_state': 'Starting commit plus exact working source hashes before imports.',
    'runner': {'path': str(runner), 'sha256': runner_hash},
    'python': sys.version, 'test_modules': modules, 'tests_run': result.testsRun,
    'skipped': len(result.skipped), 'failures': len(result.failures), 'errors': len(result.errors),
    'cases': result.outcomes, 'outcome': 'PASSED' if passed else 'FAILED',
    'source_hashes': before, 'changed_inputs': changed,
    'loaded_repository_modules': sorted(owners), 'unbound_repository_modules': unbound,
    'log': {'path': str(log), 'sha256': sha(log)}, 'validated_manifest_files': len(manifest['files'])
}
with receipt.open('x') as stream:
    stream.write(json.dumps(record, indent=2) + '\n')
print(json.dumps({key: record[key] for key in ('outcome', 'tests_run', 'skipped', 'failures', 'errors',
    'changed_inputs', 'unbound_repository_modules', 'validated_manifest_files')}, indent=2))
print(receipt)
raise SystemExit(0 if passed else 1)
