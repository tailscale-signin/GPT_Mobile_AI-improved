#!/usr/bin/env python3
"""Execute complete authenticated connection, TLS, repository and bounded-read owners.

Uses real pinned Ktor/OkHttp dependencies and a loopback TLS listener with JVM ECDSA
device signatures. Android Keystore, profile/health services and encrypted storage
are explicit boundary ports. Full EngineeringClient/JobClient callers, Hilt,
physical LAN/Tailscale transitions and Android process survival remain unqualified.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def declaration(body, marker):
    start = body.index(marker)
    opening = body.index('{', start)
    depth = 1
    offset = opening + 1
    while depth:
        if body[offset] == '{':
            depth += 1
        elif body[offset] == '}':
            depth -= 1
        offset += 1
    return body[start:offset]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--transport-dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    source = out / 'source'
    source.mkdir(exist_ok=True)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/'
    paths = [base + 'network/gateway/' + name + '.kt' for name in (
        'GatewayConnectionOwner', 'GatewayControlTransport', 'GatewayControlModels', 'GatewayControlRepository', 'GatewayPluginCatalog',
        'GatewayReadRouteHandoff', 'GatewayReadRouteRegistry', 'GatewayDiscoveryPolicy')]
    paths += [base + 'network/BoundedMetadata.kt', base + 'network/LocalEndpointConnectionPolicy.kt', base + 'github/GatewayArtifactReadCache.kt']
    paths += ['app/src/main/java/dev/chungjungsoo/gptmobile/llama/LlamaLaunchSettings.kt']
    paths += [tests + name + '.kt' for name in ('GatewayConnectionOwnerTest', 'GatewayControlConnectionTransportTest', 'GatewayReadRouteHandoffTest', 'GatewayDiscoveryPolicyTest')]
    fixtures = sorted((root / 'scripts/validation/fixtures/gateway_connections').glob('*.kt'))
    inputs = {path: digest(root / path) for path in paths}
    inputs.update({str(path.relative_to(root)): digest(path) for path in fixtures})
    for path in [root / path for path in paths] + fixtures:
        shutil.copyfile(path, source / path.name)
    slices = []

    def sliced(path, selected, filename, prefix, suffix='\n'):
        target = source / filename
        target.write_text(prefix + selected + suffix)
        inputs[path] = digest(root / path)
        slices.append({'path': path, 'source_sha256': inputs[path],
                       'declaration_sha256': hashlib.sha256(selected.encode()).hexdigest(),
                       'compiled_sha256': digest(target)})

    path = base + 'model/ModelDelegationSettings.kt'
    body = (root / path).read_text()
    selected = 'enum class EndpointLocality { ON_DEVICE, PRIVATE_NETWORK, EXTERNAL }\n' + declaration(body, 'fun endpointLocality(')
    assert selected in body
    sliced(path, selected, 'EndpointLocality.kt', 'package dev.chungjungsoo.gptmobile.data.model\n')
    path = base + 'network/ResilientStreamingClient.kt'
    selected = declaration((root / path).read_text(), '    fun isPrematureConnectionClose(')
    sliced(path, selected, 'ResilientStreamingClient.kt', 'package dev.chungjungsoo.gptmobile.data.network\ninternal object ResilientStreamingClient {\n', '\n}\n')
    path = base + 'security/SecretVault.kt'
    selected = declaration((root / path).read_text(), 'interface SecretVault {')
    sliced(path, selected, 'SecretVault.kt', 'package dev.chungjungsoo.gptmobile.data.security\n')

    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    transport = ['okhttp-jvm-5.5.0.jar', 'okio-jvm-3.18.2.jar', 'javax.inject-1.jar', 'slf4j-api-2.0.19.jar',
                 'kotlinx-io-core-jvm-0.9.1.jar', 'kotlinx-io-bytestring-jvm-0.9.1.jar']
    transport += [name + '-3.6.0.jar' for name in ('ktor-client-core-jvm', 'ktor-client-okhttp-jvm',
                  'ktor-events-jvm', 'ktor-http-jvm', 'ktor-http-cio-jvm', 'ktor-io-jvm', 'ktor-utils-jvm',
                  'ktor-websockets-jvm', 'ktor-websocket-serialization-jvm', 'ktor-serialization-jvm', 'ktor-sse-jvm')]
    jars = [(args.dependencies / name).resolve() for name in names] + [(args.transport_dependencies / name).resolve() for name in transport]
    plugin = (args.transport_dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar').resolve()
    metadata = root / 'gradle/verification-metadata.xml'
    manifest = ET.parse(metadata).getroot()
    for node in manifest.iter():
        node.tag = node.tag.split('}')[-1]
    allowed = {}
    for artifact in manifest.findall('.//artifact'):
        allowed.setdefault(artifact.get('name'), set()).update(row.get('value') for row in artifact.findall('sha256'))
    for jar in jars + [plugin]:
        if digest(jar) not in allowed.get(jar.name, set()):
            raise ValueError('Dependency differs from committed verification metadata: ' + jar.name)
    classpath = os.pathsep.join(map(str, jars))
    receipt = {
        'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_binding': 'EXACT_WORKING_TREE_BYTES', 'runner_sha256': digest(Path(__file__)),
        'whole_files': {path: inputs[path] for path in paths},
        'boundary_ports': {str(path.relative_to(root)): digest(path) for path in fixtures},
        'declaration_slices': slices, 'dependencies': {jar.name: digest(jar) for jar in jars + [plugin]},
        'verification_manifest_sha256': digest(metadata), 'commands': [],
        'not_run': ['Full Android compilation; existing 8960 MiB admission gate remains unchanged',
                    'Android Keystore and encrypted SecretVault implementation', 'Hilt and framework connectivity callbacks',
                    'Full EngineeringClient/JobClient/ConversationCommandClient call paths',
                    'Physical LAN/Tailscale auth, interface change, process death or suspended-device recovery'],
        'changed_callers': {base + path: digest(root / base / path) for path in (
            'github/GatewayEngineeringClient.kt', 'github/GatewayJobClient.kt', 'github/GatewayConversationCommandClient.kt')}
    }
    inputs.update(receipt['changed_callers'])

    def run(label, command):
        completed = subprocess.run(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        log = out / (label + '.log')
        log.write_text(completed.stdout)
        receipt['commands'].append({'label': label, 'command': command, 'exit_code': completed.returncode, 'log_sha256': digest(log)})
        return completed.returncode == 0

    keystore = out / 'gateway-fixture.p12'
    generated = run('certificate', ['keytool', '-genkeypair', '-alias', 'gateway', '-keyalg', 'RSA', '-keysize', '2048',
        '-validity', '2', '-dname', 'CN=localhost', '-ext', 'SAN=dns:localhost,ip:127.0.0.1', '-storetype', 'PKCS12',
        '-keystore', str(keystore), '-storepass', 'gateway-host-fixture', '-keypass', 'gateway-host-fixture', '-noprompt'])
    compiled = generated and run('compile', ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-Xplugin=' + str(plugin),
        '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))])
    passed = compiled and run('junit', ['java', '-Xmx256m', '-Dgateway.connection.keystore=' + str(keystore),
        '-cp', str(out / 'tests.jar') + os.pathsep + classpath, 'org.junit.runner.JUnitCore',
        'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayConnectionOwnerTest',
        'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlConnectionTransportTest',
        'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteHandoffTest',
        'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDiscoveryPolicyTest'])
    receipt['inputs_unchanged'] = all(digest(root / path) == expected for path, expected in inputs.items())
    receipt['status'] = 'PASSED' if passed and receipt['inputs_unchanged'] else 'FAILED'
    if (out / 'junit.log').exists():
        text = (out / 'junit.log').read_text()
        count = re.search(r'OK \((\d+) tests\)', text)
        receipt['test_count'] = int(count.group(1)) if count else None
        print(text)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'test_count': receipt.get('test_count'), 'inputs_unchanged': receipt['inputs_unchanged']}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
