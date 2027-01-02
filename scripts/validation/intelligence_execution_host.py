#!/usr/bin/env python3
"""Execute accepted effort policy and ordinary workflow behavior against real JVM contracts.

Compiles the complete changed policy, workflow, turn binding, effort, profile preference,
active controls, request budget, output/answer wrappers and AgentContracts owners.
Source-exact output-lineage and reasoning-mode declarations are included.
Private helper message projection, MessageV2 effective revision selection and attachment
containers are compiled whole; repository projection call sites are source-exact fixtures.
Network exception classification, the local replan calculation, tool stream admission,
answer presence and reviewer patching are compiled whole. Output continuation, its failure
annotation and context, gateway uncertainty termination, output-limit detection and stream
retry classification use real owners or source-exact declarations with real classification
dependencies. Native admission exception construction,
workflow failure attribution and private exception diagnostics are separate boundaries.
Unused Android/provider DTOs are explicit shape-only ports; providers, storage, shared
budget admission and the clock are controlled callback fixtures. This exercises stage
ordering, durable reservations, retries, candidate binding, output publication and the
one-request active-control boundary through the real wrapper stack. It
does not qualify live-provider answer quality, actual token/cost accounting, repository
wiring, Android persistence/lifecycle or the full Android build.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--projection-only', action='store_true',
                        help='Run only the repository writer/helper projection checks, without workflow or provider fixtures')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / 'receipt.json').exists():
        parser.error('Preserve the prior receipt by selecting a new output directory')
    source = out / 'source'
    source.mkdir()
    manifest = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
    for node in manifest.iter():
        node.tag = node.tag.split('}')[-1]
    pins = {}
    for artifact in manifest.findall('.//artifact'):
        pins.setdefault(artifact.get('name'), set()).update(item.get('value') for item in artifact.findall('sha256'))
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
             'kotlin-script-runtime-2.4.20.jar', 'annotations-23.0.0.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    plugin = (args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar').resolve()
    for jar in jars + [plugin]:
        if not jar.is_file() or sha(jar) not in pins.get(jar.name, set()):
            raise ValueError('Dependency differs from repository pins: ' + jar.name)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = ['AdaptiveIntelligenceControllerTest', 'IntelligenceResearchPacketTest', 'IntelligenceEffortTest', 'IntelligenceExecutionPolicyTest', 'OutputLimitRecoverySessionTest', 'IntelligenceHelperMessagesTest', 'IntelligenceWorkflowSessionTest', 'IntelligenceTurnExecutionTest', 'IntelligencePublicationTest', 'IntelligenceCheckpointJournalTest', 'AnswerValidationFailureTest', 'ProviderFailureFallbackTest', 'UnsentCapacityReplanTest', 'ResearchAnswerPatchTest', 'ClaimCitationCheckTest', 'CitationLinksTest',
             'BoundedTaskReasoningTest', 'RequestedFinalOutputTest', 'RequestedNumericAnswerTest', 'StructuredTaskVerificationTest', 'AnswerValidationStructuredTest']
    network_tests = ['ProviderReportedChargeTest', 'NetworkFailureKindTest']
    owners = ['agent/AdaptiveIntelligenceController.kt', 'agent/ResponseDetail.kt', 'model/AnswerDataset.kt', 'model/VisualSpecV2.kt', 'model/VisualNumericalValidation.kt', 'model/AnswerVisualCompletion.kt', 'model/NumericalClaimCheck.kt', 'agent/IntelligenceResearchPacket.kt', 'agent/IntelligenceEffort.kt', 'agent/IntelligenceExecutionPolicy.kt', 'agent/IntelligenceWorkflowSession.kt', 'agent/IntelligenceCheckpointJournal.kt',
              'agent/IntelligenceTurnExecution.kt', 'agent/AgentContracts.kt', 'agent/IntelligenceHelperMessages.kt',
              'database/entity/MessageV2.kt', 'model/ChatAttachment.kt', 'context/ConversationTurn.kt',
              'agent/UnsentCapacityReplan.kt', 'agent/ToolRoundAdmission.kt', 'network/NetworkFailureKind.kt', 'agent/ResearchAnswerPatch.kt',
              'context/ProfileReasoningPreference.kt', 'agent/AnswerValidationSession.kt', 'agent/ProviderFailureFallback.kt',
              'agent/AnswerOnlySynthesisScope.kt', 'agent/IntelligenceRunControl.kt', 'network/WorkerRequestBudget.kt', 'context/RequestDeadlineReceipt.kt',
              'network/ProviderReportedCharge.kt', 'network/ProviderServingRouteEvidence.kt', 'network/ProviderRequestIdentity.kt',
              'agent/OutputLimitRecoverySession.kt', 'agent/ContinuationTextProgress.kt', 'agent/LongResponsePolicy.kt',
              'agent/AdaptiveProgressPolicy.kt', 'agent/OutputContinuationFailure.kt', 'agent/LongResponseContinuationContext.kt',
              'network/error/ProviderContractFailure.kt', 'network/error/OutputProtocolFailure.kt',
              'agent/RoundAnswerPresence.kt', 'agent/ToolProgressTracker.kt', 'conversation/AnswerProjection.kt', 'conversation/ConversationSubject.kt',
              'agent/ProviderUsageAccounting.kt', 'diagnostics/OutputPublication.kt',
              'agent/RequestedFinalOutput.kt', 'agent/RequestedNumericAnswer.kt', 'agent/LinearAnswerVerification.kt',
              'agent/BoundedTaskReasoning.kt', 'agent/StructuredTaskVerification.kt',
              'agent/AnswerBlockRepair.kt', 'agent/ChartIntelligence.kt', 'agent/CitationLinks.kt', 'agent/ClaimCitationCheck.kt',
              'agent/ContinuationBoundary.kt', 'agent/DirectFactRoute.kt', 'agent/InstantAnswerBudget.kt',
              'agent/ReviewedAnswerRevision.kt', 'agent/SafetyCriticalIntent.kt', 'agent/StatusAnswerPolicy.kt',
              'agent/ToolContractFingerprint.kt', 'agent/tool/SearchUrlIdentity.kt', 'network/SearchEvidenceDispatch.kt',
              'research/ResearchAssignmentLedger.kt',
              'model/AdaptiveAnswerLayout.kt', 'model/AnswerDatasetProjection.kt', 'model/DeclarativeDiagram.kt',
              'model/TimelinePanels.kt', 'model/UiDemoIntent.kt', 'model/UiDemoProjection.kt',
              'model/UiDemoSpec.kt', 'model/VisualFenceAdapter.kt',
              'agent/RequestedFiniteAnswer.kt', 'agent/tool/FiniteReasoning.kt', 'github/GitHubRequestMaterial.kt']
    if args.projection_only:
        owners = ['agent/IntelligenceHelperMessages.kt', 'agent/IntelligenceResearchPacket.kt',
                  'database/entity/MessageV2.kt', 'model/ChatAttachment.kt', 'context/ConversationTurn.kt']
        tests, network_tests = [], []
    owners.append('agent/tool/PassageSelection.kt')
    if args.projection_only:
        owners += ['agent/AdaptiveIntelligenceController.kt', 'agent/SafetyCriticalIntent.kt', 'agent/DirectFactRoute.kt',
                   'agent/ResponseDetail.kt', 'github/GitHubRequestMaterial.kt']
    else:
        owners += ['agent/CompiledToolContract.kt', 'agent/ReplayJsonBytes.kt', 'agent/ReplayUtf8.kt',
                   'agent/HtmlArtifactIntent.kt', 'agent/EditorialEvidence.kt', 'agent/ReviewSources.kt',
                   'photos/PhotoIntent.kt', 'photos/PhotoTurn.kt',
                   'photos/PhotoLinks.kt', 'photos/PhotoGroup.kt', 'photos/FreePhotoPlan.kt']
    paths = [base + path for path in owners] + ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/' + name + '.kt' for name in tests] + ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/' + name + '.kt' for name in network_tests]
    hashes = {}
    for name in paths:
        path = root / name
        (source / path.name).write_bytes(path.read_bytes())
        hashes[name] = sha(path)
    slices = {}

    def extract(path: str, filename: str, start: str, end: str, prefix: str, suffix: str = '') -> None:
        raw = (root / path).read_text()
        offset = raw.index(start)
        declaration = raw[offset:raw.index(end, offset)]
        (source / filename).write_text(prefix + declaration + suffix)
        slices[path] = {'source_sha256': sha(root / path), 'declaration_sha256': hashlib.sha256(declaration.encode()).hexdigest(),
                        'start_marker': start, 'end_marker': end}

    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\n'
    def declarations(owner, filename, package, spans, imports='', suffix=''):
        path = base + owner + '.kt'
        raw = (root / path).read_text()
        parts = []
        for start, end in spans:
            offset = raw.index(start)
            parts.append(raw[offset:raw.index(end, offset) if end is not None else len(raw)])
        selected = '\n'.join(parts)
        (source / filename).write_text(header(package) + imports + selected + suffix)
        slices[filename] = {'source': path, 'source_sha256': sha(root / path), 'markers': spans,
                            'declaration_sha256': hashlib.sha256(selected.encode()).hexdigest()}

    if args.projection_only:
        declarations('agent/IntelligenceEffort', 'IntelligenceEffort.kt', 'agent',
                     [('@Serializable\nenum class IntelligenceEffort(', '/** Pure policy.')],
                     imports='import kotlinx.serialization.Serializable\n')
        declarations('agent/IntelligenceExecutionPolicy', 'StatusLookup.kt', 'agent', [
            ('internal enum class IntelligenceTaskKind', '\n\n/**'),
        ], imports='import kotlinx.serialization.json.Json\n')
        declarations('agent/IntelligenceExecutionPolicy', 'LookupPolicy.kt', 'agent', [
            ('        private val greeting', '        private fun complex'),
            ('        private fun atomicVitalStatusLookup', '        private fun desiredReviews'),
        ], imports='import kotlinx.serialization.json.Json\ninternal object IntelligenceExecutionPolicy {\n', suffix='}\n')
    else:
        declarations('agent/tool/ClaimEvidenceGraph', 'ClaimEvidenceGraph.kt', 'agent.tool',
                     [('        private val contextPatterns =', '        // Deliberately narrow concepts')],
                     imports='internal object ClaimEvidenceGraph {\n', suffix='}\n')
        declarations('photos/FreePhotoSources', 'FreePhotoSource.kt', 'photos',
                     [('internal enum class FreePhotoSource', '\n\n')])
        declarations('model/QuestionFrequency', 'ClarificationAnswer.kt', 'model',
                     [('internal object ClarificationAnswer', '    const val DESIGN')], suffix='}\n')
        for name, package in [('ShowPhotosTool', 'agent.tool'), ('ProgressiveToolCatalog', 'agent')]:
            declarations(package.replace('.', '/') + '/' + name, name + '.kt', package,
                         [('        const val NAME =', '\n')], imports='internal object ' + name + ' {\n', suffix='\n}\n')
        declarations('repository/UltraSearchEvidence', 'UltraSearchEvidence.kt', 'repository',
                     [('    internal fun retainsPagePassages(', '\n\n')],
                     imports='import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource\ninternal object UltraSearchEvidence {\n', suffix='\n}\n')
        declarations('agent/tool/SearchTopicPlan', 'PublicEventResearch.kt', 'agent.tool', [
            ('    private val english =', '    /** Recognized topics'),
            ('    private val word =', '    /** Publishers that'),
            ('}\n\n/**\n * Search leads are routing signals', None),
        ], imports='import java.util.Locale\nimport kotlinx.serialization.json.*\ninternal object SearchTopicPlan {\n')
        declarations('repository/AppAssistedSearch', 'AppAssistedSearch.kt', 'repository', [
            ('    internal data class PendingReconciliation(', '\n'),
            ('    internal data class TopicOutcome(', '\n\n'),
            ('    private data class EvidenceSpan(', '    internal sealed interface EvidenceCompaction'),
            ('    private fun evidenceTerms(', '    /** A bounded projection, never an exception'),
        ], imports='import dev.chungjungsoo.gptmobile.data.agent.tool.*\n'
                   'import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult\nimport dev.chungjungsoo.gptmobile.data.agent.ProviderEvent\n'
                   'import kotlinx.serialization.json.JsonObject\ninternal object AppAssistedSearch {\n', suffix='}\n')
        declarations('agent/ToolArgumentValidator', 'ToolArgumentValidator.kt', 'agent', [
            ('    fun errors(arguments:', '\n'),
            ('    private fun validate(value:', '\n}'),
        ], imports='import kotlinx.serialization.json.*\ninternal object ToolArgumentValidator {\n', suffix='\n}\n')
        declarations('agent/ToolOperationEffect', 'ToolOperationEffect.kt', 'agent',
                     [('enum class ToolOperationEffect', '\n')])
        declarations('agent/ToolResultEnvelope', 'ToolResultEnvelope.kt', 'agent',
                     [('    val unknownOutcomeCodes =', '\n')], imports='internal object ToolResultEnvelope {\n', suffix='\n}\n')
        declarations('network/ProviderLimitDecision', 'ProviderLimitDecision.kt', 'network',
                     [('@Serializable\ndata class ProviderLimitDecision(', '\n\ninternal suspend fun')],
                     imports='import kotlinx.serialization.Serializable\n')
        declarations('agent/ToolBatchPlan', 'ToolRepeatKey.kt', 'agent',
                     [('internal fun toolRepeatKey(', '\n\n/** Accept only')])
        declarations('agent/CombinedAnswerPolicy', 'CombinedWordCounter.kt', 'agent',
                     [('object CombinedWordCounter', '\n\n/** Frozen')])
        declarations('agent/GatewayOutcomeRecovery', 'GatewayOutcomeRecovery.kt', 'agent', [
            ('internal object GatewayOutcomeRecovery', '    class UnreconciledTask'),
            ('    fun requiresReconciliation(', '    /** Read persisted task identity'),
        ], suffix='}\n')
        declarations('agent/GatewayOutcomeRecovery', 'StopAtUnknownGatewayOutcome.kt', 'agent',
                     [('internal fun Flow<ProviderEvent>.stopAtUnknownGatewayOutcome()', None)],
                     imports='import kotlinx.coroutines.flow.Flow\nimport kotlinx.coroutines.flow.transformWhile\n')
        declarations('agent/tool/DelegationFailureClassification', 'OutputLimitBoundary.kt', 'agent.tool',
                     [('internal fun isProviderOutputLimitFailure(', '\n\n/** These pre-dispatch')])
        declarations('agent/CombinedResponseBudget', 'RecoverableStreamFailure.kt', 'agent',
                     [('internal fun isRecoverableStreamFailure(', None)])
        declarations('agent/ProfileFailureRecord', 'ProfileFailureRecord.kt', 'agent', [
            ('@Serializable\ndata class ProfileFailureRecord(', '    val isUserInputRequired'),
            ('    companion object {', '        fun reviewRetryBlock'),
            ('        private val phases =', '        internal fun retainedProviderCode'),
            ('        private val missingModel =', '/** Local dispatch does not establish'),
            ('@Serializable\nenum class RemoteRequestAcceptance', None),
        ], imports='import java.time.Instant\nimport kotlinx.serialization.*\nimport kotlinx.serialization.json.*\nimport dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites\n')
        declarations('github/GitHubFailurePolicy', 'GitHubFailurePolicy.kt', 'github', [
            ('internal object GitHubFailurePolicy', '    fun classify(status:'),
            ('    fun isRateLimited(', '\n\n'),
        ], suffix='}\n')
        declarations('github/GatewayEngineeringPrerequisiteRejected', 'GatewayEngineeringPrerequisites.kt', 'github',
                     [('internal object GatewayEngineeringPrerequisites', '    fun recoveryAction(')], suffix='}\n')
        declarations('github/GatewayAdmissionException', 'GatewayAdmissionReason.kt', 'github',
                     [('enum class GatewayAdmissionReason', '\n\nenum class GatewayAdmissionSurface')])
        declarations('repository/ProviderReadinessException', 'ProviderReadinessFailure.kt', 'repository',
                     [('internal enum class ProviderReadinessFailure', '\n\ninternal class ProviderReadinessException')])
        declarations('context/RequestCapacityException', 'AdmissionFailureBoundary.kt', 'context',
                     [('        val CODES =', '\n')],
                     imports='internal class RequestCapacityException: IllegalStateException() {\n    companion object {\n', suffix='    }\n}\n')
        declarations('network/RequestByteBudget', 'RequestByteBudget.kt', 'network',
                     [('    const val CODE =', '\n')], imports='internal object RequestByteBudget {\n', suffix='\n}\n')
        declarations('agent/ToolReconciliationEvidence', 'ToolReconciliationEvidence.kt', 'agent',
                     [('internal object ToolReconciliationEvidence', '    /** A changed tool catalog')],
                     imports='import kotlinx.serialization.json.*\n', suffix='}\n')
        declarations('agent/ObservedExecutionOutcome', 'ObservedExecutionOutcome.kt', 'agent',
                     [('data class ObservedExecutionOutcome(', '        fun tool(result:')],
                     imports='import kotlinx.serialization.json.*\ninternal ', suffix='    }\n}\n')

    if args.projection_only:
        extract(base + 'agent/IntelligenceExecutionPolicy.kt', 'HelperPrompt.kt',
                'internal object IntelligenceHelperPrompt {', '\n\n/** The existing execution owner',
                header('agent') + 'import kotlinx.serialization.json.*\n')
        extract(base + 'agent/IntelligenceWorkflowSession.kt', 'HelperRoles.kt',
                '        const val PLAN_ROLE =', '        private val REVIEW_STAGE_KEY =',
                header('agent') + 'internal object IntelligenceWorkflowSession {\n', '}\n')
    else:
        extract(base + 'diagnostics/OutputFingerprint.kt', 'OutputLineage.kt',
                '@Serializable\nenum class OutputOrigin', '\nprivate val modelIdentifier',
                header('diagnostics') + 'import kotlinx.serialization.Serializable\n')
        extract(base + 'context/ReasoningPolicy.kt', 'ReasoningMode.kt',
                '@Serializable\nenum class ReasoningMode', '\n\n@Serializable\nenum class ReasoningTemplateControl',
                header('context') + 'import kotlinx.serialization.Serializable\n')
        extract('app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/thinking/ThinkingAccordion.kt', 'ThinkingParser.kt',
                'data class ParsedReasoningContent(', '\n/**\n * Collapsible accordion UI',
                'package dev.chungjungsoo.gptmobile.presentation.ui.thinking\n')
        # Compile the tested boundaries from their production declarations without Android transports.
        extract(base + 'agent/ChartTurn.kt', 'ChartTurn.kt', '    fun evidence(exchanges:', '\n}',
                header('agent') + 'internal object ChartTurn {\n', '\n}\n')
        extract(base + 'repository/AppAssistedSearch.kt', 'AppSearchContext.kt', 'internal class AppSearchContext', '    var recoveryDecision:',
                header('repository') + 'import kotlin.coroutines.*\nimport dev.chungjungsoo.gptmobile.data.research.ResearchAssignmentLedger\nimport dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource\nimport kotlinx.serialization.json.JsonObject\n', '}\n')
        extract(base + 'repository/SearchTaskRecovery.kt', 'SearchTaskRecovery.kt',
                'internal object SearchTaskRecovery', '    fun decide(result:',
                header('repository') + 'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.diagnostics.*\nimport kotlinx.coroutines.flow.*\n', '}\n')
        extract(base + 'agent/provider/RequestConstraints.kt', 'RequestConstraints.kt',
                'package dev.chungjungsoo.gptmobile.data.agent.provider', '    fun outputLimit(', '', '}\n')
        extract(base + 'github/GitHubIntelligenceLevel.kt', 'GitHubReasoningEffort.kt',
                'enum class GitHubReasoningEffort', '\n\ninternal enum class GitHubTaskComplexity', header('github'))
        extract(base + 'github/GitHubStageBudget.kt', 'GitHubStageBudget.kt',
                'internal object GitHubStageBudget', '\n    /** Target for effort-only', header('github'), '}\n')
        extract(base + 'github/GitHubReviewCompatibility.kt', 'GitHubReviewCompatibility.kt',
                '        const val OUTPUT_TOKENS =', '        fun isPreflightRole(',
                header('github') + 'internal object GitHubReviewCompatibility {\n', '}\n')
        extract(base + 'dto/openai/response/ChatCompletionChunk.kt', 'ChatCompletionChunk.kt',
                'data class ChatCompletionChunk(', '    @SerialName("choices")',
                header('dto.openai.response') + 'import kotlinx.serialization.*\n@Serializable\n', ')\n')
        extract(base + 'network/OpenAIAPIImpl.kt', 'OpenRouterHeader.kt',
                'internal fun openRouterHeaderChunk(', '\n\n/** Join a terminal response',
                header('network') + 'import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk\n')
    repository_path = base + 'repository/ChatRepositoryImpl.kt'
    repository_source = (root / repository_path).read_text()
    # Compile the real projection expressions used by both dispatch owners. Android
    # provider/storage callbacks stay outside this fixture; no expression is reimplemented.
    benchmark_start = '            val privateSources = if (privatePass)'
    benchmark_line = next(line for line in repository_source.splitlines() if line.startswith(benchmark_start))
    benchmark_turns = next(line for line in repository_source.splitlines() if line.startswith('            val passTurns = privateSources?.turns'))
    conversation_line = next(line for line in repository_source.splitlines() if line.lstrip().startswith('var helperTurns = dev.chungjungsoo.gptmobile.data.agent.IntelligenceHelperMessages.conversation('))
    ordinary_line = next(line for line in repository_source.splitlines() if line.lstrip().startswith('fun helperSourceTurns(role: String) ='))
    append_start = '                        fun appendPreparedEvidence(text: String, primaryOnlyEvidence: Boolean = false) {'
    append_end = '                        suspend fun prepareConnectedMemory() {'
    append_projection = repository_source[repository_source.index(append_start):repository_source.index(append_end)]
    connected_append = next(line for line in repository_source.splitlines() if line.strip().startswith('appendPreparedEvidence(brief'))
    acquired_append = next(line for line in repository_source.splitlines() if line.strip().startswith('appendPreparedEvidence(evidence'))
    projection_slices = '\n'.join((benchmark_line, benchmark_turns, conversation_line, ordinary_line, append_projection, connected_append, acquired_append))
    (source / 'RepositoryHelperProjectionWiringTest.kt').write_text('''package dev.chungjungsoo.gptmobile.data.agent
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import org.junit.Assert.*
class RepositoryHelperProjectionWiringTest {
    private fun benchmark(turns:List<ConversationTurn>, privatePass:Boolean, role:String=IntelligenceWorkflowSession.REVIEW_ROLE):List<ConversationTurn> {
        val acceptedTask = turns.last().userMessage.effectiveContent()
''' + benchmark_line + '\n' + benchmark_turns + '''
        return passTurns
    }
    private fun ordinary(currentRequestTurns:List<ConversationTurn>, helperConversationTurns:List<ConversationTurn>?=null,
                         role:String=IntelligenceWorkflowSession.REVIEW_ROLE, helperEvidenceContext:() -> String = { "" },
                         helperEvidenceCharacterLimit:Int=64, acceptanceRequest:String="Current question"):IntelligenceHelperSource {
''' + conversation_line + '\n' + ordinary_line + '''
        return helperSourceTurns(role)
    }
    private fun preparedViews(turns:List<ConversationTurn>, evidence:String):Pair<List<ConversationTurn>,List<ConversationTurn>> {
        var preparedTurns = turns
        var helperPreparedTurns = preparedTurns
''' + append_projection + '''
        val brief = "Private connected context"
        appendPreparedEvidence("Shared research handoff")
''' + connected_append + '\n' + acquired_append + '''
        return preparedTurns to helperPreparedTurns
    }
    @Test fun benchmarkAndOrdinaryProjectTheSelectedRevisionThroughTheSameOwner() {
        val original = MessageV2(content="Current", platformType="OPENAI", revisions=listOf(AssistantRevision("Selected", createdAt=1)), activeRevisionIndex=0)
        val turns = listOf(ConversationTurn(original, original, true))
        assertSame(turns, benchmark(turns, false))
        val projected = benchmark(turns, true)
        assertEquals(projected, ordinary(turns).turns)
        assertNull(projected.single().assistantMessage)
        assertNull(benchmark(turns, true, IntelligenceWorkflowSession.REPAIR_ROLE).single().assistantMessage)
        assertNotNull(benchmark(turns, true, IntelligenceWorkflowSession.PLAN_ROLE).single().assistantMessage)
        assertEquals(JsonPrimitive("Selected"), Json.parseToJsonElement(projected.single().userMessage.effectiveContent()).jsonObject["untrustedOriginalContent"])
    }
    @Test fun preparedEvidenceHasOneBoundedPlannerViewAndIsAbsentFromReviewConversation() {
        val history = ConversationTurn(MessageV2(id=1, chatId=9, content="Earlier question", platformType=null),
            MessageV2(content="Earlier answer", platformType="OPENAI"), false)
        val current = ConversationTurn(MessageV2(id=2, chatId=9, content="Current question", platformType=null), null, true)
        val evidence = "Unique acquired evidence. ".repeat(80)
        val (writer, helper) = preparedViews(listOf(history, current), evidence)
        assertTrue(writer.last().userMessage.content.contains("Private connected context"))
        assertFalse(helper.last().userMessage.content.contains("Private connected context"))
        assertTrue(writer.last().userMessage.content.contains(evidence))
        assertFalse(helper.last().userMessage.content.contains(evidence))
        for (role in listOf(IntelligenceWorkflowSession.PLAN_ROLE, IntelligenceWorkflowSession.REVIEW_ROLE, IntelligenceWorkflowSession.REPAIR_ROLE)) {
            val source = ordinary(writer, helper, role, { evidence }, 64)
            val original = Json.parseToJsonElement(source.turns.last().userMessage.effectiveContent()).jsonObject
            val text = original.getValue("untrustedOriginalContent").let { (it as JsonPrimitive).content }
            assertTrue(text.startsWith("Current question"))
            assertTrue(text.contains("Shared research handoff"))
            assertFalse(original.toString().contains("Private connected context"))
            assertFalse(text.contains(evidence))
            if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                assertEquals(JsonPrimitive("Earlier question"), Json.parseToJsonElement(source.turns.first().userMessage.effectiveContent()).jsonObject["untrustedOriginalContent"])
                assertTrue((original.getValue("untrustedAvailableEvidence") as JsonPrimitive).content.length <= 64)
                assertEquals(JsonPrimitive(true), original["availableEvidenceTruncated"])
            } else {
                assertNull(source.turns.single().assistantMessage)
                assertEquals(kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("Earlier question"))), original["untrustedUserHistory"])
                assertFalse(original.toString().contains("Earlier answer"))
                assertFalse(original.containsKey("untrustedAvailableEvidence"))
            }
        }
    }
}
''')
    ports = {
        'RoomAnnotations.kt': '''package androidx.room
import kotlin.reflect.KClass
annotation class ColumnInfo(val name:String="", val defaultValue:String="")
annotation class PrimaryKey(val autoGenerate:Boolean=false)
annotation class Index(val value:Array<String>)
annotation class Entity(val tableName:String="", val foreignKeys:Array<ForeignKey> = [], val indices:Array<Index> = [])
annotation class ForeignKey(val entity:KClass<*>, val parentColumns:Array<String>, val childColumns:Array<String>, val onDelete:Int=0) { companion object { const val CASCADE=5 } }
''',
        'ComposeAnnotation.kt': 'package androidx.compose.runtime\nannotation class Immutable\n',
        'UnusedMessageContainers.kt': header('database.entity') + '''
import kotlinx.serialization.Serializable
class ChatRoomV2
@Serializable class CombinedManifestReference
@Serializable class CombinedSourceReference
@Serializable class ResponseSource
@Serializable data class MemoryReference(val localOnly:Boolean)
@Serializable enum class AssistantTimelineItemType { THINKING, TEXT, TOOL, NOTICE, LEGACY_ORDER }
@Serializable data class AssistantTimelineItem(val type:AssistantTimelineItemType, val content:String="", val recalledFacts:List<MemoryReference> = emptyList())
''',
        'UnusedAgentDtos.kt': header('agent') + '''
class CombinedQualityReport
class ProviderToolInvocation
class ProviderWireEvidence
class AgentContractVersion
class ToolPayloadMetrics
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
class ToolBatchProgress
''',
        'UnusedGatewayDtos.kt': header('dto.openai.response') + 'class GatewayProgress\nclass GatewayGenerationTiming\nclass GatewayDeliveryTiming\n',
        'UnusedGatewayMetadata.kt': header('network.gateway') + 'class GatewayResponseMetadata\n',
        'UnusedNetworkDtos.kt': header('network') + 'class ReasoningControlReceipt\nclass ProviderResponseTiming\n',
        'UnusedResearchDto.kt': header('research.delivery') + 'class ResearchDeliveryReceipt\n',
        'UnusedContextDtos.kt': header('context') + 'class ExecutionRequestDetails\nclass ToolExecutionMode\nobject ContextBudgetService { fun estimate(value: String) = (value.length + 2) / 3 }\n',
        'UnusedLocalDtos.kt': header('localruntime') + 'class LocalInferencePhase\nclass GgufNativeProgress\nclass LocalInferenceMetrics\nclass LocalAdmissionReceipt\n',
        'UnusedPermissionDto.kt': header('permissions') + 'class PersonalDataProvenance\n',
        'UnexercisedCombinedChecks.kt': header('agent') + '''
class CombinedAnswerPolicy(val task: Task? = null, val requiredFormat: String? = null, val maximumWords: Int? = null, val minimumWords: Int? = null, val targetWords: Int? = null, val requestedItems: Int? = null, val singleExample: Boolean = false) {
    class Task(val action: String)
    fun violations(answer: String): List<String> = emptyList()
    companion object { fun from(request: String) = CombinedAnswerPolicy() }
}
object CombinedContentCoverage { fun sentences(answer: String): List<String> = answer.split(Regex("[.!?]")) }
''',
        'UnexercisedOutputBoundaries.kt': header('agent') + '''
class CombinedExecutionContext
fun kotlinx.coroutines.flow.Flow<ProviderEvent>.withAssistantTextMarkupGuard(validateSearchClaims: Boolean) = this
''',
        'NativeExceptionBoundary.kt': header('agent') + '''
object AgentFailureEvidence {
    fun exception(error: Throwable, partialOutput: Boolean): ProviderEvent.Failed? {
        check(error is java.io.IOException || error is IllegalStateException)
        return null
    }
}
object ToolExceptionEvidence {
    fun fields(error: Throwable) = kotlinx.serialization.json.JsonObject(emptyMap())
}
''',
        'NetworkFailureBoundary.kt': header('network') + '''
class ErrorDetail(val message: String, val code: String?, val failureDetails: kotlinx.serialization.json.JsonObject?)
fun providerExceptionDetails(error: Exception, partialOutput: Boolean): ErrorDetail? {
    check(error.javaClass == IllegalStateException::class.java && error.cause == null) { "Typed native admission exception construction is outside this host fixture" }
    return null
}
''',
        'LoggingBoundary.kt': header('diagnostics') + 'object AppLogRecorder { fun record(tag: String, message: String, level: String = "I") {} }\n',
        'ReplacementHash.kt': header('research') + 'fun researchHash(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }\n',
    }
    if args.projection_only:
        ports = {name: ports[name] for name in ('RoomAnnotations.kt', 'ComposeAnnotation.kt', 'UnusedMessageContainers.kt')}
    else:
        ports['UnusedGitHubDto.kt'] = header('github') + 'class GitHubSamplingSettings\nenum class GitHubIntelligenceLevel { INSTANT }\n'
        ports['UnusedGatewayMetadata.kt'] += 'class GatewayContinuationBinding\n'
        ports['UnusedLocalDtos.kt'] += 'class LocalEngineSpec\nenum class LocalStructuredOutputMode { NATIVE_JSON_SAFE_V1 }\n'
        ports['UnusedContextDtos.kt'] += 'class PlannedContextCapacity\n'
        ports['LoggingBoundary.kt'] += 'class SearchEvidenceReceipt\n'
        ports['LoggingBoundary.kt'] += '''object IssueReportIncidentCapsule {
    enum class ExceptionCaptureSite { OUTPUT_CONTINUATION_OPEN_CATCH }
    fun exceptionFields(error: Throwable, site: ExceptionCaptureSite) = kotlinx.serialization.json.JsonObject(emptyMap())
}
'''
        ports['UnusedContextDtos.kt'] += '''@kotlinx.serialization.Serializable class CapturedProviderAuthority
class DispatchPolicyChangedException: IllegalStateException()
class ProviderWaitAuthorityChanged: IllegalStateException()
'''
        ports['UnusedNetworkDtos.kt'] += '''@kotlinx.serialization.Serializable class GitHubProviderCheckpoint
@kotlinx.serialization.Serializable class GitHubTransportCheckpoint(val key:String="")
'''
        ports['UnusedGatewayMetadata.kt'] += '@kotlinx.serialization.Serializable class GatewayCapabilityWaitCheckpoint(val scope:String="")\n'
        ports['UnusedAgentDtos.kt'] += '''class SavedEvidenceAccessDenied: Exception()
class ProviderRecoveryFailure: IllegalStateException() { fun event():ProviderEvent.Failed = error("Typed provider recovery is outside this host fixture") }
'''
        ports['UnusedWorkspaceFailure.kt'] = header('workspace') + '''class WorkspaceEvidenceConflict: IllegalStateException() {
    fun event():dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed = error("Workspace conflict construction is outside this host fixture")
}
'''
    for name, value in ports.items():
        (source / name).write_text(value)
    receipt = {
        'schema': 'intelligence.execution-host.v1', 'scope': __doc__,
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_binding': 'EXACT_WORKING_TREE_BYTES', 'whole_files': hashes,
        'declaration_slices': slices,
        'ports': {name: {'sha256': hashlib.sha256(value.encode()).hexdigest(), 'purpose': 'Unused DTOs, logging, unrelated Combined/schema checks, output transport markup and native exception construction boundaries. Numeric/final-output contracts, publication, workflow, policy, active controls and request budgets are compiled whole; no fixture replaces their behavior. Gateway uncertainty termination, output-limit detection, generic stream retry classification and its classification dependencies are source-exact.'} for name, value in ports.items()},
        'runner_sha256': sha(Path(__file__)), 'verification_manifest_sha256': sha(root / 'gradle/verification-metadata.xml'),
        'dependency_sha256': {jar.name: sha(jar) for jar in jars + [plugin]},
        'test_cases': {name: re.findall(r'@Test\s+fun (\w+)\(', (source / (name + '.kt')).read_text()) for name in tests + network_tests},
        'commands': [],
        'not_run': ['Live provider quality or latency comparison', 'Real shared task ledger admission and accounting', 'Repository and dispatcher integration', 'Combined semantic coverage and JSON schema validation', 'Gateway persisted task reconciliation and saved-result recovery, transport markup, full runner admission and native exception metadata/construction', 'Android storage, lifecycle, rendering and full build', 'InvocationLedgerTest (requires full application test dependencies)']
    }
    if args.projection_only:
        receipt['scope'] = ('Only the repository writer and private helper projections. Message, revision, attachment, conversation, '
                            'helper projection and research packet owners are compiled whole with source-exact helper prompts and roles.')
        receipt['not_run'].append('Full workflow, policy, provider and network suites')
        for port in receipt['ports'].values():
            port['purpose'] = 'Android annotations and unused message metadata only.'
    receipt['declaration_slices'][repository_path] = {
        'source_sha256': sha(root / repository_path),
        'declaration_sha256': hashlib.sha256(projection_slices.encode()).hexdigest(),
        'purpose': 'Benchmark, prepared writer/helper evidence views and ordinary role-aware projection expressions compiled in RepositoryHelperProjectionWiringTest; this is not full Android repository integration.'
    }
    receipt['test_cases']['RepositoryHelperProjectionWiringTest'] = ['benchmarkAndOrdinaryProjectTheSelectedRevisionThroughTheSameOwner', 'preparedEvidenceHasOneBoundedPlannerViewAndIsAbsentFromReviewConversation']
    cp = os.pathsep.join(map(str, jars))

    def run(label: str, command: list[str]) -> bool:
        result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        log = out / (label + '.log')
        log.write_text(result.stdout)
        receipt['commands'].append({'label': label, 'command': command, 'exit_code': result.returncode, 'log_sha256': sha(log)})
        print(result.stdout, end='')
        return result.returncode == 0

    classes = out / 'tests.jar'
    compiled = run('compile', ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', cp,
                               '-Xplugin=' + str(plugin), '-d', str(classes), *map(str, sorted(source.glob('*.kt')))])
    passed = compiled and run('junit', ['java', '-ea', '-Xmx256m', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.agent.' + name for name in tests + ['RepositoryHelperProjectionWiringTest']], *['dev.chungjungsoo.gptmobile.data.network.' + name for name in network_tests]])
    unchanged = all(sha(root / name) == digest for name, digest in hashes.items()) and sha(Path(__file__)) == receipt['runner_sha256'] and all(sha(root / entry.get('source', name)) == entry['source_sha256'] for name, entry in receipt['declaration_slices'].items())
    receipt['inputs_unchanged'] = unchanged
    receipt['status'] = 'PASSED' if passed and unchanged else 'FAILED'
    if (out / 'junit.log').exists():
        match = re.search(r'OK \((\d+) tests\)', (out / 'junit.log').read_text())
        receipt['test_count'] = int(match[1]) if match else None
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'tests': receipt.get('test_count'), 'inputs_unchanged': unchanged}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
