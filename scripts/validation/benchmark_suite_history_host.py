#!/usr/bin/env python3
"""Qualify actual suite builders and historical portable scoreboard round trips on the JVM.

Whole registry and every builder exercised by Standard/Diagnostic/Quick are copied from
the reviewed source, together with the entire scoreboard owner and public serializer.
The complete GitHubEngineeringBenchmarkSuite declaration is
extracted without edits from its mixed builder/runtime file. Unused registry modes
throw if invoked; Android-only DTO defaults and run/sample envelopes are type ports.
The complete semantic summary and readiness eligibility are production code.
This does not qualify Android storage, complete backup restoration, transport or live measurements.
No case list, prompt, answer, schema or exercised grading implementation is substituted.
Raw-answer regrading is outside these retained-grade tests and throws if invoked.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, required=True)
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
src = out / 'source'
src.mkdir(parents=True, exist_ok=True)
for stale in src.glob('*.kt'):
    stale.unlink()
deps = args.dependencies.resolve()
pins = json.loads((deps / 'pinned-sha256.json').read_text())
sha = lambda b: hashlib.sha256(b).hexdigest()
for name, expected in pins.items():
    assert sha((deps / name).read_bytes()) == expected, name
receipt = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), 'source_state': 'Working-tree source hashes identify the compiled implementation.', 'sources': [], 'ports': {}, 'dependencies': pins, 'commands': [], 'live_requests': False}
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/'
header = 'package dev.chungjungsoo.gptmobile.data.benchmark\nimport kotlinx.serialization.*\nimport kotlinx.serialization.json.*\n'

def whole(relative):
    b = (root / relative).read_bytes()
    (src / Path(relative).name).write_bytes(b)
    receipt['sources'].append({'path': relative, 'source_sha256': sha(b), 'mode': 'whole'})

def selected(relative, start, end=None):
    b = (root / relative).read_bytes()
    t = b.decode()
    first = t.index(start)
    part = t[first:t.index(end, first)] if end else t[first:]
    receipt['sources'].append({'path': relative, 'source_sha256': sha(b), 'mode': 'exact_declaration', 'start': start, 'end': end, 'compiled_sha256': sha(part.encode())})
    return part

for name in ['BenchmarkSuiteRegistry', 'BenchmarkSuite7', 'BenchmarkSuite8', 'BenchmarkSuite9', 'UnifiedProfileBenchmarkSuite', 'BenchmarkCapabilitySuite', 'BenchmarkCapabilitySuiteV2', 'BenchmarkIntelligenceFixtures', 'IntelligenceBenchmark', 'BenchmarkAnswerContract', 'BenchmarkFixtureSchemas', 'BenchmarkRainConcepts', 'ReferenceTextTokenizer', 'BenchmarkScoreboard', 'BenchmarkIntelligenceEvidence', 'BenchmarkComparisonBinding', 'BenchmarkServingRoutes', 'BenchmarkStructuredFormatCohort', 'BenchmarkWorkloadPlanner']:
    whole(base + name + '.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkSuite19Test.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkScoreboardHistoryTest.kt')
whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ClientType.kt')
whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderServingRouteEvidence.kt')
whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderRequestIdentity.kt')
whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceEffort.kt')
whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ProfileReasoningPreference.kt')
exact = {
    'Case.kt': selected(base + 'BenchmarkRunner.kt', '@kotlinx.serialization.Serializable\ndata class BenchmarkCase(', '\nfun benchmarkSuite('),
    'EngineeringSuite.kt': selected(base + 'GitHubProfileAuditSuite.kt', 'internal object GitHubEngineeringBenchmarkSuite {', '\n/** A small deterministic state machine'),
    'ModeAndOutcome.kt': selected(base + 'BenchmarkModels.kt', '@Serializable\nenum class BenchmarkMode', '\ndata class BenchmarkProgress'),
    'SuiteForRun.kt': selected(base + 'BenchmarkRunner.kt', 'fun benchmarkSuite(', '\n/** Runs only synthetic'),
    'DelegationMetrics.kt': selected(base + 'BenchmarkModels.kt', '@Serializable\ndata class DelegationBenchmarkEvent(', '\n/** Transport observations'),
    'ProviderTiming.kt': selected(base + 'BenchmarkModels.kt', '/** Transport observations', '\n/** Adapter reports'),
    'RequestIdentity.kt': selected(base + 'BenchmarkReasoningControlEvidence.kt', 'internal fun benchmarkRequestIdentityHash(', 'internal fun benchmarkReasoningControlEvidence('),
    'Policy.kt': selected(base + 'BenchmarkExecutionPolicy.kt', '@Serializable\nenum class BenchmarkExecutionPolicy', '\n/** Keep assistance') + selected(base + 'BenchmarkExecutionPolicy.kt', '@Serializable\nenum class BenchmarkStructuredOutputMode', '\n/** Request-scoped') + selected(base + 'BenchmarkExecutionPolicy.kt', 'internal fun benchmarkReadinessExclusion(', '\n/** Bounded public generation'),
    'Cohort.kt': 'internal object DynamicScoreEngine {\n' + selected(base + 'DynamicScoreEngine.kt', '    fun cohort(', '\n    fun snapshot(') + '\n}\n',
    'EffortFactor.kt': 'import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort\nimport dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference\n' + selected(base + 'BenchmarkEffortComparison.kt', '@Serializable\nenum class BenchmarkEffortReasoningSelection', '\ninternal const val BENCHMARK_EFFORT_MAX_REPEATS') + selected(base + 'BenchmarkEffortComparison.kt', '@Serializable\ndata class BenchmarkEffortTrial(', '\n/** A persisted choice'),
    'Hash.kt': 'import java.security.MessageDigest\n' + selected(base + 'BenchmarkBatchModels.kt', 'internal fun benchmarkHash(', '\n'),
}
for name, body in exact.items():
    (src / name).write_text(header + body)
ports = {
    'UnusedModesAndTypes.kt': header + '''
internal const val BENCHMARK_FIXTURE_EXECUTION_POLICY = "fixture-execution-v3"
internal object GitHubProfileAuditSuite {
    fun cases(allActions: Boolean, fixtureExecutionPolicy: String): List<BenchmarkCase> = error("GITHUB_INTEGRATION builder outside this qualification")
}
internal object BenchmarkCpuExperiment { fun cases(id: String = ""): List<BenchmarkCase> = error("CPU builder outside this qualification") }
internal object BenchmarkPerformanceSuite { fun cases(): List<BenchmarkCase> = error("PERFORMANCE builder outside this qualification") }
internal fun delegationBenchmarkSuite(mode: BenchmarkMode = BenchmarkMode.FULL, paired: Boolean = false): List<BenchmarkCase> = error("DELEGATION builder outside this qualification")
internal fun benchmarkJsonMatchesSchema(answer: String, schema: String): Boolean = error("Raw-answer grading is outside this manifest/public-score qualification")
internal fun benchmarkNativeCacheRegime(sample: BenchmarkSample): String? { check(sample.runtimeExecutions.isEmpty()); return null }
internal fun benchmarkTimingRuntimeContexts(run: BenchmarkRun): List<String> = error("Native timing qualification is outside this scope")
@Serializable data class BenchmarkPerformanceTrial(val dimension: Dimension = Dimension.UNUSED) { enum class Dimension { UNUSED } }
@Serializable enum class BenchmarkEngineeringLane { UNUSED }
@Serializable data class BenchmarkEngineeringBudget(val outputTokensPerGeneration: Int = 1024)
enum class BenchmarkSetupMode { FULL_QUALIFICATION, QUICK_RETEST }
data class Readiness(val probes: List<Probe> = emptyList(), val reuse: String? = null, val nativePrimaryFailureRetained: Boolean = false, val ready: Boolean = false)
data class Probe(val sample: BenchmarkSample?)
data class EngineeringPlan(val cohortId: String = "unused")
data class DelegationSettings(val reviewerEnabled: Boolean = false, val researchEnabled: Boolean = false)
data class SettingsEvidence(val fields: Map<String, String> = emptyMap())
data class BenchmarkSettingsReceipt(val observed: SettingsEvidence? = null)
data class CacheObservation(val cachedPromptTokens: Int, val phase: String, val invocationIdHash: String?)
data class BenchmarkRoundMetrics(val reportedModelIds: List<String> = emptyList(), val cacheObservations: List<CacheObservation> = emptyList(), val providerTimingObservations: List<BenchmarkProviderTimingReceipt> = emptyList(), val providerTimingTruncated: Boolean = false)
data class BenchmarkSample(val testId: String, val label: String, val category: String, val outcome: BenchmarkOutcome,
    val canonicalAnswer: String? = null, val preview: String = "", val answerTruncated: Boolean = false,
    val outputCharacters: Int = 0, val answerLength: Int? = null, val answerHash: String? = null,
    val workload: String = "legacy", val intelligenceAnswers: Map<String, Boolean> = emptyMap(),
    val durationMs: Long = 0, val delegation: DelegationBenchmarkMetrics? = null,
    val firstTextMs: Long? = null, val referenceSpeed: Double? = null, val inputTokens: Int = 0,
    val outputTokens: Int = 0, val estimatedTokens: Boolean = true, val toolCalls: Int = 0, val successfulToolCalls: Int = 0,
    val intelligenceSemantics: BenchmarkIntelligenceEvidence? = null, val intelligenceFixtureVersion: Int? = null,
    val intelligenceParseable: Boolean? = null, val intelligenceFormatCompliant: Boolean? = null,
    val warmup: Boolean = false, val dispositionOnly: Boolean = false, val rounds: List<BenchmarkRoundMetrics> = emptyList(),
    val settingsReceipt: BenchmarkSettingsReceipt? = null, val cacheRegime: String = "unknown",
    val reportedCachedPromptTokens: Int? = null, val repeatIndex: Int? = null, val physicalRequestIds: List<String> = emptyList(), val invocationIds: List<String> = emptyList(),
    val adapterRequestSettings: Map<String, String> = emptyMap(), val runtimeExecutions: List<String> = emptyList()) {
    val completed: Boolean get() = outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)
}
data class BenchmarkRun(val id: String, val profileUid: String, val profileName: String, val provider: String,
    val model: String, val configKey: String, val local: Boolean, val mode: BenchmarkMode, val startedAt: Long,
    val samples: List<BenchmarkSample> = emptyList(), val finished: Boolean = true, val canceled: Boolean = false,
    val stoppedReason: String? = null, val suiteVersion: Int = 1, val delegationPlan: BenchmarkMode? = null,
    val delegationSettings: DelegationSettings? = null, val measurementVersion: Int = 1, val scoringVersion: Int = 1,
    val fixtureRotationSeed: Long? = null, val fixtureSetVersion: Int? = null, val fixtureManifestHash: String? = null,
    val executionPolicy: BenchmarkExecutionPolicy? = null, val backend: String? = null, val accelerator: String? = null,
    val capabilityManifest: Set<String> = emptySet(), val loadRegime: String = "unknown", val cacheRegime: String = "unknown",
    val delegationSuiteVersion: Int = 0, val reviewerProvider: String? = null, val reviewerModel: String? = null,
    val caseManifest: List<BenchmarkCase>? = null, val fixtureContextTokens: Int? = null, val device: String = "",
    val powerPolicy: String = "interactive-normal-v1", val networkPolicy: String = "client-default-v1", val runtimeVersion: String = "",
    val deadlinePolicy: String? = null, val structuredOutputMode: BenchmarkStructuredOutputMode? = null,
    val structuredSchemaModes: Map<String, BenchmarkStructuredOutputMode> = emptyMap(), val fixtureExecutionPolicy: String? = null,
    val resumedFromCheckpoint: Boolean = false, val engineeringPlan: EngineeringPlan? = null,
    val readiness: Readiness? = null, val targetedRetestOfRunId: String? = null,
    val setupMode: BenchmarkSetupMode = BenchmarkSetupMode.FULL_QUALIFICATION, val appCommit: String = "",
    val outputBudgetPolicy: String? = null, val installedApkSetSha256: String? = null, val endedAt: Long? = null,
    val effortTrial: BenchmarkEffortTrial? = null)
''',
    'UnusedContext.kt': '''package dev.chungjungsoo.gptmobile.data.context
import kotlinx.serialization.Serializable
@Serializable enum class ReasoningMode { AUTO, ON, OFF }
internal object RequestAdmission { fun maximumEstimatedPrompt(tokens: Long): Long = error("Local context qualification is outside this scope") }
''',
    'AttachmentType.kt': '''package dev.chungjungsoo.gptmobile.data.model
import kotlinx.serialization.Serializable
@Serializable data class ChatAttachment(val mimeType: String = "unused")
''',
    'CpuType.kt': '''package dev.chungjungsoo.gptmobile.data.localruntime
import kotlinx.serialization.Serializable
@Serializable data class CpuExperimentTrial(val unused: String = "")
'''
}
# Confirm the exact production constant; the builders must not be tested under a fabricated policy.
definitions = []
for path in (root / base).glob('*.kt'):
    found = re.search(r'internal const val BENCHMARK_FIXTURE_EXECUTION_POLICY = "([^"]+)"', path.read_text())
    if found:
        definitions.append((path, found))
assert len(definitions) == 1, definitions
path, match = definitions[0]
ports['UnusedModesAndTypes.kt'] = ports['UnusedModesAndTypes.kt'].replace('internal const val BENCHMARK_FIXTURE_EXECUTION_POLICY = "fixture-execution-v3"', match[0])
receipt['sources'].append({'path': str(path.relative_to(root)), 'source_sha256': sha(path.read_bytes()), 'mode': 'exact_constant', 'compiled_sha256': sha(match[0].encode())})
for name, body in ports.items():
    (src / name).write_text(body)
    receipt['ports'][name] = sha(body.encode())
cp = ':'.join(str(deps / name) for name in pins)
compiler = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-Xplugin=' + str(deps / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(src.glob('*.kt')))]
receipt['commands'].append(compiler)
result = subprocess.run(compiler, capture_output=True, text=True)
(out / 'compile.log').write_text(result.stdout + result.stderr)
receipt['compile_exit'] = result.returncode
if result.returncode:
    print(result.stdout + result.stderr)
else:
    cmd = ['java', '-ea', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuite19Test', 'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboardHistoryTest']
    receipt['commands'].append(cmd)
    result = subprocess.run(cmd, capture_output=True, text=True)
    log = result.stdout + result.stderr
    (out / 'junit.log').write_text(log)
    receipt['test_exit'] = result.returncode
    receipt['tests'] = int(re.search(r'OK \((\d+) tests\)', log)[1]) if result.returncode == 0 else None
    print(log)
for entry in receipt['sources']:
    assert sha((root / entry['path']).read_bytes()) == entry['source_sha256'], entry['path']
receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
sys.exit(result.returncode)
