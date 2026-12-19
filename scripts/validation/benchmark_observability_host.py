#!/usr/bin/env python3
"""Exercise benchmark observability reducers and exact-route reasoning receipts on the JVM.

Whole production reducers, wire receipt parsing, catalog lookup, monotonic phase
timeline and token-accounting declarations are tested. DTO ports supply unrelated
Android/model envelopes; no Android dispatch, Compose, storage, native execution,
provider capability negotiation or live request is qualified by this harness.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
from gateway_remaining_jvm import PINS


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    generated = out / "source"
    generated.mkdir(parents=True, exist_ok=True)
    for old in generated.glob("*.kt"):
        old.unlink()
    pins = PINS
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if sha(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit("Pinned dependency mismatch: " + jar.name)
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
    receipt = {
        "scope": __doc__, "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "source_state": "Working-tree file/slice hashes bind the exact tested content.",
        "runner_sha256": sha(Path(__file__).read_bytes()), "whole_files": [], "declaration_slices": [], "ports": {},
        "dependencies": pins, "commands": [], "test_cases": {}, "live_requests": False
    }

    def whole(path):
        raw = (root / path).read_bytes()
        (generated / Path(path).name).write_bytes(raw)
        receipt["whole_files"].append({"path": path, "source_sha256": sha(raw), "compiled_sha256": sha(raw)})
        return raw.decode()

    def declaration(path, start, end):
        raw = (root / base / path).read_bytes()
        body = raw.decode()
        a = body.index(start)
        b = body.index(end, a + len(start))
        selected = body[a:b]
        receipt["declaration_slices"].append({"path": base + path, "source_sha256": sha(raw), "start_marker": start, "end_marker": end, "declaration_sha256": sha(selected.encode())})
        return selected

    owners = [
        "benchmark/BenchmarkElapsedAccounting", "benchmark/BenchmarkMatchedModes",
        "benchmark/BenchmarkComparisonBinding", "benchmark/BenchmarkEfficiencyObservations",
        "benchmark/BenchmarkEvidenceScopes", "network/ReasoningControlReceipt",
        "benchmark/BenchmarkServingRoutes", "network/ProviderServingRouteEvidence",
        "network/ProviderRequestIdentity", "network/ProviderElapsedClock", "context/ExecutionRequestDetails",
        "network/ReasoningDecisionEvidence", "openrouter/OpenRouterCatalogLimits",
        "openrouter/OpenRouterModel", "agent/IntelligenceEffort", "benchmark/BenchmarkControlledReasoning",
        "database/entity/PlatformV2", "model/ClientType", "context/ProfileReasoningPreference",
        "benchmark/BenchmarkInvocationUsage", "agent/ProviderUsageAccounting", "benchmark/BenchmarkProgressNotices",
        "network/ProviderReportedCharge", "benchmark/BenchmarkProviderCharges"
    ]
    for owner in owners:
        whole(base + owner + ".kt")
    tests = [
        "benchmark/BenchmarkElapsedAccountingTest", "benchmark/BenchmarkMatchedModesTest",
        "benchmark/BenchmarkEfficiencyObservationsTest", "network/ReasoningDecisionEvidenceTest",
        "openrouter/OpenRouterCatalogLimitsTest", "benchmark/BenchmarkControlledReasoningTest",
        "network/ProviderServingRouteEvidenceTest", "benchmark/BenchmarkServingRoutesTest", "benchmark/BenchmarkProgressNoticesTest"
    ]
    for test in tests:
        path = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/" + test + ".kt"
        body = whole(path)
        receipt["test_cases"][test] = re.findall(r"@Test\s+fun ([A-Za-z0-9_]+)\(", body)
    header = "package dev.chungjungsoo.gptmobile.data.benchmark\nimport kotlinx.serialization.Serializable\n"
    declarations = {
        "PhaseTimeline.kt": header + "import dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeProgress\n" + declaration("benchmark/BenchmarkMeasurement.kt", "@Serializable\ndata class BenchmarkPhaseInterval(", "internal fun benchmarkUsageConfidence"),
        "Distribution.kt": header + "import kotlin.math.ceil\nimport kotlin.math.sqrt\n" + declaration("benchmark/BenchmarkPerformance.kt", "@Serializable\ndata class BenchmarkDistribution", "@Serializable\ndata class BenchmarkPerformanceMetric") + declaration("benchmark/BenchmarkPerformance.kt", "internal fun benchmarkDistribution(", "@Serializable\ndata class BenchmarkPerformanceObservation") + "internal object DynamicScoreEngine {\n" + declaration("benchmark/DynamicScoreEngine.kt", "    fun median(values:", "    fun cohort(") + "}\n",
        "EffortHelpers.kt": header + declaration("benchmark/BenchmarkTaskEfficiency.kt", "private fun BenchmarkSample.hasTaskDispatchEvidence", "@Serializable\ndata class BenchmarkEngineeringExperimentEffort"),
        "EffortEnvelope.kt": header + declaration("benchmark/BenchmarkTaskEfficiency.kt", "@Serializable\ndata class BenchmarkTaskEfficiency(", "fun benchmarkTaskEfficiency("),
        "ExecutionEvidence.kt": header + declaration("benchmark/BenchmarkCoverage.kt", "internal fun BenchmarkSample.knownExecuted", "/** A retained plan") + declaration("benchmark/BenchmarkCoverage.kt", "internal fun BenchmarkSample.isRunPreparationSample", "fun benchmarkCoverage("),
        "PhysicalOwners.kt": header + declaration("benchmark/BenchmarkOutputBudget.kt", "internal fun BenchmarkSample.readinessPhysicalIdentities", "/** Single-generation calibration"),
        "ToolDimensions.kt": header + declaration("benchmark/BenchmarkToolAssessment.kt", "@Serializable\ndata class BenchmarkToolAssessment(", "internal fun benchmarkToolDimensions(") + declaration("benchmark/BenchmarkToolAssessment.kt", "@Serializable\ndata class BenchmarkToolArgumentEvidence(", "/** Only declared field"),
        "ReasoningMode.kt": "package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n" + declaration("context/ReasoningPolicy.kt", "@Serializable\nenum class ReasoningMode", "/**"),
        "ReasoningEvidenceEnvelope.kt": header + "import kotlinx.serialization.json.JsonObject\n" + declaration("benchmark/BenchmarkReasoningControlEvidence.kt", "@Serializable\ndata class BenchmarkReasoningControlEvidence(", "/** Explicit owner"),
        "ReasoningConfirmationOwner.kt": header + declaration("benchmark/BenchmarkReasoningControlEvidence.kt", "@Serializable\ndata class BenchmarkSettingsConfirmationOwner(", "internal fun BenchmarkSample.withVerifiedRoundSettings"),
        "RequestIdentity.kt": header + declaration("benchmark/BenchmarkReasoningControlEvidence.kt", "internal fun benchmarkRequestIdentityHash(", "internal fun benchmarkReasoningControlEvidence("),
        "RoundReceipts.kt": header + declaration("benchmark/BenchmarkModels.kt", "/** Transport observations", "@Serializable\ndata class BenchmarkSample("),
        "WorkflowPlan.kt": header + declaration("benchmark/BenchmarkPublicWorkflowPlan.kt", "@Serializable\ndata class BenchmarkPublicWorkflowPlan(", "/** Use only the advertised contract"),
        "SettingsReceipt.kt": header + declaration("benchmark/BenchmarkExecutionPolicy.kt", "@Serializable\nenum class BenchmarkStructuredOutputMode", "/** Request-scoped") + declaration("benchmark/BenchmarkExecutionPolicy.kt", "@Serializable\ndata class BenchmarkProfileSettings(", "internal fun benchmarkProfileSettings("),
        "SetupIdentity.kt": header + declaration("benchmark/BenchmarkQuickRetest.kt", "/** Only positively observed identities", "private fun BenchmarkRun.observedSetupIdentity") + declaration("benchmark/BenchmarkQuickRetest.kt", "/** Missing metadata is unknown", "internal const val BENCHMARK_SETUP_REUSE_MAX_AGE_MS"),
        "ProviderTiming.kt": "package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.json.*\n" + declaration("network/ProviderResponseTiming.kt", "/** Monotonic Android observations", "/**\n * Observe only parser-owned"),
    }
    for name, body in declarations.items():
        (generated / name).write_text(body)
    version = re.search(r"const val VERSION = (\d+)", (root / base / "benchmark/BenchmarkSuiteRegistry.kt").read_text())[1]
    timing_units = re.search(r"const val MIN_TIMING_REFERENCE_UNITS = (\d+)", (root / base / "benchmark/BenchmarkSuiteRegistry.kt").read_text())[1]
    receipt["declaration_slices"].append({"path": base + "benchmark/BenchmarkSuiteRegistry.kt", "source_sha256": sha((root / base / "benchmark/BenchmarkSuiteRegistry.kt").read_bytes()), "selected_constant": "VERSION", "value": int(version)})
    ports = {
        "AgentUsage.kt": """package dev.chungjungsoo.gptmobile.data.agent
