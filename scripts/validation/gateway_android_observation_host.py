#!/usr/bin/env python3
"""Run complete portable observation, control, freshness and page owners plus exact SQLite queries.

The immutable update value declaration is sliced from production source. No
runtime implementation is replaced. Room generation, Android lifecycle, HTTP,
Hilt and Compose integration remain unexecuted; this is scoped host evidence.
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
    if (out / 'receipt.json').exists():
        parser.error('Preserve the prior execution receipt; select a new output directory')
    source = out / 'source'
    source.mkdir(exist_ok=True)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    paths = [base + 'GatewayEngineeringAccessCoordinator.kt', base + 'GatewayEngineeringActivityPage.kt',
             base + 'GatewayObservationPolicy.kt', base + 'GatewayObserverPolling.kt',
             base + 'GatewayEngineeringControlPolicy.kt', base + 'GatewayEngineeringControlObservations.kt',
             base + 'GatewayEngineeringDecisions.kt',
             base + 'GatewayEngineeringObserver.kt', base + 'GatewayEngineeringRecoveryObserver.kt',
             base + 'GatewayVisibleObservationCadence.kt', base + 'GatewayObservationPages.kt',
             'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/readiness/StartupRecoveryGate.kt',
             'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/StartupRecoveryGate.kt',
             'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/DeviceHardwareState.kt',
             test + 'GatewayEngineeringAccessCoordinatorTest.kt', test + 'GatewayEngineeringActivityPageTest.kt',
             test + 'GatewayObservationPolicyTest.kt', test + 'GatewayEngineeringObserverTest.kt',
             test + 'GatewayObserverPollingTest.kt',
             test + 'GatewayEngineeringControlPolicyTest.kt', test + 'GatewayEngineeringControlObservationsTest.kt',
             test + 'GatewayEngineeringDecisionsTest.kt',
             test + 'GatewayEngineeringRecoveryObserverTest.kt', test + 'GatewayVisibleObservationCadenceTest.kt',
             test + 'GatewayObservationPagesTest.kt',
             'app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/GPTMobileAppTest.kt']
    files = [root / path for path in paths]
    models = root / base / 'GatewayEngineeringModels.kt'
    body = models.read_text()
    start = body.index('@Serializable\ndata class GatewayEngineeringUpdate(')
    end = body.index('\n\n', start)
    selected = body[start:end]
    sliced = source / 'GatewayEngineeringUpdate.kt'
    sliced.write_text('package dev.chungjungsoo.gptmobile.data.github\n'
                      'import kotlinx.serialization.Serializable\nimport kotlinx.serialization.SerialName\n'
                      + selected + '\n')
    migration = root / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/SettingRepository.kt'
    migration_rows = [line for line in migration.read_text().splitlines() if line.startswith('data class SecretMigrationError(')]
    if len(migration_rows) != 1:
        parser.error('Expected exactly one immutable migration-error value declaration')
    error_value = source / 'SecretMigrationError.kt'
    error_value.write_text('package dev.chungjungsoo.gptmobile.data.repository\n' + migration_rows[0] + '\n')
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    classpath = os.pathsep.join(str(path) for path in jars)
    receipt = {
        'scope': __doc__, 'base_commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_binding': 'EXACT_WORKING_TREE_HASHES', 'runner_sha256': digest(Path(__file__)),
        'whole_files': {path: digest(root / path) for path in paths},
        'declaration_slices': [{'path': str(models.relative_to(root)), 'source_sha256': digest(models),
                               'declaration_sha256': hashlib.sha256(selected.encode()).hexdigest()},
                              {'path': str(migration.relative_to(root)), 'source_sha256': digest(migration),
                               'declaration_sha256': hashlib.sha256(migration_rows[0].encode()).hexdigest()}],
        'dependencies': {jar.name: digest(jar) for jar in jars},
        'not_run': ['Full Android compilation and Hilt construction', 'Room-generated adapters and encrypted Android storage',
                    'Android process death/device sleep', 'Compose navigation', 'Gateway HTTP/task integration',
                    'Physical low-memory responsiveness'],
        'tests': {path: re.findall(r'@Test\s+fun (\w+)\(', (root / path).read_text()) for path in paths if path.endswith('Test.kt')},
        'commands': []
    }

    def run(label, command):
        completed = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        (out / (label + '.log')).write_text(completed.stdout)
        receipt['commands'].append({'label': label, 'exit_code': completed.returncode,
                                    'log_sha256': digest(out / (label + '.log'))})
        return completed.returncode == 0

    compiled = run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                              '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                              '-d', str(out / 'classes'), *map(str, files), str(sliced), str(error_value)])
    kotlin = compiled and run('kotlin', ['java', '-Xmx256m', '-cp', str(out / 'classes') + os.pathsep + classpath,
                                        'org.junit.runner.JUnitCore',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringAccessCoordinatorTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringActivityPageTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayObservationPolicyTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringControlPolicyTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringControlObservationsTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringDecisionsTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringObserverTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayObserverPollingTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRecoveryObserverTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayVisibleObservationCadenceTest',
                                        'dev.chungjungsoo.gptmobile.data.github.GatewayObservationPagesTest',
                                        'dev.chungjungsoo.gptmobile.presentation.GPTMobileAppTest'])
    sql_paths = ['scripts/tests/test_gateway_activity_paging.py',
                 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/GatewayJobDao.kt']
    receipt['whole_files'].update({path: digest(root / path) for path in sql_paths})
    sqlite = run('sqlite', ['python3', '-m', 'unittest', 'scripts.tests.test_gateway_activity_paging', '-v'])
    unchanged = (all(digest(root / path) == value for path, value in receipt['whole_files'].items())
                 and all(digest(root / entry['path']) == entry['source_sha256'] for entry in receipt['declaration_slices'])
                 and digest(Path(__file__)) == receipt['runner_sha256'])
    receipt['inputs_unchanged'] = unchanged
    receipt['status'] = 'PASSED' if kotlin and sqlite and unchanged else 'FAILED'
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'commands': receipt['commands']}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
