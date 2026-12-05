from pathlib import Path
import hashlib
import json
import re
import subprocess
import sys

checkout = Path('/workspace/scratch/5372616b90f6/implementation')
workspace = Path('/workspace/scratch/5372616b90f6')
output = Path(__file__).parent
head_before = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=checkout, text=True).strip()

# Regenerate the original declared production dependencies and adaptation slices.
# Do not execute the original broad fixture suite or overwrite its old evidence.
fixture_recipe = workspace / 'fixture-validation/build.py'
fixture_prefix = fixture_recipe.read_text().split("\ncp=':", 1)[0]
fixture_prefix = fixture_prefix.replace(
    "repo=Path('/workspace/scratch/5372616b90f6/pagination-work')",
    "repo=Path('/workspace/scratch/5372616b90f6/implementation')"
)
exec(fixture_prefix, globals())
for test in src.glob('*Test.kt'):
    test.unlink()
whole[:] = [path for path in whole if (src / Path(path).name).exists()]
slices[:] = [entry for entry in slices if (src / entry['compiled_file']).exists()]

# Current PendingApproval depends only on these constants in this boundary.
# Grant capture, publication and native approval are not exercised here.
part(
    base + 'github/GitHubFixturePatchConsent.kt',
    'GitHubFixturePatchConsent.kt',
    lambda value: header('github') + 'internal object GitHubFixturePatchConsent {\n' +
    between(value, '    const val POLICY', '    data class Authority(') + '\n}\n',
    'Exact consent policy/source constants, source set and message only. Native grant capture, current authority and publication are outside this admission boundary.'
)

# Reuse the original native admission wrapper and its three supplemental tests.
# The complete workflowWritePrecondition body is freshly extracted from root.
admission_recipe = workspace / 'fixture-validation/build_ci_admission.py'
admission_source = admission_recipe.read_text()
admission_slice = admission_source[admission_source.index('native='):admission_source.index('\ncp=')]
exec(admission_slice, globals())
native_parent = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt'
hashes[native_parent] = hashlib.sha256((repo / native_parent).read_bytes()).hexdigest()
template = repo / '.github/workflows/codex-integration-fixture.yml'
# Resolve the template from the production constant rather than assuming its path.
fixture_source = (repo / (base + 'github/GitHubCiFixture.kt')).read_text()
template_path = re.search(r'const val PATH\s*=\s*"([^"]+)"', fixture_source).group(1)
template = repo / template_path
hashes[template_path] = hashlib.sha256(template.read_bytes()).hexdigest()

cp = (workspace / 'pagination-validation/transport/classpath.txt').read_text().strip()
compiler = Path('/workspace/scratch/72708befd9ea/validation/root/compiler-classpath.txt').read_text().strip()
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
compile_command = [java, '-Xmx640m', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                   '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', cp,
                   '-d', str(work / 'tests.jar')] + [str(path) for path in src.glob('*.kt')]
compiled = subprocess.run(compile_command, capture_output=True, text=True)
(work / 'compile.log').write_text(compiled.stdout + compiled.stderr)
print('compile', compiled.returncode, flush=True)
result = compiled
test_command = None
if compiled.returncode:
    print(compiled.stdout + compiled.stderr, flush=True)
else:
    test_command = [java, '-Xmx384m', '-cp', str(work / 'tests.jar') + ':' + cp,
                    'org.junit.runner.JUnitCore',
                    'dev.chungjungsoo.gptmobile.data.agent.tool.NativeWorkflowAdmissionTest']
    result = subprocess.run(test_command, cwd=repo, capture_output=True, text=True)
    (work / 'junit.log').write_text(result.stdout + result.stderr)
    print(result.stdout + result.stderr, flush=True)

compiled_hashes = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(src.glob('*.kt'))}
required_parents = set(whole) | {entry['parent'] for entry in slices} | {native_parent, template_path}
hashes = {path: digest for path, digest in hashes.items() if path in required_parents}
receipt = {
    'schema': 'github.native-ci-admission-host-qualification.v1',
    'repository': str(repo),
    'head_before': head_before,
    'head_after': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(),
    'compile_exit': compiled.returncode,
    'junit_exit': None if compiled.returncode else result.returncode,
    'test_classes': ['dev.chungjungsoo.gptmobile.data.agent.tool.NativeWorkflowAdmissionTest'],
    'scope': 'Only three native workflow admission behavior cases. Complete current workflowWritePrecondition and whole current fixture ownership/storage/workflow helpers. Exact declared supporting slices and ports retained. Real Ktor MockEngine GETs, no live GitHub dispatch, whole GitHubTool/WorkspaceClient/Android/DI/approval-publication qualification.',
    'whole_sources': whole,
    'slices': slices,
    'ports': ports,
    'native_wrapper_adaptations': [
        'NativeWorkflowAdmission constructor supplies MockEngine HttpClient and real GitHubOwnedFixtures ledger.',
        'FixtureAdapter delegates owned ref admission to ledger.workflowPlan; production outer WorkspaceClient routing not qualified.',
        'HTTP result adapter and HTTP failure formatting replace outer tool transport/result creation.',
        'No workflow mutation is dispatched; precondition reads and durable owned workflow plan are exercised.'
    ],
    'exact_native_declaration': {
        'parent': native_parent,
        'compiled_file': 'NativeWorkflowAdmission.kt',
        'needle': 'private suspend fun workflowWritePrecondition(',
        'source_sha256': hashlib.sha256(block(native, 'private suspend fun workflowWritePrecondition(').encode()).hexdigest(),
        'compiled_sha256': hashlib.sha256(block((src / 'NativeWorkflowAdmission.kt').read_text(), 'private suspend fun workflowWritePrecondition(').encode()).hexdigest()
    },
    'source_sha256': hashes,
    'compiled_sha256': compiled_hashes,
    'source_changed_after_snapshot': [path for path, digest in hashes.items() if hashlib.sha256((repo / path).read_bytes()).hexdigest() != digest],
    'recipe_sha256': {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in [Path(__file__), fixture_recipe, admission_recipe, workspace / 'validation/conformance/helpers.py']},
    'compile_command': compile_command,
    'test_command': test_command,
    'logs_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in [work / 'compile.log', work / 'junit.log'] if path.exists()}
}
(work / 'manifest.json').write_text(json.dumps(receipt, indent=2) + '\n')
sys.exit(result.returncode)
