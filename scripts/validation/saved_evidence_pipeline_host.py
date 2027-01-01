#!/usr/bin/env python3
"""Exercise native saved-page binding, replay progress and batching on the JVM.

Compiles whole ResultViews, SourcePages, SavedEvidence, SavedReadProgress,
CiReadProgress, ReplayRecovery, SavedPageReading and InvestigationProgress owners.
Operation definitions, cursor schema validation, replay classification, payload
fingerprints and result measurement are exact source declarations. Optional
semantic display summaries, non-CI planning, privacy-off mode, unused batch journal and Android DTOs are
explicit ports; no port supplies source identity, a cursor, range coverage or
delivery proof. AgentRunner admission and the Android/provider stack await CI.
"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--dependencies', type=Path, required=True)
p.add_argument('--out', type=Path, required=True)
a = p.parse_args()
root = Path(__file__).resolve().parents[2]
a.out.mkdir(parents=True, exist_ok=True)
src = a.out / 'source'
src.mkdir()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': __doc__, 'whole': {}, 'slices': {}, 'ports': {}}


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def whole(path):
    raw = (root / path).read_bytes()
    (src / Path(path).name).write_bytes(raw)
    receipt['whole'][path] = sha(raw)


def sliced(path, result, name=None):
    (src / (name or Path(path).name)).write_text(result)
    receipt['slices'][path] = {'source_sha256': sha((root / path).read_bytes()), 'compiled_sha256': sha(result.encode())}


def port(name, text, scope):
    (src / name).write_text(text)
    receipt['ports'][name] = {'sha256': sha(text.encode()), 'scope': scope}


header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'
for name in ['agent/AgentContracts', 'agent/IntelligenceEffort', 'context/ProfileReasoningPreference', 'context/TextTokenEstimate', 'agent/ReplayUtf8', 'agent/ReplayJsonBytes', 'agent/ProviderToolReplay', 'agent/ToolContractFingerprint', 'agent/CompiledToolContract', 'agent/GitHubActionSchema', 'context/ToolSchemaDocumentation', 'agent/GitHubInvocationReceipt', 'agent/ToolReplayEnvelopeBudget', 'agent/SavedViewRecoveryBatch', 'github/GitHubPatchEvidence', 'agent/ModelCredentialProjection', 'agent/GitHubSavedEvidence', 'agent/GitHubSavedReadProgress', 'agent/GitHubSavedPageRange', 'agent/GitHubCiReadProgress', 'agent/GitHubSavedPageRecoveryMemory', 'agent/GitHubReplayRecovery', 'agent/SavedPageReading', 'agent/SavedPageReadingIntegrity', 'agent/SavedPageDeterministicNotes', 'agent/ToolResultDeliveryProof', 'agent/GitHubInvestigationProgress', 'agent/tool/GitHubResultViews', 'agent/tool/GitHubSourcePages', 'agent/tool/GitHubSavedEvidenceQuery', 'agent/tool/GitHubSavedFragments', 'agent/tool/SavedJsonTextWindow', 'agent/tool/SavedQueryMatchWindow']:
    whole(base + name + '.kt')
for name in ['agent/GitHubChecklistReadProgress', 'agent/GitHubReadPrerequisiteProgress', 'agent/GitHubGraphReadProgress', 'agent/ResponseDetail', 'github/GitHubRequestMaterial', 'agent/GitHubDeliveredPage', 'github/GitHubReviewObservation', 'github/GitHubInventoryQuery', 'github/GitHubPullRequestQuery']:
    whole(base + name + '.kt')
whole(test + 'agent/tool/GitHubResultViewsContinuationTest.kt')
whole(test + 'agent/tool/GitHubSavedEvidenceQueryTest.kt')
whole(test + 'github/GitHubLatestPullSelectionTest.kt')
for name in ['GitHubSavedEvidencePipelineTest', 'GitHubSavedReadProgressTest', 'GitHubIssueInventoryProgressTest']:
    whole(test + 'agent/' + name + '.kt')

boundary_path = 'scripts/validation/intelligence_execution_host.py'
tree = ast.parse((root / boundary_path).read_text())
main = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'main')
definition = next(node.value for node in main.body if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'ports' for t in node.targets))
ports = eval(compile(ast.Expression(definition), boundary_path, 'eval'), {'header': header})
receipt['boundary_source_sha256'] = sha((root / boundary_path).read_bytes())
for name, code in ports.items():
    if name.startswith('Unused'):
        if name == 'UnusedAgentDtos.kt':
            code = code.replace('class ProviderToolInvocation\n', '').replace('class ProviderWireEvidence\n', '')
        if name == 'UnusedNetworkDtos.kt':
            code += 'class ProviderReportedCharge\n'
        port(name, code, 'Unused provider/Android DTO shape; no fixture invokes its behavior')

path = base + 'context/ReasoningPolicy.kt'
code = (root / path).read_text()
sliced(path, header('context') + 'import kotlinx.serialization.Serializable\n' + code[code.index('@Serializable\nenum class ReasoningMode'):code.index('\n\n@Serializable\nenum class ReasoningTemplateControl')], 'ReasoningMode.kt')
path = base + 'diagnostics/OutputFingerprint.kt'
code = (root / path).read_text()
sliced(path, header('diagnostics') + 'import kotlinx.serialization.Serializable\n' + code[code.index('@Serializable\nenum class OutputOrigin'):code.index('\nprivate val modelIdentifier')], 'OutputLineage.kt')
path = base + 'github/GitHubOperationFamily.kt'
code = (root / path).read_text()
sliced(path, header('github') + code[code.index('internal fun String.githubOperationFamily()'):code.index('\n\ninternal fun String.isGatewayRepositoryTool()')])
path = base + 'github/GitHubActionIdentity.kt'
code = (root / path).read_text()
sliced(path, header('github') + code[code.index('internal object GitHubActionIdentity'):code.index('    fun bind(')] + code[code.index('    fun readKey('):code.index('    private fun string(')] + code[code.index('    private fun ordered('):])
path = base + 'github/GitHubIssueManagement.kt'
code = (root / path).read_text()
sliced(path, header('github') + code[code.index('internal object GitHubIssueManagement'):code.index('    fun validate(')] + '}\n')
path = base + 'github/GitHubCollaboration.kt'
code = (root / path).read_text()
sliced(path, header('github') + code[code.index('internal object GitHubCollaboration'):code.index('    suspend fun execute(')] + '}\n')
path = base + 'github/GitHubReviewComparison.kt'
code = (root / path).read_text()
selection = code[code.index('    internal fun latestOpenPullNumber('):code.index('    private enum class PullSelector')]
text_field = next(line for line in code.splitlines() if 'private fun JsonObject.text(key: String)' in line)
sliced(path, header('github') + 'internal object GitHubReviewComparison {\n' + selection + text_field + '\n}\n')
path = base + 'photos/PhotoGroup.kt'
code = (root / path).read_text()
sliced(path, header('photos') + 'import kotlinx.serialization.Serializable\nimport kotlinx.serialization.Transient\n' + code[code.index('@Serializable\ndata class PhotoGroup'):code.index('/** Correlate only')])
path = base + 'github/GitHubSearchArguments.kt'
code = (root / path).read_text()
sliced(path, header('github') + 'internal object GitHubSearchArguments {\n' + next(line for line in code.splitlines() if 'const val DEFAULT_NEW_BLOBS ' in line) + '\n}\n')
path = base + 'agent/GitHubContinuationMemory.kt'
code = (root / path).read_text()
start = code.index('    fun payload(result: AgentToolResult)')
sliced(path, header('agent') + 'internal object GitHubContinuationMemory {\n' + code[start:code.index('\n    }', start) + 6] + '''
 fun project(exchanges: List<AgentToolExchange>, memory: JsonObject?): List<AgentToolExchange> = error("Continuation notes projection outside fixture")
 fun isRequiredAnnotation(value: JsonObject): Boolean = error("Continuation annotations outside fixture")
}
''')
path = base + 'github/GitHubExecutionJournal.kt'
code = (root / path).read_text()
sliced(path, header('github') + 'internal object GitHubExecutionJournal {\n' + code[code.index('        internal fun canonical('):code.index('        private fun JsonObject.text')] + '}\n')
path = base + 'agent/tool/GitHubOperationTool.kt'
code = (root / path).read_text()
sliced(path, header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal class GitHubOperationTool {\n' + code[code.index('    companion object {'):])
path = base + 'agent/tool/GitHubOperationArguments.kt'
code = (root / path).read_text()
sliced(path, header('agent.tool') + code[code.index('internal object GitHubOperationArguments'):code.index('    enum class ReadRule')] + '}\n')
path = base + 'agent/ToolArgumentValidator.kt'
code = (root / path).read_text()
sliced(path, header('agent') + 'internal object ToolArgumentValidator {\n' + code[code.index('    fun admission('):code.index('    /** Give the model')] + code[code.index('    private fun validate('):])
path = base + 'permissions/GitHubAuthorizationBoundary.kt'
code = (root / path).read_text()
sliced(path, header('permissions') + 'internal object GitHubAuthorizationBoundary {\n' + code[code.index('    fun isReplayableRead('):code.index('    /** Local graph preparation')] + code[code.index('    private fun graphAction('):code.index('    /** Selecting a mutable branch')] + '}\n')
path = base + 'agent/GitHubToolHandoff.kt'
code = (root / path).read_text()
sliced(path, header('agent') + 'import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook\n' + code[code.index('internal data class ToolHandoffReceipt'):code.index('internal object GitHubToolHandoff')])
path = base + 'agent/provider/ProviderToolMessages.kt'
code = (root / path).read_text()
sliced(path, header('agent.provider') + 'import dev.chungjungsoo.gptmobile.data.agent.*\n' + code[code.index('private fun AgentToolResult.withMetadata()'):code.index('private fun AgentToolResult.modelJson()')], 'ProviderModelText.kt')
path = base + 'agent/ToolExchangeCompactor.kt'
code = (root / path).read_text()
methods = code[code.index('    private const val MIN_RESULT_TOKENS'):code.index('    /**\n     * Project result bodies')]
methods += code[code.index('    internal fun callMetadataTokens('):code.index('    /** Stable identity', code.index('    internal fun callMetadataTokens('))] if '    /** Stable identity' in code[code.index('    internal fun callMetadataTokens('):] else code[code.index('    internal fun callMetadataTokens('):code.index('    internal fun duplicateFingerprint(')]
sliced(path, header('agent') + 'import kotlinx.serialization.encodeToString\ninternal object ToolExchangeCompactor {\n' + methods + '}\n')
whole(base + 'agent/ToolObservationRetention.kt')
whole(base + 'agent/ReplayContentEncoding.kt')

path = base + 'github/GitHubCiFixture.kt'
code = (root / path).read_text()
constants = '\n'.join(line for line in code.splitlines() if 'const val' in line and any(('val ' + key + ' ') in line for key in ('PATH', 'DEFINITION_SHA256', 'DEFINITION_BLOB_SHA')))
sliced(path, header('github') + 'internal object GitHubCiFixture {\n' + constants + '\n' + code[code.index('    fun planSchema()'):code.index('    fun dispatch(')] + '}\n')
path = base + 'agent/ToolRoundAdmission.kt'
code = (root / path).read_text()
sliced(path, header('agent') + code[code.index('internal fun boundedJsonBytes('):code.index('/** A provider protocol violation')], 'BoundedJsonBytes.kt')
path = base + 'agent/ToolResultEnvelope.kt'
code = (root / path).read_text()
unknown = next(line for line in code.splitlines() if 'val unknownOutcomeCodes =' in line)
sliced(path, header('agent') + 'internal object ToolResultEnvelope {\n' + unknown + '\n' + code[code.index('    fun element('):code.index('    /** Prefer useful fields')] + '}\n')
path = base + 'github/GitHubSemanticSummary.kt'
code = (root / path).read_text()
data_method = code[code.index('    internal fun data('):code.index('    private fun JsonObject.text', code.index('    internal fun data('))]
optional_summary = """ fun from(operation: String, arguments: JsonObject, source: JsonObject): JsonObject { check(operation in setOf("github_ci", "github_context", "github_issue")); return JsonObject(emptyMap()) }
 fun bounded(value: JsonObject, maxCharacters: Int = 2400): JsonObject = error("Optional semantic summary compaction outside native-page fixture")
