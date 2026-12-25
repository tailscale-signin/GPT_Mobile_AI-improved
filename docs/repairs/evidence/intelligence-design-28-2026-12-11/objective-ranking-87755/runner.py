"""Run the whole current ObjectiveToolRanking owner and its five JUnit regressions.

Exact AgentContracts and AgentContractVersion declaration slices are retained.
Unused provenance types have empty type ports; ranking behavior is never ported.
This is a scoped JVM test, not an Android, provider, catalog or release gate.
"""
from pathlib import Path
from datetime import datetime, timezone
import argparse
import hashlib
import json
import os
import re
import subprocess
import time


def sha(value):
    return hashlib.sha256(value).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--revision', required=True)
args = parser.parse_args()
root, out, deps = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()


def git(*arguments):
    return subprocess.check_output(['git', *arguments], cwd=root).decode().strip()


def hashes():
    paths = subprocess.check_output(['git', 'ls-files', '-z'], cwd=root).split(b'\0')
    return {os.fsdecode(path): sha((root / os.fsdecode(path)).read_bytes()) for path in sorted(paths) if path}


revision, status = git('rev-parse', 'HEAD'), git('status', '--porcelain=v1')
if revision != args.revision or status:
    raise SystemExit('Expected frozen clean revision; no compilation executed')
out.mkdir(parents=True, exist_ok=False)
sources = out / 'sources'
sources.mkdir()
before = hashes()
start, clock = datetime.now(timezone.utc).isoformat(), time.monotonic()
runner = Path(__file__).resolve()
runner_sha = sha(runner.read_bytes())
pins_path = deps / 'pinned-sha256.json'
pins = json.loads(pins_path.read_text())
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
         'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
         'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
         'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
         'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar']
jars = [deps / name for name in names]
observed_dependencies = {path.name: sha(path.read_bytes()) for path in jars}
if any(pins.get(name) != observed_dependencies[name] for name in names):
    raise SystemExit('Pinned dependency hash mismatch; no compilation executed')
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ObjectiveToolRankingTest.kt'
whole, slices, ports = {}, {}, {}


def whole_file(path):
    raw = (root / path).read_bytes()
    (sources / Path(path).name).write_bytes(raw)
    whole[path] = sha(raw)


def selected(path, selections, prefix):
    raw = (root / path).read_bytes()
    text = raw.decode()
    code, entries = prefix, []
    for start_marker, end_marker, before_text, after_text in selections:
        start_index = text.index(start_marker)
        end_index = text.index(end_marker, start_index)
        body = text[start_index:end_index]
        code += before_text + body + after_text
        entries.append({'start_marker': start_marker, 'end_marker': end_marker,
                        'declaration_sha256': sha(body.encode())})
    (sources / Path(path).name).write_text(code)
    slices[path] = {'source_sha256': sha(raw), 'compiled_sha256': sha(code.encode()), 'declarations': entries}


for name in ('ObjectiveToolRanking.kt', 'ToolPayloadMetrics.kt', 'ReplayUtf8.kt', 'ReplayJsonBytes.kt'):
    whole_file(base + name)
whole_file(test)
header = 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n'
selected(base + 'AgentContracts.kt', [
    ('    data class ToolCall(', '    data class ToolResult(', 'sealed interface ProviderEvent {\n', '\n}\n'),
    ('data class AgentToolWorkflowLink(', 'enum class AgentRunStatus', '', '\n'),
    ('data class AgentToolExchange(', 'interface AgentProviderSession', '', '\n'),
], header)
selected(base + 'AgentContractValidation.kt', [
    ('data class AgentContractVersion(', '/** Shared by direct, budgeted, delegated and provider-owned tool boundaries. */', '', '\n'),
], header)
port_sources = {
    'UnusedAgentProvenanceTypes.kt': header + '\n'.join('class ' + name for name in (
        'ProviderToolInvocation', 'ProviderWireEvidence', 'ToolRepeatAdmissionEvidence',
        'ToolInventoryPaginationEvidence', 'GitHubSearchValidationEvidence')) + '\n',
    'UnusedPersonalProvenanceType.kt': 'package dev.chungjungsoo.gptmobile.data.permissions\nclass PersonalDataProvenance\n',
}
for name, code in port_sources.items():
    (sources / name).write_text(code)
    ports[name] = {'sha256': sha(code.encode()), 'purpose': 'Unused optional DTO types, no ranking or execution behavior.'}
test_cases = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', (root / test).read_text())
cp = os.pathsep.join(map(str, jars))
commands = []


