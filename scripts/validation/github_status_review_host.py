#!/usr/bin/env python3
"""Execute the complete current GitHub status planner and evidence evaluator against source-bound JVM regressions."""
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--deps', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--revision')
args = parser.parse_args()
repo = args.repo.resolve()
out = args.out.resolve()
if out == repo or repo in out.parents:
    parser.error('--out must be outside the checkout')
if out.exists() and (not out.is_dir() or any(out.iterdir())):
    parser.error('Preserve prior evidence by choosing a new or empty output directory')
src = out / 'sources'
src.mkdir(parents=True, exist_ok=False)
hashes, whole, slices, ports = {}, [], [], {}

def read(path):
    value = subprocess.check_output(['git', 'show', args.revision + ':' + path], cwd=repo, text=True) if args.revision and not path.startswith('app/src/test/') else (repo / path).read_text()
    hashes[path] = hashlib.sha256(value.encode()).hexdigest()
    return value

helpers = 'docs/repairs/evidence/github-conformance-delivery-search-2026-11-28/conformance-and-fixtures/helpers.py'
exec(compile(read(helpers), helpers, 'exec'))
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'

def obj(name, selectors, package='github', imports=''):
    path = base + package.replace('.', '/') + '/' + name + '.kt'
    part(path, name + '.kt', lambda s: header(package) + imports + '\ninternal object ' + name + ' {\n' + '\n'.join(f(s) for f in selectors) + '\n}\n', 'Exact production declarations; unrelated owner functions are excluded.')

for name in ('github/GitHubTurnOutcome', 'github/GitHubCollectionWindow', 'github/GitHubMovingCheckList', 'github/EffectiveBranchPolicy',
             'github/GitHubSettledAttempt', 'agent/ToolContractFingerprint'):
    add(base + name + '.kt')
for name in ['github/GitHubEvidenceOrigin', 'github/GitHubStatusRequest', 'github/GitHubStatusEvidence', 'github/GitHubStatusPolicyEvidence', 'github/GitHubInventoryQuery', 'github/GitHubPullRequestQuery', 'agent/GitHubActionSchema', 'agent/CompiledToolContract', 'agent/ReplayJsonBytes', 'agent/ReplayUtf8', 'context/ToolSchemaDocumentation']:
    add(base + name + '.kt')
part(base + 'agent/AgentContracts.kt', 'AgentContracts.kt', lambda s: header('agent') + 'sealed interface ProviderEvent {\n' + between(s, '    data class ToolCall(', '    data class ToolResult(') + '}\n' + between(s, 'data class AgentToolWorkflowLink(', 'data class AgentToolResult('), 'Exact tool call and definition DTOs.')
part(base + 'agent/AgentContractValidation.kt', 'AgentContractVersion.kt', lambda s: header('agent') + between(s, 'data class AgentContractVersion', '/** Shared by direct'), 'Exact contract version DTO.')
port('UnusedDtoPorts.kt', header('agent') + 'typealias ProviderToolInvocation = Unit\ntypealias ProviderWireEvidence = Unit\n', 'Unused nullable diagnostic DTO fields only. No provider, tool execution or persistence behavior is replaced.')
obj('ToolArgumentValidator', [lambda s: line(s, 'fun errors(arguments:'), lambda s: s[s.index('    private fun validate('):s.rfind('\n}')]], 'agent')
obj('GitHubOperationTool', [lambda s: line(s, 'val names ='), lambda s: line(s, 'fun operationName('), lambda s: block(s, 'fun definition('),
                            lambda s: block(s, 'private fun searchAction('),
                            lambda s: block(s, 'fun immutableRead('), lambda s: block(s, 'fun nativeArguments(')], 'agent.tool', 'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\nimport dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\nimport dev.chungjungsoo.gptmobile.data.agent.AgentToolWorkflowLink\n')
