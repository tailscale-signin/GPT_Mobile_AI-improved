#!/usr/bin/env python3
"""Run current scanner checks without claiming full product-history validation."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tarfile

ROOT = Path('/workspace/scratch/8d9a3890e6da/repo')
OUT = Path(__file__).resolve().parent
SCANNER = Path('/workspace/scratch/a9904276a0fc/verification-tools/gitleaks')
ARCHIVE = SCANNER.with_name('gitleaks.tar.gz')
ARCHIVE_SHA256 = '551f6fc83ea457d62a0d98237cbad105af8d557003051f41f3e7ca7b3f2470eb'
SOURCES = [
    '.gitleaks.toml', '.gitleaksignore', 'scripts/architecture_public_pins.py',
    'scripts/test_gitleaks_model_pin.py', 'scripts/test_secret_history_integrity.py',
    'scripts/scan_secret_history.sh', 'scripts/scan_secrets.py',
    'scripts/report_secret_history.py', 'scripts/tests/test_gitleaks_method_label.py',
    'scripts/tests/test_secret_history_integrity_inputs.py',
    'scripts/tests/test_secret_history_reporting.py',
    'docs/repairs/architecture-digest-scanner-provenance-2026-12-06.json',
]


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def sources():
    return [{'path': path, 'sha256': digest((ROOT / path).read_bytes())} for path in SOURCES]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('check', choices=['controls', 'integrity', 'units'])
    action = parser.parse_args().check
    archive_digest = digest(ARCHIVE.read_bytes())
    assert archive_digest == ARCHIVE_SHA256
    with tarfile.open(ARCHIVE) as archive:
        member = next(row for row in archive.getmembers() if row.name == 'gitleaks')
        assert archive.extractfile(member).read() == SCANNER.read_bytes()
    assert subprocess.check_output([str(SCANNER), 'version'], text=True).strip() == '8.30.1'
    initial = sources()
    if action == 'units':
        command = ['python3', '-m', 'unittest', 'scripts.tests.test_gitleaks_method_label',
                   'scripts.tests.test_secret_history_integrity_inputs',
                   'scripts.tests.test_secret_history_reporting', '-v']
    else:
        script = 'test_gitleaks_model_pin.py' if action == 'controls' else 'test_secret_history_integrity.py'
        command = ['python3', 'scripts/' + script, '--scanner', str(SCANNER),
                   '--report', str(OUT / (action + '.json'))]
    completed = subprocess.run(command, cwd=ROOT, capture_output=True, text=True, timeout=600)
    (OUT / (action + '.stdout.log')).write_text(completed.stdout)
    (OUT / (action + '.stderr.log')).write_text(completed.stderr)
    source_unchanged = initial == sources()
    result = {
        'scope': 'Pinned scanner controls and isolated synthetic history only; no complete product-history claim.',
        'source_head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
        'command': command, 'exit_code': completed.returncode,
        'scanner_version': '8.30.1', 'scanner_archive_sha256': archive_digest,
        'scanner_binary_sha256': digest(SCANNER.read_bytes()),
        'inputs': initial, 'inputs_unchanged': source_unchanged,
        'passed': completed.returncode == 0 and source_unchanged,
    }
    if action != 'units':
        report = json.loads((OUT / (action + '.json')).read_text())
        result['passed'] = result['passed'] and report.get('passed') is True
        result['cases'] = len(report.get('cases', []))
        result['failed_cases'] = [row for row in report.get('cases', []) if row.get('passed') is not True]
        result['error'] = report.get('error')
    (OUT / (action + '-run.json')).write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps({key: value for key, value in result.items() if key != 'inputs'}))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()
