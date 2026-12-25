#!/usr/bin/env python3
"""Portable actual-source regressions, excluding full Android Runner/VerifiedSession and live transport."""
from pathlib import Path
import argparse
import hashlib
import json
import subprocess

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--repo', type=Path, required=True)
p.add_argument('--tools', type=Path, required=True)
p.add_argument('--out', type=Path, required=True)
p.add_argument('--negative', choices=['focused', 'extraction', 'reserve-head', 'reserve-binding'])
a = p.parse_args()
src = a.out / 'sources'
src.mkdir(parents=True, exist_ok=True)
for f in src.glob('*.kt'):
    f.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}

def read(path):
    raw = (a.repo / path).read_bytes()
    hashes[path] = hashlib.sha256(raw).hexdigest()
    return raw.decode()

def between(s, first, last):
    return s[s.index(first):s.index(last, s.index(first))]

def header(pkg):
    return 'package dev.chungjungsoo.gptmobile.data.' + pkg + '\nimport kotlinx.serialization.json.*\n'

def block(s, needle):
    start = s.index(needle)
    i = s.index('{', start)
    depth = 1
    i += 1
    while depth:
        if s.startswith('//', i):
            i = s.index('\n', i)
        elif s.startswith('/*', i):
            i = s.index('*/', i + 2) + 2
        elif s.startswith('"""', i):
            i = s.index('"""', i + 3) + 3
        elif s[i] in ('"', "'"):
            quote = s[i]
            i += 1
            while s[i] != quote:
                i += 2 if s[i] == '\\' else 1
            i += 1
        else:
            depth += (s[i] == '{') - (s[i] == '}')
            i += 1
    return s[start:i] + '\n'

def part(path, name, fn, scope):
    value = fn(read(path))
    if a.negative == 'focused' and name == 'GitHubExecutionContinuation.kt':
        assert 'return ProviderEvent.ToolCall(key, name, arguments)' in value
        value = value.replace('return ProviderEvent.ToolCall(key, name, arguments)', 'return null')
    (src / name).write_text(value)
    slices.append({'path': path, 'compiled': name, 'sha256': hashlib.sha256(value.encode()).hexdigest(), 'scope': scope})

def add(path):
    value = read(path)
    if a.negative == 'extraction' and Path(path).name == 'SavedPageDeliveryRound.kt':
        assert 'val extracted = if (' in value
        value = value.replace('val extracted = if (', 'val extracted = if (false && (', 1).replace('&& read.freshRequestCompleted) {\n                SavedPageDeterministicNotes.extract', '&& read.freshRequestCompleted)) {\n                SavedPageDeterministicNotes.extract', 1)
    if a.negative == 'reserve-head' and Path(path).name == 'GitHubProofObligations.kt':
        old = 'if (receipt["head_observation"] == JsonPrimitive(true) && receipt["shared_result"] != JsonPrimitive(true) && receipt["source_observation_receipt_id"] == null) {'
        assert old in value
        value = value.replace(old, 'if (true) {', 1)
    if a.negative == 'reserve-binding' and Path(path).name == 'GitHubProofObligations.kt':
        old = 'return pendingChecks(receipts, taskSourceBinding)'
        assert old in value
        value = value.replace(old, 'return pendingChecks(receipts, null)', 1)
    (src / Path(path).name).write_text(value)
    whole.append(path)

for pkg, names in [('agent', ['SavedPageReading', 'SavedPageDeliveryRound', 'SavedPageDeterministicNotes', 'PreparedTurn', 'ToolResultDeliveryProof', 'CompiledToolContract', 'ProviderToolReplay', 'ToolContractFingerprint', 'GitHubSavedPageRange']), ('agent/tool', ['GitHubResultViews', 'GitHubSourcePages', 'GitHubSavedFragments']), ('github', ['GitHubSearchFrontier', 'GitHubSearchArguments', 'GitHubSearchOptions', 'GitHubEffectiveRecovery', 'GitHubOperationOutcome', 'GitHubPendingApproval', 'GitHubProofObligations'])]:
    for name in names:
        add(base + pkg + '/' + name + '.kt')