"""
sliced(path, header('github') + 'internal object GitHubSemanticSummary {\n' + data_method + optional_summary + '}\n')
receipt['ports']['GitHubSemanticSummary.optional'] = {'sha256': sha(optional_summary.encode()), 'scope': 'Optional display summary omitted; data envelope unwrapping is the exact source method above'}
port('RoutingBoundary.kt', header('agent.tool') + 'internal fun isGitHubTask(task: String): Boolean = error("Broad routing outside CI fixture")\n', 'Unused broad request classifier; operation definitions compile from source')

port('GitHubBoundary.kt', header('github') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
internal object GitHubEvidenceBook { fun digest(value: String) = ReplayUtf8.observe(value).sha256 }
internal object GitHubRepositoryStateStore { fun digest(value: String) = ReplayUtf8.observe(value).sha256 }
internal object GitHubTransportRecovery { val codes = emptySet<String>() }
internal object GitHubOrganizationDiscovery { const val SCHEMA = "github.organization-repositories.v1"; const val ACTION = "organization_repositories" }
internal object GitHubInspection { val issueSearchQualifier: Regex get() = error("Search schema outside CI fixture") }
internal object GitHubCodeResearch { fun matches(task: String): Boolean = error("Broad task routing outside fixture") }
internal object GitHubTestChecklist { fun integration(task: String): Boolean = task == "Test all GitHub tools" }
internal object GitHubStatusRequest { fun matches(task: String): Boolean = error("Routing outside fixture"); fun requiredOperations(task: String): Set<String> = error("Routing outside fixture") }
internal object GitHubRepositoryLifecycle { fun intent(task: String): String? = error("Lifecycle routing outside fixture") }
internal object GitHubOwnedFixtures { const val PLAN = "owned-content-fixtures" }
internal object GitHubWorkspaceClient { val readActions: Set<String> get() = emptySet() }
internal object GitHubBoundedCheckWait { const val MAX_SECONDS = 30 }
internal object RepositoryGraphOperationCatalog { data class Operation(val replayableRead: Boolean); fun find(action: String): Operation? = error("Graph replay outside CI fixture") }
internal object GitHubExecutionContinuation { fun requiresExhaustiveSearch(task: String, args: JsonObject): Boolean = error("Search traversal outside CI fixture") }
internal object GitHubSearchFrontier {
 fun worthContinuing(frontier: JsonObject?, pagesRead: Int, pagesLeft: Int): Boolean = error("Search traversal outside fixture")
 fun continuation(name: String, arguments: JsonObject, receipt: JsonObject?): JsonObject? = error("Search frontier outside CI fixture")
 fun capture(name: String, arguments: JsonObject, data: JsonObject, calls: List<JsonObject>): JsonObject? = error("Search frontier outside CI fixture")
}
internal object GitHubRepositorySession { fun utf8Prefix(value: String, bytes: Int): String = GitHubPatchEvidence.utf8Prefix(value, bytes) }
internal object GitHubTargetPolicy { fun isReadAction(action: String): Boolean = error("Non-native replan outside fixture") }
''', 'Explicit self-test intent fixture only. Unrelated search/PR/lifecycle routes fail fast. No fixture port supplies identity, ranges or continuation recipes.')
port('PrivacyBoundary.kt', header('privacy') + 'internal object PrivacyModeStore { fun active() = false }\n', 'Non-private fixtures only, no Android preference store')
port('AgentBoundary.kt', header('agent') + '''
internal class ToolBatchCheckpoint {
 suspend fun readingSourceBodies(calls: Map<String, ProviderEvent.ToolCall>, bodies: Map<String, String?>): Map<String, ToolResultContent> = error("Disk journal outside fixture")
}
internal object GitHubRemotePageRecovery {
 fun overlapRefresh(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? = error("Remote CI refresh outside fixture")
 fun expiredRestart(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? = error("Remote restart outside local-page fixture")
 fun correction(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? = error("Remote correction outside local-page fixture")
}
internal object RepositoryToolHint { val readOperations: Set<String> get() = error("Broad routing outside fixture") }
internal object ProgressiveToolCatalog { const val NAME = "discover_available_tools" }
internal class GitHubChecklistDiscoveryProgress(task: String) { fun advances(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean = error("Catalog paging outside fixture") }
internal class GitHubPartialReadProgress { fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean { check(!result.isError || call.name.startsWith("github_ci")); return false } }
internal object GitHubCiInvestigationRecovery { fun isAutomaticRead(call: ProviderEvent.ToolCall) = call.callId.startsWith("ci-investigation-read-") }
internal object GatewayOutcomeRecovery { fun requiresReconciliation(message: String, code: String?): Boolean = error("Gateway outcomes outside native-page fixture") }
internal object ContextTokenEstimate { fun estimate(value: String) = ReplayUtf8.estimate(value) }
internal fun toolRepeatKey(call: ProviderEvent.ToolCall): String = error("CI fixtures must use actual semantic ledger")
internal fun truncateUtf8(value: String, maxBytes: Int): String = error("Generic text truncation outside native-page fixture")
''', 'Checklist task routing, error-only remote page recovery and full replay fitting are outside fixture. CI and issue observation keys compile whole.')
port('MemoryBoundary.kt', header('diagnostics') + '''
interface IntelligenceMemoryOwner { fun releaseOptionalMemory(): Long }
object IntelligenceMemoryPressure { fun register(owner: IntelligenceMemoryOwner) {} }
''', 'No Android memory callbacks occur; actual render cache compiles')

manifest = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
for node in manifest.iter():
    node.tag = node.tag.split('}')[-1]
pins = {}
for artifact in manifest.findall('.//artifact'):
    pins.setdefault(artifact.get('name'), set()).update(item.get('value') for item in artifact.findall('sha256'))
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
jars = [a.dependencies / name for name in names]
for jar in jars:
    if sha(jar.read_bytes()) not in pins.get(jar.name, set()):
        raise SystemExit('Dependency mismatch: ' + jar.name)
receipt['dependencies'] = {jar.name: sha(jar.read_bytes()) for jar in jars}
receipt['source_revision'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
cp = ':'.join(map(str, jars))
compiled = subprocess.run(['java', '-Xmx700m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(a.out / 'tests.jar'), *map(str, sorted(src.glob('*.kt')))], capture_output=True, text=True)
(a.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if not compiled.returncode:
    tested = subprocess.run(['java', '-Xmx256m', '-cp', str(a.out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedEvidencePipelineTest', 'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedReadProgressTest', 'dev.chungjungsoo.gptmobile.data.agent.GitHubIssueInventoryProgressTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViewsContinuationTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSavedEvidenceQueryTest', 'dev.chungjungsoo.gptmobile.data.github.GitHubLatestPullSelectionTest'], capture_output=True, text=True)
    (a.out / 'junit.log').write_text(tested.stdout + tested.stderr)
    receipt['test_exit'] = tested.returncode
    print(tested.stdout + tested.stderr)
(a.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(compiled.returncode or receipt.get('test_exit', 1))
