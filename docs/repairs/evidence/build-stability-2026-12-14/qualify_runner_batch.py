#!/usr/bin/env python3
"""Compile exact runner batch methods with pinned Kotlin/D8 and explicit host ports.

This is a source-bound comparison, not an Android APK qualification. Catalog
growth, finalization, durable checkpoint I/O, native GitHub policy, and physical
tool execution are fixture ports. Planning, schedulers, repeat history,
reconciliation, callback delivery and changed methods come from production.
"""
from pathlib import Path
import argparse
import hashlib
import importlib.util
import json
import subprocess
import zipfile

p = argparse.ArgumentParser()
p.add_argument('--repository', type=Path, required=True)
p.add_argument('--tools', type=Path, required=True)
p.add_argument('--output', type=Path, required=True)
p.add_argument('--baseline', type=Path)
a = p.parse_args()
root, out = a.repository, a.output
src = out / 'sources'
src.mkdir(parents=True, exist_ok=True)
for old in src.glob('*.kt'):
    old.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, slices, ports = {}, {}, {}

def digest(s):
    return hashlib.sha256(s.encode()).hexdigest()

def read(n):
    path = base + n + '.kt'
    s = (a.baseline if a.baseline and n == 'agent/AgentRunner' else root / path).read_text()
    hashes[path] = digest(s)
    return s

def add(n, transform=None):
    s = read(n)
    code = transform(s) if transform else s
    (src / (n.rsplit('/', 1)[-1] + '.kt')).write_text(code)
    if transform:
        slices[n] = digest(code)

def port(name, code):
    (src / name).write_text(code)
    ports[name] = digest(code)

def method(s, marker):
    start = s.index(marker)
    end = s.index('\n    }', start) + len('\n    }')
    return s[start:end] + '\n'

def signature(s, marker, body):
    start = s.index(marker)
    end = s.index(' {', start)
    return s[start:end] + ' {\n' + body + '\n    }\n'

for n in ['ToolBatchPlan', 'ToolRepeatAdmissionHistory', 'ToolRepeatAdmissionEvidence', 'ToolDependencyDiagnostics', 'IntelligentToolBatch', 'ToolReconciliationEvidence']:
    add('agent/' + n)
