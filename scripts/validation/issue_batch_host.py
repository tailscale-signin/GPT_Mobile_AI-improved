#!/usr/bin/env python3
"""Execute incident batching and durable delivery owners with verified JVM dependencies.

Whole IssueReport, Batch, Outbox, Route, Context, Codes, SearchFailureReport and
report code contract execute. Search receipt tests use exact AgentToolResult and
ToolResultContent declarations; unused optional agent evidence is a closed port. The diagnostic capsule/extended diagnostic owner, Android Build,
Context and AtomicFile are explicit host ports. Submission executes its exact send,
readiness and receipt logic; unrelated diagnostic capability families are omitted
from this narrowly scoped compilation. No Compose, WorkManager, device lifecycle,
Android fsync/power-loss, OS export picker or live GitHub is qualified by this run.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--tools', type=Path, required=True)
p.add_argument('--output', type=Path, required=True)
a = p.parse_args()
root = Path(__file__).resolve().parents[2]
out = a.output.resolve()
src = out / 'source'
src.mkdir(parents=True, exist_ok=True)
for stale in src.glob('*.kt'): stale.unlink()
for stale in ['tests.jar', 'wire.json', 'wire.log', 'junit.log']: (out / stale).unlink(missing_ok=True)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/'
tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/'
receipt = {'scope': __doc__, 'production_sha256': {}, 'test_sha256': {}, 'ports': {}, 'slices': {}}
def sha(raw): return hashlib.sha256(raw).hexdigest()
def whole(path, kind):
    raw = (root / path).read_bytes()
    (src / Path(path).name).write_bytes(raw)
    receipt[kind][path] = sha(raw)
def port(name, text):
    (src / name).write_text(text)
    receipt['ports'][name] = sha(text.encode())
for name in ['IssueReport', 'IssueReportBatch', 'IssueReportOutbox', 'IssueReportRoute', 'IssueReportContext', 'IssueReportCodes', 'SearchFailureReport', 'RepositoryOperationReportContract', 'IssueReportGrouping', 'IssueReportGitHubSubmission']:
    whole(base + name + '.kt', 'production_sha256')
for name in ['IssueReportBatchTest', 'IssueReportBatchSubmissionTest', 'SearchFailureReportTest']:
    whole(tests + name + '.kt', 'test_sha256')
path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentContracts.kt'
raw = (root / path).read_text()
text = 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n' + raw[raw.index('data class AgentToolResult('):raw.index('enum class AgentRunStatus {')]
(src / 'SearchResultContracts.kt').write_text(text)
receipt['slices'][path] = {'source_sha256': sha(raw.encode()), 'compiled_sha256': sha(text.encode()), 'scope': 'Exact AgentToolResult, ToolResultContent and their value declarations; optional unused evidence types are closed constructor ports.'}
port('SearchAgentPorts.kt', '''package dev.chungjungsoo.gptmobile.data.agent
class ToolPayloadMetrics private constructor()
class ToolRepeatAdmissionEvidence private constructor()
class ToolInventoryPaginationEvidence private constructor()
class GitHubSearchValidationEvidence private constructor()
''')
port('SearchProvenancePort.kt', '''package dev.chungjungsoo.gptmobile.data.permissions
class PersonalDataProvenance private constructor()
''')
path = tests + 'IssueReportBatchDeliveryTest.kt'
raw = (root / path).read_text()
text = '\n'.join(line for line in raw.splitlines() if not line.startswith(('import android.app.', 'import org.junit.runner.RunWith', 'import org.robolectric.', '@RunWith', '@Config'))) + '\n'
(src / 'IssueReportBatchDeliveryTest.kt').write_text(text)
receipt['slices'][path] = {'source_sha256': sha(raw.encode()), 'compiled_sha256': sha(text.encode()), 'scope': 'Exact tests and assertions; Robolectric runner annotations/imports removed for explicit file-system port.'}
path = base + 'IssueReportSubmission.kt'
raw = (root / path).read_text()
text = raw.replace('import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptancePublicationEvidence\n', '').replace('import dev.chungjungsoo.gptmobile.data.network.RequestByteBudget\n', '')
start = text.index('        private val EXTENDED_READINESS_FEATURES = setOf(')
end = text.index('        private val REVIEW_CODES', start)
text = text[:start] + '        private val EXTENDED_READINESS_FEATURES = setOf(IssueReportBatch.FEATURE)\n' + text[end:]
start = text.index('        private fun requiredCodeFeatures(')
end = text.index('        fun configured(', start)
# Keep helpers between the capability function and configured (retryAfter etc.)
method_end = text.index('\n        fun retryAfter', start) if '\n        fun retryAfter' in text[start:end] else end
text = text[:start] + '        private fun requiredCodeFeatures(report: JsonObject, context: JsonObject?, diagnostics: IssueReportDiagnostics?): Set<String> = emptySet()\n\n' + text[method_end:]
(src / 'IssueReportSubmission.kt').write_text(text)
receipt['slices'][path] = {'source_sha256': sha(raw.encode()), 'compiled_sha256': sha(text.encode()), 'scope': 'Exact transport, batch negotiation, readiness, receipt and origin code. Other capability families are a named empty port; fixtures contain no such diagnostics.'}
port('AndroidBuild.kt', '''package android.os
object Build { const val MANUFACTURER = "Fixture"; const val MODEL = "Fixture"; object VERSION { const val RELEASE = "16"; const val SDK_INT = 36 } }
''')
port('BuildConfig.kt', '''package dev.chungjungsoo.gptmobile
object BuildConfig { const val VERSION_NAME = "1.0"; const val VERSION_CODE = 1; const val APP_COMMIT = "abcdef0" }
''')
port('Context.kt', '''package android.content
open class Context(val noBackupFilesDir: java.io.File = java.io.File(System.getProperty("java.io.tmpdir")))
''')
port('AtomicFile.kt', '''package android.util
import java.io.*
class AtomicFile(val baseFile: File) {
 fun openRead() = FileInputStream(baseFile)
 fun startWrite(): FileOutputStream { baseFile.parentFile.mkdirs(); return FileOutputStream(File(baseFile.path + ".new")) }
 fun finishWrite(output: FileOutputStream) { output.close(); check(File(baseFile.path + ".new").renameTo(baseFile)) }
 fun failWrite(output: FileOutputStream) { output.close(); File(baseFile.path + ".new").delete() }
 fun delete() { baseFile.delete(); File(baseFile.path + ".bak").delete() }
}
''')
path = base + 'IssueReportDiagnostics.kt'
raw = (root / path).read_text()
dedicated_features = '\n'.join(
    next(line for line in raw.splitlines() if line.strip().startswith('const val ' + name + ' = '))
    for name in ('VOICE_FOCUS_FIVE_ATTEMPTS_FEATURE', 'WEB_SEARCH_POLICY_FEATURE')
)
receipt['slices'][path] = {'source_sha256': sha(raw.encode()), 'compiled_sha256': sha(dedicated_features.encode()), 'scope': 'Exact voice focus and web search policy feature names used for separate readiness queries.'}
port('DiagnosticPorts.kt', '''package dev.chungjungsoo.gptmobile.data.diagnostics
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
@Serializable internal data class IssueReportDiagnostics(val schemaVersion: Int = 1, val values: Map<String, JsonElement> = emptyMap()) {
 fun validated(): IssueReportDiagnostics = this
 fun requiredServiceFeatures(): Set<String> = emptySet()
 fun requiredReporterVersion(): Int = 0
 companion object {
''' + dedicated_features + '''
  val modelPreparationReasonCodes: Set<String> = emptySet()
  fun fromJson(value: JsonElement?): IssueReportDiagnostics? { check(value == null || value == JsonNull) { "Extended diagnostics are outside this host scope" }; return null }
  fun fromFields(source: String, fields: Map<String, Any?>, occurredAtMillis: Long): IssueReportDiagnostics? { check("diagnostic_area" !in fields) { "Extended diagnostics are outside this host scope" }; return null }
 }
}
internal object IssueReportIncidentCapsule {
 enum class ExceptionCaptureSite { TEST }
 fun repeatHistoryAligned(values: Map<String, JsonElement>, call: JsonElement?): Boolean = error("Extended diagnostic capture outside host scope")
}
internal fun diagnosticMessageForStorage(value: String): String = error("Manual capture/redaction outside host scope")
''')
port('ContextPolicyPorts.kt', '''package dev.chungjungsoo.gptmobile.data.github
object GatewayInputRejectionDetails { val reasonCodes: Set<String> = emptySet(); val fieldNames: Set<String> = emptySet() }
fun String.githubOperationFamily(): String = this
''')
port('RecoveryCodes.kt', '''package dev.chungjungsoo.gptmobile.data.agent
object ProviderRecoveryFailure { val CODES: Set<String> = emptySet() }
''')
port('BatchWireFixture.kt', '''package dev.chungjungsoo.gptmobile.data.diagnostics
fun main(args: Array<String>) {
 val reports = List(12) { index -> IssueReport(java.util.UUID.randomUUID().toString(), "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "chat", errorCode = "NETWORK_TIMEOUT", context = IssueReportContext.fromFields("CODE_ONLY", mapOf("run_id" to "run-$index", "job_id" to "job-$index"), 1800000000000L + index)) }
 val snapshot = IssueReportBatch.snapshot(reports, 1800000000012)
 java.io.File(args.single()).writeText(snapshot.report.approvedPayload())
}
''')
metadata = root / 'gradle/verification-metadata.xml'
allowed = {}
for artifact in ET.parse(metadata).getroot().iter():
    if artifact.tag.split('}')[-1] == 'artifact':
        allowed.setdefault(artifact.attrib['name'], set()).update(node.attrib['value'] for node in artifact if node.tag.split('}')[-1] == 'sha256')
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'okhttp-jvm-5.5.0.jar', 'okio-jvm-3.18.2.jar']
jars = [a.tools.resolve() / name for name in names]
receipt['dependencies'] = {}
for jar in jars:
    digest = sha(jar.read_bytes())
    if digest not in allowed.get(jar.name, set()): raise SystemExit('Unverified dependency: ' + jar.name)
    receipt['dependencies'][jar.name] = digest
cp = ':'.join(map(str, jars))
command = ['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp, '-Xplugin=' + str(a.tools.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-d', str(out / 'tests.jar'), *map(str, src.glob('*.kt'))]
compiled = subprocess.run(command, text=True, capture_output=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
result = None
if not compiled.returncode:
    result = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.diagnostics.' + name for name in ['IssueReportBatchTest', 'IssueReportBatchDeliveryTest', 'IssueReportBatchSubmissionTest', 'SearchFailureReportTest']]], text=True, capture_output=True)
    (out / 'junit.log').write_text(result.stdout + result.stderr)
    if not result.returncode:
        fixture = subprocess.run(['java', '-cp', str(out / 'tests.jar') + ':' + cp, 'dev.chungjungsoo.gptmobile.data.diagnostics.BatchWireFixtureKt', str(out / 'wire.json')], text=True, capture_output=True)
        receipt['wire_fixture_exit'] = fixture.returncode
        (out / 'wire.log').write_text(fixture.stdout + fixture.stderr)
        if fixture.returncode: print(fixture.stdout + fixture.stderr)
receipt['compile_exit'] = compiled.returncode
receipt['test_exit'] = result.returncode if result else None
receipt['compile_command'] = command
receipt['source_mismatches'] = [path for category in ['production_sha256', 'test_sha256'] for path, digest in receipt[category].items() if sha((root / path).read_bytes()) != digest]
receipt['harness_sha256'] = sha(Path(__file__).read_bytes())
receipt['verification_metadata_sha256'] = sha(metadata.read_bytes())
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(compiled.stdout + compiled.stderr if compiled.returncode else (result.stdout + result.stderr))
sys.exit(compiled.returncode or (result.returncode if result else 1) or receipt.get('wire_fixture_exit', 0) or bool(receipt['source_mismatches']))
