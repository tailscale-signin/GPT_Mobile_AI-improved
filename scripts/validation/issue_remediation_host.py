#!/usr/bin/env python3
"""Whole-owner issue remediation and repair-only assessment host regressions.

Actual receipt state, revision tests and closure evaluators execute. Unused
Android/journal/rendering boundaries are explicit and cannot fabricate success.
"""
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, action='append', required=True)
args = parser.parse_args()
root = args.repo.resolve()
out = args.out.resolve()
src = out / 'source'
src.mkdir(parents=True, exist_ok=True)
for stale in src.glob('*.kt'):
    stale.unlink()
base = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github'
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
jars = []
for name in names:
    found = [path for directory in args.dependencies for path in directory.rglob(name)]
    if not found:
        raise SystemExit('Missing pinned dependency: ' + name)
    jars.append(found[0].resolve())
cp = ':'.join(map(str, jars))
manifest = {'whole_files': {}, 'declaration_slices': {}, 'scope': 'Whole remediation, operation acceptance, repair-verification, inventory query, runtime identity, outcome and workflow evidence owners with exact production dependency declarations. Android metadata is HOST/UNKNOWN; final rendering, journal persistence and operation dispatch are excluded.'}
manifest['runner_sha256'] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
manifest['source_state'] = 'Exact owner and compiled declaration hashes below identify the modified working tree; source_revision identifies its starting commit.'
manifest['test_cases'] = {}
manifest['source_revision'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
manifest['dependencies'] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in jars}

def read(n):
    return (base / (n + '.kt')).read_text()

def line(s, m):
    rows = [r for r in s.splitlines() if m in r]
    assert len(rows) == 1, (m, len(rows))
    return rows[0]

def between(s, a, b):
    return s[s.index(a):s.index(b, s.index(a))]

def block(value, needle):
    masked = re.sub('(?s)""".*?"""|"(?:\\\\.|[^"\\\\])*"|\\\'(?:\\\\.|[^\\\'\\\\])*\\\'|/\\*.*?\\*/|//[^\\n]*', lambda m: ''.join(('\n' if c == '\n' else ' ' for c in m[0])), value)
    begin = value.index(needle)
    i = begin
    parens = brackets = 0
    while i < len(value):
        c = masked[i]
        parens += (c == '(') - (c == ')')
        brackets += (c == '[') - (c == ']')
        if c == '{' and parens == 0 and (brackets == 0):
            break
        i += 1
    end = i + 1
    depth = 1
    while depth:
        depth += (masked[end] == '{') - (masked[end] == '}')
        end += 1
    return value[begin:end]
header = 'package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\nimport java.util.Locale\nimport java.security.MessageDigest\n'

def partial(n, code):
    (src / (n + '.kt')).write_text(header + code + '\n')
    manifest['declaration_slices'][str((base / (n + '.kt')).relative_to(root))] = {'source_sha256': hashlib.sha256((base / (n + '.kt')).read_bytes()).hexdigest(), 'compiled_sha256': hashlib.sha256((header + code + '\n').encode()).hexdigest()}

def obj(n, parts):
    partial(n, 'internal object ' + n + ' {\n' + '\n'.join(parts) + '\n}')
def whole(n):
    p = base / (n + '.kt')
    (src / p.name).write_text(p.read_text())
    manifest['whole_files'][str(p.relative_to(root))] = hashlib.sha256(p.read_bytes()).hexdigest()

for n in ['GitHubIssueRemediation', 'GitHubIssueResolution', 'GitHubEvidenceLink', 'GitHubApiOrigins', 'GitHubIssueIntent', 'GitHubRequestMaterial', 'GitHubOperationAcceptance', 'GitHubRepairVerificationLedger', 'GitHubRuntimeIdentity', 'GitHubOperationOutcome', 'GitHubEvidenceOrigin', 'GitHubWorkflowJobEvidence', 'GitHubInventoryQuery', 'GitHubPullRequestQuery', 'GitHubOperationFamily', 'GitHubRepositoryInput', 'GitHubRepositoryAcceptance']:
    whole(n)
