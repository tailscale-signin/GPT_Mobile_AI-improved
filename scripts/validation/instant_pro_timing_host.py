#!/usr/bin/env python3
"""Run source-bound input/model/draw timing regressions without Android or provider execution.

Timing implementation and tests are whole production files. Journal event and output identity
declarations are exact source slices. Unused event payload types are explicit boundary ports;
this does not qualify journal persistence, Compose rendering, APK provenance or live latency.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def sha(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('--out must be new or empty')
    sources = out / 'sources'
    sources.mkdir(parents=True)
    receipt = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'runner_sha256': sha(Path(__file__).read_bytes()), 'whole_files': {}, 'declarations': {}, 'ports': {}, 'dependencies': {}}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'

    def whole(path):
        raw = (root / path).read_bytes()
        (sources / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = sha(raw)

    def declaration(path, start, end):
        raw = (root / path).read_bytes()
        text = raw.decode()
        first = text.index(start)
        value = text[first:text.index(end, first)]
        receipt['declarations'][path] = {'source_sha256': sha(raw), 'declaration_sha256': sha(value.encode()), 'start': start, 'end': end}
        return value

    whole(base + 'diagnostics/DiagnosticDrawTiming.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDrawTimingTest.kt')
    header = 'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.Serializable\n'
    (sources / 'Events.kt').write_text(header + declaration(base + 'diagnostics/RunDiagnosticJournal.kt', '@Serializable\nenum class RunDiagnosticKind', '\n/** Typed lifecycle'))
    (sources / 'Output.kt').write_text(header + declaration(base + 'diagnostics/OutputFingerprint.kt', '@Serializable\nenum class OutputTraceBoundary', '\n/** Incremental visible'))
    ports = {
        'DiagnosticPorts.kt': header + 'enum class PreparationPhase { SOURCE_COLLECTION }\nclass ProviderFailureReceipt\nclass TaskProgressObservation\nclass SearchEffortReceipt\n',
        'AgentPort.kt': 'package dev.chungjungsoo.gptmobile.data.agent\nenum class ObservedProgressStage { ANSWER }\n',
        'LocalPort.kt': 'package dev.chungjungsoo.gptmobile.data.localruntime\nclass LocalAdmissionReceipt\n',
        'ContextPort.kt': 'package dev.chungjungsoo.gptmobile.data.context\nclass RequestRejectionReceipt\n'
    }
    for name, content in ports.items():
        (sources / name).write_text(content)
        receipt['ports'][name] = sha(content.encode())
    metadata = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
    for node in metadata.iter():
        node.tag = node.tag.split('}')[-1]
    pins = {}
    for artifact in metadata.findall('.//artifact'):
        pins.setdefault(artifact.get('name'), set()).update(item.get('value') for item in artifact.findall('sha256'))
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-2.4.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'annotations-23.0.0.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [args.dependencies.resolve() / name for name in names]
    for jar in jars:
        digest = sha(jar.read_bytes())
        if digest not in pins.get(jar.name, set()):
            raise SystemExit('Repository dependency mismatch: ' + jar.name)
        receipt['dependencies'][jar.name] = digest
    cp = ':'.join(map(str, jars))
    compiled = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                               '-d', str(out / 'tests.jar'), *map(str, sorted(sources.glob('*.kt')))], capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    result = compiled
    if compiled.returncode == 0:
        result = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore',
                                 'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticDrawTimingTest'], capture_output=True, text=True, timeout=60)
        (out / 'junit.log').write_text(result.stdout + result.stderr)
        receipt['test_exit'] = result.returncode
        found = re.search(r'OK \((\d+) tests\)', result.stdout)
        receipt['tests_passed'] = int(found.group(1)) if found else None
    receipt['source_unchanged'] = all(sha((root / path).read_bytes()) == digest for path, digest in receipt['whole_files'].items()) and all(
        sha((root / path).read_bytes()) == item['source_sha256'] for path, item in receipt['declarations'].items())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(result.stdout + result.stderr)
    raise SystemExit(result.returncode or (0 if receipt['source_unchanged'] else 1))


if __name__ == '__main__':
    main()
