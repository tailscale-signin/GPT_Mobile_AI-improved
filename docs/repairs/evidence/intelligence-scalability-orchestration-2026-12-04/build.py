from pathlib import Path
import argparse, hashlib, json, subprocess, sys, tempfile
parser = argparse.ArgumentParser(description="Source-bound orchestration storage/replay tests; Android environment is ported, not qualified.")
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[4])
parser.add_argument('--deps', type=Path, required=True, help='Directory containing the Kotlin 2.4.20, serialization 1.11.0, coroutines 1.11.0 and JUnit 4.13.2 jars listed below')
parser.add_argument('--out', type=Path)
options = parser.parse_args()
repo = options.repo.resolve()
root = Path(__file__).resolve().parent
deps = options.deps.resolve()
out = options.out.resolve() if options.out else Path(tempfile.mkdtemp(prefix='orchestration-host-tests-'))
src = out / 'sources'
src.mkdir(parents=True, exist_ok=True)
baseline = source_baseline = False
for p in src.glob('*.kt'):p.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={}; whole=[]; slices=[]; ports={}
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
def read(p):
 b=(repo/p).read_bytes(); hashes[p]=hashlib.sha256(b).hexdigest(); return b.decode()
def add(p):
 (src/Path(p).name).write_text(read(p));whole.append(p)
def part(p,name,fn,desc):
 s=fn(read(p));(src/name).write_text(s);slices[:]=[item for item in slices if item['compiled_file'] != name];slices.append({'parent':p,'compiled_file':name,'compiled_sha256':hashlib.sha256(s.encode()).hexdigest(),'scope':desc})
def between(s,a,b):return s[s.index(a):s.index(b,s.index(a))]
for n in ['ToolReplayIndex','ToolReplayPreparation','ToolExchangeCompactor','SavedPageReading','GitHubContinuationMemory','ToolResultDeliveryProof','SavedViewRecoveryBatch','ToolReplayEnvelopeBudget']:
 add(base+'agent/'+n+'.kt')
for n in ['GitHubEvidenceRelevance','RepositoryGraphSummary','GitHubInventoryQuery','GitHubPullRequestQuery']:
 add(base+'github/'+n+'.kt')
for n in ['ToolBatchJournalTest','DurableTransitionJournalTest','ToolReplayIndexTest','ToolReplayPreparationTest','ToolResultDeliveryProofTest','ToolExchangeCompactorTest','ToolReplayEnvelopeBudgetTest','GitHubSourceDeliveryProgressTest','GitHubSavedReadProgressTest','RepositoryGraphReplayTest']:
 add('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/'+n+'.kt')
