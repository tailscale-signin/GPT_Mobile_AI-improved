"""Run the Android CI retry policy on a host JVM with pinned Kotlin and JUnit jars."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = 'dev/chungjungsoo/gptmobile/data/'
MAIN = 'app/src/main/kotlin/' + PACKAGE
TEST = 'app/src/test/kotlin/' + PACKAGE
COMPILE = [MAIN + 'github/GitHubCiRerunPolicy.kt', TEST + 'github/GitHubCiRerunPolicyTest.kt']
BOUNDARY = [MAIN + name for name in (
    'agent/tool/GitHubTool.kt', 'agent/GitHubActionSchema.kt', 'agent/tool/GitHubOperationArguments.kt',
    'agent/tool/GitHubOperationTool.kt', 'github/GitHubWorkflowEvidence.kt',
    'github/GitHubExecutionJournal.kt')]
BOUNDARY.append('app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/GitHubLiveStatusViewModel.kt')
BOUNDARY.append(TEST + 'agent/tool/GitHubToolContractsTest.kt')
RUNNER = Path(__file__).resolve().relative_to(ROOT).as_posix()


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inputs():
    return {name: digest(ROOT / name) for name in COMPILE + BOUNDARY + [RUNNER]}


def run(folder, output):
    lock = json.loads((folder / 'pinned-sha256.json').read_text())
    jars = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
            'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
            'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    for jar in jars:
        if digest(folder / jar) != lock[jar]:
            raise ValueError('Unexpected dependency digest for ' + jar)
    classpath = os.pathsep.join(str(folder / name) for name in jars)
    before = inputs()
    revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    cases = re.findall(r'@Test\s+fun (\w+)\(', (ROOT / COMPILE[1]).read_text())
    if not cases or len(cases) != len(set(cases)):
        raise ValueError('Expected distinct JUnit test names')
    with tempfile.TemporaryDirectory() as tmp:
        target = str(Path(tmp) / 'policy.jar')
        subprocess.run(['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', target,
                        *COMPILE], check=True, timeout=180, cwd=ROOT)
        result = subprocess.run(['java', '-Xmx256m', '-cp', target + os.pathsep + classpath,
                                 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubCiRerunPolicyTest'],
                                cwd=ROOT, check=True, timeout=60, text=True, capture_output=True)
    if (f'OK ({len(cases)} tests)' not in result.stdout or '.' * len(cases) not in result.stdout.splitlines()
            or before != inputs() or revision != subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()):
        raise ValueError('Incomplete suite or changed source during execution')
    receipt = dict(schema='gateway20.ci-rerun-jvm.v1', source_revision=revision,
                   source_state='Working tree content is identified by source hashes.',
                   environment=platform.system(), source_hashes=before, compiled=COMPILE, inspected_only=BOUNDARY,
                   scope='Portable production retry eligibility and endpoint selection. No Android, HTTP dispatch or live rerun.',
                   dependencies={jar: lock[jar] for jar in jars}, test_cases=cases, junit_output=result.stdout,
                   passed=len(cases), outcome='PASSED')
    output.parent.mkdir(exist_ok=True, parents=True)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(receipt, stream, indent=2)
        stream.write('\n')
    print(result.stdout)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    options = parser.parse_args()
    run(options.dependencies.resolve(), options.output)
