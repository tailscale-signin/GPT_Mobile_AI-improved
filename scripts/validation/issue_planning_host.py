#!/usr/bin/env python3
"""Source-exact issue intent, planning and restored work-kind regression scope.

Whole planners/intent/material owners execute with exact current declaration slices.
No Android network, authorization, durable store or final assessment pass is implied.
"""
from pathlib import Path
import argparse
import subprocess, re, json, hashlib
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
manifest = {'whole_files': {}, 'declaration_slices': {}, 'scope': 'Whole operation planner, issue intent and request material with exact current routing and binding declarations. No Android transport, authorization, durable issue-store, or final assessment qualification.'}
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
for n in ['GitHubOperationPlanner', 'GitHubIssueIntent', 'GitHubRequestMaterial', 'GitHubCapabilityRequest', 'GitHubDesignRequest', '../model/UiDemoIntent']:
    p = (base / (n + '.kt')).resolve()
    (src / p.name).write_text(p.read_text())
    manifest['whole_files'][str(p.relative_to(root))] = hashlib.sha256(p.read_bytes()).hexdigest()
# Use the live design-intent routing predicates without the Android preview renderer.
p = base.parent / 'agent/HtmlArtifactIntent.kt'
s = p.read_text()
intent = (between(s, 'package ', 'import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection')
          + between(s, 'internal object HtmlArtifactIntent {', '    private fun designGuidance(')
          + between(s, '    fun requested(request:', '    fun instruction(') + '}\n')
(src / p.name).write_text(intent)
manifest['declaration_slices'][str(p.relative_to(root))] = {
    'source_sha256': hashlib.sha256(p.read_bytes()).hexdigest(),
    'compiled_sha256': hashlib.sha256(intent.encode()).hexdigest(),
}
s = read('GitHubRepresentativeScope')
obj('GitHubRepresentativeScope', [line(s, m) for m in ['private val selection =', 'fun metadataLine(']])
s = read('GitHubIntegrationExecutionMode')
partial('GitHubIntegrationExecutionMode', between(s, 'internal enum class GitHubIntegrationExecutionMode', '    /** The native LiteRT') + '}')
s = read('GitHubTaskContinuity')
obj('GitHubTaskContinuity', [line(s, m) for m in ['private val workspaceHeader =', 'fun request(text:', 'fun offlineEvidence(']])
s = read('GitHubRequestCompletion')
partial('GitHubRequestCompletion', between(s, 'internal object GitHubRequestCompletion {', '    /** Only explicit work') + '\n' + line(s, 'fun id(requirement:') + '\n}')
s = read('GitHubIntegrationTestMode')
partial('GitHubIntegrationTestMode', between(s, 'internal enum class GitHubIntegrationTestMode', '        /** Called only when accepting') + '\n    }\n}')
s = read('GitHubChecklistScope')
partial('GitHubChecklistScope', between(s, 'internal object GitHubChecklistScope {', '    private val pendingReads') + '\n' + line(s, 'fun paginationMetadataLine(') + '\n}')
s = read('GitHubLookupRoute')
partial('GitHubLookupRoute', between(s, 'internal enum class GitHubLookupRoute', '    /** Match an admitted') + '\n' + between(s, '    data class Request(', '    companion object {') + '\n' + block(s, '    companion object {') + '\n}')
s = read('GitHubStatusRequest')
obj('GitHubStatusRequest', [block(s, '    fun matches(text:'), between(s, '    private fun scopedInspection', '    fun isGreeting')])
s = read('GitHubRepositoryLifecycle')
obj('GitHubRepositoryLifecycle', [block(s, '        fun intent(')])
s = read('GitHubRepositoryAcceptance')
obj('GitHubRepositoryAcceptance', [block(s, '    fun requiresAdditionalEvidence(')])
s = read('GitHubReviewComparison')
obj('GitHubReviewComparison', [line(s, m) for m in ['private val baselineSelector =', 'private val baselinePrefix =', 'private val quotedBaselinePrefix =', 'private val literalRef =', 'private val quotedMaterial =', 'const val PRESET_PARENT =', 'const val REVIEW_PRESET =', 'private enum class PullSelector ', 'const val CORE_INSTRUCTION =', 'const val DETAIL_INSTRUCTION =', 'const val INSTRUCTION =', 'private data class PullReview(']] + [block(s, m) for m in ['    private fun pullReview(', '    private fun request(', '    fun latestPullRequested(', '    fun matches(', '    fun snapshotRequested(']])
s = read('GitHubIssueRemediation')
partial('GitHubIssueRemediation', 'import dev.chungjungsoo.gptmobile.data.github.GitHubIssueIntent.WorkKind\ninternal object GitHubIssueRemediation {\n' + line(s, 'private const val SCHEMA =') + '\n' + line(s, 'private const val MAX_ISSUES =') + '\n' + block(s, '    data class Context(') + '\n' + '\n'.join((line(s, m) for m in ['fun requested(', 'fun repairsRequested(', 'fun closureRequested(', 'private fun workKind(', 'fun issueOnlyObligation('])) + '\n' + between(s, '    fun valid(', '    private fun matchingWorkKind(') + '\n' + block(s, '    private fun matchingWorkKind(') + '\n' + between(s, '    fun requirement(group:', '    fun requirements(task:') + '\n' + '\n'.join((line(s, m) for m in ['private fun number(', 'private fun JsonObject.text('])) + '\n}')
s = read('GitHubEvidenceBook')
partial('GitHubEvidenceBook', 'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n' + line(s, 'fun digest(value:') + '\n}')
p = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ReplayUtf8.kt'
(src / p.name).write_text(p.read_text())
manifest['whole_files'][str(p.relative_to(root))] = hashlib.sha256(p.read_bytes()).hexdigest()
for n in ['GitHubIssueIntentTest', 'GitHubOperationPlannerTest']:
    p = root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github' / (n + '.kt')
    (src / p.name).write_text(p.read_text())
    manifest['whole_files'][str(p.relative_to(root))] = hashlib.sha256(p.read_bytes()).hexdigest()
for name in ['GitHubIssueIntentTest', 'GitHubOperationPlannerTest']:
    content = (src / (name + '.kt')).read_text()
    manifest['test_cases'][name] = re.findall('@Test\\s+fun ([A-Za-z0-9_]+)\\(', content)
files = sorted(src.glob('*.kt'))
r = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', str(out / 'tests.jar')] + list(map(str, files)), capture_output=True, text=True)
(out / 'compile.log').write_text(r.stdout + r.stderr)
print(r.stdout + r.stderr)
manifest['compile_exit'] = r.returncode
if r.returncode:
    (out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
    raise SystemExit(r.returncode)
r = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubIssueIntentTest', 'dev.chungjungsoo.gptmobile.data.github.GitHubOperationPlannerTest'], capture_output=True, text=True)
(out / 'junit.log').write_text(r.stdout + r.stderr)
print(r.stdout + r.stderr)
manifest['junit_exit'] = r.returncode
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
raise SystemExit(r.returncode)
