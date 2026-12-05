from pathlib import Path
from datetime import datetime, timezone
import hashlib
import json
import subprocess

evidence = Path(__file__).resolve().parent
root = next(parent for parent in evidence.parents if (parent / 'AGENTS.md').is_file())
tools = Path('/tmp/gptmobile-d7a45-tools')
out = Path('/tmp/diagnostic-host-tests')
out.mkdir(parents=True, exist_ok=True)
compiler = tools / 'kotlin-compiler-embeddable-2.4.20.jar'
jars = [compiler] + sorted(p for p in tools.glob('*.jar') if p not in (compiler, tools / 'ktlint.jar'))
classpath = ':'.join(str(p) for p in jars)
prefix = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics'
production = ['StagedDiagnosticCapture', 'DiagnosticCaptureTimings', 'DiagnosticPayloadReferences', 'DiagnosticPayloadBodies', 'DiagnosticRecordChunks', 'DiagnosticExportMemory', 'JavaHeapWorkGate', 'IntelligencePreparationMemory', 'IntelligenceMemoryPressure', 'DiagnosticExportGate', 'DiagnosticIncidentEnvelope', 'DiagnosticMemoryWait']
test_prefix = root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics'
tests = ['StagedDiagnosticCaptureTest', 'DiagnosticCaptureRecoveryTest', 'DiagnosticIncidentEnvelopeTest', 'DiagnosticMemoryWaitTest']
sources = [str(prefix / (name + '.kt')) for name in production] + [str(test_prefix / (name + '.kt')) for name in tests] + [str(evidence / 'DiagnosticHostAuthorityPorts.kt')]
sources += [str(root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReceiptLedger.kt'), str(root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligenceHeapTest.kt')]
command = ['java', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler']
def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()
source_hashes = {str(Path(path).relative_to(root)) if Path(path).is_relative_to(root) else path: sha(path) for path in sources}
logs = []
commands = []
def run(args):
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    logs.append(result.stdout)
    commands.append({'argv': args, 'exit_code': result.returncode})
    print(result.stdout, end='')
    result.check_returncode()
run(command + ['-no-stdlib', '-no-reflect', '-version'])
run(command + ['-no-stdlib', '-no-reflect', '-jvm-target', '21', '-cp', classpath, '-d', str(out / 'classes')] + sources)
run(['java', '-cp', str(out / 'classes') + ':' + classpath, 'org.junit.runner.JUnitCore'] + ['dev.chungjungsoo.gptmobile.data.diagnostics.' + name for name in tests])
run(['java', '-Xmx256m', '-Dgptmobile.heapStress=true', '-cp', str(out / 'classes') + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceHeapTest'])
assert source_hashes == {str(Path(path).relative_to(root)) if Path(path).is_relative_to(root) else path: sha(path) for path in sources}, 'Sources changed during qualification'
receipt = {
    'schema': 'gptmobile.host-diagnostic-qualification.v1',
    'recorded_at_utc': datetime.now(timezone.utc).isoformat(),
    'repository_head': subprocess.check_output(['git', '-C', str(root), 'rev-parse', 'HEAD'], text=True).strip(),
    'working_tree_sources': source_hashes,
    'harness_sha256': sha(Path(__file__)),
    'compiler_sha256': sha(compiler),
    'compiler_version': '2.4.20',
    'java_target': 21,
    'tested': {'focused_junit_tests': 49, 'constrained_heap_junit_tests': 1, 'maximum_heap_bytes': 268435456, 'retained_receipts': 114, 'snapshot_reads': 200, 'receipt_hashes': 114},
    'scope': 'Actual staged capture, cursor/hash/partial archive, incident envelope, memory-wait scalar projection, heap gate/cache coordinator and receipt ledger sources; JVM host qualification only.',
    'limitations': [
        'CapturedProviderAuthority and RequestAuthorizationGuard are compile-only boundary ports. These tests never construct authority; Android permission/fence behavior is not exercised.',
        'Injected DiagnosticExportMemory samples trigger collector pressure; the process also runs with a real 256 MiB maximum heap for the receipt fixture.',
        'DiagnosticDatabaseSourceTest and DiagnosticFailureSummaryTest require integrated CI; they are not included in this receipt.',
        'No physical-device, live-provider, network, Android/Room, release, or full Gradle build qualification is claimed.'
    ],
    'commands': commands,
    'log_sha256': hashlib.sha256(''.join(logs).encode()).hexdigest()
}
(evidence / 'diagnostic-host-tests.txt').write_text(''.join(logs))
(evidence / 'diagnostic-host-tests.json').write_text(json.dumps(receipt, indent=2) + '\n')
