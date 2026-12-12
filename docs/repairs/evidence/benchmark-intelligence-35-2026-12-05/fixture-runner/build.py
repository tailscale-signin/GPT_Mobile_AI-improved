from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
sys.dont_write_bytecode = True

SOURCE = Path(__file__).resolve().parent
PORTS = [SOURCE / name for name in [
    "AgentDependencyPorts.kt", "Parcelable.kt", "AuditPorts.kt", "CalculatorTool.kt",
    "OpenRouterCatalogLimits.kt", "CommonPorts.kt", "GatewayOtherPorts.kt", "MessageV2.kt",
    "ModelPorts.kt", "EffectiveOutputAllowance.kt", "Parcelize.kt", "PersonalDataProvenance.kt",
    "ResearchDeliveryReceipt.kt", "RoomPorts.kt"
]]
parser = argparse.ArgumentParser(description="Qualify actual fixture contracts and BenchmarkCaseExecution with explicit Android/network boundary ports.")
parser.add_argument("--repo", type=Path, default=None)
parser.add_argument("--tools", type=Path, required=True, help="Directory of Kotlin compiler/stdlib/coroutines/serialization/JUnit jars; no binaries are bundled.")
parser.add_argument("--output", type=Path, default=None)
parser.add_argument("--compile-only", action="store_true")
args = parser.parse_args()
ROOT = (args.repo or Path(subprocess.check_output(["git", "-C", str(SOURCE), "rev-parse", "--show-toplevel"], text=True).strip())).resolve()
HERE = (args.output or Path(tempfile.mkdtemp(prefix="benchmark35-fixture-"))).resolve()
HERE.mkdir(parents=True, exist_ok=True)
TOOLS = args.tools.resolve()
os.environ["BENCHMARK35_FIXTURE_REPO"] = str(ROOT)
os.environ["BENCHMARK35_FIXTURE_OUTPUT"] = str(HERE)
import runtime_sources
import github_manifest_sources

