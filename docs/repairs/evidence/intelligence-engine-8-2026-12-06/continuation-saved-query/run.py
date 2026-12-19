from pathlib import Path
import hashlib,json,subprocess
import argparse,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path);a=p.parse_args()
repo=a.repo.resolve();deps=a.deps.resolve();root=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='continuation-saved-query-'));root.mkdir(parents=True,exist_ok=True)
src=root/'sources';src.mkdir(exist_ok=True)
for p in src.glob('*.kt'):p.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={};whole=[];slices=[];ports={}
def read(path):
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();return b.decode()
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
def between(s,a,b):return s[s.index(a):s.index(b,s.index(a))]
def part(path,name,fn):
 s=fn(read(path));(src/name).write_text(s);slices.append({'source':path,'compiled':name,'sha256':hashlib.sha256(s.encode()).hexdigest()})
def add(path):
 (src/Path(path).name).write_text(read(path));whole.append(path)
for name in ['GitHubSavedEvidenceQuery','GitHubResultViews','GitHubSourcePages','GitHubSavedFragments']:
 add(base+'agent/tool/'+name+'.kt')
add(base+'agent/GitHubSavedPageRange.kt')
classes=['GitHubSavedEvidenceQueryTest','GitHubResultViewsQueryTest','GitHubResultViewsContinuationTest','GitHubSavedEvidenceQuerySchemaTest']
for name in classes:add(test+'agent/tool/'+name+'.kt')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',lambda s:header('agent')+between(s,'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus'))
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',lambda s:header('agent')+between(s,'data class AgentContractVersion(', '/** Shared by direct'))
part(base+'github/GitHubRepositoryStateStore.kt','GitHubRepositoryStateStore.kt',lambda s:header('github')+'import java.security.MessageDigest\ninternal object GitHubRepositoryStateStore {\n'+next(l for l in s.splitlines() if 'fun digest(value: String)' in l)+'\n}\n')
part(base+'github/GitHubExecutionJournal.kt','GitHubExecutionJournal.kt',lambda s:header('github')+'internal object GitHubExecutionJournal {\n'+between(s,'        internal fun canonical(', '\n    }')+'\n}\n')
part(base+'github/GitHubTransportRecovery.kt','GitHubTransportRecovery.kt',lambda s:header('github')+'internal object GitHubTransportRecovery {\n'+between(s,'    val codes = ','\n    fun waitBlocker(')+'\n}\n')
ports['Opaque.kt']=header('agent')+'\n'.join('typealias '+n+' = Unit' for n in ['ToolPayloadMetrics','ToolRepeatAdmissionEvidence','ToolInventoryPaginationEvidence','GitHubSearchValidationEvidence'])+'\n'
ports['OpaquePermissions.kt']=header('permissions')+'typealias PersonalDataProvenance = Unit\n'
ports['UnexercisedTool.kt']=header('agent.tool')+'''import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
internal object GitHubOperationTool {
 fun definition(name: String): AgentToolDefinition = error("Unexercised remote continuation schema")
 fun nativeArguments(operation: String, request: JsonObject): JsonObject? = error("Unexercised remote continuation native action")
 fun immutableRead(name: String, request: JsonObject): Boolean = error("Unexercised remote search recovery")
}
'''
ports['UnexercisedGithub.kt']=header('github')+'''internal object GitHubSemanticSummary { fun from(operation: String, request: JsonObject, source: JsonObject): JsonObject? = error("Unexercised object-source semantic summary; fixtures use root arrays or strings") }
internal object GitHubInventoryQuery { fun ignoresWorkspaceRef(operation: String, action: String?): Boolean = error("Unexercised remote continuation") }
'''

ports.pop('UnexercisedTool.kt')
add(base+'agent/CompiledToolContract.kt')
add(base+'agent/GitHubActionSchema.kt')
part(base+'agent/ToolArgumentValidator.kt','ToolArgumentValidator.kt',lambda s:header('agent')+'internal object ToolArgumentValidator {\n'+next(l for l in s.splitlines() if 'fun errors(arguments:' in l)+'\n'+s[s.index('    private fun validate('):s.rfind('\n}')]+ '\n}\n')
part(base+'agent/tool/GitHubOperationTool.kt','GitHubOperationTool.kt',lambda s:header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n'+between(s,'        val names = setOf(', '        fun taskTools(')+s[s.index('        fun definition('):s.rfind('\n    }')]+ '\n}\n')
part(base+'agent/tool/GitHubOperationArguments.kt','GitHubOperationArguments.kt',lambda s:header('agent.tool')+'internal object GitHubOperationArguments {\n'+between(s,'    fun exclusiveSavedViewAlternatives(', '    enum class ReadRule')+'\n}\n')
part(base+'github/GitHubActionIdentity.kt','GitHubActionIdentity.kt',lambda s:header('github')+'internal object GitHubActionIdentity {\n'+between(s,'    val prListDefaults', '    fun bind(')+'\n}\n')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',lambda s:header('github')+between(s,'internal fun String.githubOperationFamily', 'internal fun String.isGatewayRepositoryTool'))
part(base+'github/GitHubCollaboration.kt','GitHubCollaboration.kt',lambda s:header('github')+'internal object GitHubCollaboration {\n'+'\n'.join(l for l in s.splitlines() if any('val '+field+' =' in l for field in ['prActions','issueActions']))+'\n}\n')
part(base+'github/GitHubInspection.kt','GitHubInspection.kt',lambda s:header('github')+'internal object GitHubInspection {\n'+next(l for l in s.splitlines() if 'val issueSearchQualifier =' in l)+'\n}\n')
part(base+'github/GitHubOwnedFixtures.kt','GitHubOwnedFixtures.kt',lambda s:header('github')+'internal object GitHubOwnedFixtures {\n'+next(l for l in s.splitlines() if 'const val PLAN =' in l)+'\n}\n')
part(base+'github/GitHubCiFixture.kt','GitHubCiFixture.kt',lambda s:header('github')+'internal object GitHubCiFixture {\n'+'\n'.join(l for l in s.splitlines() if any('const val '+field+' =' in l for field in ['PATH','DEFINITION_SHA256','DEFINITION_BLOB_SHA']))+'\n'+between(s,'    fun planSchema()', '    fun dispatch(')+'\n}\n')
add(base+'context/ToolSchemaDocumentation.kt')

(src/'SchemaCostsTest.kt').write_text(header('agent.tool')+'''import dev.chungjungsoo.gptmobile.data.agent.*
import org.junit.Test
class SchemaCostsTest {
 @Test fun reportCosts() {
  for (n in GitHubOperationTool.names + listOf("github_context_inspect", "github_pr_inspect")) {
   val t=GitHubOperationTool.definition(n)
   val c=GitHubActionSchema.compactRead(t)
   println(n+" full="+cost(t)+" compact="+cost(c))
  }
 }
 private fun cost(t:AgentToolDefinition):Int = (buildJsonObject{put("name",t.name);put("description",t.description);put("parameters",t.inputSchema)}.toString().toByteArray().size+2)/3
}
''')
classes += ['SchemaCostsTest']

add(base+'agent/RepositoryToolHint.kt')
add(base+'context/TextTokenEstimate.kt')
part(base+'context/ContextBudgetService.kt','SchemaCost.kt',lambda s:header('context')+'import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\ninternal object ContextBudgetService {\n'+next(l for l in s.splitlines() if 'private val voiceSchemaCosts' in l)+'\n'+next(l for l in s.splitlines() if 'internal fun toolSchemaTokens' in l)+'\n'+next(l for l in s.splitlines() if 'fun estimate(text:' in l)+'\n}\n')
part(base+'agent/ProgressiveToolCatalog.kt','ProgressiveToolCatalog.kt',lambda s:header('agent')+'internal class ProgressiveToolCatalog(definitions:List<AgentToolDefinition>, request:String, private val githubMode:Boolean) {\n'+between(s,'    override val definition =','    @Synchronized\n    internal fun restoreCompletedPhase').replace('override val definition','val definition')+'\ncompanion object { const val NAME="discover_available_tools"; internal fun schemaTokens(tool:AgentToolDefinition) = dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.toolSchemaTokens(tool) }\n}\n')
part(base+'agent/ToolCatalogAdmission.kt','ProviderSchemaTokens.kt',lambda s:header('agent')+next(l for l in s.splitlines() if 'internal fun providerSchemaTokens(' in l)+'\n')
part(test+'agent/ToolCatalogAdmissionTest.kt','ToolCatalogAdmissionHostTest.kt',lambda s:header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.agent.*\nimport org.junit.Assert.*\nimport org.junit.Test\nclass ToolCatalogAdmissionHostTest {\n'+between(s,'    @Test fun compactReadContractsFitTheReportedAllowanceAndKeepEveryArgumentConstraint()', '    @Test fun compactLocalGitHubPreparation').replace('GitHubTool().operations().map { it.definition }', '(GitHubOperationTool.names + listOf("github_context_inspect", "github_pr_inspect")).map(GitHubOperationTool::definition)')+'\n}\n')
classes += ['ToolCatalogAdmissionHostTest']

for name,value in ports.items():(src/name).write_text(value)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)
compile=['java','-Xmx700m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(compile,text=True,capture_output=True);(root/'compile.log').write_text(r.stdout+r.stderr)
testcmd=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.agent.tool.'+n for n in classes]
t=subprocess.run(testcmd,text=True,capture_output=True) if r.returncode==0 else None
out=(t.stdout+t.stderr) if t else r.stdout+r.stderr
(root/'junit.log').write_text(out)
(root/'receipt.json').write_text(json.dumps({'scope':'Whole current saved query/view/source-page helpers and root-array/string source regressions; exact DTO/canonical/digest declarations. Complete current operation definitions and action-level projections plus compiled schema validation are exercised. Full facade authorization/budget execution, Room, Android/Gateway and ordinary object semantic summaries are not executed. Unused ports throw.', 'source_sha256':hashes,'whole_sources':whole,'slices':slices,'ports':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'compile_command':compile,'test_command':testcmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':out},indent=2)+'\n')
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))