add('permissions/ScopedToolGrant')
add('agent/AgentContracts', lambda s: '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.*
sealed interface ProviderEvent {
''' + s[s.index('    data class ToolCall('):s.index('    data class ToolResult(')] +
    s[s.index('    data class Failed('):s.index('    data class Notice(')] +
    '    data object Completed : ProviderEvent\n}\n' +
    s[s.index('data class AgentToolWorkflowLink('):s.index('interface AgentProviderSession {')] +
    s[s.index('sealed interface AgentRunEvent {'):])
add('agent/ToolResultEnvelope', lambda s: s[:s.index('    fun encode(')] + '}\n')
add('agent/ToolContractIdentity', lambda s: '''package dev.chungjungsoo.gptmobile.data.agent
import kotlin.coroutines.*
''' + s[s.index('internal class ToolContractRound('):s.index('\n}', s.index('internal class ToolContractRound(')) + 2])
add('agent/ToolBatchCheckpoint', lambda s: '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
''' + s[s.index('@Serializable\ndata class ToolBatchJobContext'):s.index('/** Durable dispatch receipts.')])
add('agent/ToolFailureMetadata', lambda s: '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.*
''' + s[s.index('internal object ToolFailureMetadata {'):s.index('    fun normalize(')] + '''
    // Fixture envelope writer only; authority classification above is production.
    fun receipt(result: AgentToolResult, tool: String, diagnosticCode: String? = null, replaySafe: Boolean? = null) = result
}
''')

runner = read('agent/AgentRunner')
members = ''
for declaration in ['ToolRoundCompletion', 'PreparedToolCallBatch']:
    marker = '    private ' + ('class ' if declaration == 'PreparedToolCallBatch' else 'data class ') + declaration + '('
    if marker in runner:
        start = runner.index(marker)
        end = runner.index('\n    )', start) + len('\n    )')
        members += runner[start:end] + '\n'
for declaration in ['ToolCatalogUpdate', 'BatchCompletion']:
    marker = '    private data class ' + declaration
    start = runner.index(marker)
    members += runner[start:runner.index('\n', start)] + '\n'
for marker in [
    '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.processToolCalls(',
    '    private fun prepareToolCallBatch(',
    '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.executeAdmittedToolCallBatch(',
    '    private fun deferredBatchResults(',
    '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.completeTool(',
    '    private fun failureScope(',
    '    private suspend fun executeToolBatch(',
    '    private suspend fun executeLegacyToolBatch('
]:
    if marker in runner:
        members += method(runner, marker)
members += signature(runner, '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.admitDiscoveredTools(', '''
        check(discovered.isEmpty()) { "Catalog schema growth is outside this batch fixture" }
        return ToolCatalogUpdate(executableToolByName, exposedDefinitions)
''')
members += signature(runner, '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.finishBatch(', '''
        check(savedResultRecovery == null) { "Saved-page finalization is outside fixture" }
        val byId = producedResults.associateBy { it.callId }
        exchanges += AgentToolExchange(calls, calls.map { byId.getValue(it.callId) })
        return BatchCompletion(0L, previousDiscoveryRounds, wasFinalResponseRequested, producedResults.any { !it.isError }, null, null)
''')
members += signature(runner, '    private fun updateFailureCircuits(', '''
        check(advancedPartialReadIds.isEmpty()) { "Native partial-read circuits are outside fixture" }
        return emptySet()
''')
members += '''
    private fun deferredToolResults(calls: List<ProviderEvent.ToolCall>, hostSuppressedIds: Set<String>, perToolSuppressedIds: Set<String>, unavailableIds: Set<String>, availableCatalog: Map<String, AgentToolDefinition>, exchanges: List<AgentToolExchange>, pausedGitHubNames: Set<String>, catalogHash: String?, reusableReads: Map<String, AgentToolResult>, deliveredResultDigests: Map<String, String>): List<AgentToolResult> = calls.map {
        check(reusableReads.isEmpty() && deliveredResultDigests.isEmpty()) { "Native reusable reads outside fixture" }
        ToolResultEnvelope.error(it.callId, "NOT_DISPATCHED", "Fixture admission envelope")
    }
    private suspend fun executeBounded(call: ProviderEvent.ToolCall, tool: AgentTool?, contractRound: ToolContractRound): AgentToolResult =
        requireNotNull(tool).execute(call.callId, call.arguments)
    private fun replayableRead(call: ProviderEvent.ToolCall, tool: AgentTool?): Boolean = parallelBatchRead(call, tool)
    private fun replayPriorityCallIds(): Set<String> = error("Native replay priority outside fixture")
    companion object { private const val MAX_SAME_TOOL_CALLS_PER_RUN = 24 }
    internal fun fixture(input: BatchFixture): kotlinx.coroutines.flow.Flow<AgentRunEvent> = kotlinx.coroutines.flow.flow {
        val outcome = processToolCalls(
            input.calls, input.tools, input.tools, input.tools.values.map { it.definition }, input.roundDefinitions,
            input.restoring, input.exchanges, input.dynamicTools, { it }, 0L, 0L, input.used,
            input.history, mutableMapOf(), input.blocked, input.remaining, input.initialCount,
            input.restoredDispatched, input.restoredRetained, input.restoredCompleted,
            false, false, false, limits.maxToolCalls, 0, input.discoveryRounds, input.unknown,
            input.retainedUnknown, null, GitHubCiInvestigationRecovery(), GitHubInvestigationProgress(), 4096,
            emptySet(), emptyMap(), input.completeReceipts
        )
        input.outcome = outcome?.let { BatchOutcome(it.tools.keys, it.definitions.map { d -> d.name }, it.toolCallCount, it.executedAny, it.suppressedReadRounds) }
    }
'''
runner_code = '''package dev.chungjungsoo.gptmobile.data.agent
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
''' + runner[runner.index('data class AgentRunLimits('):runner.index('/**\n * Replay compaction')] + '''
class AgentRunner(
    private val limits: AgentRunLimits = AgentRunLimits(researchAcquisition = true),
    private val checkpoint: ToolBatchCheckpoint? = null,
    private val healthCatalog: ProgressiveToolCatalog? = null,
    private val onToolResult: (suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit)? = null,
    private val onToolResultCommitted: (suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit)? = null,
    private val savedPageRecoveryMemory: GitHubSavedPageRecoveryMemory? = null
) {
''' + members + '}\n'
(src / 'AgentRunner.kt').write_text(runner_code)
slices['agent/AgentRunner'] = digest(runner_code)

port('BatchPorts.kt', '''package dev.chungjungsoo.gptmobile.data.agent
import kotlin.coroutines.*
import kotlinx.serialization.json.*
class ProgressDeadlineOutcome
class ProviderToolInvocation
class ProviderWireEvidence
class ToolPayloadMetrics
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
class SavedPageReadingRecoveryNotice
data class AgentContractVersion(val major: Int = 1, val minor: Int = 0)
class CombinedExecutionContext
class TaskObjectiveLineage { fun attach(result: AgentToolResult): AgentToolResult = error("Lineage attribution outside fixture") }
class TaskObjectiveScope(val lineage: TaskObjectiveLineage): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<TaskObjectiveScope> }
class GitHubSavedPageRecoveryMemory { internal suspend fun flush(): Unit = error("Durable recovery memory outside fixture") }
class GitHubCiInvestigationRecovery { fun observe(exchange: AgentToolExchange) {} }
class GitHubInvestigationProgress { fun partialReadAdvances(exchange: AgentToolExchange): Set<String> = error("GitHub partial-read progress outside fixture") }
object GitHubIntegrationFinalization { enum class Reason { FIXTURE } }
object GitHubCiReadProgress { fun reused(call: ProviderEvent.ToolCall, exchanges: List<AgentToolExchange>, delivered: Map<String,String>): AgentToolResult? = error("Native CI read reuse outside fixture") }
object GitHubReplayRecovery {
    class State { fun record(calls: Collection<ProviderEvent.ToolCall>, results: Collection<AgentToolResult>? = null, live: Boolean = false): Unit = error("Native saved-read state outside fixture") }
    fun nextSavedRead(exchanges: List<AgentToolExchange>, tools: Collection<AgentToolDefinition>, resultTokens: Int = 512, state: State? = null, replayLimit: Int = 0, bytes: Int = 8192, priority: Set<String> = emptySet()): ProviderEvent.ToolCall? = error("Native saved-read planning outside fixture")
}
class ProgressiveToolCatalog {
    val onInvocation: (suspend (String, JsonObject, AgentToolResult) -> Unit)? = null
    val onExecution: (suspend (String, AgentToolResult) -> Unit)? = null
    internal fun recordObservation(name: String, result: AgentToolResult, observedAtEpochMillis: Long = System.currentTimeMillis(), arguments: JsonObject? = null): Unit = error("Health catalog outside fixture")
    companion object {
        const val NAME = "tool_catalog"
        fun isGitHubTool(definition: AgentToolDefinition): Boolean = definition.name.startsWith("github")
    }
}
class ToolBatchCheckpoint {
    val trace = mutableListOf<String>()
    val results = linkedMapOf<String, AgentToolResult>()
    suspend fun enqueue(calls: List<ProviderEvent.ToolCall>) { trace += "enqueue:" + calls.joinToString(",") { it.callId } }
    suspend fun complete(call: ProviderEvent.ToolCall, result: AgentToolResult) { trace += "complete:${call.callId}"; results[call.callId] = result }
    suspend fun execute(call: ProviderEvent.ToolCall, replayableRead: Boolean, dispatch: suspend () -> AgentToolResult): AgentToolResult {
        trace += "dispatch:${call.callId}"
        return dispatch().also { complete(call, it) }
    }
}
internal data class BatchOutcome(val tools: Set<String>, val definitions: List<String>, val count: Int, val executed: Boolean, val suppressed: Int)
internal class BatchFixture(
    val calls: List<ProviderEvent.ToolCall>,
    val tools: Map<String, AgentTool>,
    val roundDefinitions: List<AgentToolDefinition> = tools.values.map { it.definition },
    val restoring: Boolean = false,
    val exchanges: MutableList<AgentToolExchange> = mutableListOf(),
    val used: MutableMap<String,Int> = mutableMapOf(),
    val history: ToolRepeatAdmissionHistory = ToolRepeatAdmissionHistory.forLoop("fixture-run", null, 0),
    val blocked: MutableSet<String> = mutableSetOf(),
    val remaining: Int = 50,
    val initialCount: Int = 0,
    val restoredDispatched: Set<String> = emptySet(),
    val restoredRetained: Set<String> = emptySet(),
    val restoredCompleted: Map<String,AgentToolResult> = emptyMap(),
    val discoveryRounds: Int = 0,
    val unknown: MutableMap<String,JsonObject> = mutableMapOf(),
    val retainedUnknown: Boolean = false,
    val dynamicTools: () -> List<AgentTool> = { emptyList() },
    val completeReceipts: suspend (AgentToolExchange) -> Boolean = { false }
) { var outcome: BatchOutcome? = null }
''')
port('NativePolicyPorts.kt', '''package dev.chungjungsoo.gptmobile.data.agent.tool
import kotlinx.serialization.json.JsonObject
object GitHubOperationTool {
    fun operationName(name: String): String? { check(!name.startsWith("github")) { "Native operation policy outside fixture" }; return null }
    fun nativeArguments(name: String, arguments: JsonObject): JsonObject? { check(!name.startsWith("github")); return null }
    fun immutableRead(name: String, arguments: JsonObject): Boolean = error("Native immutable read policy outside fixture")
}
object GitHubDecisionTool { const val PENDING = "GITHUB_USER_DECISION_PENDING" }
''')
port('PermissionPorts.kt', '''package dev.chungjungsoo.gptmobile.data.permissions
import kotlinx.serialization.json.JsonObject
class PersonalDataProvenance
open class ToolAuthorizationRejected(val code: String): IllegalStateException()
object GitHubAuthorizationBoundary {
    fun isReplayableRead(name: String, arguments: JsonObject): Boolean { check(!name.startsWith("github")); return false }
}
''')
port('ResearchPorts.kt', '''package dev.chungjungsoo.gptmobile.data.research
object ResearchTimeouts { fun isAcademicRead(name: String): Boolean { check(!name.startsWith("deep_research")); return false } }
''')
port('ResearchDeliveryPorts.kt', '''package dev.chungjungsoo.gptmobile.data.research.delivery
class ResearchDeliveryReceipt
''')
port('ContextPorts.kt', '''package dev.chungjungsoo.gptmobile.data.context
class ExecutionRequestDetails
class DispatchPolicyChangedException(val fields: List<String>, val gatewaySelectionChange: String? = null): IllegalStateException()
''')
port('NetworkPorts.kt', '''package dev.chungjungsoo.gptmobile.data.network
class ProviderLimitDecision
class PrivateMetadataDenied: IllegalStateException()
''')
port('PrivacyPorts.kt', '''package dev.chungjungsoo.gptmobile.data.privacy
class UnverifiedServiceTransport: IllegalStateException() { companion object { const val CODE = "PRIVACY_TRANSPORT_UNVERIFIED" } }
''')
port('GitHubPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
object GitHubInventoryQuery { fun commitSha(value: JsonElement?): String? = error("Native commit parsing outside fixture") }
object GitHubSemanticSummary { fun data(value: JsonObject): JsonObject = error("Native summary outside fixture") }
object GitHubRepositoryStateStore { fun digest(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) } }
''')
port('DiagnosticPorts.kt', '''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(tag: String, message: String, level: String = "I") {} }
object IssueReportContext {
    fun identifierHash(kind: String, value: String): String? = java.security.MessageDigest.getInstance("SHA-256").digest((kind + ":" + value).encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
''')

