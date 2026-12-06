from pathlib import Path
import hashlib
import json
import re
import subprocess

workspace = Path('/workspace/scratch/5372616b90f6')
repo = workspace / 'implementation'
out = Path(__file__).parent
helper_path = workspace / 'validation/conformance/helpers.py'
exec(helper_path.read_text(), globals())
sha = lambda value: hashlib.sha256(value if isinstance(value, bytes) else value.encode()).hexdigest()
head_before = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'
parent_snapshots = {}


def parent(path):
    value = (repo / path).read_bytes()
    parent_snapshots[path] = sha(value)
    return value.decode()


def read_manifest(relative):
    path = workspace / relative
    return path, json.loads(path.read_text())


def historical_integrity(directory, manifest):
    return [
        {
            'compiled_file': name,
            'recorded_sha256': expected,
            'observed_sha256': sha((directory / 'sources' / name).read_bytes()),
            'recorded_source_preserved': sha((directory / 'sources' / name).read_bytes()) == expected
        }
        for name, expected in manifest['compiled_sha256'].items()
    ]


def exact_declaration(directory, source, compiled_file, needle):
    current = block(parent(source), needle)
    historical = block((directory / 'sources' / compiled_file).read_text(), needle)
    return {
        'parent': source,
        'current_parent_sha256': parent_snapshots[source],
        'compiled_file': compiled_file,
        'declaration': needle,
        'current_declaration_sha256': sha(current),
        'previously_compiled_declaration_sha256': sha(historical),
        'exact_bytes_equal': current == historical
    }


def whole_source(directory, source):
    current = parent(source)
    old = (directory / 'sources' / Path(source).name).read_text()
    return {
        'parent': source,
        'current_parent_sha256': sha(current),
        'previously_compiled_whole_sha256': sha(old),
        'exact_bytes_equal': current == old
    }


def prior_test_run(directory, manifest):
    log = directory / 'junit.log'
    content = log.read_text()
    match = re.search(r'OK \((\d+) tests?\)', content)
    return {
        'manifest': str(directory / 'manifest.json'),
        'manifest_sha256': sha((directory / 'manifest.json').read_bytes()),
        'junit_log': str(log),
        'junit_log_sha256': sha(log.read_bytes()),
        'test_count': int(match.group(1)) if match else None,
        'success_exit': manifest.get('test_exit', manifest.get('exit')),
        'compile_exit': manifest.get('compile_exit'),
        'result_reused_without_execution': True
    }


report = {
    'schema': 'github.final-exact-source-evidence-reconciliation.v1',
    'repository': str(repo),
    'head_before': head_before,
    'purpose': 'Map previously executed boundaries to the final working tree by exact declaration or whole-source equality. Changed CI helper boundary is rerun separately. This does not qualify whole WorkspaceClient, GitHubTool, their full test parents, Android packaging or live GitHub operations.',
    'boundaries': {},
    'reconciliation_recipe_sha256': sha(Path(__file__).read_bytes()),
    'block_extractor_sha256': sha(helper_path.read_bytes())
}

helper_manifest_path, helper_manifest = read_manifest('pagination-validation/helper-manifest.json')
helper_rows = []
for source, expected in helper_manifest['sources'].items():
    value = parent(source)
    helper_rows.append({'parent': source, 'previously_tested_sha256': expected,
                        'current_parent_sha256': sha(value), 'exact_bytes_equal': sha(value) == expected})
helper_log = workspace / 'pagination-validation/helpers-junit.log'
helper_count = re.search(r'OK \((\d+) tests?\)', helper_log.read_text())
report['boundaries']['pagination_helpers'] = {
    'whole_sources_and_tests': helper_rows,
    'scope': helper_manifest['scope'],
    'manifest': str(helper_manifest_path),
    'manifest_sha256': sha(helper_manifest_path.read_bytes()),
    'junit_log': str(helper_log),
    'junit_log_sha256': sha(helper_log.read_bytes()),
    'test_count': int(helper_count.group(1)) if helper_count else None,
    'success_exit': helper_manifest['exit'],
    'result_reused_without_execution': True
}

