#!/usr/bin/env python3
"""Verify production Enterprise routes and portable Android admission owners.

Python HTTP responses are controlled fixtures. The Kotlin run compiles complete
portable production files. Android lifecycle/Hilt/Room and live GHES, Git remote,
CI, installer, merge, signing and publication qualification remain unexecuted.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / 'receipt.json').exists():
        parser.error('Preserve the prior execution receipt; select a new output directory')
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    kotlin_paths = [base + name + '.kt' for name in ('GitHubApiOrigins', 'GatewayGitHubHostPolicy', 'GatewayGraphRequestBinding')]
    kotlin_paths += [test + name + '.kt' for name in ('GitHubApiOriginsPolicyTest', 'GatewayGitHubHostPolicyTest')]
    python_modules = [
        'test_gateway_enterprise_routes', 'test_gateway_v14_engineering_backend',
        'test_gateway_release_checks', 'test_gateway_source_materialization',
        'test_gateway_v14_code_graph', 'test_gateway_graph_index_jobs', 'test_gateway_graph_hierarchy',
        'test_gateway_github_api_governor', 'test_gateway_profile_checks', 'test_gateway_engineering_rest_evidence',
        'test_gateway_github_surface', 'test_gateway_repository_index_sync.RepositoryIndexSyncTests',
    ]
    paths = kotlin_paths + ['gateway/tests/' + name.split('.')[0] + '.py' for name in python_modules]
    paths += [str(path.relative_to(root)) for directory in ('gateway/v14', 'gateway/desktop')
              for path in sorted((root / directory).rglob('*.py'))]
    paths += [base + name + '.kt' for name in ('GatewayEngineeringModels', 'GatewayEngineeringRepository',
        'GatewayGraphRepository', 'GatewayJobModels', 'GatewayConversationRepository')]
    paths += [test + name + '.kt' for name in ('GatewayEngineeringModelsTest', 'GatewayGraphRepositoryTest')]
    paths += ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt']
    inputs = {path: digest(root / path) for path in paths}
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    classpath = os.pathsep.join(str(path) for path in jars)
    receipt = {'schema': 'gateway.enterprise-routes-host.v1', 'scope': __doc__,
               'requirements': ['AL02'], 'base_commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_binding': 'EXACT_WORKING_TREE_HASHES', 'runner_sha256': digest(Path(__file__)),
               'whole_files': inputs, 'dependencies': {jar.name: digest(jar) for jar in jars},
               'compiled_whole_files': kotlin_paths, 'python_modules': python_modules,
               'not_run': ['Live GitHub Enterprise Server capability/repository qualification',
                           'Live native Git fetch or remote mutation', 'Full Android compilation and Hilt/Room/device lifecycle',
                           'GatewayGraphRepositoryTest and GatewayEngineeringModelsTest Android integration cases',
                           'Windows installer, production CI, merge, signing and release publication'],
               'commands': []}

    def run(label, command, environment=None):
        completed = subprocess.run(command, cwd=root, env=environment, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        log = out / (label + '.log')
        log.write_text(completed.stdout)
        receipt['commands'].append({'label': label, 'exit_code': completed.returncode, 'log_sha256': digest(log)})
        return completed.returncode == 0

    compiled = run('kotlin-compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
        '-d', str(out / 'classes'), *[str(root / path) for path in kotlin_paths]])
    kotlin = compiled and run('kotlin-tests', ['java', '-Xmx256m', '-cp', str(out / 'classes') + os.pathsep + classpath,
        'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubApiOriginsPolicyTest',
        'dev.chungjungsoo.gptmobile.data.github.GatewayGitHubHostPolicyTest'])
    environment = dict(os.environ, PYTHONPATH=os.pathsep.join([str(root / 'gateway'), str(root / 'gateway/tests')]))
    python = run('python-tests', [sys.executable, '-m', 'unittest', *python_modules, '-v'], environment)
    for label, pattern in (('kotlin-tests', r'OK \((\d+) tests\)'), ('python-tests', r'Ran (\d+) tests')):
        log = out / (label + '.log')
        count = re.search(pattern, log.read_text()) if log.exists() else None
        receipt[label + '_count'] = int(count.group(1)) if count else None
    unchanged = all(digest(root / path) == expected for path, expected in inputs.items()) and digest(Path(__file__)) == receipt['runner_sha256']
    receipt['inputs_unchanged'] = unchanged
    receipt['status'] = 'PASSED' if kotlin and python and unchanged else 'FAILED'
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({key: receipt[key] for key in ('status', 'kotlin-tests_count', 'python-tests_count', 'inputs_unchanged', 'commands')}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
