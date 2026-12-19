#!/usr/bin/env python3
"""Compile exact round observer and tests, exact session/gate declarations, and cap statements.

Does not compile ChatRepositoryImpl, InvocationLedger, Android or native runtime.
Unused contract payload types are opaque ports; exercised event declarations remain exact.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--tools', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--negative', choices=['eager-start', 'single-generation'])
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
sources = args.out / 'sources'
sources.mkdir(exist_ok=True)
for old in sources.glob('*.kt'):
    old.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': __doc__, 'sources': [], 'ports': [], 'negative': args.negative}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def between(value, first, last):
    return value[value.index(first):value.index(last, value.index(first))]


def block(value, needle):
    start = value.index(needle)
    cursor = value.index('{', start) + 1
    depth = 1
    while depth:
        if value.startswith('//', cursor):
            cursor = value.index('\n', cursor)
        elif value.startswith('/*', cursor):
            cursor = value.index('*/', cursor + 2) + 2
        elif value.startswith('"""', cursor):
            cursor = value.index('"""', cursor + 3) + 3
        elif value[cursor] in ('"', "'"):
            quote = value[cursor]
            cursor += 1
            while value[cursor] != quote:
                cursor += 2 if value[cursor] == '\\' else 1
            cursor += 1
        else:
            depth += (value[cursor] == '{') - (value[cursor] == '}')
            cursor += 1
    return value[start:cursor] + '\n'


def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\n'


def write(path, transform=None, scope='Whole production/test source'):
    raw = (args.repo / path).read_bytes()
    original = raw.decode()
    compiled = transform(original) if transform else original
    if args.negative == 'eager-start' and path.endswith('ProviderRoundObservations.kt'):
        compiled = compiled.replace('    val delegate = this\n', '    val delegate = this\n    onStart()\n').replace('            onStart()\n', '')
    if args.negative == 'single-generation' and path.endswith('GitHubRecoveryReadSession.kt'):
        compiled = compiled.replace('started.compareAndSet(false, true)', 'true')
    (sources / Path(path).name).write_text(compiled)
    receipt['sources'].append({'path': path, 'source_sha256': digest(raw), 'compiled_sha256': digest(compiled.encode()), 'scope': scope})


def port(package, names):
    value = header(package) + '\n'.join('typealias ' + name + ' = Unit' for name in names) + '\n'
    name = package.replace('.', '_') + 'Ports.kt'
    (sources / name).write_text(value)
    receipt['ports'].append({'path': name, 'sha256': digest(value.encode()), 'scope': 'Opaque unused types; no payload instance is constructed'})


