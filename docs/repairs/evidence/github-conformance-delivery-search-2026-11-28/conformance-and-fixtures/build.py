from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import sys

args = argparse.ArgumentParser()
args.add_argument('--out', default='wide-baseline')
args.add_argument('--repo', default='/workspace/scratch/5372616b90f6/implementation')
args.add_argument('--revision')
args.add_argument('--acceptance-probes', action='store_true')
args.add_argument('--mutation', choices=['full-to-sample', 'ignore-sample'])
opt = args.parse_args()
repo = Path(opt.repo)
root = Path(__file__).parent / opt.out
src = root / 'sources'
src.mkdir(parents=True, exist_ok=True)
for file in src.glob('*.kt'):
    file.unlink()
deps = Path('/workspace/scratch/a172372ea80c/validation/deps')
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports, blobs = {}, [], [], {}, {}

def read(path):
    source_repo = Path('/workspace/scratch/9c78770f08b5/implementation') if opt.acceptance_probes and path.endswith('/GitHubIntegrationAcceptanceTest.kt') and not opt.revision else repo
    value = subprocess.check_output(['git','show',opt.revision + ':' + path],cwd=repo) if opt.revision else (source_repo / path).read_bytes()
    hashes[path] = hashlib.sha256(value).hexdigest()
    blobs[path] = subprocess.check_output(['git','hash-object','--stdin'],input=value).decode().strip()
    return value.decode()

exec((Path(__file__).parent / 'helpers.py').read_text())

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
     between(s, '    private fun savedReadRecovery(', '    /** Unknown graph writes') +
     line(s, 'private fun call(') + '\n' + block(s, 'fun paginationResume(') + '\n' +
     block(s, 'private fun data(') + '\n' + line(s, 'private fun JsonObject.text(') + '\n}\n',
     'Exact integration, sameCall/comparison identity, pendingPages, saved/gap recovery, remote samples, priority, continuation, paginationResume and complete directly used helper declarations. Unrelated suite execution/report rendering excluded.')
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
     s[s.index('    private fun discriminatorScore('):s.rfind('\n}')] + '\n}\n', 'Exact errors and complete recursive validate.')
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
     'Exact repository context DTO and reviewed native read-action catalog. Actual HTTP client excluded.')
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


# Extend the same source-bound harness to the four complete requested classes.
for name in ['github/GitHubTestChecklist', 'github/GitHubChecklistBudget', 'github/GitHubSelfTestFixtures',
             'github/GitHubSelfTestWorkflowJobs', 'github/GitHubSelfTestReads', 'github/GitHubInventoryObservation',
             'github/GitHubIntegrationReport', 'github/GitHubIntegrationAcceptance', 'github/GitHubWorkflowPreset',
             'github/GitHubIntegrationRunContext', 'github/GitHubRuntimeIdentity', 'github/GitHubEvidenceOrigin']:
    path = base + name + '.kt'
    slices[:] = [item for item in slices if item['parent'] != path]
    add(path)
for name in ['GitHubMergedBranchAuditTest', 'GitHubChecklistPaginationTest', 'GitHubIntegrationStopReasonTest']:
    add(testbase + 'github/' + name + '.kt')


for name in ['github/GitHubClaimBatches', 'github/GitHubAcceptanceWork', 'github/GitHubAuthorizedCatalog',
             'github/GitHubCriterionBlocker', 'github/GitHubPendingApproval', 'github/GitHubPolicyReadRecovery',
             'github/GitHubSelfTestGraph', 'github/GitHubFailurePolicy', 'github/GitHubChecklistSchedule',
             'github/GitHubOperationOutcome', 'github/GitHubAcceptanceLedger', 'github/GitHubObservedWorkflowRuns',
             'github/GitHubSelfTestPullReads', 'github/GitHubQualificationSummary', 'github/GitHubExecutionLimits',
             'github/GitHubFixtureRepositoryPolicy', 'agent/GitHubCiReadProgress', 'github/GitHubTransportRecovery',
             'github/GitHubVerificationRecovery', 'github/GitHubIntegrationPreparation', 'github/GitHubCapabilityConformance',
             'github/GitHubWorkflowJobEvidence', 'github/RepositorySourcePriority', 'agent/ToolFailureMetadata',
             'github/GitHubRequestCompletion', 'github/GitHubReviewComparison', 'github/GitHubOperationFamily']:
    path = base + name + '.kt'
    if not (repo / path).exists():
        print('missing whole source file', path)
        continue
    slices[:] = [item for item in slices if item['parent'] != path]
    if path not in whole: add(path)
