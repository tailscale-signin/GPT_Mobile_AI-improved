from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import sys

args = argparse.ArgumentParser(description="Source-bound scheduler JVM tests with explicit supporting declaration slices; not Android qualification.")
args.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[4])
args.add_argument('--deps', type=Path, required=True)
args.add_argument('--out', type=Path, required=True)
opt = args.parse_args()
repo = opt.repo.resolve()
root = opt.out.resolve()
src = root / 'sources'
src.mkdir(parents=True, exist_ok=True)
for file in src.glob('*.kt'):
    file.unlink()
deps = opt.deps.resolve()
java = 'java'
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports, blobs = {}, [], [], {}, {}

def read(path):
    value = (repo / path).read_bytes()
    hashes[path] = hashlib.sha256(value).hexdigest()
    return value.decode()

exec((Path(__file__).parent / 'conformance-helpers.py').read_text())

for name in ['agent/tool/GitHubPaginationBoundary', 'github/GitHubPullFileInventory',
             'github/GitHubInventoryQuery', 'github/GitHubPullRequestQuery', 'github/GitHubComparisonPage',
             'github/GitHubChecklistScope', 'github/GitHubActionIdentity', 'github/GitHubRepositoryInput',
             'github/GitHubEvidenceProjection', 'github/GitHubEvidenceExcerpts', 'github/GitHubSelfTestPrerequisites',
             'github/GatewayIntegrationIntent', 'agent/CurrentRequestContract', 'research/ResearchIntent',
             'agent/tool/GitHubOperationArguments', 'github/GitHubWorkflowSelector']:
    add(base + name + '.kt')
for name in ['GitHubCommitPaginationRecoveryTest', 'GitHubChecklistScopeTest']:
    add(testbase + 'github/' + name + '.kt')

part(base + 'github/GitHubOperationFamily.kt', 'GitHubOperationFamily.kt',
     lambda s: header('github') + between(s, 'internal fun String.githubOperationFamily', 'internal fun String.isGatewayRepositoryTool'),
     'Exact native operation-family helper.')
