#!/usr/bin/env python3
"""Run complete queue presentation/order and readiness-demand owners on the JVM.

Android clocks, logging, transport, profile/settings DTOs are declared boundary ports.
This does not qualify Room transactions, Hilt, Compose, a physical IME, or live Gateway dispatch.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    source = args.out.resolve() / 'source'
    source.mkdir(parents=True, exist_ok=True)
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
             'kotlin-script-runtime-2.4.20.jar', 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'annotations-23.0.0.jar', 'javax.inject-1.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    metadata = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
    for node in metadata.iter():
        node.tag = node.tag.split('}')[-1]
    allowed = {}
    for artifact in metadata.findall('.//artifact'):
        allowed.setdefault(artifact.attrib['name'], set()).update(value.attrib['value'] for value in artifact.findall('sha256'))
    dependencies = {}
    for name in names:
        value = digest((args.dependencies / name).read_bytes())
        if value not in allowed.get(name, set()):
            raise SystemExit('Unverified dependency: ' + name)
        dependencies[name] = value
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    paths = [base + value for value in ('queue/GatewayQueuePresentation.kt', 'queue/GatewayLocalQueueOrder.kt',
        'github/GatewayQueueObservation.kt', 'github/GatewayChatProfilePolicy.kt',
        'network/gateway/GatewayDirectConnectionProbe.kt', 'network/gateway/GatewayAvailability.kt',
        'network/gateway/GatewayAvailabilityRepository.kt', 'network/gateway/GatewayAvailabilitySource.kt',
        'context/RouteCapabilityCache.kt')]
    tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    paths += [tests + 'queue/GatewayQueuePresentationTest.kt', tests + 'network/gateway/GatewayAvailabilityDemandTest.kt']
    files = {}
    for path in paths:
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        files[path] = digest(raw)
    # Keep presentation decisions source-exact without importing the Android model loader.
    slices = {}

    def include(name, path, start, end, imports='', suffix=''):
        raw = (root / (base + path)).read_text()
        part = raw[raw.index(start):raw.index(end, raw.index(start))]
        text = raw.splitlines()[0] + '\n' + imports + part + suffix
        (source / name).write_text(text)
        slices[base + path] = dict(source=digest(raw.encode()), compiled=digest(text.encode()))

    include('ModelAdmission.kt', 'queue/GatewayQueueModelAdmission.kt',
            'internal object GatewayQueueModelAdmission', '    suspend fun prepareAndStart(',
            'import dev.chungjungsoo.gptmobile.data.network.gateway.*\n', '}\n')
    include('Locality.kt', 'model/ModelDelegationSettings.kt',
            'fun dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2.isPrivateDestination', '/** UI workload presets')
    include('ConnectionKey.kt', 'network/gateway/GatewayExclusivePolicy.kt',
            'internal fun gatewayExclusiveConnectionKey', 'internal fun IntelligenceEffort?',
            'import dev.chungjungsoo.gptmobile.data.research.researchHash\n')
    ports = {
        'PrivacyPort.kt': '''package dev.chungjungsoo.gptmobile.data.privacy
class ConversationPrivacyContext(val enabled: Boolean) {
    companion object {
        fun capture(): ConversationPrivacyContext? = error("Unqualified live transport boundary")
    }
}
''',
        'ClockPort.kt': '''package android.os
object SystemClock { fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000 }
''',
        'ProfilePort.kt': '''package dev.chungjungsoo.gptmobile.data.database.entity
import dev.chungjungsoo.gptmobile.data.model.ClientType
data class PlatformV2(val uid: String = "", val enabled: Boolean = true, val name: String = "", val model: String = "", val apiUrl: String = "", val token: String? = null, val compatibleType: ClientType = ClientType.LLAMA)
''',
        'SettingsPort.kt': '''package dev.chungjungsoo.gptmobile.data.model
enum class ClientType { LLAMA, OLLAMA, OPENAI, CUSTOM, LITERT_LM }
data class Override(val engineeringGatewayProfileUid: String? = null)
data class AppFeatureSettings(val githubProfileOverrides: Map<String, Override> = emptyMap(), val gatewayExclusiveConnections: Set<String> = emptySet())
''',
        'GitHubPort.kt': '''package dev.chungjungsoo.gptmobile.data.github
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
data class GatewayActionReadinessEvidence(val unused: Boolean = false)
object GitHubAutonomousEngineeringPolicy { fun supportsSavedJobs(profile: PlatformV2) = profile.enabled }
fun engineeringGatewayProfile(profiles: List<PlatformV2>, uid: String) = profiles.singleOrNull { it.uid == uid }
fun PlatformV2.engineeringConfig() = ProviderRequestConfig(apiUrl, token, profileUid = uid)
''',
        'NetworkPort.kt': '''package dev.chungjungsoo.gptmobile.data.network
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
data class ProviderRequestConfig(val apiUrl: String, val token: String?, val profileUid: String? = null, val profileRevision: String? = null)
enum class ConnectionHealth { DNS_FAILED, ROUTE_UNAVAILABLE, CONNECTION_REFUSED, CONNECT_TIMEOUT, UNKNOWN }
class LocalServiceUnavailableException(val health: ConnectionHealth) : Exception()
class PrivateMetadataDenied : Exception()
object LocalServiceHealth { val networkEpoch = 0L; fun classify(failure: Exception) = ConnectionHealth.UNKNOWN }
class LocalMetadataReadAttempt(val attempt: Int, val operation: String) : AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<LocalMetadataReadAttempt> }
''',
        'GatewayPort.kt': '''package dev.chungjungsoo.gptmobile.data.network.gateway
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
data class GatewayCapabilities(val version: String? = null, val gatewayVersion: String? = null, val instanceId: String? = null, val features: Map<String, JsonElement> = emptyMap()) { fun supportsFeature(name: String) = features[name] == JsonPrimitive(true) }
data class GatewayReadinessObservation(val instanceId: String, val ready: Boolean, val generationReady: Boolean?, val selectedModelAvailable: Boolean?, val draining: Boolean, val receivedAtMillis: Long, val availableWorkers: Long? = null, val canAccept: Boolean? = null, val canQueue: Boolean? = null, val modelLoading: Boolean? = null, val observedAtMillis: Long? = null, val observationAgeMillis: Long? = null, val receivedAtMonotonicMillis: Long? = null, val reasonCode: String? = null, val retryable: Boolean? = null, val dependency: String? = null, val upstreamStatus: Int? = null, val recoveryAction: String? = null)
class GatewayAPI { suspend fun getCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean): GatewayCapabilities? = error("Unqualified transport boundary") }
class GatewayDashboardClient { suspend fun readiness(config: ProviderRequestConfig, model: String, forceRefresh: Boolean): GatewayReadinessObservation? = error("Unqualified transport boundary") }
class GatewayDashboardAccessDenied : Exception()
class GatewayObserverCancellation(reason: String) : CancellationException(reason)
class GatewayNetworkRecoveryMonitor { val routeAvailable = flowOf(true); val routeChanges = flowOf(0L) }
object GatewayClientDiagnostics { fun routeIdentity(config: ProviderRequestConfig) = config.apiUrl + "|" + config.token; fun runtimeEpoch(config: ProviderRequestConfig) = "unobserved" }
fun gatewayDiagnosticRecovery(code: String): String? = null
''',
        'HashPort.kt': '''package dev.chungjungsoo.gptmobile.data.research
fun researchHash(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
''',
        'LogPort.kt': '''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun recordEvent(category: String, event: String, fields: Map<String, Any?>, level: String = "I") {} }
'''
    }
    for name, value in ports.items():
        (source / name).write_text(value)
    cp = ':'.join(str((args.dependencies / name).resolve()) for name in names)
    output = args.out.resolve() / 'classes'
    command = ['java', '-Xmx768m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
               '-Xplugin=' + str((args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar').resolve()),
               '-d', str(output), *map(str, sorted(source.glob('*.kt')))]
    compiled = subprocess.run(command, text=True, capture_output=True)
    (args.out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    if compiled.returncode:
        raise SystemExit(compiled.stdout + compiled.stderr)
    tested = subprocess.run(['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', str(output) + ':' + cp, 'org.junit.runner.JUnitCore',
        'dev.chungjungsoo.gptmobile.data.queue.GatewayQueuePresentationTest',
        'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityDemandTest'], text=True, capture_output=True)
    (args.out / 'tests.log').write_text(tested.stdout + tested.stderr)
    receipt = dict(scope=__doc__, source_revision=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        source_state='Working-tree hashes identify executed source', whole_files=files, declaration_slices=slices,
        ports={key: digest(value.encode()) for key, value in ports.items()}, dependencies=dependencies,
        runner_sha256=digest(Path(__file__).read_bytes()), result='PASS' if tested.returncode == 0 else 'FAIL')
    (args.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(tested.stdout + tested.stderr)
    raise SystemExit(tested.returncode)


if __name__ == '__main__':
    main()
