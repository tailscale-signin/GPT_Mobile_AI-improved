import hashlib
import json
from pathlib import Path
import subprocess
import argparse

parser = argparse.ArgumentParser()
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--deps', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
options = parser.parse_args()
root = options.repo
out = options.out
sources = out / 'sources'
sources.mkdir(parents=True, exist_ok=True)
main = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': 'Exact repeat history, repeat evidence, batch plan, dependency diagnostics, canonical grant hashing and tests; exact DTO/closure/envelope/control slices. Unused optional DTOs and null-file checkpoint use explicit ports; Android persistence and full AgentRunner excluded.', 'sources': [], 'ports': []}

def between(code, begin, end):
    first = code.index(begin)
    return code[first:code.index(end, first)]

def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

def write(path, transform=None, scope='Whole source'):
    original = (root / path).read_text()
    compiled = transform(original) if transform else original
    (sources / Path(path).name).write_text(compiled)
    receipt['sources'].append({'path': path, 'sha256': hashlib.sha256(original.encode()).hexdigest(), 'compiled_sha256': hashlib.sha256(compiled.encode()).hexdigest(), 'scope': scope})

for name in ['agent/ToolRepeatAdmissionHistory.kt', 'agent/ToolRepeatAdmissionEvidence.kt', 'agent/ToolBatchPlan.kt', 'agent/ToolDependencyDiagnostics.kt', 'permissions/ScopedToolGrant.kt']:
    write(main + name)
write(test + 'agent/ToolRepeatAdmissionHistoryTest.kt')
write(main + 'agent/AgentContracts.kt', lambda code: header('agent') + 'sealed interface ProviderEvent {\n' + between(code, '    data class ToolCall(', '    data class ToolResult(') + '}\n' + between(code, 'data class AgentToolResult(', 'enum class AgentRunStatus') + between(code, 'data class AgentToolExchange(', 'interface AgentProviderSession'), 'Exact ToolCall, result/content/media/validator and exchange DTOs')
write(main + 'agent/ToolBatchCheckpoint.kt', lambda code: header('agent') + between(code, 'data class ToolBatchRecoverySnapshot(', '/** Durable dispatch receipts.'), 'Exact recovery snapshot DTO only')
write(main + 'agent/IntelligentToolBatch.kt', lambda code: header('agent') + between(code, 'internal data class ToolBatchNode(', 'data class ToolBatchProgress') + code[code.index('internal fun dependencyClosedPlan('):], 'Exact scheduler node and dependency-closure function')
write(main + 'agent/ToolResultEnvelope.kt', lambda code: code[:code.index('    /** Prefer useful fields')] + '}\n', 'Exact envelope encoding and execution classification; unrelated content compaction excluded')
write(main + 'agent/ToolFailureMetadata.kt', lambda code: header('agent') + 'internal object ToolFailureMetadata {\n' + between(code, '    private val unavailableCode', '    private fun causes') + between(code, '    fun authorityCode(result:', '    /** Preserve a stronger') + between(code, '    fun normalize(', '    fun classify(') + between(code, '    fun retryable(', '    private fun text(') + code[code.index('    private fun text('):], 'Exact result authority checks, explicit-code normalization, retry eligibility and text projection; exception classification is a throwing unused port')

ports = {
    'AgentPorts.kt': header('agent') + '''
typealias ProviderToolInvocation = Unit
typealias ProviderWireEvidence = Unit
typealias ToolPayloadMetrics = Unit
typealias ToolBatchJobContext = Unit
class ToolInventoryPaginationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class GitHubSearchValidationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
internal fun classify(error: Throwable): String = error("Unqualified exception normalization entered")
class ToolBatchCheckpoint(file: java.io.File?, binding: String) {
    init { require(file == null) }
    suspend fun recoverySnapshot() = ToolBatchRecoverySnapshot(emptyList(), 0, emptySet(), emptySet(), 0, null, "NOT_CONFIGURED")
}
''',
    'PermissionPorts.kt': header('permissions') + 'typealias PersonalDataProvenance = Unit\n',
    'PrivacyPorts.kt': header('privacy') + 'object UnverifiedServiceTransport { const val CODE = "PRIVACY_SERVICE_UNVERIFIED" }\n'
}
for name, code in ports.items():
    (sources / name).write_text(code)
    receipt['ports'].append({'name': name, 'sha256': hashlib.sha256(code.encode()).hexdigest(), 'source': code})
jars = sorted(options.deps.glob('*.jar'))
classpath = ':'.join(map(str, jars))
command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(out / 'tests.jar')] + list(map(str, sorted(sources.glob('*.kt'))))
compiled = subprocess.run(command, text=True, capture_output=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if compiled.returncode:
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    raise SystemExit(compiled.returncode)
tested = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.ToolRepeatAdmissionHistoryTest'], text=True, capture_output=True)
(out / 'junit.log').write_text(tested.stdout + tested.stderr)
receipt['test_exit'] = tested.returncode
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(tested.stdout + tested.stderr)
raise SystemExit(tested.returncode)
