import os, json, subprocess, hashlib
from pathlib import Path
r=Path('/workspace/scratch/8d9a3890e6da/repo');d=Path('/workspace/scratch/9c85f625932e/intake/hostdeps');o=Path('/workspace/scratch/8d9a3890e6da/memory-research-host/research');o.mkdir(parents=True,exist_ok=True)
slices={}
def sliced(name,path,start,end=None,header=''):
 t=(r/path).read_text(); s=t[t.index(start):t.index(end) if end else None]; (o/name).write_text(header+s); slices[name]={'file':path,'sha256':hashlib.sha256(s.encode()).hexdigest(),'start':start,'end':end}
sliced('Challenge.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalResearchWorkflow.kt','internal fun looksLikeConsentOrScriptShell','private data class PageReadAttempt','package dev.chungjungsoo.gptmobile.data.agent.tool\n')
sliced('ResearchEvent.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchModelCoordinator.kt','@Serializable\ninternal enum class ResearchModelStage','internal enum class ResearchAdmission','package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.Serializable\nimport dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome\n')
sliced('ProviderLimitDecision.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderLimitDecision.kt','@Serializable\ndata class ProviderLimitDecision','internal suspend fun ProviderLimitDecision.bindAuthority','package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.Serializable\n')
sliced('PublicCaptureBinding.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceTransfer.kt','/** Enables passage relevance',header='package dev.chungjungsoo.gptmobile.data.research\n')
session=next(l for l in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt').read_text().splitlines() if l.startswith('data class ResearchSession('));(o/'Session.kt').write_text('package dev.chungjungsoo.gptmobile.data.research\n'+session+'\ninternal data class ResearchModelRequestBudget(val outputTokens: Int, val inputTokens: Int = Int.MAX_VALUE, val bounded: Boolean = false)\n');slices['Session.kt']={'file':'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt','sha256':hashlib.sha256(session.encode()).hexdigest()}
structure=next(l for l in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/DeepResearchSettings.kt').read_text().splitlines() if l.startswith('enum class ResearchReportStructure'));(o/'Structure.kt').write_text('package dev.chungjungsoo.gptmobile.data.model\n'+structure+'\n')
ports={
'Jsoup.kt':'''package org.jsoup
object Jsoup { fun parse(text:String):Document=error("Unexercised HTML parser boundary") }
class Document { fun selectFirst(selector:String):Element?=error("Unexercised HTML parser boundary") }
class Element { fun attr(name:String):String=error("Unexercised HTML parser boundary") }
''',
'AtomicFile.kt':'''package android.util
class AtomicFile(file:java.io.File) {
 fun openRead():java.io.FileInputStream=error("Unexercised Android AtomicFile boundary")
 fun startWrite():java.io.FileOutputStream=error("Unexercised Android AtomicFile boundary")
 fun finishWrite(output:java.io.FileOutputStream):Unit=error("Unexercised Android AtomicFile boundary")
 fun failWrite(output:java.io.FileOutputStream):Unit=error("Unexercised Android AtomicFile boundary")
 fun delete():Unit=error("Unexercised Android AtomicFile boundary")
}
''',
'ProviderPorts.kt':'''package dev.chungjungsoo.gptmobile.data.network
import kotlinx.serialization.Serializable
@Serializable data class GitHubProviderCheckpoint(val unused:String="")
@Serializable data class GitHubTransportCheckpoint(val key:String="")
''',
'Authority.kt':'''package dev.chungjungsoo.gptmobile.data.context
@kotlinx.serialization.Serializable data class CapturedProviderAuthority(val unused:String="")
''',
'Outcome.kt':'''package dev.chungjungsoo.gptmobile.research.reliability
@kotlinx.serialization.Serializable enum class ProviderOutcome { UNUSED }
''',
'Delivery.kt':'''package dev.chungjungsoo.gptmobile.data.research.delivery
@kotlinx.serialization.Serializable data class ResearchDeliveryReceipt(val unused:String="")
''',
'Delegation.kt':'''package dev.chungjungsoo.gptmobile.data.delegation
@kotlinx.serialization.Serializable data class DelegationPlanCheckpoint(val unused:String="")
''',
'Failure.kt':'''package dev.chungjungsoo.gptmobile.data.agent
class ProviderRecoveryFailure(code:String,correlation:kotlinx.serialization.json.JsonObject):RuntimeException(code)
'''
}
for name,body in ports.items():(o/name).write_text(body)
names=['ResearchEvidence','ResearchEvidenceRequirement','ResearchPlanContract','ResearchPlanSteering','ResearchSourcePolicy','ResearchSourceMetadata','ResearchReplayManifest','ResearchAcquisitionPlanning','ResearchCoverageAssessment','ResearchSourceDiversity','SourceIdentity','SourceContentValidator','ResearchBibliographyIdentity','ResearchClaimFact','ResearchIntent','ResearchProviderDeferred','ResearchStageTrace','ResearchAttempt','ResearchSchemaCompatibility','ResearchTaskStore','ResearchTaskIndex','ResearchStorageGate','ResearchAtomicFiles','ResearchEvidenceManifest','ResearchResumePolicy','ResearchRecoveryEvidence','SharedResearchSources','ResearchCorpus']
tests=['ResearchSourcePlanningTest','ResearchPlanSteeringStoreTest','ResearchSourceDiversityTest','ResearchReplayManifestTest','ResearchSchemaCompatibilityTest']
files=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in names]+['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in tests]+['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ResearchReportDetail.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryPacket.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchReportContract.kt']
cp=os.pathsep.join(str(p) for p in d.glob('*.jar') if not p.name.startswith('ktlint'))
cargs=['java','-Xmx650m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(d/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(o/'classes'),*[str(p) for p in o.glob('*.kt')],*[str(r/f) for f in files]]
c=subprocess.run(cargs,capture_output=True,text=True);(o/'compile.log').write_text(c.stdout+c.stderr);print('compile',c.returncode,c.stdout+c.stderr)
receipt={'scope':'Whole production research evidence, coverage, plan, temporary TaskStore, serialization, mutex, selection and delivery-packet paths. Slices of event/session/provider-limit schema and challenge classifier. Android AtomicFile is fail-fast; real disk persistence, UI, provider workflow and dispatch are not qualified. Unused provider/delivery schema ports are not evidence of those routes.','source_sha256':{f:hashlib.sha256((r/f).read_bytes()).hexdigest() for f in files},'slices':slices,'ports':{n:hashlib.sha256(b.encode()).hexdigest() for n,b in ports.items()},'compile_exit':c.returncode,'commands':[cargs]}
if c.returncode==0:
 targs=['java','-ea','-Xmx256m','-cp',str(o/'classes')+os.pathsep+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.research.'+n for n in tests]];t=subprocess.run(targs,capture_output=True,text=True);(o/'test.log').write_text(t.stdout+t.stderr);print('test',t.returncode,t.stdout+t.stderr);receipt.update(test_exit=t.returncode,test_output=t.stdout+t.stderr);receipt['commands'].append(targs)
(o/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n');raise SystemExit(receipt.get('test_exit',c.returncode))
