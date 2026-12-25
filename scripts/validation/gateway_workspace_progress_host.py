#!/usr/bin/env python3
"""Compile and execute the complete workspace projection owner and JUnit cases.

No production implementation is sliced or replaced. This is portable JVM
evidence for parsing and source-bound presentation decisions. It does not run
Compose, Android networking, Room, Hilt, device lifecycle or release acceptance.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    if (output / 'receipt.json').exists():
        parser.error('Preserve the prior execution receipt; select a new output directory')
    paths = ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayWorkspaceProgress.kt',
             'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayWorkspaceProgressTest.kt']
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    classpath = os.pathsep.join(map(str, jars))
    before = {path: digest(root / path) for path in paths}
    receipt = {'schema': 'gateway.workspace-progress-host.v1', 'scope': __doc__,
               'source_binding': 'EXACT_WORKING_TREE_HASHES',
               'base_commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'whole_files': before, 'runner_sha256': digest(Path(__file__)),
               'dependencies': {jar.name: digest(jar) for jar in jars},
               'tests': {paths[1]: re.findall(r'@Test\s+fun (\w+)\(', (root / paths[1]).read_text())},
               'not_run': ['Full Android compilation', 'Compose rendering or interaction', 'Android HTTP/Room/Hilt integration',
                           'Device lifecycle', 'Live GitHub CI refresh', 'Release qualification'],
               'commands': []}

    def run(label, command):
        result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        log = output / (label + '.log')
        log.write_text(result.stdout)
        receipt['commands'].append({'label': label, 'exit_code': result.returncode, 'log_sha256': digest(log)})
        return result.returncode == 0

    compiled = run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                              '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                              '-d', str(output / 'classes'), *[str(root / path) for path in paths]])
    passed = compiled and run('junit', ['java', '-Xmx256m', '-cp', str(output / 'classes') + os.pathsep + classpath,
                                       'org.junit.runner.JUnitCore',
                                       'dev.chungjungsoo.gptmobile.data.github.GatewayWorkspaceProgressTest'])
    unchanged = before == {path: digest(root / path) for path in paths} and receipt['runner_sha256'] == digest(Path(__file__))
    receipt['status'] = 'PASSED' if passed and unchanged else 'FAILED'
    receipt['inputs_unchanged'] = unchanged
    (output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'commands': receipt['commands']}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
