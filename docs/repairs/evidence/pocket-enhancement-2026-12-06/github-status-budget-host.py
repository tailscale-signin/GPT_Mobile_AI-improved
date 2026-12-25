"""Portable JVM validation of the complete status planner and receipt evaluator.

The earlier portable harness supplies exact schema/contract dependencies. Its
generation phase only is reused; no prior binaries or private fixtures are read.
All status owners and the selected JUnit class are compiled from repository
source. --revision pins production sources while tests stay on the worktree.
"""
from pathlib import Path
import argparse
import hashlib
import json
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--deps', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--revision')
options = parser.parse_args()
bootstrap = options.repo / 'docs/repairs/evidence/pocket-full-repair-2026-12-06/github-source-binding-host.py'
bootstrap_code = bootstrap.read_text()
sys.argv = [str(bootstrap), '--repo', str(options.repo), '--deps', str(options.deps), '--out', str(options.out), '--overlay-tests']
if options.revision:
    sys.argv += ['--revision', options.revision]
namespace = {}
exec(compile(bootstrap_code.split("\ncp=", 1)[0], str(bootstrap), 'exec'), namespace)
for key in ['src', 'base', 'testbase', 'read', 'add', 'part', 'effective', 'hashes', 'header', 'line', 'block', 'between']:
    globals()[key] = namespace[key]
for name in list(effective):
    if name.endswith('Test.kt') or name == 'StatusLookupBoundary.kt':
        (src / name).unlink()
        effective.pop(name)
for name in ['GitHubStatusRequest', 'GitHubStatusEvidence', 'GitHubStatusPolicyEvidence']:
    add(base + 'github/' + name + '.kt')
part(base + 'github/GitHubLookupRoute.kt', 'GitHubLookupRoute.kt',
     lambda s: header('github') + s[s.index('internal enum class GitHubLookupRoute'):s.index('    /** Match an admitted facade')] +
     s[s.index('    data class Request('):s.index('/** An ordinary chat')],
     'Exact native lookup intent enum and parser; official MCP tool matching and repository admission excluded.')
part(base + 'github/GitHubPolicyResponseObservation.kt', 'GitHubPolicyResponseObservation.kt',
     lambda s: header('github') + 'internal object GitHubPolicyResponseObservation {\n' +
     line(s, 'private const val SCHEMA =') + '\n' +
     between(s, '        private val endpoints =', '        fun capture(') +
     s[s.index('        fun policyFields('):s.rfind('\n    }')] + '\n}\n',
     'Exact policy receipt projection, bounded vocabulary, and validation; Ktor response capture excluded.')
add(testbase + 'github/GitHubStatusPlanningBudgetTest.kt')
part(base + 'github/GitHubQuickWorkflow.kt', 'GitHubQuickWorkflow.kt',
     lambda s: header('github') + line(s, 'data class GitHubQuickWorkflow(') + '\n    companion object {\n        val defaults = listOf(\n' +
     line(s, 'GitHubQuickWorkflow("status",').rstrip(',') + '\n        )\n    }\n}\n',
     'Exact repository-health preset DTO and status row. Unrelated workflow preset rows excluded.')
legacy_methods = [
    'truncatedRefreshCannotBorrowTheEarlierCompleteTraversal',
    'aClippedMiddlePageReacquiresItsSuffixOnceAtTheSelectedSha',
    'reserveTheLastAffordableCheckPagesOnlyForAnAcceptedRequirement',
    'overlappingCommitChecksRestartOnceOnTheSameHeadAndNeedFreshTrailingPages',
    'aRefreshedPartialPullListDoesNotInheritAnEarlierEmptyInventory',
    'mixedPullPageSizesCannotProveTheOpenReviewInventoryComplete',
    'mixedCheckPageSizesCannotCompleteEvenWhenCountsCoincidentallyMatch',
]
part(testbase + 'github/GitHubStatusCorrectnessTest.kt', 'GitHubStatusCorrectnessHostTest.kt',
     lambda s: '\n'.join(row for row in s[:s.index('    @Test')].splitlines()
                          if not (row.startswith('import ') and row.rsplit('.', 1)[-1] in
                                  {'AgentTool', 'AgentToolResult', 'ProgressiveToolCatalog', 'ToolResultContent', 'runBlocking'})).replace(
                                      'class GitHubStatusCorrectnessTest', 'class GitHubStatusCorrectnessHostTest') + '\n' +
     '\n\n'.join(block(s, '    @Test fun ' + name + '(') for name in legacy_methods) + '\n\n' +
     s[s.index('    private fun scoped('):],
     'Exact seven existing planner/pagination/review-coverage regression methods and fixture helpers; wrapper, rendering and full catalog tests excluded.')

files = sorted(src.glob('*.kt'))
classpath = ':'.join(str(p) for p in sorted(options.deps.glob('*.jar')) if not p.name.startswith('ktlint'))
receipt = {
    'observed_head': subprocess.check_output(['git', 'rev-parse', options.revision or 'HEAD'], cwd=options.repo, text=True).strip(),
    'immutable_revision': options.revision,
    'test_overlay': True,
    'legacy_methods': legacy_methods,
    'bootstrap_sha256': hashlib.sha256(bootstrap_code.encode()).hexdigest(),
    'whole': sorted(v['parent'] for v in effective.values() if v['kind'] == 'whole'),
    'slices': [{k: v for k, v in row.items() if k != 'kind'} for _, row in sorted(effective.items()) if row['kind'] == 'slice'],
    'ports': {name: {'scope': row['scope']} for name, row in sorted(effective.items()) if row['kind'] == 'port'},
    'source_hashes': hashes,
    'compiled_hashes': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
    'limitations': 'Actual complete status planner, receipt coverage, policy evidence and JUnit fixtures. Host JVM only; no HTTP, Android, provider runner, persistent repository store or live GitHub validation. Previous harness ports remain declared but are not entered by status fixtures. Exact budget scheduling and receipt evaluation are not replaced.'
}
command = ['java', '-Xmx768m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
           '-Xplugin=' + str(options.deps / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
           '-classpath', classpath, '-d', str(options.out / 'classes')] + [str(p) for p in files]
result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(options.out / 'compile.log').write_text(result.stdout)
receipt['compile_exit'] = result.returncode
if result.returncode == 0:
    result = subprocess.run(['java', '-ea', '-Xmx512m', '-cp', str(options.out / 'classes') + ':' + classpath,
                             'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubStatusPlanningBudgetTest',
                             'dev.chungjungsoo.gptmobile.data.github.GitHubStatusCorrectnessHostTest'],
                            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (options.out / 'junit.log').write_text(result.stdout)
    receipt['junit_exit'] = result.returncode
(options.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(result.stdout)
sys.exit(result.returncode)
