from pathlib import Path
import hashlib,json,subprocess,xml.etree.ElementTree as ET
root=Path('/workspace/scratch/598a28042e7c/wt-github')
out=Path('/workspace/scratch/598a28042e7c/github-saved-view-final')
src=out/'sources';src.mkdir(parents=True)
deps=Path('/workspace/scratch/b15f1110260e/kotlin-deps')
pins=json.loads((deps/'pinned-sha256.json').read_text())
metadata=ET.parse(root/'gradle/verification-metadata.xml')
jars=[]
for name,digest in pins.items():
 p=deps/name
 expected={v.attrib['value'] for a in metadata.findall('.//{*}artifact') if a.attrib.get('name')==name for v in a.findall('{*}sha256')}
 if hashlib.sha256(p.read_bytes()).hexdigest()!=digest or digest not in expected:raise RuntimeError(name)
 jars.append(p)
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={};ports={}
def read(path):
 b=(root/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();return b.decode()
def add(path):(src/Path(path).name).write_text(read(path))
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
def part(path,name,transform):(src/name).write_text(transform(read(path)))
def between(s,a,b):return s[s.index(a):s.index(b,s.index(a))]
for name in ['agent/tool/GitHubResultViews','agent/tool/SavedJsonTextWindow','agent/tool/SavedQueryMatchWindow','agent/tool/GitHubSourcePages','agent/tool/GitHubSavedFragments','agent/tool/GitHubSavedEvidenceQuery','agent/GitHubSavedPageRange','agent/ReplayJsonBytes','agent/ReplayUtf8']:add(base+name+'.kt')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',lambda s:header('agent')+between(s,'data class AgentToolResult(', 'enum class AgentRunStatus'))
part(base+'github/GitHubRepositoryStateStore.kt','GitHubRepositoryStateStore.kt',lambda s:header('github')+'import java.security.MessageDigest\ninternal object GitHubRepositoryStateStore {\n'+next(l for l in s.splitlines() if 'fun digest(value: String)' in l)+'\n}\n')
part(base+'github/GitHubExecutionJournal.kt','GitHubExecutionJournal.kt',lambda s:header('github')+'internal object GitHubExecutionJournal {\n'+between(s,'        internal fun canonical(', '\n    }')+'\n}\n')
part(base+'github/GitHubTransportRecovery.kt','GitHubTransportRecovery.kt',lambda s:header('github')+'internal object GitHubTransportRecovery {\n'+between(s,'    val codes = ', '\n    fun waitBlocker(')+'\n}\n')
part(base+'github/GitHubOrganizationDiscovery.kt','GitHubOrganizationDiscovery.kt',lambda s:header('github')+'internal object GitHubOrganizationDiscovery {\n'+'\n'.join(l for l in s.splitlines() if 'const val SCHEMA = ' in l or 'const val ACTION = ' in l)+'\n}\n')
classes=['GitHubSavedViewDiagnosticsTest','GitHubResultViewsContinuationTest']
for name in classes:add('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/'+name+'.kt')
ports['Opaque.kt']=header('agent')+'\n'.join('typealias '+n+' = Unit' for n in ['ToolPayloadMetrics','ToolRepeatAdmissionEvidence','ToolInventoryPaginationEvidence','GitHubSearchValidationEvidence'])+'\n'
ports['OpaquePermissions.kt']=header('permissions')+'typealias PersonalDataProvenance = Unit\n'
ports['UnusedTool.kt']=header('agent.tool')+"""data class UnusedDefinition(val inputSchema: JsonObject)
internal object GitHubOperationTool {
 fun definition(name: String): UnusedDefinition = error("Unexercised remote continuation schema")
 fun nativeArguments(operation: String, request: JsonObject): JsonObject? = error("Unexercised remote action")
 fun immutableRead(name: String, request: JsonObject): Boolean = error("Unexercised search recovery")
}
"""
ports['UnrelatedSummary.kt']=header('github')+"""internal object GitHubSemanticSummary { fun from(operation: String, request: JsonObject, source: JsonObject): JsonObject? = null }
internal object GitHubInventoryQuery { fun ignoresWorkspaceRef(operation: String, action: String?): Boolean = error("Unexercised remote continuation") }
internal object GitHubIssueManagement { val nativeActions: Map<String,String> get() = error("Unexercised remote issue continuation") }
"""
for name,value in ports.items():(src/name).write_text(value)
cp=':'.join(map(str,jars))
r=subprocess.run(['java','-XX:-UsePerfData','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt'))),text=True,capture_output=True)
(out/'compile.log').write_text(r.stdout+r.stderr)
t=subprocess.run(['java','-XX:-UsePerfData','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.agent.tool.'+c for c in classes],text=True,capture_output=True) if not r.returncode else None
result=(t.stdout+t.stderr) if t else (r.stdout+r.stderr)
(out/'junit.log').write_text(result)
receipt={'scope':'Whole current GitHubResultViews, source pages, saved fragments, saved query, UTF8 and JSON bytes owners; exact result DTO, canonicalization and digest declarations. No Android, remote API, schema or semantic summary execution. Semantic summary returns null as an explicit unrelated port; unused remote paths throw. Tests qualify local saved cursor owner/scope/expiry/restart and page capacity only.','source_hashes':hashes,'fixture_hashes':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':result,'dependencies':pins,'runner_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'source_mismatches':[p for p,h in hashes.items() if hashlib.sha256((root/p).read_bytes()).hexdigest()!=h]}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(result)
raise SystemExit(r.returncode or (t.returncode if t else 1) or bool(receipt['source_mismatches']))
