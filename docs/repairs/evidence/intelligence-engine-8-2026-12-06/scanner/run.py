"""Verify public source pins and run the actual scanner against adversarial fixtures and both affected revisions."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[5])
parser.add_argument('--scanner', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root = args.repo.resolve()
scanner = args.scanner.resolve()
args.out.mkdir(parents=True, exist_ok=True)
sys.path.insert(0, str(root / 'scripts'))
import test_gitleaks_model_pin as pins
from architecture_public_pins import declaration_cases
version = subprocess.check_output([str(scanner), 'version'], text=True).strip()
assert version == pins.VERSION
alternate = hashlib.sha256(b'architecture public pin adversarial synthetic fixture').hexdigest()
cases = declaration_cases(root, pins.verified_public_object, alternate)
with tempfile.TemporaryDirectory() as temporary:
    with ThreadPoolExecutor(max_workers=4) as executor:
        controls = list(executor.map(lambda case: pins.scan_case(scanner, root / '.gitleaks.toml', Path(temporary), pins.isolated_environment(), *case), cases))
(args.out / 'controls.json').write_text(json.dumps(controls, indent=2) + '\n')
scans = []
for name, revision in [('live-head', '4ed495a612b2511e0219d045fc58867d4c6d6c00'), ('merge-head', 'c76917484020bbf619046f282c1734c07721b941')]:
    command = [str(scanner), 'git', '--no-banner', '--redact=100', '--config', str(root / '.gitleaks.toml'), '--report-format', 'json', '--report-path', str(args.out / (name + '.json')), '--log-opts=-1 ' + revision + ' --full-history --diff-merges=first-parent --root', str(root)]
    run = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=60)
    (args.out / (name + '.log')).write_text(run.stdout)
    scans.append({'revision': revision, 'exit_code': run.returncode, 'command': command})
receipt = {'scope': '13 immutable public source identity/checksum pins, 78 exact and adversarial actual-scanner fixtures, both historical finding revisions. Canonical full-history scan remains an independent gate.', 'scanner_version': version, 'controls': len(controls), 'passed': all(row['passed'] for row in controls) and all(row['exit_code'] == 0 for row in scans), 'scans': scans, 'sources': [{'path': path, 'sha256': hashlib.sha256((root / path).read_bytes()).hexdigest()} for path in ['.gitleaks.toml', 'scripts/architecture_public_pins.py', 'scripts/test_gitleaks_model_pin.py', 'scripts/test_secret_history_integrity.py', 'docs/repairs/architecture-digest-scanner-provenance-2026-12-06.json']]}
(args.out / 'qualification.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(json.dumps({'controls': len(controls), 'passed': receipt['passed'], 'revision_scans': len(scans)}))
raise SystemExit(0 if receipt['passed'] else 1)