port('HostBuildConfig.kt', 'package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val APPLICATION_ID="host.test.unqualified"; const val VERSION_NAME="HOST_TEST"; const val VERSION_CODE=0; const val BUILD_TYPE="host"; const val APP_COMMIT="" }\n', 'Explicit unqualified host build metadata; no running Android artifact qualification.')
port('HostAndroidBuild.kt', 'package android.os\nobject Build { const val MANUFACTURER="HOST_TEST"; const val MODEL="HOST_TEST"; const val DEVICE="HOST_TEST"; object VERSION { const val SDK_INT=0 } }\n', 'Explicit unqualified host device metadata; no physical device qualification.')


# Reduce unrelated service surfaces to exact needed declarations and explicit guarded ports.
def replace_part(path, name, transform, scope):
    whole[:] = [value for value in whole if value != path]
    slices[:] = [value for value in slices if value['parent'] != path]
    part(path, name, transform, scope)
replace_part(base + 'agent/ToolFailureMetadata.kt', 'ToolFailureMetadata.kt',
    lambda s: header('agent')+'internal object ToolFailureMetadata {\n'+line(s,'val authorityInvalidationCodes =')+'\n}\n', 'Exact authority invalidation vocabulary; exception adapter excluded.')
replace_part(base + 'github/RepositorySourcePriority.kt', 'RepositorySourcePriority.kt',
    lambda s: header('github')+'internal object RepositorySourcePriority {\n'+line(s,'const val BOUNDED_SAMPLE =')+'\n'+line(s,'const val SAMPLE_FILES =')+'\n}\n', 'Exact source-sample constants; Android index ordering excluded.')
replace_part(base + 'github/GitHubRequestCompletion.kt', 'GitHubRequestCompletion.kt',
    lambda s: s[:s.index('    private fun latestAttempts(')]+'\n}\n', 'Exact complete request intent/requirement projection; unrelated executed acceptance evaluation excluded.')
replace_part(base + 'github/GitHubReviewComparison.kt', 'GitHubReviewComparison.kt',
    lambda s: header('github')+'import dev.chungjungsoo.gptmobile.data.agent.*\ninternal object GitHubReviewComparison {\n'+
    between(s,'    private val sha =','    private val resolutionFailureCodes')+
    between(s,'    const val CORE_INSTRUCTION','    data class Plan(')+
    line(s,'data class Plan(')+'\n'+block(s,'private fun request(')+'\n'+block(s,'fun matches(')+'\n'+
    between(s,'    fun requiresComparison(', '    /** Report the retained prerequisite')+
    'fun plan(task: String, tools: List<AgentToolDefinition>, receipts: Map<String,JsonObject>): Plan? { check(!matches(task)) { "Unexercised comparison plan" }; return null }\n'+
    'fun incompleteReason(task:String,receipts:Map<String,JsonObject>): String? { check(!matches(task)) { "Unexercised comparison completion" }; return null }\n'+
    line(s,'private fun JsonObject.text(')+'\n}\n',
    'Exact comparison intent predicates; plan/completion are guarded ports that throw for every matching comparison task, which these cases do not supply.')
# Exact supporting declaration extraction; all recipe dependencies are local.
part(base + 'github/GitHubTaskContinuity.kt', 'GitHubTaskContinuity.kt',
     lambda s: header('github') + 'internal object GitHubTaskContinuity {\n' + line(s, 'private val workspaceHeader') + '\n' +
     line(s, 'fun request(text: String)') + '\n}\n', 'Exact workspace-header removal, preserving accepted request bytes.')
part(base + 'github/GitHubIssueRemediation.kt', 'GitHubIssueRemediation.kt',
     lambda s: header('github') + between(s, 'internal object GitHubIssueRemediation {', '    /** Consume the whole obligation') +
     between(s, '    fun requirement(group:', '    fun obligationAssessment(') +
     line(s, 'private fun number(') + '\n' + line(s, 'private fun JsonObject.text(') + '\n}\n',
     'Exact bulk-issue request detection, Context DTO and derived requirements; remote issue acceptance excluded.')
part(base + 'github/GitHubStatusRequest.kt', 'GitHubStatusRequest.kt',
     lambda s: header('github') + 'internal object GitHubStatusRequest {\n' + between(s, '    fun health(', '    const val INSTRUCTION') + '\n}\n',
     'Exact status intent, required answer items and greeting predicates; live repository reads excluded.')
def lookup(s):
    value = s[:s.index('/** An ordinary chat')]
    value = value.replace('import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n', '')
    for method in ['fun matchesTool(', 'fun matchesOfficialRead(']:
        value = value.replace(block(value, method), '')
    return value
