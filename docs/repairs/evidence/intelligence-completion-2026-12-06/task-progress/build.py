from pathlib import Path
import hashlib
import json
import re
import subprocess

repo = Path('/workspace/scratch/8d9a3890e6da/repo')
root = Path(__file__).parent
deps = Path('/workspace/scratch/9c85f625932e/intake/hostdeps')
src = root / 'sources'
src.mkdir(exist_ok=True)
for path in src.glob('*.kt'):
    path.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}


def read(path):
    value = (repo / path).read_bytes()
    hashes[path] = hashlib.sha256(value).hexdigest()
    return value.decode()


def add(path):
    (src / Path(path).name).write_text(read(path))
    whole.append(path)


def part(path, name, select):
    value = select(read(path))
    (src / name).write_text(value)
    slices.append({'source': path, 'compiled': name, 'sha256': hashlib.sha256(value.encode()).hexdigest()})


for name in ['TaskProgressObservation', 'TaskProgressTiming', 'RunDiagnosticJournal', 'RunJournalCompaction', 'RunJournalCoverage', 'DiagnosticRecordChunks', 'OutputFingerprint', 'OutputLineageRegistry', 'PreparationTiming', 'DiagnosticTimeline', 'DiagnosticDrawTiming']:
    add(base + 'diagnostics/' + name + '.kt')
for name in ['GitHubCriterionTelemetry', 'GitHubCriterionContinuity', 'GitHubReceiptLedger']:
    add(base + 'github/' + name + '.kt')
classes = ['diagnostics.TaskProgressTimingTest', 'diagnostics.DiagnosticTimelineTest', 'diagnostics.DiagnosticDrawTimingTest', 'github.GitHubCriterionTelemetryTest', 'github.GitHubCriterionContinuityTest']
for name in classes:
    add(tests + name.replace('.', '/') + '.kt')


def journal_tests(value):
    def selected(match):
        method = match.group()
        return '' if 'ProviderFailureReceipt' in method else method
    return re.sub(r'    @Test fun[\s\S]*?(?=\n    @Test fun|\n    private class)', selected, value).replace('class RunDiagnosticJournalTest {', 'class RunDiagnosticJournalHostTest {')


part(tests + 'diagnostics/RunDiagnosticJournalTest.kt', 'RunDiagnosticJournalHostTest.kt', journal_tests)
classes.append('diagnostics.RunDiagnosticJournalHostTest')
part(base + 'security/SecretVault.kt', 'SecretVault.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.security\n' + value[value.index('interface SecretVault {'):value.index('\nclass SecretVaultException')] + '\n')
part(base + 'agent/AdaptiveProgressPolicy.kt', 'ObservedProgressStage.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.Serializable\n@Serializable\n' + next(line for line in value.splitlines() if line.startswith('enum class ObservedProgressStage')) + '\n')
part(base + 'github/GitHubEvidenceBook.kt', 'GitHubEvidenceBook.kt', lambda value: 'package dev.chungjungsoo.gptmobile.data.github\nimport java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n' + next(line for line in value.splitlines() if 'fun digest(value: String)' in line) + '\n}\n')
policy = read(base + 'github/GitHubEvidencePolicy.kt')
immutable = policy[policy.index('    fun immutable('):policy.index('    private fun historicalReview')]
ports['PolicyBoundary.kt'] = '''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
internal fun String.githubOperationFamily()=substringBefore("__")
private object GitHubOperationTool {fun immutableRead(tool:String,arguments:JsonObject):Boolean {check(arguments.isEmpty());return false}}
internal object GitHubEvidencePolicy {
 const val MAX_AGE_MS = 120_000L
 private fun JsonObject.string(key:String)=(get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
''' + immutable + '\n}\n'
ports['BuildConfig.kt'] = 'package dev.chungjungsoo.gptmobile\nobject BuildConfig {const val APP_COMMIT="' + 'a' * 40 + '"}\n'
ports['ProviderFailureReceipt.kt'] = 'package dev.chungjungsoo.gptmobile.data.diagnostics\n@kotlinx.serialization.Serializable class ProviderFailureReceipt {fun valid():Boolean=error("Provider failures are outside this telemetry harness")}\n'
ports['RequestRejectionReceipt.kt'] = 'package dev.chungjungsoo.gptmobile.data.context\n@kotlinx.serialization.Serializable class RequestRejectionReceipt {fun valid():Boolean=error("Request rejection is outside this telemetry harness")}\n'
ports['LocalAdmissionReceipt.kt'] = 'package dev.chungjungsoo.gptmobile.data.localruntime\n@kotlinx.serialization.Serializable class LocalAdmissionReceipt\n'
for name, value in ports.items():
    (src / name).write_text(value)
jars = sorted(p for p in deps.glob('*.jar') if not p.name.startswith('ktlint'))
jars.append(Path('/workspace/scratch/a9904276a0fc/verification-tools/kotlinx-coroutines-test-jvm-1.11.0.jar'))
cp = ':'.join(map(str, jars))
compile_command = ['java', '-Xmx768m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(deps / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(root / 'tests.jar')] + list(map(str, sorted(src.glob('*.kt'))))
c = subprocess.run(compile_command, text=True, capture_output=True)
(root / 'compile.log').write_text(c.stdout + c.stderr)
test_command = ['java', '-ea', '-Xmx256m', '-cp', str(root / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore'] + ['dev.chungjungsoo.gptmobile.data.' + name for name in classes]
t = subprocess.run(test_command, text=True, capture_output=True) if c.returncode == 0 else None
output = t.stdout + t.stderr if t else c.stdout + c.stderr
(root / 'junit.log').write_text(output)
receipt = {
    'scope': 'Actual complete typed observation/timing, diagnostic journal retention/privacy/compaction, timeline/draw helpers and criterion telemetry/continuity sources. Whole timing/timeline/draw/criterion tests, and every RunDiagnosticJournalTest method except its three unrelated ProviderFailureReceipt fixtures execute unchanged. SecretVault interface, observed-stage enum, digest declaration and immutable-policy body are exact source slices. Inactive provider/rejection/local-admission DTOs and BuildConfig are explicit ports; actual Android encryption, Room, Compose, full EvidenceBook and GitHubChatProgress wiring are not exercised here. Their native existing-owner regressions remain hosted gates.',
    'source_sha256': hashes,
    'whole_sources': whole,
    'slices': slices,
    'immutable_policy_sha256': hashlib.sha256(immutable.encode()).hexdigest(),
    'ports': {name: hashlib.sha256(value.encode()).hexdigest() for name, value in ports.items()},
    'dependencies': [{'artifact': jar.name, 'sha256': hashlib.sha256(jar.read_bytes()).hexdigest()} for jar in jars],
    'compile_command': compile_command,
    'test_command': test_command,
    'compile_exit': c.returncode,
    'test_exit': t.returncode if t else None,
    'junit': output,
}
(root / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(output)
raise SystemExit(c.returncode or (t.returncode if t else 1))
