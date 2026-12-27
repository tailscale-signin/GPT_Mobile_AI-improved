#!/usr/bin/env python3
"""Compile and exercise the whole AndroidResearchWorkflow and ResearchModelCoordinator on the JVM.

The two prerequisite receipts describe actual policy/runtime and evidence owner graphs.
This runner combines those graphs with whole workflow, journal, acquisition budgets,
root scheduling, parsing, report validation and publication owners. Android services, opaque provider DTOs, live tool
resolution and transport remain explicit ports; no Android device/build qualification
is implied. Whole workflow tests use callback tools and captured model fixtures.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--runtime-base', type=Path, required=True)
    parser.add_argument('--evidence-base', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out, deps = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
    source = out / 'sources'
    source.mkdir(parents=True, exist_ok=True)
    for old in source.glob('*.kt'):
        old.unlink()
    sha = lambda value: hashlib.sha256(value).hexdigest()
    runtime = json.loads((args.runtime_base / 'receipt.json').read_text())
    evidence = json.loads((args.evidence_base / 'receipt.json').read_text())
    receipt = {'scope': __doc__, 'whole_files': {}, 'slices': {}, 'ports': {}, 'prerequisites': {str(path): sha(path.read_bytes()) for path in [args.runtime_base / 'receipt.json', args.evidence_base / 'receipt.json']}}
    for path in (args.runtime_base / 'sources').glob('*.kt'):
        if path.stem.endswith('Test') or path.name in {'ResearchStageContracts.kt', 'ResearchHash.kt'}:
            continue
        shutil.copy2(path, source / path.name)
        receipt['ports']['prepared:' + path.name] = {'sha256': sha(path.read_bytes()), 'boundary': 'Prerequisite runtime receipt classifies this declaration. Updated whole owners below supersede copied dependencies.'}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    test = base.replace('/main/', '/test/')

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = sha(raw)
        receipt['ports'].pop('prepared:' + Path(path).name, None)

    def selected(path, name, first, last=None, header=''):
        raw = (root / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = header + text[start:text.index(last, start) if last else None]
        (source / name).write_text(body)
        receipt['slices'][name] = {'file': path, 'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode()), 'first': first, 'last': last}

    def port(name, package, text, boundary):
        body = 'package dev.chungjungsoo.gptmobile.data.' + package + '\n' + text
        (source / name).write_text(body)
        receipt['ports'][name] = {'sha256': sha(body.encode()), 'boundary': boundary}

    for name in ['ResearchPublicationStatus', 'ResearchPlanningCoordinator', 'ResearchExtractionPacket', 'ResearchClaimVerification', 'ResearchStructuredOutput', 'ResearchBatchReview', 'ResearchReviewPacket', 'ResearchEvidence', 'ResearchEvidenceRequirement', 'ResearchPlanContract', 'ResearchSourcePolicy', 'ResearchSourceMetadata', 'ResearchReplayManifest', 'ResearchAcquisitionPlanning', 'ResearchCoverageAssessment', 'ResearchCompletionAssessment', 'ResearchSourceDiversity', 'ResearchSourceReservations', 'ResearchQuestionSpread', 'ResearchReaderWave', 'SourceIdentity', 'SourceContentValidator', 'ResearchBibliographyIdentity', 'ResearchClaimFact', 'ResearchIntent', 'ResearchProviderDeferred', 'ResearchStageTrace', 'ResearchSchemaCompatibility', 'ResearchJournal', 'ResearchModelCoordinator', 'EvidenceGainPolicy', 'ResearchTimeouts', 'ResearchDocumentResult', 'ResearchAssistanceHandoff', 'AcademicDiscoveryObserver', 'CompletionPool', 'CompiledResearchEnvelope', 'ResearchRootRuntime', 'ResearchLiveActivity', 'ResearchContinuationLeads', 'ResearchDispatchScope', 'ResearchWorkScheduler', 'ResearchIntelligencePolicy']:
        whole(base + 'research/' + name + '.kt')
    for name in ['research/academic/AcademicModels', 'research/academic/AcademicPublicationStatus', 'agent/AgentContracts', 'agent/ResearchBudget', 'agent/ResearchRunLedger', 'agent/ResearchReaderHealth', 'agent/ResearchEffortAllocation', 'agent/ResearchAcquisitionContext', 'agent/IntelligenceEffort', 'agent/ToolOutcome', 'agent/ToolOperationEffect', 'agent/ReplayUtf8', 'agent/ReplayJsonBytes', 'agent/ToolPayloadMetrics', 'agent/tool/AndroidResearchWorkflow', 'agent/tool/LocalResearchWorkflow', 'agent/tool/DelegationEvidence', 'agent/tool/DelegateOutcome', 'agent/tool/WebToolClassification', 'agent/tool/WebSearchResults', 'agent/tool/SearchUrlIdentity', 'model/ModelDelegationSettings', 'model/EffectiveResearchPlan', 'delegation/DelegationPlan', 'delegation/DelegationTemplate', 'delegation/DelegationCancellation', 'research/academic/ResearchConnectivityGate', 'research/delivery/ResearchDeliveryPacket', 'research/delivery/ResearchDeliveryReceipt', 'research/delivery/ResearchReportContract', 'assist/AssistHandoff']:
        whole(base + name + '.kt')
    whole('app/src/main/java/dev/chungjungsoo/gptmobile/research/reliability/ResearchReliability.kt')
    for name in ['agent/tool/ResearchReaderOutcome', 'agent/tool/SearchEvidenceOutcome', 'research/ReaderCapabilityRegistry', 'delegation/DelegationStepContract', 'context/ProfileReasoningPreference', 'research/ResearchIntelligenceScope', 'agent/ResponseDetail', 'github/GitHubRequestMaterial']:
        whole(base + name + '.kt')
    for name in [
        'research/ReviewedResearchPlan', 'research/feature/ResearchIntelligenceResolver',
        'research/ResearchCorpus', 'research/SharedResearchSources', 'research/academic/AcademicReadRoute',
        'agent/ToolContractFingerprint', 'github/GatewayChatProfilePolicy',
        'model/NumericalClaimCheck', 'model/VisualFenceAdapter', 'model/AnswerDataset',
        'model/AnswerDatasetProjection', 'model/VisualSpecV2', 'model/VisualNumericalValidation',
        'model/DeclarativeDiagram', 'model/TimelinePanels', 'model/AdaptiveAnswerLayout',
    ]:
        whole(base + name + '.kt')
    for path in sorted((root / base / 'research/delivery').glob('*.kt')):
        whole(str(path.relative_to(root)))
    whole(test + 'agent/tool/ResearchPresetDelivery.kt')
    for filename in ['GatewayCapabilityWaitCheckpoint.kt', 'ProviderLimitDecision.kt', 'PublicCaptureBinding.kt',
                     'ResearchTextChunks.kt', 'ResearchCriteria.kt', 'SavedEvidenceAccessDenied.kt']:
        shutil.copy2(args.evidence_base / filename, source / filename)
        receipt['slices'][filename] = evidence['slices'][filename]
    shutil.copy2(args.evidence_base / 'boundary-sources/research/Jsoup.kt', source / 'Jsoup.kt')
    receipt['ports']['Jsoup.kt'] = {'sha256': sha((source / 'Jsoup.kt').read_bytes()), 'boundary': 'Existing evidence host Jsoup boundary; full HTML parser is not qualified.'}
    shutil.copy2(args.evidence_base / 'boundary-sources/research/ProviderPorts.kt', source / 'ProviderPorts.kt')
    receipt['ports']['ProviderPorts.kt'] = {'sha256': sha((source / 'ProviderPorts.kt').read_bytes()), 'boundary': 'Opaque GitHub provider checkpoint metadata; no GitHub provider recovery exercised.'}
    admission = (source / 'AdmissionMetadataPorts.kt').read_text().replace('class CapturedProviderAuthority', '@Serializable class CapturedProviderAuthority')
    (source / 'AdmissionMetadataPorts.kt').write_text(admission)
    receipt['ports']['prepared:AdmissionMetadataPorts.kt']['sha256'] = sha(admission.encode())
    selected(base + 'research/ResearchTaskStore.kt', 'AcceptedResearchTask.kt', '@Serializable\ndata class AcceptedResearchTask(', '@Serializable\ndata class ResearchResumeRequest', 'package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.Serializable\n')
    selected(base + 'agent/tool/AdaptiveWebSearch.kt', 'AppOwnsPageEnrichment.kt', 'internal class AppOwnsPageEnrichment', 'internal class OfficialDiscovery', 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\n')
    selected(base + 'agent/ToolExecutionBudget.kt', 'TruncateUtf8.kt', 'internal fun truncateUtf8(', '/** Reaches page readers', 'package dev.chungjungsoo.gptmobile.data.agent\n')
    selected(base + 'agent/ToolReplaySafety.kt', 'ApprovedReadOnlyAgentTool.kt', 'interface ApprovedReadOnlyAgentTool {', 'internal object ToolReplaySafety', 'package dev.chungjungsoo.gptmobile.data.agent\n')
    selected(base + 'agent/tool/AgentToolResolver.kt', 'ResolvedAgentTool.kt', 'data class ResolvedAgentTool(', 'class AgentToolResolver', 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport dev.chungjungsoo.gptmobile.data.agent.AgentTool\nimport kotlinx.serialization.json.JsonObject\n')
    selected(base + 'agent/ToolResultEnvelope.kt', 'ToolResultError.kt', '    fun error(', '    fun encode(', 'package dev.chungjungsoo.gptmobile.data.agent\ninternal object ToolResultEnvelope {\n')
    with (source / 'ToolResultError.kt').open('a') as stream:
        stream.write('}\n')
    selected(base + 'agent/tool/DelegationFailureClassification.kt', 'OutputLimitClassification.kt', 'internal fun isProviderOutputLimitFailure(', '/** These pre-dispatch', 'package dev.chungjungsoo.gptmobile.data.agent.tool\n')
    selected(base + 'diagnostics/OutputFingerprint.kt', 'OutputLineage.kt', '@Serializable\nenum class OutputOrigin', '\nprivate val modelIdentifier', 'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.Serializable\n')
    selected(base + 'delegation/DelegationAdmissionResolver.kt', 'DelegationReviewMode.kt', '@Serializable\nenum class DelegationReviewMode', '\n\n', 'package dev.chungjungsoo.gptmobile.data.delegation\nimport kotlinx.serialization.Serializable\n')
    selected(base + 'assist/AssistHandoff.kt', 'AssistHandoff.kt', '@Serializable\ndata class AssistSpan', '/** Deterministic immutable', 'package dev.chungjungsoo.gptmobile.data.assist\nimport kotlinx.serialization.Serializable\n')
    receipt['whole_files'].pop(base + 'assist/AssistHandoff.kt')
    selected(base + 'agent/ProviderToolReplay.kt', 'ProviderToolInvocation.kt',
             'package dev.chungjungsoo.gptmobile.data.agent', '/** Only provider adapters stamp')
    port('WorkflowOpaqueAgent.kt', 'agent', '''class CombinedQualityReport
class ProviderWireEvidence
class ProgressDeadlineOutcome(val deadline:String)
class AgentContractVersion
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
class ToolBatchProgress
class ProgressiveToolCatalog
class CombinedBudgetExceeded:IllegalStateException()
object ToolArgumentValidator { fun errors(value:kotlinx.serialization.json.JsonObject,schema:kotlinx.serialization.json.JsonObject):List<String> = error("Reader argument validation is outside this callback fixture") }
''', 'Opaque DTOs and disabled Combined integration; no provider adapters, tool schemas or Combined execution are exercised.')
    port('WorkflowGatewayDtos.kt', 'dto.openai.response', 'class GatewayProgress\nclass GatewayGenerationTiming\nclass GatewayDeliveryTiming\n', 'No Gateway transport exercised.')
    port('WorkflowGatewayMetadata.kt', 'network.gateway', 'class GatewayResponseMetadata\n', 'No Gateway transport exercised.')
    port('WorkflowNetworkDtos.kt', 'network', 'class ReasoningControlReceipt\nclass ProviderResponseTiming\nclass ProviderReportedCharge\n', 'No provider observation parsing exercised.')
    port('WorkflowContextDtos.kt', 'context', 'class ExecutionRequestDetails\nclass ToolExecutionMode\n', 'Opaque request display metadata; actual physical boundary and receipt are prerequisite owners.')
    port('WorkflowLocalDtos.kt', 'localruntime', 'class LocalInferencePhase\nclass GgufNativeProgress\nclass LocalInferenceMetrics\nclass LocalAdmissionReceipt\n', 'No local runtime exercised.')
    port('WorkflowPermissionDtos.kt', 'permissions', 'class PersonalDataProvenance\n', 'No live personal-data grants exercised.')
    port('WorkflowGitHubDtos.kt', 'github', 'class GitHubPlanningContext\n', 'No GitHub tool execution exercised.')
    port('WorkflowLogging.kt', 'diagnostics', 'object AppLogRecorder { fun record(category:String,message:String,level:String="I") = Unit }\n', 'Logging is a no-op and not qualified.')
    port('WorkflowCrawlerContext.kt', 'crawl', 'class CrawlerAcquisitionOnly: kotlin.coroutines.AbstractCoroutineContextElement(Key) { companion object Key:kotlin.coroutines.CoroutineContext.Key<CrawlerAcquisitionOnly> }\n', 'Crawler physical adapters are a separate qualification; marker context only.')
    # The runtime prerequisite already contains the marketplace catalog.
    port('SharedSearchPort.kt', 'agent.tool', 'class SharedTurnSearch\n',
         'Optional attachment on resolved tools. The test supplies discovery and reader callbacks.')
    gateway_package = 'package dev.chungjungsoo.gptmobile.data.network.gateway\n'
    selected(base + 'network/gateway/GatewayAvailability.kt', 'GatewayAvailabilityModel.kt',
             'internal fun validGatewayAvailabilityModel(', '\n', gateway_package)
    selected(base + 'network/gateway/GatewayExclusivePolicy.kt', 'GatewayExclusiveConnectionKey.kt',
             'internal fun gatewayExclusiveConnectionKey(', 'internal fun IntelligenceEffort?.gatewayExclusiveLevel(',
             gateway_package + 'import dev.chungjungsoo.gptmobile.data.research.researchHash\n')
    # Use the production receipt identifier without importing Android crash-report infrastructure.
    context = base + 'diagnostics/IssueReportContext.kt'
    identifier = next(line for line in (root / context).read_text().splitlines() if 'fun identifierHash(' in line)
    selected(context, 'WorkflowIdentifiers.kt', '        private fun digest(kind:', '\n}',
             'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport java.security.MessageDigest\n'
             'object IssueReportContext {\n' + identifier + '\n')
    classes = []
    # Delivery must execute with the workflow so a successful acquisition cannot
    # mask failed recovery, publication or access checks.
    for suite in ('ResearchDeliveryTest', 'ResearchDeliveryBoundaryTest', 'ResearchDeliveryPublicationTest'):
        whole(test + 'research/delivery/' + suite + '.kt')
        classes.append('dev.chungjungsoo.gptmobile.data.research.delivery.' + suite)
    for path in ['agent/tool/AndroidResearchWorkflowTest', 'research/ResearchLiveActivityTest', 'research/ResearchContinuationLeadsTest', 'research/ResearchModelCoordinatorTest', 'research/ResearchSourceDiversityTest', 'research/ResearchSourceReservationsTest', 'research/ResearchQuestionSpreadTest', 'research/ResearchReaderWaveTest', 'research/ResearchCompletionAssessmentTest', 'agent/ResearchEffortAllocationTest', 'agent/ResearchBudgetTest', 'agent/ResearchReaderHealthTest', 'agent/ResearchRunLedgerTest']:
        if (root / (test + path + '.kt')).exists():
            whole(test + path + '.kt')
            classes.append('dev.chungjungsoo.gptmobile.data.' + path.replace('/', '.'))
    cp = ':'.join(str(path) for path in deps.glob('*.jar') if not path.name.startswith('ktlint'))
    command = ['java', '-Xmx900m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(deps / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    result = subprocess.run(command, capture_output=True, text=True)
    (out / 'compile.log').write_text(result.stdout + result.stderr)
    receipt['compile_exit'] = code = result.returncode
    print('compile', code, result.stdout + result.stderr)
    if code == 0:
        command = ['java', '-ea', '-Xmx512m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *classes]
        receipt['test_command'] = command
        result = subprocess.run(command, capture_output=True, text=True, timeout=180)
        (out / 'test.log').write_text(result.stdout + result.stderr)
        receipt['test_exit'] = code = result.returncode
        match = re.search(r'OK \((\d+) tests\)', result.stdout)
        receipt['tests_executed'] = int(match[1]) if match else None
        print('test', code, result.stdout + result.stderr)
    receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code


if __name__ == '__main__':
    raise SystemExit(main())