enum class ProviderUsagePhase { INITIAL, INTERIM, FINAL }
sealed interface ProviderEvent {
 data class Usage(val inputTokens:Int?=null,val outputTokens:Int?=null,val reasoningTokens:Int?=null,val cumulative:Boolean=true,val inputSource:String="provider_reported",val outputSource:String="provider_reported",val phase:ProviderUsagePhase=ProviderUsagePhase.FINAL,val finishReason:String?=null,val invocationId:String?=null,val advisoryRole:String?=null,val reasoningControlReceipt:dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt?=null,val providerResponseTiming:dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming?=null,val reportedCharge:dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge?=null):ProviderEvent
}
""",
        "Parcelable.kt": "package android.os\ninterface Parcelable\nobject SystemClock { fun elapsedRealtime():Long = error(\"Method elapsedRealtime not mocked\") }\n",
        "Parcelize.kt": "package kotlinx.parcelize\nannotation class Parcelize\n",
        "Room.kt": "package androidx.room\nannotation class Entity(val tableName:String)\nannotation class ColumnInfo(val name:String,val defaultValue:String=\"\")\nannotation class PrimaryKey(val autoGenerate:Boolean=false)\n",
        "GeminiSafety.kt": "package dev.chungjungsoo.gptmobile.data.model\nobject GeminiSafetySettings { const val BLOCK_NONE = \"BLOCK_NONE\" }\n",
        "NetworkEnvelope.kt": """package dev.chungjungsoo.gptmobile.data.network
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.*
data class ProviderRequestConfig(val apiUrl:String, val token:String?, val providerType:String?=null, val selectedModel:String?=null, val profileRevision:String?=null, val configuredProfileReasoning:Boolean?=null, val allowReasoning:Boolean=true, val reasoningMode:ReasoningMode=ReasoningMode.AUTO, val maximizeReasoning:Boolean=false, val requestedIntelligenceEffort:IntelligenceEffort?=null, val reasoningPreferenceSource:String?=null, val reasoningCapabilityRouting:String?=null, val reasoningFallbackCandidatesPresent:Boolean=false, val reasoningControlIntentionallyOmitted:Boolean=false)
internal object ProviderReasoningCapabilities { fun disableSupport(root:JsonObject?, config:ProviderRequestConfig):Boolean? = null }
internal object SerializedToolSourceRanges { fun from(root:JsonObject?):JsonArray? = null }
""",
        "NativeEnvelope.kt": """package dev.chungjungsoo.gptmobile.data.localruntime
