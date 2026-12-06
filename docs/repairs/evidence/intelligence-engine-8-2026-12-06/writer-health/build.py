from pathlib import Path
import hashlib,json,subprocess
import argparse,tempfile
parser=argparse.ArgumentParser(description="Reproduce the scoped Kotlin host checks; no Android or live-provider qualification.")
parser.add_argument('--repo',type=Path,required=True)
parser.add_argument('--deps',type=Path,required=True,help="Directory of checksum-verified Kotlin/JUnit/serialization jars from gradle/verification-metadata.xml")
parser.add_argument('--out',type=Path)
args=parser.parse_args()
repo=args.repo.resolve();deps=args.deps.resolve();root=args.out.resolve() if args.out else Path(tempfile.mkdtemp(prefix='writer-health-'))
root.mkdir(parents=True,exist_ok=True)
src=root/'sources';src.mkdir(exist_ok=True)
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/';test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
files=[base+'delegation/KnownWriterFailures.kt',base+'network/error/ProviderFailure.kt',base+'network/error/ProviderBudgetEvidence.kt',base+'model/ClientType.kt',base+'database/entity/PlatformV2.kt',base+'agent/CombinedRecoveryFailure.kt',base+'agent/CombinedFallbackEligibility.kt',test+'delegation/WriterLoadReadinessTest.kt',test+'agent/CombinedFallbackEligibilityTest.kt',test+'agent/CombinedProviderOutageRecoveryTest.kt']
ports={
'Android.kt':'package android.os\ninterface Parcelable\n',
'Parcelize.kt':'package kotlinx.parcelize\nannotation class Parcelize\n',
'Room.kt':'package androidx.room\nannotation class Entity(val tableName:String)\nannotation class PrimaryKey(val autoGenerate:Boolean)\nannotation class ColumnInfo(val name:String,val defaultValue:String="")\n',
'SafetySettings.kt':'package dev.chungjungsoo.gptmobile.data.model\nobject GeminiSafetySettings { const val BLOCK_NONE="BLOCK_NONE" }\n',
'ProviderOpaque.kt':'package dev.chungjungsoo.gptmobile.data.agent\ntypealias ProgressDeadlineOutcome=Unit\n',
'Network.kt':'package dev.chungjungsoo.gptmobile.data.network\ntypealias ProviderLimitDecision=Unit\n',
'Message.kt':'''package dev.chungjungsoo.gptmobile.data.database.entity
import dev.chungjungsoo.gptmobile.data.agent.CombinedRecoveryFailure
class MessageV2
class Timeline(val combinedFailure:CombinedRecoveryFailure?,val combinedQuality:Quality?)
class Quality(val finalAssessment:Boolean,val protocolComplete:Boolean,val complete:Boolean,val correctionRequired:Boolean,val lengthCompliance:String,val topicCoverage:String,val revisionId:String,val answerDigest:String)
class Manifest(val runId:String,val id:String,val revisionId:String,val bodyLength:Long,val materialized:Boolean,val bodyDigest:String)
fun MessageV2.effectiveTimeline():List<Timeline> = error("Unexercised saved-message revision hydration")
fun MessageV2.effectiveCombinedManifest():Manifest? = error("Unexercised saved-message manifest")
fun MessageV2.effectiveContent():String = error("Unexercised saved-message body")
fun MessageV2.effectiveRunId():String? = error("Unexercised saved-message run")
fun MessageV2.hasHistoricalRevisionSelected():Boolean = error("Unexercised saved-message revision")
'''
}
for name,value in ports.items():(src/name).write_text(value)
contracts=(repo/(base+'agent/AgentContracts.kt')).read_text();event=next(l for l in contracts.splitlines() if 'data class Failed(' in l);(src/'ProviderEvent.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.JsonObject\nsealed interface ProviderEvent {\n'+event+'\n}\n')
evidence=(repo/(base+'research/ResearchEvidence.kt')).read_text();digest=next(l for l in evidence.splitlines() if l.startswith('fun researchHash('));(src/'ResearchHash.kt').write_text('package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\n'+digest+'\n')
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if not p.name.startswith('ktlint'))
cmd=['java','-Xmx650m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]+[str(repo/p) for p in files]
c=subprocess.run(cmd,capture_output=True,text=True);(root/'compile.log').write_text(c.stdout+c.stderr)
run=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.delegation.WriterLoadReadinessTest','dev.chungjungsoo.gptmobile.data.agent.CombinedFallbackEligibilityTest','dev.chungjungsoo.gptmobile.data.agent.CombinedProviderOutageRecoveryTest']
t=subprocess.run(run,capture_output=True,text=True) if c.returncode==0 else None
output=t.stdout+t.stderr if t else c.stdout+c.stderr
(root/'junit.log').write_text(output)
(root/'receipt.json').write_text(json.dumps({'scope':'Exact whole KnownWriterFailures, ProviderFailure, ProviderBudgetEvidence, ClientType, PlatformV2, CombinedRecoveryFailure and CombinedFallbackEligibility. Exact ProviderEvent.Failed/researchHash declarations. Actual JSON persistence, credential/model identity changes, expiry, cooldown, reconciliation, and recovery/fallback classification run. Android Parcelize/Room annotations are boundary-only empty ports. Unused message/history/manifest ports throw; Android storage, full Combined orchestration/election/publication and provider invocation are not qualified.','source_sha256':{p:hashlib.sha256((repo/p).read_bytes()).hexdigest() for p in files},'slice_sha256':{'ProviderEvent.Failed':hashlib.sha256(event.encode()).hexdigest(),'researchHash':hashlib.sha256(digest.encode()).hexdigest()},'port_sha256':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'compile_command':cmd,'test_command':run,'compile_exit':c.returncode,'test_exit':t.returncode if t else None,'junit':output},indent=2)+'\n')
print(output);raise SystemExit(c.returncode or (t.returncode if t else 1))
