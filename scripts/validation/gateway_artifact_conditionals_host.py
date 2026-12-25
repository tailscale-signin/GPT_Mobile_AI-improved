#!/usr/bin/env python3
"""Execute the complete portable artifact cache plus actual authorized Gateway HTTP routes.

The Android EngineeringClient/Ktor caller tests are retained as integration inputs,
not compiled or counted as passing by this host runner. No device is qualified.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / 'receipt.json').exists():
        parser.error('Preserve prior evidence; choose a new output directory')
    main_path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    test_path = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    kotlin = [main_path + 'GatewayArtifactReadCache.kt', test_path + 'GatewayArtifactReadCacheTest.kt']
    python = ['gateway/v14/engineering_routes.py', 'gateway/v14/engineering.py',
              'gateway/v14/engineering_artifacts.py', 'gateway/v14/engineering_crypto.py',
              'gateway/tests/test_gateway_artifact_conditionals.py', 'gateway/tests/test_gateway_artifact_resume.py']
    callers = [main_path + 'GatewayEngineeringClient.kt', test_path + 'GatewayWorkspaceClientTest.kt']
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    classpath = os.pathsep.join(map(str, jars))
    before = {path: digest(root / path) for path in kotlin + python + callers}
    receipt = dict(scope=__doc__, source_binding='EXACT_WORKING_TREE_HASHES',
                   base_commit=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
                   whole_files={path: before[path] for path in kotlin + python},
                   integration_not_compiled={path: before[path] for path in callers},
                   dependencies={jar.name: digest(jar) for jar in jars}, runner_sha256=digest(Path(__file__)), commands=[],
                   not_run=['Full Android compilation', 'EngineeringClient/Ktor caller tests', 'Room/Hilt/device runtime',
                            'Physical network reconnection', 'Release qualification'])

    def run(label, command, env=None):
        result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
        log = out / (label + '.log')
        log.write_text(result.stdout)
        receipt['commands'].append(dict(label=label, exit_code=result.returncode, log_sha256=digest(log)))
        return result.returncode == 0

    compiled = run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(out / 'classes'), *kotlin])
    kotlin_passed = compiled and run('junit', ['java', '-Xmx256m', '-cp', str(out / 'classes') + os.pathsep + classpath,
        'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GatewayArtifactReadCacheTest'])
    python_passed = run('http', ['python3', '-m', 'unittest', '-v', 'test_gateway_artifact_conditionals', 'test_gateway_artifact_resume'],
                        dict(os.environ, PYTHONPATH=os.pathsep.join([str(root / 'gateway'), str(root / 'gateway/tests')])))
    receipt['inputs_unchanged'] = before == {path: digest(root / path) for path in before} and receipt['runner_sha256'] == digest(Path(__file__))
    receipt['status'] = 'PASSED' if kotlin_passed and python_passed and receipt['inputs_unchanged'] else 'FAILED'
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps(dict(status=receipt['status'], commands=receipt['commands'])))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
