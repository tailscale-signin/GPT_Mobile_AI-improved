from pathlib import Path
import hashlib, json, re, subprocess, sys

import argparse
parser=argparse.ArgumentParser(); parser.add_argument('--repo',type=Path,required=True); parser.add_argument('--deps',type=Path,required=True); parser.add_argument('--out',type=Path,required=True); parser.add_argument('--mutation',choices=['execution-selector','missing-proof','top-level-proof-only']); parser.add_argument('--budget',action='store_true'); parser.add_argument('--legacy',action='store_true'); parser.add_argument('--revision'); parser.add_argument('--overlay-tests',action='store_true'); args=parser.parse_args()
repo=args.repo
args.out.mkdir(parents=True,exist_ok=True)
here = args.out
src = here / 'planner-sources'
src.mkdir(exist_ok=True)
for old in src.glob('*.kt'): old.unlink()
tools = args.deps
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}
def read(path):
    value = subprocess.check_output(['git','show',args.revision+':'+path],cwd=repo,text=True) if args.revision and not(args.overlay_tests and path.startswith('app/src/test/')) else (repo / path).read_text()
    hashes[path] = hashlib.sha256(value.encode()).hexdigest()
    return value
exec(read('docs/repairs/evidence/github-conformance-delivery-search-2026-11-28/conformance-and-fixtures/helpers.py'))

# Keep only the final writer for each compiled file, since later whole owners
# intentionally replace the historical extraction harness's narrow ports.
effective = {}
def add(path):
    name = Path(path).name
    (src / name).write_text(read(path))
    effective[name] = {'kind': 'whole', 'parent': path}
def part(path, name, transform, scope):
    code = transform(read(path))
    (src / name).write_text(code)
    effective[name] = {'kind': 'slice', 'parent': path, 'compiled_file': name,
                       'compiled_sha256': hashlib.sha256(code.encode()).hexdigest(), 'scope': scope}
def port(name, code, scope):
    (src / name).write_text(code)
    effective[name] = {'kind': 'port', 'scope': scope}

for name in ['github/GitHubTransportRecovery', 'github/GitHubActionIdentity', 'github/GitHubRepositoryInput', 'github/GitHubOperationOutcome', 'github/GitHubEvidenceOrigin']:
    add(base + name + '.kt')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',
     lambda s: header('agent')+'sealed interface ProviderEvent {\n'+between(s,'    data class ToolCall(', '    data class ToolResult(')+'}\n'+between(s,'data class AgentToolWorkflowLink(', 'data class AgentToolResult('), 'Exact call and tool-definition DTOs.')
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',
     lambda s: header('agent')+between(s,'data class AgentContractVersion','/** Shared by direct'), 'Exact contract version DTO.')
part(base+'agent/ToolArgumentValidator.kt','ToolArgumentValidator.kt',
     lambda s: header('agent')+'internal object ToolArgumentValidator {\n'+line(s,'fun errors(arguments:')+'\n'+s[s.index('    private fun validate('):s.rfind('\n}')]+'\n}\n', 'Exact schema validator used by wake admission.')
part(base+'github/GitHubInventoryObservation.kt','GitHubInventoryObservation.kt',
     lambda s: header('github')+'internal object GitHubInventoryObservation {\n'+line(s,'private val fields =')+'\n'+block(s,'fun planningRoot(')+'\n}\n', 'Exact planning root projection.')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',
     lambda s: header('github')+between(s,'internal fun String.githubOperationFamily','internal fun String.isGatewayRepositoryTool'), 'Exact operation family.')
part(base+'github/GitHubEvidenceBook.kt','GitHubEvidenceBook.kt',
     lambda s: header('github')+'import java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n'+line(s,'fun digest(value: String)')+'\n}\n', 'Exact SHA helper; no storage emulation.')
part(base+'github/GitHubAuthorizedCatalog.kt','GitHubAuthorizedCatalog.kt',
     lambda s: header('github')+'internal object GitHubAuthorizedCatalog {\n'+line(s,'const val TOOL')+'\n}\n', 'Exact catalog constant.')