data class GgufNativeProgress(val stage:String, val operationId:Long?=null, val runtimeRequestId:String?=null, val physicalAttemptId:String?=null)
data class EngineLoad(val artifactDigest:String="",val runtimeRevision:String="",val actualBackend:String="",val contextTokens:Int?=null,val templateIdentity:String?=null)
data class GenerationConfig(val contextTokens:Int?=null,val templateIdentity:String?=null,val nativeAcknowledgedFields:Set<String> = emptySet())
data class RuntimeExecutionReceipt(val knownDispatched:Boolean=false,val physicalAttemptId:String?=null,val nativeReturned:Boolean?=null,val engineLoad:EngineLoad?=null,val configuration:GenerationConfig?=null)
""",
        "BenchmarkEnvelopes.kt": """package dev.chungjungsoo.gptmobile.data.benchmark
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import kotlinx.serialization.Serializable
import java.security.MessageDigest
@Serializable enum class BenchmarkMode { STANDARD, DIAGNOSTIC, QUICK, FULL, DELEGATION }
@Serializable enum class BenchmarkOutcome { PASSED, FAILED, PARTIAL, ERROR, SKIPPED, UNSUPPORTED, CANCELED }
@Serializable enum class BenchmarkExecutionPolicy { DETERMINISTIC_CAPABILITY_V1, PROFILE_SETTINGS_V1, INTELLIGENT_EXECUTION_V1 }
@Serializable enum class BenchmarkSetupMode { FULL_QUALIFICATION, QUICK_RETEST }
data class BenchmarkFailure(val stage:String="")
data class BenchmarkValidationResult(val gradePassed:Boolean)
data class Delegation(val physicalRequests:Int=0)
data class Repair(val inputTokens:Int?=null,val outputTokens:Int?=null,val inputTokenConfidence:String="unknown",val outputTokenConfidence:String="unknown",val durationMs:Long?=null,val requestDispatched:Boolean?=null,val invocationUsageTracked:Boolean=false,val invocationUsage:List<BenchmarkInvocationUsage> = emptyList(),val invocationUsageTruncated:Boolean=false)
data class AssistedOutcome(val repair:Repair?=null)
@Serializable data class BenchmarkOutputBudgetDecision(val unused:String="")
@Serializable data class BenchmarkCase(val id:String,val label:String="",val category:String="",val prompt:String="",val validatorVersion:String="validator",val expected:String?=null)
data class Probe(val sample:BenchmarkSample?)
data class Readiness(val probes:List<Probe> = emptyList(),val checks:List<Probe> = emptyList(),val reuse:String?=null)
enum class BenchmarkEngineeringLane(val evidenceClass:String) { EXECUTABLE_CODING("VERIFIED_EXECUTABLE_CODING"), LIVE_GITHUB("VERIFIED_LIVE_GITHUB") }
data class BenchmarkEngineeringPlan(val lane:BenchmarkEngineeringLane)
class Verification {
 fun boundTo(plan:BenchmarkEngineeringPlan,test:BenchmarkCase):Boolean = error("Production orchestration is outside this host scope")
 fun taskComplete(plan:BenchmarkEngineeringPlan,test:BenchmarkCase):Boolean = error("Production orchestration is outside this host scope")
}
data class BenchmarkSample(
 val testId:String,val label:String,val category:String,val outcome:BenchmarkOutcome,
 val durationMs:Long=0,val firstTextMs:Long?=null,val lastTextMs:Long?=null,val outputTokens:Int=0,val inputTokens:Int=0,val reasoningTokens:Int?=null,val inputTokenConfidence:String="unknown",val outputTokenConfidence:String="unknown",val estimatedTokens:Boolean=true,val chunks:Int=0,val outputCharacters:Int=0,val toolAssessment:BenchmarkToolAssessment?=null,val invocationUsageTracked:Boolean=false,val throughputExclusion:String?=null,val referenceTokens:Int?=null,
 val phaseIntervals:List<BenchmarkPhaseInterval> = emptyList(),val phaseIntervalsTruncated:Boolean=false,val measurementOffsetMs:Long?=null,val measurementStartedMonotonicMs:Long?=null,val enclosingPhaseIntervals:List<BenchmarkPhaseInterval> = emptyList(),val enclosingPhaseIntervalsTruncated:Boolean=false,val endToEndDurationMs:Long?=null,val endToEndScope:String="LEGACY_UNSPECIFIED",
 val runtimeExecutions:List<RuntimeExecutionReceipt> = emptyList(),val settingsReceipt:BenchmarkSettingsReceipt?=null,val physicalRequestIds:List<String> = emptyList(),val terminalReceived:Boolean?=null,val requestAdmitted:Boolean?=null,val requestDispatched:Boolean?=null,val providerHttpStatus:Int?=null,val warmup:Boolean=false,val dispositionOnly:Boolean=false,val workload:String="legacy",val failure:BenchmarkFailure?=null,val runtimeStage:String?=null,val cacheRegime:String="unknown",val reportedCachedPromptTokens:Int?=null,val rounds:List<BenchmarkRoundMetrics> = emptyList(),val attemptId:String?=null,val logicalRequestId:String?=null,val invocationIds:List<String> = emptyList(),val providerRequestIdHash:String?=null,val delegation:Delegation?=null,val assistedOutcome:AssistedOutcome?=null,val referenceDecodeTokens:Int?=null,val timingEligible:Boolean?=null,val validation:BenchmarkValidationResult?=null,val evidenceScope:String="LEGACY_UNCLASSIFIED",val engineeringVerification:Verification?=null,val repeatIndex:Int?=null
) {
 val completed:Boolean get() = outcome == BenchmarkOutcome.PASSED || outcome == BenchmarkOutcome.FAILED
REFERENCE_SPEED
}
data class BenchmarkRun(
 val id:String,val profileUid:String,val profileName:String,val provider:String,val model:String,val configKey:String,val local:Boolean,val mode:BenchmarkMode,val startedAt:Long,
 val suiteVersion:Int=1,val executionPolicy:BenchmarkExecutionPolicy?=null,val matchedProfileKey:String?=null,val fixtureManifestHash:String?=null,val fixtureRotationSeed:Long?=null,val installedApkSetSha256:String?=null,val appCommit:String="",val fixtureSetVersion:Int?=null,val measurementVersion:Int=1,val scoringVersion:Int=1,val fixtureExecutionPolicy:String?=null,val caseManifest:List<BenchmarkCase>?=null,val fixtureContextTokens:Int?=null,val outputBudgetPolicy:String?=null,val device:String="",val deviceBuild:String?=null,val thermalBefore:Int?=null,val powerPolicy:String="",val networkPolicy:String="",val loadRegime:String="unknown",val samples:List<BenchmarkSample> = emptyList(),val readiness:Readiness?=null,val finished:Boolean=true,val canceled:Boolean=false,val stoppedReason:String?=null,val resumedFromCheckpoint:Boolean=false,val targetedRetestOfRunId:String?=null,val setupMode:BenchmarkSetupMode=BenchmarkSetupMode.FULL_QUALIFICATION,val reasoningComparisonKey:String?=null,val savedReasoningSetting:Boolean?=null,val effortTrial:String?=null,val endedAt:Long?=null,val engineeringPlan:BenchmarkEngineeringPlan?=null
)
internal object BenchmarkSuiteRegistry { const val VERSION = SUITE_VERSION; const val MIN_TIMING_REFERENCE_UNITS = TIMING_UNITS }
internal fun benchmarkHash(text:String):String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
internal fun benchmarkNativeCacheRegime(sample:BenchmarkSample):String? { check(sample.runtimeExecutions.isEmpty()); return null }
internal fun benchmarkBackendKind(value:String?):String? = error("Native qualification is outside this host scope")
internal data class Accelerator(val status:String)
internal fun benchmarkAcceleratorEvidence(run:BenchmarkRun,sample:BenchmarkSample):Accelerator = error("Device qualification is outside this host scope")
""".replace("SUITE_VERSION", version).replace("TIMING_UNITS", timing_units).replace("REFERENCE_SPEED", declaration("benchmark/BenchmarkModels.kt", "    val referenceSpeed:", "    val completed:"))
    }
    for name, body in ports.items():
        (generated / name).write_text(body)
        receipt["ports"][name] = sha(body.encode())
    cp = ":".join(map(str, jars))
    command = ["java", "-Xmx768m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "21", "-Xplugin=" + str(args.dependencies / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"), "-classpath", cp, "-d", str(out / "tests.jar"), *map(str, sorted(generated.glob("*.kt")))]
    receipt["commands"].append(command)
    compile_result = subprocess.run(command, capture_output=True, text=True)
    (out / "compile.log").write_text(compile_result.stdout + compile_result.stderr)
    receipt["compile_exit"] = compile_result.returncode
    if compile_result.returncode:
        (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(compile_result.stdout + compile_result.stderr)
        return compile_result.returncode
    command = ["java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp, "org.junit.runner.JUnitCore", *["dev.chungjungsoo.gptmobile.data." + test.replace("/", ".") for test in tests]]
    receipt["commands"].append(command)
    result = subprocess.run(command, capture_output=True, text=True)
    log = result.stdout + result.stderr
    (out / "junit.log").write_text(log)
    success = re.search(r"OK \((\d+) tests\)", log)
    failed = re.search(r"Tests run: (\d+),  Failures: (\d+)", log)
    receipt.update(test_exit=result.returncode, tests_run=int(success[1]) if success else int(failed[1]) if failed else None, failures=0 if success else int(failed[2]) if failed else None)
    for source in receipt["whole_files"] + receipt["declaration_slices"]:
        if sha((root / source["path"]).read_bytes()) != source["source_sha256"]:
            raise SystemExit("Source changed during execution: " + source["path"])
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(log)
    return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
