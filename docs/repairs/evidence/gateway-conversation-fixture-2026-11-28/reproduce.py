from pathlib import Path
import hashlib
import json
import re
import subprocess
import sys

repo = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else Path(__file__).resolve().parents[4]
root = Path(sys.argv[2]).resolve() if len(sys.argv) > 2 else Path.cwd() / 'gateway-conversation-fixture-host-results'
src = root / 'sources'
src.mkdir(parents=True, exist_ok=True)
deps = Path('/workspace/scratch/a172372ea80c/validation/deps')
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes = {}


def read(path):
    value = (repo / path).read_bytes()
    hashes[path] = hashlib.sha256(value).hexdigest()
    return value.decode()


def block(value, needle):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*',
                    lambda match: ''.join('\n' if char == '\n' else ' ' for char in match[0]), value)
    begin = value.index(needle)
    brace = masked.index('{', begin)
    index, depth = brace + 1, 1
    while depth:
        depth += (masked[index] == '{') - (masked[index] == '}')
        index += 1
    return value[begin:index]


github_header = 'package dev.chungjungsoo.gptmobile.data.github\nimport dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig\n'
config = read(base + 'network/ProviderRequestConfig.kt')
(src / 'ProviderRequestConfig.kt').write_text(config)
route = read(base + 'github/GatewayJobRepository.kt')
route_slice = route[route.index('internal data class GatewayJobRoute'):route.index('internal data class GatewayCachedConversations')]
(src / 'GatewayJobRoute.kt').write_text(github_header + route_slice)
identity = read(base + 'github/EngineeringGatewayConnection.kt')
models = read(base + 'github/GatewayJobModels.kt')
scope = models[models.index('internal data class GatewayScopeIdentity'):models.index('@Serializable', models.index('internal data class GatewayScopeIdentity'))]
(src / 'Identity.kt').write_text(github_header + 'import kotlinx.serialization.SerialName\n' + scope + '\n' + block(identity, 'internal fun ProviderRequestConfig.withGatewayIdentity') + '\n' + block(models, 'internal fun requireGatewayIdentity') + '\n')

ports = {
    'RepositoryPort.kt': github_header + 'class GatewayJobRepository { internal suspend fun originalRoute(profileUid: String, endpoint: String): GatewayJobRoute = error("mocked method") }\n',
    'AgentPort.kt': 'package dev.chungjungsoo.gptmobile.data.agent\nclass ToolDefinitionsRejectedException(message: String): RuntimeException(message)\n',
    'FreeProviderPort.kt': 'package dev.chungjungsoo.gptmobile.data.model\nclass FreeAiProvider(val isRetired: Boolean=false, val chatCompletionsUrl: String="", val acceptsUserToken: Boolean=false, val displayName: String="") { companion object { fun fromApiUrl(url: String): FreeAiProvider? = null } }\n',
    'NvidiaPort.kt': 'package dev.chungjungsoo.gptmobile.data.nvidia\nobject NvidiaEndpoints { fun normalize(url:String)=url }\n',
    'ReceiptPort.kt': 'package dev.chungjungsoo.gptmobile.data.openrouter.account\nclass OpenRouterReceiptContext\n',
    'ContextPort.kt': 'package dev.chungjungsoo.gptmobile.data.context\nclass PlannedContextCapacity\nenum class ReasoningMode { AUTO }\n',
    'FreePort.kt': 'package dev.chungjungsoo.gptmobile.data.free\nclass FreeModelOption\nclass FreeRequestDiagnostics\n',
}
for name, code in ports.items():
    (src / name).write_text(code)

fixture = read('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayConversationRepositoryTest.kt')
member_setup = next(line.strip() for line in fixture.splitlines() if 'coEvery { jobs.originalRoute("profile", route.endpoint) } returns route' in line)
invalid_setup = next((line.strip() for line in fixture.splitlines() if 'coEvery { jobs.originalRoute("profile", route.endpoint, "gateway", "owner") } returns route' in line), '')
tests = '''
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayConversationFixtureBoundaryTest {
    @Test fun actualFixtureResolvesIdentityWithoutMockHeaderIterators() = runBlocking {
        val jobs = mockk<GatewayJobRepository>()
        val config = ProviderRequestConfig("http://192.168.1.9:8090", null, profileUid = "profile").withGatewayIdentity(GatewayScopeIdentity("gateway", "owner"))
        val route = GatewayJobRoute("profile", config.apiUrl.trimEnd('/'), config)
        MEMBER_SETUP
        INVALID_SETUP
        val resolved = jobs.originalRoute("profile", route.endpoint, "gateway", "owner")
        assertEquals(config, resolved.config)
        assertEquals("gateway", resolved.config.extraHeaders["X-Gateway-Installation-ID"])
        assertEquals("owner", resolved.config.extraHeaders["X-Gateway-Principal-ID"])
        coVerify(exactly = 1) { jobs.originalRoute("profile", route.endpoint) }
    }
}
'''.replace('MEMBER_SETUP', member_setup).replace('INVALID_SETUP', invalid_setup)
(src / 'GatewayConversationFixtureBoundaryTest.kt').write_text(github_header + tests)
compiler = [deps / (name + '.jar') for name in ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-script-runtime-2.4.20', 'kotlin-reflect-1.6.10', 'kotlinx-coroutines-core-jvm-1.11.0', 'annotations-13.0']]
cp = [deps / (name + '.jar') for name in ['kotlin-stdlib-2.4.20', 'kotlin-reflect-1.6.10', 'annotations-13.0', 'kotlinx-coroutines-core-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0', 'junit-4.13.2', 'hamcrest-core-1.3', 'mockk-jvm-1.14.11', 'mockk-core-jvm-1.14.11', 'mockk-dsl-jvm-1.14.11', 'mockk-agent-api-jvm-1.14.11', 'mockk-agent-jvm-1.14.11', 'byte-buddy-1.17.7', 'byte-buddy-agent-1.17.7', 'objenesis-3.3']]
command = [java, '-Xmx600m', '-cp', ':'.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', ':'.join(map(str, cp)), '-d', str(root / 'tests.jar'), *map(str, src.glob('*.kt'))]
result = subprocess.run(command, capture_output=True, text=True)
mode = 'baseline' if invalid_setup else 'fixed'
(root / f'{mode}-compile.log').write_text(result.stdout + result.stderr)
print('compile', result.returncode, flush=True)
if not result.returncode:
    result = subprocess.run([java, '-javaagent:' + str(deps / 'byte-buddy-agent-1.17.7.jar'), '-Xmx350m', '-ea', '-cp', ':'.join(map(str, [root / 'tests.jar'] + cp)), 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GatewayConversationFixtureBoundaryTest'], capture_output=True, text=True)
    (root / f'{mode}-junit.log').write_text(result.stdout + result.stderr)
print(result.stdout + result.stderr, flush=True)
receipt = {'mode': mode, 'base_sha': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(), 'source_sha256': hashes, 'compiled_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in src.glob('*.kt')}, 'ports': list(ports), 'exit': result.returncode, 'scope': 'MockK1.14.11 reproduction using complete real ProviderRequestConfig and exact current originalRoute/withIdentity/withGatewayIdentity source, and fixture stubbing copied from the current repository test. Repository member is an explicit mocked port; Room and the full two Android conversation scenarios are not executed by this host harness.'}
(root / f'{mode}-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
sys.exit(result.returncode)
