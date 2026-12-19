#!/usr/bin/env python3
"""Execute exact portable workspace history owners and the complete production store.

The checkpoint, settings, profile and binding lookups are declared host ports.
Production immutable request/job/binding DTO declarations are exact slices.
AES-GCM disk recreation exercises the journal port, not Android Room/Keystore.
Exact repository workspace and polling slices execute with declared HTTP ports;
live HTTP, ViewModel/Compose, Hilt and physical Android restart remain unrun.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--mutation', choices=['owner-rebind', 'historical-action', 'decrypt-race', 'stale-control-reference'])
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.output.resolve()
    if (out / 'receipt.json').exists():
        parser.error('Preserve the prior execution receipt; select a new output directory')
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for path in source.glob('*.kt'):
        path.unlink()
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'
    paths = [base + name for name in [
        'GatewayAgentWorkspace.kt', 'GatewayWorkspaceObservation.kt', 'GatewayWorkspaceObservationStore.kt',
        'GatewayWorkspaceTransportFallback.kt', 'GatewayAdmissionException.kt', 'GatewayEngineeringAccessCoordinator.kt',
        'GatewayEngineeringControlPolicy.kt', 'GatewayEngineeringControlObservations.kt', 'GatewayEngineeringDecisions.kt',
        'GatewayObservationPolicy.kt', 'GatewayObservationPages.kt', 'GatewayEngineeringReadHandoff.kt',
        'GatewayGitHubHostPolicy.kt', 'GitHubApiOrigins.kt'
    ]] + [test + name for name in [
        'GatewayWorkspaceObservationTest.kt', 'GatewayWorkspaceTransportFallbackTest.kt', 'GatewayAgentWorkspaceTest.kt'
    ]] + ['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/DeviceHardwareState.kt',
          'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayReadRouteHandoff.kt',
          'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/entity/GatewayEngineeringBindingRecord.kt',
          'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/entity/GatewayEngineeringEventRecord.kt']
    receipt = {
        'scope': __doc__,
        'base_commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_binding': 'EXACT_WORKING_TREE_HASHES', 'runner_sha256': sha(Path(__file__).read_bytes()),
        'mutation': args.mutation, 'whole_files': [], 'declaration_slices': [], 'boundary_ports': [],
        'test_cases': [], 'commands': [],
        'not_run': ['Full Android compilation, Hilt construction and Room generated adapters',
                    'Android Keystore/checkpoint storage and actual process death or device reboot',
                    'GatewayEngineeringRepository live HTTP/new-job admission and ViewModel/Compose navigation',
                    'Device responsiveness under low-memory conditions']
    }
    receipt['not_run_source_files'] = {
        path: sha((root / path).read_bytes()) for path in [
            'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModel.kt',
            'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringPanel.kt',
            'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayAgentWorkspacePanel.kt',
            'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayHistoricalWorkspacePanel.kt',
            'app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayAgentWorkspaceViewModelTest.kt'
        ]
    }
    mutations = {
        'owner-rebind': ('GatewayWorkspaceObservation.kt', 'payload["owner"] == owner.identity', 'true'),
        'historical-action': ('GatewayAgentWorkspace.kt', 'historicalObservation == null && state != "HISTORICAL" && action in availableActions', 'action in availableActions'),
        'decrypt-race': ('GatewayWorkspaceObservationStore.kt', 'restored.takeIf { prepare(binding) == owner }', 'restored'),
        'stale-control-reference': ('GatewayEngineeringControlObservations.kt', 'entries.remove(requestId)?.second?.invalidate()', 'entries.remove(requestId)')
    }
    for path in paths:
        raw = (root / path).read_bytes()
        body = raw.decode()
        mutation = mutations.get(args.mutation)
        if mutation and path.endswith('/' + mutation[0]):
            assert body.count(mutation[1]) == 1
            body = body.replace(mutation[1], mutation[2], 1)
        (source / Path(path).name).write_text(body)
        receipt['whole_files'].append({'path': path, 'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode())})
        if path.endswith('Test.kt'):
            receipt['test_cases'] += re.findall(r'@Test\s+fun (\w+)\(', body)

    models_path = base + 'GatewayEngineeringModels.kt'
    models = (root / models_path).read_text()
    selections = [
        ('GatewayEngineeringAcceptance', '@Serializable\ndata class GatewayEngineeringAcceptance(', '\n\ninternal fun requireGatewayAcceptanceDependencies'),
        ('requireGatewayAcceptanceDependencies', 'internal fun requireGatewayAcceptanceDependencies(', '\n\n@Serializable\ndata class GatewayRequirementEvidence'),
        ('GatewayRequirementEvidence', '@Serializable\ndata class GatewayRequirementEvidence(', '\n\n@OptIn'),
        ('GatewayEngineeringRequest', '@Serializable\ndata class GatewayEngineeringRequest(', '\n\n/** Exact observed PR identity'),
        ('GatewayEngineeringUpdate', '@Serializable\ndata class GatewayEngineeringUpdate(', '\n\n@Serializable'),
        ('GatewayEngineeringJob', '@Serializable\ndata class GatewayEngineeringJob(', '\n\n/** No credentials or merge approval'),
        ('GatewayEngineeringBinding', '@Serializable\ndata class GatewayEngineeringBinding(', '\n\n/** The implement workflow'),
        ('GatewayIntegrationBatchProgress', '@Serializable\ndata class GatewayIntegrationBatchProgress(', '\n\n@Serializable'),
        ('gatewayDerivedWorkingBranch/gatewayWorkingBranchMatches', 'internal fun gatewayDerivedWorkingBranch(', '\n\n@Serializable\ndata class GatewayEngineeringPreflight(')
    ]
    declarations = []
    identity_path = base + 'GatewayJobModels.kt'
    identity_body = (root / identity_path).read_text()
    begin = identity_body.index('internal fun gatewayIdentityKey(')
    selected = identity_body[begin:identity_body.index('\n\ninternal fun requireGatewayIdentity(', begin)]
    declarations.append(selected)
    receipt['declaration_slices'].append({'path': identity_path, 'source_sha256': sha(identity_body.encode()),
                                         'declaration': 'gatewayIdentityKey', 'declaration_sha256': sha(selected.encode())})
    for name, start, end in selections:
        begin = models.index(start)
        selected = models[begin:models.index(end, begin)]
        declarations.append(selected)
        receipt['declaration_slices'].append({'path': models_path, 'source_sha256': sha(models.encode()), 'declaration': name, 'declaration_sha256': sha(selected.encode())})
    client_path = base + 'GatewayEngineeringClient.kt'
    client = (root / client_path).read_text()
    rejected = client[client.index('open class GatewayEngineeringRequestRejected('):].strip()
    assert rejected.endswith('}')
    declarations.append(rejected)
    receipt['declaration_slices'].append({'path': client_path, 'source_sha256': sha(client.encode()), 'declaration': 'GatewayEngineeringRequestRejected', 'declaration_sha256': sha(rejected.encode())})
    (source / 'GatewayObservationDtoDeclarations.kt').write_text(
        '@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)\n'
        'package dev.chungjungsoo.gptmobile.data.github\n'
        'import kotlinx.serialization.Serializable\nimport kotlinx.serialization.SerialName\nimport kotlinx.serialization.EncodeDefault\n'
        'import kotlinx.serialization.json.JsonObject\nimport kotlinx.serialization.json.Json\nimport java.security.MessageDigest\n'
        + '\n\n'.join(declarations) + '\n')

    repository_path = base + 'GatewayEngineeringRepository.kt'
    repository = (root / repository_path).read_text()
    begin = repository.index('    suspend fun workspace(requestId: String)')
    workspace_routes = repository[begin:repository.index('\n    suspend fun workspaceTree(', begin)]
    begin = repository.index('    private suspend fun workspaceRoute(')
    identity_route = repository[begin:repository.index('\n    suspend fun exportOutput(', begin)]
    begin = repository.index('    suspend fun qualifiedReadRoutes(')
    handoff_routes = repository[begin:repository.index('\n    /** False means an explicitly unsupported', begin)]
    begin = repository.index('    suspend fun observe(requestId: String)')
    polling_routes = repository[begin:repository.index('\n    private suspend fun observationCandidates(', begin)]
    begin = repository.index('    private fun controlObservationKey(')
    observation_helpers = repository[begin:repository.index('\n    companion object', begin)]
    for name, selected in [('workspace/workspaceBound/openWorkspace/savedWorkspace', workspace_routes), ('workspaceRoute', identity_route),
                           ('observe/poll/pollBound/verifyReceipt/mirror', polling_routes),
                           ('controlObservationKey/recordControlObservation/withControlObservation/observationDecision', observation_helpers),
                           ('qualifiedReadRoutes/handoffReadOnly', handoff_routes)]:
        receipt['declaration_slices'].append({'path': repository_path, 'source_sha256': sha(repository.encode()), 'declaration': name, 'declaration_sha256': sha(selected.encode())})
    store_path = base + 'GatewayEngineeringStore.kt'
    store = (root / store_path).read_text()
    begin = store.index('    suspend fun save(binding:')
    store_write = store[begin:store.index('\n    companion object', begin)]
    receipt['declaration_slices'].append({'path': store_path, 'source_sha256': sha(store.encode()),
                                         'declaration': 'save/record/events', 'declaration_sha256': sha(store_write.encode())})
    fixtures = root / 'scripts/validation/fixtures/gateway_workspace_observation'
    for path in sorted(fixtures.iterdir()):
        if path.suffix not in {'.kt', '.in'}:
            continue
        raw = path.read_bytes()
        body = raw.decode()
        if path.name == 'RepositoryBoundary.kt.in':
            assert body.count('@WORKSPACE_DECLARATIONS@') == body.count('@WORKSPACE_ROUTE_DECLARATION@') == 1
            body = body.replace('@WORKSPACE_DECLARATIONS@', workspace_routes + '\n' + handoff_routes).replace('@WORKSPACE_ROUTE_DECLARATION@', identity_route)
            assert body.count('@POLL_DECLARATIONS@') == body.count('@OBSERVATION_HELPERS@') == 1
            body = body.replace('@POLL_DECLARATIONS@', polling_routes).replace('@OBSERVATION_HELPERS@', observation_helpers)
        if path.name == 'EngineeringStoreBoundary.kt.in':
            assert body.count('@STORE_SAVE_DECLARATIONS@') == 1
            body = body.replace('@STORE_SAVE_DECLARATIONS@', store_write)
        (source / path.name.removesuffix('.in')).write_text(body)
        receipt['boundary_ports'].append({'path': str(path.relative_to(root)), 'source_sha256': sha(raw),
                                          'compiled_sha256': sha(body.encode()),
                                          'kind': 'store_owner_test' if path.name.endswith('Test.kt') else 'explicit_host_boundary_port'})
        if path.name.endswith('Test.kt'):
            receipt['test_cases'] += re.findall(r'@Test\s+fun (\w+)\(', raw.decode())

    names = [
        'kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
        'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
        'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
        'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
        'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'
    ]
    pins = json.loads((args.dependencies / 'pinned-sha256.json').read_text())
    jars = [(args.dependencies / name).resolve() for name in names]
    for path in jars:
        if not path.is_file() or sha(path.read_bytes()) != pins.get(path.name):
            raise SystemExit('Missing or mismatched pinned dependency: ' + path.name)
    receipt['dependencies'] = {path.name: sha(path.read_bytes()) for path in jars}
    classpath = os.pathsep.join(map(str, jars))

    def run(label, command):
        completed = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=420)
        (out / (label + '.log')).write_text(completed.stdout)
        receipt['commands'].append({'label': label, 'argv': command, 'exit_code': completed.returncode, 'log_sha256': sha(completed.stdout.encode())})
        print('\n'.join(completed.stdout.splitlines()[-4:]) if args.mutation and label == 'junit' else completed.stdout)
        return completed

    compiled = run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                               '-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
                               '-Xplugin=' + str(jars[-1]), '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))])
    status = compiled.returncode
    if not status:
        tested = run('junit', ['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + os.pathsep + classpath, 'org.junit.runner.JUnitCore',
                               *['dev.chungjungsoo.gptmobile.data.github.' + name for name in [
                                   'GatewayWorkspaceObservationTest', 'GatewayWorkspaceTransportFallbackTest',
                                   'GatewayWorkspaceObservationStoreHostTest', 'GatewayWorkspaceObservationRoutesHostTest',
                                   'GatewayAgentWorkspaceTest', 'GatewayReadRouteRepositoryHostTest']]])
        status = tested.returncode
        expected = {
            'owner-rebind': ['everyOwnerIdentityAndAcceptedDefinitionMustStillMatch', 'changedOrMissingCredentialRecordCannotAdoptOldObservation'],
            'historical-action': ['staleSourceAndRevisionAreHistoricalWithoutCurrentActionAuthority'],
            'decrypt-race': ['privacyOrBindingChangedDuringDecryptCannotPublishTheView'],
            'stale-control-reference': ['failedJobReadInvalidatesAnAlreadyRenderedControlReference',
                                        'anUnverifiedOrUncommittedResponseCannotRefreshControls']
        }.get(args.mutation, [])
        if args.mutation:
            detected = bool(status and all(name + '(' in tested.stdout for name in expected))
            receipt['negative_control_detected'] = detected
            receipt['negative_control_expected_tests'] = expected
            status = 0 if detected else 1
    bound = receipt['whole_files'] + receipt['declaration_slices'] + receipt['boundary_ports']
    unchanged = (all(sha((root / entry['path']).read_bytes()) == entry['source_sha256'] for entry in bound)
                 and all(sha((root / path).read_bytes()) == value for path, value in receipt['not_run_source_files'].items())
                 and sha(Path(__file__).read_bytes()) == receipt['runner_sha256'])
    receipt['inputs_unchanged'] = unchanged
    if not unchanged:
        status = 1
    receipt['status'] = 'PASSED' if not status else 'FAILED'
    receipt['test_count'] = len(receipt['test_cases'])
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'test_count': receipt['test_count'], 'mutation': args.mutation}))
    return status


if __name__ == '__main__':
    raise SystemExit(main())
