import os, json, subprocess, hashlib
from pathlib import Path
import argparse,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path);a=p.parse_args()
r=a.repo.resolve();d=a.deps.resolve();o=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='continuation-research-'));o.mkdir(parents=True,exist_ok=True)
for generated in o.glob('*.kt'): generated.unlink()
slices={}
def sliced(name,path,start,end=None,header=''):
 t=(r/path).read_text(); s=t[t.index(start):t.index(end) if end else None]; (o/name).write_text(header+s); slices[name]={'file':path,'sha256':hashlib.sha256(s.encode()).hexdigest(),'start':start,'end':end}
sliced('OutputLineage.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/OutputFingerprint.kt','@Serializable\nenum class OutputOrigin','\nprivate val modelIdentifier','package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.Serializable\n')
sliced('Challenge.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalResearchWorkflow.kt','internal fun looksLikeConsentOrScriptShell','private data class PageReadAttempt','package dev.chungjungsoo.gptmobile.data.agent.tool\n')
sliced('ResearchEvent.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchModelCoordinator.kt','@Serializable\ninternal enum class ResearchModelStage','internal enum class ResearchAdmission','package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.Serializable\nimport dev.chungjungsoo.gptmobile.research.reliability.ProviderOutcome\n')
sliced('ProviderLimitDecision.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderLimitDecision.kt','@Serializable\ndata class ProviderLimitDecision','internal suspend fun ProviderLimitDecision.bindAuthority','package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.Serializable\n')
sliced('PublicCaptureBinding.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceTransfer.kt','/** Enables passage relevance',header='package dev.chungjungsoo.gptmobile.data.research\n')
session=next(l for l in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt').read_text().splitlines() if l.startswith('data class ResearchSession('));(o/'Session.kt').write_text('package dev.chungjungsoo.gptmobile.data.research\n'+session+'\ninternal data class ResearchModelRequestBudget(val outputTokens: Int, val inputTokens: Int = Int.MAX_VALUE, val bounded: Boolean = false)\n');slices['Session.kt']={'file':'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt','sha256':hashlib.sha256(session.encode()).hexdigest()}
content_scope_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/MultiSearchResearchSelection.kt'
content_scope=next(l for l in (r/content_scope_path).read_text().splitlines() if l.startswith('enum class ResearchContentScope'))
(o/'ResearchContentScope.kt').write_text('package dev.chungjungsoo.gptmobile.data.model\n@kotlinx.serialization.Serializable\n'+content_scope+'\n')
slices['ResearchContentScope.kt']={'file':content_scope_path,'sha256':hashlib.sha256(content_scope.encode()).hexdigest(),'scope':'Exact content scope enum'}
import sys
archive_path=r/'docs/repairs/evidence/intelligence-completion-2026-12-06/host-boundary-sources.json'
materializer=r/'docs/repairs/evidence/intelligence-completion-2026-12-06/materialize_host_sources.py'
boundary_root=o/'boundary-sources'
materialize_command=[sys.executable,str(materializer),str(boundary_root)]
materialized=subprocess.run(materialize_command,capture_output=True,text=True,check=True)
port_names=['Jsoup.kt','AtomicFile.kt','ProviderPorts.kt','Authority.kt','Outcome.kt','Delegation.kt','Failure.kt']
port_paths={name:boundary_root/'research'/name for name in port_names}
ports={name:path.read_text() for name,path in port_paths.items()}

names=['ResearchExtractionPacket','ResearchClaimVerification','ResearchStructuredOutput','ResearchBatchReview','ResearchReviewPacket','ResearchEvidence','ResearchEvidenceRequirement','ResearchPlanContract','ResearchPlanSteering','ResearchSourcePolicy','ResearchSourceMetadata','ResearchReplayManifest','ResearchAcquisitionPlanning','ResearchCoverageAssessment','ResearchSourceDiversity','SourceIdentity','SourceContentValidator','ResearchBibliographyIdentity','ResearchClaimFact','ResearchIntent','ResearchProviderDeferred','ResearchStageTrace','ResearchAttempt','ResearchSchemaCompatibility','ResearchTaskStore','ResearchTaskIndex','ResearchStorageGate','ResearchAtomicFiles','ResearchEvidenceManifest','ResearchResumePolicy','ResearchRecoveryEvidence','SharedResearchSources','ResearchCorpus','ResearchReportPublication']
tests=['ResearchExtractionPacketTest','ResearchIndependentCoverageTest','ResearchStructuredOutputTest','SourceIdentityTest','ResearchReviewPacketTest','ResearchRepairContractsTest','ResearchSourcePlanningTest','ResearchPlanSteeringStoreTest','ResearchSourceDiversityTest','ResearchReplayManifestTest','ResearchSchemaCompatibilityTest','ResearchReportPublicationTest']
extra_tests=['dev.chungjungsoo.gptmobile.data.research.feature.ResearchCohortOverlapIndexTest','dev.chungjungsoo.gptmobile.data.agent.SavedPageReadingIntegrityTest','dev.chungjungsoo.gptmobile.data.research.feature.ScientificAppraisalContractTest','dev.chungjungsoo.gptmobile.data.research.feature.IndependentAppraisalDispositionTest','dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchProgressCountsTest','dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPublicationTest']
names += ['ResearchEvidencePages', 'ResearchEvidenceBodyFiles', 'ResearchPublicationStatus']
tests += ['ResearchEvidencePagesTest', 'ResearchPublicationStatusTest']
files=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in names]+['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in tests]+['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ResearchReportDetail.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryPacket.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchReportContract.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/academic/AcademicModels.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/academic/AcademicPublicationStatus.kt']
sliced('GatewayCapabilityWaitCheckpoint.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityWait.kt','@Serializable\ndata class GatewayCapabilityWaitCheckpoint(', '    internal fun matches(', 'package dev.chungjungsoo.gptmobile.data.network.gateway\nimport kotlinx.serialization.Serializable\n')
with (o/'GatewayCapabilityWaitCheckpoint.kt').open('a') as h: h.write('}\n')
sliced('ResearchModelReply.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchModelCoordinator.kt','internal data class ResearchModelReply(', '/** Only pinned', 'package dev.chungjungsoo.gptmobile.data.research\n')
estimate=next(line for line in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt').read_text().splitlines() if line.strip().startswith('fun estimate(text: String)'))
(o/'ContextEstimate.kt').write_text('package dev.chungjungsoo.gptmobile.data.context\nobject ContextBudgetService {\n'+estimate+'\n}\n')
slices['ContextEstimate.kt']={'file':'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt','sha256':hashlib.sha256(estimate.encode()).hexdigest(),'scope':'Exact estimate function only; other context behavior not compiled'}
reading_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/SavedPageReading.kt'
reading=(r/reading_path).read_text(); blocks=[reading[reading.index('internal object SavedPageReading {'):reading.index('    fun sources(')],reading[reading.index('    fun append('):reading.index('    fun fingerprints(')]]
(o/'SavedPageReadingIntegritySlice.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n'+''.join(blocks)+'}\n')
slices['SavedPageReadingIntegritySlice.kt']={'file':reading_path,'sha256':hashlib.sha256(''.join(blocks).encode()).hexdigest(),'scope':'Exact constants, append, sizing, validation, recovery. Provider replay integration excluded'}
sliced('DeliveryProofValidation.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolResultDeliveryProof.kt','internal object ToolResultDeliveryProof {','    fun digest(', 'package dev.chungjungsoo.gptmobile.data.agent\n')
with (o/'DeliveryProofValidation.kt').open('a') as h: h.write('}\n')
producer=next(line for line in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/SavedPageDeterministicNotes.kt').read_text().splitlines() if 'const val PRODUCER' in line)
(o/'SavedNotesProducer.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent\ninternal object SavedPageDeterministicNotes {\n'+producer+'\n}\n')
files += ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/TextTokenEstimate.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/SavedPageReadingIntegrity.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ReplayUtf8.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ReplayJsonBytes.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/SavedPageReadingIntegrityTest.kt']
sliced('ResearchTextChunks.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt','internal fun researchTextChunks(',header='package dev.chungjungsoo.gptmobile.data.research\n')
sliced('AppraisalEnums.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchFeatureSettings.kt','@Serializable\nenum class ArticleCoverage', '/** Functional consent history', 'package dev.chungjungsoo.gptmobile.data.research.feature\nimport kotlinx.serialization.Serializable\n')
sliced('MergeScientificField.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ArticleExaminationCoordinator.kt','internal fun mergeScientificField(', '/** Only a complete structured body', 'package dev.chungjungsoo.gptmobile.data.research.feature\nimport kotlinx.serialization.json.Json\nimport kotlinx.serialization.encodeToString\n')
sliced('NamespaceScientificPassages.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ArticleExaminationCoordinator.kt','internal fun namespaceScientificPassages(', 'internal class ExaminationInterrupted', 'package dev.chungjungsoo.gptmobile.data.research.feature\nimport kotlinx.serialization.json.Json\nimport kotlinx.serialization.encodeToString\n')
sliced('IndependentAppraisalReport.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ArticleExaminationCoordinator.kt','@Serializable\ndata class IndependentAppraisalReport(', '@Serializable\ndata class SourceValidationReceipt', 'package dev.chungjungsoo.gptmobile.data.research.feature\nimport kotlinx.serialization.Serializable\n')
sliced('WorkStudyRelationship.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchStudyReview.kt','data class WorkStudyRelationship(', '/** Versioned app rubric', 'package dev.chungjungsoo.gptmobile.data.research.feature\n')
appraisal_ports={
 'RoomAnnotations.kt': 'package androidx.room\nimport kotlin.reflect.KClass\nannotation class Entity(val tableName:String="",val primaryKeys:Array<String> = [],val foreignKeys:Array<ForeignKey> = [],val indices:Array<Index> = [])\nannotation class ForeignKey(val entity:KClass<*>,val parentColumns:Array<String>,val childColumns:Array<String>,val onDelete:Int=0) { companion object {const val CASCADE=5;const val RESTRICT=1} }\nannotation class Index(vararg val value:String,val unique:Boolean=false)\nannotation class PrimaryKey(val autoGenerate:Boolean=false)\nannotation class ColumnInfo(val name:String="",val defaultValue:String="")\n',
 'AppraisalDiagnosticBoundary.kt': 'package dev.chungjungsoo.gptmobile.data.security\nobject DiagnosticRedactor { fun redact(text:String):String = error("Unexercised diagnostic-redaction boundary; this harness does not qualify logging") }\n'
}
for name,content in appraisal_ports.items():
 (o/name).write_text(content)
 ports[name]=content
feature_names=['ResearchCohortOverlapIndex','ResearchEntities','ScientificAppraisalContract','ExaminationQuoteLocator','ExaminationOutput','ExaminationFieldRepair','IndependentAppraisalDisposition']
files += ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/'+name+'.kt' for name in feature_names]
files += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchCohortOverlapIndexTest.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ScientificAppraisalContractTest.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/IndependentAppraisalDispositionTest.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchProgressCounts.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchProgressCountsTest.kt']
files += [str(path.relative_to(r)) for path in (r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery').glob('*.kt')]
files += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryPublicationTest.kt']
files += ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/DeepResearchSettings.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ResearchUserLimits.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/academic/AcademicReadRoute.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryTest.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchCompletionAssessment.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchCompletionAssessmentTest.kt']
extra_tests += ['dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryTest','dev.chungjungsoo.gptmobile.data.research.ResearchCompletionAssessmentTest']
sliced('AgentProviderSession.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentContracts.kt','interface AgentProviderSession {', 'sealed interface AgentRunEvent', 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.coroutines.flow.Flow\n')
sliced('PublicationRestoreGuard.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskRecoverySnapshot.kt','internal fun researchPublicationRestorePreservesExisting(',header='package dev.chungjungsoo.gptmobile.data.research\n')
criteria_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportDiagnostics.kt'
criteria=next(line for line in (r/criteria_path).read_text().splitlines() if line.strip().startswith('internal val researchCriteria ='))
(o/'ResearchCriteria.kt').write_text('package dev.chungjungsoo.gptmobile.data.diagnostics\nobject IssueReportDiagnostics {\n'+criteria+'\n}\n')
slices['ResearchCriteria.kt']={'file':criteria_path,'sha256':hashlib.sha256(criteria.encode()).hexdigest(),'scope':'Exact delivery criterion allowlist; diagnostic pipeline excluded'}
recovery_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/RecoveryBlock.kt'
recovery_message_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResponseRecoveryContext.kt'
recovery_lines=[next(line for line in (r/recovery_message_path).read_text().splitlines() if line.startswith('internal const val RECOVERY_ACCESS_MESSAGE')),next(line for line in (r/recovery_path).read_text().splitlines() if line.startswith('internal class SavedEvidenceAccessDenied'))]
assert len(recovery_lines)==2
(o/'SavedEvidenceAccessDenied.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent\n'+'\n'.join(recovery_lines)+'\n')
slices['SavedEvidenceAccessDenied.kt']={'file':recovery_path,'sha256':hashlib.sha256('\n'.join(recovery_lines).encode()).hexdigest(),'scope':'Exact authorization denial exception and message'}
slices['SavedEvidenceAccessDeniedMessage.kt']={'file':recovery_message_path,'sha256':hashlib.sha256(recovery_lines[0].encode()).hexdigest(),'scope':'Exact authorization denial message'}
delivery_ports={
 'DeliveryProviderEventBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.JsonObject
data class AgentToolDefinition(val name:String,val description:String,val inputSchema:JsonObject)
data class AgentToolExchange(val unused:Boolean=false)
sealed interface ProviderEvent {
 data class TextDelta(val text:String, val lineage:dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()):ProviderEvent
 data class ToolCall(val callId:String,val name:String,val arguments:JsonObject):ProviderEvent
 data class Failed(val message:String,val errorCode:String?=null,val failureDetails:JsonObject?=null):ProviderEvent
 data class Notice(val message:String,val persistent:Boolean=false,val researchDelivery:dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt?=null):ProviderEvent
 data class Usage(val finishReason:String?=null):ProviderEvent
 data object Completed:ProviderEvent
}
''',
 'DeliveryDiagnosticBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(category:String,message:String,level:String="I") = Unit }
object IssueReportContext { fun identifierHash(namespace:String,value:String?):String? { check(value==null) { "Non-null receipt hashing is outside this delivery host boundary" }; return null } }
''',
 'BackupRecoveryBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.research
data class ResearchTaskRecoverySnapshot(val executions:List<ResearchExecutionRecord>, val publications:List<ResearchReportPublication>) {
 fun validated(tasks:List<AcceptedResearchTask>):ResearchTaskRecoverySnapshot = error("Backup recovery is outside this delivery host proof")
}
'''
}
for name,content in delivery_ports.items():
 (o/name).write_text(content)
 ports[name]=content
files=list(dict.fromkeys(files))
cp=os.pathsep.join(str(p) for p in d.glob('*.jar') if not p.name.startswith('ktlint'))
cargs=['java','-Xmx650m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(d/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(o/'classes'),*[str(p) for p in o.glob('*.kt')],*[str(p) for p in port_paths.values()],*[str(r/f) for f in files]]
c=subprocess.run(cargs,capture_output=True,text=True);(o/'compile.log').write_text(c.stdout+c.stderr);print('compile',c.returncode,c.stdout+c.stderr)
receipt={'scope':'Focused host evidence, scientific appraisal and report delivery: whole production source identity, diversity, coverage, structured salvage, review packets and delivery package; exact saved-reading validation/recovery slices. Whole temporary TaskStore publication/CAS/serialization/mutex behavior and exact AgentProviderSession interface. Provider events/tool schemas are explicit host boundary declarations; they do not qualify adapters or tool dispatch. Room annotations are host boundary declarations; unexpected diagnostic redaction or backup recovery calls fail fast. Logging is a no-op boundary and not qualified. No Android worker, lifecycle, live providers, raw ToolBatchCheckpoint integration or backup import qualified. Android AtomicFile is fail-fast; real disk persistence, UI and provider dispatch are not qualified. Slices of event/session/provider-limit schema and challenge classifier are documented by exact source digests.','source_sha256':{f:hashlib.sha256((r/f).read_bytes()).hexdigest() for f in files+[str(archive_path.relative_to(r)),str(materializer.relative_to(r))]},'slices':slices,'ports':{n:hashlib.sha256(b.encode()).hexdigest() for n,b in ports.items()},'compile_exit':c.returncode,'commands':[materialize_command,cargs],'host_boundary_archive':str(archive_path.relative_to(r)),'host_boundary_materializer':str(materializer.relative_to(r))}
if c.returncode==0:
 targs=['java','-ea','-Xmx256m','-cp',str(o/'classes')+os.pathsep+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.research.'+n for n in tests],*extra_tests];t=subprocess.run(targs,capture_output=True,text=True);(o/'test.log').write_text(t.stdout+t.stderr);print('test',t.returncode,t.stdout+t.stderr);receipt.update(test_exit=t.returncode,test_output=t.stdout+t.stderr);receipt['commands'].append(targs)
(o/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n');raise SystemExit(receipt.get('test_exit',c.returncode))