part(base + 'github/GitHubTestChecklist.kt', 'GitHubTestChecklist.kt',
     lambda s: header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.*\ninternal object GitHubTestChecklist {\n' +
     block(s, 'fun integration(') + '\n' + line(s, 'private fun trusted(') + '\n' +
     between(s, '    internal fun sameCall(', '    /** Retain the exact issued page chain') +
     between(s, '    fun pendingPages(', '    /** UI resume proof') +
     between(s, '    private fun savedReadRecovery(', '    internal fun remotePageRestart(') +
     line(s, 'private fun call(') + '\n' +
     block(s, 'private fun data(') + '\n' + line(s, 'private fun JsonObject.text(') + '\n}\n',
     'Exact integration, sameCall/comparison identity, cached pendingPages/calculation, saved-read/remote-gap recovery and directly used data helpers. Continuation scheduling outside ChecklistSchedule, whole suite execution and report rendering excluded.')
part(base + 'github/GitHubTaskCoverage.kt', 'GitHubTaskCoverage.kt',
     lambda s: header('github') + 'internal object GitHubTaskCoverage {\n' + between(s, '    private val testing', '    fun rows(') + '\n}\n',
     'Exact task intent predicates.')
part(base + 'github/GitHubChecklistBudget.kt', 'GitHubChecklistBudget.kt',
     lambda s: header('github') + 'internal object GitHubChecklistBudget {\n' + line(s, 'const val FIXTURE_CALLS') + '\n' +
     line(s, 'const val VERIFICATION_RESERVE') + '\n' + between(s, '    fun cleanupReserve(', '    fun afterDeadline(') + '\n}\n',
     'Exact cleanup reserve, acquisitionAllowed, remaining and recorded budget high-water methods.')
part(base + 'github/GitHubSelfTestFixtures.kt', 'GitHubSelfTestFixtures.kt',
     lambda s: header('github') + 'internal object GitHubSelfTestFixtures {\n' +
     between(s, '    private fun root(', '    fun supports(') + between(s, '    private fun eligible(', '    fun complete(') + '\n}\n',
     'Exact fixture lifecycle, read retirement and checkpoint. Tests contain no owned fixtures; content-fixture handlers are explicit throwing ports.')
part(base + 'github/GitHubSelfTestWorkflowJobs.kt', 'GitHubSelfTestWorkflowJobs.kt',
     lambda s: header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.*\ninternal object GitHubSelfTestWorkflowJobs {\n' +
     between(s, '    private const val MAX_DEPENDENCY_PAGES', '    fun select(') +
     between(s, '    fun dependencyPage(', '    private fun executed(') +
     line(s, 'private fun JsonObject.text(') + '\n' +
     'fun select(receipts: List<JsonObject>, commitSha: JsonPrimitive?): Selection = error("Unexercised workflow-job selection; tests only admit github_context")\n}\n',
     'Exact job-dependency admission/observation. Unrelated select body is an explicit throwing port; context-only tools return before it.')
part(base + 'github/GitHubInventoryObservation.kt', 'GitHubInventoryObservation.kt',
     lambda s: header('github') + 'internal object GitHubInventoryObservation {\n' + line(s, 'private val fields =') + '\n' + block(s, 'fun planningRoot(') + '\n}\n',
     'Exact retained observation planningRoot method.')
part(base + 'github/GitHubSelfTestReads.kt', 'GitHubSelfTestReads.kt',
     lambda s: header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.agent.tool.*\ninternal object GitHubSelfTestReads {\n' +
     between(s, '    internal fun valid(', '    /** Reacquire one lost selector') + '\n}\n',
     'Exact schema plus action-specific validation; actual complete recursive validators compiled.')
part(base + 'github/GitHubAuthorizedCatalog.kt', 'GitHubAuthorizedCatalog.kt',
     lambda s: header('github') + 'internal object GitHubAuthorizedCatalog {\n' + line(s, 'const val TOOL') + '\n}\n',
     'Exact catalog tool identity.')
for name in ['GitHubEvidenceBook', 'GitHubRepositoryStateStore']:
    part(base + 'github/' + name + '.kt', name + '.kt',
         lambda s, n=name: header('github') + 'import java.security.MessageDigest\ninternal object ' + n + ' {\n' + line(s, 'fun digest(value: String)') + '\n}\n',
         'Exact digest helper only; persistence service excluded.')
part(base + 'research/ResearchEvidence.kt', 'ResearchHash.kt',
     lambda s: header('research') + 'import java.security.MessageDigest\n' + line(s, 'fun researchHash(') + '\n', 'Exact digest.')
part(base + 'agent/ToolArgumentValidator.kt', 'ToolArgumentValidator.kt',
     lambda s: header('agent') + 'internal object ToolArgumentValidator {\n' + line(s, 'fun errors(arguments:') + '\n' +
     s[s.index('    private fun validate('):s.rfind('\n}')] + '\n}\n', 'Exact validator entry points; recursive validation delegates to complete current CompiledToolContracts/ToolContractValidation source.')
part(base + 'agent/tool/GitHubOperationTool.kt', 'GitHubOperationTool.kt',
     lambda s: header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n' +
     line(s, 'val names = setOf(') + '\n' + line(s, 'fun operationName(name:') + '\n' +
     block(s, 'private fun searchAction(') + '\n' + block(s, 'fun nativeArguments(') + '\n' +
     s[s.index('        fun definition('):s.rfind('\n    }')] + '\n}\n',
     'Exact operation identities, native argument translation, complete definition with every current schema branch. Network executor excluded.')
part(base + 'permissions/GitHubAuthorizationBoundary.kt', 'GitHubAuthorizationBoundary.kt',
     lambda s: header('permissions') + 'internal object GitHubAuthorizationBoundary {\n' +
     between(s, '    fun isReplayableRead(', '    /** A staged draft') + '\n}\n',
     'Exact replayable-read and branch-selection authority classification; administrative connection/preview surfaces excluded.')
part(base + 'github/GitHubWorkspaceClient.kt', 'GitHubWorkspaceClient.kt',
     lambda s: header('github') + 'import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\n' + block(s, 'data class GitHubRepositoryContext(') + '\ninternal object GitHubWorkspaceClient {\n' +
     between(s, '        val readActions =', '        val writeActions =') + line(s, 'fun segment(') + '\n' + block(s, 'fun filePath(') + '\n}\n',
     'Exact repository context DTO, reviewed native read/write catalogs, segment and filePath helpers. Actual HTTP client excluded.')
part(base + 'github/GitHubCollaboration.kt', 'GitHubCollaboration.kt',
     lambda s: header('github') + 'internal object GitHubCollaboration {\n' + between(s, '    val prActions', '    suspend fun') + '\n}\n',
     'Exact reviewed collaboration operation vocabulary.')
for name, needles in {
    'GitHubInspection': ['val actions =', 'val issueSearchQualifier ='],
    'GitHubCopilotTasks': ['val reads =', 'val writes =', 'val actions ='],
    'GitHubRepositoryLifecycle': ['val writes =', 'val actions ='],
    'GitHubBoundedCheckWait': ['const val MAX_SECONDS'],
    'GitHubOwnedFixtures': ['const val PLAN']
}.items():
    part(base + 'github/' + name + '.kt', name + '.kt',
         lambda s, n=name, ns=needles: header('github') + 'internal object ' + n + ' {\n' + '\n'.join(line(s, needle) for needle in ns) +
         ('\nfun creationBody(args: JsonObject): JsonObject = error("Unexercised Copilot mutation")' if n == 'GitHubCopilotTasks' else '') + '\n}\n',
         'Exact operation vocabulary/limit; Copilot mutation validation is a throwing unexercised port.')

contracts = read(base + 'agent/AgentContracts.kt')
toolcall = between(contracts, '    data class ToolCall(', '    data class ToolResult(')
definitions = between(contracts, 'data class AgentToolWorkflowLink(', 'data class AgentToolResult(')
contract_text = header('agent') + 'sealed interface ProviderEvent {\n' + toolcall + '}\n' + definitions
(src / 'AgentContracts.kt').write_text(contract_text)
slices.append({'parent': base + 'agent/AgentContracts.kt', 'compiled_file': 'AgentContracts.kt', 'compiled_sha256': hashlib.sha256(contract_text.encode()).hexdigest(), 'scope': 'Exact ToolCall, AgentToolWorkflowLink, schema projection, tool definition and capability DTOs.'})
part(base + 'agent/AgentContractValidation.kt', 'AgentContractVersion.kt',
     lambda s: header('agent') + between(s, 'data class AgentContractVersion', '/** Shared by direct'), 'Exact tool contract version DTO.')
port('UnusedAnswerPolicy.kt', header('agent') + 'data class CombinedAnswerPolicy(val unused: Unit = Unit) { companion object { fun from(request: String) = CombinedAnswerPolicy() } }\n',
     'Unused answer formatting field for real CurrentRequestContract; intent classification remains actual production.')
port('UnusedInvocation.kt', header('agent') + 'typealias ProviderToolInvocation = Unit\n', 'Unused nullable invocation DTO in ToolCall.')
port('UnexercisedFixtures.kt', header('github') + '''
internal object GitHubContentFixture {
 fun isCreation(creation: JsonObject): Boolean = error("Unexercised content fixture")
 fun checkpoint(creation: JsonObject, receipts: Map<String, JsonObject>): JsonObject = error("Unexercised content fixture")
}
''', 'Throwing content-fixture branch; no fixture creation receipts exist in these tests.')
port('UnexercisedExcerpts.kt', header('diagnostics') + '''
internal fun redactChatDebugData(value: JsonElement): JsonElement = error("Unexercised successful receipt excerpts")
internal object DiagnosticRecordChunks { fun sha256(value: String): String = error("Unexercised source excerpt binding") }
''', 'Throwing excerpt branches; projected receipt is a failure and actual collect rejects before these calls.')



for testfile in src.glob('*Test.kt'): testfile.unlink()
whole[:]=[p for p in whole if 'src/test/' not in p]
for name in ['CompiledToolContract', 'GitHubActionSchema']:
 add(base+'agent/'+name+'.kt')
for name in ['GitHubChecklistSchedule','GitHubReceiptLedger','GitHubSelfTestWorkflowJobs','GitHubObservedWorkflowRuns','GitHubOperationFamily','GitHubTransportRecovery']:
 path=base+'github/'+name+'.kt'
 slices[:]=[item for item in slices if item['parent'] != path]
 add(path)
add(testbase+'github/GitHubChecklistScheduleTest.kt')
part(base+'agent/GitHubCiReadProgress.kt','GitHubCiReadProgress.kt',lambda s:header('agent')+'internal object GitHubCiReadProgress {\n'+line(s,'private val utilityWorkflow =')+'\n'+line(s,'internal fun utility(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n','Exact job utility classifier only.')
part(base+'github/GitHubIntegrationTestMode.kt','GitHubIntegrationTestMode.kt',lambda s: s, 'Whole current mode policy.')

for name in ['GitHubEvidenceProjection.kt','GitHubEvidenceExcerpts.kt']:
 (src/name).unlink(missing_ok=True)
whole[:]=[p for p in whole if Path(p).name not in ['GitHubEvidenceProjection.kt','GitHubEvidenceExcerpts.kt']]
add(base+'context/ToolSchemaDocumentation.kt')
add('core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/TaskCallAllowance.kt')
add(base+'github/GitHubRequestMaterial.kt')
part(base+'github/GitHubTaskContinuity.kt','GitHubTaskContinuity.kt',lambda s:header('github')+'internal object GitHubTaskContinuity {\n'+line(s,'private val workspaceHeader')+'\n'+line(s,'fun request(text: String)')+'\n}\n','Exact accepted request extraction.')
port('UnusedWireEvidence.kt',header('agent')+'typealias ProviderWireEvidence = Unit\n','Unused wire evidence nullable field.')
path=src/'GitHubChecklistBudget.kt';t=path.read_text().replace('internal object GitHubChecklistBudget', 'import dev.chungjungsoo.gptmobile.core.TaskCallAllowance\ninternal object GitHubChecklistBudget');at=t.rfind('}');t=t[:at]+line(read(base+'github/GitHubChecklistBudget.kt'),'private fun JsonObject.number(')+'\n'+t[at:];path.write_text(t)
path=src/'GitHubSelfTestFixtures.kt';t=path.read_text();at=t.rfind('}');t=t[:at]+block(read(base+'github/GitHubSelfTestFixtures.kt'),'fun supports(')+'\n'+t[at:];path.write_text(t)
part(base+'github/GitHubCiFixture.kt','GitHubCiFixture.kt',lambda s:header('github')+'internal object GitHubCiFixture {\n'+'\n'.join(line(s,'const val '+n+' ') for n in ['PATH','DEFINITION_SHA256','DEFINITION_BLOB_SHA'])+'\n'+block(s,'fun planSchema()')+'\n}\n','Complete workflow fixture schema and exact template identities.')
part(base+'github/GitHubPaginationConformance.kt','GitHubPaginationConformance.kt',lambda s:header('github')+'internal object GitHubPaginationConformance {\n'+block(s,'fun collection(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n','Exact collection classification.')
part(base+'github/GitHubComparisonCoverage.kt','GitHubComparisonCoverage.kt',lambda s:header('github')+'internal object GitHubComparisonCoverage {\n'+block(s,'internal fun retainedGapPage(')+'\n'+'\n'.join(line(s,n) for n in ['private fun arguments(','private fun data(','private fun page(','private fun JsonObject.text('])+'\n}\n','Complete native comparison gap proof and exact direct helpers.')
part(base+'github/GitHubSemanticSummary.kt','GitHubSemanticSummary.kt',lambda s:header('github')+'internal object GitHubSemanticSummary {\n'+between(s,'    internal fun data(','    private fun JsonObject.text')+'\n}\n','Exact retained result data extraction.')
path=src/'GitHubChecklistScheduleTest.kt';t=path.read_text()
for name in ['sixPreparedIndependentReadsContinueAfterUnrelatedOperationFailures','completedFacadeReadDoesNotReappearAsAFullToolCandidate']:
 t=t.replace(block(t,'@Test fun '+name+'('),'')
path.write_text(t)
whole[:]=[p for p in whole if p != testbase+'github/GitHubChecklistScheduleTest.kt']
slices.append({'parent':testbase+'github/GitHubChecklistScheduleTest.kt','compiled_file':'GitHubChecklistScheduleTest.kt','scope':'23 complete actual test methods; excludes sixPreparedIndependentReadsContinueAfterUnrelatedOperationFailures and completedFacadeReadDoesNotReappearAsAFullToolCandidate, which depend on full SelfTestReads.available; both remain unchanged in repository for full Android CI.'})

compiler=[deps/(n+'.jar') for n in ['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-2.4.20','kotlinx-coroutines-core-jvm-1.11.0','annotations-26.0.2']]
cp=[deps/(n+'.jar') for n in ['kotlin-stdlib-2.4.20','annotations-26.0.2','kotlinx-serialization-json-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','kotlinx-coroutines-core-jvm-1.11.0','junit-4.13.2','hamcrest-core-1.3']]
cmd=['java','-Xmx650m','-cp',':'.join(map(str,compiler)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',':'.join(map(str,cp)),'-d',str(root/'tests.jar')]+list(map(str,src.glob('*.kt')))
result=subprocess.run(cmd,capture_output=True,text=True);(root/'compile.log').write_text(result.stdout+result.stderr)
print('compile',result.returncode,flush=True)
slices=[{**item,'compiled_sha256':hashlib.sha256((src/item['compiled_file']).read_bytes()).hexdigest()} for item in slices]
manifest={'whole_sources':whole,'declaration_slices':slices,'ports':ports,'source_sha256':hashes,'compile_exit':result.returncode,'scope':'Actual complete ChecklistSchedule, ReceiptLedger, workflow job selection, immutable operation definitions, validation engine; exact receipt/pending-page/scope/fixture/query helper declaration slices. Content fixture mutation and storage transport are throwing unused ports; nullable wire DTO fields are unused type aliases. No Android, live GitHub, full session or full EvidenceBook qualification.'}
if result.returncode:print(result.stdout+result.stderr)
else:
 names=['dev.chungjungsoo.gptmobile.data.github.GitHubChecklistScheduleTest']
 result=subprocess.run(['java','-ea','-Xmx400m','-cp',':'.join(map(str,[root/'tests.jar']+cp)),'org.junit.runner.JUnitCore']+names,capture_output=True,text=True)
 (root/'junit.log').write_text(result.stdout+result.stderr);print(result.stdout+result.stderr);manifest['junit_exit']=result.returncode;manifest['classes']=names
manifest['worktree_head']=subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo,text=True).strip()
manifest['compiler_command']=cmd
manifest['recipe_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in [Path(__file__),Path(__file__).parent/'conformance-helpers.py']}
manifest['toolchain_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in set(compiler+cp)}
manifest['compiled_source_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in src.glob('*.kt')}
used=set(whole)|{entry['parent'] for entry in slices}
manifest['source_sha256']={p:h for p,h in hashes.items() if p in used}
manifest['source_changed_after_snapshot']=[p for p,h in hashes.items() if hashlib.sha256((repo/p).read_bytes()).hexdigest()!=h]
(root/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');sys.exit(result.returncode)
