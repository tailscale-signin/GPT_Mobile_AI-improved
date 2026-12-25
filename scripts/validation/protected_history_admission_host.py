#!/usr/bin/env python3
"""Run actual protected-history planning and bounded admission projection, without provider dispatch."""
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--deps', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--revision')
args = parser.parse_args()
repo, out = args.repo.resolve(), args.out.resolve()
if out == repo or repo in out.parents:
    parser.error('--out must be outside the checkout')
if out.exists() and (not out.is_dir() or any(out.iterdir())):
    parser.error('Preserve prior evidence by choosing a new or empty output directory')
src = out / 'sources'
src.mkdir(parents=True, exist_ok=False)
hashes, whole, slices, ports = {}, [], [], {}

def read(path):
    value = subprocess.check_output(['git', 'show', args.revision + ':' + path], cwd=repo, text=True) if args.revision else (repo / path).read_text()
    hashes[path] = hashlib.sha256(value.encode()).hexdigest()
    return value

helpers = 'docs/repairs/evidence/github-conformance-delivery-search-2026-11-28/conformance-and-fixtures/helpers.py'
exec(compile(read(helpers), helpers, 'exec'))
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
for name in ['context/ContextBudgetService', 'context/ContextCostBreakdown', 'context/TextTokenEstimate', 'context/PlannedContextCapacity', 'context/ConversationTurn', 'context/ConversationContextCoverage', 'context/RequestCapacityException', 'context/CapacityAdmissionObservation', 'github/GitHubRequestMaterial', 'network/CapacityAdmissionEvidence', 'agent/GitHubSchemaAdmissionEvidence']:
    add(base + name + '.kt')
