"""Compile and run the GitHub publication policy with pinned host dependencies."""
import argparse
import hashlib
import json
import os
import platform
import re
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = 'dev.chungjungsoo.gptmobile.data.github'
BASE = 'app/src/{}/kotlin/' + PACKAGE.replace('.', '/') + '/'
SOURCES = [BASE.format('main') + 'GitHubPublicationFence.kt']
SUITES = [BASE.format('test') + 'GitHubPublicationFenceTest.kt']
LAUNCHER = 'scripts/validation/GatewayLedgerCases.java'
RUNNER = Path(__file__).resolve().relative_to(ROOT).as_posix()
BOUNDARY = [BASE.format('main') + 'GitHub' + owner + '.kt'
            for owner in ('WorkspaceClient', 'DispatchAccounting')]
BOUNDARY.extend('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/' + p + '.kt' for p in
                ('agent/tool/GitHubTool', 'agent/tool/AgentToolResolver', 'github/GatewayRepositoryOperations', 'github/GatewayEngineeringClient'))
BOUNDARY.extend(['gateway/v14/engineering_operations.py', 'gateway/v14/engineering_routes.py'])


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inputs():
    return {path: digest(ROOT / path) for path in SOURCES + SUITES + BOUNDARY + [LAUNCHER, RUNNER]}


def revision():
    return subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True, cwd=ROOT).strip()


def run(folder, output):
    lock = json.loads((folder / 'pinned-sha256.json').read_text())
    jars = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
            'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
            'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
            'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar']
    for name in jars:
        if digest(folder / name) != lock[name]:
            raise ValueError('Dependency mismatch for ' + name)
    cp = os.pathsep.join(str(folder / name) for name in jars)
    before, base = inputs(), revision()
    methods = []
    for file in SUITES:
        text = (ROOT / file).read_text()
        names = re.findall(r'@Test\s+fun (\w+)\(', text)
        if not names or text.count('@Test') != len(names):
            raise ValueError('Incomplete test selection in ' + file)
        methods.extend((PACKAGE + '.' + Path(file).stem, name) for name in names)
    with tempfile.TemporaryDirectory() as build:
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-cp', cp, '-d', build, LAUNCHER],
                       check=True, timeout=60, cwd=ROOT)
        subprocess.run(['java', '-Xmx700m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', build,
                        *SOURCES, *SUITES], check=True, timeout=180, cwd=ROOT)
        results = subprocess.check_output(['java', '-cp', build + os.pathsep + cp, 'GatewayLedgerCases',
                                           *[part for pair in methods for part in pair]], text=True,
                                          timeout=60, cwd=ROOT)
    if (results.splitlines() != ['PASS ' + cls + '.' + name for cls, name in methods]
            or before != inputs() or base != revision()):
        raise ValueError('Incomplete execution or source changed during the run')
    receipt = dict(schema='gateway20.publication-fence-jvm.v1', source_revision=base, source_hashes=before,
                   source_state='Working tree identified by exact hashes.', environment=platform.system(),
                   compiled=SOURCES + SUITES + [LAUNCHER], inspected_only=BOUNDARY,
                   scope='Production Android publication policy with simulated Gateway acknowledgements. The Android HTTP transport and providers are outside this test.',
                   dependencies={name: lock[name] for name in jars}, cases=results.splitlines(),
                   passed=len(methods), outcome='PASSED')
    output.parent.mkdir(exist_ok=True, parents=True)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(receipt, stream, indent=2)
        stream.write('\n')
    print(results, end='')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    options = parser.parse_args()
    run(options.dependencies.resolve(), options.output)