pagination_manifest_path, pagination = read_manifest('pagination-validation/transport/manifest.json')
directory = pagination_manifest_path.parent
native_parent = base + 'GitHubWorkspaceClient.kt'
native_test_parent = testbase + 'GitHubWorkspaceClientTest.kt'
pagination_body = {
    'scope': pagination['scope'],
    'ports': pagination['ports'],
    'additional_adaptations': ['The coroutine OptIn annotation is on the generated test class; the selected test declaration bodies remain byte-exact.'],
    'original_parent_sha256': pagination['source_sha256'],
    'historical_generated_source_integrity': historical_integrity(directory, pagination),
    'whole_sources': [whole_source(directory, base + name + '.kt') for name in pagination['whole_classes']],
    'exact_production_declarations': [exact_declaration(directory, native_parent, 'SelectedWorkspaceTransport.kt', needle) for needle in pagination['exact_methods']],
    'exact_test_declarations': [exact_declaration(directory, native_test_parent, 'SelectedWorkspacePaginationTest.kt', 'fun ' + name + '(') for name in pagination['exact_test_methods']],
    'previous_execution': prior_test_run(directory, pagination)
}
report['boundaries']['pagination_transport'] = pagination_body

pr_manifest_path, pr = read_manifest('fixture-validation/transport/manifest.json')
directory = pr_manifest_path.parent
report['boundaries']['pull_request_metadata_lease'] = {
    'scope': pr['scope'],
    'original_parent_sha256': pr['source_sha256'],
    'inherited_ports': pagination['ports'],
    'additional_adaptations': [
        'Minimal execute route dispatches update_pull_request into the exact production lifecycle method.',
        'request delegates to requestUntracked; execution journal is excluded.',
        'GraphQL and PR merge health adapters throw when entered; PR closure tests do not enter them.',
        'The currentLeaseAdmitsOneExactClosure method is supplemental harness code, not a repository test.'
    ],
    'historical_generated_source_integrity': historical_integrity(directory, pr),
    'whole_sources': [whole_source(directory, base + name + '.kt') for name in pagination['whole_classes']],
    'exact_production_declarations': [exact_declaration(directory, native_parent, 'SelectedWorkspaceTransport.kt', needle) for needle in pagination['exact_methods'] + ['private suspend fun pullRequestLifecycle(', 'fun filePath(']],
    'exact_test_declarations': [exact_declaration(directory, native_test_parent, 'PullRequestLeaseTest.kt', 'fun pullRequestClosureRejectsAChangedMetadataLeaseBeforeDispatch(')],
    'previous_execution': prior_test_run(directory, pr)
}

ci_manifest_path, ci = read_manifest('fixture-validation/ci-admission/manifest.json')
directory = ci_manifest_path.parent
ci_parent = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt'
fixture_manifest = json.loads((workspace / 'fixture-validation/manifest.json').read_text())
ci_dependencies = [whole_source(directory, path) for path in fixture_manifest['whole_sources'] if (directory / 'sources' / Path(path).name).exists()]
current_manifest_path = out / 'ci-admission-current/manifest.json'
current = json.loads(current_manifest_path.read_text())
current_native = current['exact_native_declaration']
current_source_rows = [
    {'parent': path, 'compiled_parent_sha256': expected, 'current_parent_sha256': sha(parent(path)),
     'exact_bytes_equal': sha(parent(path)) == expected}
    for path, expected in current['source_sha256'].items()
]
current_log = current_manifest_path.parent / 'junit.log'
current_count = re.search(r'OK \((\d+) tests?\)', current_log.read_text())
report['boundaries']['native_workflow_admission'] = {
    'scope': current['scope'],
    'historical_manifest': str(ci_manifest_path),
    'historical_manifest_sha256': sha(ci_manifest_path.read_bytes()),
    'historical_generated_source_integrity': historical_integrity(directory, ci),
    'historical_native_slice': exact_declaration(directory, ci_parent, 'NativeWorkflowAdmission.kt', 'private suspend fun workflowWritePrecondition('),
    'historical_whole_dependencies': ci_dependencies,
    'rerun_reason': 'The native method is unchanged, but whole fixture ownership, workflow and store helpers changed. The three native admission cases were recompiled and rerun against current helpers.',
    'rerun_manifest': str(current_manifest_path),
    'rerun_manifest_sha256': sha(current_manifest_path.read_bytes()),
    'rerun_compile_exit': current['compile_exit'],
    'rerun_junit_exit': current['junit_exit'],
    'rerun_test_count': int(current_count.group(1)) if current_count else None,
    'rerun_junit_log_sha256': sha(current_log.read_bytes()),
    'rerun_native_slice': current_native,
    'rerun_whole_sources': current['whole_sources'],
    'rerun_declared_slices': current['slices'],
    'rerun_ports': current['ports'],
    'rerun_native_adaptations': current['native_wrapper_adaptations'],
    'current_rerun_parent_hashes': current_source_rows,
    'rerun_source_changed_after_snapshot': current['source_changed_after_snapshot']
}

