from pathlib import Path
import hashlib
import json
import subprocess

repo = Path('/workspace/scratch/8d9a3890e6da/repo')
output = Path(__file__).parent
deps = Path('/workspace/scratch/9c85f625932e/intake/hostdeps')
dao_path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/AgentPersistenceDao.kt'
test_path = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/ToolEventRecorderTest.kt'
voice_path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceipts.kt'
texts = {path: (repo / path).read_text() for path in [dao_path, test_path, voice_path]}
signature = next(line.strip().removesuffix(' {') for line in texts[dao_path].splitlines() if line.strip().startswith('suspend fun updateMessage('))
fixed = next(line.strip() for line in texts[test_path].splitlines() if line.strip().startswith('override suspend fun updateMessage('))
voice_import = next(line for line in texts[test_path].splitlines() if line.startswith('import ') and line.endswith('.VoiceRevisionInsertion'))
baseline_text = subprocess.check_output(['git', 'show', 'fa4fbcab32c77da60d5ce806c8b6a0fa54512de1:' + test_path], cwd=repo, text=True)
baseline = next(line.strip() for line in baseline_text.splitlines() if line.strip().startswith('override suspend fun updateMessage('))
unused = next(line.strip() for line in texts[test_path].splitlines() if line.strip().startswith('private fun <T> unused()'))
insertion = next(line for line in texts[voice_path].splitlines() if line.startswith('enum class VoiceRevisionInsertion '))
jars = sorted(path for path in deps.glob('*.jar') if not path.name.startswith('ktlint'))
classpath = ':'.join(map(str, jars))
results = {}
for name, override in [('baseline', baseline), ('fixed', fixed)]:
    destination = output / name
    destination.mkdir(exist_ok=True)
    (destination / 'Api.kt').write_text('package review\nimport dev.chungjungsoo.gptmobile.data.database.entity.MessageV2\ninterface AgentPersistenceDao {\n' + signature + '\n}\n')
    selected_imports = voice_import + '\n' if name == 'fixed' else ''
    (destination / 'Fake.kt').write_text('package review\nimport dev.chungjungsoo.gptmobile.data.database.entity.MessageV2\n' + selected_imports + 'class RecordingDao : AgentPersistenceDao {\n' + override + '\n' + unused + '\n}\n')
    (destination / 'VoiceRevisionInsertion.kt').write_text('package dev.chungjungsoo.gptmobile.data.voice\n' + insertion + '\n')
    (destination / 'MessageV2.kt').write_text('package dev.chungjungsoo.gptmobile.data.database.entity\nclass MessageV2\n')
    command = ['java', '-Xmx256m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(destination / 'contract.jar')] + list(map(str, sorted(destination.glob('*.kt'))))
    compiled = subprocess.run(command, text=True, capture_output=True)
    (destination / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    results[name] = {'exit_code': compiled.returncode, 'command': command, 'override': override, 'compiler_diagnostics': compiled.stdout + compiled.stderr}
assert results['baseline']['exit_code'] != 0 and 'overrides nothing' in results['baseline']['compiler_diagnostics']
assert results['fixed']['exit_code'] == 0
lint_command = ['java', '-Xmx256m', '-jar', str(deps / 'ktlint-cli-1.3.1-all.jar'), test_path]
lint = subprocess.run(lint_command, cwd=repo, text=True, capture_output=True)
(output / 'ktlint.log').write_text(lint.stdout + lint.stderr)
assert lint.returncode == 0
whitespace = subprocess.run(['git', 'diff', '--check', '--', test_path], cwd=repo, text=True, capture_output=True)
assert whitespace.returncode == 0
assert (repo / test_path).read_bytes() == subprocess.check_output(['git', 'show', 'HEAD:' + test_path], cwd=repo)
receipt = {
    'scope': 'Compile-contract regression using the exact current DAO method declaration, actual fake override and unused body, and actual VoiceRevisionInsertion enum. Other DAO members and message fields are outside this proof; MessageV2 is an explicit opaque type port. This does not execute ToolEventRecorder behavior, compile the full DAO, or qualify Android unit compilation.',
    'source_sha256': {path: hashlib.sha256((repo / path).read_bytes()).hexdigest() for path in texts},
    'source_head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(),
    'incoming_test_matches_head': True,
    'slices': {'production_signature': signature, 'enum': insertion, 'unused': unused, 'actual_fake_import': voice_import},
    'results': results,
    'hosted_failure': {'run_id': 47711771843, 'job_id': 146281581743, 'head': 'fa4fbcab32c77da60d5ce806c8b6a0fa54512de1', 'diagnostic': 'NOTHING_TO_OVERRIDE', 'line': 1461},
    'validation': {'ktlint_1_3_1': 'PASS', 'ktlint_command': lint_command, 'git_diff_check': 'PASS', 'assertions_changed': False},
    'dependencies': [{'artifact': path.name, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()} for path in jars]
}
(output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print('Baseline rejected with NOTHING_TO_OVERRIDE; current exact signature compiles.')
