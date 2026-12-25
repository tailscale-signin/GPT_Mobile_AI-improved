#!/usr/bin/env python3
"""Verify URL-origin isolation, reader fallback and saved-page receipt retention.

Runs whole origin/reader/integrity/UTF-8/JSON owners and whole JVM test classes. Saved-page
validation, append, retention and capacity declarations are copied unchanged from
their production owner; provider projection/orchestration is excluded. No Android
HTTP, provider generation, AgentRunner or persisted checkpoint integration is
qualified. The manifest binds every input and declaration to its exact bytes.
Typed saved-page integrity contracts compile unchanged; checkpoint quarantine
and recovery-notice serialization are not exercised by this retained test scope.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--baseline-origin', action='store_true')
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    if root == out or root in out.parents or out.exists() and any(out.iterdir()):
        parser.error('Use a new output directory outside the source checkout')
    source = out / 'source'
    source.mkdir(parents=True)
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
    jars = [args.dependencies.resolve() / name for name in names]
    for jar in jars:
        if digest(jar.read_bytes()) not in checksums.get(jar.name, set()):
            raise SystemExit('Unverified pinned dependency: ' + jar.name)
    manifest = {
        'scope': __doc__, 'base_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_state': 'Working bytes; base revision is not a claim that edits are committed.',
        'baseline_origin': args.baseline_origin, 'whole_files': {}, 'declarations': {},
        'dependencies': {jar.name: digest(jar.read_bytes()) for jar in jars},
        'runner_sha256': digest(Path(__file__).read_bytes())
    }
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = ['agent.tool.ReadUrlOriginTest', 'agent.ResearchReaderHealthTest',
             'agent.SavedPageReadingCapacityTest', 'agent.SavedPageReceiptRetentionTest']

    def whole(path):
        raw = (root / path).read_bytes()
        manifest['whole_files'][path] = digest(raw)
        (source / Path(path).name).write_bytes(raw)

    def selected(path, select):
        raw = (root / path).read_bytes()
        text = select(raw.decode())
        manifest['declarations'][path] = {'source_sha256': digest(raw), 'compiled_sha256': digest(text.encode())}
        (source / Path(path).name).write_text(text)

    for name in ['agent/tool/ReadUrlOrigin', 'agent/ResearchReaderHealth', 'agent/ToolOutcome', 'agent/ReplayUtf8', 'agent/ReplayJsonBytes', 'agent/SavedPageReadingIntegrity']:
        whole(base + name + '.kt')
    for name in tests:
        whole(test + name.replace('.', '/') + '.kt')
    header = 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n'
    selected(base + 'agent/SavedPageReading.kt', lambda text: header +
             text[text.index('internal object SavedPageReading'):text.index('    fun sources(')] +
             text[text.index('    fun append('):text.index('    private fun context(')] + '\n}\n')
    selected(base + 'agent/ToolResultDeliveryProof.kt', lambda text: header +
             text[text.index('internal object ToolResultDeliveryProof'):text.index('    fun digest(')] + '\n}\n')
    selected(base + 'agent/SavedPageDeterministicNotes.kt', lambda text: header +
             'internal object SavedPageDeterministicNotes {\n' +
             next(line for line in text.splitlines() if 'const val PRODUCER = ' in line) + '\n}\n')
    if args.baseline_origin:
        path = base + 'agent/tool/ReadUrlTool.kt'
        prior = subprocess.check_output(['git', 'show', manifest['base_revision'] + ':' + path], cwd=root, text=True)
        expression = next(line.strip().removeprefix('val authority = ') for line in prior.splitlines() if 'val authority = ' in line)
        if 'removePrefix("www.")' not in expression:
            raise SystemExit('Selected baseline no longer contains the original origin defect')
        baseline = 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport java.net.URI\nimport java.util.Locale\ninternal fun readUrlCacheOrigin(uri: URI): String = ' + expression.replace('current.', 'uri.') + '\n'
        (source / 'ReadUrlOrigin.kt').write_text(baseline)
        manifest['baseline_origin_source'] = {'path': path, 'source_sha256': digest(prior.encode()), 'compiled_sha256': digest(baseline.encode())}
    classpath = ':'.join(map(str, jars))
    command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
               '-d', str(out / 'tests.jar')] + list(map(str, sorted(source.glob('*.kt'))))
    compiled = subprocess.run(command, capture_output=True, text=True)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    manifest['compile_exit'] = compiled.returncode
    if compiled.returncode == 0:
        tested = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + classpath,
                                 'org.junit.runner.JUnitCore'] + ['dev.chungjungsoo.gptmobile.data.' + name for name in tests], capture_output=True, text=True)
        (out / 'junit.log').write_text(tested.stdout + tested.stderr)
        manifest['test_exit'] = tested.returncode
        print(tested.stdout + tested.stderr)
    else:
        print(compiled.stdout + compiled.stderr)
    manifest['source_mismatches'] = [path for path, expected in manifest['whole_files'].items() if digest((root / path).read_bytes()) != expected]
    manifest['source_mismatches'] += [path for path, binding in manifest['declarations'].items() if digest((root / path).read_bytes()) != binding['source_sha256']]
    (out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
    raise SystemExit(compiled.returncode or manifest.get('test_exit', 1) or bool(manifest['source_mismatches']))


if __name__ == '__main__':
    main()
