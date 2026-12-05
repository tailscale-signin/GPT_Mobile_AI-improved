for name in ['HeapWorkGate.kt', 'RetryAllowanceDeletion.kt']:
    ports.pop(name, None)
    (src/name).unlink(missing_ok=True)
for package, names in [
    ('agent', ['CompiledToolContract', 'IntelligentToolBatch', 'ToolBatchPlan', 'ToolDependencyDiagnostics', 'ToolRepeatAdmissionEvidence', 'ToolRepeatAdmissionHistory', 'ToolExceptionEvidence']),
    ('github', ['GitHubRetryAllowance', 'GitHubReadRetry', 'GitHubDispatchAccounting', 'GitHubRequestCircuit', 'GitHubReadFreshness', 'GitHubResponseCache', 'GitHubApiContract', 'GitHubCooldownActive']),
    ('network', ['NetworkFailureKind', 'LocalPrivacyPolicyRejection']),
    ('diagnostics', ['JavaHeapWorkGate', 'IntelligencePreparationMemory', 'DiagnosticExportMemory']),
    ('research', ['ResearchTimeouts']),
    ('agent/tool', ['GitHubToolErrorDiagnostics']),
]:
    for name in names:
        add(base+package+'/'+name+'.kt')
for package, names in [
    ('agent', ['CompiledToolContractTest', 'CompiledToolContractUnicodeTest', 'CompiledNativeToolContractTest', 'IntelligentToolBatchTest']),
    ('github', ['GitHubRetryAllowanceTest', 'GitHubRetryAllowancePersistenceTest', 'GitHubRetryIntegrationTest', 'GitHubReadRetryPolicyTest', 'GitHubReadRetryObservationTest', 'GitHubDispatchAccountingTest']),
    ('diagnostics', ['JavaHeapWorkGateTest']),
]:
    for name in names:
        add('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'+package+'/'+name+'.kt')