part(base + 'github/GitHubLookupRoute.kt', 'GitHubLookupRoute.kt', lookup,
     'Exact route enum and request parser; remote tool admission and explicit cross-repository transport excluded.')
for name in ['GitHubRequestMaterial','GitHubAcceptanceContract','GitHubRepositoryReadiness','GitHubReadRetry']:
    add(base+'github/'+name+'.kt')
add(base+'agent/GitHubActionSchema.kt')
# Context-only branch tests use the real creation recognizer and available schema test, not mutation execution.
replace_part(base+'github/GitHubRepositoryLifecycle.kt','GitHubRepositoryLifecycle.kt',
    lambda s: header('github')+'import java.util.Locale\ninternal object GitHubRepositoryLifecycle {\n'+
    line(s,'val writes =')+'\n'+line(s,'val actions =')+'\n'+block(s,'fun intent(')+'\n}\n', 'Exact lifecycle intent and vocabulary; transport excluded.')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',lambda s: header('agent')+
    'sealed interface ProviderEvent {\n'+between(s,'    data class ToolCall(','    data class ToolResult(')+'}\n'+
    between(s,'data class AgentToolWorkflowLink(','/** Managed content reference')+
    between(s,'data class AgentToolMedia(','enum class AgentRunStatus')+
    between(s,'data class AgentToolExchange(','interface AgentProviderSession'), 'Exact tool DTOs and exchange declarations; provider lifecycle excluded.')
port('UnusedToolFields.kt',header('agent')+'\n'.join('typealias '+n+' = Unit' for n in ['ToolPayloadMetrics','ToolRepeatAdmissionEvidence','ToolInventoryPaginationEvidence','GitHubSearchValidationEvidence'])+'\n', 'Unused nullable tool telemetry fields.')
port('UnusedProvenance.kt',header('permissions')+'typealias PersonalDataProvenance = Unit\n','Unused nullable tool provenance.')

exec((Path(__file__).parent / 'wide-support.py').read_text())



for name in ['GitHubIntegrationPreflight','GitHubIntegrationTestMode','GitHubConformanceSummary','GitHubReadOnlyAcceptance','GitHubFixtureApproval','GitHubReadDependencyEvidence','GitHubCollaborationFixture','GitHubCiFixture','GitHubWorkflowDispatch','GitHubFixtureCleanupScope','GitHubChecklistProgressEvidence','GitHubPaginationConformance','GitHubAcceptanceContract','GitHubRequestMaterial','GitHubFixtureTestMode']:
    path=base+'github/'+name+'.kt'
    slices[:] = [v for v in slices if v['parent'] != path]
    add(path)
for name in ['GitHubBoundedConformanceTest','GitHubIntegrationPreflightTest','GitHubFixtureTestModeTest','GitHubReadOnlyAcceptanceTest','GitHubReadDependencyEvidenceTest','GitHubChecklistProgressEvidenceTest','GitHubFixtureCleanupScopeTest','GitHubProofAllocationTest']:
    add(testbase+'github/'+name+'.kt')


