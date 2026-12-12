#!/usr/bin/env python3
"""Compile complete portable pause/decision owners and execute actual store/HTTP tests.

No Android, Docker, live GitHub mutation or device runtime is qualified here.
Python tests use real SQLite, the real state-machine control owners and ASGI
routes with declared backend/provider fixtures. Kotlin uses complete policy
source files, without substituted control implementations.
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
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    kotlin_paths = [base + 'GatewayEngineeringControlPolicy.kt', base + 'GatewayEngineeringControlObservations.kt', base + 'GatewayEngineeringDecisions.kt',
                    test + 'GatewayEngineeringControlPolicyTest.kt', test + 'GatewayEngineeringControlObservationsTest.kt', test + 'GatewayEngineeringDecisionsTest.kt']
    python_paths = ['gateway/v14/' + name for name in ('engineering_pause.py', 'engineering_decisions.py', 'engineering.py', 'engineering_routes.py',
                    'engineering_checkpoints.py', 'engineering_operations.py', 'engineering_batch_plan.py', 'agent_runs.py', 'workspace_board.py',
                    'workspace_terminal.py', 'workspace_process.py', 'workspace_lsp.py', 'execution_binding.py',
                    'engineering_validation.py', 'engineering_validation_resources.py', 'workspace_resources.py')]
    python_paths += ['gateway/tests/test_gateway_engineering_pause.py', 'gateway/tests/test_gateway_v14_engineering.py',
                     'gateway/tests/test_gateway_pause_process_observation.py', 'gateway/tests/test_gateway_validation_pause_resources.py']
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    classpath = os.pathsep.join(str(path) for path in jars)
    receipt = {'scope': __doc__, 'base_commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_binding': 'EXACT_WORKING_TREE_HASHES', 'runner_sha256': digest(Path(__file__)),
               'whole_files': {path: digest(root / path) for path in kotlin_paths + python_paths},
               'android_integration_not_compiled': {path: digest(root / path) for path in (
                   base + 'GatewayEngineeringModels.kt', base + 'GatewayEngineeringClient.kt', base + 'GatewayEngineeringRepository.kt',
                   test + 'GatewayEngineeringClientTest.kt',
                   'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModel.kt',
                   'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringPanel.kt',
                   'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatGenerationProgress.kt')},
               'dependencies': {jar.name: digest(jar) for jar in jars}, 'commands': [],
               'tests': {path: re.findall(r'@Test\s+fun (\w+)\(', (root / path).read_text()) for path in kotlin_paths if path.endswith('Test.kt')},
               'not_run': ['Android full compilation, Hilt/Room/Compose and Ktor caller tests', 'Physical Android process death or sleep',
                           'Docker container integration', 'Live provider/GitHub mutations', 'Windows runtime qualification']}

    def run(label, command, env=None):
        completed = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
        path = out / (label + '.log')
        path.write_text(completed.stdout)
        receipt['commands'].append({'label': label, 'exit_code': completed.returncode, 'log_sha256': digest(path)})
        return completed.returncode == 0

    compiled = run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                              '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                              '-d', str(out / 'classes'), *[str(root / path) for path in kotlin_paths]])
    kotlin = compiled and run('kotlin', ['java', '-Xmx256m', '-cp', str(out / 'classes') + os.pathsep + classpath,
                                       'org.junit.runner.JUnitCore',
                                       'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringControlPolicyTest',
                                       'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringControlObservationsTest',
                                       'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringDecisionsTest'])
    environment = dict(os.environ, PYTHONPATH=os.pathsep.join([str(root / 'gateway'), str(root / 'gateway/tests')]))
    python = run('python', ['python3', '-m', 'unittest', 'test_gateway_engineering_pause.EngineeringPauseTests',
                           'test_gateway_pause_process_observation', 'test_gateway_validation_pause_resources', '-v'], environment)
    admitted = dict(receipt['whole_files'], **receipt['android_integration_not_compiled'])
    changed = [path for path, expected in admitted.items()
               if not (root / path).is_file() or digest(root / path) != expected]
    if digest(Path(__file__)) != receipt['runner_sha256']:
        changed.append(str(Path(__file__).resolve().relative_to(root)))
    receipt['changed_inputs'] = sorted(set(changed))
    receipt['inputs_unchanged'] = not changed
    receipt['ending_base_commit'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    receipt['status'] = 'PASSED' if kotlin and python and not changed and receipt['ending_base_commit'] == receipt['base_commit'] else 'FAILED'
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'commands': receipt['commands']}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
