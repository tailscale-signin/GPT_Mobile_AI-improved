#!/usr/bin/env python3
"""Run the real incident projection and memory ownership predicate on the JVM.

The digest, operation-family function, PR stage names and wait enums are exact source slices;
their enclosing Android owners are not compiled. The existing Room recovery test
also covers the ordinary participant metadata, but this runner does not qualify
Android storage, scheduled worker execution, UI delivery or physical-device memory.
The production wake coordinator is executed to verify deadline settlement precedes
foreground dispatch eligibility and cannot start background inference.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--incident-baseline-ref')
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
pins = {
    artifact.attrib['name']: {row.attrib['value'] for row in artifact.findall('v:sha256', ns)}
    for artifact in verification.findall('.//v:artifact', ns)
    if artifact.attrib['name'] in names
}
jars = [args.dependencies.resolve() / name for name in names]
for jar in jars:
    if not jar.is_file() or digest(jar.read_bytes()) not in pins.get(jar.name, set()):
        raise SystemExit('Missing or unverified dependency: ' + jar.name)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
paths = [
    base + 'github/GitHubRunIncident.kt',
    base + 'agent/ReplayUtf8.kt',
    base + 'agent/LocalMemoryWaitOwnership.kt',
    base + 'agent/LocalMemoryWaitDiagnostics.kt',
    base + 'agent/ProviderWaitWakeResult.kt',
    tests + 'github/GitHubRunIncidentTest.kt',
    tests + 'agent/LocalMemoryWaitOwnershipTest.kt',
    tests + 'agent/LocalMemoryWaitDiagnosticsTest.kt',
    tests + 'agent/ProviderWaitWakeTest.kt'
]
slices = {}


def source_line(path, marker):
    text = (root / path).read_text()
    selected = next(line for line in text.splitlines() if marker in line)
    slices.setdefault(path, {'source_sha256': digest(text.encode()), 'declarations': []})['declarations'].append(digest(selected.encode()))
    return selected


family_path = base + 'github/GitHubOperationFamily.kt'
family_text = (root / family_path).read_text()
family = family_text[family_text.index('internal fun String.githubOperationFamily()'):family_text.index('\n\ninternal fun String.isGatewayRepositoryTool()')]
slices[family_path] = {'source_sha256': digest(family_text.encode()), 'slice_sha256': digest(family.encode())}
port = out / 'IncidentSourceSlices.kt'
port.write_text(
    'package dev.chungjungsoo.gptmobile.data.github\n'
    'import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\n'
    'internal object GitHubEvidenceBook {\n' +
    source_line(base + 'github/GitHubEvidenceBook.kt', 'fun digest(value: String)') + '\n}\n' +
    'internal object GitHubPrReadStage {\n' +
    source_line(base + 'github/GitHubPrReadStage.kt', 'val stages = setOf(') + '\n}\n' + family + '\n'
)
wait_path = base + 'agent/ProviderWaitSchedulingResult.kt'
wait_source = (root / wait_path).read_text()
wait_enum = wait_source[wait_source.index('    enum class NoWaitReason {'):wait_source.index('\n\n    val waiting:')]
wait_port = out / 'MemoryWaitSourceSlices.kt'
wait_port.write_text(
    'package dev.chungjungsoo.gptmobile.data.agent\n'
    'internal object ProviderWaitSchedulingResult {\n' + wait_enum + '\n' +
    source_line(wait_path, 'val noWaitReasons =') + '\n' +
    source_line(wait_path, 'val schedulerStates =') + '\n}\n'
)
slices[wait_path]['declarations'].append(digest(wait_enum.encode()))
sources = [root / name for name in paths]
if args.incident_baseline_ref:
    baseline = subprocess.check_output(
        ['git', 'show', args.incident_baseline_ref + ':' + paths[0]], cwd=root
    )
    original = out / 'GitHubRunIncident.kt'
    original.write_bytes(baseline)
    sources[0] = original
manifest = {
    'scope': __doc__,
    'base_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'incident_baseline_ref': args.incident_baseline_ref,
    'compiled_files': {name: digest(source.read_bytes()) for name, source in zip(paths, sources)},
    'source_slices': slices,
    'dependency_sha256': {jar.name: digest(jar.read_bytes()) for jar in jars},
    'runner_sha256': digest(Path(__file__).read_bytes())
}
cp = ':'.join(map(str, jars))
compiled = subprocess.run(
    ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
     '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
     '-d', str(out / 'tests.jar')] + [str(source) for source in sources] + [str(port), str(wait_port)],
    capture_output=True, text=True
)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if compiled.returncode == 0:
    tested = subprocess.run(
        ['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore',
         'dev.chungjungsoo.gptmobile.data.github.GitHubRunIncidentTest',
         'dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitOwnershipTest',
         'dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitDiagnosticsTest',
         'dev.chungjungsoo.gptmobile.data.agent.ProviderWaitWakeTest'],
        capture_output=True, text=True
    )
    (out / 'junit.log').write_text(tested.stdout + tested.stderr)
    manifest['test_exit'] = tested.returncode
    print(tested.stdout + tested.stderr)
(out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
raise SystemExit(compiled.returncode or manifest.get('test_exit', 1))
