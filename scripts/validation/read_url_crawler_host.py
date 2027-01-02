#!/usr/bin/env python3
"""Run the whole native ReadUrlTool with pinned Ktor/OkHttp against loopback fixtures.

Production URL validation, DNS pinning, redirect dispatch, complete robots parsing,
page/request/byte accounting and HTTP receipt logic execute unchanged. Android HTML,
PDF extraction, ML Kit OCR, model invocation, heap admission, HTTP telemetry, private-service authorization,
conversation database policy, encrypted performance storage, durable root scheduler and ToolExecutionBudget
are explicit host ports, not qualified here. Performance bookkeeping and native reader observations execute unchanged.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET
import zipfile


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--okhttp-android-aar', type=Path, help='Use classes.jar from the repository-pinned production Android AAR when the JVM variant is unavailable')
parser.add_argument('--split-compilation', action='store_true', help='Compile unchanged native owners and tests as friend modules to lower peak compiler memory')
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
if root == out or root in out.parents or out.exists() and any(out.iterdir()):
    parser.error('Use a new output directory outside the checkout')
source = out / 'source'
source.mkdir(parents=True)
names = [
    'kotlin-compiler-embeddable-2.4.20', 'kotlin-stdlib-2.4.20', 'kotlin-reflect-1.6.10',
    'kotlin-script-runtime-2.4.20', 'kotlin-serialization-compiler-plugin-embeddable-2.4.20',
    'kotlinx-coroutines-core-jvm-1.11.0', 'kotlinx-serialization-core-jvm-1.11.0',
    'kotlinx-serialization-json-jvm-1.11.0', 'annotations-23.0.0', 'junit-4.13.2', 'hamcrest-core-1.3',
    'okhttp-jvm-5.5.0', 'okio-jvm-3.18.2', 'jsoup-1.23.2', 'slf4j-api-2.0.19',
    'kotlinx-io-core-jvm-0.9.1', 'kotlinx-io-bytestring-jvm-0.9.1',
    *[name + '-jvm-3.6.0' for name in ['ktor-client-core', 'ktor-client-okhttp', 'ktor-http', 'ktor-io',
                                     'ktor-utils', 'ktor-events', 'ktor-websockets', 'ktor-websocket-serialization', 'ktor-serialization', 'ktor-sse']],
]
jars = [args.dependencies.resolve() / (name + '.jar') for name in names]
if args.okhttp_android_aar:
    jars = [jar for jar in jars if jar.name != 'okhttp-jvm-5.5.0.jar']
verification = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
ns = {'v': verification.tag.split('}')[0].lstrip('{')}
checksums = {item.attrib['name']: {entry.attrib['value'] for entry in item.findall('v:sha256', ns)}
             for item in verification.findall('.//v:artifact', ns)}
for jar in jars:
    if digest(jar.read_bytes()) not in checksums.get(jar.name, set()):
        raise SystemExit('Unverified dependency: ' + jar.name)
derived_dependencies = {}
if args.okhttp_android_aar:
    archive = args.okhttp_android_aar.resolve()
    archive_digest = digest(archive.read_bytes())
    if archive_digest not in checksums.get('okhttp.aar', set()):
        raise SystemExit('Unverified production OkHttp Android archive')
    extracted = out / 'okhttp-android-5.5.0-classes.jar'
    with zipfile.ZipFile(archive) as contents:
        extracted.write_bytes(contents.read('classes.jar'))
    jars.append(extracted)
    derived_dependencies[extracted.name] = {'archive_sha256': archive_digest, 'member': 'classes.jar'}
receipt = {'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {},
           'dependencies': {jar.name: digest(jar.read_bytes()) for jar in jars},
           'derived_dependencies': derived_dependencies,
           'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
           'runner_sha256': digest(Path(__file__).read_bytes())}
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'


def read(path):
    return (root / path).read_text()


def whole(path):
    raw = (root / path).read_bytes()
    (source / Path(path).name).write_bytes(raw)
    receipt['whole_files'][path] = digest(raw)


def selected(path, first, last=None):
    raw = (root / base / path).read_bytes()
    text = raw.decode()
    start = text.index(first)
    body = text[start:text.index(last, start) if last else None]
    receipt['declaration_slices'][path + '#' + first] = {'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'start': first, 'end': last}
    return body


def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'


for path in [
    'agent/tool/ReadUrlTool.kt', 'agent/tool/PrimaryReport.kt', 'agent/tool/StructuredPageText.kt', 'agent/tool/ReadUrlOrigin.kt', 'agent/tool/ReadUrlFailureReceipt.kt',
    'agent/tool/ChartImageReader.kt', 'agent/tool/ReadUrlRecovery.kt', 'agent/tool/CurrentTemperature.kt',
    'agent/DirectFactRoute.kt', 'agent/ToolContractFingerprint.kt', 'agent/StatusAnswerPolicy.kt', 'retrieval/RetrievalDeadline.kt',
    'agent/tool/DocumentExtractionHandoff.kt', 'agent/tool/SearchFailureReceipt.kt',
    'agent/tool/AdaptiveWebSearch.kt', 'agent/tool/SearchUrlIdentity.kt',
    'agent/tool/PassageSelection.kt', 'agent/tool/ClaimEvidenceGraph.kt', 'agent/tool/SearchEvidenceContract.kt', 'agent/tool/ResearchAcquisitionPlan.kt', 'agent/AdaptiveIntelligenceController.kt',
    'agent/tool/ProResearchPresentation.kt', 'agent/tool/SearchMergePolicy.kt', 'agent/tool/SnippetFingerprint.kt',
    'agent/ResponseDetail.kt', 'github/GitHubRequestMaterial.kt', 'model/SearchSafeSearch.kt', 'model/SearchResultOrder.kt', 'research/ResearchTimeouts.kt',
    'agent/IntelligenceEffort.kt', 'agent/ResearchBudget.kt', 'agent/ToolOperationEffect.kt',
    'context/ProfileReasoningPreference.kt', 'diagnostics/SearchEffortReceipt.kt', 'diagnostics/SearchEvidenceReceipt.kt',
    'retrieval/RetrievalPageAdmission.kt', 'research/ResearchDocumentResult.kt', 'research/academic/ResearchConnectivityGate.kt',
    'crawl/CrawlPolicy.kt', 'crawl/CrawlerRequestPolicy.kt', 'crawl/CrawlerResourcePool.kt', 'crawl/CrawlHttpCache.kt',
    'research/SearchPerformanceBook.kt', 'research/SearchPerformanceLearning.kt', 'research/SearchPerformanceRetention.kt',
    'privacy/ConversationPrivacyContext.kt',
    'agent/EditorialEvidence.kt', 'agent/SafetyCriticalIntent.kt', 'agent/tool/SearchTopicPlan.kt',
]:
    whole(base + path)
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlCrawlerPolicyTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlRecoveryTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ChartImageReaderTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlOriginTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/StructuredPageTextTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlFailureReceiptTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlPerformanceTest.kt')
whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/PageReadHealthTest.kt')
declarations = {
    'SubjectContext.kt': selected('agent/SubjectContext.kt', 'package dev.chungjungsoo.gptmobile.data.agent', '    fun writer(') + '}\n',
    'RequestedFinalOutput.kt': selected('agent/RequestedFinalOutput.kt', 'package dev.chungjungsoo.gptmobile.data.agent', '    fun json()') +
        selected('agent/RequestedFinalOutput.kt', '    companion object {', '        fun fromJson(') + '    }\n}\n',
    'SanitizedCauses.kt': header('network') + 'import java.util.Collections\nimport java.util.IdentityHashMap\n' + selected('network/ProviderTransportFailure.kt', 'internal fun sanitizedCauseTypes(', '\n/**'),
    'AgentContracts.kt': header('agent') + selected('agent/AgentContracts.kt', 'data class AgentToolWorkflowLink(', 'data class AgentToolExchange('),
    'ContractVersion.kt': header('agent') + selected('agent/AgentContractValidation.kt', 'data class AgentContractVersion(', '\ninternal '),
    'ReasoningMode.kt': header('context') + 'import kotlinx.serialization.Serializable\n' + selected('context/ReasoningPolicy.kt', '@Serializable\nenum class ReasoningMode', '\n\n'),
    'ResearchLinks.kt': header('agent.tool') + 'import java.net.URI\n' + selected('agent/tool/DelegationEvidence.kt', 'internal fun publicResearchUrl(', '\n/** Keep exact passages'),
    'DomainScope.kt': header('research') + 'import java.net.URI\n' + selected('research/ResearchEvidence.kt', 'fun researchDomainAllowed(', '\n/** An exact quote'),
    'ConnectionHealth.kt': header('network') + 'import java.net.ConnectException\n' + selected('network/LocalServiceHealth.kt', 'enum class ConnectionHealth {', '\n/** DNS is host scoped') + '\nclass LocalServiceUnavailableException(val health: ConnectionHealth): Exception()\ninternal object LocalServiceHealth {\n' + selected('network/LocalServiceHealth.kt', '    fun classify(', '\n    fun recordFailure') + '\n}\n',
    'PrivacyModeStore.kt': header('privacy') + 'internal object PrivacyModeStore {\n' +
        selected('privacy/PrivacyModeStore.kt', '        fun active(): Boolean', '\n\n') + '\n}\n',
    'PhotoGroup.kt': header('photos') + 'import kotlinx.serialization.Serializable\nimport kotlinx.serialization.Transient\n' +
        selected('photos/PhotoGroup.kt', '@Serializable\ndata class PhotoGroup', '/** Correlate only'),
    'InstantReaderPolicy.kt': header('agent') + 'internal object InstantParallelReader {\n' +
        selected('agent/InstantParallelReader.kt', '        const val ROLE =', '        /**\n         * Repeated self-contained') + '}\n',
    'IntelligenceLookup.kt': header('agent') +
        selected('agent/IntelligenceExecutionPolicy.kt', 'internal enum class IntelligenceTaskKind', '\n\n/**') + '\n' +
        'internal object IntelligenceExecutionPolicy {\n' +
        selected('agent/IntelligenceExecutionPolicy.kt', '        private val greeting', '        private fun complex') +
        selected('agent/IntelligenceExecutionPolicy.kt', '        private fun atomicVitalStatusLookup', '        private fun desiredReviews') + '}\n',
}
for name, body in declarations.items():
    (source / name).write_text(body)
ports = {
    'ReportReaderPort.kt': header('agent.tool') + '''
internal object PrimaryReportReader {
    suspend fun read(context: android.content.Context, file: java.io.File, task: String, ultra: Boolean, direct: Boolean, aliases: Set<String>): dev.chungjungsoo.gptmobile.util.DocumentExtraction.Result = error("Android PDF extraction is outside this host fixture")
}
''',
    'AndroidHtml.kt': 'package android.text\nobject Html { const val FROM_HTML_MODE_LEGACY = 0; fun fromHtml(value: String, flags: Int): CharSequence = error("Android HTML is outside this host fixture") }\n',
    'AndroidContext.kt': 'package android.content\nopen class Context { val cacheDir: java.io.File get() = error("Android document storage is outside this fixture") }\n',
    'AgentPorts.kt': header('agent') + '''
class ToolPayloadMetrics
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
interface ApprovedReadOnlyAgentTool { val approvedReadOnly: Boolean }
internal class ToolOutputAllowance(val bytes: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ToolOutputAllowance>
}
internal class ResearchAcquisitionContext(val budget: ResearchBudget, val root: RootPort? = null, val retainBody: suspend (String) -> List<String>) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ResearchAcquisitionContext>
}
internal class RootPort { suspend fun reserveAcquisition(page: Boolean) { error("Durable root scheduler is outside this fixture") } }
internal suspend fun <T> withResearchAcquisitionPermit(endpoint: String, block: suspend () -> T): T = block()
internal suspend fun researchCaptureCachingAllowed(): Boolean = true
class ResearchRunLedger {
    enum class AcquisitionLane { READ }
    fun discoveryAllowed(): Boolean = error("Durable ledger outside fixture")
    fun charge(logical: Long = 0, physical: Long = 0, downloaded: Long = 0): Boolean = error("Durable ledger outside fixture")
    fun chargeAcquisition(lane: AcquisitionLane, count: Long): Boolean = error("Durable ledger outside fixture")
}
''',
    'PerformanceStoragePort.kt': header('github') + '''
class GitHubRepositoryStateStore {
    suspend fun read(scope: String, key: String): JsonObject? = error("Android encrypted performance storage is outside this host fixture")
    suspend fun write(scope: String, key: String, value: JsonObject): Unit = error("Android encrypted performance storage is outside this host fixture")
    suspend fun remove(scope: String, key: String): Unit = error("Android encrypted performance storage is outside this host fixture")
}
''',
    'PersonalDataPort.kt': header('permissions') + 'class PersonalDataProvenance\n',
    'DiagnosticsPort.kt': header('diagnostics') + '''
object AppLogRecorder { fun record(tag: String, message: String, level: String) {} }
class JavaHeapWorkDeferred: Exception()
object JavaHeapWorkGate { suspend fun <T> run(operation: String, block: suspend () -> T): T = block() }
''',
    'HttpPluginPort.kt': header('telemetry.tool') + 'val ToolStatisticsHttpPlugin = io.ktor.client.plugins.api.createClientPlugin("HostStatisticsPort") {}\n',
    'ExternalGatePort.kt': header('network') + 'val PrivateExternalServiceGate = io.ktor.client.plugins.api.createClientPlugin("HostExternalGatePort") {}\n',
    'CrawlPagePort.kt': header('crawl') + 'data class CrawlPage(val url: String, val finalUrl: String = url, val retrievedAt: Long, val httpCache: JsonObject?)\n',
    'ImageOcrPort.kt': header('agent.tool') + '''
internal object ChartImageOcr {
    suspend fun read(context: android.content.Context, bytes: ByteArray, format: String): String? = error("Android image recognition is outside this fixture")
}
''',
    'DocumentPort.kt': '''package dev.chungjungsoo.gptmobile.util
object DocumentExtraction {
    data class Result(val text: String, val note: String? = null, val warnings: List<String> = emptyList(), val nextPage: Int? = null, val firstPage: Int? = null, val lastPage: Int? = null, val totalPages: Int? = null)
    fun extract(context: android.content.Context, file: java.io.File, mime: String, first: Int, limit: Int): Result = error("Android document extraction is outside this fixture")
}
''',
}
for name, body in ports.items():
    (source / name).write_text(body)
    receipt['ports'][name] = digest(body.encode())
receipt['compiled_sources'] = {path.name: digest(path.read_bytes()) for path in sorted(source.glob('*.kt'))}
cp = ':'.join(map(str, jars))
target_jars = [jar for jar in jars if not jar.name.startswith(('kotlin-compiler-embeddable-', 'kotlin-serialization-compiler-plugin-embeddable-'))]
target_cp = ':'.join(map(str, target_jars))
receipt['target_dependencies'] = [jar.name for jar in target_jars]
all_sources = sorted(source.glob('*.kt'))
if args.split_compilation:
    tests = [path for path in all_sources if path.name.endswith('Test.kt')]
    owners = [path for path in all_sources if path not in tests]
    # CrawlPolicy calls SpecialUseAddress from the native ReadUrlTool owner; keep that cycle together.
    stages = [('owners', owners), ('tests', tests)]
else:
    stages = [('tests', all_sources)]
compiled_jars = []
receipt['compile_stages'] = []
compile_log = []
for module, paths in stages:
    output = out / (module + '.jar')
    command = ['java', '-Xmx256m', '-XX:MaxMetaspaceSize=128m', '-XX:ReservedCodeCacheSize=64m', '-XX:+UseSerialGC', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-module-name', 'read_url_' + module,
               '-Xplugin=' + str(args.dependencies.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
               '-classpath', ':'.join([target_cp, *map(str, compiled_jars)]), '-d', str(output)]
    if compiled_jars:
        command.append('-Xfriend-paths=' + ','.join(map(str, compiled_jars)))
    command.extend(map(str, paths))
    try:
        completed = subprocess.run(command, capture_output=True, text=True, timeout=300)
    except subprocess.TimeoutExpired:
        completed = subprocess.CompletedProcess(command, 124, '', 'Compiler timed out in module ' + module + '\n')
    log = completed.stdout + completed.stderr
    compile_log.append(log)
    (out / ('compile-' + module + '.log')).write_text(log)
    receipt['compile_stages'].append({'module': module, 'command': command, 'exit': completed.returncode})
    if completed.returncode:
        print(log)
        break
    compiled_jars.append(output)
(out / 'compile.log').write_text(''.join(compile_log))
receipt['compile_exit'] = completed.returncode
if not completed.returncode:
    command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', ':'.join([*map(str, reversed(compiled_jars)), target_cp]),
               'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.agent.tool.' + name for name in
                                             ['ReadUrlCrawlerPolicyTest', 'ReadUrlRecoveryTest', 'ChartImageReaderTest', 'ReadUrlOriginTest', 'ReadUrlFailureReceiptTest', 'StructuredPageTextTest', 'ReadUrlPerformanceTest']],
               'dev.chungjungsoo.gptmobile.data.research.PageReadHealthTest']
    receipt['test_command'] = command
    completed = subprocess.run(command, capture_output=True, text=True, timeout=90)
    (out / 'test.log').write_text(completed.stdout + completed.stderr)
    receipt['test_exit'] = completed.returncode
    print(completed.stdout + completed.stderr)
changed = [path for path, expected in receipt['whole_files'].items() if digest((root / path).read_bytes()) != expected]
changed += [base + key.split('#')[0] for key, item in receipt['declaration_slices'].items() if digest((root / base / key.split('#')[0]).read_bytes()) != item['source_sha256']]
receipt['changed_during_execution'] = changed
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
if changed:
    raise SystemExit('Host sources changed during execution: ' + ', '.join(changed))
raise SystemExit(completed.returncode)
