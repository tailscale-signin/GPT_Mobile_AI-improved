#!/usr/bin/env python3
"""Execute optional Gateway mirror policy and caller routes with explicit host ports.

Whole policy, condition reader, service, mirror, monitor, recovery poller and
WorkManager worker sources execute; their control, freshness and decision owners
compile from complete production files. GatewayGraphRepository.synchronize is an
exact declaration slice; HTTP/account lookup, Android sensors/scheduling,
encrypted disk storage and Hilt/Compose remain unqualified boundary ports.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--mutation', choices=['bypass-policy', 'bypass-page-gate'])
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
if (out / 'receipt.json').exists():
    parser.error('Preserve the prior execution receipt; select a new output directory')
source = out / 'source'
source.mkdir(parents=True, exist_ok=True)
for stale in source.glob('*.kt'):
    stale.unlink()


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


names = [
    'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
    'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
    'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
    'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
    'junit-4.13.2.jar', 'hamcrest-core-1.3.jar'
]
pins = json.loads((args.dependencies / 'pinned-sha256.json').read_text())
jars = []
for name in names:
    jar = args.dependencies / name
    if not jar.is_file() or sha(jar.read_bytes()) != pins.get(name):
        raise SystemExit('Missing or mismatched pinned dependency: ' + name)
    jars.append(jar.resolve())

manifest = {
    'scope': __doc__,
    'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'source_state': 'Exact hashes bind compiled working-tree bytes; source_revision is the starting commit.',
    'runner_sha256': sha(Path(__file__).read_bytes()),
    'mutation': args.mutation,
    'whole_files': [],
    'declaration_slices': [],
    'boundary_ports': [],
    'not_run_sources': [],
    'test_cases': [],
    'dependencies': {path.name: sha(path.read_bytes()) for path in jars},
    'not_run': [
        'Android compilation and Hilt construction: existing 8960 MiB admission gate unavailable',
        'Android framework sensors, WorkManager scheduling and process survival',
        'Compose repository-status rendering and live Android/Gateway HTTP integration',
        'Encrypted Android persistence and device restart durability',
        'GatewayGraphRepositoryTest.optionalResourceDeferralRejectsTheTransferBeforeAnyHttpRequest',
        'GatewayGraphRepositoryTest.activeSavedIndexCannotForgeLocalPhoneSynchronizationConditions',
        'GatewayGraphRepositoryTest.completedSavedIndexCannotForgeLocalPhoneSynchronizationConditions',
        'GatewayGraphRepositoryTest.cancelledSynchronizationObservesTheVerifiedMirrorWithoutPromotingTheTargetOrAcceptingTheRemoteIndex',
        'GatewayGraphRepositoryTest.selectionRevokedDuringRecoveryReadCannotPublishTheRetainedCursor',
        'GatewayGraphPrivacyDispatchTest (updated constructor; Android/Ktor privacy route suite not executed here)'
    ]
}
app = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
for path in [
    app + 'data/localruntime/DeviceHardwareGovernor.kt',
    app + 'data/github/GatewayEngineeringRepository.kt',
    app + 'presentation/ui/chat/RepositoryGraphOverview.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayGraphRepositoryTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayGraphPrivacyDispatchTest.kt'
]:
    manifest['not_run_sources'].append({'path': path, 'source_sha256': sha((root / path).read_bytes())})
whole = [app + path for path in [
    'data/localruntime/DeviceHardwareState.kt',
    'data/readiness/ReadinessSettings.kt',
    'data/readiness/ReadinessWorkloadSignals.kt',
    'data/github/GatewayGitHubHostPolicy.kt',
    'data/github/GitHubApiOrigins.kt',
    'data/github/GatewayIndexSyncPolicy.kt',
    'data/github/GatewayIndexSyncConditions.kt',
    'data/github/GatewayIndexSyncService.kt',
    'data/github/GatewayIndexSyncEligibility.kt',
    'data/github/GatewayIndexSyncBackoff.kt',
    'data/github/GatewayIndexSyncProgress.kt',
    'data/github/GatewayRepositoryIndexMirror.kt',
    'data/github/GatewayGraphAdmissionException.kt',
    'data/github/GatewayGraphCoordination.kt',
    'data/github/GatewayEngineeringSyncWorker.kt',
    'data/github/GatewayEngineeringObservationConditions.kt',
    'data/github/GatewayEngineeringRecoveryObserver.kt',
    'data/github/GatewayObservationPolicy.kt',
    'data/github/GatewayEngineeringControlPolicy.kt',
    'data/github/GatewayEngineeringControlObservations.kt',
    'data/github/GatewayEngineeringDecisions.kt',
    'data/network/gateway/GatewayNetworkRecoveryMonitor.kt',
    'data/network/gateway/GatewayRecoveryPoller.kt'
]]
whole += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayIndexSyncPolicyTest.kt']
for name in whole:
    raw = (root / name).read_bytes()
    body = raw.decode()
    if args.mutation == 'bypass-policy' and name.endswith('/GatewayIndexSyncPolicy.kt'):
        needle = 'val allowed: Boolean get() = reason == Reason.READY'
        assert body.count(needle) == 1
        body = body.replace(needle, 'val allowed: Boolean get() = true', 1)
    (source / Path(name).name).write_text(body)
    manifest['whole_files'].append({'path': name, 'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode())})
    if name.endswith('Test.kt'):
        manifest['test_cases'] += re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', body)

graph_path = app + 'data/github/GatewayGraphRepository.kt'
graph_raw = (root / graph_path).read_bytes()
graph_text = graph_raw.decode()
begin = graph_text.index('    internal suspend fun synchronize(')
end = graph_text.index('\n    /** Human map browsing', begin)
declaration = graph_text[begin:end]
compiled_declaration = declaration
if args.mutation == 'bypass-page-gate':
    needle = '                    beforeRead()\n'
    assert compiled_declaration.count(needle) == 1
    compiled_declaration = compiled_declaration.replace(needle, '', 1)
manifest['declaration_slices'].append({
    'path': graph_path,
    'source_sha256': sha(graph_raw),
    'declaration': 'GatewayGraphRepository.synchronize',
    'declaration_sha256': sha(declaration.encode()),
    'compiled_declaration_sha256': sha(compiled_declaration.encode())
})

fixtures = root / 'scripts/validation/fixtures/gateway_passive_sync'
for path in sorted(fixtures.iterdir()):
    if path.suffix not in {'.kt', '.in'}:
        continue
    raw = path.read_bytes()
    body = raw.decode()
    if path.name == 'GraphBoundary.kt.in':
        assert body.count('@SYNCHRONIZE_DECLARATION@') == 1
        body = body.replace('@SYNCHRONIZE_DECLARATION@', compiled_declaration)
    target = path.name.removesuffix('.in')
    (source / target).write_text(body)
    manifest['boundary_ports'].append({
        'path': str(path.relative_to(root)), 'source_sha256': sha(raw),
        'compiled_sha256': sha(body.encode()),
        'kind': 'focused_route_test' if path.name.endswith('Test.kt') else 'explicit_host_boundary_port'
    })
    if path.name.endswith('Test.kt'):
        manifest['test_cases'] += re.findall(r'@Test\s+fun ([A-Za-z0-9_]+)\(', body)

classpath = ':'.join(map(str, jars))
compile_command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                   '-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                   '-d', str(out / 'tests.jar')] + list(map(str, sorted(source.glob('*.kt'))))
compiled = subprocess.run(compile_command, capture_output=True, text=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
manifest.update(compile_command=compile_command, compile_exit=compiled.returncode)


def finish_receipt(passed):
    bound = [*manifest['whole_files'], *manifest['declaration_slices'], *manifest['boundary_ports']]
    unchanged = (all(sha((root / entry['path']).read_bytes()) == entry['source_sha256'] for entry in bound)
                 and sha(Path(__file__).read_bytes()) == manifest['runner_sha256'])
    manifest['inputs_unchanged'] = unchanged
    manifest['log_sha256'] = {path.name: sha(path.read_bytes()) for path in out.glob('*.log')}
    manifest['status'] = 'PASSED' if passed and unchanged and not args.mutation else ('NEGATIVE_CONTROL_DETECTED' if passed and unchanged else 'FAILED')
    (out / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
    return passed and unchanged


if compiled.returncode:
    print(compiled.stdout + compiled.stderr)
    finish_receipt(False)
    raise SystemExit(compiled.returncode)

test_command = ['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + classpath,
                'org.junit.runner.JUnitCore',
                'dev.chungjungsoo.gptmobile.data.github.GatewayIndexSyncPolicyTest',
                'dev.chungjungsoo.gptmobile.data.github.GatewayPassiveSyncRoutesTest']
tested = subprocess.run(test_command, capture_output=True, text=True, timeout=60)
output = tested.stdout + tested.stderr
(out / 'junit.log').write_text(output)
expected = {
    'bypass-policy': [
        'serviceDefersBeforeCapabilitiesAndRetainsNormalRetryBudget',
        'workerStillObservesEngineeringWhileOptionalIndexIsDeferred'
    ],
    'bypass-page-gate': ['resourceChangeAfterAReceivedPageCommitsItAndResumesItsExactCursor']
}.get(args.mutation, [])
detected = bool(args.mutation and tested.returncode and all(name + '(' in output for name in expected))
manifest.update(test_command=test_command, test_exit=tested.returncode,
                negative_control_expected_tests=expected, negative_control_detected=detected)
manifest['test_count'] = len(manifest['test_cases'])
passed = finish_receipt(detected if args.mutation else tested.returncode == 0)
print(output)
raise SystemExit(0 if passed else 1)