obj('GitHubOperationArguments', [lambda s: between(s, '    fun exclusiveSavedViewAlternatives(', '    enum class ReadRule')], 'agent.tool')
obj('GitHubResultViews', [lambda s: line(s, 'val QUERY_OPERATIONS =')], 'agent.tool')
obj('GitHubSavedEvidenceQuery', [lambda s: line(s, 'private const val MAX_POINTER_CHARACTERS'), lambda s: block(s, '    fun schema('), lambda s: block(s, '    private fun pointerSchema(')], 'agent.tool')
obj('GitHubCollaboration', [lambda s: between(s, '    val prActions', '    suspend fun')])
obj('GitHubIssueManagement', [lambda s: between(s, '    val nativeActions', '    fun validate(')])
obj('GitHubOwnedFixtures', [lambda s: line(s, 'const val PLAN =')])
obj('GitHubCiFixture', [lambda s: line(s, 'const val PATH ='), lambda s: line(s, 'const val DEFINITION_SHA256 ='), lambda s: line(s, 'const val DEFINITION_BLOB_SHA ='), lambda s: block(s, 'fun planSchema(')])
part(base + 'github/GitHubOperationFamily.kt', 'GitHubOperationFamily.kt', lambda s: header('github') + between(s, 'internal fun String.githubOperationFamily', 'internal fun String.isGatewayRepositoryTool'), 'Exact native operation family resolver.')
obj('GitHubActionIdentity', [lambda s: between(s, '    val prListDefaults =', '    fun bind(')])
obj('GitHubSearchArguments', [lambda s: line(s, 'const val DEFAULT_NEW_BLOBS =')])
obj('GitHubInspection', [lambda s: line(s, 'val issueSearchQualifier =')])
obj('GitHubResultProjection', [lambda s: line(s, 'const val CHECK_COLUMNS ='), lambda s: block(s, 'fun checkDetails(')])
obj('GitHubTransportRecovery', [lambda s: between(s, '    val codes =', '    fun waitBlocker'), lambda s: block(s, '    fun provenNoMutation('), lambda s: block(s, '    fun retryable('), lambda s: block(s, '    fun retryAt('), lambda s: line(s, 'private fun JsonObject.text(')])
obj('GitHubTaskContinuity', [lambda s: line(s, 'private val workspaceHeader'), lambda s: line(s, 'fun request(text:')])
obj('GitHubEvidenceBook', [lambda s: line(s, 'fun digest(value: String)')], imports='import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\n')
# Include the actual status renderer, receipt checks, inventory and coverage logic.
# Echo every selected scalar into the host view, so a leaked repository is observable.
# The generic prose renderer and unrelated source excerpts cannot grant verification.
obj('GitHubEvidencePolicy', [
    lambda s: between(s, '    const val MAX_AGE_MS', '    private fun historicalReview('),
    lambda s: between(s, '    fun facts(', '    /** An explicit limitation'),
    lambda s: between(s, '    fun status(', '    private fun asOf('),
    lambda s: line(s, 'private fun display(value:'),
    lambda s: line(s, 'private fun safe(value:'),
    lambda s: line(s, 'internal fun JsonObject.string(')
], imports='import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n')
port('StatusDisplayPorts.kt', header('github') + """
internal fun render(answer: JsonObject, receipts: Map<String, JsonObject>, now: Long, epoch: Long, task: String, includeRemainingWork: Boolean) =
    ("Status\\n" + answer.toString()) to JsonObject(emptyMap())
internal object GitHubAnswerPresentation {
    fun remainingWork(outcome: JsonObject) = outcome["remaining_requirements"].toString()
}
internal object GitHubAcceptanceContract {
    fun json(task: String, criteria: List<String>) = JsonArray(criteria.map(::JsonPrimitive))
}
internal object GitHubEvidenceExcerpts {
    fun collect(receipt: JsonObject): Map<String, JsonObject> = emptyMap()
    fun pinnedSource(receipt: JsonObject, pointer: String) = false
}
""", 'Presentation and contract DTOs only. No excerpt or clock exception. No authorization, outcome or coverage defaults.')
obj('GitHubRequestCompletion', [lambda s: line(s, 'fun id(requirement:')])
obj('GitHubAuthorizedCatalog', [lambda s: line(s, 'const val TOOL')])
obj('GitHubSemanticSummary', [lambda s: between(s, '    internal fun data(', '    private fun JsonObject.text(')])
part(base + 'github/GitHubLookupRoute.kt', 'GitHubLookupRoute.kt', lambda s: header('github') + between(s, 'internal enum class GitHubLookupRoute', '    /** Match an admitted facade') + between(s, '    data class Request(', '/** An ordinary chat'), 'Exact native lookup route enum and request parser; official MCP matching excluded.')
part(base + 'github/GitHubQuickWorkflow.kt', 'GitHubQuickWorkflow.kt', lambda s: header('github') + line(s, 'data class GitHubQuickWorkflow(') + '\n    companion object {\n        val defaults = listOf(\n' + line(s, 'GitHubQuickWorkflow("status",').rstrip(',') + '\n        )\n    }\n}\n', 'Exact repository-health preset DTO and status preset.')
obj('GitHubPolicyResponseObservation', [lambda s: line(s, 'private const val SCHEMA ='), lambda s: between(s, '        private val endpoints =', '        fun capture('), lambda s: s[s.index('        fun policyFields('):s.rfind('\n    }')]])
add(tests + 'GitHubStatusPlanningBudgetTest.kt')

