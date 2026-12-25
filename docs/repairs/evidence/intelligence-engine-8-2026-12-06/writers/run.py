from pathlib import Path
import subprocess,json,hashlib
import argparse, tempfile
parser=argparse.ArgumentParser(description='Scoped actual-source writer, capability and quorum JVM tests; no Android or live provider qualification.')
parser.add_argument('--repo',type=Path,required=True)
parser.add_argument('--deps',type=Path,required=True)
parser.add_argument('--coroutines-test',type=Path,required=True)
parser.add_argument('--out',type=Path)
args=parser.parse_args()
repo=args.repo.resolve();deps=args.deps.resolve();out=args.out.resolve() if args.out else Path(tempfile.mkdtemp(prefix='combined-writers-'));out.mkdir(parents=True,exist_ok=True);src=out/'sources';src.mkdir(exist_ok=True)
main='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/';test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/';hashes={};slices=[];whole=[]
def read(p):
 b=(repo/p).read_bytes();hashes[p]=hashlib.sha256(b).hexdigest();return b.decode()
def add(p):
 (src/Path(p).name).write_text(read(p));whole.append(p)
def part(p,name,fn):
 s=fn(read(p));(src/name).write_text(s);slices.append({'source':p,'compiled':name,'sha256':hashlib.sha256(s.encode()).hexdigest()})
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\n'
def between(s,a,b):return s[s.index(a):s.index(b,s.index(a))]
for path in ['agent/ResponseDetail','github/GitHubRequestMaterial','agent/CombinedWriterElection','agent/CombinedWriterEconomy','accounting/SpendBudget','agent/CombinedWriterPolicy','agent/CombinedWriterPreflight','agent/CombinedWriterPresentation','agent/CombinedCollectionQuorum','agent/CombinedProviderEligibility','agent/provider/ProviderRouteCapacity','agent/provider/ProviderOutputLimits','agent/CombinedRequestScope','agent/RoutineTaskPolicy','agent/CombinedTaskContract','agent/CombinedSynthesisPreferences','model/ConversationCombinedSettings','model/AnswerDataset','context/TextTokenEstimate','context/ReasoningCapabilityRepository','context/InferencePreflightRejection','database/entity/PlatformV2','model/ClientType','openrouter/OpenRouterCatalogLimits','openrouter/OpenRouterModel']:
 add(main+path+'.kt')
