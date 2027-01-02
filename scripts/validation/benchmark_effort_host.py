#!/usr/bin/env python3
"""Exercise six-level benchmark enrollment, accepted context and per-invocation usage on the JVM.

The production experiment owner, persisted batch declarations, profile and task declarations
are compiled, together with the complete invocation usage collector and token reconciler.
The exact provider-charge observer and all-in charge reducer also execute, including
decimal precision, physical/generation ownership, incomplete coverage and replay guards.
Ordinary invocation charge capture and export distinguish exact reported decimals from
token-price estimates; the full InvocationRoundAccounting/Room path remains outside this runner.
Unrelated Android/runtime and provider event DTOs are ports. The actual paired-plan admission,
per-item frozen-manifest selection, retry rejection and descriptive aggregation execute here.
Quality graders are an explicit failing port: projection tests supply separate observed axes.
Tests execute no model request and do not qualify Android rendering, task orchestration,
existing quality graders or actual model quality/latency.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from gateway_remaining_jvm import PINS


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for old in source.glob('*.kt'):
        old.unlink()
    jars = [args.dependencies / name for name in PINS]
    for jar in jars:
        if sha(jar.read_bytes()) != PINS[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    receipt = dict(scope=__doc__, dependencies=PINS, whole_files=[], declarations=[], ports={}, commands=[], live_requests=False,
                   source_revision=subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip(),runner_sha256=sha(Path(__file__).read_bytes()))

    def whole(path):
        raw = (root/path).read_bytes()
        (source/Path(path).name).write_bytes(raw)
        receipt['whole_files'].append(dict(path=path,source_sha256=sha(raw)))

    def declaration(path,start,end=None):
        raw=(root/base/path).read_bytes()
        text=raw.decode()
        first=text.index(start)
        selected=text[first:text.index(end,first)] if end else text[first:]
        receipt['declarations'].append(dict(path=base+path,source_sha256=sha(raw),start=start,end=end,compiled_sha256=sha(selected.encode())))
        return selected

    for owner in ['benchmark/BenchmarkEffortComparison','benchmark/BenchmarkInvocationUsage','benchmark/BenchmarkProviderCharges','network/ProviderReportedCharge','network/ProviderServingRouteEvidence','network/ProviderRequestIdentity','agent/ProviderUsageAccounting','context/ProfileReasoningPreference','agent/IntelligenceEffort','agent/ResponseDetail','github/GitHubRequestMaterial','database/entity/PlatformV2','model/ClientType']:
        whole(base+owner+'.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkEffortComparisonTest.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkInvocationUsageTest.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkProviderChargesTest.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderReportedChargeTest.kt')
    whole(base+'accounting/InvocationUsageEvidence.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationUsageEvidenceTest.kt')
    def header(package):
        return 'package dev.chungjungsoo.gptmobile.data.'+package+'\nimport kotlinx.serialization.*\nimport kotlinx.serialization.json.*\n'
    # Compile the mapper and real header-field defaults together. Omit the
    # unrelated streaming body fields and the Android-only race controller.
    pieces={
        'InstantControl.kt': header('benchmark') + 'class BenchmarkInstantRaceControl private constructor()',
        'HeaderCapture.kt': (
            header('network')
            + declaration('network/OpenAIAPIImpl.kt', 'internal fun openRouterHeaderChunk(', '/** Join a terminal response')
            + declaration('dto/openai/response/ChatCompletionChunk.kt', 'data class ChatCompletionChunk(', '    @SerialName("choices")')
            + ')'
        ),
        'ReasoningMode.kt': header('context')+declaration('context/ReasoningPolicy.kt','@Serializable\nenum class ReasoningMode','@Serializable\nenum class ReasoningTemplateControl'),
        'Queue.kt': header('benchmark')+'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.audit.*\nimport dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings\n'+declaration('benchmark/BenchmarkBatchModels.kt','@Serializable\nenum class BenchmarkBatchState','@Serializable\ndata class BenchmarkAttempt(')+declaration('benchmark/BenchmarkBatchModels.kt','internal fun PlatformV2.benchmarkSnapshot()', '\n'),
        'RequestContext.kt': header('benchmark')+'import kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\nimport dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort\n'+declaration('benchmark/BenchmarkExecutionPolicy.kt','class BenchmarkRequestContext(', '@Serializable\ndata class BenchmarkProfileSettings('),
        'BenchmarkCase.kt': header('benchmark')+declaration('benchmark/BenchmarkRunner.kt','@kotlinx.serialization.Serializable\ndata class BenchmarkCase(', '\nfun benchmarkSuite('),
        'Metrics.kt': header('benchmark')+declaration('benchmark/BenchmarkTaskEfficiency.kt','@Serializable\ndata class BenchmarkTaskEfficiency(', '\nfun benchmarkTaskEfficiency('),
        'ProviderTiming.kt': header('benchmark')+declaration('benchmark/BenchmarkModels.kt','/** Transport observations', '\n/** Adapter reports'),
        'Execution.kt': header('benchmark')+declaration('benchmark/BenchmarkCoverage.kt','internal fun BenchmarkSample.knownExecuted()', '/** A retained plan')+declaration('benchmark/BenchmarkCoverage.kt','internal fun BenchmarkSample.isRunPreparationSample()', '\nfun benchmarkCoverage(')+declaration('benchmark/BenchmarkComparisonBinding.kt','internal fun benchmarkUniqueRuns('),
        'RepairReceipts.kt': header('benchmark')+declaration('benchmark/BenchmarkFinalRepair.kt','@Serializable\ndata class BenchmarkFinalRepairReceipt(', '\ninternal fun benchmarkFinalRepairKind(')+declaration('benchmark/BenchmarkToolAssessment.kt','@Serializable\ndata class BenchmarkAssistedOutcome(', '\ninternal data class BenchmarkPublicScalar'),
        'Cohort.kt': header('benchmark')+'internal object DynamicScoreEngine {\n'+declaration('benchmark/DynamicScoreEngine.kt','    fun cohort(', '\n    fun snapshot(')+'\n}\n',
        'Retry.kt': header('benchmark')+'import java.util.UUID\n'+declaration('benchmark/BenchmarkRetry.kt','/** Dedicated audits', '\n/**\n * Select positively'),
    }
    for name,text in pieces.items():
        (source/name).write_text(text)
    ports={
        'Android.kt':'package android.os\ninterface Parcelable\n',
        'Room.kt':'package androidx.room\nannotation class Entity(val tableName:String)\nannotation class ColumnInfo(val name:String,val defaultValue:String="")\nannotation class PrimaryKey(val autoGenerate:Boolean=false)\n',
        'Parcelize.kt':'package kotlinx.parcelize\nannotation class Parcelize\n',
        'Model.kt':header('model')+'object GeminiSafetySettings { const val BLOCK_NONE="BLOCK_NONE" }\n@Serializable class ModelDelegationSettings\n@Serializable data class ChatAttachment(val id:String="")\n',
        'Audit.kt':header('audit')+'@Serializable class AppAuditModelBenchmarkBinding\n@Serializable data class AppAuditRun(val pendingEntries:List<String> = emptyList())\n',
        'Native.kt':header('localruntime')+'@Serializable class CpuExperimentTrial\ndata class RuntimeExecutionReceipt(val knownDispatched:Boolean=false,val physicalAttemptId:String?=null)\n',
        'Agent.kt':header('agent')+'''
enum class ProviderUsagePhase { INITIAL, INTERIM, FINAL }
sealed interface ProviderEvent {
 data class Usage(val inputTokens:Int?=null,val outputTokens:Int?=null,val reasoningTokens:Int?=null,val cumulative:Boolean=true,val inputSource:String="provider_reported",val outputSource:String="provider_reported",val phase:ProviderUsagePhase=ProviderUsagePhase.FINAL,val finishReason:String?=null,val invocationId:String?=null,val advisoryRole:String?=null,val reasoningControlReceipt:dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt?=null,val providerResponseTiming:dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming?=null,val reportedCharge:dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge?=null):ProviderEvent
}
''',
        'Network.kt':header('network')+'data class ReasoningControlReceipt(val physicalAttemptId:String?=null)\ndata class ProviderResponseTiming(val physicalAttemptIdHash:String?=null)\n',
        'BenchmarkPorts.kt':header('benchmark')+'''
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
@Serializable enum class BenchmarkMode { STANDARD, APP_AUDIT, QUICK, FULL, DIAGNOSTIC, PERFORMANCE, CPU_EXPERIMENT, DELEGATION }
@Serializable enum class BenchmarkExecutionPolicy { DETERMINISTIC_CAPABILITY_V1, INTELLIGENT_EXECUTION_V1, PROFILE_SETTINGS_V1 }
@Serializable enum class BenchmarkStructuredOutputMode { NATIVE_JSON_SAFE_V1 }
@Serializable enum class BenchmarkSetupMode { FULL_QUALIFICATION }
@Serializable class BenchmarkOutputBudgetDecision
const val BENCHMARK_OUTPUT_FIXED_POLICY="fixed"
@Serializable class BenchmarkEngineeringPlan(val cohortId:String="unused")
@Serializable enum class BenchmarkEngineeringLane { TEXT }
@Serializable data class BenchmarkEngineeringBudget(val outputTokensPerGeneration:Int=1024)
@Serializable data class BenchmarkPerformanceTrial(val dimension:Dimension=Dimension.TEXT) { enum class Dimension { TEXT } }
@Serializable class BenchmarkIntelligenceQuestion
object IntelligenceBenchmark { const val CATEGORY="intelligence" }
object BenchmarkSuiteRegistry { const val VERSION=19; fun cases(mode:BenchmarkMode, seed:Long):List<BenchmarkCase> = error("Current-suite retry is outside this scope") }
fun benchmarkSuiteForVersion(version:Int, mode:BenchmarkMode, seed:Long):List<BenchmarkCase> = error("Suite generation is independently qualified")
fun benchmarkManifestIssue(cases:List<BenchmarkCase>):String? = error("Manifest schema validation is independently qualified")
@Serializable class BenchmarkEfficiencyObservations
@Serializable class BenchmarkEvidenceScopes
enum class BenchmarkOutcome { PASSED, FAILED, ERROR, SKIPPED, UNSUPPORTED }
data class Phase(val nativeStage:String="",val nativeOperationId:Long?=null)
data class Controls(val requestedIntelligenceEffort:String?=null,val transmittedControl:String?=null,val acknowledgedEffort:String?=null)
@Serializable class BenchmarkValidationResult
@Serializable class BenchmarkReasoningControlEvidence
data class BenchmarkRoundMetrics(val round:Int,val inputTokens:Int,val outputTokens:Int,val estimatedOutput:Boolean,val finishReason:String?,val terminalReceived:Boolean,val reasoningControls:List<Controls> = emptyList(),val reasoningControlsTruncated:Boolean=false,val invocationUsage:List<BenchmarkInvocationUsage> = emptyList(),val invocationUsageTruncated:Boolean=false,val providerTimingObservations:List<BenchmarkProviderTimingReceipt> = emptyList(),val reportedModelIds:List<String> = emptyList())
data class BenchmarkSample(val testId:String,val label:String,val category:String,val outcome:BenchmarkOutcome,val requestDispatched:Boolean?=null,val terminalReceived:Boolean?=null,val physicalRequestIds:List<String> = emptyList(),val dispositionOnly:Boolean=false,val warmup:Boolean=false,val requestAdmitted:Boolean?=null,val runtimeExecutions:List<RuntimeExecutionReceipt> = emptyList(),val phaseIntervals:List<Phase> = emptyList(),val outputCharacters:Int=0,val chunks:Int=0,val rounds:List<BenchmarkRoundMetrics> = emptyList(),val providerHttpStatus:Int?=null,val runtimeStage:String?=null,val failure:BenchmarkFailure?=null,val inputTokens:Int=0,val outputTokens:Int=0,val inputTokenConfidence:String="unknown",val outputTokenConfidence:String="unknown",val invocationUsageTracked:Boolean=false,val assistedOutcome:BenchmarkAssistedOutcome?=null,val firstTextMs:Long?=null)
data class BenchmarkRun(val id:String,val profileUid:String,val profileName:String,val provider:String,val model:String,val configKey:String,val local:Boolean,val mode:BenchmarkMode,val startedAt:Long,val caseManifest:List<BenchmarkCase>?=null,val effortTrial:BenchmarkEffortTrial?=null,val samples:List<BenchmarkSample> = emptyList(),val finished:Boolean=true,val canceled:Boolean=false,val stoppedReason:String?=null,val appCommit:String="",val installedApkSetSha256:String?=null,val executionPolicy:BenchmarkExecutionPolicy?=null,val endedAt:Long?=null,
 val suiteVersion:Int=19,val measurementVersion:Int=4,val scoringVersion:Int=4,val device:String="",val powerPolicy:String="",val networkPolicy:String="",val loadRegime:String="unknown",val cacheRegime:String="unknown",val capabilityManifest:Set<String> = emptySet(),val fixtureContextTokens:Int?=null,val backend:String?=null,val accelerator:String?=null,val runtimeVersion:String="",val fixtureManifestHash:String?=null,val deadlinePolicy:String?=null,val structuredOutputMode:BenchmarkStructuredOutputMode?=null,val structuredSchemaModes:Map<String,BenchmarkStructuredOutputMode> = emptyMap(),val fixtureExecutionPolicy:String?=null,val resumedFromCheckpoint:Boolean=false,val engineeringPlan:BenchmarkEngineeringPlan?=null,val fixtureRotationSeed:Long?=null)
object ReferenceTextTokenizer { const val VERSION="reference-lexical4-v1" }
fun benchmarkStructuredFormatCohort(run:BenchmarkRun):String=""
fun benchmarkTimingRuntimeContexts(run:BenchmarkRun):List<String> = emptyList()
data class ComparisonBinding(val samplesWithoutObservedRoute:Int=1,val observedRoutes:List<String> = emptyList(),val samplesWithoutObservedModel:Int=1,val observedModels:List<String> = emptyList(),val observedCacheRegime:String="unknown",val identity:String="",val workloadIdentity:String="")
fun benchmarkComparisonBinding(run:BenchmarkRun)=ComparisonBinding()
fun benchmarkTaskEfficiency(run:BenchmarkRun):BenchmarkTaskEfficiency=error("Metrics aggregation is independently qualified; these tests provide explicit observations.")
fun benchmarkEffortQuality(run:BenchmarkRun):BenchmarkEffortQuality=error("Original grading is independently qualified; these tests provide explicit observed quality axes.")
fun benchmarkHash(value:String)=java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
'''
    }
    for name,text in ports.items():
        (source/name).write_text(text)
        receipt['ports'][name]=sha(text.encode())
    cp=os.pathsep.join(map(str,jars))
    command=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-Xplugin='+str(args.dependencies/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar'),*map(str,sorted(source.glob('*.kt')))]
    receipt['commands'].append(command)
    compiled=subprocess.run(command,capture_output=True,text=True)
    (out/'compile.log').write_text(compiled.stdout+compiled.stderr)
    receipt['compile_exit']=compiled.returncode
    if compiled.returncode:
        (out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
        print(compiled.stdout+compiled.stderr)
        return compiled.returncode
    command=['java','-ea','-Xmx256m','-cp',os.pathsep.join([str(out/'tests.jar'),cp]),'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortComparisonTest','dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInvocationUsageTest','dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkProviderChargesTest','dev.chungjungsoo.gptmobile.data.network.ProviderReportedChargeTest','dev.chungjungsoo.gptmobile.data.accounting.InvocationUsageEvidenceTest']
    receipt['commands'].append(command)
    tested=subprocess.run(command,capture_output=True,text=True)
    logs=tested.stdout+tested.stderr
    (out/'junit.log').write_text(logs)
    passed=re.search(r'OK \((\d+) tests\)',logs)
    receipt.update(test_exit=tested.returncode,tests_run=int(passed[1]) if passed else None)
    for owner in receipt['whole_files']+receipt['declarations']:
        if sha((root/owner['path']).read_bytes()) != owner['source_sha256']:
            raise SystemExit('Source changed during validation: '+owner['path'])
    (out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
    print(logs)
    return tested.returncode


if __name__=='__main__':
    raise SystemExit(main())
