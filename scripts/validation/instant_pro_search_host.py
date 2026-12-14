#!/usr/bin/env python3
"""Execute whole search acquisition/aggregation owners and shared regression cases on the JVM.

Real AdaptiveWebSearch, MultiEngineSearchTool, adapters, parsing/merging, evidence contract,
and AppAssistedSearch run with callback engines/readers. Trace persistence, Android UI,
marketplace discovery, transport exception classification and full ToolExecutionBudget
binding are explicit boundary ports; this receipt does not qualify those integrations.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    pins = json.loads((root / 'docs/repairs/evidence/open-issues-2026-12-12/adaptive-search-receipt.json').read_text())['dependencies']
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    receipt = {'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'dependencies': pins,
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_state': 'Working-tree hashes identify executed owners.', 'runner_sha256': digest(Path(__file__).read_bytes())}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, first, last):
        raw = (root / base / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = text[start:text.index(last, start)]
        receipt['declaration_slices'][path + '#' + first] = {'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'start': first, 'end': last}
        return body

    owners = ['agent/ToolOperationEffect.kt', 'agent/ObservedExecutionOutcome.kt', 'agent/IntelligenceEffort.kt', 'context/ProfileReasoningPreference.kt', 'diagnostics/SearchEffortReceipt.kt', 'diagnostics/SearchEvidenceReceipt.kt',
              'repository/AppAssistedSearch.kt', 'agent/tool/AdaptiveWebSearch.kt', 'agent/tool/SearchEvidenceContract.kt',
              'agent/tool/MultiEngineSearchTool.kt', 'agent/tool/WebSearchEngineAdapter.kt', 'agent/tool/WebSearchResults.kt',
              'agent/tool/SearchResultMerger.kt', 'agent/tool/SearchMergePolicy.kt', 'agent/tool/SearchCandidate.kt',
              'agent/tool/SearchUrlIdentity.kt', 'agent/tool/SearchEvidenceOutcome.kt', 'agent/tool/SearchFailureReceipt.kt',
              'agent/tool/SearchServiceHealth.kt', 'agent/tool/SnippetFingerprint.kt', 'agent/tool/BraveSearchParameters.kt', 'agent/tool/WebToolClassification.kt']
    for path in owners:
        whole(base + path)
    for path in ['agent/tool/AdaptiveWebSearchTest.kt', 'agent/tool/SearchEvidenceContractTest.kt', 'repository/AppSearchAcquisitionCases.kt']:
        whole(testbase + path)
    declarations = {
        'AgentContracts.kt': header('agent') + selected('agent/AgentContracts.kt', 'data class AgentToolWorkflowLink(', 'data class AgentToolExchange('),
        'ToolResultEnvelope.kt': header('agent') + 'internal object ToolResultEnvelope {\n' +
            selected('agent/ToolResultEnvelope.kt', '    val unknownOutcomeCodes =', '\n    fun isAuthorizationRejection') + '}\n',
        'ContractVersion.kt': header('agent') + selected('agent/AgentContractValidation.kt', 'data class AgentContractVersion(', '\ninternal '),
        'ReasoningMode.kt': header('context') + 'import kotlinx.serialization.Serializable\n' + selected('context/ReasoningPolicy.kt', '@Serializable\nenum class ReasoningMode', '\n\n'),
        'ScriptShell.kt': header('agent.tool') + selected('agent/tool/LocalResearchWorkflow.kt', 'internal fun looksLikeConsentOrScriptShell(', '\nprivate data class PageReadAttempt'),
        'BudgetSnapshot.kt': header('agent') + 'class ToolExecutionBudget {\n' + selected('agent/ToolExecutionBudget.kt', '    data class Snapshot(', '\n    fun snapshot()') + '\n}\n'
    }
    for name, body in declarations.items():
        (source / name).write_text(body)
    ports = {
        'AgentPorts.kt': header('agent') + '''
sealed interface ProviderEvent { data class ToolCall(val callId: String, val name: String, val arguments: JsonObject): ProviderEvent }
class ToolPayloadMetrics
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
interface ApprovedReadOnlyAgentTool { val approvedReadOnly: Boolean }
object ToolFailureMetadata { fun retryable(result: AgentToolResult): Boolean = error("Generic failure metadata outside this acquisition fixture") }
object ToolExceptionEvidence { fun attach(result: AgentToolResult, error: Throwable, observedStage: String): AgentToolResult = result }

''',
        'PersonalDataPort.kt': header('permissions') + 'class PersonalDataProvenance\n',
        'ToolPorts.kt': header('agent.tool') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
data class ResolvedAgentTool(val tool: AgentTool, val connectionUid: String?, val connectionName: String?, val realToolName: String, val modelToolName: String,
    val canReuseResult: (suspend () -> Boolean)? = null, val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN)
fun aggregateAmazonTools(tools: List<ResolvedAgentTool>): List<ResolvedAgentTool> = error("Amazon aggregation is outside this host scope")
class MeasuredAgentTool(private val source: AgentTool, override val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN): AgentTool by source, TrustedToolOperation
''',
        'PresetPort.kt': header('catalog') + 'object McpPresetCatalog { class Preset(val webSearchToolNames: List<String>); val presets = emptyList<Preset>() }\n',
        'NetworkPorts.kt': header('network') + '''
enum class ConnectionHealth { AUTHENTICATION_FAILED, DNS_FAILED, DNS_RECOVERY, CONNECTION_REFUSED, ROUTE_UNAVAILABLE, CONNECT_TIMEOUT, REQUEST_TIMEOUT, STREAM_IDLE_TIMEOUT, STREAM_INTERRUPTED, UNKNOWN }
object LocalServiceHealth { fun classify(failure: Throwable): ConnectionHealth = ConnectionHealth.UNKNOWN }
''',
        'TracePort.kt': header('repository') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
internal class ToolTraceSession {
    private var sequence = 0
    suspend fun start(call: ProviderEvent.ToolCall): ToolEvent = ToolEvent(sequence++, call.callId, call.name)
    suspend fun finish(call: ProviderEvent.ToolCall, result: AgentToolResult): ApiState? = null
}
''',
        'MessagePort.kt': header('database.entity') + '''
data class MessageV2(val content: String, val platformType: String? = null, val attachments: List<String> = emptyList())
data class ToolEvent(val sequence: Int, val callId: String, val modelToolName: String)
''',
        'ApiStatePort.kt': header('dto') + '''
sealed interface ApiState {
    data class Notice(val message: String, val persistent: Boolean): ApiState
    data class ToolCall(val sequence: Int): ApiState
    data class Error(val message: String, val errorCode: String? = null, val failureDetails: JsonObject? = null, val taskOutcome: String? = null): ApiState
    class Done: ApiState
}
''',
        'DiagnosticPorts.kt': header('diagnostics') + '''
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
object AppLogRecorder { fun record(area: String, message: String) {} }
object IssueReportCodes { fun toolResult(code: String): String = code; fun known(code: String?): String? = code }
object ToolReportDiagnostics { fun reportCode(started: ToolEvent, result: AgentToolResult): String? = result.errorCode }
''',
        'HashPort.kt': header('research') + 'fun researchHash(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }\n'
    }
    methods = re.findall(r'    (?:suspend )?fun ([A-Za-z0-9_]+)\(\)', (root / testbase / 'repository/AppSearchAcquisitionCases.kt').read_text())
    ports['AcquisitionHostTest.kt'] = header('repository') + 'import kotlinx.coroutines.runBlocking\nimport org.junit.Test\nclass AcquisitionHostTest {\n' + '\n'.join(
        '    @Test fun ' + method + '() = runBlocking { AppSearchAcquisitionCases { ToolTraceSession() }.' + method + '() }' for method in methods
    ) + '\n}\n'
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    receipt['acquisition_cases'] = methods
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21',
               '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode:
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    classes = ['dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearchTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContractTest', 'dev.chungjungsoo.gptmobile.data.repository.AcquisitionHostTest']
    command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *classes]
    receipt['test_command'] = command
    tested = subprocess.run(command, capture_output=True, text=True, timeout=60)
    log = tested.stdout + tested.stderr
    (out / 'junit.log').write_text(log)
    passed = re.search(r'OK \((\d+) tests\)', log)
    receipt.update(test_exit=tested.returncode, tests_run=int(passed[1]) if passed else None)
    for path, source_hash in receipt['whole_files'].items():
        if digest((root / path).read_bytes()) != source_hash:
            raise SystemExit('Source changed during host run: ' + path)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(log)
    return tested.returncode


if __name__ == '__main__':
    raise SystemExit(main())
