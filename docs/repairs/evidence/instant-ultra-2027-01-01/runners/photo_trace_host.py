#!/usr/bin/env python3
"""Run exact photo lifecycle tests with real AppAssistedSearch and ToolTraceSession.

The search host supplies unrelated acquisition dependencies. Its trace stub is
replaced by the complete production ToolTraceSession declaration and helpers;
payload measurements, ToolEvent and photo DTO declarations are production code.
Only ToolEventRecorder is mocked at the persistence boundary in these four
tests. Android Room annotations and unrelated search/transport/resolver metadata
remain declared host ports. This does not qualify Room persistence, live media
transport, gateway progress, Android rendering, or whole-app compilation.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def replace_once(value, before, after):
    if value.count(before) != 1:
        raise SystemExit('Expected one host declaration: ' + before[:100])
    return value.replace(before, after)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, required=True)
    parser.add_argument('--seed', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--sources-only', action='store_true')
    parser.add_argument('--negative-control', action='store_true')
    args = parser.parse_args()
    root, seed, out = args.repo.resolve(), args.seed.resolve(), args.out.resolve()
    if out.exists() and any(out.iterdir()):
        raise SystemExit('Output must be new or empty')
    source = out / 'source'
    source.mkdir(parents=True)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/AppAssistedSearchAcquisitionTest.kt'
    seed_receipt = json.loads((seed / 'receipt.json').read_text())
    receipt = {'scope': __doc__, 'seed_receipt_sha256': digest((seed / 'receipt.json').read_bytes()),
               'seed_scope': seed_receipt['scope'], 'whole_files': dict(seed_receipt['whole_files']),
               'declaration_slices': dict(seed_receipt['declaration_slices']),
               'seed_ports': dict(seed_receipt['ports']), 'ports': {},
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'runner_sha256': digest(Path(__file__).read_bytes()), 'negative_control': args.negative_control}
    for file in (seed / 'source').glob('*.kt'):
        shutil.copyfile(file, source / file.name)
    (source / 'AcquisitionHostTest.kt').unlink()
    for path, expected in receipt['whole_files'].items():
        if digest((root / path).read_bytes()) != expected:
            raise SystemExit('Seed source changed: ' + path)

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, start, end):
        raw = (root / base / path).read_bytes()
        value = raw.decode()
        if value.count(start) != 1:
            raise SystemExit('Nonunique start marker: ' + start)
        first = value.index(start)
        body = value[first:value.index(end, first)]
        receipt['declaration_slices'][path + '#' + start] = {
            'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'start': start, 'end': end}
        return body

    def port(name, body):
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())

    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'
    trace = selected('repository/ChatRepositoryImpl.kt', 'internal class ToolTraceSession(', '\nprivate fun currentEpochSeconds(): Long')
    epoch = selected('repository/ChatRepositoryImpl.kt', 'private fun currentEpochSeconds(): Long', '\n')
    (source / 'TracePort.kt').write_text(header('repository') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress
''' + trace + '\n' + epoch + '\n')
    gateway = selected('dto/openai/response/ChatCompletionChunk.kt', '@Serializable\ndata class GatewayProgressUi(', '@Serializable\ndata class Choice(')
    (source / 'GatewayProgress.kt').write_text(header('dto.openai.response') + 'import kotlinx.serialization.SerialName\nimport kotlinx.serialization.Serializable\n' + gateway)
    for path in ('agent/ToolPayloadMetrics.kt', 'agent/ReplayUtf8.kt', 'agent/ReplayJsonBytes.kt', 'database/entity/ToolEvent.kt'):
        whole(base + path)
    agent_port = (source / 'AgentPorts.kt').read_text()
    port('AgentPorts.kt', replace_once(agent_port, 'class ToolPayloadMetrics(val timingSource: String? = null)\n', ''))
    tools = (source / 'ToolPorts.kt').read_text()
    temporary = selected('agent/tool/AgentToolResolver.kt', 'class TemporaryGitHubAccess internal constructor(', '\n')
    port('ToolPorts.kt', replace_once(tools, 'val turnSearch: SharedTurnSearch? = null)', 'val turnSearch: SharedTurnSearch? = null, val temporaryGitHub: TemporaryGitHubAccess? = null)') + '\n' + temporary + '\n')
    message = (source / 'MessagePort.kt').read_text()
    port('MessagePort.kt', replace_once(message, 'data class ToolEvent(val sequence: Int, val callId: String, val modelToolName: String)', 'class AgentRun'))
    call = selected('dto/ApiState.kt', '    data class ToolCall(', '\n')
    port('ApiStatePort.kt', header('dto') + '''
import dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics
sealed class ApiState {
    data class Notice(val message: String, val persistent: Boolean): ApiState()
''' + call + '''
    data class Error(val message: String, val errorCode: String? = null, val failureDetails: JsonObject? = null, val taskOutcome: String? = null): ApiState()
    class Done: ApiState()
}
''')
    port('RoomAnnotations.kt', '''package androidx.room
import kotlin.reflect.KClass
annotation class Entity(val tableName: String = "", val foreignKeys: Array<ForeignKey> = [], val indices: Array<Index> = [])
annotation class ColumnInfo(val name: String)
annotation class PrimaryKey
annotation class Index(val value: Array<String>, val unique: Boolean = false)
annotation class ForeignKey(val entity: KClass<*>, val parentColumns: Array<String>, val childColumns: Array<String>, val onDelete: Int) {
    companion object { const val CASCADE: Int = 5 }
}
''')
    port('ToolEventRecorderBoundary.kt', header('repository') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
class ToolEventRecorder {
    suspend fun startTool(runId: String, sequence: Int, callId: String, toolName: String, modelToolName: String, arguments: JsonObject,
        connectionUid: String? = null, connectionName: String? = null, startedAt: Long): ToolEvent = error("Unmocked persistence boundary")
    suspend fun finishTool(eventId: String, result: AgentToolResult, completedAt: Long, error: String? = null,
        observedCall: ProviderEvent.ToolCall? = null): ToolEvent? = error("Unmocked persistence boundary")
}
''')
    whole(test)
    methods = [
        'completedOptionalPhotoPublishesReadyAndOneRealTraceTerminal',
        'cancellationDuringPhotoStartClosesOneUnsentRealTrace',
        'cancellationDuringPhotoStartProgressClosesOneUnsentRealTrace',
        'cancellationDuringPhotoTerminalProgressCannotFinishTheRealTraceTwice',
    ]
    if args.negative_control:
        path = base + 'repository/AppAssistedSearch.kt'
        prior_ref = '1907edba4d402193218cefb5ad050ad922c89ecf'
        prior = subprocess.check_output(['git', 'show', prior_ref + ':' + path], cwd=root, text=True)
        start, end = '    suspend fun withEditorialPhotoResearch(', '\n    suspend fun prepare('
        old = prior[prior.index(start):prior.index(end, prior.index(start))]
        current = (source / 'AppAssistedSearch.kt').read_text()
        new = current[current.index(start):current.index(end, current.index(start))]
        (source / 'AppAssistedSearch.kt').write_text(replace_once(current, new, old))
        receipt['negative_control_slice'] = {'source_ref': prior_ref, 'source_file_sha256': digest(prior.encode()),
                                             'before_sha256': digest(old.encode()), 'after_sha256': digest(new.encode())}
        methods = ['cancellationDuringPhotoStartProgressClosesOneUnsentRealTrace']
    runner = '''import org.junit.runner.JUnitCore
import org.junit.runner.Request
import dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearchAcquisitionTest
fun main() {
    var count = 0
    var failures = 0
    for (method in METHODS) {
        val result = JUnitCore().run(Request.method(AppAssistedSearchAcquisitionTest::class.java, method))
        count += result.runCount
        failures += result.failureCount
        result.failures.forEach { println(it.trace) }
        println("$method: tests=${result.runCount}, failures=${result.failureCount}")
    }
    println("Executed $count original methods; failures=$failures")
    if (count != EXPECTED_COUNT || failures != 0) kotlin.system.exitProcess(1)
}
'''.replace('METHODS', 'listOf(' + ', '.join(json.dumps(x) for x in methods) + ')').replace('EXPECTED_COUNT', str(len(methods)))
    port('PhotoTraceHostRunner.kt', runner)
    receipt['test_methods'] = methods
    receipt['compiled_sources'] = {p.name: digest(p.read_bytes()) for p in sorted(source.glob('*.kt'))}

    pins = dict(seed_receipt['dependencies'])
    names = ['mockk-jvm-1.14.11.jar', 'mockk-core-jvm-1.14.11.jar', 'mockk-dsl-jvm-1.14.11.jar',
             'mockk-agent-jvm-1.14.11.jar', 'mockk-agent-api-jvm-1.14.11.jar', 'byte-buddy-1.18.2.jar',
             'byte-buddy-agent-1.18.2.jar', 'objenesis-3.4.jar', 'kotlin-reflect-2.4.10.jar']
    metadata_path = root / 'gradle/verification-metadata.xml'
    metadata = ET.fromstring(metadata_path.read_bytes())
    coordinates = {}
    for component in metadata.findall('.//{*}component'):
        for artifact in component.findall('{*}artifact'):
            sha = artifact.find('{*}sha256')
            if artifact.get('name') in names and sha is not None:
                pins[artifact.get('name')] = sha.get('value')
                coordinates[artifact.get('name')] = (component.get('group'), component.get('name'), component.get('version'))
    for name in names:
        file = args.dependencies / name
        if not file.exists():
            group, artifact, version = coordinates[name]
            url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/{artifact}/{version}/{name}"
            with urllib.request.urlopen(url, timeout=30) as response:
                raw = response.read()
            if digest(raw) != pins[name]:
                raise SystemExit('Repository-pinned dependency mismatch: ' + name)
            file.write_bytes(raw)
    for name, expected in pins.items():
        if digest((args.dependencies / name).read_bytes()) != expected:
            raise SystemExit('Dependency hash mismatch: ' + name)
    receipt['dependencies'] = pins
    receipt['verification_metadata_sha256'] = digest(metadata_path.read_bytes())
    def save(status):
        receipt['status'] = status
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    if args.sources_only:
        save('SOURCES_ONLY')
        return 0
    cp = ':'.join(str(args.dependencies / name) for name in pins)
    command = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '21',
               '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
               '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    save('COMPILING')
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=180)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode:
        save('COMPILE_FAILED')
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2',
               '-javaagent:' + str(args.dependencies / 'byte-buddy-agent-1.18.2.jar'),
               '-cp', str(out / 'tests.jar') + ':' + cp, 'PhotoTraceHostRunnerKt']
    receipt['test_command'] = command
    save('TESTING')
    tested = subprocess.run(command, capture_output=True, text=True, timeout=60)
    log = tested.stdout + tested.stderr
    (out / 'junit.log').write_text(log)
    receipt['test_exit'] = tested.returncode
    match = re.search(r'Executed (\d+) original methods; failures=(\d+)', log)
    if match:
        receipt['tests_run'], receipt['failures'] = map(int, match.groups())
    for path, expected in receipt['whole_files'].items():
        if digest((root / path).read_bytes()) != expected:
            raise SystemExit('Executed owner changed during run: ' + path)
    receipt['source_unchanged'] = True
    print(log)
    if args.negative_control:
        expected = tested.returncode == 1 and receipt.get('tests_run') == 1 and receipt.get('failures') == 1 and 'finishTool' in log and 'was not called' in log
        save('EXPECTED_REGRESSION_FAILURE' if expected else 'NEGATIVE_CONTROL_FAILED')
        return 0 if expected else 1
    save('PASSED' if tested.returncode == 0 else 'FAILED')
    return tested.returncode


if __name__ == '__main__':
    raise SystemExit(main())
