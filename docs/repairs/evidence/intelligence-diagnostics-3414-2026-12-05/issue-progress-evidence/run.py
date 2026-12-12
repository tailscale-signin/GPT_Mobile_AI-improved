#!/usr/bin/env python3
"""Source-bound JVM regression scope for issue inventory progress, without Android or network."""
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument('--repo', required=True)
parser.add_argument('--deps', required=True)
parser.add_argument('--out', required=True)
parser.add_argument('--baseline-progress')
opt = parser.parse_args()
repo, deps, out = Path(opt.repo), Path(opt.deps), Path(opt.out)
src = out / 'sources'
src.mkdir(parents=True, exist_ok=True)
for path in src.glob('*.kt'):
    path.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}

def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

def read(path):
    if opt.baseline_progress and path == base + 'agent/GitHubInvestigationProgress.kt':
        raw = subprocess.check_output(['git', 'show', opt.baseline_progress + ':' + path], cwd=repo)
    else:
        raw = (repo / path).read_bytes()
    hashes[path] = hashlib.sha256(raw).hexdigest()
    return raw.decode()

def mask(value):
    return re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*',
                  lambda match: ''.join('\n' if c == '\n' else ' ' for c in match[0]), value)

def block(value, needle):
    masked, begin = mask(value), value.index(needle)
    index, parens, brackets = begin, 0, 0
    while index < len(value):
        char = masked[index]
        if char == '(':
            parens += 1
        elif char == ')':
            parens -= 1
        elif char == '[':
            brackets += 1
        elif char == ']':
            brackets -= 1
        elif char == '{' and parens == 0 and brackets == 0:
            break
        index += 1
    index, depth = index + 1, 1
    while depth:
        depth += (masked[index] == '{') - (masked[index] == '}')
        index += 1
    return value[begin:index]

def between(value, begin, end):
    return value[value.index(begin):value.index(end, value.index(begin))]

def line(value, needle):
    return next(part for part in value.splitlines() if needle in part)

def add(path):
    (src / Path(path).name).write_text(read(path))
    whole.append(path)

def part(path, name, transform, scope):
    code = transform(read(path))
    (src / name).write_text(code)
    slices.append({'parent': path, 'compiled_file': name, 'compiled_sha256': hashlib.sha256(code.encode()).hexdigest(), 'scope': scope})

def port(name, code, scope):
    (src / name).write_text(code)
    ports[name] = {'sha256': hashlib.sha256(code.encode()).hexdigest(), 'scope': scope}

for name in ['agent/GitHubInvestigationProgress', 'agent/GitHubChecklistReadProgress',
             'agent/GitHubChecklistDiscoveryProgress', 'agent/GitHubReadPrerequisiteProgress',
             'agent/GitHubPartialReadProgress', 'agent/GitHubRemotePageRecovery',
             'agent/GitHubGraphReadProgress', 'agent/GitHubCiReadProgress',
             'github/GitHubInventoryQuery', 'github/GitHubPullRequestQuery',
             'github/GitHubPullFileInventory', 'github/GitHubOperationFamily',
             'agent/CurrentRequestContract', 'github/GatewayIntegrationIntent', 'research/ResearchIntent']:
    add(base + name + '.kt')
add(testbase + 'agent/GitHubIssueInventoryProgressTest.kt')
part(base + 'agent/AgentContracts.kt', 'AgentContracts.kt',
     lambda s: header('agent') + 'sealed interface ProviderEvent {\n' +
     between(s, '    data class ToolCall(', '    data class ToolResult(') + '}\n' +
     between(s, 'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus') +
     between(s, 'data class AgentToolExchange(', 'interface AgentProviderSession'),
     'Exact ToolCall, complete definition/result/content/exchange DTO declarations; provider/service interfaces omitted.')
part(base + 'agent/AgentContractValidation.kt', 'AgentContractVersion.kt',
     lambda s: header('agent') + between(s, 'data class AgentContractVersion', '/** Shared by direct'),
     'Exact contract version DTO.')
part(base + 'agent/GitHubContinuationMemory.kt', 'GitHubContinuationMemory.kt',
     lambda s: header('agent') + 'internal object GitHubContinuationMemory {\n' + block(s, 'fun payload(') + '\n}\n',
     'Exact retained-content payload selection.')
part(base + 'github/GitHubSemanticSummary.kt', 'GitHubSemanticSummary.kt',
     lambda s: header('github') + 'internal object GitHubSemanticSummary {\n' +
     between(s, '    internal fun data(', '    private fun JsonObject.text(') +
     'fun from(operation: String, arguments: JsonObject, source: JsonObject): JsonObject = error("Unexercised non-issue summary")\n}\n',
     'Exact wrapper-aware data projection. Non-issue summary uses a throwing port and is never exercised.')
part(base + 'github/GitHubEvidenceBook.kt', 'GitHubEvidenceBook.kt',
     lambda s: header('github') + 'import java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n' + line(s, 'fun digest(value: String)') + '\n}\n',
     'Exact SHA256 digest helper; persistence/evidence acceptance excluded.')
part(base + 'agent/ToolBatchPlan.kt', 'ToolRepeatKey.kt',
     lambda s: header('agent') + block(s, 'internal fun toolRepeatKey('), 'Exact repeated-call identity helper.')
