#!/usr/bin/env python3
"""Execute actual CI HTTP reader, raw-source cache, sanitizer, source-coordinate paginator and tests.

Ktor MockEngine supplies controlled transport responses. Actual scheduler, circuit,
retry, origin validation, UTF-8 slicing and log owners execute unchanged. Accounting,
Android privacy admission, artifact archives and full GitHubTool/verification orchestration
are explicitly outside this host receipt; full-app unit CI owns their integration test.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out, deps = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
    source = out / 'sources'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    receipt = {'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {},
               'runner_sha256': digest(Path(__file__).read_bytes()),
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'qualification': 'Host production-owner regressions; no Android/device/live-provider qualification.'}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def declaration(path, needle):
        raw = (root / path).read_bytes()
        selected = next(line for line in raw.decode().splitlines() if needle in line)
        receipt['declaration_slices'][path + ':' + needle] = {'source_sha256': digest(raw), 'compiled_sha256': digest(selected.encode()), 'declaration': needle}
        return selected

    def port(name, body, scope):
        (source / name).write_text(body)
        receipt['ports'][name] = {'sha256': digest(body.encode()), 'scope': scope}

    for item in ['github/GitHubCiLogReader', 'github/GitHubCiLogSanitizer', 'github/GitHubCiLogPage',
                 'github/GitHubCiSizeGate', 'github/GitHubResponseCache', 'github/GitHubPatchEvidence',
                 'github/GitHubApiOrigins', 'github/GitHubRequestScheduler', 'github/GitHubRequestCircuit',
                 'github/GitHubReadRetry', 'network/NetworkFailureKind', 'network/LocalPrivacyPolicyRejection']:
        whole(base + item + '.kt')
    classes = ['GitHubCiLogSanitizerTest', 'GitHubCiLogSourceTest', 'GitHubCiOriginTest', 'GitHubResponseCacheTest', 'GitHubRequestCircuitTest']
    for name in classes:
        whole(tests + name + '.kt')
    # These contiguous existing tests invoke the whole retry/circuit owners. Full
    # GitHubReadRetryTest also contains native GitHubTool/Workspace integration;
    # those remain in canonical app CI rather than being simulated here.
    retry_path = tests + 'GitHubReadRetryTest.kt'
    retry_raw = (root / retry_path).read_text()
    retry_body = retry_raw[retry_raw.index('    @Test fun typedLocalPolicyDenial'):retry_raw.index('    @Test fun wrappedTlsFailure')]
    retry_tests = 'package dev.chungjungsoo.gptmobile.data.github\nimport java.io.IOException\nimport kotlinx.coroutines.test.runTest\nimport org.junit.Test\nimport org.junit.Assert.*\nclass GitHubReadRetryHostPolicyTest {\n' + retry_body + '\n}\n'
    (source / 'GitHubReadRetryHostPolicyTest.kt').write_text(retry_tests)
    receipt['declaration_slices'][retry_path + ':six existing policy regressions'] = {'source_sha256': digest(retry_raw.encode()), 'compiled_sha256': digest(retry_tests.encode()), 'declaration': 'typedLocalPolicyDenial through aRepeatedOpenCircuit; bodies unchanged'}
    classes.append('GitHubReadRetryHostPolicyTest')
    recovery_path = base + 'github/GitHubTransportRecovery.kt'
    recovery_raw = (root / recovery_path).read_text()
    wait_policy = recovery_raw[recovery_raw.index('    fun waitBlocker('):recovery_raw.index('    fun provenNoMutation(')]
    receipt['declaration_slices'][recovery_path + ':waitBlocker'] = {'source_sha256': digest(recovery_raw.encode()), 'compiled_sha256': digest(wait_policy.encode()), 'declaration': 'Complete waitBlocker declaration'}
    raw_digest = declaration(base + 'github/GitHubRepositoryStateStore.kt', 'fun digest(value: String)')
    version = declaration(base + 'github/GitHubWorkspaceClient.kt', 'const val API_VERSION =')
    utf8 = declaration(base + 'github/GitHubRepositorySession.kt', 'internal fun utf8Prefix(')
    entry = declaration(base + 'github/GitHubCiTestEvidence.kt', 'const val ENTRY =')
    wait = declaration(base + 'github/GitHubTransportRecovery.kt', 'const val MAX_WAIT_MILLIS =')
    port('GitHubBoundaries.kt', '''package dev.chungjungsoo.gptmobile.data.github
import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.*
internal object GitHubRepositoryStateStore {
''' + raw_digest + '''
}
internal object GitHubWorkspaceClient {
''' + version + '''
}
internal object GitHubRepositorySession {
''' + utf8 + '''
}
internal object GitHubCiTestEvidence {
''' + entry + '''
}
internal object GitHubTransportRecovery {
''' + wait + '\n' + wait_policy + '''
}
internal object GitHubPhoneBenchmarkApi {
    fun archive(bytes: ByteArray, digest: String): String = error("Benchmark archives are outside this log fixture")
}
internal object GitHubReleaseEvidence {
    fun archive(bytes: ByteArray, entry: String, digest: String): String = error("Release archives are outside this log fixture")
}
internal class GitHubRequestRejected(val status: Int, message: String = ""): IllegalStateException(message)
internal object GitHubInventoryQuery {
    fun commitSha(value: JsonElement?): JsonPrimitive? = error("Inventory observation outside log paging fixture")
}
internal object GitHubStatusEvidence {
    fun selected(receipts: Map<String, JsonObject>, review: JsonObject?): Map<String, JsonObject> = error("Full evidence book outside log paging fixture")
    fun data(row: JsonObject): JsonObject? = error("Full evidence book outside log paging fixture")
}
internal fun String.githubOperationFamily(): String = error("Full evidence book outside log paging fixture")
internal class GitHubRetryAllowance {
    class OperationScope: AbstractCoroutineContextElement(Key) {
        companion object Key: CoroutineContext.Key<OperationScope>
        fun observed(target: String, status: Int, claim: Int?): Unit = error("Durable retry ledger outside fixture")
        fun retainCooldown(millis: Long): Unit = error("Durable retry ledger outside fixture")
        fun defer(millis: Long): Unit = error("Durable retry ledger outside fixture")
    }
}
internal class GitHubDispatchAccounting: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<GitHubDispatchAccounting> {
        suspend fun started(mutation: Boolean, path: String?, retryTarget: String?): String? {
            check(currentCoroutineContext()[Key] == null)
            check(currentCoroutineContext()[GitHubRetryAllowance.OperationScope] == null)
            return null
        }
        suspend fun responded(mutation: Boolean, status: Int, requestId: String?, serverRequestId: String?) {
            check(currentCoroutineContext()[Key] == null)
        }
        suspend fun cached(storedAt: Long, immutable: Boolean) { check(currentCoroutineContext()[Key] == null) }
    }
    val forceLiveReads: Boolean get() = error("No accounting scope installed")
    fun bindRetryAllowance(scope: GitHubRetryAllowance.OperationScope?): Unit = error("No accounting scope installed")
    fun completeReadRetry(scope: GitHubReadRetry.Scope, recovered: Boolean): Unit = error("No accounting scope installed")
}
''', 'Exact production digest/API/entry/UTF-8 delegate/wait declarations. Accounting and durable retry scopes are absent and fail closed if installed. Artifact archives cannot execute.')
    port('NetworkPrivacyBoundary.kt', '''package dev.chungjungsoo.gptmobile.data.network
internal class PrivateMetadataDenied: java.io.IOException()
''', 'Exception type only; no private transport admission is simulated.')
    port('ConversationPrivacyBoundary.kt', '''package dev.chungjungsoo.gptmobile.data.privacy
internal class UnverifiedServiceTransport: IllegalStateException()
''', 'Exception type only; production read authorization callback is exercised independently.')
    metadata = ET.fromstring((root / 'gradle/verification-metadata.xml').read_bytes())
    for node in metadata.iter():
        node.tag = node.tag.split('}')[-1]
    pins = {}
    for artifact in metadata.findall('.//artifact'):
        pins.setdefault(artifact.attrib['name'], set()).update(row.attrib['value'] for row in artifact.findall('sha256'))
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-2.4.10.jar',
             'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
             'kotlinx-io-core-jvm-0.9.1.jar', 'kotlinx-io-bytestring-jvm-0.9.1.jar', 'slf4j-api-2.0.19.jar']
    jars = [deps / name for name in names] + sorted(deps.glob('ktor-*-3.6.0.jar'))
    for jar in jars:
        if digest(jar.read_bytes()) not in pins.get(jar.name, set()):
            raise SystemExit('Repository-pinned dependency mismatch: ' + jar.name)
    receipt['dependencies'] = {jar.name: digest(jar.read_bytes()) for jar in jars}
    cp = ':'.join(map(str, jars))
    command = ['java', '-XX:-UsePerfData', '-Xmx640m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, text=True, capture_output=True, timeout=180)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = code = compiled.returncode
    if code == 0:
        command = ['java', '-XX:-UsePerfData', '-ea', '-Xmx384m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp,
                   'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.github.' + name for name in classes]]
        receipt['test_command'] = command
        tested = subprocess.run(command, text=True, capture_output=True, timeout=120)
        log = tested.stdout + tested.stderr
        (out / 'junit.log').write_text(log)
        receipt['test_exit'] = code = tested.returncode
        match = re.search(r'OK \((\d+) tests\)', log)
        receipt['tests_run'] = int(match[1]) if match else None
        print(log)
    else:
        print(compiled.stdout + compiled.stderr)
    receipt['inputs_unchanged'] = all(digest((root / path).read_bytes()) == expected for path, expected in receipt['whole_files'].items())
    for path, entry in receipt['declaration_slices'].items():
        if digest((root / path.split(':', 1)[0]).read_bytes()) != entry['source_sha256']:
            receipt['inputs_unchanged'] = False
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code if receipt['inputs_unchanged'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