add('core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/UsageMath.kt')
classes=['CombinedWriterEconomyTest','CombinedWriterElectionTest','CombinedWriterPresentationTest','CombinedWriterPreflightTest','CombinedCollectionQuorumTest']
for name in classes:add(test+'agent/'+name+'.kt')
part(main+'agent/CombinedWorkPlan.kt','RequestedPolicy.kt',lambda s:header('agent')+'import kotlinx.serialization.*\nimport dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings\nimport java.security.MessageDigest\n'+between(s,'@Serializable\ndata class CombinedResearchRequirement(', '/** Finite work sealed')+s[s.index('internal fun combinedDigest('):])
part(main+'agent/CombinedAcceptedTurn.kt','Temperature.kt',lambda s:header('agent')+between(s,'fun CombinedRequestedPolicy.temperatureFor(', '/** Contributor continuations'))
part(main+'agent/CombinedPolicyResolver.kt','CombinedPolicyResolver.kt',lambda s:header('agent')+'import kotlinx.serialization.*\nimport kotlinx.serialization.json.*\nimport dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings\nobject CombinedPolicyResolver {\n'+between(s,'    fun accept(', '    fun resolve(')+'\n}\n')
part(main+'context/ContextBudgetService.kt','ContextBudgetService.kt',lambda s:header('context')+'import kotlinx.serialization.Serializable\n'+between(s,'@Serializable\ndata class TokenBudgetSettings','\ndata class ContextPlan')+'\nobject ContextBudgetService {\n'+next(l for l in s.splitlines() if 'fun estimate(text:' in l)+'\n}\n')
part(main+'context/RequestAdmission.kt','CapacityProvenance.kt',lambda s:header('context')+next(l for l in s.splitlines() if 'enum class CapacityProvenance' in l)+'\n')
part(main+'context/ReasoningPolicy.kt','ReasoningMode.kt',lambda s:header('context')+'\n'.join(l for l in s.splitlines() if 'enum class ReasoningMode' in l or 'enum class ReasoningTemplateControl' in l)+'\n')
part(main+'context/ConfiguredDispatchAuthority.kt','ConfiguredDispatchAuthority.kt',lambda s:header('context')+'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.research.researchHash\nimport kotlinx.serialization.json.Json\nobject ConfiguredDispatchAuthority {\n'+next(l for l in s.splitlines() if 'internal fun profileRevision(' in l)+'\n}\n')
part(main+'research/ResearchEvidence.kt','ResearchHash.kt',lambda s:header('research')+'import java.security.MessageDigest\n'+next(l for l in s.splitlines() if l.startswith('fun researchHash('))+'\n')
part(main+'context/EffectiveOutputAllowance.kt','EffectiveOutputAllowance.kt',lambda s:header('context')+'object EffectiveOutputAllowance {\n'+next(l for l in s.splitlines() if 'const val DEFAULT_TOKENS' in l)+'\n}\n')
# RequiredOutput uses parsed user constraints; compile exact parser and word counter while leaving independent answer verification out of this scope.
part(main+'agent/CombinedAnswerPolicy.kt','CombinedAnswerPolicy.kt',lambda s:header('agent')+'import kotlinx.serialization.Serializable\n'+s[s.index('@Serializable\ndata class CombinedAnswerPolicy'):s.index('    fun violations(')]+'}\n'+between(s,'object CombinedWordCounter {','/** Frozen at the user turn'))
part(main+'agent/CombinedWriterObservations.kt','CombinedWriterObservations.kt',lambda s:header('agent')+'import java.util.concurrent.ConcurrentHashMap\ninternal object CombinedWriterObservations {\n'+between(s,'    data class Observation(', '    fun record(')+between(s,'    internal fun clearForTest()', '\n}')+'\n}\n')
part(main+'agent/CombinedContentCoverage.kt','ContentSentences.kt',lambda s:header('agent')+'import java.text.BreakIterator\nimport java.util.Locale\ninternal object CombinedContentCoverage {\n'+between(s,'        private val heading', '        internal fun normalized')+s[s.index('        internal fun sentences('):s.index('\n        }\n    }\n}',s.index('        internal fun sentences('))+len('\n        }')]+'\n}\n')
ports={
'Parcel.kt':'package android.os\ninterface Parcelable\n',
'Parcelize.kt':'package kotlinx.parcelize\nannotation class Parcelize\n',
'Room.kt':'package androidx.room\nannotation class Entity(val tableName:String)\nannotation class PrimaryKey(val autoGenerate:Boolean=false)\nannotation class ColumnInfo(val name:String,val defaultValue:String="")\n',
'BuildConfig.kt':'package dev.chungjungsoo.gptmobile\nobject BuildConfig {const val COMBINED_APPEND_CONTINUATIONS=true}\n',
'Safety.kt':header('model')+'object GeminiSafetySettings { const val BLOCK_NONE="BLOCK_NONE" }\n',
'VoicePort.kt':header('voice')+'enum class VoiceResponsePolicy { RESPONSIVE }\n',
'FreeProviderPort.kt':header('model')+'''enum class FreeAiProvider(val enforcedOutputCeiling:Int?=null,val fixedOutputTokens:Int?=null,val displayName:String="unexercised",val isDemo:Boolean=false) {
 HUGGING_FACE, AI_HORDE;
 companion object { fun fromApiUrl(url:String?):FreeAiProvider? { check(url.isNullOrBlank() || url.contains("example")) { "Unexercised Free provider lookup" };return null } }
}
''',
'FreeCatalogPort.kt':header('free')+'''import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
object FreeCatalogState {
 data class Model(val contextTokens:Int?=null,val outputTokens:Int?=null,val reasoning:Boolean?=null)
 fun model(p:FreeAiProvider,m:String):Model? = error("Unexercised Free catalog")
 fun requireGenerationReady(p:FreeAiProvider,m:String,c:String):Unit=error("Unexercised Free catalog")
}
class FreeGenerationUnavailableException:IllegalStateException()
''',
'FreeNetworkPort.kt':header('network')+'''import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
object FreeProviderPreflight {fun check(p:PlatformV2):Exception? = error("Unexercised free preflight")}
class FreeAiRequestLimiter { fun cooldownUntilMillis(p:FreeAiProvider,m:String):Long?=error("Unexercised cooldown");companion object{val shared=FreeAiRequestLimiter()} }
fun freeCredentialIdentity(p:FreeAiProvider,token:String?):String = error("Unexercised credential identity")
''',
'Inject.kt':'package javax.inject\nannotation class Inject\nannotation class Singleton\n',
'CapabilityNetwork.kt':header('network')+'''class NetworkClient
data class ProviderRequestConfig(val apiUrl:String?,val token:String?,val profileUid:String="",val profileRevision:String="",val providerType:String="",val requestRole:String="",val lockedModel:String="",val lockedApiUrl:String?=null)
object LocalServiceHealth {val networkEpoch:Long=1L}
''',
'CapabilityGateway.kt':header('network.gateway')+'''import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
class Capabilities(val instanceId:String?)
class GatewayAPI {suspend fun getCapabilities(c:ProviderRequestConfig,forceRefresh:Boolean=false):Capabilities?=error("Unexercised network gateway")}
object GatewayClientDiagnostics {
 fun runtimeEpoch(c:ProviderRequestConfig):String="unobserved"
 fun observeInstance(c:ProviderRequestConfig,id:String?) {check(id==null) {"Unexercised gateway identity"}}
 fun profileCapabilityEpoch(uid:String,url:String?):Long=1L
}
''',
'ReasoningPorts.kt':header('context')+'''import dev.chungjungsoo.gptmobile.data.network.*
data class CapacityFingerprint(val requestedModel:String,val resolvedModel:String,val runtimeRevision:String,val templateRevision:String,val allocationRevision:String)
data class CapacitySnapshot(val provenance:CapacityProvenance,val fingerprint:CapacityFingerprint,val contextTokens:Long)
class GatewayModelCapabilityObservation(val instanceId:String?=null,val reasonCode:String?=null,val failureCode:String?=null,val reasoningControlState:String?=null) {
 internal fun selectedModelBlocker():InferencePreflightReason?=error("Unexercised gateway observation")
 fun blockingSummary():String?=error("Unexercised gateway observation")
 fun reasoningSummary():String?=error("Unexercised gateway observation")
}
class LlamaCapacityRepository(client:NetworkClient) {
 fun invalidate():Unit=error("Unexercised real model network")
 suspend fun discover(c:ProviderRequestConfig,m:String):CapacitySnapshot?=error("Unexercised real model network")
 fun gatewayObservation(c:ProviderRequestConfig,m:String):GatewayModelCapabilityObservation?=error("Unexercised real model network")
 fun metadataFailure(c:ProviderRequestConfig,m:String):Exception?=error("Unexercised real model network")
 fun hasExactModelProof(c:ProviderRequestConfig,m:String,s:CapacitySnapshot):Boolean=error("Unexercised real model network")
 suspend fun reasoningControl(c:ProviderRequestConfig,m:String,s:CapacitySnapshot):ReasoningTemplateControl?=error("Unexercised real model network")
}
'''
}
for n,s in ports.items():(src/n).write_text(s)
(src/'PreflightBoundaryTest.kt').write_text(header('agent')+'''import org.junit.Test
import org.junit.Assert.*
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
class PreflightBoundaryTest {
 val p=PlatformV2(uid="p",name="Writer",compatibleType=ClientType.CUSTOM,apiUrl="https://writer.example/v1",model="model",maxTokens=16384)
 val r=CombinedPolicyResolver.accept(ConversationCombinedSettings(),listOf("p"),mapOf("p" to "model"),"Explain in 200 words",singlePass=true)
 @Test fun validatesRealLimitsAndCredentials(){
  for (q in listOf(p.copy(compatibleType=ClientType.OPENAI,token=""),p.copy(enabled=false),p.copy(maxTokens=64))) assertTrue(runCatching{CombinedWriterPreflight.validate(q,r,TokenBudgetSettings())}.isFailure)
  assertTrue(runCatching{CombinedWriterPreflight.validate(p,r,TokenBudgetSettings(contextTokens=512))}.isFailure)
  assertTrue(runCatching{CombinedWriterPreflight.validate(p,r,TokenBudgetSettings(outputTokens=64))}.isFailure)
  CombinedWriterPreflight.validate(p,r,TokenBudgetSettings(contextTokens=32768))
 }
}
''')
classes.append('PreflightBoundaryTest')
(src/'ReasoningObservation.kt').unlink(missing_ok=True)
cp=':'.join([*(str(p) for p in deps.glob('*.jar') if not p.name.startswith('ktlint')),str(args.coroutines_test.resolve())])
cmd=['java','-Xmx640m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar'),*map(str,src.glob('*.kt'))]
c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr);print('compile',c.returncode,c.stdout+c.stderr,flush=True)
r={'scope':'Whole production writer election/economy/policy/preflight/presentation/quorum, ModelPrice/UsageMath, provider capacity/output and ReasoningCapabilityRepository. Exact accepted-policy, constraint, profile-revision and observation declarations are sliced with recorded hashes. Platform uses Android annotation ports. Injected model probes exercise real capability checks/caching; network/gateway epochs and Free catalogs have declared boundary ports. No planner persistence, full provider, local hardware or Android qualification.','whole':whole,'slices':slices,'sources':hashes,'ports':{n:hashlib.sha256(s.encode()).hexdigest() for n,s in ports.items()},'compile_exit':c.returncode}
if not c.returncode:
 t=subprocess.run(['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.agent.'+n for n in classes]],capture_output=True,text=True);(out/'junit.log').write_text(t.stdout+t.stderr);print('tests',t.returncode,t.stdout+t.stderr,flush=True);r['test_exit']=t.returncode
(out/'receipt.json').write_text(json.dumps(r,indent=2)+'\n')

raise SystemExit(r.get('test_exit', c.returncode))