MAIN = ROOT / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data'
TEST = ROOT / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data'
GEN = HERE / 'generated'
GEN.mkdir(exist_ok=True)
MANIFEST = []
def source(rel):
    p=MAIN/rel
    MANIFEST.append({'path':str(p.relative_to(ROOT)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest(),'scope':'whole production file'})
    return p
def cut(rel,start=None,end=None):
    p=MAIN/rel
    text=p.read_text()
    a=text.index(start) if start else 0
    b=text.index(end,a+len(start or '')) if end else len(text)
    MANIFEST.append({'path':str(p.relative_to(ROOT)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest(),'scope':'exact declaration slice','from':start,'until':end})
    return text[a:b]
def write(name,text):
    p=GEN/name
    p.write_text(text)
    return p
HEADER='package dev.chungjungsoo.gptmobile.data.benchmark\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.json.*\nimport dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.model.ClientType\nimport java.security.MessageDigest\n'
files=[source('benchmark/'+n) for n in [
    'BenchmarkFixtureSchemas.kt','BenchmarkCaseExecution.kt','BenchmarkToolScenario.kt','BenchmarkToolAssessment.kt','BenchmarkWorkflowContract.kt','BenchmarkGuardVerifier.kt','BenchmarkFinalRepair.kt','BenchmarkOutputBudget.kt','BenchmarkReasoningControlEvidence.kt','BenchmarkReasoningEvidenceCollector.kt','BenchmarkBookkeeping.kt','GitHubProfileAuditSuite.kt','BenchmarkRunner.kt','BenchmarkSuiteRegistry.kt','UnifiedProfileBenchmarkSuite.kt',
    'BenchmarkSuite7.kt','BenchmarkSuite8.kt','BenchmarkSuite9.kt','BenchmarkCapabilitySuite.kt','BenchmarkCapabilitySuiteV2.kt',
    'BenchmarkIntelligenceFixtures.kt','IntelligenceBenchmark.kt','BenchmarkIntelligenceEvidence.kt','BenchmarkWorkloadPlanner.kt',
    'BenchmarkCpuExperiment.kt','BenchmarkCoverage.kt','BenchmarkValidation.kt','BenchmarkRetry.kt','UnifiedProfileBenchmarkScore.kt','ReferenceTextTokenizer.kt',
    'DynamicScoreEngine.kt','BenchmarkStructuredFormatCohort.kt','BenchmarkRunSelection.kt','BenchmarkComparisonMetric.kt',
    'BenchmarkComparisonBinding.kt','BenchmarkOutcomeSummary.kt']]
files += runtime_sources.SOURCES
files += [source('localruntime/LocalMemoryBudget.kt')]
files += [source('database/entity/PlatformV2.kt'),source('model/ClientType.kt')]
files += [write('BenchmarkModels.kt',cut('benchmark/BenchmarkModels.kt',end='data class BenchmarkRating'))]
files += [write('BenchmarkBatchModels.kt',cut('benchmark/BenchmarkBatchModels.kt',end='@Serializable\ndata class BenchmarkBatchEvent')+cut('benchmark/BenchmarkBatchModels.kt',start='internal fun benchmarkHash',end='internal fun PlatformV2.benchmarkSnapshot'))]
files += [write('BenchmarkPerformance.kt',cut('benchmark/BenchmarkPerformance.kt',end='@Serializable\ndata class BenchmarkDistribution'))]
files += [write('BenchmarkDistribution.kt', HEADER+'import kotlin.math.ceil\nimport kotlin.math.sqrt\n'+cut('benchmark/BenchmarkPerformance.kt',start='@Serializable\ndata class BenchmarkDistribution',end='@Serializable\ndata class BenchmarkPerformanceMetric')+cut('benchmark/BenchmarkPerformance.kt',start='internal fun benchmarkDistribution(',end='@Serializable\ndata class BenchmarkPerformanceObservation'))]
files += [write('DelegationManifest.kt',HEADER+cut('benchmark/DelegationBenchmarkRunner.kt',start='fun delegationBenchmarkSuite()',end='fun delegationBenchmarkSettings'))]
files += [write('EngineeringBudget.kt',HEADER+cut('benchmark/BenchmarkEngineeringPlan.kt',start='@Serializable\nenum class BenchmarkEngineeringLane',end='/** Frozen before a model receives a task.'))]
files += [write('MetricExclusion.kt',HEADER+cut('benchmark/BenchmarkEngineeringMetrics.kt',start='internal fun benchmarkMetricExclusion',end='internal fun benchmarkEngineeringMetricResults'))]
files += [write('EngineeringExplanation.kt',HEADER+cut('benchmark/BenchmarkEngineeringMetrics.kt',start='internal fun benchmarkGitHubScoreExplanation'))]
files += [write('RuntimeTiming.kt',HEADER+'import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt\n'+cut('benchmark/BenchmarkRuntimeObservation.kt',start='internal fun RuntimeExecutionReceipt.retainingBenchmarkFacts'))]
files += [write('MeasurementModels.kt',HEADER+'import dev.chungjungsoo.gptmobile.data.agent.ProviderUsageCounter\nimport dev.chungjungsoo.gptmobile.data.agent.measuredUsageSource\nimport dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeProgress\n'+cut('benchmark/BenchmarkMeasurement.kt',start='internal const val STANDARD_BENCHMARK_DEADLINE_MS',end='/** Null means the runtime did not expose that observation;')+cut('benchmark/BenchmarkMeasurement.kt',start='@Serializable\ndata class BenchmarkNativeIdentity',end='internal fun benchmarkNativeIdentity'))]
files += [source('agent/CompiledToolContract.kt'),source('agent/GitHubActionSchema.kt')]
validator=cut('agent/ToolArgumentValidator.kt',start='    private fun validate(')
files += [write('ToolArgumentValidator.kt','package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\ninternal object ToolArgumentValidator {\n'+cut('agent/ToolArgumentValidator.kt',start='    fun errors(',end='    /** Give the model')+validator)]
files += [write('RequestAdmission.kt','package dev.chungjungsoo.gptmobile.data.context\nobject RequestAdmission {\n'+cut('context/RequestAdmission.kt',start='    internal fun maximumEstimatedPrompt',end='    /** Shared by planning')+'}\n')]
files += [source('agent/ProviderUsageAccounting.kt')]
files += [source('context/ConversationTurn.kt'),source('context/ToolSchemaDocumentation.kt'), source('github/GitHubOperationFamily.kt')]
files += [write('ContractVersion.kt','package dev.chungjungsoo.gptmobile.data.agent\n'+cut('agent/AgentContractValidation.kt',start='data class AgentContractVersion(',end='/** Shared by direct'))]
files += [write('ReasoningReceipt.kt', 'package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.json.*\n'+cut('network/ReasoningControlReceipt.kt',start='data class ReasoningControlReceipt(',end='    companion object {')+'}\n')]
files += [write('ResponseTiming.kt',cut('network/ProviderResponseTiming.kt',end='internal class ProviderResponseObserver'))]
files += [write('Lineage.kt',cut('diagnostics/OutputFingerprint.kt',end='private val modelIdentifier'))]
files += [write('GatewayTiming.kt','package dev.chungjungsoo.gptmobile.data.dto.openai.response\nimport kotlinx.serialization.*\n'+cut('dto/openai/response/ChatCompletionChunk.kt',start='@Serializable\ndata class GatewayGenerationTiming('))]
files += [write('GatewayMetadata.kt','package dev.chungjungsoo.gptmobile.data.network.gateway\nimport kotlinx.serialization.*\n'+cut('network/gateway/GatewayModels.kt',start='@Serializable\ndata class GatewayResponseMetadata(',end='/** Generic provider request IDs'))]
files += [write('OutputFailure.kt','package dev.chungjungsoo.gptmobile.data.agent.tool\n'+cut('agent/tool/DelegationFailureClassification.kt',start='internal fun isProviderOutputLimitFailure',end='/** These pre-dispatch'))]
files += [write('PerformanceValidation.kt',HEADER+cut('benchmark/BenchmarkPerformance.kt',start='internal fun benchmarkPerformanceAnswerValid'))]

files += [write('AgentContracts.kt', cut('agent/AgentContracts.kt',end='sealed interface AgentRunEvent'))]
files += [p for p in github_manifest_sources.sources(cut, write) if p.name != 'GitHubAuditManifest.kt']
files += [source('../presentation/ui/setting/'+name) for name in ['BenchmarkOverviewPresentation.kt', 'BenchmarkRepeatLocalEvidence.kt']]
tests=[TEST/'benchmark'/n for n in ['BenchmarkWorkflowV3Test.kt','BenchmarkFixtureRunnerV3Test.kt','GitHubProfileAuditSuiteTest.kt','BenchmarkGuardVerifierTest.kt','BenchmarkRunnerTest.kt','BenchmarkToolAssessmentTest.kt','BenchmarkFixtureSchemasTest.kt']]
for p in tests: MANIFEST.append({'path':str(p.relative_to(ROOT)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest(),'scope':'whole test source; method selection in HostJUnit.kt'})
files += tests
files += sorted(PORTS) + sorted(HERE.glob('runtime_*ports*.kt'))
files += [SOURCE/'HostJUnit.kt']
for p in runtime_sources.SOURCES: MANIFEST.append({'path':str(p.relative_to(ROOT)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest(),'scope':'whole production file'})
(HERE/'source-manifest.json').write_text(json.dumps(MANIFEST,indent=2))
cp=':'.join(str(p) for p in TOOLS.glob('*.jar') if not p.name.startswith('ktlint'))
cmd=['java','-Xmx1g','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(HERE/'classes')]+[str(p) for p in files]
result=subprocess.run(cmd,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
(HERE/'compile.log').write_text(result.stdout)
print(result.stdout)
if result.returncode: sys.exit(result.returncode)
if args.compile_only: sys.exit(0)
result=subprocess.run(['java','-Xmx512m','-ea','-cp',str(HERE/'classes')+':'+cp,'HostJUnitKt'],text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
(HERE/'test.log').write_text(result.stdout)
print(result.stdout)
match = re.search(r"JUnit: (\d+) tests, (\d+) failures", result.stdout)
receipt = {
    "policy": "benchmark-fixture-v3-host-qualification-v1",
    "sourceCommit": subprocess.check_output(["git", "-C", str(ROOT), "rev-parse", "HEAD"], text=True).strip(),
    "sourceHashes": "source-manifest.json",
    "sourceRevisionRole": "Base HEAD; exact tested worktree content is bound by the source hash manifests.",
    "command": sys.argv,
    "runtimeDeclarationHashes": "runtime-source-manifest.json",
    "tests": int(match.group(1)) if match else None,
    "failures": int(match.group(2)) if match else None,
    "processExitCode": result.returncode,
    "actualProductionOwners": ["BenchmarkRunner", "BenchmarkCaseExecution", "BenchmarkToolScenario", "GitHubEngineeringScenario", "BenchmarkWorkflowContract", "BenchmarkGuardVerifier", "BenchmarkFinalRepair", "BenchmarkReasoningEvidenceCollector", "ToolArgumentValidator", "CompiledToolContracts"],
    "boundaryExclusions": ["Android lifecycle/database/native engine", "HTTP/GitHub/Copilot execution", "catalog lookup", "calculator executor", "GitHubOperationArguments.errors facade", "serialization plugin and APK packaging"],
    "excludedTests": ["GitHubProfileAuditSuiteTest.fullSuiteCoversEveryAdvertisedActionWithUniqueAndValidArguments", "GitHubProfileAuditSuiteTest.copilotUpdateFixtureKeepsExplicitMinimalRepairPermission", "BenchmarkRunnerTest.assistedArithmeticExecutesTheDeterministicCalculatorAndRecordsSeparateRounds"],
    "boundaryPortHashes": [{"path": p.name, "sha256": hashlib.sha256(p.read_bytes()).hexdigest()} for p in sorted(PORTS)],
    "noLiveRequests": True
}
(HERE / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
sys.exit(result.returncode)