names = [
    'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
    'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
    'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
    'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
    'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar',
    'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'annotations-23.0.0.jar'
]
dependencies = [args.deps / name for name in names]
metadata = repo / 'gradle/verification-metadata.xml'
hashes['gradle/verification-metadata.xml'] = hashlib.sha256(metadata.read_bytes()).hexdigest()
manifest = ET.parse(metadata)
pins = {}
for jar in dependencies:
    approved = {item.get('value') for item in manifest.findall(f".//{{*}}artifact[@name='{jar.name}']/{{*}}sha256")}
    actual = hashlib.sha256(jar.read_bytes()).hexdigest()
    if actual not in approved:
        raise SystemExit('Repository-pinned dependency mismatch: ' + jar.name)
    pins[jar.name] = actual
cp = ':'.join(str(p.resolve()) for p in dependencies)
plugin = args.deps.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'
command = ['java', '-Xmx768m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-Xplugin=' + str(plugin), '-classpath', cp, '-d', str(out / 'tests.jar')] + [str(p) for p in sorted(src.glob('*.kt'))]
result = subprocess.run(command, capture_output=True, text=True)
(out / 'compile.log').write_text(result.stdout + result.stderr)
receipt = {'head': subprocess.check_output(['git', 'rev-parse', args.revision or 'HEAD'], cwd=repo, text=True).strip(), 'production_revision': args.revision, 'test_overlay': True, 'whole': whole, 'slices': slices, 'ports': ports, 'source_hashes': hashes, 'compile_exit': result.returncode, 'dependency_hashes': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in dependencies}, 'limits': 'Complete current status planner, evidence evaluator and actual action schemas. Host JVM behavior only; no Android, HTTP, provider, persistence, physical device or live GitHub execution.'}
print(result.stdout + result.stderr)
if result.returncode == 0:
    result = subprocess.run(['java', '-ea', '-Xmx512m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubStatusPlanningBudgetTest'], capture_output=True, text=True)
    (out / 'junit.log').write_text(result.stdout + result.stderr)
    receipt['junit_exit'] = result.returncode
    print(result.stdout + result.stderr)
receipt['runner_sha256'] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
receipt['working_tree_source_hashes'] = args.revision is None
receipt['tests'] = int(match.group(1)) if (match := re.search(r'OK \((\d+) tests?\)', result.stdout)) else None
receipt['status'] = 'PASSED' if result.returncode == 0 else 'FAILED'
if args.revision is None:
    receipt['inputs_unchanged'] = all(hashlib.sha256((repo / path).read_bytes()).hexdigest() == digest for path, digest in hashes.items())
    if not receipt['inputs_unchanged']:
        receipt['status'] = 'SOURCE_CHANGED'
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(result.returncode if receipt['status'] != 'SOURCE_CHANGED' else 1)
