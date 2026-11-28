from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import sys

args = argparse.ArgumentParser()
args.add_argument('--out', default='baseline')
args.add_argument('--mutation', choices=['full-to-sample', 'ignore-sample'])
opt = args.parse_args()
repo = Path('/workspace/scratch/9c78770f08b5/implementation-intelligence-pagination-cc')
root = Path(__file__).parent / opt.out
src = root / 'sources'
src.mkdir(parents=True, exist_ok=True)
for file in src.glob('*.kt'):
    file.unlink()
deps = Path('/workspace/scratch/a172372ea80c/validation/deps')
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}

def read(path):
    value = (repo / path).read_bytes()
    hashes[path] = hashlib.sha256(value).hexdigest()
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

if opt.mutation:
    path = src / 'GitHubChecklistScope.kt'
    text = path.read_text()
    target = 'fun exhaustive(task: String): Boolean {'
    replacement = target + ('\n        if (task == "Test all GitHub tools") return false' if opt.mutation == 'full-to-sample' else '\n        if ("smoke test" in task || "pagination=sample" in task || "sampled pagination" in task) return true')
    assert text.count(target) == 1
    path.write_text(text.replace(target, replacement))

compiler = [deps / (n + '.jar') for n in ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-script-runtime-2.4.20', 'kotlin-reflect-1.6.10', 'kotlinx-coroutines-core-jvm-1.11.0', 'annotations-13.0']]
cp = [deps / (n + '.jar') for n in ['kotlin-stdlib-2.4.20', 'annotations-13.0', 'kotlinx-serialization-json-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0', 'junit-4.13.2', 'hamcrest-core-1.3']]
cmd = [java, '-Xmx750m', '-cp', ':'.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', ':'.join(map(str, cp)), '-d', str(root / 'tests.jar')] + list(map(str, sorted(src.glob('*.kt'))))
result = subprocess.run(cmd, capture_output=True, text=True)
(root / 'compile.log').write_text((result.stdout + result.stderr).rstrip() + '\n')
manifest = {'intake_sha': 'cc491a3b43ff1ff4d8bcec2cbd75b1d2bacf546f', 'source_sha256': hashes, 'whole_sources_and_tests': whole, 'declaration_slices': slices, 'ports': ports, 'compile_exit': result.returncode, 'mutation': opt.mutation,
            'source_git_blobs': {p: subprocess.check_output(['git', 'hash-object', str(repo / p)], text=True).strip() for p in hashes},
            'compiled_source_sha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(src.glob('*.kt'))},
            'scope': 'Whole native pagination boundary, query/identity/projection/scope implementations and two complete test classes; exact checklist continuation/retained-recipe/budget/schema/authorization methods. Actual JSON, JVM and assertions. Explicit unused and throwing ports listed. No Android/HTTP/whole AgentRunner, entire Checklist or transport qualification.'}
print('compile', result.returncode, flush=True)
if result.returncode:
    print((root / 'compile.log').read_text(), flush=True)
else:
    classes = ['dev.chungjungsoo.gptmobile.data.github.' + n for n in ['GitHubCommitPaginationRecoveryTest', 'GitHubChecklistScopeTest']]
    result = subprocess.run([java, '-ea', '-Xmx400m', '-cp', ':'.join(map(str, [root / 'tests.jar'] + cp)), 'org.junit.runner.JUnitCore', *classes], capture_output=True, text=True)
    (root / 'junit.log').write_text((result.stdout + result.stderr).rstrip() + '\n')
    manifest['test_classes'] = classes
    manifest['junit_exit'] = result.returncode
    print((root / 'junit.log').read_text(), flush=True)
(root / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
sys.exit(result.returncode)
