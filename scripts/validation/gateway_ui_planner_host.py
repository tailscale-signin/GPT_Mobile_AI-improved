"""Compile and replay the portable Android planner and progress display policies."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import tempfile
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
MAIN = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
TEST = MAIN.replace('/main/', '/test/')
RUNNER = Path(__file__).resolve().relative_to(ROOT).as_posix()
JUNIT = 'scripts/validation/GatewayLedgerCases.java'
LOCK = 'gradle/verification-metadata.xml'
SUITES = {
    'credentials': ('data/agent/ModelCredentialProjection', [
        MAIN + 'data/agent/ToolResultEnvelope.kt', MAIN + 'data/agent/ToolResultDeliveryProof.kt',
        MAIN + 'data/agent/provider/ProviderToolMessages.kt']),
    'pages': ('data/github/GatewayResultPages', [
        MAIN + 'data/github/GatewayEngineeringClient.kt', TEST + 'data/github/GatewayEngineeringClientTest.kt',
        'gateway/v14/engineering_routes.py']),
    'progress': ('presentation/ui/chat/RunProgressFrames', [
        MAIN + 'presentation/ui/chat/ChatViewModel.kt', MAIN + 'presentation/ui/home/HomeViewModel.kt']),
    'contracts': ('data/agent/GitHubContractSelection', [
        MAIN + 'data/agent/ProgressiveToolCatalog.kt', MAIN + 'data/agent/GitHubNextActionPolicy.kt',
        TEST + 'data/agent/GitHubRequirementToolFocusTest.kt']),
}
JARS = (
    'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
    'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
    'kotlinx-coroutines-test-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def revision():
    return subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()


def run(suite, folder, output):
    name, boundary = SUITES[suite]
    production, test = MAIN + name + '.kt', TEST + name + 'Test.kt'
    log = output.with_suffix('.log')
    if output.suffix != '.json' or output.exists() or log.exists():
        raise ValueError('Choose an unused JSON receipt path in the repository')
    log_path = log.relative_to(ROOT).as_posix()
    paths = [RUNNER, JUNIT, LOCK, production, test, *boundary]

    def inputs():
        return {path: digest(ROOT / path) for path in paths}

    before, head = inputs(), revision()
    lock = ElementTree.parse(ROOT / LOCK)
    jars = JARS
    if suite == 'credentials':
        jars += ('kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar')
    dependencies = {jar: digest(folder / jar) for jar in jars}
    for jar, sha in dependencies.items():
        approved = lock.findall(f".//{{*}}artifact[@name='{jar}']/{{*}}sha256")
        if sha not in {entry.get('value') for entry in approved}:
            raise ValueError('Dependency differs from checked-in Gradle verification metadata: ' + jar)
    cp = os.pathsep.join(str(folder / jar) for jar in jars)
    cases = re.findall(r'@Test\s+fun (\w+)\(', (ROOT / test).read_text())
    if not cases or len(set(cases)) != len(cases):
        raise ValueError('Expected distinct JUnit cases')
    classname = test.removeprefix('app/src/test/kotlin/').removesuffix('.kt').replace('/', '.')
    with tempfile.TemporaryDirectory() as tmp:
        target = str(Path(tmp) / 'policies.jar')
        subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-d', target,
                        production, test], cwd=ROOT, check=True, timeout=180)
        text = subprocess.check_output(['java', '-Xmx256m', '-cp', target + os.pathsep + cp, JUNIT,
                                        *(arg for case in cases for arg in (classname, case))],
                                       cwd=ROOT, text=True, timeout=90)
    if text.splitlines() != ['PASS ' + classname + '.' + case for case in cases]:
        raise ValueError('Incomplete JUnit readback')
    if inputs() != before or revision() != head or dependencies != {jar: digest(folder / jar) for jar in jars}:
        raise ValueError('Inputs changed during execution')
    output.parent.mkdir(parents=True, exist_ok=True)
    with log.open('x', encoding='utf-8') as stream:
        stream.write(text)
    receipt = dict(
        schema='gateway.host-evidence.v1', outcome='PASSED', environment=platform.system(),
        scope='Portable Kotlin policy and JUnit tests only. Android network transport, view models, catalog wiring and device UI are excluded.',
        source_revision=head, ending_source_revision=head, source_hashes=before, changed_inputs=[],
        compiled=[production, test], inspected_only=boundary, dependencies=dependencies,
        runner=dict(path=RUNNER, sha256=before[RUNNER]), log=dict(path=log_path, sha256=digest(log)),
        cases={'android-' + suite + '-' + case: dict(test=test, case=case, outcome='PASSED') for case in cases})
    with output.open('x', encoding='utf-8') as stream:
        json.dump(receipt, stream, indent=2)
        stream.write('\n')
    print(text, end='')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('suite', choices=SUITES)
    parser.add_argument('--dependencies', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    options = parser.parse_args()
    run(options.suite, options.dependencies.resolve(), options.output.resolve())