def execute(label):
    artifact = out / (label + '.jar')
    compile_command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                       '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                       '-Xplugin=' + str(jars[-1]), '-d', str(artifact)] + list(map(str, sorted(sources.glob('*.kt'))))
    compile_result = subprocess.run(compile_command, cwd=root, capture_output=True, timeout=120)
    compile_log = out / (label + '-compile.log')
    compile_log.write_bytes(compile_result.stdout + compile_result.stderr)
    commands.append({'label': label + '-compile', 'command': compile_command, 'exit_code': compile_result.returncode,
                     'log': str(compile_log), 'log_sha256': sha(compile_log.read_bytes())})
    if compile_result.returncode:
        return {'compile_exit': compile_result.returncode, 'test_exit': None, 'stdout': ''}
    test_command = ['java', '-Xmx256m', '-cp', str(artifact) + os.pathsep + cp,
                    'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.ObjectiveToolRankingTest']
    result = subprocess.run(test_command, cwd=root, capture_output=True, timeout=45)
    log = out / (label + '-junit.log')
    log.write_bytes(result.stdout + result.stderr)
    commands.append({'label': label + '-junit', 'command': test_command, 'exit_code': result.returncode,
                     'log': str(log), 'log_sha256': sha(log.read_bytes())})
    print(label + ': ' + (result.stdout + result.stderr).decode(), flush=True)
    return {'compile_exit': 0, 'test_exit': result.returncode, 'stdout': result.stdout.decode(),
            'artifact_sha256': sha(artifact.read_bytes())}


positive = execute('current-production')
negative = None
old_revision = 'bdd97e5c2'
owner = sources / 'ObjectiveToolRanking.kt'
current_owner = owner.read_bytes()
if positive['test_exit'] == 0 and f'OK ({len(test_cases)} tests)' in positive['stdout']:
    original = subprocess.check_output(['git', 'show', old_revision + ':' + base + 'ObjectiveToolRanking.kt'], cwd=root)
    try:
        owner.write_bytes(original)
        negative = execute('prior-owner-negative-control')
        negative['owner_source_revision'] = git('rev-parse', old_revision)
        negative['owner_source_sha256'] = sha(original)
        negative['expected_failed_cases'] = [
            'contradictoryOrOrphanReceiptsAcrossExchangesDoNotDeprioritizeLookups',
            'malformedActionDoesNotSatisfyDefaultPrerequisiteSelection']
    finally:
        owner.write_bytes(current_owner)
after = hashes()
ending, ending_status = git('rev-parse', 'HEAD'), git('status', '--porcelain=v1')
changed = sorted(path for path in set(before) | set(after) if before.get(path) != after.get(path))
negative_expected = (negative is not None and negative['compile_exit'] == 0 and negative['test_exit'] != 0
                     and f'Tests run: {len(test_cases)},  Failures: 2' in negative['stdout']
                     and all(name in negative['stdout'] for name in negative['expected_failed_cases']))
passed = (positive['test_exit'] == 0 and f'OK ({len(test_cases)} tests)' in positive['stdout']
          and negative_expected and not changed and ending == revision and ending_status == status == ''
          and sha(runner.read_bytes()) == runner_sha)
record = {
    'schema': 'objective-ranking.scoped-jvm.v1', 'scope': __doc__,
    'source_revision': revision, 'ending_source_revision': ending,
    'starting_status': status, 'ending_status': ending_status,
    'started_utc': start, 'elapsed_seconds': round(time.monotonic() - clock, 3),
    'runner': {'path': str(runner), 'sha256': runner_sha},
    'extraction_reference': {'path': 'scripts/validation/runtime_action_projection_host.py',
                             'sha256': before['scripts/validation/runtime_action_projection_host.py'],
                             'use': 'Reuses source-exact DTO selection method and hash-pinned compiler dependencies; original runner was not executed.'},
    'whole_files': whole, 'declaration_slices': slices, 'ports': ports,
    'dependencies': observed_dependencies,
    'dependency_lock': {'path': str(pins_path), 'sha256': sha(pins_path.read_bytes())},
    'java_version': subprocess.run(['java', '-version'], capture_output=True, text=True).stderr.strip(),
    'commands': commands, 'test_cases': test_cases,
    'production': positive, 'negative_control': negative,
    'negative_control_expected_failure_observed': negative_expected,
    'passed': len(test_cases) if positive['test_exit'] == 0 else 0, 'skipped': 0,
    'source_sha256_before': before, 'source_sha256_after': after, 'changed_inputs': changed,
    'outcome': 'PASSED' if passed else 'FAILED',
    'not_executed': ['Full Android app compilation', 'ProgressiveToolCatalog integration', 'Live provider', 'Device qualification', 'Release qualification'],
}
receipt = out / 'receipt.json'
with receipt.open('x') as stream:
    json.dump(record, stream, indent=2)
    stream.write('\n')
print(json.dumps({'outcome': record['outcome'], 'passed': record['passed'], 'skipped': 0,
                  'negative_control_expected': negative_expected, 'changed_inputs': changed,
                  'tracked_files': len(before), 'receipt': str(receipt)}), flush=True)
raise SystemExit(0 if passed else 1)
