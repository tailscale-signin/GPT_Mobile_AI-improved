#!/usr/bin/env python3
"""Run whole checkpoint coalescing and shared-write-gate owners on the host JVM.

Uses repository-pinned dependencies and the actual coroutine scheduling tests.
No production behavior is replaced by a fixture port. Room transactions, process
death, Android lifecycle and UI delivery require their existing integration gates.
The optional immutable baseline writer must compile before any negative-control
test failure is meaningful.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--baseline-writer-ref')
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
if args.baseline_writer_ref and not re.fullmatch(r'[a-f0-9]{40}', args.baseline_writer_ref):
    parser.error('--baseline-writer-ref requires an immutable 40-character SHA')
out = args.out.resolve()
if out.exists() and any(out.iterdir()):
    parser.error('--out must be new or empty')
source = out / 'source'
source.mkdir(parents=True)
verification = root / 'gradle/verification-metadata.xml'
pins = ET.parse(verification)
names = [
    'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
    'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
    'annotations-23.0.0.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
    'kotlinx-coroutines-test-jvm-1.11.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar'
]
jars = [args.dependencies.resolve() / name for name in names]
for jar in jars:
    approved = {row.get('value') for row in pins.findall(f".//{{*}}artifact[@name='{jar.name}']/{{*}}sha256")}
    if not jar.is_file() or digest(jar.read_bytes()) not in approved:
        raise SystemExit('Missing or unverified dependency: ' + jar.name)
classes = ['ConflatedCheckpointWriterTest', 'CheckpointWriteGateTest']
paths = ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/' + name + '.kt' for name in ['ConflatedCheckpointWriter', 'CheckpointWriteGate']]
paths += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/' + name + '.kt' for name in classes]
receipt = {
    'scope': __doc__,
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'baseline_writer_ref': args.baseline_writer_ref,
    'whole_files': {}, 'ports': {},
    'dependencies': {jar.name: digest(jar.read_bytes()) for jar in jars},
    'verification_metadata_sha256': digest(verification.read_bytes()),
    'runner_sha256': digest(Path(__file__).read_bytes())
}
for path in paths:
    raw = subprocess.check_output(['git', 'show', args.baseline_writer_ref + ':' + path], cwd=root) if args.baseline_writer_ref and path.endswith('/ConflatedCheckpointWriter.kt') else (root / path).read_bytes()
    (source / Path(path).name).write_bytes(raw)
    receipt['whole_files'][path] = digest(raw)
cp = ':'.join(map(str, jars))
command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
receipt['compile_command'] = command
result = subprocess.run(command, capture_output=True, text=True, timeout=120)
(out / 'compile.log').write_text(result.stdout + result.stderr)
receipt['compile_exit'] = code = result.returncode
if code == 0:
    command = ['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.agent.' + name for name in classes]]
    receipt['test_command'] = command
    result = subprocess.run(command, capture_output=True, text=True, timeout=60)
    (out / 'junit.log').write_text(result.stdout + result.stderr)
    receipt['test_exit'] = code = result.returncode
    passed = re.search(r'OK \((\d+) tests\)', result.stdout)
    receipt['tests_executed'] = int(passed[1]) if passed else None
print(result.stdout + result.stderr)
for path, expected in receipt['whole_files'].items():
    if args.baseline_writer_ref and path.endswith('/ConflatedCheckpointWriter.kt'):
        continue
    if digest((root / path).read_bytes()) != expected:
        raise SystemExit('Source changed during qualification: ' + path)
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(code)
