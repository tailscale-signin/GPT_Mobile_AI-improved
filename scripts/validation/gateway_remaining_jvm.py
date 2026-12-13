"""Execute the remaining portable Gateway ledger cases on JDK 21.

Compile the production owners and original JUnit methods. Small data holders
replace Android tool DTOs and Ktor method names. The graph and schema logic,
pagination, diagnostic handling and wire serialization are real. The full
Android transport, database, UI and device are outside this scope.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
RUNNER = Path(__file__).resolve().relative_to(ROOT).as_posix()
LAUNCHER = 'scripts/validation/GatewayLedgerCases.java'
BASE = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
KEYS = """android-graph-page-identity android-graph-page-chain review-thread-comments
review-thread-bindings review-thread-shape two-equation-projection finite-statement-verification
worker-constrained-schedule mobile-locked-dependency-log-location bounded-protected-json-window
gateway-wire-client-parity gateway-wire-live-cursor gateway-wire-invalid-reset
enrollment-exact-actions enrollment-repository enrollment-mixed-authority""".split()
PINS = {
  "kotlin-compiler-embeddable-2.4.20.jar": "cf97161430683fb9af96dc6a7017ffae1fe8737b80d12eee11f2fe3e76f8ded8",
  "kotlin-stdlib-2.4.20.jar": "2226de463d309d4a5500a481320b3dea515a6981dcae1def531fbc158884e25f",
  "kotlin-reflect-1.6.10.jar": "3277ac102ae17aad10a55abec75ff5696c8d109790396434b496e75087854203",
  "kotlin-script-runtime-2.4.20.jar": "fc5a19df78be445d84e8352e0d01098a6a8181324aa50c6f7bf850338e81e1b4",
  "kotlinx-coroutines-core-jvm-1.11.0.jar": "d1d75aa01dffbb4d1c520e67e4c4e7f5f6174718e7cb4632412503f2f0e604fa",
  "kotlinx-serialization-core-jvm-1.11.0.jar": "f4a801c647d4351327cd9e1ac4113e2be9ea37a64ab0abae269c25a52e28f35d",
  "kotlinx-serialization-json-jvm-1.11.0.jar": "563a25b4eb5c9128ae9c2479f3d1a5c44dcd176112b91cf03682e906eba5c935",
  "annotations-23.0.0.jar": "7b0f19724082cbfcbc66e5abea2b9bc92cf08a1ea11e191933ed43801eb3cd05",
  "junit-4.13.2.jar": "8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3",
  "hamcrest-core-1.3.jar": "66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9",
  "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar": "2221ec78c4f8d7367df9a9bd4310c916c5ef70150fb49eeacf238f074f368b52"
}


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def revision():
    return subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()


def run(dependencies, output):
    jars = [dependencies / name for name in PINS]
    for jar in jars:
        if sha(jar.read_bytes()) != PINS[jar.name]:
            raise ValueError('Unexpected dependency ' + jar.name)
    cp = os.pathsep.join(map(str, jars))
    head = revision()
    document = json.loads((ROOT / 'docs/architecture/gateway-20-intelligence-10.json').read_bytes())
    records = [document['host_evidence'][key] for key in KEYS]
    bound = {path for row in records for path in row['sha256']} - {RUNNER}
    paths = {path for path in bound if path.endswith('.kt') and not path.endswith('/GatewayAPIImpl.kt')}
    paths.update(BASE + name + '.kt' for name in (
        'agent/ReplayJsonBytes', 'agent/ReplayUtf8', 'github/GitHubOperationFamily', 'github/GitHubApiContract'))
    hashes = {}
    slices = {}

    def read(path):
        raw = (ROOT / path).read_bytes()
        if hashes.setdefault(path, sha(raw)) != sha(raw):
            raise ValueError('Inputs changed during compilation')
        return raw.decode()

    def section(name, start, end=None):
        path = BASE + name + '.kt'
        text = read(path)
        begin = text.index(start)
        piece = text[begin:text.index(end, begin) if end else None]
        slices.setdefault(path, []).append(dict(start=start, end=end, digest=sha(piece.encode())))
        return piece

    def line(name, start):
        return section(name, start, '\n') + '\n'

    for path in sorted(bound | paths | {RUNNER, LAUNCHER}):
        read(path)
    ports = {
        'HttpMethod.kt': 'package io.ktor.http\nenum class HttpMethod { Get, Put, Patch, Post, Delete }\n',
        'Tools.kt': """package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.*
