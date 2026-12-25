#!/usr/bin/env python3
"""Retest the current finite Kotlin architecture controls and capture scoped evidence."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys


OUTPUT = Path(__file__).resolve().parent
ROOT = OUTPUT.parents[4]
BOUND_PATHS = (
    'scripts/check_architecture_owners.py',
    'scripts/tests/test_architecture_owners.py',
    'docs/architecture/authority-boundaries.json',
)
COMMANDS = (
    ('tests', ['python3', '-m', 'unittest', 'discover', '-s', 'scripts/tests', '-p', 'test_architecture_owners.py', '-v']),
    ('checker', ['python3', 'scripts/check_architecture_owners.py']),
)
LIMITATIONS = ('Finite lexical owners and explicit imports/references only; no compiler-resolved symbol, '
               'generated/native/reflection/runtime or universal authority proof. No Android, device, '
               'provider, empirical caption timing or full acceptance/release qualification.')


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def source_manifest():
    policy = json.loads((ROOT / BOUND_PATHS[2]).read_text())
    paths = {ROOT / path for path in BOUND_PATHS}
    for folder in ('app/src/main/kotlin', 'core-domain/src/commonMain', 'caption-core/src/commonMain'):
        paths.update((ROOT / folder).rglob('*.kt'))
    paths.add(ROOT / policy['critical_journey_workflow'])
    paths.update(ROOT / case['path'] for case in policy['critical_journey_tests'])
    return {path.relative_to(ROOT).as_posix(): digest(path) for path in sorted(paths)}


def execute(item):
    name, command = item
    result = subprocess.run(command, cwd=ROOT, text=True, capture_output=True, check=False)
    log = OUTPUT / (name + '.log')
    log.write_text(result.stdout + result.stderr)
    return {
        'name': name,
        'command': command,
        'exit_code': result.returncode,
        'stdout': result.stdout,
        'stderr': result.stderr,
        'log': log.relative_to(ROOT).as_posix(),
        'log_sha256': digest(log),
    }


def main():
    before = source_manifest()
    started = datetime.now(timezone.utc).isoformat()
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(execute, COMMANDS))
    after = source_manifest()
    stable = before == after
    test_result = next(item for item in results if item['name'] == 'tests')
    count_match = re.search(r'^Ran (\d+) tests? in ', test_result['stderr'], re.MULTILINE)
    count = int(count_match.group(1)) if count_match else None
    passed = stable and count is not None and all(item['exit_code'] == 0 for item in results)
    manifest = OUTPUT / 'checked-sources.json'
    manifest.write_text(json.dumps(before, indent=2) + '\n')
    scope = (f'{count} current ownership/dependency lexical tests, including caption-core platform/import '
             'restrictions and the canonical CaptionSession owner, plus the production checker over '
             'the current app, core-domain and caption-core Kotlin sources and declared early test gate. '
             'This is a fresh host retest of the changed portable-module enforcement.')
    receipt = {
        'result': 'PASS' if passed else 'FAIL',
        'stage': 'host',
        'scope': scope,
        'limitations': LIMITATIONS,
        'started_at_utc': started,
        'completed_at_utc': datetime.now(timezone.utc).isoformat(),
        'head_at_run': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
        'source_binding': {path: before[path] for path in BOUND_PATHS},
        'test_cases': count,
        'sources_stable_across_checks': stable,
        'checked_source_count': len(before),
        'checked_source_manifest': manifest.relative_to(ROOT).as_posix(),
        'checked_source_manifest_sha256': digest(manifest),
        'runner': Path(__file__).resolve().relative_to(ROOT).as_posix(),
        'runner_sha256': digest(Path(__file__)),
        'commands': results,
        'supersedes_receipt': 'docs/repairs/evidence/intelligence-completion-2026-12-06/architecture-qualified-receipt.json',
        'full_acceptance_satisfied': False,
    }
    (OUTPUT / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    for result in results:
        print(' '.join(result['command']))
        print(result['stdout'] + result['stderr'], end='')
    if not stable:
        print('Architecture inputs changed during execution; evidence is not current.', file=sys.stderr)
    return 0 if passed else 1


if __name__ == '__main__':
    raise SystemExit(main())
