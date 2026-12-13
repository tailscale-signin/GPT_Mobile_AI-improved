#!/usr/bin/env python3
"""Compile current workflow, durable repair, schema-cache and evidence-projection owners.

Uses whole changed policy owners with source-exact DTO and utility declarations.
Unused Android/provider type ports have no behavior. Full catalog, session,
authorization, provider and Android qualification remain separate required gates.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, required=True)
args = parser.parse_args()
root, output = args.repo.resolve(), args.out.resolve()
sources = output / 'sources'
sources.mkdir(parents=True, exist_ok=True)
for old in sources.glob('*.kt'):
    old.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'


def digest(value):
    return hashlib.sha256(value).hexdigest()


lock = json.loads((args.dependencies / 'pinned-sha256.json').read_text())
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
         'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
         'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
         'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
         'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar']
jars = [args.dependencies / name for name in names]
for path in jars:
    if not path.is_file() or digest(path.read_bytes()) != lock.get(path.name):
        raise SystemExit('Pinned dependency hash mismatch: ' + path.name)
classpath = os.pathsep.join(map(str, jars))
manifest = {
    'scope': __doc__,
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'source_state': 'Exact working-tree hashes bind executed owners; revision identifies the starting commit.',
    'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'test_cases': {},
    'dependencies': {path.name: digest(path.read_bytes()) for path in jars},
    'runner_sha256': digest(Path(__file__).read_bytes()),
}


def read(path):
    return (root / path).read_text()


def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'


def between(value, start, end):
    return value[value.index(start):value.index(end, value.index(start))]


def line(value, marker):
    matching = [row for row in value.splitlines() if marker in row]
    if len(matching) != 1:
        raise SystemExit('Declaration marker is not unique: ' + marker)
    return matching[0]


def block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*',
                    lambda match: ''.join('\n' if char == '\n' else ' ' for char in match[0]), value)
    start = value.index(marker)
    index, parens, brackets = start, 0, 0
    while index < len(value):
        char = masked[index]
        parens += (char == '(') - (char == ')')
        brackets += (char == '[') - (char == ']')
        if char == '{' and parens == 0 and brackets == 0:
            break
        index += 1
    end, depth = index + 1, 1
    while depth:
        depth += (masked[end] == '{') - (masked[end] == '}')
        end += 1
    return value[start:end]


def whole(path):
    value = read(path)
    (sources / Path(path).name).write_text(value)
    manifest['whole_files'][path] = digest(value.encode())


def partial(path, code):
    (sources / Path(path).name).write_text(code)
    manifest['declaration_slices'][path] = {
        'source_sha256': digest(read(path).encode()), 'compiled_sha256': digest(code.encode())}


for name in ['benchmark/BenchmarkPublicWorkflowPlan', 'benchmark/BenchmarkWorkflowContract',
             'agent/ToolSchemaProjectionCache', 'agent/GitHubActionSchema', 'agent/ToolContractFingerprint',
             'agent/CompiledToolContract', 'agent/ReplayUtf8', 'agent/ReplayJsonBytes',
             'agent/ToolPayloadMetrics', 'agent/ToolArgumentRepairState',
             'github/GitHubAcceptanceWork', 'github/GitHubCriterionBlocker', 'github/GitHubOperationFamily',
             'context/ToolSchemaDocumentation']:
    whole(base + name + '.kt')

path = base + 'agent/AgentContracts.kt'
value = read(path)
code = header('agent')
code += 'sealed interface ProviderEvent {\n' + between(value, '    data class ToolCall(', '    data class ToolResult(') + '\n}\n'
code += between(value, 'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus')
code += between(value, 'data class AgentToolExchange(', 'interface AgentProviderSession')
partial(path, code)

path = base + 'agent/AgentContractValidation.kt'
partial(path, header('agent') + block(read(path), 'data class AgentContractVersion('))

path = base + 'agent/PreparedTurn.kt'
value = read(path)
code = header('agent') + 'import java.util.Collections\ninternal object PreparedTurn {\n'
code += between(value, '        fun freezeDefinition(', '        fun freezeExchanges(')
code += between(value, '        private fun freezeObject(', '        private fun <T> frozenList(')
code += line(value, 'private fun <T> frozenList(') + '\n}\n'
partial(path, code)

path = base + 'agent/tool/GitHubOperationTool.kt'
value = read(path)
partial(path, header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n' +
        line(value, 'val names = setOf(') + '\n' + line(value, 'fun operationName(') + '\n}\n')

path = base + 'agent/tool/GitHubOperationArguments.kt'
partial(path, header('agent.tool') + 'internal object GitHubOperationArguments {\n' + block(read(path), '    fun exclusiveSavedViewAlternatives(') + '\n}\n')

path = base + 'agent/tool/RepositoryGraphTool.kt'
value = read(path)
partial(path, header('agent.tool') + 'internal object RepositoryGraphTool {\n' +
        between(value, '        val schema = Json.parseToJsonElement(', '\n\n        /** Run before current-ref refresh') + '\n}\n')

path = base + 'benchmark/BenchmarkBatchModels.kt'
partial(path, header('benchmark') + 'import java.security.MessageDigest\n' + line(read(path), 'internal fun benchmarkHash(') + '\n')

path = base + 'github/GitHubEvidenceBook.kt'
partial(path, header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n' + line(read(path), 'fun digest(value:') + '\n}\n')

ports = {
    'AgentUnusedPorts.kt': header('agent') + '\n'.join('class ' + name for name in [
        'ProviderToolInvocation', 'ProviderWireEvidence', 'ToolRepeatAdmissionEvidence',
        'ToolInventoryPaginationEvidence', 'GitHubSearchValidationEvidence']) + '\n',
    'PersonalDataUnusedPort.kt': header('permissions') + 'class PersonalDataProvenance\n',
}
for name, code in ports.items():
    (sources / name).write_text(code)
    manifest['ports'][name] = {'sha256': digest(code.encode()), 'purpose': 'Unused data types referenced by exact DTO declarations; no policy behavior.'}

testnames = ['benchmark/BenchmarkPublicWorkflowPlanTest', 'benchmark/BenchmarkWorkflowStateProjectionTest',
             'agent/ToolSchemaProjectionCacheTest', 'agent/GitHubDiagnosticActionSchemaTest', 'agent/ToolArgumentRepairStateTest',
             'github/GitHubAcceptanceStateProjectionTest']
for name in testnames:
    path = testbase + name + '.kt'
    whole(path)
    manifest['test_cases'][path] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', read(path))
classes = ['dev.chungjungsoo.gptmobile.data.' + name.replace('/', '.') for name in testnames]


def execute(label):
    destination = output / (label + '.jar')
    compiled = subprocess.run(['java', '-Xmx512m', '-cp', classpath,
                              'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                              '-jvm-target', '17', '-classpath', classpath,
                              '-Xplugin=' + str(jars[-1]), '-d', str(destination)] +
                             list(map(str, sorted(sources.glob('*.kt')))), capture_output=True, text=True, timeout=120)
    (output / (label + '-compile.log')).write_text(compiled.stdout + compiled.stderr)
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        raise SystemExit('Compilation failed: ' + label)
    tested = subprocess.run(['java', '-Xmx256m', '-cp', str(destination) + os.pathsep + classpath,
                             'org.junit.runner.JUnitCore'] + classes, capture_output=True, text=True, timeout=45)
    (output / (label + '-junit.log')).write_text(tested.stdout + tested.stderr)
    return tested


positive = execute('production')
print(positive.stdout + positive.stderr)
if positive.returncode:
    raise SystemExit('Production policy regression failed')
count = sum(map(len, manifest['test_cases'].values()))
if f'OK ({count} tests)' not in positive.stdout:
    raise SystemExit('JUnit did not execute the declared regression count')

mutant = sources / 'BenchmarkPublicWorkflowPlan.kt'
original = mutant.read_text()
needle = 'call.arguments["expected_head_sha"] == JsonPrimitive(sourceHead) &&'
if original.count(needle) != 1:
    raise SystemExit('Negative control no longer identifies the revision prerequisite')
mutant.write_text(original.replace(needle, 'true &&', 1))
negative = execute('missing-revision-pin')
mutant.write_text(original)
if (negative.returncode == 0 or 'unissuedPatchIdentityCannotCreateATestTransition' not in negative.stdout
        or f'Tests run: {count},  Failures: 1' not in negative.stdout):
    raise SystemExit('Expected negative-control rejection was not observed')
manifest['passed'] = count
manifest['skipped'] = 0
manifest['negative_control'] = {
    'change': 'Remove the exact source-head prerequisite before accepting a patch receipt',
    'expected_failed_case': 'unissuedPatchIdentityCannotCreateATestTransition',
    'failures': 1,
    'junit_exit': negative.returncode,
}
manifest['integration_not_executed'] = {
    base + name + '.kt': digest(read(base + name + '.kt').encode()) for name in [
        'agent/ProgressiveToolCatalog', 'agent/GitHubNextActionPolicy',
        'agent/GitHubRequirementToolFocus', 'agent/ToolArgumentRepairBudget', 'agent/ToolCatalogAdmission',
        'agent/AgentRunner', 'repository/ChatRepositoryImpl']
}
(output / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(f'{count} current-source policy tests passed; missing-revision-pin negative control failed as required.')