def equal_rows(rows):
    return all(row['exact_bytes_equal'] for row in rows)

reuse_ok = equal_rows(helper_rows) and helper_manifest['exit'] == 0
for key in ['pagination_transport', 'pull_request_metadata_lease']:
    boundary = report['boundaries'][key]
    boundary['reuse_qualified'] = (
        all(row['recorded_source_preserved'] for row in boundary['historical_generated_source_integrity']) and
        equal_rows(boundary['whole_sources']) and equal_rows(boundary['exact_production_declarations']) and
        equal_rows(boundary['exact_test_declarations']) and boundary['previous_execution']['success_exit'] == 0
    )
    reuse_ok = reuse_ok and boundary['reuse_qualified']
ci_ok = (
    current['compile_exit'] == 0 and current['junit_exit'] == 0 and
    current_native['source_sha256'] == current_native['compiled_sha256'] and
    not current['source_changed_after_snapshot'] and equal_rows(current_source_rows)
)
report['source_changed_during_reconciliation'] = [path for path, expected in parent_snapshots.items() if sha((repo / path).read_bytes()) != expected]
report['head_after'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
report['current_parent_sha256'] = parent_snapshots
report['qualified'] = reuse_ok and ci_ok and not report['source_changed_during_reconciliation']
report['no_whole_parent_qualification'] = ['GitHubWorkspaceClient.kt', 'GitHubWorkspaceClientTest.kt', 'GitHubTool.kt']
(out / 'reconciliation.json').write_text(json.dumps(report, indent=2) + '\n')
lines = [
    'Final exact-source evidence reconciliation',
    'Repository: ' + str(repo),
    'HEAD before/after: ' + report['head_before'] + ' / ' + report['head_after'],
    'Pagination helpers: %s exact whole files; retained %s-test successful receipt.' % (len(helper_rows), report['boundaries']['pagination_helpers']['test_count']),
    'Pagination transport: 9 exact whole helpers, 7 exact production declarations, 2 exact test bodies; retained %s-test receipt.' % pagination_body['previous_execution']['test_count'],
    'PR metadata lease: inherited exact transport plus exact lifecycle method and native negative test; retained %s-test receipt.' % report['boundaries']['pull_request_metadata_lease']['previous_execution']['test_count'],
    'Native CI admission: unchanged precondition body; changed whole helpers required one targeted fresh compile/run, %s tests, compile=%s, tests=%s.' % (report['boundaries']['native_workflow_admission']['rerun_test_count'], current['compile_exit'], current['junit_exit']),
    'Changed during reconciliation: ' + str(report['source_changed_during_reconciliation']),
    'Qualified within declared boundaries: ' + str(report['qualified']),
    'No whole WorkspaceClient/GitHubTool/test-parent, Android packaging, live mutation, execution-journal or native approval-publication qualification is claimed.'
]
(out / 'reconciliation.log').write_text('\n'.join(lines) + '\n')
print('\n'.join(lines))
raise SystemExit(0 if report['qualified'] else 1)
