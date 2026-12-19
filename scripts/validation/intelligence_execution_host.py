#!/usr/bin/env python3
"""Execute accepted effort policy and ordinary workflow behavior against real JVM contracts.

Compiles the complete changed policy, workflow, turn binding, effort, profile preference,
active controls, request budget, output/answer wrappers and AgentContracts owners.
Source-exact output-lineage and reasoning-mode declarations are included.
Network exception classification, the local replan calculation, tool stream admission
and reviewer patching are compiled whole. Native admission exception construction,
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
             'kotlin-script-runtime-2.4.20.jar', 'annotations-23.0.0.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    plugin = (args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar').resolve()
    for jar in jars + [plugin]:
        if not jar.is_file() or sha(jar) not in pins.get(jar.name, set()):
            raise ValueError('Dependency differs from repository pins: ' + jar.name)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = ['AdaptiveIntelligenceControllerTest', 'IntelligenceResearchPacketTest', 'IntelligenceEffortTest', 'IntelligenceExecutionPolicyTest', 'IntelligenceWorkflowSessionTest', 'IntelligenceTurnExecutionTest', 'IntelligencePublicationTest', 'IntelligenceCheckpointJournalTest', 'AnswerValidationFailureTest', 'ProviderFailureFallbackTest', 'UnsentCapacityReplanTest', 'ResearchAnswerPatchTest',
             'BoundedTaskReasoningTest', 'RequestedNumericAnswerTest', 'StructuredTaskVerificationTest', 'AnswerValidationStructuredTest']
    network_tests = ['ProviderReportedChargeTest', 'NetworkFailureKindTest']
    owners = ['agent/AdaptiveIntelligenceController.kt', 'agent/ResponseDetail.kt', 'model/AnswerDataset.kt', 'model/VisualSpecV2.kt', 'model/VisualNumericalValidation.kt', 'model/AnswerVisualCompletion.kt', 'model/NumericalClaimCheck.kt', 'agent/IntelligenceResearchPacket.kt', 'agent/IntelligenceEffort.kt', 'agent/IntelligenceExecutionPolicy.kt', 'agent/IntelligenceWorkflowSession.kt', 'agent/IntelligenceCheckpointJournal.kt',
              'agent/IntelligenceTurnExecution.kt', 'agent/AgentContracts.kt',
              'agent/UnsentCapacityReplan.kt', 'agent/ToolRoundAdmission.kt', 'network/NetworkFailureKind.kt', 'agent/ResearchAnswerPatch.kt',
              'context/ProfileReasoningPreference.kt', 'agent/AnswerValidationSession.kt', 'agent/ProviderFailureFallback.kt',
              'agent/AnswerOnlySynthesisScope.kt', 'agent/IntelligenceRunControl.kt', 'network/WorkerRequestBudget.kt', 'context/RequestDeadlineReceipt.kt',
              'network/ProviderReportedCharge.kt', 'network/ProviderServingRouteEvidence.kt', 'network/ProviderRequestIdentity.kt',
              'agent/OutputLimitRecoverySession.kt', 'agent/ContinuationTextProgress.kt', 'agent/LongResponsePolicy.kt',
              'agent/ProviderUsageAccounting.kt', 'diagnostics/OutputPublication.kt',
              'agent/RequestedFinalOutput.kt', 'agent/RequestedNumericAnswer.kt', 'agent/LinearAnswerVerification.kt',
              'agent/BoundedTaskReasoning.kt', 'agent/StructuredTaskVerification.kt',
              'agent/RequestedFiniteAnswer.kt', 'agent/tool/FiniteReasoning.kt', 'github/GitHubRequestMaterial.kt']
    paths = [base + path for path in owners] + ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/' + name + '.kt' for name in tests] + ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/' + name + '.kt' for name in network_tests]
    hashes = {}
    for name in paths:
        path = root / name
        (source / path.name).write_bytes(path.read_bytes())
        hashes[name] = sha(path)
    lineage_path = base + 'diagnostics/OutputFingerprint.kt'
    lineage_source = (root / lineage_path).read_text()
    start = lineage_source.index('@Serializable\nenum class OutputOrigin')
    end = lineage_source.index('\nprivate val modelIdentifier', start)
    lineage = lineage_source[start:end]
    (source / 'OutputLineage.kt').write_text('package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.Serializable\n' + lineage)
    mode_path = base + 'context/ReasoningPolicy.kt'
    mode_source = (root / mode_path).read_text()
    mode = mode_source[mode_source.index('@Serializable\nenum class ReasoningMode'):mode_source.index('\n\n@Serializable\nenum class ReasoningTemplateControl')]
    (source / 'ReasoningMode.kt').write_text('package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n' + mode)
    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\n'
    ports = {
        'UnusedAgentDtos.kt': header('agent') + '''
class CombinedQualityReport
class ProviderToolInvocation
class ProviderWireEvidence
class ProgressDeadlineOutcome(val deadline: String)
class AgentContractVersion
class ToolPayloadMetrics
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
class ToolBatchProgress
''',
        'UnusedGatewayDtos.kt': header('dto.openai.response') + 'class GatewayProgress\nclass GatewayGenerationTiming\nclass GatewayDeliveryTiming\n',
        'UnusedGatewayMetadata.kt': header('network.gateway') + 'class GatewayResponseMetadata\n',
        'UnusedNetworkDtos.kt': header('network') + 'class ProviderLimitDecision\nclass ReasoningControlReceipt\nclass ProviderResponseTiming\n',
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
object ToolArgumentValidator { fun errors(value: kotlinx.serialization.json.JsonObject, schema: kotlinx.serialization.json.JsonObject): List<String> = error("Schema validation is outside this host fixture") }
''',
        'UnexercisedOutputBoundaries.kt': header('agent') + '''
class CombinedExecutionContext
object CombinedWordCounter { fun count(value: String): Int = error("Combined output is outside this host fixture") }
object LongResponseContinuationContext { fun build(value: String, tokens: Int, repeated: Int): String = error("Continuation context admission is outside this host fixture") }
object ReplayUtf8 { fun byteCount(value: String) = value.toByteArray().size }
internal object OutputContinuationFailure {
    fun opening(error: Exception, trigger: ContinuationTrigger, saved: Int, count: Int, cap: Int?) = ProviderEvent.Failed(error.message.orEmpty())
    fun annotate(error: ProviderEvent.Failed, saved: Int, count: Int, cap: Int?) = error
}
object GatewayOutcomeRecovery { const val ERROR_CODE = "TOOL_OUTCOME_UNKNOWN"; fun requiresReconciliation(message: String, code: String?) = code == "TOOL_OUTCOME_UNKNOWN" }
fun toolRepeatKey(call: ProviderEvent.ToolCall): String = error("Tool execution is outside this host fixture")
fun kotlinx.coroutines.flow.Flow<ProviderEvent>.stopAtUnknownGatewayOutcome() = this
fun kotlinx.coroutines.flow.Flow<ProviderEvent>.withAssistantTextMarkupGuard(validateSearchClaims: Boolean) = this
fun isRecoverableStreamFailure(message: String) = false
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
        'AdmissionFailureBoundary.kt': header('context') + 'class RequestCapacityException: IllegalStateException()\n',
        'NetworkFailureBoundary.kt': header('network') + '''
class ErrorDetail(val message: String, val code: String?, val failureDetails: kotlinx.serialization.json.JsonObject?)
fun providerExceptionDetails(error: Exception, partialOutput: Boolean): ErrorDetail? = error("Native admission exception construction is outside this host fixture")
''',
        'LoggingBoundary.kt': header('diagnostics') + 'object AppLogRecorder { fun record(tag: String, message: String, level: String = "I") {} }\n',
        'OutputLimitBoundary.kt': header('agent.tool') + 'fun isProviderOutputLimitFailure(value: String) = value.contains("output limit", true)\n',
        'ReplacementHash.kt': header('research') + 'fun researchHash(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }\n',
    }
    for name, value in ports.items():
        (source / name).write_text(value)
    receipt = {
        'schema': 'intelligence.execution-host.v1', 'scope': __doc__,
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_binding': 'EXACT_WORKING_TREE_BYTES', 'whole_files': hashes,
        'declaration_slices': {
            lineage_path: {'source_sha256': sha(root / lineage_path), 'declaration_sha256': hashlib.sha256(lineage.encode()).hexdigest(), 'start_marker': '@Serializable\nenum class OutputOrigin', 'end_marker': '\nprivate val modelIdentifier'},
            mode_path: {'source_sha256': sha(root / mode_path), 'declaration_sha256': hashlib.sha256(mode.encode()).hexdigest(), 'start_marker': '@Serializable\nenum class ReasoningMode', 'end_marker': '\n\n@Serializable\nenum class ReasoningTemplateControl'}
        },
        'ports': {name: {'sha256': hashlib.sha256(value.encode()).hexdigest(), 'purpose': 'Unused DTOs, logging, unrelated Combined/schema checks, output transport markup/failure classification and no-tools protocol boundaries. Numeric/final-output contracts, publication, workflow, policy, active controls and request budgets are compiled whole; no fixture replaces their behavior.'} for name, value in ports.items()},
        'runner_sha256': sha(Path(__file__)), 'verification_manifest_sha256': sha(root / 'gradle/verification-metadata.xml'),
        'dependency_sha256': {jar.name: sha(jar) for jar in jars + [plugin]},
        'test_cases': {name: re.findall(r'@Test\s+fun (\w+)\(', (source / (name + '.kt')).read_text()) for name in tests + network_tests},
        'commands': [],
        'not_run': ['Live provider quality or latency comparison', 'Real shared task ledger admission and accounting', 'Repository and dispatcher integration', 'Combined semantic coverage and JSON schema validation', 'Gateway recovery, transport markup, full runner admission, native exception metadata and continuation error classification', 'Android storage, lifecycle, rendering and full build', 'InvocationLedgerTest (requires full application test dependencies)']
    }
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
    passed = compiled and run('junit', ['java', '-ea', '-Xmx256m', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.agent.' + name for name in tests], *['dev.chungjungsoo.gptmobile.data.network.' + name for name in network_tests]])
    unchanged = all(sha(root / name) == digest for name, digest in hashes.items()) and sha(Path(__file__)) == receipt['runner_sha256'] and all(sha(root / name) == entry['source_sha256'] for name, entry in receipt['declaration_slices'].items())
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
