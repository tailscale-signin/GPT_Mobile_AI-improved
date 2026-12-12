"""Capture the unchanged canonical Gateway gate and its exact frozen source inputs."""
from datetime import datetime, timezone
from importlib import metadata
from pathlib import Path
import argparse
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import time


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
out.mkdir(parents=True, exist_ok=True)
log, receipt = out / 'full-gateway.log', out / 'receipt.json'
if log.exists() or receipt.exists():
    raise SystemExit('Immutable full-gate output already exists')
runner = Path(__file__).resolve()
runner_hash = sha(runner)
status = subprocess.check_output(['git', 'status', '--short'], cwd=root, text=True)
if status:
    raise SystemExit('Canonical full gate requires the frozen clean worktree')
revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
if revision != '25d969f3c6dde4af49f5143a08c3ebf04c15bc99':
    raise SystemExit('Unexpected source revision')
listed = subprocess.check_output(['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard'], cwd=root)
paths = sorted({os.fsdecode(path) for path in listed.split(b'\0') if path and (root / os.fsdecode(path)).is_file()})
before = {path: sha(root / path) for path in paths}
packages = sorted({(dist.metadata.get('Name', 'unknown'), dist.version) for dist in metadata.distributions()})
node = shutil.which('node')
node_version = subprocess.check_output([node, '--version'], text=True).strip() if node else None
command = ['/tmp/gateway20-venv/bin/python', 'gateway/check_gateway.py']
environment = dict(os.environ, PYTHONPATH='gateway:.', PYTHONUNBUFFERED='1', PYTHONDONTWRITEBYTECODE='1')
started, clock = datetime.now(timezone.utc).isoformat(), time.monotonic()
suites, stress, tap = {}, [], {}
with tempfile.TemporaryDirectory(prefix='full-gateway-pycache-') as cache:
    # An empty cache path prevents stale bytecode substitution without editing
    # the canonical gate or any source. Children inherit the same source policy.
    environment['PYTHONPYCACHEPREFIX'] = cache
    with log.open('x', encoding='utf-8', newline='\n') as stream:
        process = subprocess.Popen(command, cwd=root, env=environment, stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace', bufsize=1)
        for line in process.stdout:
            stream.write(line)
            stream.flush()
            print(line, end='', flush=True)
            match = re.match(r'^(test_[^:]+\.py): (.*)', line.rstrip())
            if match:
                name, summary = match.groups()
                count = re.search(r'Ran ([0-9]+) tests? in ([0-9.]+)s', summary)
                skipped = re.search(r'skipped=([0-9]+)', summary)
                suites[name] = {'summary': summary, 'tests_run': int(count[1]) if count else None,
                    'elapsed_seconds': float(count[2]) if count else None,
                    'skipped': int(skipped[1]) if skipped else 0,
                    'outcome': 'FAILED' if 'FAILED' in summary else 'PASSED' if re.search(r'\bOK\b', summary) else 'UNKNOWN'}
            if 'Durable diagnostic stress:' in line:
                stress.append(line.rstrip())
            match = re.match(r'^# (tests|suites|pass|fail|cancelled|skipped|todo|duration_ms) ([0-9.]+)', line)
            if match:
                tap[match[1]] = float(match[2]) if '.' in match[2] else int(match[2])
        exit_code = process.wait()
changed = [path for path, digest in before.items() if not (root / path).is_file() or sha(root / path) != digest]
if sha(runner) != runner_hash:
    changed.append(str(runner))
ending = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
ending_status = subprocess.check_output(['git', 'status', '--short'], cwd=root, text=True)
record = {
    'schema': 'gateway.full-gate-execution.v1',
    'scope': 'Canonical full Gateway host gate on one frozen checkout: isolated Python suites, diagnostic stress and Node browser bridge tests. Separate from the focused 64-case run. Android/live-provider/live-GitHub/device/end-to-end release qualification is not inferred.',
    'source_revision': revision, 'ending_source_revision': ending,
    'started_utc': started, 'finished_utc': datetime.now(timezone.utc).isoformat(),
    'elapsed_seconds': round(time.monotonic() - clock, 3), 'command': command,
    'command_display': 'PYTHONPATH=gateway:. /tmp/gateway20-venv/bin/python gateway/check_gateway.py',
    'working_directory': str(root), 'exit_code': exit_code,
    'environment': {'system': platform.platform(), 'python': sys.version,
        'python_executable': sys.executable, 'python_executable_sha256': sha(Path(sys.executable).resolve()),
        'node_executable': node, 'node_version': node_version,
        'node_executable_sha256': sha(Path(node).resolve()) if node else None,
        'python_packages': [{'name': name, 'version': version} for name, version in packages],
        'overrides': {'PYTHONPATH': 'gateway:.', 'PYTHONUNBUFFERED': '1', 'PYTHONDONTWRITEBYTECODE': '1',
                      'PYTHONPYCACHEPREFIX': 'fresh empty temporary directory; removed after execution'}},
    'runner': {'path': str(runner), 'sha256': runner_hash},
    'source_hashes': before, 'changed_inputs': changed, 'ending_git_status': ending_status,
    'gateway_source_hashes': {path: digest for path, digest in before.items() if path.startswith('gateway/')},
    'log': {'path': str(log), 'sha256': sha(log)},
    'python_suites': suites, 'python_suite_count': len(suites),
    'python_tests_run': sum(item['tests_run'] or 0 for item in suites.values()),
    'python_skipped': sum(item['skipped'] for item in suites.values()),
    'python_failed_suites': [name for name, item in suites.items() if item['outcome'] != 'PASSED'],
    'diagnostic_stress': stress, 'browser_bridge_tap': tap,
    'outcome': 'PASSED' if exit_code == 0 and not changed and ending == revision and not ending_status else 'FAILED'
}
with receipt.open('x', encoding='utf-8', newline='\n') as stream:
    stream.write(json.dumps(record, indent=2) + '\n')
print('FULL_GATE_RECEIPT ' + json.dumps({key: record[key] for key in ('outcome', 'exit_code', 'python_suite_count',
    'python_tests_run', 'python_skipped', 'python_failed_suites', 'browser_bridge_tap', 'changed_inputs')}), flush=True)
print(receipt, flush=True)
raise SystemExit(0 if record['outcome'] == 'PASSED' else 1)
