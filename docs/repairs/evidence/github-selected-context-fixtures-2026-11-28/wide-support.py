for name in ['github/GitHubTaskCoverage','github/GitHubBoundedCheckWait','github/GitHubAcceptanceDiagnostics','github/GitHubAcceptanceDependencies','agent/ToolContractFingerprint','context/ToolSchemaDocumentation']:
    path=base+name+'.kt'
    slices[:] = [v for v in slices if v['parent'] != path]
    if path not in whole: add(path)
replace_part(base+'github/GitHubReadRetry.kt','GitHubReadRetry.kt',lambda s:header('github')+'internal object GitHubReadRetry {\n'+line(s,'fun transientStatus(')+'\n}\n','Exact HTTP status predicate; physical retry dispatch excluded.')
replace_part(base+'github/GitHubExecutionLimits.kt','GitHubExecutionLimits.kt',lambda s:header('github')+'internal object GitHubExecutionLimits {\n'+line(s,'const val RENEWAL_EXAMPLE')+'\n}\n','Exact user-facing renewal example; budget executor excluded.')
replace_part(base+'github/GitHubClaimBatches.kt','GitHubClaimBatches.kt',lambda s:header('github')+'internal object GitHubClaimBatches {\n'+line(s,'const val REQUIREMENTS_PER_BATCH')+'\n'+line(s,'const val MAX_BATCHES')+'\n}\n','Exact verification batch limits only.')
replace_part(base+'agent/GitHubCiReadProgress.kt','GitHubCiReadProgress.kt',lambda s:header('agent')+'internal object GitHubCiReadProgress {\n'+line(s,'private val utilityWorkflow =')+'\n'+line(s,'internal fun utility(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n','Exact workflow utility classifier used by actual job selection; replay storage excluded.')
part(base+'github/GitHubChatDecisions.kt','GitHubDecisionMode.kt',lambda s:header('github')+line(s,'enum class GitHubDecisionMode')+'\n','Exact decision mode enum.')
part(base+'github/GatewayAgentWorkspace.kt','WorkspacePath.kt',lambda s:header('github')+line(s,'internal fun String.isWorkspacePath()')+'\n','Exact source path validation predicate.')
part(base+'github/GitHubApprovalBinding.kt','GitHubApprovalBinding.kt',lambda s:header('github')+'internal object GitHubApprovalBinding {\n'+s[s.index('    internal fun dedupeKey('):s.rfind('}')]+'\n}\n','Exact approval-binding digest; persistent store excluded.')
part(base+'github/GitHubExecutionLedger.kt','GitHubExecutionLedger.kt',lambda s:header('github')+'import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope\ninternal object GitHubExecutionLedger {\n'+line(s,'enum class ReceiptState')+'\n'+line(s,'enum class ObservationKind')+'\n'+block(s,'fun receiptState(')+'\n'+block(s,'fun observationKind(')+'\n'+line(s,'private fun isRejectedApprovalReceipt(')+'\n'+block(s,'private fun JsonObject.result(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n','Exact receipt-state and operation-kind projection, including original unknown-outcome precedence.')
part(base+'agent/ToolResultEnvelope.kt','ToolResultEnvelope.kt',lambda s:header('agent')+'internal object ToolResultEnvelope {\n'+line(s,'val unknownOutcomeCodes')+'\n}\n','Exact unknown-outcome code vocabulary.')
part(base+'github/GitHubSemanticSummary.kt','GitHubSemanticSummary.kt',lambda s:header('github')+'internal object GitHubSemanticSummary {\n'+between(s,'    internal fun data(','    private fun JsonObject.text')+'\n}\n','Exact observation payload extraction.')
part(base+'github/GitHubWorkspaceObservation.kt','GitHubWorkspaceObservation.kt',lambda s:header('github')+s[s.index('internal fun pairedCodingRepairs('):],'Exact paired coding-repair projection; unrelated workspace capture excluded.')
# No fixture admits content writes/staging; ordinary branch proof is actual production.
port('UnexercisedFixtures.kt',header('github')+'import dev.chungjungsoo.gptmobile.data.agent.*\ninternal object GitHubContentFixture {\n'+line(read(base+'github/GitHubContentFixture.kt'),'fun isCreation(')+'\n'+line(read(base+'github/GitHubContentFixture.kt'),'private fun JsonObject.text(')+'\n'+line(read(base+'github/GitHubContentFixture.kt'),'private fun arguments(')+'''
 fun available(tools:List<AgentToolDefinition>,branch:String,source:String,sha:String):Boolean { check(tools.none { it.name.githubOperationFamily() in setOf("github_write","github_stage_patch") }) { "Unexercised content fixture availability" }; return false }
 fun next(source:JsonObject, creation:JsonObject?,tools:List<AgentToolDefinition>,receipts:Map<String,JsonObject>,allowCreate:Boolean,cleanupOnly:Boolean,abortIncomplete:Boolean):ProviderEvent.ToolCall? = error("Unexercised content mutation fixture")
 fun checkpoint(creation:JsonObject,receipts:Map<String,JsonObject>):JsonObject = error("Unexercised content mutation fixture")
}
''','Exact content-creation predicate; guarded availability port requires absent content-write/staging tools. Mutation operations are throwing ports.')
# The fixture policy also classifies unsupported writes using the actual catalog.
path=src/'GitHubWorkspaceClient.kt'
text=path.read_text()
at=text.rfind('\n}')
text=text[:at]+'\n'+between(read(base+'github/GitHubWorkspaceClient.kt'),'        val writeActions =','        val actions =')+text[at:]
path.write_text(text)
