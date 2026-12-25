"""Exercise the exact AgentRunner round catch with production heap admission/classification.

This does not compile the whole runner, coordinator, checkpoint store or provider transport.
The flow owner below supplies controlled preparation/invocation edges around the exact catch.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument('--tools', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--baseline', help='Use this committed AgentRunner catch against the same cases')
args = parser.parse_args()
root = next(p for p in Path(__file__).resolve().parents if (p / 'AGENTS.md').is_file())
args.output.mkdir(parents=True, exist_ok=True)
src = args.output / 'sources'
src.mkdir(exist_ok=True)
for path in src.glob('*.kt'):
    path.unlink()
identities = []
ports = []
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'


def sha(value):
    return hashlib.sha256(value).hexdigest()


def retain(path, transform=None, name=None):
    raw = subprocess.check_output(['git', 'show', args.baseline + ':' + path], cwd=root) if args.baseline and path == base + 'agent/AgentRunner.kt' else (root / path).read_bytes()
    compiled = transform(raw.decode()) if transform else raw.decode()
    (src / (name or Path(path).name)).write_text(compiled)
    identities.append({'path': path, 'source_sha256': sha(raw), 'compiled_sha256': sha(compiled.encode()), 'scope': 'Exact source slice' if transform else 'Whole production source'})


def port(name, body):
    (src / name).write_text(body)
    ports.append({'name': name, 'sha256': sha(body.encode())})


for name in ['JavaHeapWorkGate', 'IntelligencePreparationMemory', 'DiagnosticExportMemory', 'IntelligenceMemoryPressure', 'BackgroundPreparationSignal']:
    retain(base + 'diagnostics/' + name + '.kt')
for name in ['ErrorClassification', 'ProviderContractFailure', 'OutputProtocolFailure']:
    retain(base + 'network/error/' + name + '.kt')
retain(base + 'network/NetworkFailureKind.kt')
retain(base + 'agent/ToolReplayDeliveryScope.kt')
retain(base + 'github/GitHubFailurePolicy.kt')
retain(base + 'network/error/CircuitBreaker.kt', lambda s: s[:s.index('/**\n * Thread-safe Circuit Breaker')])
retain(base + 'agent/LocalMemoryWait.kt', lambda s: 'package dev.chungjungsoo.gptmobile.data.agent\nimport dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred\n' + s[s.index('internal fun memoryDeferred('):s.index('/** Stream existing message values.')])
retain(base + 'context/RequestAuthorizationGuard.kt', lambda s: 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.*\n' + s[s.index('internal class RequestAuthorizationGuard('):s.index('internal fun AgentProviderSession')])
retain(base + 'agent/GatewayOutcomeRecovery.kt', lambda s: 'package dev.chungjungsoo.gptmobile.data.agent\ninternal object GatewayOutcomeRecovery {\n' + s[s.index('    const val ERROR_CODE'):s.index('    class UnreconciledTask')] + s[s.index('    fun requiresReconciliation('):s.index('    /** Read persisted task identity')] + '}\n')
retain(base + 'agent/ToolResultEnvelope.kt', lambda s: 'package dev.chungjungsoo.gptmobile.data.agent\ninternal object ToolResultEnvelope {\n' + next(l for l in s.splitlines() if l.strip().startswith('val unknownOutcomeCodes')) + '\n}\n')


def failure_classification(s):
    imports = '\n'.join(line for line in s.splitlines() if line.startswith('package ') or line.startswith('import '))
    return imports + '\ninternal object ToolFailureMetadata {\n' + s[s.index('    private val unavailableCode'):s.index('    /** Only structured local control')] + s[s.index('    fun classify(error: Throwable)'):s.index('    fun receipt(')] + '}\n'


retain(base + 'agent/ToolFailureMetadata.kt', failure_classification)


def round_boundary(s):
    start = s.index('        }.flowOn(replayDelivery).catch { error ->')
    end = s.index('        }.transformWhile { event ->', start)
    catch = s[start + len('        }'):end] + '        }'
    # The Android fatal-error branch is unchanged. Only this JVM fixture targets
    # JDK 21, whose ThreadDeath API is deprecated; keep that host-only warning scoped.
    return '''@file:Suppress("DEPRECATION")
package dev.chungjungsoo.gptmobile.data.agent
import dev.chungjungsoo.gptmobile.data.diagnostics.*
import dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

// Controlled owner surrounding the unmodified production flow catch below.
internal class RoundBoundary(private val hasUnknownOutcome: Boolean = false) {
    private var invocationStage = "planning"
    private var invocationStarted = false
    private var providerPayloadObserved = false
    private var batchRejection: String? = null
    private var batchRejected = false
    private var parserObservedCalls = 0
    private var failureTransportComplete = false
    private var failure: String? = null
    private var toolDefinitionsRejected = false
    private var failureCode: String? = null
    private var taskOutcome: String? = null
    private var failureDetails: JsonObject? = null
    private val replayDelivery = ToolReplayDeliveryScope()
    val events = mutableListOf<ProviderEvent>()
    var requests = 0
        private set
    suspend fun collect(prepare: suspend () -> Unit = {}, provider: suspend FlowCollector<ProviderEvent>.() -> Unit) {
        flow {
            prepare()
            invocationStage = "model_invocation"
            invocationStarted = true
            requests++
            provider()
        }''' + catch + '''.collect { event ->
            if (event is ProviderEvent.TextDelta) providerPayloadObserved = true
            events += event
        }
        failure?.let { events += ProviderEvent.Failed(it, errorCode = failureCode, taskOutcome = taskOutcome, transportComplete = failureTransportComplete, failureDetails = failureDetails) }
    }
}
'''


retain(base + 'agent/AgentRunner.kt', round_boundary, 'RoundBoundary.kt')
port('AgentPorts.kt', '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.JsonObject
sealed interface ProviderEvent {
 data class TextDelta(val text: String): ProviderEvent
 data class Failed(val message: String, val errorCode: String? = null, val taskOutcome: String? = null, val transportComplete: Boolean = false, val failureDetails: JsonObject? = null): ProviderEvent
}
class RequiredToolReadinessFailure(val errorCode: String): Exception()
class ToolDefinitionsRejectedException(message: String): Exception(message)
class ToolBatchOversizeException(val threshold: String, val observedValue: Int?): Exception()
class ProviderRecoveryFailure(val code: String): Exception() { fun event(): ProviderEvent.Failed = error("Provider recovery outside fixture") }
object AgentFailureEvidence {
 fun exception(error: Throwable, partialOutput: Boolean): ProviderEvent.Failed? {
  check(error !is ProviderRecoveryFailure && error !is dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict)
  return null
 }
}
''')
port('ContextPorts.kt', '''package dev.chungjungsoo.gptmobile.data.context
class CapturedProviderAuthority
class DispatchPolicyChangedException(val fields: List<String>): IllegalStateException() { fun recoveryMessage(): String = error("Authority change outside fixture") }
class GitHubProfileSelectionRejected(val errorCode: String): Exception()
''')
port('GithubPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
class GatewayAdmissionException(val reason: Reason): Exception() { enum class Reason { BLOCKED } }
class GitHubCooldownActive(val errorCode: String, val delayMillis: Long): Exception()
object GitHubReadRetry { fun transientStatus(status: Int): Boolean = error("GitHub retry outside fixture") }
''')
port('NetworkPorts.kt', '''package dev.chungjungsoo.gptmobile.data.network
class ConnectionHealth
class RequestByteLimitException: Exception()
object RequestByteBudget { const val CODE = "REQUEST_BYTE_LIMIT" }
class FreeAttachmentsRejected: Exception()
class QueueHttpRejection(val rejection: Rejection): Exception() { class Rejection { fun message(): String = error("Queue rejection outside fixture") } }
class QueueTerminalFailure(val remoteTerminal: Boolean?, val quota: Boolean): Exception()
class LocalServiceUnavailableException(val retryAfterMillis: Long, val health: ConnectionHealth, val probeAttempts: Int): Exception()
class PrivateMetadataDenied: Exception()
fun Throwable.isLocalPrivacyPolicyRejection(): Boolean {
 check(this !is PrivateMetadataDenied && this !is dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport)
 return false
}
''')
port('GatewayPorts.kt', '''package dev.chungjungsoo.gptmobile.data.network.gateway
class GatewayReservationFailure: Exception()
''')
port('WorkspacePorts.kt', '''package dev.chungjungsoo.gptmobile.data.workspace
class WorkspaceEvidenceConflict: Exception() {
 fun event(): dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed = error("Workspace conflict outside fixture")
}
''')
port('PrivacyPorts.kt', '''package dev.chungjungsoo.gptmobile.data.privacy
class UnverifiedServiceTransport: Exception() { companion object { const val CODE = "PRIVACY_TRANSPORT_UNVERIFIED" } }
''')
port('PermissionPorts.kt', '''package dev.chungjungsoo.gptmobile.data.permissions
open class ToolAuthorizationRejected(val code: String): Exception()
''')
port('LocalRuntimePorts.kt', '''package dev.chungjungsoo.gptmobile.data.localruntime
class GgufInitializationTimeoutException: Exception()
''')
port('AndroidPorts.kt', '''package android.database.sqlite
open class SQLiteException: RuntimeException()
''')
port('DiagnosticPorts.kt', '''package dev.chungjungsoo.gptmobile.data.diagnostics
import kotlinx.serialization.json.JsonObject
object IssueReportIncidentCapsule {
 enum class ExceptionCaptureSite { AGENT_ROUND_CATCH }
 fun exceptionFields(error: Throwable, site: ExceptionCaptureSite): Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()
}
''')
port('PlanningMemoryBoundaryHostTest.kt', '''@file:Suppress("DEPRECATION")
package dev.chungjungsoo.gptmobile.data.agent
import dev.chungjungsoo.gptmobile.data.context.*
import dev.chungjungsoo.gptmobile.data.diagnostics.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PlanningMemoryBoundaryHostTest {
    @Test fun actualReplayHeapRefusalEscapesBeforeProviderEntryWithoutLeakingReservation() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        val boundary = RoundBoundary()
        val authority = CapturedProviderAuthority()
        JavaHeapWorkGate.observeSystemHeadroom(0)
        try {
            val failure = runCatching {
                withContext(RequestAuthorizationGuard("accepted", authority) {}) {
                    boundary.collect(prepare = { JavaHeapWorkGate.run("tool_replay") { error("Zero headroom admitted") } }) { error("Provider entered before preparation") }
                }
            }.exceptionOrNull()
            assertTrue(failure is JavaHeapWorkDeferred)
            val paused = failure as JavaHeapWorkDeferred
            assertEquals("tool_replay", paused.operation)
            assertEquals(0L, paused.observedHeadroomBytes)
            assertTrue(paused.requiredHeadroomBytes > 0)
            assertTrue(paused.estimatedAllocationBytes > 0)
            assertSame(authority, paused.authority)
            assertEquals(0, boundary.requests)
            assertTrue(boundary.events.isEmpty())
            assertEquals(before, JavaHeapWorkGate.reservedBytes)
        } finally {
            JavaHeapWorkGate.observeSystemHeadroom(Long.MAX_VALUE)
        }
    }

    @Test fun wrappedMemoryCausePreservesOriginalExceptionForTheWaitOwner() = runBlocking {
        val paused = JavaHeapWorkDeferred(operation = "tool_replay")
        val wrapped = IOException("Preparation wrapper", paused)
        val boundary = RoundBoundary()
        val actual = runCatching { boundary.collect(prepare = { throw wrapped }) { error("Unsent provider") } }.exceptionOrNull()
        assertSame(wrapped, actual)
        assertSame(paused, memoryDeferred(requireNotNull(actual)))
        assertEquals(0, boundary.requests)
        assertTrue(boundary.events.isEmpty())
    }

    @Test fun admittedPreparationReleasesCapacityAndInvokesExactlyOnce() = runBlocking {
        val before = JavaHeapWorkGate.reservedBytes
        val boundary = RoundBoundary()
        JavaHeapWorkGate.observeSystemHeadroom(Long.MAX_VALUE)
        boundary.collect(prepare = { JavaHeapWorkGate.run("tool_replay", 1024 * 1024, 1024 * 1024) { assertTrue(JavaHeapWorkGate.reservedBytes > before) } }) {
            emit(ProviderEvent.TextDelta("Ready"))
        }
        assertEquals(1, boundary.requests)
        assertEquals(listOf(ProviderEvent.TextDelta("Ready")), boundary.events)
        assertEquals(before, JavaHeapWorkGate.reservedBytes)
    }

    @Test fun postInvocationMemoryFailureRetainsPartialOutputAndForbidsReplay() = runBlocking {
        for (wrapped in listOf(false, true)) {
            val boundary = RoundBoundary()
            boundary.collect {
                emit(ProviderEvent.TextDelta("Retained partial answer"))
                val paused = JavaHeapWorkDeferred(operation = "response_processing")
                throw if (wrapped) IOException("Provider response wrapper", paused) else paused
            }
            assertEquals(1, boundary.requests)
            assertEquals(ProviderEvent.TextDelta("Retained partial answer"), boundary.events.first())
            val failed = boundary.events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("PROVIDER_INVOCATION_FAILED", failed.errorCode)
            assertEquals(JsonPrimitive("model_invocation"), failed.failureDetails?.get("failed_stage"))
            assertEquals(JsonPrimitive(false), failed.failureDetails?.get("request_replay_allowed"))
            assertEquals(JsonPrimitive(false), failed.failureDetails?.get("logical_continuation_allowed"))
            assertEquals(JsonPrimitive(false), failed.failureDetails?.get("retryable"))
            assertFalse(failed.failureDetails?.containsKey("dispatched") == true)
        }
    }

    @Test fun aMemoryCauseCannotEraseAnUncertainGatewayOutcomeAfterInvocation() = runBlocking {
        val boundary = RoundBoundary(hasUnknownOutcome = true)
        boundary.collect {
            emit(ProviderEvent.TextDelta("Retained observation"))
            throw IOException("GATEWAY_OUTCOME_UNKNOWN", JavaHeapWorkDeferred(operation = "response_processing"))
        }
        assertEquals(1, boundary.requests)
        assertEquals(ProviderEvent.TextDelta("Retained observation"), boundary.events.first())
        val failure = boundary.events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(GatewayOutcomeRecovery.ERROR_CODE, failure.errorCode)
        assertEquals(JsonPrimitive("gateway_dispatch"), failure.failureDetails?.get("failed_stage"))
        assertFalse(failure.failureDetails?.containsKey("dispatched") == true)
    }

    @Test fun ordinaryPreparationFailureDoesNotBecomeAResourceWait() = runBlocking {
        val boundary = RoundBoundary()
        boundary.collect(prepare = { throw IOException("Local preparation failed") }) { error("Unsent provider") }
        assertEquals(0, boundary.requests)
        val failed = boundary.events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("APP_ERROR", failed.errorCode)
        assertEquals(JsonPrimitive(false), failed.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(false), failed.failureDetails?.get("request_replay_allowed"))
    }

    @Test fun cancellationAndFatalErrorsRetainTheirOuterOwnership() = runBlocking {
        for (expected in listOf(CancellationException("Cancelled"), OutOfMemoryError("Synthetic fatal"), ThreadDeath())) {
            val boundary = RoundBoundary()
            val actual = runCatching { boundary.collect(prepare = { throw expected }) { error("Unsent provider") } }.exceptionOrNull()
            assertSame(expected, actual)
            assertEquals(0, boundary.requests)
            assertTrue(boundary.events.isEmpty())
        }
    }
}
''')

jars = sorted(args.tools.glob('*.jar'))
metadata = ET.parse(root / 'gradle/verification-metadata.xml')
ns = {'m': 'https://schema.gradle.org/dependency-verification'}
dependencies = []
for jar in jars:
    digest = sha(jar.read_bytes())
    allowed = {n.attrib['value'] for artifact in metadata.findall('.//m:artifact', ns) if artifact.attrib.get('name') == jar.name for n in artifact.findall('m:sha256', ns)}
    if digest not in allowed:
        raise SystemExit('Unverified dependency: ' + jar.name)
    dependencies.append({'name': jar.name, 'sha256': digest})
classpath = ':'.join(map(str, jars))
compiled = subprocess.run(['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(args.output / 'tests.jar'), *map(str, src.glob('*.kt'))], capture_output=True, text=True)
(args.output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
print(compiled.stdout + compiled.stderr, end='')
compiled.check_returncode()
tested = subprocess.run(['java', '-Xmx256m', '-cp', str(args.output / 'tests.jar') + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.PlanningMemoryBoundaryHostTest'], capture_output=True, text=True)
(args.output / 'junit.log').write_text(tested.stdout + tested.stderr)
print(tested.stdout + tested.stderr, end='')
(args.output / 'receipt.json').write_text(json.dumps({'schema': 'gptmobile.planning-memory-boundary-host.v1', 'baseline_revision': args.baseline, 'harness_sha256': sha(Path(__file__).read_bytes()), 'sources': identities, 'ports': ports, 'dependencies': dependencies, 'compile_exit': compiled.returncode, 'test_exit': tested.returncode, 'scope': 'Exact unmodified collectRound catch; complete production JavaHeapWorkGate/reservations, resource policy, network/error classifier, and exact memory-cause helper. Controlled flow before/after invocation; typed backend rejection adapters and incident sink are ports. Full AgentRunner tests, durable coordinator scheduling, Android provider/native execution remain unqualified by this fixture.'}, indent=2) + '\n')
raise SystemExit(tested.returncode)