tests = [('agent', ['SavedPageReadingCapacityTest', 'SavedPageDeterministicRecoveryTest', 'SavedPageNativeExtractionTest']), ('github', ['GitHubSearchFrontierTest', 'GitHubFocusedSourceReadTest', 'GitHubProofObligationsTest'])]
for pkg, names in tests:
    for name in names:
        add(test + pkg + '/' + name + '.kt')

part(base+'agent/AgentContracts.kt', 'AgentContracts.kt', lambda s: s[:s.index('enum class AgentRunStatus')] + between(s, 'data class AgentToolExchange(', 'sealed interface AgentRunEvent'), 'Complete actual provider events, definition/result/content DTOs, exchange and session interface; unused platform payload types are opaque nullable ports.')
part(base+'agent/AgentContractValidation.kt', 'AgentContractVersion.kt', lambda s: header('agent') + between(s, 'data class AgentContractVersion(', '/** Shared by direct'), 'Complete actual contract version.')
part(base+'agent/GitHubToolHandoff.kt', 'ToolHandoffReceipt.kt', lambda s: s[:s.index('internal object GitHubToolHandoff')], 'Complete invocation and handoff receipt DTOs, fingerprint and payload hashing.')
part(base+'agent/ToolArgumentValidator.kt', 'ToolArgumentValidator.kt', lambda s: header('agent') + 'import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\nimport dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments\ninternal object ToolArgumentValidator {\n' + next(l for l in s.splitlines() if l.strip().startswith('fun errors(arguments:')) + '\n' + block(s, '    internal fun ciJobDiscovery(') + s[s.index('    private fun validate('):s.rfind('\n}')] + '\n}\n', 'Exact validator errors and native CI correction; whole compiled validator is included. Unexercised CI schema boundary throws.')
part(base+'agent/ToolResultEnvelope.kt', 'ToolResultEnvelope.kt', lambda s: header('agent') + 'internal object ToolResultEnvelope {\n' + next(l for l in s.splitlines() if 'val unknownOutcomeCodes = ' in l) + '\n' + between(s, '    fun element(', '    /** Prefer useful fields') + '}\n', 'Actual unknown outcome codes and complete provider result serialization.')
part(base+'agent/provider/ProviderToolMessages.kt', 'ProviderModelText.kt', lambda s: header('agent.provider') + 'import dev.chungjungsoo.gptmobile.data.agent.*\n' + between(s, 'internal fun AgentToolResult.modelText()', 'private fun AgentToolResult.modelJson()'), 'Complete provider modelText serialization.')
part(base+'diagnostics/OutputFingerprint.kt', 'OutputLineage.kt', lambda s: s[:s.index('private val modelIdentifier')], 'Actual output origin and lineage DTOs.')
part(base+'context/PreparedTurnScope.kt', 'PreparedTurnScope.kt', lambda s: s[:s.index('/** An exact final-wire identity')] + s[s.index('/** The final serializer'):], 'Complete preparation plan and coroutine scope; final HTTP wire receipt excluded.')
part(base+'research/ResearchEvidence.kt', 'ResearchHash.kt', lambda s: header('research') + 'import java.security.MessageDigest\n' + next(l for l in s.splitlines() if l.startswith('fun researchHash(')) + '\n', 'Exact research digest.')
part(base+'github/GitHubEvidenceBook.kt', 'GitHubEvidenceBook.kt', lambda s: header('github') + 'import java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n' + next(l for l in s.splitlines() if 'fun digest(text: String)' in l or 'fun digest(value: String)' in l) + '\n}\n', 'Exact evidence digest.')
part(base+'github/GitHubRepositoryStateStore.kt', 'GitHubRepositoryStateStore.kt', lambda s: header('github') + 'import java.security.MessageDigest\ninternal object GitHubRepositoryStateStore {\n' + next(l for l in s.splitlines() if 'fun digest(value: String)' in l) + '\n}\n', 'Exact repository source digest.')
part(base+'github/GitHubRepositorySession.kt', 'GitHubRepositorySession.kt', lambda s: header('github') + 'internal object GitHubRepositorySession {\n' + next(l for l in s.splitlines() if 'fun utf8Prefix(' in l) + '\n}\n', 'Actual UTF-8 prefix delegation.')
part(base+'github/GitHubPatchEvidence.kt', 'GitHubPatchEvidence.kt', lambda s: header('github') + 'internal object GitHubPatchEvidence {\n' + block(s, '    fun utf8Prefix(') + '\n}\n', 'Complete actual UTF-8 prefix implementation.')
part(base+'agent/GitHubSavedReadProgress.kt', 'GitHubSavedReadProgress.kt', lambda s: header('agent') + 'internal class GitHubSavedReadProgress {\n' + next(l for l in s.splitlines() if 'data class Cursor(' in l) + '\n' + s[s.index('    companion object {'):], 'Actual typed cursor and complete parser/recipe companion; progress planner excluded.')
part(base+'github/GitHubOperationFamily.kt', 'GitHubOperationFamily.kt', lambda s: header('github') + between(s, 'internal fun String.githubOperationFamily', 'internal fun String.isGatewayRepositoryTool'), 'Exact operation family classifier.')
part(base+'github/GitHubSemanticSummary.kt', 'GitHubSemanticSummary.kt', lambda s: header('github') + 'internal object GitHubSemanticSummary {\n' + between(s, '    internal fun data(', '    private fun JsonObject.text') + '\nfun from(operation: String, request: JsonObject, source: JsonObject): JsonObject = error("Unexercised semantic summary")\n}\n', 'Exact data-envelope selector; unrelated semantic extraction throws. Native source-page allocation bypasses semantic summaries.')
part(base+'github/GitHubTaskContextBundle.kt', 'GitHubTaskContextBundle.kt', lambda s: header('github') + 'internal object GitHubTaskContextBundle {\n' + next(l for l in s.splitlines() if 'const val SCHEMA = ' in l) + '\n}\n', 'Exact native task-context schema identity.')
part(base+'github/GitHubReviewSourceQueue.kt', 'GitHubReviewSourceQueue.kt', lambda s: header('github') + 'internal object GitHubReviewSourceQueue {\n' + block(s, '    fun hydrationRecipe(') + next(l for l in s.splitlines() if 'const val WINDOW_LINES = ' in l) + '\n}\n', 'Complete new deterministic hydration recipe and existing source-window bound; comparison planner excluded.')
part(base+'github/GitHubExecutionContinuation.kt', 'GitHubExecutionContinuation.kt', lambda s: s[:s.index('internal object GitHubExecutionContinuation')] + 'internal object GitHubExecutionContinuation {\n' + block(s, '    internal fun sourceHydrationCandidates(') + block(s, '    fun staleReceiptIds(') + block(s, '    private fun ciSelectorRecovery(') + between(s, '    fun hasAcquisitionBudget(', '    /**\n     * A failed comparison') + block(s, '    private fun canResumeInternal(') + '\n}\n', 'Actual source candidates, focused selection, freshness targeting, canResume/finite budget and CI precheck gates, including all their branches. Other execution orchestration excluded.')
part(base+'agent/GitHubNextActionPolicy.kt', 'GitHubNextActionPolicy.kt', lambda s: header('agent') + 'import dev.chungjungsoo.gptmobile.data.github.GitHubNextActionMode\ninternal object GitHubNextActionPolicy {\n' + block(s, '    fun activeDecision(') + between(s, '    fun verificationOnly(', '    private fun proofReadRoute(') + block(s, '    fun admissionStop(') + '\n' + next(l for l in s.splitlines() if 'fun JsonObject?.text(' in l) + '\n}\n', 'Complete actual active decision, verification-only and admission-stop gates; policy ranking excluded.')
part(base+'github/GitHubExecutionLedger.kt', 'GitHubExecutionLedger.kt', lambda s: header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope\ninternal object GitHubExecutionLedger {\n' + next(l for l in s.splitlines() if 'enum class ReceiptState' in l) + '\n' + block(s, '    fun receiptState(') + block(s, '    fun hasPrimaryFailure(') + '\n' + next(l for l in s.splitlines() if 'fun isRejectedApprovalReceipt(' in l) + '\n' + next(l for l in s.splitlines() if 'private fun JsonObject.text(' in l) + '\n}\n', 'Complete actual outcome/approval/unknown receipt gates and original-failure gate.')
part(base+'github/GitHubApprovalBinding.kt', 'GitHubApprovalBinding.kt', lambda s: header('github') + 'internal object GitHubApprovalBinding {\n' + between(s, '    internal fun dedupeKey(', '    private fun JsonObject.text') + '\n}\n', 'Actual immutable approval deduplication identity.')
part(base+'github/GitHubFixturePatchConsent.kt', 'GitHubFixturePatchConsent.kt', lambda s: header('github') + 'internal object GitHubFixturePatchConsent {\n' + '\n'.join(l for l in s.splitlines() if any(x in l for x in ('const val SOURCE =', 'const val AUTOMATIC_SOURCE =', 'const val PENDING_MESSAGE =', 'val sources ='))) + '\n}\n', 'Actual fixture consent identity constants.')
part(base+'agent/tool/GitHubOperationTool.kt', 'GitHubOperationTool.kt', lambda s: header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n' + between(s, '        val names = setOf(', '        fun taskTools(') + '\nfun definition(operation: String, name: String = operation): dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition = error("Unexercised CI/remote continuation schema")\n}\n', 'Complete actual operation classification, immutableRead and native argument mapping; schema/execution excluded. Unexercised CI/remote continuation definitions throw.')
part(base+'permissions/GitHubAuthorizationBoundary.kt', 'GitHubAuthorizationBoundary.kt', lambda s: header('permissions') + 'internal object GitHubAuthorizationBoundary {\n' + between(s, '    fun isReplayableRead(', '    /** A staged draft') + '\n}\n', 'Complete actual replay classification, graph classification and branch selection guards; not an authorization grant.')
part(base+'github/GitHubWorkspaceClient.kt', 'GitHubWorkspaceClient.kt', lambda s: header('github') + 'internal object GitHubWorkspaceClient {\n' + between(s, '        val readActions =', '        val writeActions =') + '\n}\n', 'Actual native read action inventory.')
part(base+'github/GitHubTransportRecovery.kt', 'GitHubTransportRecovery.kt', lambda s: header('github') + 'internal object GitHubTransportRecovery {\n' + between(s, '    val codes = ', '\n    fun waitBlocker(') + '\n}\n', 'Actual typed transport codes.')
part(base+'agent/ProviderRecoveryFailure.kt', 'ProviderRecoveryFailure.kt', lambda s: header('agent') + 'internal object ProviderRecoveryFailure {\n' + next(l for l in s.splitlines() if 'val CODES = ' in l) + '\n}\n', 'Actual provider recovery codes.')
part(base+'privacy/PrivacyModeStore.kt', 'PrivacyModeStore.kt', lambda s: header('privacy') + between(s, 'internal class UnverifiedServiceTransport', '/** Categories') + 'internal object PrivacyModeStore {\n' + next(l for l in s.splitlines() if 'fun active()' in l) + '\n' + block(s, '        fun requireUnprotectedTransport(') + '\n}\n', 'Actual live transport privacy guard; thread-local context class is included below.')
add(base+'privacy/ConversationPrivacyContext.kt')
part(base+'diagnostics/IssueReportContext.kt', 'IssueReportContext.kt', lambda s: header('diagnostics') + 'import java.security.MessageDigest\ninternal object IssueReportContext {\n' + block(s, '        fun identifierHash(') + '\n' + next(l for l in s.splitlines() if 'val operations = ' in l) + '\n' + block(s, '        private fun digest(') + '\n}\n', 'Actual source-correlation hash and closed diagnostic operation set.')

ports['UnexercisedProjection.kt'] = header('agent') + '''
internal object ToolExchangeCompactor {
 data class Measurement(val tokens: Int, val digest: String)
 class RenderCache { fun measure(content: ToolResultContent): Measurement = error("Unexercised compaction") }
 fun estimateTokens(exchanges: List<AgentToolExchange>, cache: RenderCache): Int = error("Unexercised compaction")
}
internal object GitHubContinuationMemory {
 fun project(exchanges: List<AgentToolExchange>, control: JsonObject?): List<AgentToolExchange> = error("Unexercised continuation projection")
 fun isRequiredAnnotation(value: JsonObject): Boolean = error("Unexercised annotation projection")
}
internal object ToolReplayEnvelopeBudget {
 suspend fun fit(exchanges: List<AgentToolExchange>, allowance: Int, cache: ToolExchangeCompactor.RenderCache, protectedCallIds: Set<String>, project: (List<AgentToolExchange>) -> List<AgentToolExchange>): Pair<List<AgentToolExchange>, Int> = error("Unexercised projection fitting")
}
'''
opaque = {
    'agent': ['CombinedQualityReport', 'ProgressDeadlineOutcome', 'ToolPayloadMetrics', 'ToolRepeatAdmissionEvidence', 'ToolInventoryPaginationEvidence', 'GitHubSearchValidationEvidence'],
    'permissions': ['PersonalDataProvenance'],
    'network': ['ProviderLimitDecision', 'ReasoningControlReceipt', 'ProviderResponseTiming'],
    'network.gateway': ['GatewayResponseMetadata'],
    'dto.openai.response': ['GatewayProgress', 'GatewayGenerationTiming', 'GatewayDeliveryTiming'],
    'localruntime': ['LocalInferencePhase', 'GgufNativeProgress', 'LocalInferenceMetrics', 'LocalAdmissionReceipt'],
    'research.delivery': ['ResearchDeliveryReceipt'],
}
for pkg, names in opaque.items():
    ports['Opaque_'+pkg.replace('.','_')+'.kt'] = header(pkg) + '\n'.join('typealias '+name+' = Unit' for name in names) + '\n'
part(base+'agent/GatewayOutcomeRecovery.kt', 'GatewayOutcomeRecovery.kt', lambda s: header('agent') + 'internal object GatewayOutcomeRecovery {\n' + '\n'.join(l for l in s.splitlines() if 'const val ERROR_CODE' in l or 'const val LEGACY_CATEGORY' in l) + '\n' + between(s, '    fun requiresReconciliation(', '    /** Read persisted task') + '\n}\n', 'Actual unknown outcome classifier.')
part(base+'agent/GitHubReplayRecovery.kt', 'GitHubReplayRecovery.kt', lambda s: header('agent') + 'internal object GitHubReplayRecovery {\n' + block(s, '    fun envelope(') + '\n}\n', 'Exact saved body envelope classifier.')
part(base+'github/GitHubInventoryQuery.kt', 'GitHubInventoryQuery.kt', lambda s: header('github') + 'import java.util.Locale\ninternal object GitHubInventoryQuery {\n' + between(s, '    private val fullSha', '    /** These endpoints') + block(s, '    fun ignoresWorkspaceRef(') + '\n}\n', 'Exact commit identity and remote continuation ref classifiers.')
part(base+'github/GitHubExecutionJournal.kt', 'GitHubExecutionJournal.kt', lambda s: header('github') + 'internal object GitHubExecutionJournal {\n' + block(s, '        internal fun canonical(') + '\n}\n', 'Actual immutable JSON canonicalization for native saved-page selectors.')
part(base+'github/GitHubInventoryObservation.kt', 'GitHubInventoryObservation.kt', lambda s: header('github') + 'internal object GitHubInventoryObservation {\n' + next(l for l in s.splitlines() if 'private val fields = ' in l) + '\n' + block(s, '    fun planningRoot(') + '\n}\n', 'Complete actual native planning-record projection used by pending CI proof obligations.')
part(base+'github/GitHubIssueRemediation.kt', 'GitHubIssueRemediation.kt', lambda s: header('github') + 'import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\ninternal object GitHubIssueRemediation {\n' + block(s, '    fun publishedHead(') + block(s, '    fun publishedRevision(') + '\n' + '\n'.join(l for l in s.splitlines() if any(n in l for n in ['private fun native(', 'private fun root(', 'private fun JsonObject.text('])) + '\n}\n', 'Actual native publication/revision identity gates; diagnosis and acceptance orchestration excluded.')
part(base+'github/GitHubActionIdentity.kt', 'GitHubActionIdentity.kt', lambda s: header('github') + 'internal object GitHubActionIdentity {\n' + next(l for l in s.splitlines() if 'val prListDefaults = ' in l) + '\n' + block(s, '    fun canonicalArguments(') + '\n}\n', 'Complete actual native PR and CI canonical argument mapping; action digest construction excluded.')
ports['UnexercisedGitHub.kt'] = header('github') + '''
internal object GitHubReviewComparison { fun resumableInventoryCheckpoint(report: JsonObject): Boolean = error("Unexercised comparison resume") }
'''
ports['UnexercisedCiArguments.kt'] = header('agent.tool') + 'internal object GitHubOperationArguments { fun errors(name: String, args: JsonObject): List<String> = error("Unexercised CI correction") }\n'
for pkg, name, needle in [('github','GitHubNextActionMode','enum class GitHubNextActionMode'), ('github','GitHubBoundedCheckWait','const val MAX_SECONDS'), ('github','GitHubAuthorizedCatalog','const val TOOL'), ('github','GitHubInspection','val issueSearchQualifier')]:
    path = base+pkg+'/'+name+'.kt'
    if name == 'GitHubNextActionMode':
        path = base+'github/GitHubChatPolicy.kt'
    part(path, name+'.kt', lambda s, pkg=pkg, name=name, needle=needle: header(pkg) + (block(s, needle) if name == 'GitHubNextActionMode' else 'internal object '+name+' {\n' + next(l for l in s.splitlines() if needle in l) + '\n}\n'), 'Actual closed enum or classification constant.')
for name, fields in [('GitHubCollaboration', ['prActions','issueActions','reads']), ('GitHubCopilotTasks', ['reads']), ('GitHubRepositoryLifecycle', ['writes','actions']), ('GitHubInspection', ['issueSearchQualifier','actions'])]:
    part(base+'github/'+name+'.kt', name+'.kt', lambda s, name=name, fields=fields: header('github')+'internal object '+name+' {\n'+'\n'.join(l for l in s.splitlines() if any('val '+f+' = ' in l for f in fields))+'\n}\n', 'Actual native operation constants used by immutable read classification.')

for name, value in ports.items():
    (src/name).write_text(value)
classpath = ':'.join(str(x) for x in sorted(a.tools.glob('*.jar')) if x.name != 'ktlint.jar')
compile_cmd = ['java','-Xmx700m','-cp',classpath,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(a.tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',classpath,'-d',str(a.out/'tests.jar')] + [str(x) for x in src.glob('*.kt')]
compiled = subprocess.run(compile_cmd, capture_output=True, text=True)
(a.out/'compile.log').write_text(compiled.stdout+compiled.stderr)
test_cmd = ['java','-ea','-Xmx256m','-cp',str(a.out/'tests.jar')+':'+classpath,'org.junit.runner.JUnitCore'] + ['dev.chungjungsoo.gptmobile.data.'+pkg+'.'+name for pkg,names in tests for name in names]
tested = subprocess.run(test_cmd, capture_output=True, text=True) if compiled.returncode == 0 else None
output = tested.stdout+tested.stderr if tested else 'Compilation failed; see compile.log\n'
(a.out/'junit.log').write_text(output)
manifest = {
    'scope': __doc__,
    'limitations': [
        'Full AgentRunner, GitHubVerifiedSession, ChatRepositoryImpl, Android build and live provider/HTTP integration are not compiled or qualified by this host suite.',
        'Each whole source is copied unchanged except the named negative-control mutation; declaration slices list their exact source and compiled hashes.',
        'Unexercised platform payloads are opaque nullable Unit ports; unexercised orchestration/CI/schema paths throw. No authorization or budget guard is replaced with a permissive stub.',
        'The task-source binding input in ProofObligations unit tests is a native-shaped fixture. Actual accepted-contract derivation and shared call-site integration remain separately gated.'
    ],
    'source_revision': subprocess.check_output(['git','-C',str(a.repo),'rev-parse','HEAD'],text=True).strip(),
    'negative_mutation': a.negative,
    'source_sha256': hashes,
    'whole_sources': whole,
    'slices': slices,
    'compiled_source_sha256': {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in sorted(src.glob('*.kt'))},
    'throwing_ports': {k:hashlib.sha256(v.encode()).hexdigest() for k,v in ports.items()},
    'tool_sha256': {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in sorted(a.tools.glob('*.jar')) if f.name != 'ktlint.jar'},
    'harness_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
    'compile_command': compile_cmd,
    'test_command': test_cmd,
    'compile_exit': compiled.returncode,
    'test_exit': tested.returncode if tested else None,
    'junit': output
}
(a.out/'receipt.json').write_text(json.dumps(manifest,indent=2)+'\n')
print(output if tested else compiled.stdout+compiled.stderr)
raise SystemExit(compiled.returncode or tested.returncode)
