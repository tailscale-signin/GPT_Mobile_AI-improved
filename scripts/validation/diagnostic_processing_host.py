#!/usr/bin/env python3
"""Run bounded diagnostic processing, fatal delegation and privacy authority JVM behavior.

Compiles complete processing/redaction/event/export/memory/context/boundary owners and
their tests. Room annotation ports only decorate the real ToolConnection entity.
The SecretVault interface and PrivacyModeStore transport checks are source-exact
declarations. Android preferences, key storage, AppLogRecorder Android lifecycle,
IssueReportIncidents repositories and physical-device crash reproduction are not
qualified by this host fixture. Real Ktor/OkHttp and CIO requests use a loopback
HTTP server with the production metadata gate, privacy plugin, native ticket
bridge and physical recheck, including cached authority loss before sending.
The compatibility DiagnosticRecordingBudget helper has its own tests; production
recording uses its headroom predicate inside DiagnosticProcessingBudget. Testing
the helper's legacy OOM result does not qualify it as a production recovery path.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--http-dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if (out / 'receipt.json').exists():
        parser.error('Select a new output directory to preserve the existing receipt')
    source = out / 'source'
    source.mkdir(exist_ok=True)
    manifest = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
    for item in manifest.iter():
        item.tag = item.tag.split('}')[-1]
    pins = {}
    for artifact in manifest.findall('.//artifact'):
        pins.setdefault(artifact.get('name'), set()).update(item.get('value') for item in artifact.findall('sha256'))
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar',
             'kotlin-reflect-1.6.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'annotations-23.0.0.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar',
             'kotlinx-serialization-json-jvm-1.11.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
             'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar']
    jars = [(args.dependencies / name).resolve() for name in names]
    plugin = jars[-1]
    http_names = ['ktor-client-core-jvm', 'ktor-client-okhttp-jvm', 'ktor-events-jvm', 'ktor-http-jvm',
                  'ktor-io-jvm', 'ktor-utils-jvm', 'ktor-websockets-jvm', 'ktor-websocket-serialization-jvm',
                  'ktor-serialization-jvm', 'ktor-sse-jvm', 'ktor-client-cio-jvm', 'ktor-http-cio-jvm',
                  'ktor-network-jvm', 'ktor-network-tls-jvm']
    jars += [(args.http_dependencies / (name + '-3.6.0.jar')).resolve() for name in http_names]
    jars += [(args.http_dependencies / name).resolve() for name in [
        'kotlinx-io-core-jvm-0.9.1.jar', 'kotlinx-io-bytestring-jvm-0.9.1.jar',
        'okhttp-jvm-5.5.0.jar', 'okio-jvm-3.18.2.jar', 'slf4j-api-2.0.19.jar']]
    for jar in jars:
        if not jar.is_file() or sha(jar) not in pins.get(jar.name, set()):
            raise ValueError('Dependency differs from repository pins: ' + jar.name)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    owners = ['DiagnosticProcessingBudget', 'DiagnosticRecordingBudget', 'DiagnosticPrivacy', 'DiagnosticJson', 'DiagnosticSemanticFields',
              'StructuredDiagnosticEvent', 'StructuredDiagnosticExport', 'DiagnosticClassification',
              'DiagnosticExecutionEvidence', 'DiagnosticRecordChunks', 'DiagnosticLogSnapshot', 'FrameJankPolicy',
              'AndroidProcessExitEvidence', 'DiagnosticFatalFailureHandler', 'DiagnosticCaptureMemoryPolicy',
              'DiagnosticExportMemory', 'IntelligenceMemoryPressure', 'BoundedDiagnosticPendingQueue', 'BoundedDiagnosticLogStore',
              'BoundedDiagnosticIdentityWindow', 'DiagnosticCoalescer', 'ParsedMetadataObservation',
              'DiagnosticEventEnvelope', 'DiagnosticReceiptProjection', 'DiagnosticExportSummary',
              'DiagnosticOperationCounts', 'DiagnosticIncidentTracker', 'DiagnosticCrashCorrelation', 'DiagnosticPhaseAggregation', 'DiagnosticIntervalCoverage', 'DiagnosticCaptureTimings', 'DiagnosticSnapshotMetadata', 'DiagnosticCriticalPersistence']
    tests = {
        'diagnostics': ['DiagnosticProcessingBudgetTest', 'DiagnosticRecordingBudgetTest', 'DiagnosticResourcePressureTest',
                        'DiagnosticSafePrefixTest', 'DiagnosticFatalFailureHandlerTest', 'DiagnosticPrivacyTest',
                        'StructuredDiagnosticEventTest', 'DiagnosticCaptureMemoryPolicyTest', 'BoundedDiagnosticPendingQueueTest', 'IntelligenceMemoryPressureTest', 'BoundedDiagnosticLoggingTest',
                        'StructuredDiagnosticExportTest', 'DiagnosticExportSummaryTest', 'DiagnosticIncidentTrackerTest', 'DiagnosticIntelligenceCoverageTest', 'DiagnosticIntervalCoverageTest'],
        'privacy': ['ConversationPrivacyAuthorityTest', 'ConversationPrivacyContextTest', 'ConversationPrivacyBoundaryTest'],
        'security': ['EndpointSecretsTest'],
        'network': ['ConversationPrivacyAuthorityHttpTest'],
    }
    paths = [base + 'diagnostics/' + name + '.kt' for name in owners] + [
        base + 'security/EndpointSecrets.kt', base + 'database/entity/ToolConnection.kt',
        base + 'privacy/ConversationPrivacyContext.kt', base + 'privacy/ConversationPrivacyBoundary.kt',
        base + 'privacy/MaskedProviderCall.kt', base + 'network/ConversationPrivacyHttp.kt',
        base + 'network/PrivateExternalServiceGate.kt', base + 'network/MetadataResponseObservation.kt',
        base + 'github/GitHubAcceptanceDependencies.kt']
    paths += ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/' + package + '/' + name + '.kt'
              for package, classes in tests.items() for name in classes]
    hashes = {}
    for name in paths:
        path = root / name
        (source / path.name).write_bytes(path.read_bytes())
        hashes[name] = sha(path)
    slices = {}

    def declaration(path: str, name: str, start: str, end: str, prefix: str, suffix: str = '') -> None:
        text = (root / path).read_text()
        value = text[text.index(start):text.index(end, text.index(start))]
        (source / name).write_text(prefix + value + suffix)
        slices[name] = {'path': path, 'source_sha256': sha(root / path), 'declaration_sha256': hashlib.sha256(value.encode()).hexdigest(), 'start': start, 'end': end}

    declaration(base + 'security/SecretVault.kt', 'SecretVault.kt', 'interface SecretVault', '\nclass SecretVaultException',
                'package dev.chungjungsoo.gptmobile.data.security\n')
    declaration(base + 'diagnostics/AppLogRecorder.kt', 'AppLogEntry.kt', 'internal val diagnosticProcessSessionId', '\n/** Opt-in app logs.',
                'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport java.time.Instant\nimport android.app.Application\nimport android.os.Process\n')
    native_path = base + 'diagnostics/LocalRuntimeIncidentHistory.kt'
    native_text = (root / native_path).read_text()
    native_value = native_text[native_text.index('internal fun readNativeIncidentRecords'):]
    (source / 'NativeIncidentRecords.kt').write_text('package dev.chungjungsoo.gptmobile.data.diagnostics\nimport java.io.File\nimport kotlinx.serialization.json.*\n' + native_value)
    slices['NativeIncidentRecords.kt'] = {'path': native_path, 'source_sha256': sha(root / native_path),
                                        'declaration_sha256': hashlib.sha256(native_value.encode()).hexdigest(),
                                        'start': 'internal fun readNativeIncidentRecords', 'end': 'EOF'}
    declaration(base + 'context/RequestAuthorizationGuard.kt', 'RequestAuthorizationGuard.kt', 'internal class RequestAuthorizationGuard', '\ninternal fun AgentProviderSession.withRequestAuthorization',
                'package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\n')
    declaration(base + 'network/gateway/GatewayAvailability.kt', 'GatewayAvailabilityModel.kt', 'internal fun validGatewayAvailabilityModel', '\n\n/**',
                'package dev.chungjungsoo.gptmobile.data.network.gateway\n')
    declaration(base + 'privacy/PrivacyProfileEligibility.kt', 'PrivacyProfileEligibility.kt', '    internal fun privateGateway', '\n}',
                'package dev.chungjungsoo.gptmobile.data.privacy\nimport java.net.URI\ninternal object PrivacyProfileEligibility {\n', '\n}\n')
    declaration(base + 'free/FreeProviderDiagnostics.kt', 'FreeProviderFailureRecord.kt', '@Serializable\ndata class FreeProviderFailureRecord', '\n/** Small independent failure history',
                'package dev.chungjungsoo.gptmobile.data.free\nimport kotlinx.serialization.Serializable\n')
    for name in ['FreeCooldown', 'FreeResponseObservation']:
        declaration(base + 'network/' + name + '.kt', name + '.kt', '@Serializable\ndata class ' + name, ') {\n',
                    'package dev.chungjungsoo.gptmobile.data.network\nimport kotlinx.serialization.Serializable\n', ')\n')
    privacy = base + 'privacy/PrivacyModeStore.kt'
    declaration(privacy, 'UnverifiedServiceTransport.kt', 'internal class UnverifiedServiceTransport', '\n/** Categories',
                'package dev.chungjungsoo.gptmobile.data.privacy\n')
    privacy_source = (root / privacy).read_text()
    active = privacy_source[privacy_source.index('        fun active(): Boolean'):privacy_source.index('\n        /** Read-only diagnostic')]
    require_start = privacy_source.index('        fun requireUnprotectedTransport() {')
    unprotected = privacy_source[require_start:privacy_source.index('\n    }\n', require_start)]
    transport_checks = active + '\n' + unprotected
    (source / 'PrivacyTransportChecks.kt').write_text('package dev.chungjungsoo.gptmobile.data.privacy\ninternal object PrivacyModeStore {\n' + transport_checks + '\n}\n')
    slices['PrivacyTransportChecks.kt'] = {'path': privacy, 'source_sha256': sha(root / privacy),
                                         'declaration_sha256': hashlib.sha256(transport_checks.encode()).hexdigest(),
                                         'declarations': ['PrivacyModeStore.Companion.active', 'PrivacyModeStore.Companion.requireUnprotectedTransport']}
    ports = {
        'ProviderAuthorityPort.kt': '''package dev.chungjungsoo.gptmobile.data.context
data class CapturedProviderAuthority(val profileUid: String, val model: String, val registeredRevision: String, val policyRevision: String, val permissionRevision: String, val routeRevision: String, val chatId: Int? = null)
''',
        'AndroidIdentity.kt': '''package android.app
object Application { fun getProcessName(): String = "host.fixture" }
object ApplicationExitInfo {
 const val REASON_EXIT_SELF = 1; const val REASON_SIGNALED = 2; const val REASON_LOW_MEMORY = 3
 const val REASON_CRASH = 4; const val REASON_CRASH_NATIVE = 5; const val REASON_ANR = 6
 const val REASON_INITIALIZATION_FAILURE = 7; const val REASON_PERMISSION_CHANGE = 8
 const val REASON_EXCESSIVE_RESOURCE_USAGE = 9; const val REASON_USER_REQUESTED = 10
 const val REASON_USER_STOPPED = 11; const val REASON_DEPENDENCY_DIED = 12; const val REASON_OTHER = 13
}
''',
        'AndroidClock.kt': '''package android.os
object Process { fun myPid(): Int = 1 }
object SystemClock { fun elapsedRealtime(): Long = 1L }
''',
        'RoomAnnotations.kt': '''package androidx.room
annotation class Entity(val tableName: String, val indices: Array<Index> = [])
annotation class Index(val value: Array<String>, val unique: Boolean = false)
annotation class ColumnInfo(val name: String, val defaultValue: String = "")
annotation class PrimaryKey
@Target(AnnotationTarget.PROPERTY_GETTER) annotation class Ignore
''',
    }
    for name, value in ports.items():
        (source / name).write_text(value)
    receipt = {
        'schema': 'diagnostics.processing-host.v1', 'scope': __doc__,
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_binding': 'EXACT_WORKING_TREE_BYTES', 'whole_files': hashes, 'declaration_slices': slices,
        'ports': {name: {'sha256': hashlib.sha256(value.encode()).hexdigest(), 'purpose': 'Room annotations, Android identity/constants or opaque provider-authority shape. The real privacy guard invokes the controlled test callback; no tested diagnostic/privacy behavior is replaced.'} for name, value in ports.items()},
        'runner_sha256': sha(Path(__file__)), 'verification_manifest_sha256': sha(root / 'gradle/verification-metadata.xml'),
        'dependency_sha256': {jar.name: sha(jar) for jar in jars}, 'commands': [],
        'test_cases': {name: re.findall(r'@Test\s+fun ([^(]+)\(', (source / (name + '.kt')).read_text()) for classes in tests.values() for name in classes},
        'not_run': ['Android recorder lifecycle and issue repository integration', 'Android key vault/preferences persistence', 'Live provider service, TLS, DNS and Android network behavior', 'Physical-device crash or allocation reproduction', 'Full Android build']
    }
    cp = os.pathsep.join(map(str, jars))

    def run(label: str, command: list[str]) -> bool:
        result = subprocess.run(command, cwd=root, capture_output=True, text=True)
        log = out / (label + '.log')
        log.write_text(result.stdout + result.stderr)
        receipt['commands'].append({'label': label, 'command': command, 'exit_code': result.returncode, 'log_sha256': sha(log)})
        print(result.stdout + result.stderr, end='')
        return result.returncode == 0

    classes = out / 'tests.jar'
    compiled = run('compile', ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                               '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', cp,
                               '-Xplugin=' + str(plugin), '-d', str(classes), *map(str, sorted(source.glob('*.kt')))])
    passed = compiled and run('junit', ['java', '-ea', '-Xmx256m', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                                      *['dev.chungjungsoo.gptmobile.data.' + package + '.' + name for package, values in tests.items() for name in values]])
    unchanged = all(sha(root / name) == digest for name, digest in hashes.items()) and sha(Path(__file__)) == receipt['runner_sha256'] and all(sha(root / item['path']) == item['source_sha256'] for item in slices.values())
    receipt['inputs_unchanged'] = unchanged
    receipt['status'] = 'PASSED' if passed and unchanged else 'FAILED'
    if (out / 'junit.log').exists():
        match = re.search(r'OK \((\d+) tests\)', (out / 'junit.log').read_text())
        receipt['test_count'] = int(match[1]) if match else None
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': receipt['status'], 'tests': receipt.get('test_count'), 'inputs_unchanged': unchanged}))
    return 0 if receipt['status'] == 'PASSED' else 1


if __name__ == '__main__':
    raise SystemExit(main())