write(base + 'agent/ProviderRoundObservations.kt')
write(tests + 'agent/ProviderRoundObservationsTest.kt')
write(base + 'context/ExecutionRequestDetails.kt', lambda value: header('context') + next(line for line in value.splitlines() if line.startswith('enum class ToolExecutionMode')) + '\n', 'Exact tool-mode enum only')
write(base + 'agent/AgentContracts.kt', lambda value: header('agent') + 'import kotlinx.coroutines.flow.Flow\nimport kotlinx.serialization.json.JsonObject\n' + next(line for line in value.splitlines() if line.startswith('enum class ProviderUsagePhase')) + '\nsealed interface ProviderEvent {\n' + between(value, '    data class ToolCall(', '    data class ToolResult(') + next(line for line in value.splitlines() if 'data class Failed(' in line) + '\n' + between(value, '    data class Usage(', '    // GatewayProgressUpdate') + '    data object Completed : ProviderEvent\n}\n' + block(value, 'interface AgentProviderSession {'), 'Exact AgentProviderSession; exact ToolCall/Failed/Usage/RequestConfigured declarations; identical Completed; unrelated events excluded')
write(base + 'github/GitHubRecoveryReadSession.kt', lambda value: header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.*\nimport java.util.concurrent.atomic.AtomicBoolean\nimport kotlinx.coroutines.flow.*\ninternal object GitHubRecoveryReadSession {\n' + block(value, '        fun singleGeneration(') + '}\n', 'Exact whole singleGeneration declaration only; read-selection owner excluded')
write(base + 'repository/ChatRepositoryImpl.kt', lambda value: header('agent') + '''internal class ChildCapObservation(
    var configuredProviderOutputCap: Int? = 1000,
    var providerRequestedOutputCap: Int? = 256,
    var effectiveProviderOutputCap: Int? = null
) {
    fun observe(provider: ProviderEvent.RequestConfigured) {
''' + '\n'.join(line for line in value.splitlines() if line.strip().startswith(('configuredProviderOutputCap = provider.', 'providerRequestedOutputCap = provider.', 'effectiveProviderOutputCap = provider.'))) + '\n    }\n}\n', 'Exact three production child cap merge statements wrapped for isolated execution; enclosing repository not compiled')
port('agent', ['AgentToolDefinition', 'AgentToolExchange', 'ProviderToolInvocation', 'ProviderWireEvidence', 'ProgressDeadlineOutcome'])
port('network', ['ReasoningControlReceipt', 'ProviderResponseTiming', 'ProviderLimitDecision'])
port('dto.openai.response', ['GatewayGenerationTiming', 'GatewayDeliveryTiming'])
port('localruntime', ['LocalAdmissionReceipt'])

audit = '''package dev.chungjungsoo.gptmobile.data.agent
import dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryReadSession
import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class ProviderRoundPeerReviewTest {
    @Test fun deniedExtraCollectionDoesNotResetCountersOrEnterDelegate() = runBlocking {
        var actualCalls = 0
        var starts = 0
        var output = 0
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                actualCalls++
                emit(ProviderEvent.Usage(outputTokens = 13))
                emit(ProviderEvent.Completed)
            }
        }
        val observed = delegate.withRoundStartObservation { starts++; output = 0 }
        val limited = GitHubRecoveryReadSession.singleGeneration(observed)
        val first = limited.streamRound(emptyList(), emptyList())
        val second = limited.streamRound(emptyList(), emptyList())
        assertEquals(0, starts)
        first.collect { if (it is ProviderEvent.Usage) output += requireNotNull(it.outputTokens) }
        val blocked = second.toList()
        assertEquals(1, actualCalls)
        assertEquals(1, starts)
        assertEquals(13, output)
        assertEquals(1, blocked.size)
        assertTrue(blocked.single() is ProviderEvent.Failed)
        assertEquals("GITHUB_RECOVERY_PROFILE_LIMIT", (blocked.single() as ProviderEvent.Failed).errorCode)
    }
    @Test fun sparseSettingsPreserveTheExactSerializedOutputCap() {
        val state = ChildCapObservation()
        state.observe(ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 700, requestedOutputTokens = 300, effectiveOutputTokens = 256, serializedOutputTokens = 192))
        state.observe(ProviderEvent.RequestConfigured(toolExecutionMode = ToolExecutionMode.NONE))
        state.observe(ProviderEvent.RequestConfigured(actualRuntime = "LITERT_LM", actualAccelerator = "CPU"))
        assertEquals(700, state.configuredProviderOutputCap)
        assertEquals(300, state.providerRequestedOutputCap)
        assertEquals(192, state.effectiveProviderOutputCap)
    }
}
'''
(sources / 'ProviderRoundPeerReviewTest.kt').write_text(audit)
receipt['peer_fixture_sha256'] = digest(audit.encode())
jars = sorted(path for path in args.tools.glob('*.jar') if path.name not in ('ktlint.jar', 'kotlin-build-tools-api-2.4.20.jar', 'kotlin-daemon-embeddable-2.4.20.jar'))
cp = ':'.join(str(path.resolve()) for path in jars)
compile_cmd = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(args.out / 'tests.jar')] + list(map(str, sorted(sources.glob('*.kt'))))
compiled = subprocess.run(compile_cmd, capture_output=True, text=True)
(args.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_command'], receipt['compile_exit'] = compile_cmd, compiled.returncode
test_cmd = ['java', '-ea', '-Xmx256m', '-cp', str(args.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.ProviderRoundObservationsTest', 'dev.chungjungsoo.gptmobile.data.agent.ProviderRoundPeerReviewTest']
tested = subprocess.run(test_cmd, capture_output=True, text=True) if compiled.returncode == 0 else None
output = tested.stdout + tested.stderr if tested else compiled.stdout + compiled.stderr
(args.out / 'junit.log').write_text(output)
receipt.update({'test_command': test_cmd, 'test_exit': tested.returncode if tested else None, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=args.repo, text=True).strip(), 'harness_sha256': digest(Path(__file__).read_bytes()), 'dependencies': [{'artifact': path.name, 'sha256': digest(path.read_bytes())} for path in jars]})
(args.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(output)
raise SystemExit(compiled.returncode or (0 if args.negative and tested and tested.returncode else 1 if args.negative else tested.returncode))
