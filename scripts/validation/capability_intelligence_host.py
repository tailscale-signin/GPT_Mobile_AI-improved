#!/usr/bin/env python3
"""Exercise current schema admission, numeric catalog evidence and shared retry deadlines.

Whole policy owners and unchanged regression bodies run with source-exact DTO,
catalog-cost and request-parser declarations. Android logging is an explicit host
port; file-backed AtomicFile operations and transport fail fast. This receipt does
not qualify the full resolver, MCP session, provider request or Android persistence.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--transport-dependencies', type=Path, help='Also run the real metadata HTTP send budget with pinned Ktor MockEngine')
parser.add_argument('--baseline-retry', help='Run current tests against this committed retry owner')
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


manifest = {
    'scope': __doc__,
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'source_state': 'Working-tree hashes bind the executed owners; the revision identifies the base.',
    'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'test_cases': {},
    'baseline_retry_revision': args.baseline_retry,
    'runner_sha256': digest(Path(__file__).read_bytes()),
}


def read(path):
    if args.baseline_retry and path == base + 'github/GitHubRetryAllowance.kt':
        return subprocess.check_output(['git', 'show', args.baseline_retry + ':' + path], cwd=root, text=True)
    return (root / path).read_text()


def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'


def between(value, start, end):
    return value[value.index(start):value.index(end, value.index(start))]


def line(value, marker):
    rows = [row for row in value.splitlines() if marker in row]
    if len(rows) != 1:
        raise SystemExit('Declaration marker is not unique: ' + marker)
    return rows[0]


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


def port(name, code, purpose):
    (sources / name).write_text(code)
    manifest['ports'][name] = {'sha256': digest(code.encode()), 'purpose': purpose}


for name in ['agent/ToolCatalogDiagnostics', 'agent/ToolCatalogAcquisition',
             'agent/ToolSchemaBudgetObservation', 'agent/GitHubSchemaBudget',
             'agent/ToolMetadataBudget', 'agent/ToolCallBudgetCheckpoint',
             'agent/ReplayUtf8', 'agent/ReplayJsonBytes', 'agent/ToolPayloadMetrics',
             'github/GitHubRetryAllowance', 'github/GitHubOperationFamily',
             'context/ToolSchemaDocumentation', 'context/TextTokenEstimate', 'context/ContextCostBreakdown']:
    whole(base + name + '.kt')

path = base + 'agent/ToolCatalogAdmission.kt'
value = read(path)
code = header('agent') + 'import dev.chungjungsoo.gptmobile.data.github.GitHubLookupRoute\n'
code += between(value, 'internal class GitHubToolContextBudgetException(', '/** Use the resolver')
partial(path, code)

path = base + 'agent/AgentContracts.kt'
value = read(path)
code = header('agent') + 'sealed interface ProviderEvent {\n'
code += between(value, '    data class ToolCall(', '    data class ToolResult(')
code += between(value, '    data class Failed(', '    data class Notice(') + '\n}\n'
code += between(value, 'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus')
partial(path, code)
path = base + 'agent/AgentContractValidation.kt'
partial(path, header('agent') + block(read(path), 'data class AgentContractVersion('))
path = base + 'agent/AgentRunner.kt'
partial(path, header('agent') + between(read(path), 'data class AgentRunLimits(', '/**\n * Replay compaction'))
path = base + 'agent/RequiredToolReadiness.kt'
partial(path, header('agent') + 'import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n' +
        block(read(path), 'internal fun explicitlyRequiredToolNames('))

path = base + 'agent/ProgressiveToolCatalog.kt'
value = read(path)
partial(path, header('agent') + 'internal object ProgressiveToolCatalog {\n' +
        '\n'.join(line(value, marker) for marker in ['const val NAME =', 'internal fun schemaTokens(', 'internal fun isGitHubTool(']) + '\n}\n')
path = base + 'agent/UniversalToolRegistry.kt'
value = read(path)
partial(path, header('agent') + 'import dev.chungjungsoo.gptmobile.data.context.ContextBudgetService\n' +
        'import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore\ninternal object UniversalToolRegistry {\n' +
        line(value, 'private const val MAX_COSTS') + '\n' + between(value, '        private val costs =', '\n    }\n}') + '\n}\n')
path = base + 'context/ContextBudgetService.kt'
partial(path, header('context') + 'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\nimport kotlinx.coroutines.asContextElement\nobject ContextBudgetService {\n' +
        between(read(path), '    private val voiceSchemaCosts', '    /** Reserve authorized mandatory') + '\n}\n')
path = base + 'context/RequestAdmission.kt'
partial(path, header('context') + 'internal object RequestAdmission {\n' +
        block(read(path), '    internal fun maximumEstimatedPrompt(') + '\n' + block(read(path), '    fun estimateSafety(') + '\n}\n')

path = base + 'agent/tool/GitHubOperationTool.kt'
value = read(path)
partial(path, header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n' +
        line(value, 'val names = setOf(') + '\n' + line(value, 'fun operationName(') + '\n}\n')
path = base + 'github/GitHubLookupRoute.kt'
partial(path, header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n' +
        block(read(path), 'internal enum class GitHubLookupRoute'))
path = base + 'github/GitHubTaskContinuity.kt'
value = read(path)
partial(path, header('github') + 'internal object GitHubTaskContinuity {\n' +
        line(value, 'private val workspaceHeader') + '\n' + line(value, 'fun request(text:') + '\n}\n')
path = base + 'github/GitHubStatusRequest.kt'
value = read(path)
partial(path, header('github') + 'internal object GitHubStatusRequest {\n' +
        block(value, '    fun requiredOperations(') + '\n' + line(value, 'fun health(task:') + '\n' +
        block(value, '    fun matches(text:') + '\n' + between(value, '    private fun scopedInspection', '    fun isGreeting') + '\n}\n')
path = base + 'github/GitHubEvidenceBook.kt'
partial(path, header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n' +
        line(read(path), 'fun digest(value:') + '\n}\n')
path = base + 'research/ResearchEvidence.kt'
partial(path, header('research') + 'import java.security.MessageDigest\n' + line(read(path), 'fun researchHash(') + '\n')

port('AgentUnusedPorts.kt', header('agent') + '\n'.join('class ' + name for name in [
    'ProviderToolInvocation', 'ProviderWireEvidence', 'ToolRepeatAdmissionEvidence', 'ToolInventoryPaginationEvidence',
    'GitHubSearchValidationEvidence', 'CheckpointRestoreObjective', 'CombinedExecutionContext', 'TaskObjectiveLineage',
    'ProgressDeadlineOutcome']) + '''
internal object GitHubReplayRecovery {
 fun checkpointPage(call: ProviderEvent.ToolCall, result: AgentToolResult): ToolResultContent? = error("Replay recovery outside fixture")
 fun envelope(value: ToolResultContent): JsonObject? = error("Replay recovery outside fixture")
}
''', 'Unused DTO types; replay recovery fails fast and is not qualified.')
port('PermissionUnusedPort.kt', header('permissions') + 'class PersonalDataProvenance\n', 'Unused DTO type.')
port('NetworkUnusedPort.kt', header('network') + 'class ProviderLimitDecision\n', 'Unused DTO type.')
port('ContextUnusedPort.kt', header('context') + 'object ReplayAllowance { const val MINIMUM_TOOL_REPLAY = 256 }\n',
     'Replay target calculation is not exercised by these schema tests.')
port('GitHubBoundaryPorts.kt', header('github') + '''
internal object GitHubMcpRepositoryTool { fun isReadOnlyOperation(name: String): Boolean = error("Official MCP read lookup outside fixture") }
internal object GitHubRepositoryStateStore { fun digest(value: String): String = GitHubEvidenceBook.digest(value) }
''', 'Official MCP read lookup fails fast; schema cache digest delegates to exact production UTF8 digest.')
port('AppLogPort.kt', header('diagnostics') + '''
object AppLogRecorder {
 val enabled = kotlinx.coroutines.flow.MutableStateFlow(false)
 val privateSessionActive: Boolean get() = false
 fun setEnabled(value: Boolean) { enabled.value = value }
 fun record(tag: String, value: String, level: String = "I") {}
}
''', 'Host-only logging switch; production catalog window/receipt executes, Android logging and privacy lifecycle do not.')
port('AtomicFilePort.kt', '''package android.util
class AtomicFile(file: java.io.File) {
 fun openRead(): java.io.FileInputStream = error("Android file persistence outside fixture")
 fun startWrite(): java.io.FileOutputStream = error("Android file persistence outside fixture")
 fun finishWrite(stream: java.io.FileOutputStream): Unit = error("Android file persistence outside fixture")
 fun failWrite(stream: java.io.FileOutputStream): Unit = error("Android file persistence outside fixture")
 fun delete(): Unit = error("Android file persistence outside fixture")
}
''', 'Fails fast; these retry tests exercise only the real in-memory ledger with deterministic clocks.')

tests = ['agent/ToolCatalogConnectionHealthTest', 'agent/ToolCatalogDiagnosticsTest',
         'agent/ToolSchemaAdmissionObservationTest', 'agent/GitHubSchemaBudgetTest',
         'agent/GitHubSchemaBudgetWireTest', 'agent/ToolMetadataBudgetTest', 'github/GitHubRetryAllowanceTest']
if args.transport_dependencies:
    for name in ['agent/tool/McpDiscoveryRequestScope', 'network/WorkerRequestBudget', 'context/RequestDeadlineReceipt']:
        whole(base + name + '.kt')
    port('ToolBudgetScopePort.kt', header('agent') + '''
internal class ToolBudgetScope(val metadataBudget: ToolMetadataBudget): kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key: kotlin.coroutines.CoroutineContext.Key<ToolBudgetScope>
}
''', 'The real ToolBudgetScope/ToolExecutionBudget integration is separately compiled by tool_recovery_host; this metadata HTTP fixture passes the actual metadata owner explicitly.')
    tests += ['agent/tool/McpDiscoveryRequestBudgetTest']
for name in tests:
    path = testbase + name + '.kt'
    value = read(path)
    if 'RobolectricTestRunner' in value:
        code = '\n'.join(row for row in value.splitlines() if not row.startswith((
            'import org.junit.runner.RunWith', 'import org.robolectric.', '@RunWith(', '@Config('))) + '\n'
        partial(path, code)
    else:
        whole(path)
    manifest['test_cases'][path] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', value)

names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
         'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
         'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
         'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
         'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar']
allowed = {}
for artifact in ET.parse(root / 'gradle/verification-metadata.xml').getroot().iter():
    if artifact.tag.split('}')[-1] == 'artifact':
        allowed.setdefault(artifact.attrib['name'], set()).update(
            row.attrib['value'] for row in artifact if row.tag.split('}')[-1] == 'sha256')
jars = [args.dependencies / name for name in names]
if args.transport_dependencies:
    jars += sorted(args.transport_dependencies.glob('ktor-*-3.6.0.jar'))
    jars += sorted(args.transport_dependencies.glob('kotlinx-io-*.jar'))
    jars += [args.transport_dependencies / 'slf4j-api-2.0.19.jar']
manifest['dependency_sha256'] = {}
for jar in jars:
    checksum = digest(jar.read_bytes())
    if checksum not in allowed.get(jar.name, set()):
        raise SystemExit('Unverified dependency: ' + jar.name)
    manifest['dependency_sha256'][jar.name] = checksum
classpath = os.pathsep.join(map(str, jars))
command = ['java', '-Xmx640m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
           '-no-stdlib', '-no-reflect', '-jvm-target', '17',
           '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
           '-classpath', classpath, '-d', str(output / 'tests.jar')] + list(map(str, sources.glob('*.kt')))
compiled = subprocess.run(command, text=True, capture_output=True)
(output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
if compiled.returncode:
    print(compiled.stdout + compiled.stderr)
    raise SystemExit(compiled.returncode)
for path, expected in manifest['whole_files'].items():
    if digest(read(path).encode()) != expected:
        raise SystemExit('Source changed during verification: ' + path)
for path, expected in manifest['declaration_slices'].items():
    if digest(read(path).encode()) != expected['source_sha256']:
        raise SystemExit('Source changed during verification: ' + path)
classes = ['dev.chungjungsoo.gptmobile.data.' + name.replace('/', '.') for name in tests]
tested = subprocess.run(['java', '-Xmx256m', '-cp', str(output / 'tests.jar') + os.pathsep + classpath,
                         'org.junit.runner.JUnitCore'] + classes, text=True, capture_output=True)
(output / 'junit.log').write_text(tested.stdout + tested.stderr)
manifest['compile_exit'] = compiled.returncode
manifest['test_exit'] = tested.returncode
manifest['test_classes'] = classes
manifest['declared_test_count'] = sum(map(len, manifest['test_cases'].values()))
(output / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(tested.stdout + tested.stderr)
if not tested.returncode and f"OK ({manifest['declared_test_count']} tests)" not in tested.stdout:
    raise SystemExit('JUnit did not execute the declared regression count')
raise SystemExit(tested.returncode)
