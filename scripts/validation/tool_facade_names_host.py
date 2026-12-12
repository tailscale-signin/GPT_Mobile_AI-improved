#!/usr/bin/env python3
"""Compile complete name-resolution owners and prove the scoped-connection negative control."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, action='append', required=True)
args = parser.parse_args()
root, output = args.repo.resolve(), args.out.resolve()
output.mkdir(parents=True, exist_ok=True)
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
         'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
         'kotlinx-coroutines-core-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
jars = []
for name in names:
    paths = [path for directory in args.dependencies for path in directory.rglob(name)]
    if not paths:
        raise SystemExit('Missing pinned dependency: ' + name)
    jars.append(paths[0].resolve())
classpath = os.pathsep.join(map(str, jars))
source = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AuthorizedToolNames.kt'
test = root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AuthorizedToolNamesTest.kt'
test_class = 'dev.chungjungsoo.gptmobile.data.agent.AuthorizedToolNamesTest'


def execute(owner, name):
    classes = output / name
    classes.mkdir(exist_ok=True)
    compile_result = subprocess.run(['java', '-Xmx512m', '-cp', classpath,
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
        '-classpath', classpath, '-d', str(classes), str(owner), str(test)],
        capture_output=True, text=True, timeout=120)
    (output / (name + '-compile.log')).write_text(compile_result.stdout + compile_result.stderr)
    if compile_result.returncode:
        raise SystemExit('Compilation failed; see ' + name + '-compile.log')
    result = subprocess.run(['java', '-Xmx256m', '-cp', str(classes) + os.pathsep + classpath,
        'org.junit.runner.JUnitCore', test_class], capture_output=True, text=True, timeout=30)
    (output / (name + '-junit.log')).write_text(result.stdout + result.stderr)
    return result


positive = execute(source, 'production')
if positive.returncode or 'OK (5 tests)' not in positive.stdout:
    raise SystemExit('Production name-resolution tests did not all pass')
original = source.read_text()
before = 'it.equals(exactAlias, ignoreCase = true)'
after = 'it.startsWith(exactAlias.substringBefore("__") + "__", ignoreCase = true)'
if original.count(before) != 1:
    raise SystemExit('Negative control must target the current connection-scoped alias guard')
mutation = output / 'UnsafeToolNames.kt'
mutation.write_text(original.replace(before, after))
negative = execute(mutation, 'negative-control')
if (negative.returncode == 0 or 'explicitConnectionAliasNeverMovesToAnotherScope' not in negative.stdout
        or 'similarNamesAndActionsDoNotEstablishEquivalence' not in negative.stdout
        or 'Tests run: 5,  Failures: 2' not in negative.stdout):
    raise SystemExit('Expected connection-scope negative control failure was not observed')


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


integration = [root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt',
               root / 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalogTest.kt']
receipt = {
    'scope': 'Complete AuthorizedToolNames production owner and test class on the host JVM; no Android or full catalog execution.',
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'source_state': 'Exact working-tree hashes identify the tested owners; source_revision is the starting commit.',
    'whole_files': {str(path.relative_to(root)): digest(path) for path in (source, test)},
    'test_cases': {str(test.relative_to(root)): re.findall(r'    fun ([A-Za-z0-9_]+)\(', test.read_text())},
    'runner_sha256': digest(Path(__file__)),
    'dependencies': {path.name: digest(path) for path in jars},
    'passed': 5, 'skipped': 0,
    'negative_control': {'change': 'Permit an explicitly named connection alias to fall through to another connection',
                         'expected_failed_cases': ['explicitConnectionAliasNeverMovesToAnotherScope',
                                                   'similarNamesAndActionsDoNotEstablishEquivalence'], 'failures': 2},
    'integration_sources_not_compiled': {str(path.relative_to(root)): digest(path) for path in integration},
    'limitations': ['Full ProgressiveToolCatalog integration and Android compilation remain separately required.',
                    'Names alone do not prove capability, account, transport or authorization equivalence.'],
}
(output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print('5 production cases passed; connection-scope negative control failed exactly two expected cases.')
