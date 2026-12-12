from pathlib import Path
import hashlib,json,os
HERE=Path(os.environ["BENCHMARK35_FIXTURE_OUTPUT"])
ROOT=Path(os.environ["BENCHMARK35_FIXTURE_REPO"])
MAIN=ROOT/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data'
TEST=ROOT/'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data'
SOURCES=[MAIN/'benchmark'/n for n in ['BenchmarkQuickRetest.kt','BenchmarkExecutionPolicy.kt','BenchmarkFailurePolicy.kt','BenchmarkPreparationEvidence.kt','BenchmarkReadinessRunner.kt','BenchmarkMetrics.kt','BenchmarkTaskEfficiency.kt','BenchmarkProfile.kt']]+[MAIN/'network/GitHubTransportCheckpoint.kt',MAIN/'network/ProviderRejectionDiagnostics.kt',MAIN/'model/LocalRuntimeBackend.kt',MAIN/'model/FreeAiProvider.kt',MAIN/'pricing/ModelPrice.kt',MAIN/'pricing/ProfilePriceResolver.kt',MAIN/'localruntime/RuntimeInspectionReceipt.kt']
TESTS=[TEST/'benchmark'/n for n in ['BenchmarkReadinessRunnerTest.kt','BenchmarkAdapterSettingsTest.kt','BenchmarkPreparationEvidenceTest.kt','BenchmarkPreparationReportingTest.kt','BenchmarkFailurePolicyTest.kt']]+[TEST/'network/ProviderRejectionDiagnosticsTest.kt']
CLASSES=['dev.chungjungsoo.gptmobile.data.benchmark.'+p.stem for p in TESTS if p.parent.name=='benchmark']+['dev.chungjungsoo.gptmobile.data.network.ProviderRejectionDiagnosticsTest']
manifest=[]
def cut(rel,start=None,end=None):
    p=MAIN/rel;t=p.read_text();a=t.index(start) if start else 0;b=t.index(end,a+len(start or '')) if end else len(t)
    manifest.append({'path':str(p.relative_to(ROOT)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest(),'scope':'exact declaration slice','from':start,'until':end})
    return t[a:b]
def write(name,t):
    (HERE/name).write_text(t)
local='package dev.chungjungsoo.gptmobile.data.localruntime\nimport java.io.IOException\nimport java.util.UUID\nimport kotlinx.serialization.Serializable\nimport dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend\n'
write('runtime_receipts_ports.kt',cut('localruntime/RuntimeReceipts.kt',end='class LocalRuntimeTrialContext'))
write('runtime_models_ports.kt',local+cut('localruntime/LocalRuntime.kt',start='@kotlinx.serialization.Serializable\ndata class LocalEngineSpec',end='/** Workload labels')+cut('localruntime/LocalRuntime.kt',start='@kotlinx.serialization.Serializable\ndata class LocalSamplerConfig',end='@kotlinx.serialization.Serializable\nenum class LocalHistoryRole')+cut('localruntime/LocalRuntime.kt',start='enum class LocalInferencePhase',end='sealed interface LocalRuntimeEvent')+cut('localruntime/LocalRuntime.kt',start='@kotlinx.serialization.Serializable\ndata class LocalRuntimeState',end='private val EMPTY_RUNTIME_STATE')+cut('localruntime/RuntimeProcessDeadlinePolicy.kt',start='@Serializable\ndata class RuntimeProcessDeadlinePolicy',end='    companion object {')+'}\n'+cut('localruntime/MemoryPlanReceipt.kt',start='@Serializable\ndata class MemoryPlanReceipt',end='/** Only initial allocation')+cut('localruntime/GgufMemoryComponents.kt',start='@Serializable\ndata class NativeAllocationObservation',end='/** Exact ownership')+'''
// Host ports below are not exercised native backends; immutable receipts above are actual production declarations.
object LocalAccelerators { const val CPU="CPU"; const val GPU="GPU" }
class LocalPlanDecision
class LocalAdmissionReceipt
'''+cut('localruntime/InferenceAdmission.kt',start='internal data class ResourceRequest(',end='internal data class ResourceLease(')+cut('localruntime/InferenceAdmission.kt',start='internal class AdmissionExpiredException',end='internal class AdmissionCapacityException')+'''
class AdmissionCapacityException:IllegalStateException()
'''+cut('localruntime/QnnRuntimeFailure.kt',start='enum class QnnRuntimeStage',end='internal fun safeQnnDetail')+'internal fun safeQnnDetail(detail:String):String = detail\n')
write('runtime_network_ports.kt','package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.json.*\nimport dev.chungjungsoo.gptmobile.data.model.FreeAiProvider\n'+cut('network/ProviderLimitDecision.kt',start='@Serializable\ndata class ProviderLimitDecision',end='internal suspend fun ProviderLimitDecision.bindAuthority')+cut('network/FreeProviderPreflight.kt',start='enum class FreeFailureCategory',end='data class FreePreflightOutcome')+'''
// Exception-only host ports; no networking is available in this harness.
class GitHubProviderCheckpoint
class FreeAiRateLimitException(val retryAt:Long=1,val localBlock:Boolean=false,val cooldown:Any?=null):IllegalStateException()
internal fun freeFailureCategory(error:Exception):FreeFailureCategory = when(error) {
 is FreeProviderException -> error.category
 is FreeAiRateLimitException -> when { !error.localBlock -> FreeFailureCategory.PROVIDER_RATE_LIMITED; error.cooldown!=null -> FreeFailureCategory.LOCAL_COOLDOWN_ACTIVE; else -> FreeFailureCategory.LOCAL_ALLOWANCE_EXHAUSTED }
 else -> error("Unexercised free-provider port")
}
''')
write('runtime_security_ports.kt','package dev.chungjungsoo.gptmobile.data.security\nimport kotlinx.serialization.json.*\n'+cut('security/EndpointSecrets.kt',start='object DiagnosticRedactor'))
write('runtime_benchmark_ports.kt','package dev.chungjungsoo.gptmobile.data.benchmark\nimport dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\n'+cut('benchmark/BenchmarkEngineeringRecovery.kt',start='internal fun BenchmarkSample.engineeringCleanupPending',end='/** One case')+'''
internal class BenchmarkStorageFailure(cause:Throwable):Exception("Canonical benchmark storage is unavailable; the queue is paused.",cause)
// Enrollment persistence is outside this harness. Calls fail instead of inventing an enrollment key.
fun benchmarkConfigKey(profile:PlatformV2,localEnvironment:String="",executionPolicy:BenchmarkExecutionPolicy=BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1):String = error("Host harness does not test enrollment keys")
''')
write('runtime_accounting_ports.kt','package dev.chungjungsoo.gptmobile.data.accounting\nclass ModelPrice\n')
write('runtime_authority_ports.kt','package dev.chungjungsoo.gptmobile.data.context\nclass CapturedProviderAuthority\n')
write('runtime_free_ports.kt','''package dev.chungjungsoo.gptmobile.data.free
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
object FreeCatalogState { data class Option(val id:String); fun models(provider:FreeAiProvider):List<Option> = error("Host harness does not test catalogs") }
''')
write('runtime_buildconfig_ports.kt','package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val FREE_LLM7_APPROVED=false }\n')
write('runtime_openrouter_ports.kt','''package dev.chungjungsoo.gptmobile.data.openrouter
import kotlinx.serialization.json.JsonObject
object OpenRouterOptions { fun createDefault():JsonObject = error("Host harness does not test default routing") }
''')
write('runtime_identity_ports.kt','package dev.chungjungsoo.gptmobile.data.openrouter.account\n'+cut('openrouter/account/OpenRouterAccount.kt',start='object OpenRouterIdentity {',end='    fun endpoint(value: String)')+'}\n')
(HERE/'runtime-source-manifest.json').write_text(json.dumps(manifest,indent=2))
