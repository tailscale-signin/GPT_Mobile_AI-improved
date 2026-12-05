from pathlib import Path
import hashlib,json,subprocess,sys
ROOT=Path('/workspace/scratch/c2fba99f511e/azorean-bridge')
OUT=Path('/workspace/scratch/c2fba99f511e/validation/app-routing/persistence')
OUT.mkdir(parents=True,exist_ok=True)
SRC=OUT/'sources'; SRC.mkdir(exist_ok=True)
CORE=OUT.parent/'core-session'
DEPS=Path('/workspace/scratch/a172372ea80c/validation/deps')
RESOURCES=Path('/workspace/scratch/69634ea7e93f/validation/voice-setup-ui')
PREFIX='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
manifest={'scope':'Whole actual VoicePortuguesePlayback, SendAttemptTrace, ChatMcpToolConfig, PendingPrompt/PendingPromptPayload, AssistantTimelineItem, MessageV2 and VoiceResponsePresentation compile and execute queue JSON/timeline metadata tests. Unrelated combined/delegation/research/GitHub/diagnostic data are explicit nullable serializable boundary ports; their executable helpers fail closed. Core locale/catalog/profile behavior is compiled from actual source in the companion core-session receipt. Does not execute Room dispatch transactions, whole ChatViewModel, DurablePromptQueue or Android UI/native audio.', 'sourceFiles':{}, 'ports':{}, 'supportJar': str(CORE/'production.jar'), 'supportJarSha256':hashlib.sha256((CORE/'production.jar').read_bytes()).hexdigest()}
inputs=[]
def add(name,data):
 p=SRC/name; p.write_text(data); inputs.append(p)
for rel in ['data/voice/VoicePortuguesePlayback.kt','data/diagnostics/SendAttemptTrace.kt','data/model/ChatMcpToolConfig.kt','data/queue/PendingPrompt.kt','data/database/entity/AssistantTimelineItem.kt','data/database/entity/MessageV2.kt','data/voice/VoiceResponsePresentation.kt']:
 path=PREFIX+rel; data=(ROOT/path).read_text(); add(Path(path).name,data);manifest['sourceFiles'][path]=hashlib.sha256(data.encode()).hexdigest()
path=PREFIX.replace('/main/','/test/')+'data/voice/VoicePortuguesePersistenceTest.kt'; data=(ROOT/path).read_text();add(Path(path).name,data);manifest['sourceFiles'][path]=hashlib.sha256(data.encode()).hexdigest()
packages={
'data.agent':['CombinedExecutionContext','ToolPayloadMetrics','ProgressDeadlineOutcome','CombinedQualityReport','RecoveryBlock','CombinedFallbackReceipt','CombinedRecoveryFailure','ProfileFailureRecord','TaskVerificationFailure','GatewayHandoffQueueBinding'],
'data.assist':['AssistTaskState'], 'data.context':['CombinedTurnHistory'], 'data.research.delivery':['ResearchDeliveryReceipt'], 'data.permissions':['PersonalDataProvenance'], 'data.privacy':['PrivacyProtectionReceipt'],
'data.github':['GitHubDraftRepair','GitHubConversationContext','GitHubCiWatchContinuation'],
'data.diagnostics':['OutputLineage'], 'data.database.entity':['ChatRoomV2','CombinedManifestReference','CombinedSourceReference','ResponseSource'], 'data.queue':['GatewayQueuedSelection']}
ports={}
for pkg,names in packages.items():
 text='package dev.chungjungsoo.gptmobile.'+pkg+'\nimport kotlinx.serialization.Serializable\n'
 text+='\n'.join('@Serializable data class '+n+'(val unused: Boolean = false)' for n in names)+'\n'
 ports[pkg.replace('.','_')+'.kt']=text
ports['agent_recovery.kt']='''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.Serializable
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
@Serializable data class TaskResumeDescriptor(val sourceMessageId: Int = 0)
fun resolveTaskRecovery(messages: List<MessageV2>): TaskResumeDescriptor? = error("Unrelated recovery inference is outside persistence tests")
'''
ports['rag.kt']='''package dev.chungjungsoo.gptmobile.data.rag
import kotlinx.serialization.Serializable
@Serializable data class RecalledFactRef(val localOnly: Boolean = false)
'''
ports['model.kt']='''package dev.chungjungsoo.gptmobile.data.model
import kotlinx.serialization.Serializable
@Serializable data class ChatAttachment(val unused: Boolean = false)
@Serializable data class ConversationDelegationSettings(val enabled: Boolean) { fun applyTo(defaults: ModelDelegationSettings): ModelDelegationSettings = error("Delegation is outside persistence tests") }
@Serializable class MultiSearchResearchSelection { fun applyTo(defaults: ModelDelegationSettings): ModelDelegationSettings = error("Research is outside persistence tests") }
data class ModelDelegationSettings(val enabled: Boolean = false, val automaticResearch: Boolean = false, val researchEnabled: Boolean = false, val reviewerEnabled: Boolean = false, val processingOwnership: Int = 100) { fun normalized(): ModelDelegationSettings = error("Delegation is outside persistence tests") }
'''
ports['delegation.kt']='''package dev.chungjungsoo.gptmobile.data.delegation
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
object DelegationPolicyResolver { fun suppressForCombined(settings: ModelDelegationSettings, context: CombinedExecutionContext?): ModelDelegationSettings = error("Delegation is outside persistence tests") }
'''
ports['timeline_helpers.kt']='''package dev.chungjungsoo.gptmobile.data.database.entity
fun List<AssistantTimelineItem>.uniformResponseSource(): ResponseSource? = error("Unrelated source-attribution edit is outside persistence tests")
'''
ports['logger.kt']='''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(tag: String, message: String): Unit = error("Tests inject a logger; no application logging should execute") }
'''
for name,data in ports.items():add(name,data);manifest['ports'][name]=hashlib.sha256(data.encode()).hexdigest()
cp=str(CORE/'production.jar')+':'+(RESOURCES/'classpath.txt').read_text().strip()+':'+':'.join(str(p) for p in sorted((CORE/'aar-jars').glob('*.jar')))
compiler=['java','-Xmx512m','-XX:MaxMetaspaceSize=256m','-cp',str(DEPS/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-Xplugin='+str(DEPS/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-Xfriend-paths='+str(CORE/'production.jar'),'-module-name','portuguese_metadata','-classpath',cp,'-d',str(OUT/'tests.jar'),*map(str,inputs)]
manifest['compileCommand']=compiler
r=subprocess.run(compiler,capture_output=True,text=True);(OUT/'compile.log').write_text(r.stdout+r.stderr);manifest['compileExitCode']=r.returncode
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n')
print('compile',r.returncode,flush=True)
if r.returncode:print(r.stdout+r.stderr);sys.exit(r.returncode)
cmd=['java','-ea','-Xmx256m','-cp',str(OUT/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePersistenceTest']
r=subprocess.run(cmd,capture_output=True,text=True);(OUT/'junit.log').write_text(r.stdout+r.stderr);manifest['junitCommand']=cmd;manifest['junitExitCode']=r.returncode
manifest['currentSourceHashesMatch']=all(hashlib.sha256((ROOT/p).read_bytes()).hexdigest()==v for p,v in manifest['sourceFiles'].items())
manifest['testedJarSha256']=hashlib.sha256((OUT/'tests.jar').read_bytes()).hexdigest()
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(r.stdout+r.stderr);sys.exit(r.returncode)
