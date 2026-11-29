from pathlib import Path
import re,subprocess,shutil,json,hashlib
repo=Path('/workspace/scratch/5372616b90f6/pagination-work')
work=Path(__file__).parent/'transport';src=work/'sources';src.mkdir(parents=True,exist_ok=True)
for p in Path('/workspace/scratch/5372616b90f6/pagination-validation/transport/sources').glob('*.kt'):shutil.copy(p,src/p.name)
exec(Path('/workspace/scratch/5372616b90f6/validation/conformance/helpers.py').read_text())
native=(repo/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt').read_text()
p=src/'SelectedWorkspaceTransport.kt';s=p.read_text().replace('import io.ktor.client.*','import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\nimport io.ktor.client.*')
s=s.replace('companion object { const val API_VERSION="2026-03-10"; val json=Json }','companion object { const val API_VERSION="2026-03-10"; val json=Json\n'+line(native,'fun segment(')+'\n'+block(native,'fun filePath(')+'\n}')
s=s.replace(' val page=(args["page"]', ' if(action=="update_pull_request") return pullRequestLifecycle("/repos/$owner/$repo",action,args)\n val page=(args["page"]')
pos=s.rfind('\n}')
s=s[:pos]+'\n'+block(native,'private suspend fun pullRequestLifecycle(')+'''
private suspend fun request(path:String,method:HttpMethod=HttpMethod.Get,body:JsonObject?=null):JsonElement = requestUntracked(path,method,body,true)
private suspend fun graphQl(query:String,variables:JsonObject,reconcile:(suspend()->JsonObject?)?=null):JsonObject = error("Unexercised GraphQL branch outside PR update test")
'''+s[pos:];p.write_text(s)
(src/'PullRequestHealthPort.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
data class HealthPort(val eligible:Boolean,val detail:String,val baseSha:String)
val gitHubPullRequestHealthQuery="UNEXERCISED"
fun gitHubPullRequestHealth(value:JsonObject,head:String,base:String):HealthPort = error("Unexercised merge policy outside PR update test")
''')
tests=(repo/'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClientTest.kt').read_text()
method=block(tests,'@Test fun pullRequestClosureRejectsAChangedMetadataLeaseBeforeDispatch(')
(src/'PullRequestLeaseTest.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*
class PullRequestLeaseTest {
'''+method+'''
@Test fun currentLeaseAdmitsOneExactClosure() = runTest {
 val sha="b".repeat(40);var writes=0;var reads=0
 val http=HttpClient(MockEngine { r ->
  if(r.method==HttpMethod.Patch) { writes++; assertTrue(r.body.toByteArray().decodeToString().contains("closed")) } else reads++
  respond("""{"id":1,"number":1,"updated_at":"observed","head":{"sha":"$sha"},"state":"open"}""")
 })
 try {
  GitHubWorkspaceClient("token",http,conditionalReads=false).execute("update_pull_request",buildJsonObject { put("owner","o");put("repo","r");put("pull_number",1);put("expected_head_sha",sha);put("expected_updated_at","observed");put("state","closed") })
  assertEquals(1,reads);assertEquals(1,writes)
 } finally { http.close() }
}
}
''')
cp=Path('/workspace/scratch/5372616b90f6/pagination-validation/transport/classpath.txt').read_text().strip()
compiler=Path('/workspace/scratch/72708befd9ea/validation/root/compiler-classpath.txt').read_text().strip();java='/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
r=subprocess.run([java,'-Xmx640m','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-classpath',cp,'-d',str(work/'tests.jar')]+[str(p) for p in src.glob('*.kt')],capture_output=True,text=True)
(work/'compile.log').write_text(r.stdout+r.stderr);print(r.stdout+r.stderr)
if not r.returncode:
 r=subprocess.run([java,'-Xmx384m','-cp',str(work/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.PullRequestLeaseTest'],capture_output=True,text=True)
 (work/'junit.log').write_text(r.stdout+r.stderr);print(r.stdout+r.stderr)
(work/'manifest.json').write_text(json.dumps({'scope':'Exact whole pullRequestLifecycle method and native negative test with real Ktor transport; positive supplemental test. Inherits pagination transport ports; GraphQL/merge unused throwing ports and request wrapper exclude execution journal. No full Android test qualification.','compiled_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in src.glob('*.kt')},'source_sha256':hashlib.sha256(native.encode()).hexdigest(),'exit':r.returncode},indent=2))
raise SystemExit(r.returncode)