part(base + 'agent/ToolResultEnvelope.kt', 'ToolResultEnvelope.kt',
     lambda s: header('agent') + 'internal object ToolResultEnvelope {\n' + block(s, 'fun element(') + '\n}\n',
     'Exact result-content element projection; error/receipt wrapper excluded.')
part(base + 'github/GitHubTestChecklist.kt', 'GitHubTestChecklist.kt',
     lambda s: header('github') + 'internal object GitHubTestChecklist {\n' + block(s, 'fun integration(') + '\n}\n',
     'Exact integration-task classifier; checklist scheduling excluded.')
part(base + 'github/GitHubTaskCoverage.kt', 'GitHubTaskCoverage.kt',
     lambda s: header('github') + 'internal object GitHubTaskCoverage {\n' + between(s, '    private val testing', '    /** A diagnostic turn') + '\n}\n',
     'Exact test-request classifiers used for checklist progress admission.')
part(base + 'research/ResearchEvidence.kt', 'ResearchHash.kt',
     lambda s: header('research') + 'import java.security.MessageDigest\n' + line(s, 'fun researchHash(text:'), 'Exact accepted-request digest.')
part(base + 'agent/ProgressiveToolCatalog.kt', 'ProgressiveToolCatalog.kt',
     lambda s: header('agent') + 'internal object ProgressiveToolCatalog {\n' + line(s, 'const val NAME ') + '\n}\n',
     'Exact progressive-catalog tool name; no discovery or authorization performed.')

port('UnusedDtoFields.kt', header('agent') + '''
typealias ProviderToolInvocation = Unit
typealias ProviderWireEvidence = Unit
typealias ToolPayloadMetrics = Unit
typealias ToolRepeatAdmissionEvidence = Unit
typealias ToolInventoryPaginationEvidence = Unit
typealias GitHubSearchValidationEvidence = Unit
@kotlinx.serialization.Serializable data class CombinedAnswerPolicy(val request: String) {
 companion object { fun from(request: String) = CombinedAnswerPolicy(request) }
}
''', 'Unused nullable telemetry types; answer-formatting DTO retained but not examined by task classifiers.')
port('UnusedPersonalProvenance.kt', header('permissions') + 'typealias PersonalDataProvenance = Unit\n', 'Unused empty personal-data field.')
port('UnusedReplanning.kt', header('agent.tool') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
internal object GitHubOperationTool {
 fun operationName(name: String): String = error("Unexercised replanning")
 fun nativeArguments(name: String, arguments: JsonObject): JsonObject? = error("Unexercised replanning")
}
''', 'Throwing operation-schema replanning ports; tested path only observes already-executed issue results.')
port('UnusedSearch.kt', header('github') + '''
internal object GitHubExecutionContinuation {
 fun requiresExhaustiveSearch(task: String, arguments: JsonObject): Boolean = error("Unexercised search")
}
internal object GitHubSearchFrontier {
 fun continuation(name: String, arguments: JsonObject, receipt: JsonObject?): JsonObject? = error("Unexercised search")
 fun capture(name: String, arguments: JsonObject, data: JsonObject, calls: List<JsonObject>): JsonObject? = error("Unexercised search")
}
internal object GitHubTargetPolicy {
 fun isReadAction(action: String): Boolean = error("Unexercised replanning")
}
''', 'Throwing search and authorization classification ports; no search or dispatch scope is qualified.')
port('UnusedReplay.kt', header('agent') + '''
internal object GitHubReplayRecovery {
 fun reusedObservation(call: ProviderEvent.ToolCall, result: AgentToolResult, message: String, delivered: Map<String,String>, facts: JsonObject): AgentToolResult = error("Unexercised CI reuse")
}
''', 'Throwing unrelated CI reuse port; issue inventory tests cannot enter it.')

compiler_names = ['kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-script-runtime-2.4.20', 'kotlin-reflect-2.4.20', 'kotlinx-coroutines-core-jvm-1.11.0', 'annotations-26.0.2']
runtime_names = ['kotlin-stdlib-2.4.20', 'annotations-26.0.2', 'kotlinx-serialization-json-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0', 'junit-4.13.2', 'hamcrest-core-1.3']
compiler = [deps / (name + '.jar') for name in compiler_names]
runtime = [deps / (name + '.jar') for name in runtime_names]
command = ['java', '-Xmx600m', '-cp', ':'.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', ':'.join(map(str, runtime)), '-d', str(out / 'tests.jar')] + list(map(str, sorted(src.glob('*.kt'))))
manifest = {'source_sha256': hashes, 'whole_sources': whole, 'declaration_slices': slices, 'environment_ports': ports, 'harness_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(), 'baseline_progress': opt.baseline_progress,
            'scope': 'Actual full investigation progress owner and issue inventory normalization with complete progress collaborators and query identity. Exact DTO/payload/digest/task-classification declarations. No network, Android lifecycle, source acceptance or live provider qualification.'}
with (out / 'compile.log').open('w') as log:
    result = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT)
manifest['compile_exit'] = result.returncode
if result.returncode == 0:
    with (out / 'junit.log').open('w') as log:
        result = subprocess.run(['java', '-ea', '-Xmx256m', '-cp', ':'.join(map(str, [out / 'tests.jar'] + runtime)), 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.agent.GitHubIssueInventoryProgressTest'], stdout=log, stderr=subprocess.STDOUT)
    manifest['junit_exit'] = result.returncode
    print((out / 'junit.log').read_text())
else:
    print((out / 'compile.log').read_text())
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
sys.exit(result.returncode)
