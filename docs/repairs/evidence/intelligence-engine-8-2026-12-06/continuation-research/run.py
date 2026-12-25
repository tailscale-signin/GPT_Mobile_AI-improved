import os, json, subprocess, hashlib
from pathlib import Path
import argparse,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path);a=p.parse_args()
r=a.repo.resolve();d=a.deps.resolve();o=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='continuation-research-'));o.mkdir(parents=True,exist_ok=True)
for generated in o.glob('*.kt'): generated.unlink()
slices={}
def sliced(name,path,start,end=None,header=''):
 t=(r/path).read_text(); s=t[t.index(start):t.index(end) if end else None]; (o/name).write_text(header+s); slices[name]={'file':path,'sha256':hashlib.sha256(s.encode()).hexdigest(),'start':start,'end':end}
sliced('Challenge.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalResearchWorkflow.kt','internal fun looksLikeConsentOrScriptShell','private data class PageReadAttempt','package dev.chungjungsoo.gptmobile.data.agent.tool\n')
sliced('ResearchEvent.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchModelCoordinator.kt','@Serializable\ninternal enum class ResearchModelStage','internal enum class ResearchAdmission','package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.Serializable\nimport dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome\n')
sliced('ProviderLimitDecision.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderLimitDecision.kt','@Serializable\ndata class ProviderLimitDecision','internal suspend fun ProviderLimitDecision.bindAuthority','package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.Serializable\n')
sliced('PublicCaptureBinding.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceTransfer.kt','/** Enables passage relevance',header='package dev.chungjungsoo.gptmobile.data.research\n')
session=next(l for l in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt').read_text().splitlines() if l.startswith('data class ResearchSession('));(o/'Session.kt').write_text('package dev.chungjungsoo.gptmobile.data.research\n'+session+'\ninternal data class ResearchModelRequestBudget(val outputTokens: Int, val inputTokens: Int = Int.MAX_VALUE, val bounded: Boolean = false)\n');slices['Session.kt']={'file':'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt','sha256':hashlib.sha256(session.encode()).hexdigest()}
structure=next(l for l in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/DeepResearchSettings.kt').read_text().splitlines() if l.startswith('enum class ResearchReportStructure'));(o/'ResearchReportStructure.kt').write_text('package dev.chungjungsoo.gptmobile.data.model\n'+structure+'\n')
import sys
archive_path=r/'docs/repairs/evidence/intelligence-completion-2026-12-06/host-boundary-sources.json'
materializer=r/'docs/repairs/evidence/intelligence-completion-2026-12-06/materialize_host_sources.py'
boundary_root=o/'boundary-sources'
materialize_command=[sys.executable,str(materializer),str(boundary_root)]
materialized=subprocess.run(materialize_command,capture_output=True,text=True,check=True)
port_names=['Jsoup.kt','AtomicFile.kt','ProviderPorts.kt','Authority.kt','Outcome.kt','Delivery.kt','Delegation.kt','Failure.kt']
port_paths={name:boundary_root/'research'/name for name in port_names}
ports={name:path.read_text() for name,path in port_paths.items()}

names=['ResearchEvidence','ResearchEvidenceRequirement','ResearchPlanContract','ResearchPlanSteering','ResearchSourcePolicy','ResearchSourceMetadata','ResearchReplayManifest','ResearchAcquisitionPlanning','ResearchCoverageAssessment','ResearchSourceDiversity','SourceIdentity','SourceContentValidator','ResearchBibliographyIdentity','ResearchClaimFact','ResearchIntent','ResearchProviderDeferred','ResearchStageTrace','ResearchAttempt','ResearchSchemaCompatibility','ResearchTaskStore','ResearchTaskIndex','ResearchStorageGate','ResearchAtomicFiles','ResearchEvidenceManifest','ResearchResumePolicy','ResearchRecoveryEvidence','SharedResearchSources','ResearchCorpus']
tests=['ResearchSourcePlanningTest','ResearchPlanSteeringStoreTest','ResearchSourceDiversityTest','ResearchReplayManifestTest','ResearchSchemaCompatibilityTest']
files=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in names]+['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in tests]+['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ResearchReportDetail.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryPacket.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchReportContract.kt']
cp=os.pathsep.join(str(p) for p in d.glob('*.jar') if not p.name.startswith('ktlint'))
cargs=['java','-Xmx650m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(d/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(o/'classes'),*[str(p) for p in o.glob('*.kt')],*[str(p) for p in port_paths.values()],*[str(r/f) for f in files]]
c=subprocess.run(cargs,capture_output=True,text=True);(o/'compile.log').write_text(c.stdout+c.stderr);print('compile',c.returncode,c.stdout+c.stderr)
receipt={'scope':'Whole production research evidence, coverage, plan, temporary TaskStore, serialization, mutex, selection and delivery-packet paths. Slices of event/session/provider-limit schema and challenge classifier. Android AtomicFile is fail-fast; real disk persistence, UI, provider workflow and dispatch are not qualified. Unused provider/delivery schema ports are not evidence of those routes.','source_sha256':{f:hashlib.sha256((r/f).read_bytes()).hexdigest() for f in files+[str(archive_path.relative_to(r)),str(materializer.relative_to(r))]},'slices':slices,'ports':{n:hashlib.sha256(b.encode()).hexdigest() for n,b in ports.items()},'compile_exit':c.returncode,'commands':[materialize_command,cargs],'host_boundary_archive':str(archive_path.relative_to(r)),'host_boundary_materializer':str(materializer.relative_to(r))}
if c.returncode==0:
 targs=['java','-ea','-Xmx256m','-cp',str(o/'classes')+os.pathsep+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.research.'+n for n in tests]];t=subprocess.run(targs,capture_output=True,text=True);(o/'test.log').write_text(t.stdout+t.stderr);print('test',t.returncode,t.stdout+t.stderr);receipt.update(test_exit=t.returncode,test_output=t.stdout+t.stderr);receipt['commands'].append(targs)
(o/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n');raise SystemExit(receipt.get('test_exit',c.returncode))