part(base+'agent/ToolArgumentValidator.kt','ToolArgumentValidator.kt',lambda s:header('agent')+'internal object ToolArgumentValidator {\n'+next(l for l in s.splitlines() if 'fun errors(arguments:' in l)+'\n'+s[s.index('    private fun validate('):s.rfind('\n}')]+ '\n}\n','Exact public errors delegate and private validation delegate to the complete compiled validator.')
part(base+'agent/AgentContracts.kt','AgentTool.kt',lambda s:header('agent')+between(s,'interface AgentTool {','/** Resolve consent'),'Complete AgentTool interface; diagnostic search-owner type is ported.')
ports['UnusedTypes.kt']=ports['UnusedTypes.kt'].replace('typealias ToolRepeatAdmissionEvidence = Unit\n','').replace('typealias GitHubSearchValidationEvidence = Unit','class GitHubSearchValidationEvidence { enum class Owner { HOST_UNUSED } }')
ports['DiagnosticPort.kt']='package dev.chungjungsoo.gptmobile.data.diagnostics\ninternal object AppLogRecorder { fun record(category: String, value: String) {} }\n'
ports['UnexercisedHttpRejection.kt']=header('github')+'internal class GitHubRequestRejected(val status: Int) : IllegalStateException()\n'
part(base+'network/PrivateExternalServiceGate.kt','PrivateMetadataDenied.kt',lambda s:header('network')+next(l for l in s.splitlines() if l.startswith('internal class PrivateMetadataDenied'))+'\n','Exact typed local pre-send denial.')
part(base+'privacy/PrivacyModeStore.kt','UnverifiedServiceTransport.kt',lambda s:header('privacy')+between(s,'internal class UnverifiedServiceTransport', '/**'),'Exact typed local privacy denial.')
part(base+'github/GitHubInspection.kt','GitHubInspection.kt',lambda s:header('github')+'internal object GitHubInspection {\n'+between(s,'    class InvalidIssueContinuation(', '    companion object {')+'\n'+'\n'.join(l for l in s.splitlines() if 'val issueSearchQualifier = ' in l or 'val actions = ' in l)+'\n}\n','Exact issue continuation rejection/state and classification constants.')
part(base+'github/GitHubTransportRecovery.kt','GitHubTransportRecovery.kt',lambda s:header('github')+'internal object GitHubTransportRecovery {\n'+between(s, '    val codes = ', '\n    fun waitBlocker(')+'\n'+next(l for l in s.splitlines() if 'const val MAX_WAIT_MILLIS' in l)+'\n}\n','Exact transport codes and inline wait bound.')
part(base+'github/GitHubSemanticSummary.kt','GitHubSemanticSummary.kt',lambda s:header('github')+'internal object GitHubSemanticSummary {\n'+next(l for l in s.splitlines() if 'private const val MAX_SUMMARY_CHARACTERS' in l)+'\n'+between(s,'    internal fun bounded(','    private fun JsonObject.text')+'fun from(operation: String, arguments: JsonObject, source: JsonObject): JsonObject? = error("Unexercised non-source summary")\n}\n','Exact semantic-summary bounded projection and data selector.')
part(base+'github/GitHubWorkspaceClient.kt','GitHubWorkspaceReadActions.kt',lambda s:header('github')+'internal object GitHubWorkspaceClient {\n'+between(s,'        val readActions =','        fun segment(')+'\n}\n'+between(s,'data class GitHubRepositoryContext(', '/**'),'Complete native action inventory and selected-repository DTO.')
part(base+'github/GitHubCollaboration.kt','GitHubCollaboration.kt',lambda s:header('github')+'internal object GitHubCollaboration {\n'+'\n'.join(l for l in s.splitlines() if any('val '+name+' = ' in l for name in ['prActions','issueActions','reads','writes']))+'\n}\n','Complete native collaboration action inventories.')
part(base+'github/GitHubCopilotTasks.kt','GitHubCopilotTasks.kt',lambda s:header('github')+'internal object GitHubCopilotTasks {\n'+'\n'.join(l for l in s.splitlines() if 'val reads = ' in l or 'val writes = ' in l)+'\n}\n','Complete native copilot action inventories.')
part(base+'agent/tool/GitHubTool.kt','GitHubTool.kt',lambda s:header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.github.*\nclass GitHubTool(private val modelToolName: String = "github", persistentState: Boolean = false, private val accountName: String? = null, private val repositoryContext: GitHubRepositoryContext? = null) : AgentTool {\n'+between(s,'    override val definition: AgentToolDefinition =','    override suspend fun execute(')+'\noverride suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Unexercised native HTTP transport")\n}\n','Exact full hidden GitHub execution schema and its source action/schema dependencies. Constructor/execute are explicit unexercised environment ports.')
source=read(base+'agent/ToolFailureMetadata.kt')
addition=between(source,'    /** Only structured local control metadata', '    /** Preserve a stronger observed receipt')
compiled=(src/'ToolFailureMetadata.kt').read_text().replace('internal object ToolFailureMetadata {\n','internal object ToolFailureMetadata {\nval authorityStopCodes = setOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE", "PRIVACY_SERVICE_UNVERIFIED")\n'+addition)
(src/'ToolFailureMetadata.kt').write_text(compiled)
for item in slices:
    if item['compiled_file']=='ToolFailureMetadata.kt':
        item['compiled_sha256']=hashlib.sha256(compiled.encode()).hexdigest()
        item['scope']+='; exact structured receipt authority classifier, authority code constants ported.'
for n,s in ports.items():
    (src/n).write_text(s)
part(base+'network/ProviderTransportFailure.kt','SanitizedCauseTypes.kt',lambda s:header('network')+'import java.util.Collections\nimport java.util.IdentityHashMap\n'+between(s,'internal fun sanitizedCauseTypes(', '/** HTTP acceptance'),'Exact bounded cause-type projection.')
part(base+'diagnostics/IssueReportContext.kt','IssueReportContext.kt',lambda s:header('diagnostics')+'import java.security.MessageDigest\ninternal object IssueReportContext {\n'+between(s,'        fun exceptionFingerprint(', '        internal fun anrFingerprint(')+s[s.index('        private fun digest('):s.rfind('\n    }')]+'\n}\n','Exact exception fingerprint and domain-separated digest; frame metadata bound is source-sliced separately.')
part(base+'diagnostics/IssueReport.kt','IssueReport.kt',lambda s:header('diagnostics')+'internal object IssueReport {\n'+'\n'.join(l for l in s.splitlines() if 'private val framePattern' in l or 'private val typePattern' in l)+'\n'+between(s,'        internal fun exceptionMetadata(', '        private fun base(')+'\n}\n','Exact bounded exception metadata projection.')