part(base+'agent/AgentRunner.kt','ReplayCompactionLogGate.kt',lambda s:header('agent')+between(s,'internal class ReplayCompactionLogGate(', '\nclass AgentRunner('),'Complete unchanged replay compaction logging gate')
part(base+'agent/AgentContracts.kt','AgentContracts.kt', lambda s:header('agent')+'sealed interface ProviderEvent {\n'+between(s,'    data class ToolCall(','    data class ToolResult(')+'}\n'+between(s,'data class AgentToolWorkflowLink(','data class AgentToolResult(')+between(s,'data class AgentToolResult(','/** Managed content reference')+between(s,'data class AgentToolMedia(','enum class AgentRunStatus')+between(s,'data class AgentToolExchange(','interface AgentProviderSession'),'Exact ToolCall, AgentToolResult, media/content/resource DTOs and exchange')
add(base+'agent/ProviderToolReplay.kt')
part(base+'agent/provider/ProviderToolMessages.kt','ProviderModelText.kt',lambda s:header('agent.provider')+'import dev.chungjungsoo.gptmobile.data.agent.*\n'+between(s,'internal fun AgentToolResult.modelText()','private fun AgentToolResult.modelJson()'),'Complete actual provider modelText serialization')
part(base+'agent/ToolResultEnvelope.kt','ToolResultEnvelope.kt',lambda s:header('agent')+'internal object ToolResultEnvelope {\n'+next(l for l in s.splitlines() if 'val unknownOutcomeCodes = ' in l)+'\n'+between(s,'    fun element(','    /** Prefer useful fields')+'}\n','Actual unknown outcome codes and complete element serialization')
part(base+'github/GitHubEvidenceBook.kt','GitHubEvidenceBook.kt',lambda s:header('github')+'import java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n'+next(l for l in s.splitlines() if 'fun digest(text: String)' in l or 'fun digest(value: String)' in l)+'\n}\n','Exact digest declaration')
part(base+'agent/GitHubToolHandoff.kt','ToolHandoffReceipt.kt',lambda s:header('agent')+'import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook\ninternal object ToolHandoffReceipt {\n'+between(s,'        fun fingerprint(','        /** Capture identity')+'}\n','Complete invocation fingerprint and payload serialization')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',lambda s:header('github')+between(s,'internal fun String.githubOperationFamily','internal fun String.isGatewayRepositoryTool'),'Exact operation family normalization')
part(base+'github/GitHubTaskContextBundle.kt','GitHubTaskContextBundle.kt',lambda s:header('github')+'import java.util.Locale\ninternal object GitHubTaskContextBundle {\n'+'\n'.join(l for l in s.splitlines() if 'private val word = ' in l or 'private val camelBoundary = ' in l or 'private val ignoredTerms = ' in l)+'\n'+between(s,'    internal fun terms(','    /** Retain recent immutable symbol')+'}\n','Exact source relevance terms lexer/constants')
part(base+'github/GitHubSemanticSummary.kt','GitHubSemanticSummary.kt',lambda s:header('github')+'internal object GitHubSemanticSummary {\n'+next(l for l in s.splitlines() if 'private const val MAX_SUMMARY_CHARACTERS' in l)+'\n'+between(s,'    internal fun bounded(','    private fun JsonObject.text')+'fun from(operation: String, arguments: JsonObject, source: JsonObject): JsonObject? = error("Unexercised non-source summary")\n}\n','Complete semantic-summary bounded projection')
part(base+'github/GitHubInspection.kt','GitHubInspection.kt',lambda s:header('github')+'internal object GitHubInspection {\n'+'\n'.join(l for l in s.splitlines() if 'val issueSearchQualifier = ' in l or 'val actions = ' in l)+'\n}\n','Exact issue-search qualifier')
part(base+'github/GitHubActionIdentity.kt','GitHubActionIdentity.kt',lambda s:header('github')+'internal object GitHubActionIdentity {\n'+between(s,'    val prListDefaults','    fun bind(')+'}\n','Exact PR defaults and canonical arguments')
part(base+'github/GitHubCollaboration.kt','GitHubCollaboration.kt',lambda s:header('github')+'internal object GitHubCollaboration {\n'+'\n'.join(l for l in s.splitlines() if 'val prActions = ' in l or 'val issueActions = ' in l or 'val reads = ' in l)+'\n}\n','Exact collaboration action sets')
part(base+'github/GitHubRepositoryStateStore.kt','GitHubRepositoryStateStore.kt',lambda s:header('github')+'import java.security.MessageDigest\ninternal object GitHubRepositoryStateStore {\n'+next(l for l in s.splitlines() if 'fun digest(value: String)' in l)+'\n}\n','Exact repository state digest')
part(base+'github/GitHubExecutionJournal.kt','GitHubExecutionJournal.kt',lambda s:header('github')+'internal object GitHubExecutionJournal {\n'+between(s,'        internal fun canonical(', '\n    }')+'\n}\n','Exact selector canonicalization')
for n in ['GitHubSavedReadProgress','GitHubActionSchema']:
 add(base+'agent/'+n+'.kt')
for n in ['GitHubResultViews','GitHubSourcePages','GitHubSavedFragments']:
 add(base+'agent/tool/'+n+'.kt')