part(base + 'context/RequestAdmission.kt', 'RequestAdmission.kt', lambda s: header('context') + 'import kotlinx.serialization.Serializable\n' + between(s, '@Serializable\nenum class CapacityProvenance', '@Serializable\ndata class RequestMeasurement') + '\nobject RequestAdmission {\n' + block(s, 'internal fun maximumEstimatedPrompt(') + '\n' + block(s, 'fun estimateSafety(') + '\n}\n', 'Exact capacity DTOs and estimation safety functions; no request serialization or provider dispatch is invoked.')
part(base + 'agent/AgentContracts.kt', 'AgentContracts.kt', lambda s: header('agent') + between(s, 'data class AgentToolWorkflowLink(', 'data class AgentToolResult('), 'Exact tool schema DTOs.')
part(base + 'agent/AgentContractValidation.kt', 'AgentContractVersion.kt', lambda s: header('agent') + block(s, 'data class AgentContractVersion('), 'Exact contract version DTO.')
part(base + 'agent/provider/ProviderRouteCapacity.kt', 'ProviderRouteCapacity.kt', lambda s: header('agent.provider') + 'import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance\ninternal object ProviderRouteCapacity {\n' + block(s, 'data class PrimaryContextDecision(') + '\n}\n', 'Actual consumed-capacity value type; live route lookups excluded.')
part(base + 'context/PromptBudgetReceipt.kt', 'PromptBudgetReceipt.kt', lambda s: header('context') + 'import kotlinx.serialization.Serializable\n' + between(s, '@Serializable\ndata class PromptBudgetComponent', '/** Attribute the final serializer'), 'Actual budget DTO; unused in the tested planning rejection.')
part(base + 'research/ResearchEvidence.kt', 'ResearchHash.kt', lambda s: header('research') + 'import java.security.MessageDigest\n' + line(s, 'fun researchHash(text:'), 'Exact identity hash function.')
port('MessageBoundary.kt', header('database.entity') + '''
data class AttachmentBoundary(val filePathForDisplay: String, val mimeType: String = "text/plain", val sizeBytes: Long = 0, val extractedText: String? = null, val extractionNote: String? = null)
data class MessageV2(val id: Int = 0, val chatId: Int = 1, val content: String, val attachments: List<AttachmentBoundary> = emptyList())
''', 'Conversation input DTO boundary only; Room and Android attachment extraction are outside scope.')
port('UnusedPlannerBoundaries.kt', header('context') + '''
typealias ProviderTokenCalibrationEvidence = Unit
object MemoryTokenWindow {
    fun continuityTurn(turns: List<ConversationTurn>, limit: Int, question: String, cost: (ConversationTurn) -> Int): ConversationTurn? = error("Successful optional-history selection is outside this fixture")
    fun forQuestion(turns: List<ConversationTurn>, limit: Int, question: String, cost: (ConversationTurn) -> Int): List<ConversationTurn> = error("Successful optional-history selection is outside this fixture")
}
class CombinedPass(val estimatedPromptTokens: Int)
class CombinedCorpusMultipassPlan(val passes: List<CombinedPass>)
object CombinedCorpusMultipass {
    fun plan(turns: List<ConversationTurn>, prompt: String, settings: TokenBudgetSettings, combined: dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext?): CombinedCorpusMultipassPlan = error("Combined is outside this fixture")
}
''', 'All optional selection and Combined ports throw if entered; unused calibration payload is null.')
port('UnusedAgentBoundaries.kt', header('agent') + '''
class CombinedRequestedPolicy(val singlePass: Boolean = false)
val CombinedRequestedPolicy.incrementalSynthesis: Boolean get() = error("Combined is outside this fixture")
class CombinedExecutionContext(val requested: CombinedRequestedPolicy)
class GitHubToolContextBudgetException: IllegalStateException() {
    val admissionCapacityTokens: Int? get() = error("Schema-catalog exception is outside this fixture")
    fun withAdmissionEvidence(value: JsonObject): GitHubToolContextBudgetException = error("Schema-catalog exception is outside this fixture")
}
''', 'Non-tested exception type is only a catch target. No planner, coverage, request exception or projection logic is replaced.')
test = header('context') + '''
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.agent.withGitHubSchemaAdmissionEvidence
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.AttachmentBoundary
import dev.chungjungsoo.gptmobile.data.network.capacityAdmissionEvidence
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.*
import org.junit.Test

class ProtectedHistoryAttributionHostTest {
    private val known = ProviderRouteCapacity.PrimaryContextDecision(5632, 8192, 5632, 16384, CapacityProvenance.VERIFIED_ROUTE)
    private val system = "private system ".repeat(1200)
    private val past = ConversationTurn(MessageV2(id = 1, content = "private historical evidence ".repeat(100)), MessageV2(id = 2, content = "private assistant response"), false)
    private fun current(question: String = "Analyze this conversation.") = ConversationTurn(MessageV2(id = 3, content = question), null, true)

    private fun rejected(turns: List<ConversationTurn>, tools: List<AgentToolDefinition> = emptyList(), required: Set<String> = emptySet(), outputReduction: Boolean = false): RequestCapacityException = assertThrows(RequestCapacityException::class.java) {
        withGitHubSchemaAdmissionEvidence("private-profile", "private-model", 1024, known, 5632) {
            ContextBudgetService.plan(turns, system, tools, TokenBudgetSettings(contextTokens = 5632, outputTokens = 512), planningProvenance = CapacityProvenance.VERIFIED_ROUTE, reserveEstimatedSafety = true, allowOutputReduction = outputReduction, requiredSchemaNames = required)
        }
    }

    private fun checkAttribution(failure: RequestCapacityException, expected: ContextCostBreakdown): JsonObject {
        assertEquals(expected.total.toLong(), failure.promptTokens)
        assertEquals(expected, failure.planningInput?.costs)
        assertEquals(5632L, failure.capacityTokens)
        assertEquals(512L, failure.outputTokens)
        assertEquals(researchHash("private-profile"), failure.planningObservation?.profileHash)
        val fields = capacityAdmissionEvidence(failure, 1000)
        assertEquals(JsonPrimitive(expected.system), fields["admission_system_tokens"])
        assertEquals(JsonPrimitive(expected.currentMessage), fields["admission_current_request_tokens"])
        assertEquals(JsonPrimitive(expected.attachments), fields["admission_attachment_reserve_tokens"])
        if (expected.history > 0) assertEquals(JsonPrimitive(expected.history), fields["admission_history_tokens"])
        if (expected.toolSchemas > 0) assertEquals(JsonPrimitive(expected.toolSchemas), fields["admission_tool_schema_tokens"])
        val sum = listOf("admission_system_tokens", "admission_current_request_tokens", "admission_history_tokens", "admission_attachment_reserve_tokens", "admission_tool_schema_tokens").sumOf { (fields[it] as? JsonPrimitive)?.long ?: 0L }
        assertEquals(failure.promptTokens, sum)
        assertEquals(JsonPrimitive("VERIFIED_ROUTE"), fields["admission_capacity_provenance"])
        assertEquals(JsonPrimitive(5632), fields["admission_route_context_tokens"])
        assertEquals(JsonPrimitive(8192), fields["admission_configured_context_tokens"])
        assertEquals(JsonPrimitive(16384), fields["admission_catalog_context_tokens"])
        assertEquals(JsonPrimitive(researchHash("private-profile")), fields["profile_hash"])
        assertEquals(JsonPrimitive(researchHash("private-model")), fields["model_hash"])
        assertFalse(fields.toString().contains("private"))
        return fields
    }

    @Test fun allProtectedHistoryIsChargedAndReportedWithoutRawContent() {
        val turns = listOf(past, current())
        checkAttribution(rejected(turns), ContextBudgetService.breakdown(turns, system, emptyList()))
    }

    @Test fun attachmentsAndOnlyAuthorizedRequiredSchemasAreCountedOnce() {
        val attachment = AttachmentBoundary("private-file.txt", extractedText = "private attachment contents")
        val turns = listOf(past.copy(userMessage = past.userMessage.copy(attachments = listOf(attachment))), current())
        val required = AgentToolDefinition("read_evidence", "private schema description", buildJsonObject { put("type", "object") })
        val optional = AgentToolDefinition("optional_tool", "optional schema ".repeat(500), buildJsonObject {})
        val expected = ContextBudgetService.breakdown(turns, system, listOf(required))
        assertEquals(2048, expected.attachments)
        val failure = rejected(turns, listOf(required, optional), setOf(required.name), true)
        checkAttribution(failure, expected)
        assertEquals(256, failure.planningToolResultReserveTokens)
    }

    @Test fun optionalHistoryDoesNotEnterRejectedMandatoryInput() {
        val present = current("Explain the status.")
        val expected = ContextBudgetService.breakdown(listOf(present), system, emptyList())
        val fields = checkAttribution(rejected(listOf(past, present)), expected)
        assertFalse("admission_history_tokens" in fields)
    }

    @Test fun previousResponseProtectsOnlyItsActualHistoricalSubject() {
        val older = past.copy(userMessage = past.userMessage.copy(id = 8, content = "optional earlier material ".repeat(800)))
        val present = current("Review the previous response.")
        val turns = listOf(older, past, present)
        checkAttribution(rejected(turns), ContextBudgetService.breakdown(listOf(past, present), system, emptyList()))
    }

    @Test fun attributionCannotBeAttachedToMismatchedPromptOrCapacityOwner() {
        val original = rejected(listOf(past, current()))
        val changed = RequestCapacityException(original.code, "fixture", original.promptTokens + 1, original.safetyTokens, original.outputTokens, original.capacityTokens, original.measurement, planningInput = original.planningInput)
        val observed = changed.withPlanningObservation(requireNotNull(original.planningObservation))
        assertSame(changed, observed)
        assertNull(observed.planningObservation)
        val fields = capacityAdmissionEvidence(changed, 1000)
        assertFalse("admission_system_tokens" in fields)
        assertFalse("admission_history_tokens" in fields)
        assertFalse("profile_hash" in fields)
    }
}
'''
(src / 'ProtectedHistoryAttributionHostTest.kt').write_text(test)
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
command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', cp, '-d', str(out / 'tests.jar')] + [str(p) for p in sorted(src.glob('*.kt'))]
result = subprocess.run(command, capture_output=True, text=True, timeout=120)
(out / 'compile.log').write_text(result.stdout + result.stderr)
receipt = {'head': subprocess.check_output(['git', 'rev-parse', args.revision or 'HEAD'], cwd=repo, text=True).strip(), 'production_revision': args.revision, 'runner_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(), 'test_sha256': hashlib.sha256(test.encode()).hexdigest(), 'whole': whole, 'slices': slices, 'ports': ports, 'source_hashes': hashes, 'compile_exit': result.returncode, 'dependency_hashes': {p.name: pins[p.name] for p in dependencies}, 'limits': 'Actual protected-history planner, coverage, exception, capacity binding wrapper and bounded count/hash projection. No Android, database, provider serializer, report exporter, HTTP, live route or dispatch; unused optional-history and Combined paths throw.'}
print(result.stdout + result.stderr)
if result.returncode == 0:
    result = subprocess.run(['java', '-ea', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.context.ProtectedHistoryAttributionHostTest'], capture_output=True, text=True, timeout=60)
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