replace_part(base+'github/GitHubFixtureApproval.kt','GitHubFixtureApproval.kt',
    lambda s: header('github')+'internal object GitHubFixtureApproval {\n'+between(s,'    fun canonical(', '    suspend fun resolve(')+(between(s,'    fun retainedPlanMatches(', '    fun approved(') if '    fun retainedPlanMatches(' in s else '')+block(s,'fun approved(')+'\n'+block(s,'fun render(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n', 'Exact consent canonicalization, validation, retained-plan matching/preservation, approved-plan predicate and rendering; durable user decision queue adapter excluded.')
if (repo/(base+'github/GitHubFixturePatchConsent.kt')).exists():
    part(base+'github/GitHubFixturePatchConsent.kt','GitHubFixturePatchConsent.kt',
         lambda s: header('github')+'internal object GitHubFixturePatchConsent {\n'+between(s,'    const val POLICY', '    data class Authority(')+'\n}\n',
         'Exact native fixture-consent policy/source constants, source set and pending-publication message. The real PendingApproval and FixtureApproval logic consumes these values; native grant capture/recovery is outside this conformance harness and has a separate behavioral suite.')
replace_part(base+'github/GitHubOwnedFixtures.kt','GitHubOwnedFixtures.kt',
    lambda s: header('github')+'internal object GitHubOwnedFixtures {\n'+line(s,'const val PLAN')+'\n'+s[s.index('        fun path('):s.index('        fun content(')]+'\n'+s[s.index('        fun content('):s.index('        fun ',s.index('        fun content(')+1)]+'\n}\n', 'Exact owned fixture names and content; persistence adapter excluded.')


replace_part(base+'github/GitHubCommitReconciliation.kt','GitHubCommitReconciliation.kt',lambda s: header('github')+'import java.security.MessageDigest\ninternal object GitHubCommitReconciliation {\n'+block(s,'fun blobSha(')+'\n}\n','Exact immutable Git blob digest used by fixture definition validation; publication reconciliation excluded.')


reliability = ['diagnosticReadsUseTheRemainingAllowanceWhileConcreteProofStillReservesCalls','proofReservationScalesWithUnverifiedCriteriaInsideTheAcceptedCeiling','restoredBudgetCannotRaiseAnAcceptedCeilingOrInventSpentCalls']
part(testbase+'github/GitHubChecklistReliabilityTest.kt','GitHubChecklistBudgetReliabilitySliceTest.kt',
    lambda s: header('github')+'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\nimport org.junit.Assert.*\nimport org.junit.Test\n'+between(s,'class GitHubChecklistReliabilityTest {','    @Test fun ').replace('class GitHubChecklistReliabilityTest {','class GitHubChecklistBudgetReliabilitySliceTest {')+'\n'.join(block(s,'@Test fun '+name+'(') for name in reliability)+'\n}\n',
    'Exact shared fixtures and three named diagnostic/reserve/retained-ceiling methods; persistent EvidenceBook round trips and evidence policy methods are not executed in this host suite.')

if opt.acceptance_probes:
    part(testbase+'github/GitHubIntegrationAcceptanceTest.kt','GitHubIntegrationAcceptanceScopeSliceTest.kt',
         lambda s: header('github')+'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\nimport org.junit.Assert.*\nimport org.junit.Test\n'+
         between(s,'class GitHubIntegrationAcceptanceTest {','    @Test fun fourExplicitCriteriaEarnIndependentEvidenceCredits(').replace('class GitHubIntegrationAcceptanceTest {','class GitHubIntegrationAcceptanceScopeSliceTest {')+
         block(s,'@Test fun optionalInventoryDoesNotMaskMissingCapabilitiesOrIndependentAcceptance(')+'\n'+
         block(s,'@Test fun explicitlyRequestedInventoryRemainsAnAcceptanceBlocker(')+'\n}\n',
         'Exact complete shared fixture/helper declarations and only the two named full-versus-sampled acceptance methods. Candidate test source is root integration checkout; unrelated methods excluded.')


saved_methods = ['legacyConflictingSelectorReceiptHasOneExactCorrectionAcrossResume', 'missingSelectedToolOrExhaustedBudgetCannotRunTheCorrection', 'rejectedArgumentsCannotWidenCursorToolRepositoryOrMutationAuthority', 'savedPageCorrectionRequiresLiveSelectedRepositoryContext']
def saved_slice(s):
    methods=[name for name in saved_methods if '@Test fun '+name+'(' in s]
    return header('github')+'import dev.chungjungsoo.gptmobile.data.agent.*\nimport org.junit.Assert.*\nimport org.junit.Test\n'+between(s,'class GitHubSavedPageRepairTest {','    @Test fun ').replace('class GitHubSavedPageRepairTest {','class RootSavedPageContextSliceTest {')+'\n'.join(block(s,'@Test fun '+name+'(') for name in methods)+'\n'+s[s.index('    private fun assertNoRepair('):]
part(testbase+'github/GitHubSavedPageRepairTest.kt','RootSavedPageContextSliceTest.kt',saved_slice,'Exact current fields, tail helpers and named planner-boundary methods only. Actual local saved-view body, filesystem persistence and transport methods remain hosted and are not executed here.')
incident_methods=['restoredChecklistResumesFirstMissingOperationWithoutReplayingSuccess','savedFragmentsFinishBeforeRemoteInventoryAndNeverDispatchMutationRecipes','pendingRunWatchIsPinnedAndIssuedOnlyOnce','cachedStatusCannotSupplyTheLiveSelectedRevision']
def incident_slice(s):
    methods=[name for name in incident_methods if '@Test fun '+name+'(' in s]
    return header('github')+'import dev.chungjungsoo.gptmobile.data.agent.*\nimport org.junit.Assert.*\nimport org.junit.Test\n'+between(s,'class GitHubIncidentRegressionTest {','    @Test fun ').replace('class GitHubIncidentRegressionTest {','class RootIncidentContextSliceTest {')+'\n'.join(block(s,'@Test fun '+name+'(') for name in methods)+'\n}\n'
part(testbase+'github/GitHubIncidentRegressionTest.kt','RootIncidentContextSliceTest.kt',incident_slice,'Exact current fixture fields/helpers and three complete planner methods plus new status-negative control if present. Unrelated provider/transport/claim tests excluded.')

if opt.mutation:
    path = src / 'GitHubChecklistScope.kt'
    text = path.read_text()
    target = 'fun exhaustive(task: String): Boolean {'
    replacement = target + ('\n        if (task == "Test all GitHub tools") return false' if opt.mutation == 'full-to-sample' else '\n        if ("smoke test" in task || "pagination=sample" in task || "sampled pagination" in task) return true')
    assert text.count(target) == 1
    path.write_text(text.replace(target, replacement))

compiler = [deps / (n + '.jar') for n in ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-script-runtime-2.4.20', 'kotlin-reflect-1.6.10', 'kotlinx-coroutines-core-jvm-1.11.0', 'annotations-13.0']]
cp = [deps / (n + '.jar') for n in ['kotlinx-coroutines-core-jvm-1.11.0', 'kotlin-stdlib-2.4.20', 'annotations-13.0', 'kotlinx-serialization-json-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0', 'junit-4.13.2', 'hamcrest-core-1.3']]
cmd = [java, '-Xmx750m', '-cp', ':'.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', ':'.join(map(str, cp)), '-d', str(root / 'tests.jar')] + list(map(str, sorted(src.glob('*.kt'))))
result = subprocess.run(cmd, capture_output=True, text=True)
(root / 'compile.log').write_text((result.stdout + result.stderr).rstrip() + '\n')
whole = sorted(set(whole))
slices = list({v['compiled_file']: {**v, 'compiled_sha256': hashlib.sha256((src/v['compiled_file']).read_bytes()).hexdigest()} for v in slices if v['parent'] not in whole}.values())
manifest = {'intake_sha': '4d02054521e2d6cd358d3f20a5851078e704f495', 'source_sha256': hashes, 'whole_sources_and_tests': whole, 'declaration_slices': slices, 'ports': ports, 'compile_exit': result.returncode, 'mutation': opt.mutation,
            'source_git_blobs': blobs, 'immutable_input_revision':opt.revision, 'candidate_source_root':str(repo), 'acceptance_probe_source_root':'/workspace/scratch/9c78770f08b5/implementation' if opt.acceptance_probes and not opt.revision else None,
            'compiled_source_sha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(src.glob('*.kt'))},
            'recipe_sha256': {n: hashlib.sha256((Path(__file__).parent/n).read_bytes()).hexdigest() for n in ['build.py','wide-support.py','helpers.py']},
            'toolchain_artifact_sha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(set(compiler+cp))},
            'compiler_command':cmd,
            'scope': 'Bounded conformance, scope/modes, read-only acceptance, preflight, dependency/progress and proof-allocation tests run against whole actual checklist, report, integration acceptance, run-context, budget, typed read planners and dependency implementations. Named SavedPageRepair, IncidentRegression and checklist-budget test method slices are explicit. Fixture transport/store services and native decisions have declared ports; no full Android, HTTP, provider, full AgentRunner or whole saved-view test qualification.'}
print('compile', result.returncode, flush=True)
if result.returncode:
    print((root / 'compile.log').read_text(), flush=True)
else:
    classes = ['dev.chungjungsoo.gptmobile.data.github.' + n for n in ['RootSavedPageContextSliceTest','RootIncidentContextSliceTest','GitHubBoundedConformanceTest','GitHubIntegrationPreflightTest','GitHubFixtureTestModeTest','GitHubReadOnlyAcceptanceTest','GitHubReadDependencyEvidenceTest','GitHubChecklistProgressEvidenceTest','GitHubFixtureCleanupScopeTest','GitHubProofAllocationTest','GitHubChecklistBudgetReliabilitySliceTest','GitHubChecklistScopeTest','GitHubChecklistPaginationTest']]
    if opt.acceptance_probes: classes.append('dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationAcceptanceScopeSliceTest')
    result = subprocess.run([java, '-ea', '-Xmx400m', '-cp', ':'.join(map(str, [root / 'tests.jar'] + cp)), 'org.junit.runner.JUnitCore', *classes], capture_output=True, text=True)
    (root / 'junit.log').write_text((result.stdout + result.stderr).rstrip() + '\n')
    manifest['test_classes'] = classes
    manifest['junit_exit'] = result.returncode
    print((root / 'junit.log').read_text(), flush=True)
(root / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
sys.exit(result.returncode)
