#!/usr/bin/env python3
"""Run whole MCP catalogue owners against the pinned SDK and Ktor MockEngine.

Compiles the complete manager, modern/legacy transports, discovery ownership,
metadata allowances, readiness snapshots, health ordering and connection health.
Android privacy lifecycle, logging, persistence, interactions and unused execution
services are explicit host ports. This is not Android, TLS, device or UI validation.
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
    'source_state': 'Working-tree hashes bind executed owners; revision identifies the base only.',
    'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'test_cases': {},
    'runner_sha256': digest(Path(__file__).read_bytes()),
}


def read(path):
    return (root / path).read_text()


def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'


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


def line(value, marker):
    rows = [row for row in value.splitlines() if marker in row]
    if len(rows) != 1:
        raise SystemExit('Declaration marker is not unique: ' + marker)
    return rows[0]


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


for name in [
    'agent/tool/McpClientManager', 'agent/tool/ModernMcpTransport',
    'agent/tool/LegacyMcpDeclarations', 'agent/tool/McpDiscoveryRequestScope',
    'agent/tool/McpDiscoveryContext', 'agent/tool/McpCatalogueAvailability',
    'agent/tool/McpHealthObservationOrder', 'agent/tool/McpReadRecovery',
    'agent/tool/McpConnectivityLease', 'agent/tool/McpInitializationRejection',
    'agent/tool/McpLocalValidation', 'agent/tool/McpQuotaPolicy',
    'agent/tool/McpDiscoveryOAuthRefresh', 'agent/tool/McpStreamDeadline',
    'agent/ToolCatalogAcquisition', 'agent/ToolMetadataBudget',
    'agent/ToolCallBudgetCheckpoint', 'permissions/ScopedToolGrant',
    'readiness/ReadinessSnapshotStore', 'readiness/ReadinessCacheObservation',
    'readiness/ReadinessInvalidation', 'network/WorkerRequestBudget',
    'context/RequestDeadlineReceipt', 'context/RouteCapabilityCache',
    'network/LocalServiceHealth', 'network/LocalReachabilityProbes',
    'network/LocalConnectionPreflight', 'network/LocalServiceCooldownObservation',
    'network/LocalPrivacyPolicyRejection', 'network/MetadataResponseObservation',
    'research/academic/ResearchConnectivityGate',
]:
    whole(base + name + '.kt')

path = base + 'model/ModelDelegationSettings.kt'
partial(path, header('model') + block(read(path), 'enum class EndpointLocality') + '\n' +
        block(read(path), 'fun endpointLocality('))
path = base + 'network/LocalEndpointConnectionPolicy.kt'
partial(path, header('network') + 'import kotlin.coroutines.*\nimport kotlinx.coroutines.ThreadContextElement\n' +
        block(read(path), 'internal class LocalMetadataReadAttempt('))
path = base + 'github/GitHubEvidenceBook.kt'
partial(path, header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n' +
        line(read(path), 'fun digest(value:') + '\n}\n')
whole(base + 'agent/ReplayUtf8.kt')
path = base + 'research/ResearchEvidence.kt'
partial(path, header('research') + 'import java.security.MessageDigest\n' + line(read(path), 'fun researchHash(') + '\n')

port('ToolScopePort.kt', header('agent') + '''
internal class ToolBudgetScope(val metadataBudget: ToolMetadataBudget): kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key: kotlin.coroutines.CoroutineContext.Key<ToolBudgetScope>
}
internal class ToolRunContext(val runId: String): kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key: kotlin.coroutines.CoroutineContext.Key<ToolRunContext>
}
internal object CompiledToolContracts {
 fun compile(schema: JsonObject): Unit = error("Tool execution contract outside catalogue fixture")
}
internal object ToolArgumentValidator {
 fun errors(arguments: JsonObject, schema: JsonObject): List<String> = error("Tool execution outside catalogue fixture")
}
internal object ToolFailureMetadata {
 fun classify(error: Throwable): String = error("Generic tool failure projection outside catalogue fixture")
}
''', 'Metadata owner and checkpoint are real; enclosing execution scope is a type port. Tool execution contracts fail fast.')

port('McpUnusedPorts.kt', header('agent.tool') + '''
import io.modelcontextprotocol.kotlin.sdk.types.*
class McpMediaStore { fun materialize(value: CallToolResult): CallToolResult = error("Media persistence outside fixture") }
class McpInteractions {
 fun request(server: String, request: ElicitRequest, runId: String? = null): ElicitResult = error("User interaction outside fixture")
}
class McpCatalogStore {
 suspend fun load(uid: String, identity: String, now: Long): List<Tool>? = error("Android catalogue persistence outside fixture")
 suspend fun save(uid: String, identity: String, tools: List<Tool>, now: Long, stillCurrent: () -> Boolean): Unit = error("Android catalogue persistence outside fixture")
 suspend fun invalidate(uid: String): Unit = error("Android catalogue persistence outside fixture")
}
class ProfileToolRegistry { suspend fun invalidateSource(value: String): Unit = error("Android registry persistence outside fixture") }
internal suspend fun <T> inventoryMetadata(block: suspend () -> T): T? = block()
internal fun schemaError(schema: JsonObject, value: JsonElement, depth: Int = 0): String? = error("Execution schema outside fixture")
''', 'Nullable persistence/media/registry/interactions remain absent; all supplied service methods fail fast. No execution path is qualified.')

port('PrivacyBoundaryPorts.kt', header('privacy') + '''
class UnverifiedServiceTransport: IllegalStateException("Host privacy denial")
object PrivacyModeStore { fun requireUnprotectedTransport() {} }
class ConversationPrivacyContext(val chatId: Int?, val enabled: Boolean): kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key: kotlin.coroutines.CoroutineContext.Key<ConversationPrivacyContext> {
  fun capture(): ConversationPrivacyContext? = null
 }
}
''', 'Only ordinary allowed host discovery is modeled. Android privacy lifecycle, policy denial and UI context capture are not qualified.')

port('NetworkBoundaryPorts.kt', header('network') + '''
class NetworkClient { operator fun invoke(): io.ktor.client.HttpClient = error("DI network factory outside fixture") }
class PrivateMetadataDenied: IllegalStateException("Host metadata denial")
''', 'Tests inject real Ktor MockEngine client directly; production Android DI factory and private metadata policy are outside scope.')

port('DiagnosticsBoundaryPorts.kt', header('diagnostics') + '''
object AppLogRecorder {
 fun record(tag: String, value: String, level: String = "I", reportCode: String? = null, reportError: Throwable? = null, reportFields: JsonObject? = null) {}
 fun recordEvent(tag: String, eventName: String, fields: Map<String, Any?>, level: String = "I") {}
}
internal fun diagnosticMessageForStorage(value: String): String = value
internal object McpReportDiagnostics {
 fun fields(connectionUid: String?, failurePhase: String, failureCategory: String, connectionState: String? = null,
 readinessState: String? = null, connectionHealth: String? = null, observedAgeMs: Long? = null): JsonObject = JsonObject(emptyMap())
}
''', 'Logging is discarded, not exported. This fixture does not qualify diagnostics projection, redaction or Android recording.')

port('SecurityBoundaryPort.kt', header('security') + '''
object DiagnosticRedactor { fun redact(value: String): String = value }
''', 'No diagnostic text leaves the process; production redaction is separately covered and not modeled here.')
port('PermissionsBoundaryPort.kt', header('permissions') + '''
class ToolTrustStore { fun observeCatalog(uid: String, fingerprint: String): Boolean = error("Trust persistence outside fixture") }
''', 'Trust repository is absent in the tested manager; actual deterministic ScopedToolGrant hashing is compiled.')
port('GitHubBoundaryPort.kt', header('github') + '''
internal object GitHubRepositoryStateStore { fun digest(value: String): String = GitHubEvidenceBook.digest(value) }
''', 'Inventory version digest delegates to source-exact UTF8 digest; GitHub state persistence is not qualified.')
port('WorkspaceBoundaryPort.kt', header('workspace') + '''
import dev.chungjungsoo.gptmobile.data.agent.tool.McpConnectionConfig
data class WorkspaceRecord(val id: String, val payload: String)
@kotlinx.serialization.Serializable
data class RemoteTaskHandle(val identity: String, val task: JsonObject, val answered: Set<String>, val cancellationRequested: Boolean)
class RemoteTaskStore {
 suspend fun save(config: McpConnectionConfig, task: JsonObject, callId: String?, answered: Set<String> = emptySet(), cancellationRequested: Boolean = false): WorkspaceRecord = error("Remote task persistence outside fixture")
 suspend fun latest(id: String): WorkspaceRecord? = error("Remote task persistence outside fixture")
 companion object { fun identity(config: McpConnectionConfig): String = error("Remote task identity outside fixture") }
}
internal object WorkspaceRepository { fun digest(value: String): String = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(value) }
''', 'Remote tasks are absent; methods fail fast. Workspace digest delegates to exact deterministic SHA-256 routine.')
port('StatisticsBoundaryPort.kt', header('telemetry.tool') + '''
enum class ToolOutcome { UNKNOWN, SUCCESS, FAILURE, CANCELED }
class ToolStatisticsRepository {
 fun observeHealth(uid: String, status: String, source: String, now: Long): Unit = error("Statistics persistence outside fixture")
 suspend fun attempt(invocation: String, attempt: String, outcome: ToolOutcome): Unit = error("Statistics persistence outside fixture")
}
class ToolStatisticsContext(val repository: ToolStatisticsRepository, val invocationId: String): kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key: kotlin.coroutines.CoroutineContext.Key<ToolStatisticsContext>
}
''', 'Optional statistics repository is absent and unused methods fail fast.')
port('MemoryBoundaryPort.kt', header('memory') + '''
internal object MemoryTrimPolicy { fun readinessEvictionReason(value: Int): String? = error("Android trim signal outside fixture") }
''', 'No Android memory trim signal is injected by these catalogue ownership cases.')
port('DiBoundaryPort.kt', 'package dev.chungjungsoo.gptmobile.di\nannotation class ReadinessScope\n', 'DI annotation shape only.')
port('BuildConfigBoundaryPort.kt', 'package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val VERSION_NAME = "host-fixture" }\n',
     'Client version presentation field only; no backend compatibility claim is derived from the host version.')

tests = ['agent/tool/McpCatalogueDeadlineTest', 'agent/tool/LegacyMcpDiscoveryOwnerTest',
         'agent/tool/McpSdkMetadataOwnerTest']
for name in tests:
    path = testbase + name + '.kt'
    whole(path)
    manifest['test_cases'][path] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', read(path))

names = [
    'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
    'kotlin-reflect-2.4.10.jar', 'kotlin-script-runtime-2.4.20.jar',
    'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
    'kotlinx-coroutines-slf4j-1.11.0.jar',
    'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
    'kotlinx-serialization-json-io-jvm-1.11.0.jar', 'kotlinx-io-core-jvm-0.9.1.jar',
    'kotlinx-io-bytestring-jvm-0.9.1.jar', 'kotlinx-datetime-jvm-0.8.0-0.6.x-compat.jar',
    'kotlin-sdk-client-jvm-0.15.0.jar', 'kotlin-sdk-core-jvm-0.15.0.jar',
    'kotlinx-collections-immutable-jvm-0.5.1.jar', 'slf4j-api-2.0.19.jar',
    'kotlin-logging-jvm-8.0.4.jar',
    'annotations-23.0.0.jar', 'javax.inject-1.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
    'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar',
]
jars = [args.dependencies / name for name in names] + sorted(args.dependencies.glob('ktor-*-3.6.0.jar'))
allowed = {}
for artifact in ET.parse(root / 'gradle/verification-metadata.xml').getroot().iter():
    if artifact.tag.split('}')[-1] == 'artifact':
        allowed.setdefault(artifact.attrib['name'], set()).update(
            row.attrib['value'] for row in artifact if row.tag.split('}')[-1] == 'sha256')
manifest['dependency_sha256'] = {}
for jar in jars:
    checksum = digest(jar.read_bytes())
    if checksum not in allowed.get(jar.name, set()):
        raise SystemExit('Unverified dependency: ' + jar.name)
    manifest['dependency_sha256'][jar.name] = checksum
classpath = os.pathsep.join(map(str, jars))
command = ['java', '-Xmx768m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
           '-no-stdlib', '-no-reflect', '-jvm-target', '17',
           '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
           '-classpath', classpath, '-d', str(output / 'tests.jar')] + list(map(str, sources.glob('*.kt')))
compiled = subprocess.run(command, text=True, capture_output=True)
(output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest['compile_exit'] = compiled.returncode
manifest['test_exit'] = None
(output / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
if compiled.returncode:
    print(compiled.stdout + compiled.stderr)
    raise SystemExit(compiled.returncode)
classes = ['dev.chungjungsoo.gptmobile.data.' + name.replace('/', '.') for name in tests]
tested = subprocess.run(['java', '-Xmx384m', '-cp', str(output / 'tests.jar') + os.pathsep + classpath,
                         'org.junit.runner.JUnitCore'] + classes, text=True, capture_output=True)
(output / 'junit.log').write_text(tested.stdout + tested.stderr)
for path, expected in manifest['whole_files'].items():
    if digest(read(path).encode()) != expected:
        raise SystemExit('Source changed during verification: ' + path)
for path, expected in manifest['declaration_slices'].items():
    if digest(read(path).encode()) != expected['source_sha256']:
        raise SystemExit('Source changed during verification: ' + path)
manifest['test_exit'] = tested.returncode
manifest['test_classes'] = classes
manifest['declared_test_count'] = sum(map(len, manifest['test_cases'].values()))
(output / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(tested.stdout + tested.stderr)
if not tested.returncode and f"OK ({manifest['declared_test_count']} tests)" not in tested.stdout:
    raise SystemExit('JUnit did not execute the declared regression count')
raise SystemExit(tested.returncode)