part(base+'agent/GitHubReplayRecovery.kt','GitHubReplayRecovery.kt',lambda s:s[:s.index('    fun repeated(')]+'\n}\n','Complete current State, saved-page proof/identity, cursor selection, allowancing, envelope and compaction. Repeated-observation unrelated methods are not compiled.')
part(base+'agent/tool/GitHubOperationTool.kt','GitHubOperationTool.kt',lambda s:header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n'+between(s,'        val names = setOf(','        fun taskTools(')+s[s.index('        fun definition('):s.rfind('\n    }')]+'\n}\n','Complete operation names, immutableRead, nativeArguments and definition')
part(base+'agent/ToolArgumentValidator.kt','ToolArgumentValidator.kt',lambda s:header('agent')+'internal object ToolArgumentValidator {\n'+next(l for l in s.splitlines() if 'fun errors(arguments:' in l)+'\n'+s[s.index('    private fun discriminatorScore('):s.rfind('\n}')]+ '\n}\n','Complete recursive schema errors validation')
part(base+'agent/tool/GitHubOperationArguments.kt','GitHubOperationArguments.kt',lambda s:header('agent.tool')+'internal object GitHubOperationArguments {\n'+between(s,'    fun exclusiveSavedViewAlternatives(','    enum class ReadRule')+'\n}\n','Complete exclusive saved view/schema alternatives')
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',lambda s:header('agent')+between(s,'data class AgentContractVersion','/** Shared by direct'),'Exact current contract version DTO')
part(base+'permissions/GitHubAuthorizationBoundary.kt','GitHubAuthorizationBoundary.kt',lambda s:header('permissions')+'internal object GitHubAuthorizationBoundary {\n'+between(s,'    fun isReplayableRead(','    /** Selecting a mutable branch')+'\n}\n','Actual replay classification, graph classification and local index read classification; not an authorization grant')
part(base+'github/GitHubWorkspaceClient.kt','GitHubWorkspaceReadActions.kt',lambda s:header('github')+'internal object GitHubWorkspaceClient {\n'+between(s,'        val readActions =','        val writeActions =')+'\n}\n','Current native read action classification')
part(base+'github/GitHubTransportRecovery.kt','GitHubTransportRecovery.kt',lambda s:header('github')+'internal object GitHubTransportRecovery {\n'+between(s, '    val codes = ', '\n    fun waitBlocker(')+'\n}\n','Exact transport error codes')
part(base+'github/GitHubBoundedCheckWait.kt','GitHubBoundedCheckWait.kt',lambda s:header('github')+'internal object GitHubBoundedCheckWait {\n'+next(l for l in s.splitlines() if 'const val MAX_SECONDS' in l)+'\n}\n','Exact check wait bound')
ports['UnexercisedBoundaries.kt']=header('agent')+"""
internal object GitHubRemotePageRecovery { fun correction(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? = error("Unexercised remote pagination") }
"""
ports['UnexercisedGitHubBoundaries.kt']=header('github')+"""
internal object GitHubExecutionContinuation { fun requiresExhaustiveSearch(task: String, args: JsonObject): Boolean = error("Unexercised remote search") }
internal object GitHubSearchFrontier { fun continuation(name: String, args: JsonObject, receipt: JsonObject?): JsonObject? = error("Unexercised remote search") }
internal object GitHubOwnedFixtures { const val PLAN = "owned-fixture" }
"""
for name, field in [('GitHubCopilotTasks','reads'),('GitHubRepositoryLifecycle','writes')]:
 part(base+'github/'+name+'.kt', name+'.kt', lambda s,name=name,field=field: header('github')+'internal object '+name+' {\n'+'\n'.join(l for l in s.splitlines() if 'val '+field+' = ' in l or name=='GitHubRepositoryLifecycle' and 'val actions = ' in l)+'\n}\n','Exact native classification fields')
ports['UnexercisedSchemaDocumentation.kt']=header('context')+'internal object ToolSchemaDocumentation { fun compact(schema: JsonObject): JsonObject = error("Unexercised documentation compaction") }\n'
for folder,names in [('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/', ['GitHubGraphReadProgress','GitHubReadPrerequisiteProgress']), ('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/', ['GitHubGraphReadProgressTest','GitHubReadPrerequisiteProgressTest'])]:
 for name in names:
  path=repo/folder/(name+'.kt')
  raw=path.read_bytes(); hashes[str(path.relative_to(repo))]=hashlib.sha256(raw).hexdigest();whole.append(str(path.relative_to(repo)));(src/(name+'.kt')).write_bytes(raw)
add(base+'agent/CurrentRequestContract.kt')
add(base+'github/GatewayIntegrationIntent.kt')
add(base+'research/ResearchIntent.kt')
part(base+'research/ResearchEvidence.kt','ResearchHash.kt',lambda s:header('research')+'import java.security.MessageDigest\n'+next(l for l in s.splitlines() if 'fun researchHash(text:' in l)+'\n','Exact task digest')
part(base+'github/GitHubTaskCoverage.kt','GitHubTaskCoverage.kt',lambda s:header('github')+'internal object GitHubTaskCoverage {\n'+between(s,'    private val testing =','    /** A diagnostic turn')+'\n}\n','Complete test intent classification used by prerequisite progress')
part(base+'github/GitHubTestChecklist.kt','GitHubTestChecklist.kt',lambda s:header('github')+'internal object GitHubTestChecklist {\n'+between(s,'    fun integration(','    fun fixtureApprovalPreflight(')+'\n}\n','Actual integration task classifier; checklist scheduler not compiled in transport suite')
ports['UnusedAnswerPolicy.kt']=header('agent')+'@kotlinx.serialization.Serializable data class CombinedAnswerPolicy(val request: String) { companion object { fun from(request: String) = CombinedAnswerPolicy(request) } }\n'
opaque=['ToolPayloadMetrics','ToolRepeatAdmissionEvidence','ToolInventoryPaginationEvidence','GitHubSearchValidationEvidence']
ports['UnusedTypes.kt']=header('agent')+'\n'.join('typealias '+n+' = Unit' for n in opaque)+'\n'
ports['UnusedProvenance.kt']=header('permissions')+'typealias PersonalDataProvenance = Unit\n'
for n,s in ports.items():(src/n).write_text(s)
part(base+'github/GitHubCiFixture.kt','GitHubCiFixture.kt',lambda s:header('github')+'internal object GitHubCiFixture {\n'+'\n'.join(l for l in s.splitlines() if any('const val '+n+' ' in l for n in ['PATH','DEFINITION_SHA256','DEFINITION_BLOB_SHA']))+'\n'+between(s,'    fun planSchema()', '    fun dispatch(')+'\n}\n','Exact workflow plan schema and its reviewed identity constants; lifecycle and transport excluded.')

add(base+'agent/ToolContractFingerprint.kt')
add(base+'github/GitHubContextTerms.kt')
add(base+'permissions/ScopedToolGrant.kt')
part(base+'agent/ToolArgumentRepairBudget.kt','DiscoveryArgumentProgress.kt',lambda s:header('agent')+'internal object DiscoveryArgumentProgress {\n'+between(s,'    fun independentReadHandoff(', '    fun stalled(')+'}\n','Exact independent-read handoff classifier')
part(base+'agent/ProgressiveToolCatalog.kt','ProgressiveToolCatalog.kt',lambda s:header('agent')+'internal object ProgressiveToolCatalog {\n'+next(l for l in s.splitlines() if 'const val NAME ' in l)+'\n}\n','Exact catalog tool name')

exec((root/'extra.py').read_text())
compiler=[deps/(n+'.jar') for n in ['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-2.4.20','kotlinx-coroutines-core-jvm-1.11.0','annotations-26.0.2']]
cp=[deps/(n+'.jar') for n in ['kotlin-stdlib-2.4.20','annotations-26.0.2','kotlinx-serialization-json-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','kotlinx-coroutines-core-jvm-1.11.0','kotlinx-coroutines-test-jvm-1.11.0','junit-4.13.2','hamcrest-core-1.3']]
manifest={'revision':'Integrated implementation checkout; exact source_sha256 is authoritative','baseline':baseline,'source_negative_control':source_baseline,'source_sha256':hashes,'whole_sources':whole,'declaration_slices':slices,'environment_ports_sha256':{name:hashlib.sha256(body.encode()).hexdigest() for name,body in ports.items()},'harness_sha256':{name:hashlib.sha256((root/name).read_bytes()).hexdigest() for name in ['build.py','extra.py']},'scope':'Complete changed ToolBatchCheckpoint, DurableTransitionJournal, ResearchTaskStore, ResearchTaskIndex, ToolReplayIndex, ToolExchangeCompactor and ToolReplayPreparation; complete ResearchAttempt, receipt identity guards and source replay classes; exact related declaration slices. JVM AtomicFile port uses real fsync/atomic rename. Heap admission, retry-store deletion, provider failure event formatting and unexercised research corpus/delivery are explicit environment ports. Not full AgentRunner/ResearchSessionStore, Android AtomicFile, actual Robolectric, provider transport or device qualification; integration verifies root-owned retry/heap behavior separately.'}
cmd=['java','-Xmx750m','-cp',':'.join(map(str,compiler)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',':'.join(map(str,cp)),'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
with (out/'compile.log').open('w') as f:r=subprocess.run(cmd,stdout=f,stderr=subprocess.STDOUT)
manifest['compile_exit']=r.returncode
print('compile',r.returncode,flush=True)
if r.returncode==0:
 with (out/'junit.log').open('w') as f:r=subprocess.run(['java','-ea','-Xmx400m','-cp',':'.join(map(str,[out/'tests.jar']+cp)),'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.agent.OriginalToolCallCheckpointTest','dev.chungjungsoo.gptmobile.data.research.ResearchTaskIndexTest','dev.chungjungsoo.gptmobile.data.agent.ToolBatchJournalTest','dev.chungjungsoo.gptmobile.data.agent.DurableTransitionJournalTest','dev.chungjungsoo.gptmobile.data.agent.ToolReplayIndexTest','dev.chungjungsoo.gptmobile.data.agent.ToolReplayPreparationTest','dev.chungjungsoo.gptmobile.data.agent.ToolResultDeliveryProofTest','dev.chungjungsoo.gptmobile.data.agent.ToolExchangeCompactorTest','dev.chungjungsoo.gptmobile.data.agent.ToolReplayEnvelopeBudgetTest','dev.chungjungsoo.gptmobile.data.agent.GitHubSourceDeliveryProgressTest','dev.chungjungsoo.gptmobile.data.agent.GitHubSavedReadProgressTest','dev.chungjungsoo.gptmobile.data.agent.RepositoryGraphReplayTest','dev.chungjungsoo.gptmobile.data.agent.GitHubGraphReadProgressTest','dev.chungjungsoo.gptmobile.data.agent.GitHubReadPrerequisiteProgressTest'],stdout=f,stderr=subprocess.STDOUT)
 manifest['junit_exit']=r.returncode;print((out/'junit.log').read_text(),flush=True)
else:print((out/'compile.log').read_text(),flush=True)
(out/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n')
sys.exit(r.returncode)
