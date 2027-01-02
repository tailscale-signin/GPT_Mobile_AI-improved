#!/usr/bin/env python3
"""Run whole diagnostic capture/summary owners with the current JVM tests.

The only port is the opaque CapturedProviderAuthority type carried by a heap
exception. Its coroutine key uses an exact declaration from RequestAuthorizationGuard.
Provider admission, Android database collectors and UI rendering are not exercised.
Real ZIP writing, validation, capture resume and recovery text are.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
out = args.out.resolve()
out.mkdir(parents=True, exist_ok=True)
names = [
    'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
    'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
    'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
    'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
    'junit-4.13.2.jar', 'hamcrest-core-1.3.jar'
]
verification = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
ns = {'v': verification.tag.split('}')[0].lstrip('{')}
checksums = {
    artifact.attrib['name']: {entry.attrib['value'] for entry in artifact.findall('v:sha256', ns)}
    for artifact in verification.findall('.//v:artifact', ns)
    if artifact.attrib['name'] in names
}
jars = []
for name in names:
    jar = args.dependencies.resolve() / name
    if not jar.is_file() or hashlib.sha256(jar.read_bytes()).hexdigest() not in checksums.get(name, set()):
        raise SystemExit('Missing or unverified pinned dependency: ' + name)
    jars.append(jar)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/'
paths = [base + name + '.kt' for name in (
    'StagedDiagnosticCapture', 'DiagnosticArchiveBundle', 'DiagnosticExportScope', 'DiagnosticEvidencePreflight', 'DiagnosticCaptureRecovery', 'DiagnosticCaptureMemoryPolicy',
    'DiagnosticCaptureTimings', 'DiagnosticIntervalCoverage', 'DiagnosticExportMemory', 'DiagnosticExportGate',
    'DiagnosticRecordChunks', 'DiagnosticPayloadReferences', 'DiagnosticPayloadBodies',
    'DiagnosticInvocationCoverage', 'JavaHeapWorkGate', 'BackgroundPreparationSignal',
    'IntelligencePreparationMemory', 'IntelligenceMemoryPressure'
)] + [
    'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummary.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportScopeTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticEvidencePreflightTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureContinuationTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummaryTest.kt'
]
port = out / 'CapturedProviderAuthority.kt'
port.write_text('package dev.chungjungsoo.gptmobile.data.context\nclass CapturedProviderAuthority\n')
guard_path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAuthorizationGuard.kt'
guard_source = (root / guard_path).read_text()
guard_declaration = guard_source[guard_source.index('internal class RequestAuthorizationGuard'):guard_source.index('\ninternal fun AgentProviderSession.withRequestAuthorization')]
guard = out / 'RequestAuthorizationGuard.kt'
guard.write_text('package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\n' + guard_declaration + '\n')
manifest = {
    'scope': __doc__,
    'base_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'source_state': 'Working source is identified by whole-file SHA-256; base_revision is not a claim that the working tree is committed.',
    'whole_files': {name: hashlib.sha256((root / name).read_bytes()).hexdigest() for name in paths},
    'port_sha256': hashlib.sha256(port.read_bytes()).hexdigest(),
    'declaration_slice': {'path': guard_path, 'source_sha256': hashlib.sha256((root / guard_path).read_bytes()).hexdigest(), 'declaration_sha256': hashlib.sha256(guard_declaration.encode()).hexdigest()},
    'dependencies': {jar.name: hashlib.sha256(jar.read_bytes()).hexdigest() for jar in jars}
}
classpath = ':'.join(map(str, jars))
command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
           '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
           '-d', str(out / 'tests.jar')] + [str(root / name) for name in paths] + [str(port), str(guard)]
compiled = subprocess.run(command, capture_output=True, text=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if compiled.returncode == 0:
    tested = subprocess.run([
        'java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + classpath, 'org.junit.runner.JUnitCore',
        'dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCaptureTest',
        'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportScopeTest',
        'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticEvidencePreflightTest',
        'dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCaptureContinuationTest',
        'dev.chungjungsoo.gptmobile.presentation.ui.chat.DiagnosticExportSummaryTest'
    ], capture_output=True, text=True)
    (out / 'junit.log').write_text(tested.stdout + tested.stderr)
    manifest['test_exit'] = tested.returncode
    print(tested.stdout + tested.stderr)
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
raise SystemExit(compiled.returncode or manifest.get('test_exit', 1))
