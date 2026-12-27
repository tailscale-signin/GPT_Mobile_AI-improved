#!/usr/bin/env python3
"""Execute final-output, bounded reasoning, original failure and repair contracts on the JVM.

Changed pure owners are compiled whole. Source-exact declarations isolate schema validation,
accepted-ledger consistency, benchmark cutoffs and tool batch rejection from unused
Android/provider boundaries. Native exception mapping is outside this fixture.
The real active-control scope and inherited physical request budget are compiled; their
provider integration and semantic-policy classification retain separate integration tests.
This does not qualify Android persistence, full session orchestration, provider behavior or
the canonical suite manifest builders; those retain their separate integration tests.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from gateway_remaining_jvm import PINS


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--runtime-repo', type=Path)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    runtime = (args.runtime_repo or root).resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    pins = PINS
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    receipt = {'scope': __doc__, 'whole_files': [], 'declaration_slices': [], 'ports': {}, 'dependencies': pins, 'commands': [], 'test_cases': {},
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_state': 'Working-tree source hashes identify the executed implementation.', 'runner_sha256': digest(Path(__file__).read_bytes())}

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'].append({'path': path, 'source_sha256': digest(raw)})
        if path.endswith('Test.kt'):
            receipt['test_cases'][Path(path).stem] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', raw.decode())

    def declaration(path, start, end=None, owner=root):
        raw = (owner / base / path).read_bytes()
        body = raw.decode()
        first = body.index(start)
        selected = body[first:body.index(end, first)] if end else body[first:]
        receipt['declaration_slices'].append({'root': str(owner), 'path': base + path, 'source_sha256': digest(raw),
                                              'start': start, 'end': end, 'compiled_sha256': digest(selected.encode())})
        return selected

    whole_owners = [
        'agent/RequestedFinalOutput.kt', 'agent/RequestedFiniteAnswer.kt', 'agent/RequestedNumericAnswer.kt', 'agent/LinearAnswerVerification.kt', 'agent/AnswerValidationSession.kt',
        'agent/BoundedTaskReasoning.kt', 'agent/StructuredTaskVerification.kt', 'benchmark/BenchmarkStructuredVerificationReceipt.kt',
        'agent/tool/FiniteReasoning.kt', 'agent/CompiledToolContract.kt', 'agent/ProviderUsageAccounting.kt', 'agent/ReplayJsonBytes.kt',
        'agent/AnswerOnlySynthesisScope.kt', 'agent/IntelligenceRunControl.kt', 'agent/IntelligenceEffort.kt', 'context/ProfileReasoningPreference.kt',
        'agent/ResponseDetail.kt', 'network/NetworkFailureKind.kt',
        'model/AnswerDataset.kt', 'model/VisualSpecV2.kt', 'model/VisualNumericalValidation.kt', 'model/AnswerVisualCompletion.kt', 'model/NumericalClaimCheck.kt',
        'network/WorkerRequestBudget.kt', 'context/RequestDeadlineReceipt.kt',
        'network/ProviderReportedCharge.kt', 'network/ProviderServingRouteEvidence.kt', 'network/ProviderRequestIdentity.kt',
        'github/GitHubFinalOutput.kt', 'github/GitHubRequestMaterial.kt', 'github/GitHubTaskContractJournal.kt', 'workspace/WorkspaceEvidenceConflict.kt', 'benchmark/BenchmarkAnswerContract.kt', 'benchmark/BenchmarkRainConcepts.kt',
        'benchmark/BenchmarkValidation.kt', 'benchmark/BenchmarkToolAssessment.kt', 'benchmark/BenchmarkFinalRepair.kt',
        'benchmark/IntelligenceBenchmark.kt', 'benchmark/BenchmarkIntelligenceFixtures.kt', 'benchmark/BenchmarkScorePopulation.kt',
        'agent/SafetyCriticalIntent.kt', 'agent/AnswerBlockRepair.kt', 'agent/ChartIntelligence.kt',
        'agent/ReviewedAnswerRevision.kt', 'agent/ToolProgressTracker.kt', 'conversation/ConversationSubject.kt',
        'model/AnswerDatasetProjection.kt', 'model/AdaptiveAnswerLayout.kt', 'model/DeclarativeDiagram.kt',
        'model/TimelinePanels.kt', 'model/UiDemoIntent.kt', 'model/UiDemoProjection.kt', 'model/UiDemoSpec.kt',
        'model/VisualFenceAdapter.kt', 'benchmark/BenchmarkMultilingualDiagnostic.kt'
    ]
    for path in whole_owners:
        whole(base + path)
    tests = ['agent/RequestedFinalOutputTest.kt', 'agent/RequestedFiniteAnswerTest.kt', 'github/GitHubFinalOutputTest.kt', 'github/GitHubTaskContractJournalTest.kt', 'benchmark/BenchmarkDecemberDesignTest.kt', 'benchmark/BenchmarkScorePopulationTest.kt', 'benchmark/BenchmarkFailureEvidenceTest.kt', 'benchmark/BenchmarkStructuredVerificationTest.kt', 'network/ProviderReportedChargeTest.kt']
    for path in tests:
        whole(testbase + path)
    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.*\nimport kotlinx.serialization.json.*\n'
    declarations = {
        'BenchmarkOutputCutoff.kt': header('benchmark') + declaration('benchmark/BenchmarkOutputBudget.kt', 'internal const val BENCHMARK_OUTPUT_BUDGET_EXHAUSTED', 'internal const val BENCHMARK_VISIBLE_READINESS') + declaration('benchmark/BenchmarkAcceptanceTargets.kt', 'private val benchmarkOutputCutoffReasons', 'internal data class BenchmarkAcceptanceBudgetEvidence'),
        'ToolBatchOversizeException.kt': header('agent') + declaration('agent/ToolRoundAdmission.kt', 'internal class ToolBatchOversizeException(', '/** Shared streaming-parser'),
        'BenchmarkCase.kt': header('benchmark') + declaration('benchmark/BenchmarkRunner.kt', '@kotlinx.serialization.Serializable\ndata class BenchmarkCase(', '\nfun benchmarkSuite('),
        'SpeedValidation.kt': header('benchmark') + declaration('benchmark/BenchmarkRunner.kt', 'internal fun invalidBenchmarkEnvelope'),
        'QuestionEvidence.kt': declaration('benchmark/BenchmarkIntelligenceEvidence.kt', 'package ', '@Serializable\ndata class BenchmarkIntelligenceSummary'),
        'SchemaValidation.kt': header('agent') + 'internal object ToolArgumentValidator {\n' + declaration('agent/ToolArgumentValidator.kt', '    fun errors(', '\n\n') + '\n' + declaration('agent/ToolArgumentValidator.kt', '    private fun validate(', '\n}') + '\n}\n',
        'AcceptanceWork.kt': header('github') + 'internal object GitHubAcceptanceWork {\n' + declaration('github/GitHubAcceptanceWork.kt', '    fun verifiedComplete(', '\n    /** Rehydrate', owner=runtime) + '\nprivate fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.content.orEmpty()\nprivate fun deferred(row: JsonObject) = false\n}\n',
        'BenchmarkHashes.kt': header('benchmark') + 'import java.security.MessageDigest\n' + declaration('benchmark/BenchmarkBatchModels.kt', 'internal fun benchmarkHash(', '\n') + '\n' +
            'import_placeholder',
        'UsageConfidence.kt': header('benchmark') + 'import dev.chungjungsoo.gptmobile.data.agent.ProviderUsageCounter\nimport dev.chungjungsoo.gptmobile.data.agent.measuredUsageSource\n' + declaration('benchmark/BenchmarkMeasurement.kt', 'internal fun benchmarkUsageConfidence(', '\ninternal fun benchmarkCombinedTokenSource'),
        'InvocationUsage.kt': declaration('benchmark/BenchmarkInvocationUsage.kt', 'package ', '/** No last-frame'),
        'ReasoningMode.kt':header('context')+declaration('context/ReasoningPolicy.kt','@Serializable\nenum class ReasoningMode','@Serializable\nenum class ReasoningTemplateControl'),
        'OutputLineage.kt':header('diagnostics')+declaration('diagnostics/OutputFingerprint.kt','@Serializable\nenum class OutputOrigin', '\nprivate val modelIdentifier')
    }
    declarations['ScorePolicy.kt'] = header('benchmark') + declaration('benchmark/UnifiedProfileBenchmarkScore.kt', '@Serializable\nenum class UnifiedBenchmarkCategory', '\n/** Operational') + '\ninternal object UnifiedProfileBenchmarkSuite {\n' + declaration('benchmark/UnifiedProfileBenchmarkSuite.kt', '    val toolCaseIds', '\n    fun cases') + '\n}\n' + declaration('benchmark/BenchmarkCoverage.kt', 'internal fun benchmarkPlannedMeasuredTrials(', '\n/** Older runners')
    declarations['BenchmarkHashes.kt'] = declarations['BenchmarkHashes.kt'].replace('import_placeholder', '')
    declarations['ChartTurn.kt'] = header('agent') + 'internal object ChartTurn {\n' + declaration('agent/ChartTurn.kt','    fun evidence(exchanges:')
    declarations['InstantAnswerBudget.kt'] = declaration('agent/InstantAnswerBudget.kt','package ', '    companion object') + '}\n'
    declarations['Digest.kt'] = header('agent') + 'import java.security.MessageDigest\ninternal class IntelligenceExecutionPolicy { companion object {\n' + declaration('agent/IntelligenceExecutionPolicy.kt','        internal fun digest(value:', '\n') + '\n} }\n'
    declarations['Transport.kt'] = header('benchmark') + declaration('benchmark/BenchmarkAcceptanceTargets.kt','internal fun benchmarkAcceptanceSuccessfulTransport(', '/** Target evidence')
    declarations['Header.kt'] = header('network') + 'import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk\n' + declaration('network/OpenAIAPIImpl.kt','internal fun openRouterHeaderChunk(', '/** Join a terminal')
    declarations['ChatCompletionChunk.kt'] = header('dto.openai.response') + declaration('dto/openai/response/ChatCompletionChunk.kt', '@Serializable\ndata class ChatCompletionChunk(', '    @SerialName("choices")') + ')\n'
    declarations['ToolResultContent.kt'] = header('agent') + declaration('agent/AgentContracts.kt','sealed interface ToolResultContent {', 'enum class AgentRunStatus')
    for name, body in declarations.items():
        (source / name).write_text(body)
    ports = {
        'AgentBoundaries.kt': header('agent') + '''
import kotlinx.coroutines.flow.Flow
enum class ProviderUsagePhase { INITIAL, INTERIM, FINAL }
sealed interface ProviderEvent {
    data class TextDelta(val text: String,val lineage:dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage=dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()): ProviderEvent
    data class ToolCall(val callId: String, val name: String, val arguments: JsonObject): ProviderEvent
    data class ToolResult(val call: ToolCall, val result: AgentToolResult): ProviderEvent
    data class Failed(val message: String, val errorCode: String? = null, val taskOutcome: String? = null, val failureDetails: JsonObject? = null, val invocationId: String? = null): ProviderEvent
    data class Notice(val message: String, val persistent: Boolean = false): ProviderEvent
    data class Usage(val inputTokens: Int? = null, val outputTokens: Int? = null, val reasoningTokens: Int? = null, val cumulative: Boolean = true, val inputSource: String = "provider_reported", val outputSource: String = "provider_reported", val phase: ProviderUsagePhase = ProviderUsagePhase.FINAL, val finishReason: String? = null, val invocationId:String?=null,val advisoryRole:String?=null,val reasoningControlReceipt:dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt?=null,val providerResponseTiming:dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming?=null,val reportedCharge:dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge?=null): ProviderEvent
    data object RequestConfigured: ProviderEvent
    data object Completed: ProviderEvent
}
interface AgentProviderSession {
    val handlesToolsInternally: Boolean get() = false
    val supportsIntelligenceRunControl: Boolean get() = false
    val supportsAnswerOnlySynthesis: Boolean get() = false
    fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent>
}
data class AgentToolDefinition(val name: String, val description: String = "", val inputSchema: JsonObject)
interface AgentTool { val definition: AgentToolDefinition; suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult }

data class AgentToolResult(val callId: String, val content: ToolResultContent, val isError: Boolean = false, val errorCode: String? = null, val dispatched: Boolean = true)
data class AgentToolExchange(val calls: List<ProviderEvent.ToolCall>, val results: List<AgentToolResult>)
class CombinedAnswerPolicy(val task: Task? = null,val requiredFormat:String?=null,val maximumWords:Int?=null,val minimumWords:Int?=null,val targetWords:Int?=null,val requestedItems:Int?=null,val singleExample:Boolean=false) {
    class Task(val action: String)
    fun violations(answer: String): List<String> = emptyList()
    companion object { fun from(request: String) = CombinedAnswerPolicy() }
}
object CombinedContentCoverage { fun sentences(answer: String): List<String> = answer.split(Regex("[.!?]")) }
''',
        'ExceptionBoundary.kt': header('agent') + '''
class ToolDefinitionsRejectedException: Exception()
object AgentFailureEvidence { fun exception(error: Throwable, partialOutput: Boolean): ProviderEvent.Failed? = error("Native recovery is outside this contract fixture") }
object ToolExceptionEvidence { fun fields(error: Throwable): JsonObject = error("Private diagnostic reporting is outside this contract fixture") }
''',
        'AdmissionFailureBoundary.kt': header('context') + 'class RequestCapacityException: IllegalStateException()\n',
        'NetworkFailureBoundary.kt': header('network') + '''
class ErrorDetail(val message: String, val code: String?, val failureDetails: JsonObject?)
fun providerExceptionDetails(error: Exception, partialOutput: Boolean): ErrorDetail? = error("Native admission exception construction is outside this host fixture")
''',
        'Message.kt': header('database.entity') + 'data class MessageV2(val content: String, val platformType: String? = null)\n',
        'Turns.kt': header('context') + 'import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2\ndata class ConversationTurn(val userMessage: MessageV2, val assistantMessage: MessageV2?, val isCurrentTurn: Boolean)\n',
        'ResearchHash.kt': header('research') + 'internal fun researchHash(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }\n',
        'Attachment.kt': header('model') + '@Serializable data class ChatAttachment(val id: String = "")\n',
        'Diagnostics.kt':header('diagnostics')+'object AppLogRecorder { fun record(tag:String,message:String,level:String="I") {} }\n',
        'Network.kt':header('network')+'data class ReasoningControlReceipt(val physicalAttemptId:String?=null)\ndata class ProviderResponseTiming(val physicalAttemptIdHash:String?=null)\n',
        'CpuTrial.kt': header('localruntime') + '@Serializable data class CpuExperimentTrial(val id: String = "")\n',
        'EvidenceDigest.kt': header('github') + 'internal object GitHubEvidenceBook { fun digest(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) } }\n',
        'BenchmarkBoundaries.kt': header('benchmark') + '''
enum class BenchmarkOutcome { PASSED, FAILED, ERROR, CANCELED, TIMED_OUT, UNSUPPORTED }
enum class BenchmarkMode { STANDARD }
data class BenchmarkRun(val id: String, val profileUid: String, val profileName: String, val provider: String, val model: String, val configKey: String, val local: Boolean, val mode: BenchmarkMode, val startedAt: Long, val samples: List<BenchmarkSample> = emptyList(), val plannedTrials: Int = 0, val caseManifest: List<BenchmarkCase>? = null)
@Serializable data class BenchmarkPerformanceTrial(val dimension: Dimension = Dimension.TEXT) { enum class Dimension { TEXT } }
@Serializable enum class BenchmarkEngineeringLane { TEXT }
@Serializable data class BenchmarkEngineeringBudget(val outputTokensPerGeneration: Int = 1024)
data class BenchmarkFailure(val code: String?)
data class BenchmarkRoundMetrics(val finishReason: String?)
data class BenchmarkSample(val testId: String, val label: String, val category: String, val outcome: BenchmarkOutcome,
    val canonicalAnswer: String? = null, val preview: String = "", val answerTruncated: Boolean = false, val outputCharacters: Int = 0,
    val answerLength: Int? = null, val answerHash: String? = null, val workload: String = "legacy", val intelligenceAnswers: Map<String, Boolean> = emptyMap(),
''' + declaration('benchmark/BenchmarkModels.kt', '    val providerHttpStatus: Int? = null,', '\n') + '''
    val terminalReceived: Boolean? = null, val finishReason: String? = null, val validation: BenchmarkValidationResult? = null, val assistedOutcome: BenchmarkAssistedOutcome? = null,
    val failure: BenchmarkFailure? = null, val failureCategory: String? = null, val rounds: List<BenchmarkRoundMetrics> = emptyList(),
    val warmup: Boolean = false, val dispositionOnly: Boolean = false, val toolAssessment: BenchmarkToolAssessment? = null,val invocationUsageTracked:Boolean=false) {
    val completed: Boolean get() = outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)
}
internal object GitHubEngineeringBenchmarkSuite { const val WORKLOAD = "github_engineering_simulation" }
internal object GitHubProfileAuditSuite { const val WORKLOAD = "github_profile_audit" }
@Serializable data class BenchmarkReasoningControlEvidence(val unused: String = "")
internal class BenchmarkReasoningEvidenceCollector { val observations = emptyList<BenchmarkReasoningControlEvidence>(); val truncated = false; fun accept(value: BenchmarkReasoningControlEvidence) {} }
internal fun benchmarkReasoningControlEvidence(event: dev.chungjungsoo.gptmobile.data.agent.ProviderEvent): BenchmarkReasoningControlEvidence? = null
'''
    }
    # Fixture identity constants are production declarations, not alternate grading behavior.
    profile = (root / base / 'benchmark/GitHubProfileAuditSuite.kt').read_text()
    workloads = re.findall(r'const val WORKLOAD = "([^"]+)"', profile)
    assert len(workloads) == 2
    ports['BenchmarkBoundaries.kt'] = ports['BenchmarkBoundaries.kt'].replace('"github_profile_audit"', json.dumps(workloads[0])).replace('"github_engineering_simulation"', json.dumps(workloads[1]))
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    resource = root / 'app/src/test/resources/benchmark/intelligence-failures-2026-12-11.json'
    receipt['fixture_resource'] = {'path': str(resource.relative_to(root)), 'sha256': digest(resource.read_bytes())}
    cp = os.pathsep.join(map(str, jars))
    command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21',
               '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['commands'].append(command)
    compiled = subprocess.run(command, capture_output=True, text=True)
    logs = compiled.stdout + compiled.stderr
    (out / 'compile.log').write_text(logs)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode:
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        print(logs)
        return compiled.returncode
    command = ['java', '-ea', '-Xmx256m', '-cp', os.pathsep.join([str(out / 'tests.jar'), str(root / 'app/src/test/resources'), cp]),
               'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.' + path[:-3].replace('/', '.') for path in tests]]
    receipt['commands'].append(command)
    tested = subprocess.run(command, capture_output=True, text=True)
    logs = tested.stdout + tested.stderr
    (out / 'junit.log').write_text(logs)
    success = re.search(r'OK \((\d+) tests\)', logs)
    receipt.update(test_exit=tested.returncode, tests_run=int(success[1]) if success else None)
    for owner in receipt['whole_files']:
        if digest((root / owner['path']).read_bytes()) != owner['source_sha256']:
            raise SystemExit('Source changed during execution: ' + owner['path'])
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(logs)
    return tested.returncode


if __name__ == '__main__':
    raise SystemExit(main())
