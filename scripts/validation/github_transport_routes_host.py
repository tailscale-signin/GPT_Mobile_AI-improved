"""Execute native GitHub transport routing with exact method extraction and bounded host fixtures."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', required=True, type=Path)
parser.add_argument('--output', required=True, type=Path)
parser.add_argument('--baseline-control', action='store_true', help='Restore the old native scheduling calls in the extracted methods only.')
options = parser.parse_args()
OUT = options.output.resolve()
OUT.mkdir(parents=True, exist_ok=True)
DEPS = options.dependencies.resolve()
RUNNER = Path(__file__).resolve().relative_to(ROOT).as_posix()
SOURCE = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
TEST = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
files = [SOURCE + 'github/' + name + '.kt' for name in ('GitHubRequestScheduler', 'GitHubRequestCircuit', 'GitHubReadRetry')]
files += [SOURCE + 'network/NetworkFailureKind.kt']
files += [TEST + 'github/' + name + '.kt' for name in ('GitHubRequestCircuitTest', 'GitHubRequestSchedulerStressTest')]
tool_path = SOURCE + 'agent/tool/GitHubTool.kt'
routing_paths = [SOURCE + 'github/GitHubBuildCatalog.kt', SOURCE + 'agent/tool/GitHubEngineeringApi.kt']
android_tests = [TEST + 'github/GitHubReadRetryTest.kt', TEST + 'github/GitHubBuildCatalogTest.kt']
tool = (ROOT / tool_path).read_text()
start = tool.index('    private suspend fun writeGitHubApi(')
end = tool.index('    private fun truncate(', start)
methods = tool[start:end]
before = {path: hashlib.sha256((ROOT / path).read_bytes()).hexdigest() for path in files + [tool_path, RUNNER] + routing_paths + android_tests}
if options.baseline_control:
    methods = methods.replace('return scheduler.executeForPath(resourcePath, readOnly = false)', 'return scheduler.execute(null, readOnly = false)')
    methods = methods.replace('scheduler.executeForPath(resourcePath, key = sharedKey)', 'scheduler.execute(sharedKey)')
    methods = methods.replace('resourcePath.startsWith("/search/")', 'url.contains("/search/")')
fixture = '''package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

class HttpMethod(val value: String) { companion object { val Get = HttpMethod("GET"); val Post = HttpMethod("POST") } }
object ContentType { object Application { val Json = "application/json" } }
object HttpHeaders { const val Accept = "Accept"; const val UserAgent = "User-Agent"; const val Authorization = "Authorization" }
class RequestBuilder {
    var method = HttpMethod.Get
    fun header(name: String, value: String) {}
    fun contentType(value: String) {}
    fun setBody(value: String) {}
}
class TestHttp(val handler: suspend (String, RequestBuilder) -> GitHubBoundedResponse) {
    suspend fun githubRequest(url: String, configure: RequestBuilder.() -> Unit): GitHubBoundedResponse = handler(url, RequestBuilder().apply(configure))
}
class TestOrigins(val rest: String) { fun acceptsApiUrl(value: String) = value.startsWith(rest + "/") }
class TestRefs {
    fun requireAvailable(path: String) {}
    fun succeeded(path: String) {}
    fun failed(path: String, status: Int, message: String) {}
}
class TestCredential { val token = "fixture-token"; val authenticationRejected = AtomicBoolean(false); val refAvailability = TestRefs() }
class TestRateLimits {
    val admissions = mutableListOf<String>()
    fun requireAvailable(resource: String) { admissions += resource }
    fun record(headers: Map<String, String>, status: Int) {}
}
class GitHubTransportRoutesFixture(val httpClient: TestHttp) {
    val scheduler = GitHubRequestScheduler()
    val rateLimits = TestRateLimits()
    private val BASE_URL = "https://api.github.com"
    private val apiOrigins = TestOrigins(BASE_URL)
    private val durableIdentity = "fixture-task"
    private val credential = TestCredential()
    private val jsonParser = Json
    private suspend fun refreshCredential() {}
    private fun requestCredential() = credential
    suspend fun read(path: String, live: Boolean) = withContext(GitHubDispatchAccounting(live)) { getGitHubApi(BASE_URL + path) }
    suspend fun write(path: String) = writeGitHubApi(BASE_URL + path, HttpMethod.Post, JsonObject(emptyMap()))
''' + methods + '\n}\n'
(OUT / 'TransportMethods.kt').write_text(fixture)
(OUT / 'NetworkBoundary.kt').write_text('''package dev.chungjungsoo.gptmobile.data.network
import java.io.IOException
class PrivateMetadataDenied : IOException()
fun Throwable.isLocalPrivacyPolicyRejection(): Boolean = generateSequence(this) { it.cause }.take(16).any { it is PrivateMetadataDenied }
''')
(OUT / 'GitHubBoundary.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.*

class TestStatus(val value: Int) { fun isSuccess() = value in 200..299 }
class GitHubBoundedResponse(val text: String = "{}", code: Int = 200) {
    val status = TestStatus(code)
    val headers = emptyMap<String, String>()
    suspend fun bodyAsText() = text
}
class GitHubRequestRejected(val status: Int, message: String) : IllegalStateException(message)
class GitHubCooldownActive : IllegalStateException()
object GitHubWorkspaceClient { const val API_VERSION = "fixture" }
object GitHubRepositoryStateStore { fun digest(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) } }
object GitHubMutationAttempts { fun dispatched() {}; fun rejected() {} }
object GitHubApiContract { fun headers(version: String, transport: String, get: (String) -> String?) = JsonObject(emptyMap()) }
internal object GitHubTransportRecovery { const val MAX_WAIT_MILLIS = 30_000L }
internal class GitHubDispatchAccounting(val forceLiveReads: Boolean = false) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<GitHubDispatchAccounting> {
        suspend fun started(mutation: Boolean, path: String): String? = null
        suspend fun responded(mutation: Boolean, status: Int, requestId: String?, serverRequestId: String?, apiObservation: JsonObject) {}
    }
    fun bindRetryAllowance(value: GitHubRetryAllowance.OperationScope?) { check(value == null) }
    fun completeReadRetry(scope: GitHubReadRetry.Scope, recovered: Boolean) {}
}
internal class GitHubRetryAllowance {
    class OperationScope : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<OperationScope>
        fun observed(target: String, status: Int, claim: Int?) { error("Durable retry allowance is outside this host scope") }
        fun retainCooldown(wait: Long) { error("Durable retry allowance is outside this host scope") }
        fun defer(wait: Long) { error("Durable retry allowance is outside this host scope") }
    }
}
''')
(OUT / 'GitHubTransportRoutesTest.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTransportRoutesFixture
import dev.chungjungsoo.gptmobile.data.agent.tool.TestHttp
import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GitHubTransportRoutesTest {
    @Test fun nativeLiveAndSharedCiFailuresKeepCoreReadsAvailable() = runTest {
        for (live in listOf(false, true)) {
            var coreRequests = 0
            val fixture = GitHubTransportRoutesFixture(TestHttp { url, _ ->
                if ("/actions/" in url) throw UnknownHostException("api.github.com")
                coreRequests++
                GitHubBoundedResponse()
            })
            repeat(3) { assertTrue(runCatching { fixture.read("/repos/search/workflow/actions/runs", live) }.isFailure) }
            assertEquals("OPEN", fixture.scheduler.metrics()["circuits"]!!.jsonObject["actions"]?.jsonObject?.get("state")?.jsonPrimitive?.content)
            assertEquals(200, fixture.read("/repos/search/workflow/issues/17", live).status.value)
            assertEquals(1, coreRequests)
            assertEquals("core", fixture.rateLimits.admissions.last())
        }
    }
    @Test fun nativeWritesRespectActionsCircuitWithoutBlockingCoreWrites() = runTest {
        var posts = 0
        val fixture = GitHubTransportRoutesFixture(TestHttp { _, request ->
            if (request.method.value == "GET") throw UnknownHostException("api.github.com")
            posts++
            GitHubBoundedResponse(code = 201)
        })
        repeat(3) { assertTrue(runCatching { fixture.read("/repos/o/r/actions/runs", false) }.isFailure) }
        assertTrue(runCatching { fixture.write("/repos/o/r/actions/runs/7/rerun") }.exceptionOrNull() is GitHubRequestCircuit.Open)
        assertEquals(0, posts)
        assertEquals(201, fixture.write("/repos/o/r/issues/17/comments").status.value)
        assertEquals(1, posts)
    }
    @Test fun searchHealthComesFromEndpointNotQueryText() = runTest {
        val fixture = GitHubTransportRoutesFixture(TestHttp { url, _ ->
            if (url.startsWith("https://api.github.com/search/")) throw UnknownHostException("api.github.com")
            GitHubBoundedResponse()
        })
        repeat(3) { assertTrue(runCatching { fixture.read("/search/issues?q=workflow", true) }.isFailure) }
        assertEquals("OPEN", fixture.scheduler.metrics()["circuits"]!!.jsonObject["search"]?.jsonObject?.get("state")?.jsonPrimitive?.content)
        assertEquals(200, fixture.read("/repos/search/workflow/issues/17", true).status.value)
        assertEquals("core", fixture.rateLimits.admissions.last())
    }
}
''')
catalog_call, engineering_call = [
    next(line.strip().removeprefix('return ').removesuffix(' {')
         for line in (ROOT / path).read_text().splitlines() if 'scheduler.execute' in line)
    for path in routing_paths
]
if options.baseline_control:
    catalog_call = catalog_call.replace('scheduler.executeForPath(path, key = ', 'scheduler.execute(')
    engineering_call = engineering_call.replace('scheduler.executeForPath(path, key = ', 'scheduler.execute(')
(OUT / 'AdditionalRoutes.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github

class GitHubAdditionalTransportRoutesFixture {
    val scheduler = GitHubRequestScheduler()
    suspend fun catalog(path: String, immutable: Boolean, block: suspend () -> String): String {
        val key = "build-catalog:$path:run-attempt"
        return ''' + catalog_call + ''' { block() }
    }
    suspend fun engineering(path: String, method: String, readOnlyHealthQuery: Boolean, block: suspend () -> String): String {
        val key = "https://api.github.com:credential:$method:$path"
        return ''' + engineering_call + ''' { block() }
    }
}
''')
(OUT / 'GitHubAdditionalTransportRoutesTest.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github

import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GitHubAdditionalTransportRoutesTest {
    @Test fun catalogMutableRunsAndImmutableArtifactFailuresPreserveCoreReads() = runTest {
        for (immutable in listOf(false, true)) {
            val fixture = GitHubAdditionalTransportRoutesFixture()
            repeat(3) {
                assertTrue(runCatching {
                    fixture.catalog("/repos/search/workflow/actions/runs/7/artifacts", immutable) { throw UnknownHostException("api.github.com") }
                }.isFailure)
            }
            assertEquals("OPEN", fixture.scheduler.metrics()["circuits"]!!.jsonObject["actions"]?.jsonObject?.get("state")?.jsonPrimitive?.content)
            assertEquals("releases", fixture.catalog("/repos/search/workflow/releases", false) { "releases" })
        }
    }
    @Test fun engineeringGraphQlHealthKeepsCoreRequestsIndependentAndCannotAdmitWritesWhileOpen() = runTest {
        val fixture = GitHubAdditionalTransportRoutesFixture()
        repeat(3) {
            assertTrue(runCatching {
                fixture.engineering("/graphql", "POST", true) { throw UnknownHostException("api.github.com") }
            }.isFailure)
        }
        assertEquals("OPEN", fixture.scheduler.metrics()["circuits"]!!.jsonObject["graphql"]?.jsonObject?.get("state")?.jsonPrimitive?.content)
        assertEquals("branch", fixture.engineering("/repos/search/workflow/branches/main", "GET", false) { "branch" })
        var writes = 0
        assertTrue(runCatching { fixture.engineering("/graphql", "POST", false) { writes++; "unexpected" } }.exceptionOrNull() is GitHubRequestCircuit.Open)
        assertEquals(0, writes)
    }
}
''')
lock = json.loads((DEPS / 'pinned-sha256.json').read_text())
verification = ET.parse(ROOT / 'gradle/verification-metadata.xml')
for artifact in verification.findall('.//{*}artifact'):
    digest = artifact.find('{*}sha256')
    if artifact.attrib.get('name') == 'kotlinx-coroutines-test-jvm-1.11.0.jar' and digest is not None:
        lock[artifact.attrib['name']] = digest.attrib['value']
jars = [DEPS / name for name in lock if name != 'ktlint.jar']
for path in jars:
    assert hashlib.sha256(path.read_bytes()).hexdigest() == lock[path.name], path
classpath = os.pathsep.join(map(str, sorted(jars)))
target = OUT / ('baseline.jar' if options.baseline_control else 'fixed.jar')
sources = [ROOT / p for p in files] + list(OUT.glob('*.kt'))
compile_result = subprocess.run(['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(target), *map(str, sources)], text=True, capture_output=True, timeout=300)
(OUT / (target.stem + '-compile.log')).write_text(compile_result.stdout + compile_result.stderr)
if compile_result.returncode:
    print(compile_result.stdout + compile_result.stderr)
    sys.exit(compile_result.returncode)
classes = ['GitHubRequestCircuitTest', 'GitHubRequestSchedulerStressTest', 'GitHubTransportRoutesTest', 'GitHubAdditionalTransportRoutesTest']
cases = [name for path in sources for name in re.findall(r'@Test\s+fun (\w+)\(', path.read_text())]
assert cases and len(cases) == len(set(cases)), 'Expected distinct host cases'
result = subprocess.run(['java', '-Xmx256m', '-cp', str(target) + os.pathsep + classpath, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.github.' + n for n in classes]], text=True, capture_output=True, timeout=60)
(OUT / (target.stem + '-junit.log')).write_text(result.stdout + result.stderr)
if result.returncode == 0:
    assert f'OK ({len(cases)} tests)' in result.stdout, 'Incomplete host execution'
assert before == {path: hashlib.sha256((ROOT / path).read_bytes()).hexdigest() for path in files + [tool_path, RUNNER] + routing_paths + android_tests}, 'Sources changed during validation'
receipt = {'schema': 'github.native-transport-routes.host.v1', 'compiled_files': files, 'extracted_methods': ['GitHubTool.writeGitHubApi', 'GitHubTool.getGitHubApi'], 'extracted_admissions': routing_paths, 'android_tests_not_executed': android_tests, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(), 'scope': 'Complete production scheduler, circuit, retry loop and network classification plus exact native GitHubTool transport method extraction and BuildCatalog/EngineeringApi scheduler admission expressions. Synthetic HTTP, authentication/cache/accounting boundaries; no Android, live network, durable retry-ledger, catalog parsing or engineering quota execution.', 'source_hashes': before, 'fixture_hashes': {str(p.name): hashlib.sha256(p.read_bytes()).hexdigest() for p in OUT.glob('*.kt')}, 'dependencies': {p.name: lock[p.name] for p in jars}, 'test_cases': cases, 'junit_output': result.stdout, 'exit_code': result.returncode, 'baseline_control': options.baseline_control}
(OUT / (target.stem + '-receipt.json')).write_text(json.dumps(receipt, indent=2) + '\n')
print(result.stdout + result.stderr)
sys.exit(result.returncode)
