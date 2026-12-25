#!/usr/bin/env python3
"""Compile exact control/wrapper sources against named Android/transport test ports."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

repo, deps, out = map(Path, sys.argv[1:4])
negative = sys.argv[4] if len(sys.argv) > 4 else None
out.mkdir(parents=True, exist_ok=True)
main = repo / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile'
tests = repo / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile'
sources = [main / ('data/agent/' + name + '.kt') for name in (
    'IntelligenceEffort', 'IntelligenceRunControl', 'OutputLimitRecoverySession',
    'AnswerValidationSession', 'ContinuationTextProgress', 'LongResponsePolicy',
    'RequestedFinalOutput', 'RequestedNumericAnswer', 'RequestedFiniteAnswer',
    'ProviderUsageAccounting', 'LinearAnswerVerification')]
sources += [main / 'data/agent/provider/ToolRoundInstructions.kt', main / 'data/agent/tool/FiniteReasoning.kt', main / 'data/network/WorkerRequestBudget.kt', main / 'data/context/RequestDeadlineReceipt.kt']
sources += [tests / ('data/agent/' + name + '.kt') for name in ('IntelligenceRunControlTest', 'IntelligenceRunWrapperTest')]
sources += [tests / 'data/agent/provider/IntelligenceRunPromptTest.kt']

ports = r'''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
enum class ProviderUsagePhase { INITIAL, INTERIM, FINAL }
sealed interface ProviderEvent {
 data class TextDelta(val text: String, val lineage: OutputLineage = OutputLineage()): ProviderEvent
 data class ThinkingDelta(val text: String): ProviderEvent
 data class Failed(val message: String, val errorCode: String? = null, val transportComplete: Boolean = false, val progressDeadline: ProgressDeadline? = null, val failureDetails: JsonObject? = null): ProviderEvent
 data class Notice(val message: String, val persistent: Boolean = false): ProviderEvent
 data class ToolCall(val callId: String = "call"): ProviderEvent
 data class ToolResult(val call: ToolCall = ToolCall()): ProviderEvent
 data class RequestConfigured(val effectiveOutputTokens: Int? = null, val serializedOutputTokens: Int? = null, val providerOutputCeiling: Int? = null): ProviderEvent
 data class Usage(val inputTokens: Int? = null, val outputTokens: Int? = null, val totalTokens: Int? = null, val cumulative: Boolean = true, val finishReason: String? = null, val retryDurationMs: Long? = null, val retryAttempts: Int? = null, val actualRuntime: String? = null, val writerObservationKey: String? = null, val effectiveSettingsConfirmed: Boolean = false, val inputSource: String = "provider_reported", val outputSource: String = "provider_reported", val phase: ProviderUsagePhase = ProviderUsagePhase.FINAL, val reasoningTokens: Int? = null, val decodeTokensPerSecond: Double? = null, val advisoryRole: String? = null): ProviderEvent
 data object Completed: ProviderEvent
}
data class ProgressDeadline(val deadline: String)
class AgentToolDefinition
class AgentToolExchange
interface AgentProviderSession {
 val supportsIntelligenceRunControl: Boolean get() = false
 val handlesToolsInternally: Boolean get() = false
 val allowsControlJsonText: Boolean get() = false
 val hasPreparedSearchEvidence: Boolean get() = false
 val isSourceTranslation: Boolean get() = false
 fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent>
}
class CombinedExecutionContext
object CombinedWordCounter { fun count(value: String) = value.split(Regex("\\s+")).size }
object LongResponseContinuationContext { fun build(value: String, tokens: Int, repeated: Int) = value }
object ReplayUtf8 { fun byteCount(value: String) = value.toByteArray().size }
internal object OutputContinuationFailure {
 fun opening(error: Exception, trigger: ContinuationTrigger, saved: Int, count: Int, cap: Int?) = ProviderEvent.Failed(error.message.orEmpty())
 fun annotate(error: ProviderEvent.Failed, saved: Int, count: Int, cap: Int?) = error
}
object GatewayOutcomeRecovery { const val ERROR_CODE = "TOOL_OUTCOME_UNKNOWN"; fun requiresReconciliation(message: String, code: String?) = code == "TOOL_OUTCOME_UNKNOWN" }
class ToolRoundAdmission { val rejection: Exception? = null; fun admit(call: ProviderEvent.ToolCall) = true }
fun Flow<ProviderEvent>.stopAtUnknownGatewayOutcome() = this
fun Flow<ProviderEvent>.withAssistantTextMarkupGuard(validateSearchClaims: Boolean) = this
fun isRecoverableStreamFailure(message: String) = false
fun withoutToolStageInstructions(value: String) = Regex("(?s)<app_tool_stage>.*?</app_tool_stage>").replace(value, "").trim()
data class Task(val action: String)
data class CombinedAnswerPolicy(val requiredFormat: String? = null, val maximumWords: Int? = null, val minimumWords: Int? = null, val targetWords: Int? = null, val requestedItems: Int? = null, val singleExample: Boolean = false, val task: Task? = null) {
 companion object { fun from(value: String) = CombinedAnswerPolicy() }
 fun violations(value: String) = emptyList<String>()
}
object CombinedContentCoverage { fun sentences(value: String) = value.split(Regex("(?<=[.!?])\\s+")) }
object ToolArgumentValidator { fun errors(value: JsonObject, schema: JsonObject) = emptyList<String>() }
'''
files = {
 'Ports.kt': ports,
 'Diagnostics.kt': '''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(tag: String, message: String, level: String = "I") {} }
enum class OutputOrigin { UNKNOWN, RETAINED_CONTENT, MODEL_TEXT, APPLICATION_REPORT, SYSTEM_ERROR }
data class OutputLineage(val origin: OutputOrigin = OutputOrigin.UNKNOWN)
class OutputLineageAccumulator { var lineage = OutputLineage(); fun append(value: OutputLineage) { lineage = value } }
''',
 'Context.kt': '''package dev.chungjungsoo.gptmobile.data.context
object ContextBudgetService { fun estimate(value: String) = (value.length + 2) / 3 }
class ProfileReasoningPreference
''',
 'Research.kt': '''package dev.chungjungsoo.gptmobile.data.research
fun researchHash(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
''',
 'Tool.kt': '''package dev.chungjungsoo.gptmobile.data.agent.tool
fun isProviderOutputLimitFailure(value: String) = value.contains("output limit", true)
''',
 'Provider.kt': '''package dev.chungjungsoo.gptmobile.data.agent.provider
data class Role(val finalization: Boolean = false)
data class Combined(val role: Role = Role())
data class RequestConstraints(val requestRole: String? = null, val combined: Combined? = null)
object ProviderToolBatchPolicy { const val INSTRUCTIONS = "Existing tool instructions" }
''',
 'Material.kt': '''package dev.chungjungsoo.gptmobile.data.github
object GitHubRequestMaterial {
 data class Material(val lines: List<String>)
 fun project(value: String) = Material(value.lines())
 fun prose(value: String) = value
}
'''
}
for name, body in files.items():
    path = out / name
    path.write_text(body.rstrip() + '\n')

used = list(sources)
if negative:
    candidate = main / ('data/agent/' + ('IntelligenceRunControl.kt' if negative == 'ignore_owner' else 'OutputLimitRecoverySession.kt'))
    original = candidate.read_text()
    if negative == 'ignore_owner':
        old = 'expected.owner != owner ||'
        replacement = 'false ||'
    else:
        old = 'if (activeControlOwner && control != null) {'
        replacement = 'if (false && activeControlOwner && control != null) {'
    assert original.count(old) == 1
    copied = out / candidate.name
    copied.write_text(original.replace(old, replacement, 1))
    used[used.index(candidate)] = copied

jars = sorted(deps.glob('*.jar'))
classpath = ':'.join(map(str, jars))
classes = out / 'classes'
classes.mkdir(exist_ok=True)
command = ['java', '-Xmx768m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', classpath, '-d', str(classes), *map(str, used), *map(str, [out / name for name in files])]
compile_result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(out / 'compile.log').write_text(compile_result.stdout.rstrip() + '\n')
print('compile', compile_result.returncode)
if compile_result.returncode:
    print(compile_result.stdout[-16000:])
    sys.exit(compile_result.returncode)
test_command = ['java', '-Xmx512m', '-cp', str(classes) + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunControlTest', 'dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunWrapperTest', 'dev.chungjungsoo.gptmobile.data.agent.provider.IntelligenceRunPromptTest']
result = subprocess.run(test_command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(out / 'tests.log').write_text(result.stdout.rstrip() + '\n')
receipt = {'source_sha256': {str(path.relative_to(repo)): hashlib.sha256(path.read_bytes()).hexdigest() for path in sources}, 'dependency_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in jars}, 'port_sha256': {name: hashlib.sha256((out / name).read_bytes()).hexdigest() for name in files}, 'compiler_returncode': compile_result.returncode, 'test_returncode': result.returncode, 'stdout_verbatim': result.stdout, 'negative_control': negative, 'scope': 'Exact production control, output wrapper, answer wrapper, continuation text/usage and requested-output checks with controlled provider, semantic-policy, transport, diagnostics and Android ports.', 'excluded': ['Full AgentRunner and coordinator integration', 'Room/SecretVault transactions', 'Android/Compose/DEX build and device tests', 'Real provider/transport and semantic policy classification', 'GitHub, Research, Combined, Gateway and strict-format active controls']}
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(result.stdout)
sys.exit(result.returncode)