data class AgentToolDefinition(val name: String, val description: String, val inputSchema: JsonObject, val modelVisible: Boolean = true)
data class AgentToolResult(val callId: String, val content: ToolResultContent, val isError: Boolean)
sealed interface ToolResultContent { data class Json(val value: JsonElement): ToolResultContent }
interface AgentTool {
    val definition: AgentToolDefinition
    suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult
}
object ProviderEvent { data class ToolCall(val callId: String, val name: String, val arguments: JsonObject) }
internal object ToolArgumentValidator {
""" + line('agent/ToolArgumentValidator', '    fun errors(arguments:') +
        section('agent/ToolArgumentValidator', '    private fun validate(value:'),
        'Names.kt': 'package dev.chungjungsoo.gptmobile.data.database.entity\nobject BuiltInAgentTool {\n' +
            line('database/entity/AgentToolBinding', '    const val CALCULATE_EXPRESSION =') + '}\n',
        'Graph.kt': """package dev.chungjungsoo.gptmobile.data.github
import java.util.Locale
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import kotlinx.serialization.json.*
enum class GitHubCriterionBlocker { REPOSITORY_INPUT_REQUIRED, GRAPH_INDEX_REQUIRED, GRAPH_INDEX_UNCONFIRMED, CONTINUATION_REQUIRED, GRAPH_INPUT_REQUIRED }
object GitHubWorkspaceClient { fun segment(s: String): String = error("No REST transport") }
object GitHubEvidenceBook {
""" + line('github/GitHubEvidenceBook', '        fun digest(value: String)') + '}\n' +
        section('github/GitHubPrReadStage', 'internal class GitHubPrReadFailure') +
        section('github/GatewayGraphResponse', 'internal object GatewayGraphSharing', '    fun key(') + '}\n' +
        'object RepositorySourcePriority {\n' +
        line('github/RepositorySourcePriority', '    const val BOUNDED_SAMPLE =') +
        line('github/RepositorySourcePriority', '    const val SAMPLE_FILES =') + '}\n' +
        line('github/GatewayAgentWorkspace', 'internal fun String.isWorkspacePath()') +
        section('github/GitHubInventoryQuery', 'internal object GitHubInventoryQuery', '    /** These endpoints') + '}\n' +
        section('github/GitHubInventoryObservation', 'internal object GitHubInventoryObservation', '    fun capture(') +
        section('github/GitHubInventoryObservation', '    fun planningRoot(', '    /** A search selector') + '}\n' +
        'object GitHubCiLogReader {\n' + line('github/GitHubCiLogReader', '    data class Log(') + '}\n' +
        'internal object GitHubRepositorySession {\n' + line('github/GitHubRepositorySession', '        internal fun utf8Prefix(') + '}\n' +
        'internal object GitHubPatchEvidence {\n' + section('github/GitHubPatchEvidence', '    fun utf8Prefix(') +
        section('github/GitHubCiSizeGate', 'internal object GitHubCiSizeGate', '    fun observation(') + line('github/GitHubCiSizeGate', '    private fun JsonObject.text(') + '}\n'
    }
    # This class also contains Android HTTP transport tests. Extract the one
    # exact portable method and its original argument parser only.
    ci = next(path for path in paths if path.endswith('/GitHubCiLogPageTest.kt'))
    paths.remove(ci)
    test = read(ci)
    ports['GitHubCiLogPageTest.kt'] = """package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class GitHubCiLogPageTest {
""" + test[test.index('    @Test fun lockedDependency'):test.index('\n    }', test.index('    @Test fun lockedDependency')) + 6] + '\n' + next(
        s for s in test.splitlines() if s.startswith('    private fun args(')) + '\n}\n'

    test_slices = [ci]
    for name, marker in [('GitHubSelfTestGraphTest.kt', '    private fun missing()'),
                         ('DiagnosticRecordChunksTest.kt', '    @Test fun streamedRows')]:
        path = next(path for path in paths if path.endswith('/' + name))
        paths.remove(path)
        test_slices.append(path)
        ports[name] = read(path)[:read(path).index(marker)] + '}\n'

    cases = [(read(row['test']).splitlines()[0].split()[1] + '.' + Path(row['test']).stem,
              row['case']) for row in records]
    with tempfile.TemporaryDirectory() as directory:
        build = Path(directory)
        for name, text in ports.items():
            (build / name).write_text(text)
        subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-cp', cp, '-d', build, LAUNCHER], check=True, cwd=ROOT)
        plugin = next(j for j in jars if j.name.startswith('kotlin-serialization-compiler-plugin'))
        subprocess.run(['java', '-XX:-UsePerfData', '-Xmx800m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(plugin),
                        '-classpath', cp, '-d', build, *sorted(paths), *sorted(build.glob('*.kt'))],
                       check=True, timeout=240, cwd=ROOT)
        results = subprocess.check_output(['java', '-XX:-UsePerfData', '-Xmx700m', '-cp', os.pathsep.join(
            [directory, 'app/src/test/resources', cp]), 'GatewayLedgerCases', *[s for pair in cases for s in pair]],
            text=True, cwd=ROOT, timeout=180)
    if (results.splitlines() != ['PASS ' + cls + '.' + method for cls, method in cases]
            or revision() != head or any(sha((ROOT / p).read_bytes()) != v for p, v in hashes.items())):
        raise ValueError('Missing case or changed inputs')
    receipt = dict(schema='gateway20.portable-ledger-jvm.v1', source_revision=head, source_hashes=hashes,
                   source_state='Starting commit and exact working source hashes', scope=__doc__,
                   environment=platform.system(), dependencies=PINS, compiled=sorted(paths | {LAUNCHER}),
                   declaration_slices_used=slices, test_method_slices=test_slices, resource='app/src/test/resources/gateway-progress-v2.json',
                   inspected_only=sorted(bound - paths - set(test_slices) - {'app/src/test/resources/gateway-progress-v2.json'}),
                   ports={k: sha(v.encode()) for k, v in ports.items()}, cases=dict(zip(KEYS, results.splitlines())),
                   outcome='PASSED')
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open('x') as stream:
        stream.write(json.dumps(receipt, indent=2) + '\n')
    print(results, end='')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    run(args.dependencies.resolve(), args.output.resolve())
