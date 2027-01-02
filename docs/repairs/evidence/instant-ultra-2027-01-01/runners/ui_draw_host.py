#!/usr/bin/env python3
"""Source-bound Markdown policy/renderer and minimal measured-draw journal regressions.

Whole production policy, syntax cache, journal, privacy/dedup/retention helpers and
their existing tests execute against pinned Kotlin, Markdown and coroutine jars.
The journal test class omits three unrelated provider-failure fixtures. Platform
privacy singleton values, native heap sampling, unused receipt DTOs and BuildConfig
are explicit ports. SecretVault, observed stage and durable-crash declarations are
exact slices. This does not qualify Android/Compose layout, callbacks, encryption,
hardware frame presentation or full Gradle assembly.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    repo, out = args.repo.resolve(), args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('--out must be new or empty')
    src = out / 'sources'
    src.mkdir(parents=True)
    receipt = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(),
               'runner_sha256': digest(Path(__file__).read_bytes()), 'whole_files': {}, 'declarations': {}, 'ports': {}, 'dependencies': {}}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
    tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/'

    def whole(path):
        raw = (repo / path).read_bytes()
        (src / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def part(path, name, select):
        raw = (repo / path).read_bytes()
        selected = select(raw.decode())
        (src / name).write_text(selected)
        receipt['declarations'][name] = {'source': path, 'source_sha256': digest(raw), 'selected_sha256': digest(selected.encode())}

    for name in ['MarkdownPresentationPolicy', 'SettledMarkdownRenderer']:
        whole(base + 'presentation/ui/chat/' + name + '.kt')
        whole(tests + 'presentation/ui/chat/' + name + 'Test.kt')
    for name in ['TaskProgressObservation', 'TaskProgressTiming', 'RunDiagnosticJournal', 'RunJournalCompaction', 'RunJournalCoverage',
                 'RunJournalToolCoverage', 'RunHeapUsage', 'DiagnosticRecordChunks', 'OutputFingerprint', 'OutputLineageRegistry',
                 'PreparationTiming', 'DiagnosticDrawTiming']:
        whole(base + 'data/diagnostics/' + name + '.kt')

    def journal_tests(value):
        skipped = []
        def select(match):
            method = match.group()
            if 'ProviderFailureReceipt' in method:
                skipped.append(re.search(r'@Test fun (\w+)', method).group(1))
                return ''
            return method
        chosen = re.sub(r'    @Test fun[\s\S]*?(?=\n    @Test fun|\n    private class)', select, value)
        receipt['excluded_provider_failure_tests'] = skipped
        return chosen.replace('class RunDiagnosticJournalTest {', 'class RunDiagnosticJournalHostTest {')

    part(tests + 'data/diagnostics/RunDiagnosticJournalTest.kt', 'RunDiagnosticJournalHostTest.kt', journal_tests)
    part(base + 'data/security/SecretVault.kt', 'SecretVault.kt', lambda value:
         'package dev.chungjungsoo.gptmobile.data.security\n' + value[value.index('interface SecretVault {'):value.index('\nclass SecretVaultException')] + '\n')
    part(base + 'data/agent/AdaptiveProgressPolicy.kt', 'ObservedProgressStage.kt', lambda value:
         'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.Serializable\n@Serializable\n' + next(line for line in value.splitlines() if line.startswith('enum class ObservedProgressStage')) + '\n')
    part(base + 'data/diagnostics/CausalCrashEnvelope.kt', 'DurableCrashBoundary.kt', lambda value:
         'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.Serializable\nimport java.security.MessageDigest\n' +
         value[value.index('@Serializable\ninternal data class DurableCrashBoundary'):value.index('@Serializable\ninternal data class CausalCrashEnvelope')] +
         value[value.index('internal fun crashIdentityHash'):value.index('/** Independent of the async log ring')])

    ports = {
        'BuildConfig.kt': 'package dev.chungjungsoo.gptmobile\nobject BuildConfig {const val APP_COMMIT="' + 'a' * 40 + '"}\n',
        'DiagnosticPorts.kt': '''package dev.chungjungsoo.gptmobile.data.diagnostics
@kotlinx.serialization.Serializable class ProviderFailureReceipt { fun valid(): Boolean = error("Provider failures are outside this harness") }
@kotlinx.serialization.Serializable class SearchEffortReceipt
object AppLogRecorder { val privateSessionActive = false }
object IssueReportIncidents { val privateSession = kotlinx.coroutines.flow.MutableStateFlow(false) }
''',
        'RequestRejectionReceipt.kt': 'package dev.chungjungsoo.gptmobile.data.context\n@kotlinx.serialization.Serializable class RequestRejectionReceipt { fun valid(): Boolean = error("Request rejection is outside this harness") }\n',
        'LocalAdmissionReceipt.kt': 'package dev.chungjungsoo.gptmobile.data.localruntime\n@kotlinx.serialization.Serializable class LocalAdmissionReceipt\n',
        'NativeHeapPort.kt': 'package android.os\nobject Debug { fun getNativeHeapAllocatedSize(): Long = error("Native heap is unobserved on this host") }\n'
    }
    for name, content in ports.items():
        (src / name).write_text(content)
        receipt['ports'][name] = digest(content.encode())

    metadata = ET.parse(repo / 'gradle/verification-metadata.xml').getroot()
    for node in metadata.iter():
        node.tag = node.tag.split('}')[-1]
    pins = {}
    for artifact in metadata.findall('.//artifact'):
        pins.setdefault(artifact.get('name'), set()).update(item.get('value') for item in artifact.findall('sha256'))
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-2.4.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'annotations-23.0.0.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
             'markdown-jvm-0.7.9.jar', 'multiplatform-markdown-renderer-jvm-0.45.0.jar']
    jars = [args.dependencies.resolve() / name for name in names]
    for jar in jars:
        checksum = digest(jar.read_bytes())
        if checksum not in pins.get(jar.name, set()):
            raise SystemExit('Repository dependency mismatch: ' + jar.name)
        receipt['dependencies'][jar.name] = checksum
    cp = ':'.join(map(str, jars))
    compiler = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                '-no-stdlib', '-no-reflect', '-jvm-target', '17',
                '-Xplugin=' + str(args.dependencies.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
                '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(src.glob('*.kt')))]
    receipt['compile_command'] = compiler
    compiled = subprocess.run(compiler, capture_output=True, text=True, timeout=180)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    result = compiled
    if compiled.returncode == 0:
        command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp,
                   'org.junit.runner.JUnitCore',
                   'dev.chungjungsoo.gptmobile.presentation.ui.chat.MarkdownPresentationPolicyTest',
                   'dev.chungjungsoo.gptmobile.presentation.ui.chat.SettledMarkdownRendererTest',
                   'dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticJournalHostTest']
        receipt['test_command'] = command
        result = subprocess.run(command, capture_output=True, text=True, timeout=90)
        (out / 'junit.log').write_text(result.stdout + result.stderr)
        receipt['test_exit'] = result.returncode
        found = re.search(r'OK \((\d+) tests\)', result.stdout)
        receipt['tests_passed'] = int(found.group(1)) if found else None
    receipt['source_unchanged'] = all(digest((repo / path).read_bytes()) == value for path, value in receipt['whole_files'].items()) and all(
        digest((repo / value['source']).read_bytes()) == value['source_sha256'] for value in receipt['declarations'].values())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(result.stdout + result.stderr)
    raise SystemExit(result.returncode or (0 if receipt['source_unchanged'] else 1))


if __name__ == '__main__':
    main()