tests = Path(__file__).with_name('RunnerBatchHostTest.kt').read_text()
port('RunnerBatchHostTest.kt', tests)
compiler = a.tools / 'kotlin-compiler-embeddable-2.4.20.jar'
compiler_cp = ':'.join(str(a.tools / n) for n in ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'annotations-23.0.0.jar'])
runtime = [a.tools / n for n in ['kotlin-stdlib-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']]
artifact = out / 'runner-batch.jar'
compile_cmd = ['java', '-Xmx768m', '-cp', compiler_cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', ':'.join(map(str, runtime)), '-Xplugin=' + str(a.tools / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-d', str(artifact)] + list(map(str, sorted(src.glob('*.kt'))))
compiled = subprocess.run(compile_cmd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(out / 'compile.log').write_text(compiled.stdout)
print(compiled.stdout[-14000:], flush=True)
if compiled.returncode:
    raise SystemExit(compiled.returncode)
ran = subprocess.run(['java', '-Xmx384m', '-cp', ':'.join(map(str, [artifact] + runtime)), 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.RunnerBatchHostTest'], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(out / 'junit.log').write_text(ran.stdout)
print(ran.stdout, flush=True)
if ran.returncode:
    raise SystemExit(ran.returncode)
dex = out / 'dex'
dex.mkdir(exist_ok=True)
d8_cmd = ['java', '-Xmx768m', '-cp', str(a.tools / 'builder-9.4.1.jar'), 'com.android.tools.r8.D8', '--debug', '--min-api', '31', '--output', str(dex)]
for dependency in runtime:
    d8_cmd += ['--classpath', str(dependency)]
d8_cmd += [str(artifact)]
converted = subprocess.run(d8_cmd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(out / 'd8.log').write_text(converted.stdout)
print(converted.stdout[-4000:], flush=True)
if converted.returncode:
    raise SystemExit(converted.returncode)
spec = importlib.util.spec_from_file_location('method_gate', root / 'scripts/check_chat_method_size.py')
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)
measurements = []
for file in dex.glob('*.dex'):
    rows, owners = gate.dex_methods(file.read_bytes(), file.name, all_methods=True)
    measurements.extend(rows)
runner_methods = sorted((m for m in measurements if m['class'].startswith(gate.AGENT_RUNNER)), key=lambda m: m['code_units'], reverse=True)
receipt = {
    'scope': __doc__, 'baseline_source': str(a.baseline) if a.baseline else None,
    'production_sources_sha256': hashes, 'extracted_source_sha256': slices,
    'fixture_ports_sha256': ports, 'test_exit': ran.returncode,
    'kotlin': '2.4.20', 'agp_builder': '9.4.1', 'd8': '9.4.24', 'min_api': 31,
    'runner_methods': runner_methods,
}
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(json.dumps({'runner_methods': runner_methods[:15]}, indent=2), flush=True)