s = read('GitHubTaskContinuity')
obj('GitHubTaskContinuity', [line(s, 'private val workspaceHeader ='), line(s, 'fun request(text:')])
s = read('GitHubEvidenceBook')
partial('GitHubEvidenceBook', 'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n' + line(s, 'fun digest(value:') + '\n}')
s = read('GitHubRequestCompletion')
obj('GitHubRequestCompletion', [line(s, 'fun id(requirement:'), line(s, 'internal data class Assessment('), line(s, 'private fun JsonObject.text('), between(s, '    private fun latestAttempts(', '    internal data class Assessment('), block(s, '    internal fun engineeringAcceptance('), 'fun requirements(task: String, context: GitHubIssueRemediation.Context?, semantic: JsonObject?): List<String> = error("Excluded request-contract expansion boundary")'])
s = read('GitHubAcceptanceLedger')
obj('GitHubAcceptanceLedger', [line(s, 'enum class State {')])
s = read('GitHubExecutionLedger')
partial('GitHubExecutionLedger', 'import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope\ninternal object GitHubExecutionLedger {\n' + '\n'.join([line(s, 'enum class ReceiptState {'), block(s, '    fun receiptState('), line(s, 'private fun isRejectedApprovalReceipt('), line(s, 'private fun JsonObject.text(')]) + '\n}')
s = read('GitHubPendingApproval')
obj('GitHubPendingApproval', [block(s, '    fun taskId('), block(s, '    fun isRejectedResolution('), line(s, 'private fun root(receipt:'), line(s, 'private fun JsonObject.text(')])
s = read('GitHubRepositoryLifecycle')
obj('GitHubRepositoryLifecycle', [block(s, '        fun intent(')])
s = read('GitHubSemanticSummary')
obj('GitHubSemanticSummary', [between(s, '    internal fun data(source:', '    private fun JsonObject.text(')])
s = read('GitHubInventoryObservation')
obj('GitHubInventoryObservation', [line(s, 'val fields ='), block(s, '    fun planningRoot(')])
s = read('GitHubExecutionJournal')
obj('GitHubExecutionJournal', [block(s, '        internal fun canonical(')])
s = read('GitHubClaimBatches')
obj('GitHubClaimBatches', [line(s, 'const val REQUIREMENTS_PER_BATCH ='), line(s, 'const val MAX_BATCHES =')])
s = read('GitHubEvidencePolicy')
obj('GitHubEvidencePolicy', [line(s, 'const val MAX_AGE_MS ='), 'fun render(answer: JsonObject, receipts: Map<String, JsonObject>, now: Long, epoch: Long, task: String, acceptedContract: JsonObject, issueWork: GitHubIssueRemediation.Context): Pair<String, JsonObject> = error("Excluded final evidence-rendering boundary")'])
s = read('GitHubActionIdentity')
obj('GitHubActionIdentity', [line(s, 'private val inventoryFields ='), line(s, 'val prListDefaults ='), block(s, '    fun canonicalArguments(')])
s = read('GitHubCollaboration')
obj('GitHubCollaboration', [line(s, 'val prActions ='), line(s, 'val issueActions =')])
s = read('GitHubIssueManagement')
obj('GitHubIssueManagement', [between(s, '    val nativeActions =', '    val writes =')])
s = read('GitHubInspection')
obj('GitHubInspection', [line(s, 'val issueSearchQualifier =')])