part(base+'agent/tool/GitHubOperationTool.kt','GitHubOperationTool.kt',
     lambda s: header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n'+line(s,'val names = setOf(')+'\n'+line(s,'fun operationName(name:')+'\n'+block(s,'private fun searchAction(')+'\n'+block(s,'fun nativeArguments(')+'\n}\n', 'Exact tool/action translation; HTTP and broad catalog not invoked.')
part(base+'permissions/GitHubAuthorizationBoundary.kt','GitHubAuthorizationBoundary.kt',
     lambda s: header('permissions')+'internal object GitHubAuthorizationBoundary {\n'+between(s,'    fun isReplayableRead(','    /** A staged draft')+'\n}\n', 'Exact safe read and branch selection classification.')
part(base+'github/GitHubWorkspaceClient.kt','GitHubWorkspaceClient.kt',
     lambda s: header('github')+block(s,'data class GitHubRepositoryContext(')+'\ninternal object GitHubWorkspaceClient {\n'+between(s,'        val readActions =','        val writeActions =')+'}\n', 'Exact context DTO and native read vocabulary.')
part(base+'github/GitHubCollaboration.kt','GitHubCollaboration.kt',
     lambda s: header('github')+'internal object GitHubCollaboration {\n'+between(s,'    val prActions','    suspend fun')+'\n}\n', 'Exact collaboration action sets.')
part(base+'github/GitHubBoundedCheckWait.kt','GitHubBoundedCheckWait.kt',
     lambda s: header('github')+'internal object GitHubBoundedCheckWait {\n'+line(s,'const val MAX_SECONDS')+'\n}\n', 'Exact bounded wait maximum.')
part(base+'github/GitHubSemanticSummary.kt','GitHubSemanticSummary.kt',
     lambda s: header('github')+'internal object GitHubSemanticSummary {\n'+between(s,'    internal fun data(', '    private fun JsonObject.text(')+'\n}\n', 'Exact response envelope unwrapping.')
part(base+'github/GitHubPendingApproval.kt','GitHubPendingApproval.kt',
     lambda s: header('github')+'internal object GitHubPendingApproval {\n'+block(s,'fun taskId(')+'\n'+block(s,'fun isRejectedResolution(')+'\n'+line(s,'private fun root(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n', 'Exact pending/rejected predicates used by receipt state.')
part(base+'github/GitHubExecutionLedger.kt','GitHubExecutionLedger.kt',
     lambda s: header('github')+'import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope\nimport dev.chungjungsoo.gptmobile.data.agent.ToolReconciliationEvidence\nimport dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\ninternal object GitHubExecutionLedger {\n'+between(s,'    enum class ReceiptState','    fun observationKind(')+'\n'+s[s.index('    fun reconciledReceiptIds('):], 'Exact receipt-state and full native/graph reconciliation paths; reporting excluded.')
part(base+'agent/ToolResultEnvelope.kt','ToolResultEnvelope.kt',
     lambda s: header('agent')+'internal object ToolResultEnvelope {\n'+line(s,'val unknownOutcomeCodes =')+'\n}\n', 'Exact uncertainty vocabulary.')
part(base+'agent/GitHubCiReadProgress.kt','GitHubCiReadProgress.kt',
     lambda s: header('agent')+'internal object GitHubCiReadProgress {\n'+line(s,'private val utilityWorkflow =')+'\n'+line(s,'internal fun utility(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n', 'Exact utility workflow ordering predicate.')
part(base+'github/GitHubInventoryQuery.kt','GitHubInventoryQuery.kt',
     lambda s: header('github')+'import java.util.Locale\ninternal object GitHubInventoryQuery {\n'+between(s,'    private val fullSha', '    /** These endpoints')+'\n}\n','Exact commit SHA normalization.')
for name, needles in {'GitHubInspection':['val actions =', 'val issueSearchQualifier ='], 'GitHubCopilotTasks':['val reads ='], 'GitHubRepositoryLifecycle':['val writes =','val actions =']}.items():
    part(base+'github/'+name+'.kt',name+'.kt',lambda s,n=name,ns=needles:header('github')+'internal object '+n+' {\n'+'\n'.join(line(s,needle) for needle in ns)+'\n}\n','Exact native action vocabularies.')
port('UnexercisedPorts.kt', header('agent')+'''typealias ProviderToolInvocation = Unit
typealias ProviderWireEvidence = Unit
internal object ToolReconciliationEvidence {
 fun retained(code:String?, details:JsonObject?):JsonObject? = error("Unexercised duplicate reconciliation")
 fun matchesOriginal(observation:JsonObject, callId:String, name:String, arguments:JsonObject):Boolean = error("Unexercised duplicate reconciliation")
}
''', 'Opaque unused invocation DTOs and throwing duplicate-reconciliation port; no selected tests enter those paths.')
port('IssueReportContext.kt',header('diagnostics')+'''internal object IssueReportContext { fun identifierHash(namespace:String, value:String?):String? = error("Unexercised reconciliation diagnostic hash") }
''','Throwing diagnostic hashing port; native/graph reconciliation without duplicate aliases is actual.')
port('Compose.kt','''package androidx.compose.runtime
class ProvidableCompositionLocal<T>(val value:T)
fun <T> staticCompositionLocalOf(defaultFactory:()->T) = ProvidableCompositionLocal(defaultFactory())
''','CompositionLocal allocation port only; all presentation logic actual.')


for name in ['github/GitHubReviewComparison','github/GitHubReviewInventory','github/GitHubInteractionComparison','github/GitHubReviewSourceQueue','github/GitHubComparisonCoverage','github/GitHubComparisonPage','github/GitHubReviewDependencyImpact','github/GitHubPullFileInventory','github/GitHubReadValidation','github/GitHubRequestMaterial','github/GitHubCapabilityRequest','agent/GitHubActionSchema','context/ToolSchemaDocumentation']:
    add(base + name + '.kt')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',
     lambda s: header('agent')+'sealed interface ProviderEvent {\n'+between(s,'    data class ToolCall(', '    data class ToolResult(')+line(s,'data class Failed(')+'\n}\n'+between(s,'data class AgentToolWorkflowLink(', 'data class AgentToolResult('), 'Exact calls/failures and tool-definition DTOs; invocation diagnostics and provider limits opaque.')
part(base+'agent/tool/GitHubOperationTool.kt','GitHubOperationTool.kt',
     lambda s: header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\nimport dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\nimport dev.chungjungsoo.gptmobile.data.agent.AgentToolWorkflowLink\ninternal object GitHubOperationTool {\n'+line(s,'val names = setOf(')+'\n'+line(s,'fun operationName(name:')+'\n'+block(s,'private fun searchAction(')+'\n'+block(s,'fun nativeArguments(')+'\n'+block(s,'fun definition(')+'\n}\n','Exact operation translation and full schema factory.')
part(base+'agent/tool/GitHubOperationArguments.kt','GitHubOperationArguments.kt',lambda s:header('agent.tool')+'internal object GitHubOperationArguments {\n'+between(s,'    fun exclusiveSavedViewAlternatives(', '    enum class ReadRule')+'\n}\n','Exact schema alternatives.')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',lambda s:s,'Whole family and same-connection schema selectors.')
part(base+'github/GitHubTaskContinuity.kt','GitHubTaskContinuity.kt',lambda s:header('github')+'internal object GitHubTaskContinuity {\n'+'\n'.join(line(s,n) for n in ['private val workspaceHeader','fun request(text:','fun offlineEvidence(text:'])+'\n}\n','Exact request header and offline predicates.')
part(base+'github/GitHubRequestCompletion.kt','GitHubRequestCompletion.kt',lambda s:header('github')+'internal object GitHubRequestCompletion {\n'+between(s,'    private val question', '    /** Shared routing view')+'\n'+block(s,'fun intentText(')+'\n'+line(s,'private fun reviewIntent(')+'\n'+line(s,'fun requestsExecution(')+'\n'+block(s,'private fun requestsAction(')+'\n'+line(s,'fun interactionReview(')+'\n'+line(s,'private fun sessionReview(')+'\n}\n','Exact request intent parsing, execution detection and interaction predicates.')
part(base+'github/GitHubIntegrationTestMode.kt','GitHubIntegrationTestMode.kt',lambda s:header('github')+'internal object GitHubIntegrationTestMode {\n'+line(s,'private val marker =')+'\n'+line(s,'fun metadataLine(')+'\n}\n','Exact metadata-line exclusion.')
part(base+'github/GitHubChecklistScope.kt','GitHubChecklistScope.kt',lambda s:header('github')+'internal object GitHubChecklistScope {\n'+line(s,'private val paginationSelection =')+'\n'+line(s,'fun paginationMetadataLine(')+'\n}\n','Exact pagination metadata predicate.')
part(base+'github/GitHubFailurePolicy.kt','GitHubFailurePolicy.kt',lambda s:header('github')+'internal object GitHubFailurePolicy {\n'+between(s,'    val codes =','    private val typedCode')+'\n'+block(s,'fun recoveryHint(')+'\n}\n','Exact typed failure codes and recovery hints.')
part(base+'github/GitHubPrReadStage.kt','GitHubPrReadStage.kt',lambda s:header('github')+'internal object GitHubPrReadStage {\n'+line(s,'val stages =')+'\n}\n','Exact PR substep names.')
part(base+'github/GitHubRepositoryStateStore.kt','GitHubRepositoryStateStore.kt',lambda s:header('github')+'import java.security.MessageDigest\ninternal object GitHubRepositoryStateStore {\n'+line(s,'fun digest(value: String)')+'\n}\n','Exact SHA helper.')
part(base+'agent/ProviderRecoveryFailure.kt','ProviderRecoveryFailure.kt',lambda s:header('agent')+'internal object ProviderRecoveryFailure {\n'+line(s,'val CODES =')+'\n}\n','Exact recovery failure codes.')
part(base+'agent/GitHubSavedReadProgress.kt','GitHubSavedReadProgress.kt',lambda s:header('agent')+'internal object GitHubSavedReadProgress {\n'+line(s,'data class Cursor(')+'\n'+block(s,'fun cursor(arguments:')+'\n'+block(s,'fun cursor(value:')+'\n}\n','Exact cursor decoding only.')
part(base+'github/GitHubOwnedFixtures.kt','GitHubOwnedFixtures.kt',lambda s:header('github')+'internal object GitHubOwnedFixtures {\n'+line(s,'const val PLAN =')+'\n}\n','Exact fixture schema token.')
part(base+'github/GitHubCiFixture.kt','GitHubCiFixture.kt',lambda s:header('github')+'internal object GitHubCiFixture {\n'+'\n'.join(line(s,n) for n in ['const val PATH =','const val DEFINITION_SHA256 =','const val DEFINITION_BLOB_SHA ='])+'\n'+block(s,'fun planSchema(')+'\n}\n','Exact fixture schema factory and definition identity constants.')
part(base+'github/GitHubTestChecklist.kt','GitHubTestChecklist.kt',lambda s:header('github')+'internal object GitHubTestChecklist {\n'+line(s,'private fun trusted(')+'\n'+block(s,'internal fun sameCall(')+'\n'+block(s,'internal fun comparisonPageArguments(')+'\n'+block(s,'fun paginationReceipts(')+'\n'+between(s,'    fun pendingPages(', '    fun sourceReadRecovery(')+'\n'+block(s,'private fun savedReadRecovery(')+'\n'+block(s,'internal fun issuedPages(')+'\n'+block(s,'private fun remotePageCorrection(')+'\n'+block(s,'private fun data(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n','Exact pagination chain and failed remote gap-repair functions.')
port('ReviewUnusedPorts.kt',header('github')+'''
internal object GitHubSelfTestFixtures {
 fun retiredReadPredicate(receipts:Map<String,JsonObject>):(JsonObject)->Boolean {
  check(receipts.values.none { (it["arguments"] as? JsonObject)?.containsKey("fixture_plan")==true })
  return { false }
 }
}
internal object GitHubCriterionAcceptance {
 data class ObservedRange(val path:String,val start:Int,val end:Int)
 fun observedSourcePaths(receipt:JsonObject):Set<String> = error("Unexercised source proof")
 fun observedSourceRanges(receipt:JsonObject):List<ObservedRange> = error("Unexercised source proof")
}
''','Throwing unexercised source-proof/capability paths; fixture retirement only permits inputs with no fixture marker.')
port('ReviewFailurePorts.kt',header('agent')+'typealias ProgressDeadlineOutcome = Unit\n','Unused failure deadline DTO.')
port('ReviewNetworkPorts.kt',header('network')+'typealias ProviderLimitDecision = Unit\n','Unused provider limit DTO.')
for name in ['github/GitHubReviewWave', 'github/GitHubReviewSourceHints', 'github/GitHubContextTerms']:
    add(base + name + '.kt')
add(testbase+'github/GitHubReviewWavePlanningTest.kt')
part(base+'agent/AgentContracts.kt','AgentToolExchange.kt',lambda s:header('agent')+'typealias AgentToolResult = Unit\n'+between(s,'data class AgentToolExchange(', 'interface AgentProviderSession'), 'Exact exchange DTO; no result instances created by planner tests.')
part(base+'github/GitHubSearchContext.kt','GitHubSearchContext.kt',lambda s:header('github')+'internal object GitHubSearchContext {\n'+between(s,'    internal fun relatedStem(', '    fun related(')+block(s,'fun related(')+'\n}\n','Exact related-test path ranking.')
part(testbase+'github/GitHubReviewContinuationTest.kt','GitHubReviewContinuationTest.kt',lambda s:'\n'.join(row for row in s[:s.index('    @Test fun restoredSessionReAdmits')].splitlines() if not(row.startswith('import ') and (row.startswith('import kotlinx.coroutines') or row.rsplit('.',1)[-1] in {'AgentProviderSession','AgentRunEvent','AgentRunLimits','AgentRunner','AgentTool','AgentToolExchange','AgentToolResult','ToolResultContent'})))+'\n}\n','Exact first three incoming schema/continuation/running-build-delta behavior tests; full session/runner cases remain hosted JVM gate.')

# Replace historical review-only ports with the complete owners exercised here.
add(base+'agent/CompiledToolContract.kt')
add(base+'github/GitHubReceiptLedger.kt')
part(base+'github/GitHubTransportWait.kt','GitHubTransportWait.kt',lambda s:header('github')+'internal object GitHubTransportWait {\n'+line(s,'const val MAX_WAKE_ATTEMPTS')+'\n}\n','Exact transport retry ceiling only.')
part(base+'github/RepositorySourcePriority.kt','RepositorySourcePriority.kt',lambda s:header('github')+'import java.util.Locale\ninternal object RepositorySourcePriority {\n'+line(s,'const val MAX_FOCUSED_PATHS')+'\n'+between(s,'    fun focused(', '    fun requestPaths(')+'\n'+block(s,'    fun requestPaths(')+'\n'+block(s,'    fun resolve(')+'\n'+block(s,'    fun generatedOrVendored(')+'\n}\n','Exact source path parsing, resolution and generated-path ranking; no store/index emulation.')
for name in ['GitHubAcceptanceContract','GitHubAcceptanceWork','GitHubRequestCompletion','GitHubCriterionAcceptance','GitHubWorkflowJobEvidence','GitHubOperationAcceptance','GitHubRepositoryAcceptance','GitHubTargetPolicy','GitHubCriterionBlocker']:
    add(base+'github/'+name+'.kt')
port('ReviewUnusedPorts.kt',header('github')+'''internal object GitHubSelfTestFixtures {
 fun retiredReadPredicate(receipts:Map<String,JsonObject>):(JsonObject)->Boolean {
  check(receipts.values.none { (it["arguments"] as? JsonObject)?.containsKey("fixture_plan")==true }); return { false }
 }
}
''','Fixture retirement boundary rejects any fixture-marked input; no fixture qualification.')
part(base+'agent/GitHubTaskAcceptanceScope.kt','GitHubTaskAcceptanceScope.kt',lambda s:header('agent')+'''import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.*
'''+between(s,'internal data class GitHubTaskScope(', '    val usesRepositoryIntelligence')+block(s,'    fun sourceBinding(')+'\n'+block(s,'    fun sourceArguments(')+'\n}\n'+line(s,'internal class GitHubTaskSourceRejected(')+'\n','Exact task-scope DTO and complete sourceBinding/sourceArguments methods. Initial scope/admission and official MCP read methods are excluded; wrapper/runtime qualification is separate.')
port('TaskScopeUnusedTypes.kt',header('github')+'internal typealias GitHubMcpRepositoryRead = Unit\n','Opaque unused private MCP selector field only.')
part(base+'github/GitHubAcceptanceLedger.kt','GitHubAcceptanceLedger.kt',lambda s:header('github')+'internal object GitHubAcceptanceLedger {\n'+line(s,'enum class State')+'\n}\n','Exact state enum; report ledger attachment is not invoked.')
part(base+'github/GitHubRepositoryLifecycle.kt','GitHubRepositoryLifecycle.kt',lambda s:header('github')+'import java.util.Locale\ninternal object GitHubRepositoryLifecycle {\n'+line(s,'val writes =')+'\n'+line(s,'val actions =')+'\n'+block(s,'fun intent(')+'\n}\n','Exact lifecycle intent and action vocabularies; network lifecycle execution excluded.')
part(base+'github/GitHubEvidencePolicy.kt','GitHubEvidencePolicy.kt',lambda s:header('github')+'internal object GitHubEvidencePolicy {\n'+line(s,'const val MAX_AGE_MS')+'\n'+line(s,'internal fun explicitlyUnmeasured(')+'\n'+line(s,'internal fun JsonObject.string(')+'\n}\n','Exact acceptance predicate and freshness constant; claim rendering and runtime retention excluded.')
part(base+'github/GitHubStatusRequest.kt','GitHubStatusRequest.kt',lambda s:header('github')+'internal object GitHubStatusRequest {\n'+s[s.index('    fun health(task:'):s.rfind('\n}')]+'\n}\n','Exact status/health recognition and requirements; status tool dispatch excluded.')
port('StatusLookupBoundary.kt',header('github')+'''internal object GitHubLookupRoute { fun from(request:String):Nothing? = error("Unexercised exact lookup routing") }
''','Throwing lookup boundary; selected tests never enter an exact status lookup.')
part(base+'github/GitHubTaskCoverage.kt','GitHubTaskCoverage.kt',lambda s:header('github')+'internal object GitHubTaskCoverage {\n'+between(s,'    private val testing', '    /** A diagnostic turn')+'\n}\n','Exact test-request recognition predicate.')
add(base+'github/GatewayIntegrationIntent.kt')
add(base+'agent/CurrentRequestContract.kt')
port('CombinedAnswerPolicy.kt',header('agent')+'@kotlinx.serialization.Serializable\ndata class CombinedAnswerPolicy(val unused:Boolean=true) { companion object { fun from(request:String):CombinedAnswerPolicy = CombinedAnswerPolicy() } }\n','Opaque unused answer-format DTO; CurrentRequestContract conversational intent and request digest remain actual source. This DTO cannot affect tested acceptance predicates.')
part(base+'github/GitHubTestChecklist.kt','GitHubTestChecklist.kt',lambda s:(src/'GitHubTestChecklist.kt').read_text().replace('internal object GitHubTestChecklist {','internal object GitHubTestChecklist {\n'+block(s,'    fun integration(')),'Existing exact pagination plus actual integration recognition; broad conformance execution remains excluded.')
part(base+'github/GitHubPendingApproval.kt','GitHubPendingApproval.kt',lambda s:header('github')+'internal object GitHubPendingApproval {\n'+s[s.index('    fun taskId('):s.rfind('\n}')]+'\n}\n','Exact pending approval, resolution and snapshot logic; exchange adapter and UI descriptor helpers excluded.')
part(base+'github/GitHubApprovalBinding.kt','GitHubApprovalBinding.kt',lambda s:header('github')+'internal object GitHubApprovalBinding {\n'+between(s,'    internal fun dedupeKey(', '    private fun JsonObject.text(')+'\n}\n','Exact immutable approval descriptor digest; durable approval storage is not exercised.')
part(base+'github/GitHubFixturePatchConsent.kt','GitHubFixturePatchConsent.kt',lambda s:header('github')+'internal object GitHubFixturePatchConsent {\n'+line(s,'const val SOURCE =')+'\n'+line(s,'const val AUTOMATIC_SOURCE =')+'\n'+line(s,'val sources =')+'\n'+line(s,'const val PENDING_MESSAGE')+'\n}\n','Exact fixture-consent vocabulary; fixture execution not exercised.')
part(base+'github/GitHubIssueRemediation.kt','GitHubIssueRemediation.kt',lambda s:header('github')+'import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\ninternal object GitHubIssueRemediation {\n'+between(s,'    private const val SCHEMA', '    /** Consume the whole obligation;')+'\n'+between(s,'    fun requirement(', '    fun requirements(')+'\n'+between(s,'    fun requirements(', '    fun obligationAssessment(')+'\n'+block(s,'    fun inventory(')+'\n'+block(s,'    fun publishedHead(')+'\n'+block(s,'    fun publishedRevision(')+'\n'+line(s,'private fun native(')+'\n'+line(s,'private fun root(')+'\n'+line(s,'private fun number(')+'\n'+line(s,'private fun JsonObject.text(')+'''
 fun assess(group:JsonObject,context:Context,acceptance:JsonObject?,citedIds:Set<String>,claimsCovered:Boolean,receipts:Map<String,JsonObject>,now:Long):JsonObject = error("Unexercised frozen issue cohort acceptance")
 fun obligationAssessment(requirement:String,task:String,context:Context?,issueResults:Map<String,JsonObject>,citedIds:Set<String>,receipts:Map<String,JsonObject>):GitHubRequestCompletion.Assessment? {
  if(context==null) return null
  error("Unexercised frozen issue cohort obligation")
 }
}
''','Exact issue intent/requirements/inventory and published-revision predicates. Non-null frozen-cohort assessment is a throwing boundary; selected tests exercise no cohort.')
add(base+'research/ResearchIntent.kt')
part(base+'research/ResearchEvidence.kt','ResearchHash.kt',lambda s:header('research')+'import java.security.MessageDigest\n'+line(s,'fun researchHash(')+'\n','Exact research digest helper.')

for name in ['GitHubLatestPullTaskBindingTest','GitHubSubordinateAcceptanceTest','GitHubAdvisoryReviewRoutingTest','GitHubAcceptanceWorkTest']:
    add(testbase+'github/'+name+'.kt')
# Only the declared suites are compiled; removed historical suite copies cannot add accidental dependencies.
for name in ['GitHubReviewWavePlanningTest.kt','GitHubReviewContinuationTest.kt']:
    (src/name).unlink(missing_ok=True)
    effective.pop(name, None)
if args.budget:
    for name in ['GitHubChecklistBudget','GitHubProofObligations']:
        add(base+'github/'+name+'.kt')
    add('core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/TaskCallAllowance.kt')
    add(testbase+'github/GitHubProofAllocationTest.kt')
    part(base+'github/GitHubClaimBatches.kt','GitHubClaimBatches.kt',lambda s:header('github')+'internal object GitHubClaimBatches {\n'+line(s,'const val REQUIREMENTS_PER_BATCH')+'\n'+line(s,'const val MAX_BATCHES')+'\n}\n','Exact existing proof-window ceilings; claim model extraction not exercised.')
    (src/'ReviewUnusedPorts.kt').unlink(missing_ok=True)
    effective.pop('ReviewUnusedPorts.kt',None)
    part(base+'github/GitHubSelfTestFixtures.kt','GitHubSelfTestFixtures.kt',lambda s:header('github')+'internal object GitHubSelfTestFixtures {\n'+line(s,'private fun root(')+'\n'+line(s,'private fun JsonObject.text(')+'\n'+line(s,'private fun args(')+'\n'+between(s,'    private fun eligible(', '    fun complete(')+'\n}\n','Exact eligibility, lifecycle, retired-read predicate and complete checkpoint function. Fixture lifecycle operations are excluded; no selected input creates an owned fixture.')
    port('ContentFixtureBoundary.kt',header('github')+'internal object GitHubContentFixture { fun isCreation(row:JsonObject):Boolean = error("Unexercised content fixture classification"); fun checkpoint(row:JsonObject,receipts:Map<String,JsonObject>):JsonObject = error("Unexercised content fixture proof") }\n','Throwing content-fixture boundary, unreachable for selected non-fixture budget tests; ordinary cleanup checkpoint owner is actual source.')
legacy_suites = ['GitHubAcceptanceContractTest','GitHubCriterionAcceptanceRegressionTest','GitHubOperationAcceptanceTest','GitHubRepositoryAcceptanceTest','GitHubReviewWavePlanningTest','GitHubAcceptanceDependenciesTest'] if args.legacy else []
if args.legacy:
    for name in ['GitHubAcceptanceLedger','GitHubAcceptanceDiagnostics','GitHubAcceptanceDependencies','GitHubRepositoryKnowledge','GitHubCiDiagnosticEvidence','GitHubEvidenceExcerpts']:
        add(base+'github/'+name+'.kt')
    for name in ['DiagnosticRecordChunks','ChatDebugRedactor','DiagnosticJson','DiagnosticSemanticFields']:
        add(base+'diagnostics/'+name+'.kt')
    for name in legacy_suites:
        add(testbase+'github/'+name+'.kt')
if args.mutation=='top-level-proof-only':
    assert args.budget
    path=src/'GitHubChecklistBudget.kt'; value=path.read_text(); old='        val observed = (reported?.get("proof_obligations") as? JsonArray)'; assert old in value
    path.write_text(value.replace(old,'        if (criterion.containsKey("proof_obligations")) return false\n'+old,1))
if args.mutation=='execution-selector':
    path=src/'GitHubReviewComparison.kt'; value=path.read_text(); old='if (GitHubTaskContinuity.offlineEvidence(task)) return false'; assert old in value
    path.write_text(value.replace(old,'if (GitHubTaskContinuity.offlineEvidence(task) || GitHubRequestCompletion.requestsExecution(task)) return false',1))
if args.mutation=='missing-proof':
    path=src/'GitHubAcceptanceContract.kt'; value=path.read_text(); old='proofObligations(text, producer)).also(previous::add)'; assert old in value
    path.write_text(value.replace(old,'emptyList()).also(previous::add)',1))
cp=':'.join(str(p) for p in sorted(tools.glob('*.jar')) if not p.name.startswith('ktlint'))
files=sorted(src.glob('*.kt'))
whole = sorted(v['parent'] for v in effective.values() if v['kind']=='whole')
slices = [{k:v for k,v in row.items() if k!='kind'} for name,row in sorted(effective.items()) if row['kind']=='slice']
ports = {name:{'scope':row['scope']} for name,row in sorted(effective.items()) if row['kind']=='port'}
receipt={'observed_head':subprocess.check_output(['git','rev-parse',args.revision or 'HEAD'],cwd=repo,text=True).strip(),'mutation':args.mutation,'budget_integration':args.budget,'legacy_suites':legacy_suites,'immutable_revision':args.revision,'test_overlay':args.overlay_tests,'whole':whole,'slices':slices,'ports':ports,'source_hashes':hashes,'compiled_hashes':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in files},'limitations':'Portable host JVM only. Android dispatch, Room, durable EvidenceBook methods, initial target admission and current-grant validation remain hosted integration. The selected contract/work/request-completion/criterion evaluator and PR planner owners are actual complete sources. Omitted authority-bearing paths throw if reached; opaque DTO, Compose and unused answer-format ports are declared separately in ports.'}
cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(here/'classes')]+[str(p) for p in files]
r=subprocess.run(cmd,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT); (here/'compile.log').write_text(r.stdout); receipt['compile_exit']=r.returncode
if not r.returncode:
    suites=['GitHubLatestPullTaskBindingTest','GitHubSubordinateAcceptanceTest','GitHubAdvisoryReviewRoutingTest','GitHubAcceptanceWorkTest'] + (['GitHubProofAllocationTest'] if args.budget else []) + legacy_suites
    r=subprocess.run(['java','-ea','-Xmx512m','-cp',str(here/'classes')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.github.'+suite for suite in suites],text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT); (here/'junit.log').write_text(r.stdout);receipt['junit_exit']=r.returncode
(here/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n'); print(r.stdout); sys.exit(r.returncode)
