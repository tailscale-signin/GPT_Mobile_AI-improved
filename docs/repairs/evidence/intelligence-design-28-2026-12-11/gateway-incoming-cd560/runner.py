"""Immutable source-bound execution of the two incoming Gateway suites."""
from pathlib import Path
from datetime import datetime, timezone
from importlib import metadata
import argparse
import hashlib
import json
import os
import platform
import re
import subprocess
import sys
import tempfile
import time


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def git(root, *args):
    return subprocess.check_output(['git', *args], cwd=root).decode().strip()


def source_hashes(root):
    paths = subprocess.check_output(['git', 'ls-files', '-z'], cwd=root).split(b'\0')
    return {os.fsdecode(path): digest(root / os.fsdecode(path)) for path in sorted(paths) if path}


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--revision', required=True)
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
out.mkdir(parents=True, exist_ok=False)
revision = git(root, 'rev-parse', 'HEAD')
status = git(root, 'status', '--porcelain=v1')
if revision != args.revision or status:
    raise SystemExit('Expected clean frozen revision; no tests executed')
runner = Path(__file__).resolve()
runner_sha = digest(runner)
before = source_hashes(root)
started = datetime.now(timezone.utc).isoformat()
clock = time.monotonic()
modules = ('test_gateway_workspace_intelligence', 'test_gateway_desktop_updates')
results = []
environment = {
    'executable': sys.executable, 'executable_sha256': digest(Path(sys.executable).resolve()),
    'python': sys.version, 'platform': platform.platform(),
    'python_distributions': sorted([{'name': item.metadata['Name'], 'version': item.version}
                                    for item in metadata.distributions()], key=lambda item: item['name'].lower()),
    'repository_dependency_scope': 'All tracked files hashed before child imports; fresh bytecode cache prefix and -B.',
    'external_dependency_scope': 'Installed package identities/versions and interpreter hash, not live service qualification.',
}
with tempfile.TemporaryDirectory(prefix='incoming-gateway-bytecode-') as cache:
    env = os.environ.copy()
    env.update(PYTHONPATH='gateway:gateway/tests:.', PYTHONUNBUFFERED='1',
               PYTHONDONTWRITEBYTECODE='1', PYTHONPYCACHEPREFIX=cache)
    for module in modules:
        command = [sys.executable, '-B', '-m', 'unittest', '-v', module]
        log = out / (module + '.log')
        child_start = datetime.now(timezone.utc).isoformat()
        child_clock = time.monotonic()
        with log.open('xb') as stream:
            completed = subprocess.run(command, cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT)
        value = log.read_text(encoding='utf-8', errors='replace')
        count = re.search(r'^Ran (\d+) tests? in ([0-9.]+)s$', value, re.MULTILINE)
        summary = re.findall(r'^(?:OK(?: \([^\n]*\))?|FAILED \([^\n]*\))$', value, re.MULTILINE)
        skipped = re.search(r'\bskipped=(\d+)', summary[-1]) if summary else None
        row = {
            'module': module, 'command': command, 'cwd': str(root),
            'environment_overrides': {key: env[key] for key in (
                'PYTHONPATH', 'PYTHONUNBUFFERED', 'PYTHONDONTWRITEBYTECODE', 'PYTHONPYCACHEPREFIX')},
            'started_utc': child_start, 'elapsed_seconds': round(time.monotonic() - child_clock, 3),
            'exit_code': completed.returncode, 'tests_run': int(count[1]) if count else None,
            'skipped': int(skipped[1]) if skipped else 0,
            'summary': summary[-1] if summary else None,
            'outcome': 'PASSED' if completed.returncode == 0 and count and summary and summary[-1].startswith('OK') else 'FAILED',
            'log': {'path': str(log), 'sha256': digest(log)},
        }
        results.append(row)
        print(json.dumps(row), flush=True)

after = source_hashes(root)
ending = git(root, 'rev-parse', 'HEAD')
ending_status = git(root, 'status', '--porcelain=v1')
changed = sorted(path for path in set(before) | set(after) if before.get(path) != after.get(path))
if digest(runner) != runner_sha:
    changed.append(str(runner))
passed = (all(row['outcome'] == 'PASSED' for row in results) and not changed
          and ending == revision and status == ending_status == '')
receipt = {
    'schema': 'gateway.incoming-affected-host.v1',
    'scope': 'Only the two affected Gateway unittest modules on the merged source, with temporary local state and mocked external boundaries. Not a full Gateway rerun or Android/device/native-Windows/live-provider/release qualification.',
    'prior_full_suite_boundary': {
        'source_revision': '25d969f3c6dde4af49f5143a08c3ebf04c15bc99',
        'receipt': '/workspace/scratch/1c5a67bcb746/validation/gateway-full-25d969f3c/receipt.json',
        'tests_run': 3064, 'skipped': 44,
        'interpretation': 'Historical full-suite result on its original Gateway bytes. These two current-source suites supplement it; counts must not be added or presented as a new full-suite run.',
    },
    'started_utc': started, 'elapsed_seconds': round(time.monotonic() - clock, 3),
    'source_revision': revision, 'ending_source_revision': ending,
    'starting_status': status, 'ending_status': ending_status,
    'runner': {'path': str(runner), 'sha256': runner_sha},
    'environment': environment, 'suites': results,
    'tests_run': sum(row['tests_run'] or 0 for row in results),
    'skipped': sum(row['skipped'] for row in results),
    'outcome': 'PASSED' if passed else 'FAILED',
    'source_sha256_before': before, 'source_sha256_after': after,
    'changed_inputs': changed,
}
receipt_path = out / 'receipt.json'
with receipt_path.open('x', encoding='utf-8') as stream:
    json.dump(receipt, stream, indent=2)
    stream.write('\n')
print(json.dumps({'outcome': receipt['outcome'], 'tests_run': receipt['tests_run'],
                  'skipped': receipt['skipped'], 'tracked_files': len(before),
                  'changed_inputs': changed, 'receipt': str(receipt_path)}), flush=True)
raise SystemExit(0 if passed else 1)
