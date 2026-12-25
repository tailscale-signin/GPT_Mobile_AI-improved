#!/usr/bin/env python3
"""Execute the whole production dispatch planner and native web-query regressions.

ToolCall, repeat-count operands and receipt capture are exact source declarations.
Only unused provider-wire and repeat-history DTOs are shape ports; no admission,
fingerprint, quota or availability predicate is replaced. AgentRunner orchestration,
transport, durable history and receipt export require their ordinary integration
tests. An optional immutable baseline planner must compile before its failures
count as negative controls.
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
parser.add_argument('--baseline-planner-ref')
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
if args.baseline_planner_ref and not re.fullmatch(r'[a-f0-9]{40}', args.baseline_planner_ref):
    parser.error('--baseline-planner-ref requires an immutable 40-character SHA')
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
    'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
    'junit-4.13.2.jar', 'hamcrest-core-1.3.jar'
]
jars = [args.dependencies.resolve() / name for name in names]
for jar in jars:
    approved = {row.get('value') for row in pins.findall(f".//{{*}}artifact[@name='{jar.name}']/{{*}}sha256")}
    if not jar.is_file() or digest(jar.read_bytes()) not in approved:
        raise SystemExit('Missing or unverified dependency: ' + jar.name)
receipt = {
    'scope': __doc__,
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'baseline_planner_ref': args.baseline_planner_ref,
    'whole_files': {}, 'declaration_slices': {},
    'dependencies': {jar.name: digest(jar.read_bytes()) for jar in jars},
    'verification_metadata_sha256': digest(verification.read_bytes()),
    'runner_sha256': digest(Path(__file__).read_bytes())
}
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/'
paths = [base + 'ToolBatchPlan.kt', 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/WebQueryRepeatAdmissionTest.kt']
for path in paths:
    raw = subprocess.check_output(['git', 'show', args.baseline_planner_ref + ':' + path], cwd=root) if args.baseline_planner_ref and path.endswith('/ToolBatchPlan.kt') else (root / path).read_bytes()
    (source / Path(path).name).write_bytes(raw)
    receipt['whole_files'][path] = digest(raw)


def declaration(name, select):
    path = base + name
    raw = (root / path).read_text()
    selected = select(raw)
    (source / name).write_text(selected)
    receipt['declaration_slices'][path] = {'source_sha256': digest(raw.encode()), 'compiled_sha256': digest(selected.encode())}


declaration('AgentContracts.kt', lambda raw: 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.JsonObject\nsealed interface ProviderEvent {\n' + raw[raw.index('    data class ToolCall('):raw.index('    data class ToolResult(')] + '\n}\n')
declaration('ToolDependencyDiagnostics.kt', lambda raw: raw[:raw.index('    fun repeatLimitDetails(')] + '}\n')
declaration('ToolRepeatAdmissionEvidence.kt', lambda raw: raw[:raw.index('    internal fun withHistory(')] + '    companion object {\n' + raw[raw.index('        internal fun capture('):raw.index('        internal fun attachTo(')] + '    }\n}\n')
ports = '''package dev.chungjungsoo.gptmobile.data.agent
class ProviderToolInvocation
class ProviderWireEvidence
internal class ToolRepeatAdmissionHistory { internal class Snapshot }
'''
(source / 'UnusedOwnershipDtoPorts.kt').write_text(ports)
receipt['ports'] = {'UnusedOwnershipDtoPorts.kt': {'sha256': digest(ports.encode()), 'purpose': 'Only nullable unused ownership DTO types; no dispatch/admission or capture function.'}}
cp = ':'.join(map(str, jars))
command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
receipt['compile_command'] = command
result = subprocess.run(command, capture_output=True, text=True, timeout=120)
(out / 'compile.log').write_text(result.stdout + result.stderr)
receipt['compile_exit'] = code = result.returncode
if code == 0:
    command = ['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.WebQueryRepeatAdmissionTest']
    receipt['test_command'] = command
    result = subprocess.run(command, capture_output=True, text=True, timeout=60)
    (out / 'junit.log').write_text(result.stdout + result.stderr)
    receipt['test_exit'] = code = result.returncode
    passed = re.search(r'OK \((\d+) tests\)', result.stdout)
    receipt['tests_executed'] = int(passed[1]) if passed else None
print(result.stdout + result.stderr)
for path, expected in receipt['whole_files'].items():
    if args.baseline_planner_ref and path.endswith('/ToolBatchPlan.kt'):
        continue
    if digest((root / path).read_bytes()) != expected:
        raise SystemExit('Source changed during qualification: ' + path)
for path, selected in receipt['declaration_slices'].items():
    if digest((root / path).read_bytes()) != selected['source_sha256']:
        raise SystemExit('Declaration changed during qualification: ' + path)
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(code)
