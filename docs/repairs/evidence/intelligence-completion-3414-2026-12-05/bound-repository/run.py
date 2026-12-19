#!/usr/bin/env python3
"""Portable wrapper qualification with exact production admission declarations."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument('--repo', type=Path, default=Path('/tmp/gptmobile-audit-3414/repo'))
parser.add_argument('--deps', type=Path, default=Path('/tmp/gptmobile-d7a45-tools'))
parser.add_argument('--out', type=Path, default=Path('/tmp/gptmobile-audit-3414/bound-repository-validation/fixed'))
parser.add_argument('--mutation', choices=['omit-source-recheck'])
args = parser.parse_args()
repo, tools, here = args.repo, args.deps, args.out
src = here / 'sources'
src.mkdir(parents=True, exist_ok=True)
for old in src.glob('*.kt'):
    old.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}
def read(path):
    value = (repo / path).read_text()
    hashes[path] = hashlib.sha256(value.encode()).hexdigest()
    return value
exec((repo / 'docs/repairs/evidence/github-conformance-delivery-search-2026-11-28/conformance-and-fixtures/helpers.py').read_text())

for name in [
    'github/GitHubBoundRepositoryTool', 'github/GitHubTargetPolicy',
    'github/GitHubActionIdentity', 'github/GitHubRepositoryInput', 'github/GitHubOperationFamily',
    'agent/ToolArgumentNormalization', 'agent/ToolContractFingerprint',
    'agent/GitHubSearchValidationEvidence', 'agent/ToolInventoryPaginationEvidence',
    'github/GitHubSearchArguments', 'github/GitHubSearchOptions',
    'agent/CompiledToolContract', 'agent/ToolPayloadMetrics'
]:
    add(base + name + '.kt')
add(testbase + 'github/GitHubBoundRepositoryToolTest.kt')

part(base + 'agent/AgentContracts.kt', 'AgentContracts.kt',
     lambda s: header('agent') + 'sealed interface ProviderEvent {\n' + between(s, '    data class ToolCall(', '    data class ToolResult(') + '}\n' +
     between(s, 'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus') + '\n' +
     between(s, 'interface AgentTool {', 'data class AgentToolExchange('),
     'Exact ToolCall, definition/result/content DTOs, tool/prepare/ownership interfaces. Unused ancillary DTO fields remain opaque and cannot grant admission.')
part(base + 'agent/AgentContractValidation.kt', 'AgentContractVersion.kt',
     lambda s: header('agent') + between(s, 'data class AgentContractVersion', '/** Shared by direct'), 'Exact contract-version DTO.')
part(base + 'agent/ToolObservationRetention.kt', 'ToolReceiptObserver.kt',
     lambda s: header('agent') + block(s, 'internal class ToolReceiptObserver('), 'Exact run-scoped coroutine observer; retention formatter excluded.')
part(base + 'agent/GitHubTaskAcceptanceScope.kt', 'GitHubTaskSourceRejected.kt',
     lambda s: header('agent') + line(s, 'internal class GitHubTaskSourceRejected('), 'Exact typed source rejection. Existing wrapper tests supply their own source binder callbacks.')
part(base + 'github/GitHubReadReference.kt', 'GitHubReadReference.kt',
     lambda s: header('github') + line(s, 'internal data class GitHubReadReference(') + '\n' + block(s, '    fun permits(') + '\n    companion object {\n' + line(s, 'private val readFields =') + '\n    }\n}\n',
     'Exact reference DTO, full permits predicate and closed read-field vocabulary. Conversation-history resolution excluded.')
part(base + 'github/GitHubLookupRoute.kt', 'GitHubLookupRoute.kt',
     lambda s: header('github') + between(s, 'internal enum class GitHubLookupRoute(', '    private val targetPattern') + '\n}\n',
     'Exact lookup enum identities and operation/action values; unrelated conversational routing excluded.')
part(base + 'github/GitHubWorkspaceClient.kt', 'GitHubWorkspaceClient.kt',
     lambda s: header('github') + block(s, 'data class GitHubRepositoryContext(') + '\ninternal object GitHubWorkspaceClient {\n' + between(s, '        val readActions =', '        val writeActions =') + '\n}\n',
     'Exact repository context and complete native read-action vocabulary. HTTP client excluded; no network behavior is replaced.')
part(base + 'github/GitHubCollaboration.kt', 'GitHubCollaboration.kt',
     lambda s: header('github') + 'internal object GitHubCollaboration {\n' + between(s, '    val prActions', '    suspend fun') + '\n}\n', 'Exact collaboration action vocabularies.')
for name, needles in {
    'GitHubInspection': ['val actions =', 'val issueSearchQualifier ='],
    'GitHubCopilotTasks': ['val reads ='],
    'GitHubRepositoryLifecycle': ['val writes =', 'val actions =']
}.items():
    part(base + 'github/' + name + '.kt', name + '.kt',
         lambda s, n=name, ns=needles: header('github') + 'internal object ' + n + ' {\n' + '\n'.join(line(s, needle) for needle in ns) + '\n}\n', 'Exact native action vocabularies.')
part(base + 'agent/tool/GitHubOperationTool.kt', 'GitHubOperationTool.kt',
     lambda s: header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubOperationTool {\n' +
     line(s, 'val names = setOf(') + '\n' + line(s, 'fun operationName(name:') + '\n' +
     block(s, 'private fun searchAction(') + '\n' + block(s, 'fun nativeArguments(') + '\n}\n',
     'Exact complete facade/native argument translation. No authorizing stand-in for the actual operation mapping.')
part(base + 'agent/ToolArgumentValidator.kt', 'ToolArgumentValidator.kt',
     lambda s: header('agent') + 'internal object ToolArgumentValidator {\n' + line(s, 'fun errors(arguments:') + '\n' + s[s.index('    private fun validate('):s.rfind('\n}')] + '\n}\n',
     'Exact schema validation path; diagnostic projection excluded.')
part(base + 'agent/ToolFailureMetadata.kt', 'ToolFailureMetadata.kt',
     lambda s: header('agent') + 'internal object ToolFailureMetadata {\n' + line(s, 'val authorityInvalidationCodes =') + '\n' + line(s, 'val authorityStopCodes =') + '\n' +
     between(s, '    fun authorityCode(result:', '    /** Preserve a stronger observed receipt') + '\n}\n',
     'Exact result-based authority-stop classification used by full search/inventory evidence owners; throwable/network paths excluded.')
part(base + 'privacy/PrivacyModeStore.kt', 'UnverifiedServiceTransport.kt',
     lambda s: header('privacy') + block(s, 'internal class UnverifiedServiceTransport'), 'Exact privacy rejection class and code; storage/UI excluded.')
part(base + 'agent/ProgressiveToolCatalog.kt', 'ProgressiveToolCatalog.kt',
     lambda s: header('agent') + 'internal object ProgressiveToolCatalog {\n' + line(s, 'const val NAME =') + '\n}\n', 'Exact catalog name only; no discovery behavior is emulated.')
for owner in ['GitHubEvidenceBook', 'GitHubRepositoryStateStore']:
    part(base + 'github/' + owner + '.kt', owner + '.kt',
         lambda s, n=owner: header('github') + 'import java.security.MessageDigest\ninternal object ' + n + ' {\n' + line(s, 'fun digest(value: String)') + '\n}\n',
         'Exact SHA-256 helper; no storage behavior is emulated.')
port('UninstantiatedAncillaryTypes.kt', header('agent') + '''
typealias ProviderToolInvocation = Unit
typealias ProviderWireEvidence = Unit
typealias ToolRepeatAdmissionEvidence = Unit
''', 'Opaque nullable ancillary DTOs. No selected test constructs these fields; no permission predicate or evidence producer is replaced.')
port('UninstantiatedProvenance.kt', header('permissions') + 'typealias PersonalDataProvenance = Unit\n', 'Opaque unused personal-data provenance DTO; tests use the actual default empty list.')

if args.mutation == 'omit-source-recheck':
    path = src / 'GitHubBoundRepositoryTool.kt'
    value = path.read_text()
    old = 'if (sourceArguments != null && boundSourceArguments(arguments) != bounded) {'
    assert old in value
    path.write_text(value.replace(old, 'if (false) {', 1))

cp = ':'.join(str(p) for p in sorted(tools.glob('*.jar')) if not p.name.startswith('ktlint'))
files = sorted(src.glob('*.kt'))
receipt = {
    'observed_head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(),
    'mutation': args.mutation, 'whole': whole, 'slices': slices,
    'ports': {k: {'scope': v['scope']} for k, v in ports.items()},
    'source_hashes': hashes, 'compiled_hashes': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
    'limitations': 'Full wrapper and full existing wrapper test class on portable Kotlin/JVM. Actual repository normalization/admission/action translation/read-reference/argument normalization and observer declarations. Full evidence owners with real result-based authority checks. No permissive security stub. No HTTP, Android, Room, live current-grant admission or full AgentRunner integration qualification.'
}
cmd = ['java', '-Xmx768m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(tools / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(here / 'classes')] + [str(p) for p in files]
r = subprocess.run(cmd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(here / 'compile.log').write_text(r.stdout)
receipt['compile_exit'] = r.returncode
if not r.returncode:
    r = subprocess.run(['java', '-ea', '-Xmx512m', '-cp', str(here / 'classes') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubBoundRepositoryToolTest'], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (here / 'junit.log').write_text(r.stdout)
    receipt['junit_exit'] = r.returncode
(here / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(r.stdout)
sys.exit(r.returncode)