agent = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent'
def agent_slice(name, package, code):
    path = agent / (name + '.kt')
    output = 'package ' + package + '\nimport kotlinx.serialization.json.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\n' + code + '\n'
    (src / path.name).write_text(output)
    manifest['declaration_slices'][str(path.relative_to(root))] = {'source_sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'compiled_sha256': hashlib.sha256(output.encode()).hexdigest()}
s = (agent / 'AgentContracts.kt').read_text()
agent_slice('AgentContracts', 'dev.chungjungsoo.gptmobile.data.agent', between(s, 'data class AgentToolWorkflowLink(', 'data class AgentToolResult('))
s = (agent / 'AgentContractValidation.kt').read_text()
agent_slice('AgentContractValidation', 'dev.chungjungsoo.gptmobile.data.agent', block(s, 'data class AgentContractVersion('))
s = (agent / 'ToolResultEnvelope.kt').read_text()
agent_slice('ToolResultEnvelope', 'dev.chungjungsoo.gptmobile.data.agent', 'internal object ToolResultEnvelope {\n' + line(s, 'val unknownOutcomeCodes =') + '\n}')
s = (agent / 'tool/GitHubOperationTool.kt').read_text()
agent_slice('tool/GitHubOperationTool', 'dev.chungjungsoo.gptmobile.data.agent.tool', 'internal object GitHubOperationTool {\n' + '\n'.join([line(s, 'val names ='), line(s, 'fun operationName(name:'), block(s, '        private fun searchAction('), block(s, '        fun nativeArguments(')]) + '\n}')
for p in [agent / 'ReplayUtf8.kt', agent / 'ToolContractFingerprint.kt']:
    (src / p.name).write_bytes(p.read_bytes())
    manifest['whole_files'][str(p.relative_to(root))] = hashlib.sha256(p.read_bytes()).hexdigest()

boundaries = {
    'GitHubHostBoundaries.kt': header + '''internal object GitHubStatusEvidence {
    fun fresh(receipt: JsonObject, now: Long, epoch: Long): Boolean = error("Excluded empty-intake status boundary")
}
internal object GitHubTargetPolicy {
    fun readSources(requirement: String): Set<String> = error("Excluded repository lifecycle policy boundary")
}
''',
    'BuildConfig.kt': '''package dev.chungjungsoo.gptmobile
internal object BuildConfig {
    const val APPLICATION_ID = "host.issue-remediation"
    const val VERSION_NAME = "UNKNOWN"
    const val VERSION_CODE = 0
    const val BUILD_TYPE = "HOST"
    const val APP_COMMIT = ""
    const val APP_SOURCE_REPOSITORY = ""
}
''',
    'Build.kt': '''package android.os
internal object Build {
    const val MANUFACTURER = "HOST"
    const val MODEL = "UNKNOWN"
    const val DEVICE = "UNKNOWN"
    object VERSION { const val SDK_INT = 0 }
}
'''
}
for name, content in boundaries.items():
    (src / name).write_text(content)
manifest['boundary_sources'] = {name: hashlib.sha256(content.encode()).hexdigest() for name, content in boundaries.items()}
manifest['exclusions'] = ['No Android device identity or execution', 'No tool dispatch or HTTP transport', 'No durable journal persistence or restart', 'No final evidence-renderer or request-contract expansion', 'No repository lifecycle policy evaluation']
classes = ['GitHubIssueRepairOnlyTest']
for name in classes:
    p = root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github' / (name + '.kt')
    (src / p.name).write_text(p.read_text())
    manifest['whole_files'][str(p.relative_to(root))] = hashlib.sha256(p.read_bytes()).hexdigest()
    manifest['test_cases'][name] = re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', p.read_text())
files = sorted(src.glob('*.kt'))
r = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(out / 'tests.jar')] + list(map(str, files)), capture_output=True, text=True)
(out / 'compile.log').write_text(r.stdout + r.stderr)
print(r.stdout + r.stderr)
manifest['compile_exit'] = r.returncode
if not r.returncode:
    r = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore'] + ['dev.chungjungsoo.gptmobile.data.github.' + name for name in classes], capture_output=True, text=True)
    (out / 'junit.log').write_text(r.stdout + r.stderr)
    print(r.stdout + r.stderr)
    manifest['junit_exit'] = r.returncode
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
raise SystemExit(r.returncode)
