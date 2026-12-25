#!/usr/bin/env python3
"""Run complete engineering API admission regressions with real HTTP and quota classes.

Compiles the complete GitHubEngineeringApi, session caches, scheduler, circuit,
rate-limit manager, retry policy, response cache, health paginator and test class.
OkHttp interceptors provide synthetic responses without network access. Android
privacy authorization, diagnostic registration, unused repository state/ref
storage, durable retry accounting and JSONObject are explicit host boundary
ports. This is not an Android integration or live GitHub validation.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--http-dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--baseline", action="store_true", help="Use HEAD engineering API/error hierarchy with current regressions and other dependencies.")
args = parser.parse_args()
repo = args.repo.resolve()
out = args.out.resolve()
src = out / "sources"
src.mkdir(parents=True, exist_ok=True)
for old in src.glob("*.kt"):
    old.unlink()
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
api = base + "agent/tool/GitHubEngineeringApi.kt"
baseline_paths = {api, base + "agent/tool/EngineeringRetryDeadline.kt", base + "github/GitHubReadRetry.kt"}
manifest = {"source_sha256": {}, "baseline_engineering_transport": args.baseline, "scope": __doc__}


def read(path):
    data = subprocess.check_output(["git", "show", "HEAD:" + path], cwd=repo) if args.baseline and path in baseline_paths else (repo / path).read_bytes()
    manifest["source_sha256"][path] = hashlib.sha256(data).hexdigest()
    return data.decode()


def copy(path):
    (src / Path(path).name).write_text(read(path))


for path in [
    "agent/tool/GitHubEngineeringApi.kt", "agent/tool/EngineeringRetryDeadline.kt",
    "github/GitHubApiOrigins.kt", "github/GitHubRequestScheduler.kt",
    "github/GitHubRequestCircuit.kt", "github/GitHubReadRetry.kt",
    "github/GitHubRateLimitManager.kt", "github/GitHubCooldownActive.kt",
    "github/GitHubResponseCache.kt", "github/GitHubSessionCaches.kt",
    "github/GitHubHealthPagination.kt", "github/GitHubFailurePolicy.kt",
    "network/NetworkFailureKind.kt", "network/ProviderRetryPolicy.kt"
]:
    copy(base + path)
copy("app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubEngineeringApiFailureTest.kt")
query_source = read(base + "github/GitHubPullRequestHealth.kt")
query_start = query_source.index("internal val gitHubPullRequestHealthQuery =")
query_end = query_source.index('""".trimIndent()', query_start) + len('""".trimIndent()')
query = query_source[query_start:query_end]
digest = next(line for line in read(base + "github/GitHubRepositoryStateStore.kt").splitlines() if "fun digest(value:" in line)
version = next(line for line in read(base + "github/GitHubWorkspaceClient.kt").splitlines() if "const val API_VERSION =" in line)
(src / "GitHubBoundary.kt").write_text('''package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class GitHubRepositoryStateStore {
    companion object {
''' + digest + '''
    }
}
internal object GitHubWorkspaceClient {
''' + version + '''
}
''' + query + '''
internal class GitHubRefAvailability { fun clear() {} }
internal object GitHubPersistedRanking { fun clear() {} }
internal class GitHubRequestRejected(val status: Int) : IllegalStateException()
internal object GitHubTransportRecovery { const val MAX_WAIT_MILLIS = 30_000L }
internal class GitHubDispatchAccounting : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<GitHubDispatchAccounting>
    fun bindRetryAllowance(value: GitHubRetryAllowance.OperationScope?) { check(value == null) }
    fun completeReadRetry(scope: GitHubReadRetry.Scope, recovered: Boolean) {}
}
internal class GitHubRetryAllowance {
    class OperationScope : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<OperationScope>
        fun observed(target: String, status: Int, claim: Int?) { error("No durable retry allowance in this host scope") }
        fun retainCooldown(wait: Long) { error("No durable retry allowance in this host scope") }
        fun defer(wait: Long) { error("No durable retry allowance in this host scope") }
    }
}
''')
(src / "DiagnosticsBoundary.kt").write_text('''package dev.chungjungsoo.gptmobile.data.diagnostics
internal interface IntelligenceMemoryOwner { fun releaseOptionalMemory(): Long }
internal object IntelligenceMemoryPressure { fun register(owner: IntelligenceMemoryOwner) {} }
''')
(src / "PrivacyBoundary.kt").write_text('''package dev.chungjungsoo.gptmobile.data.privacy
internal object PrivacyModeStore { fun requireUnprotectedTransport() {} }
''')
(src / "NetworkBoundary.kt").write_text('''package dev.chungjungsoo.gptmobile.data.network
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import okhttp3.Request
internal class CapturedRequestPrivacy {
    companion object { fun capture(context: CoroutineContext) = CapturedRequestPrivacy() }
}
internal class HostConversationPrivacy(val enabled: Boolean = false)
internal class HostHttpPrivacy {
    val conversation: HostConversationPrivacy? = null
    fun recheckAuthorization() {}
}
internal object ConversationPrivacyHttp { fun policy(request: Request) = HostHttpPrivacy() }
internal class HostPrivacyDenied : IOException()
internal fun Throwable.isLocalPrivacyPolicyRejection(): Boolean = generateSequence(this) { it.cause }.take(16).any { it is HostPrivacyDenied }
''')
(src / "JSONObjectBoundary.kt").write_text('''package org.json
import kotlinx.serialization.json.*

/** Host port for the API's three JSONObject operations; not Android JSON validation. */
class JSONObject {
    private val fields = linkedMapOf<String, JsonElement>()
    constructor()
    constructor(value: String) { fields.putAll(Json.parseToJsonElement(value).jsonObject) }
    fun put(name: String, value: Any?): JSONObject = apply {
        fields[name] = when (value) {
            null -> JsonNull
            is JsonElement -> value
            is JSONObject -> JsonObject(value.fields)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is String -> JsonPrimitive(value)
            else -> error("Unsupported host JSONObject value")
        }
    }
    fun getLong(name: String): Long = fields.getValue(name).jsonPrimitive.long
    override fun toString(): String = JsonObject(fields).toString()
    companion object { val NULL = JsonNull }
}
''')
names = [
    "kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10",
    "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-coroutines-test-jvm-1.11.0",
    "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0",
    "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"
]
jars = [args.dependencies.resolve() / (name + ".jar") for name in names]
http_names = [
    "okhttp-jvm-5.5.0", "okio-jvm-3.18.2", "ktor-http-jvm-3.6.0", "ktor-utils-jvm-3.6.0",
    "ktor-io-jvm-3.6.0", "kotlinx-io-core-jvm-0.9.1", "kotlinx-io-bytestring-jvm-0.9.1",
    "slf4j-api-2.0.19", "javax.inject-1"
]
jars += [args.http_dependencies.resolve() / (name + ".jar") for name in http_names]
cp = ":".join(map(str, jars))
command = ["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp, "-d", str(out / "tests.jar")] + list(map(str, sorted(src.glob("*.kt"))))
result = subprocess.run(command, text=True, capture_output=True)
(out / "compile.log").write_text(result.stdout + result.stderr)
manifest["compile_exit"] = result.returncode
print(result.stdout + result.stderr, flush=True)
if result.returncode == 0:
    result = subprocess.run(["java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp, "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApiFailureTest"], text=True, capture_output=True)
    (out / "junit.log").write_text(result.stdout + result.stderr)
    manifest["junit_exit"] = result.returncode
    print(result.stdout + result.stderr, flush=True)
manifest["source_revision"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
manifest["runner_sha256"] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
manifest["dependencies"] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in jars}
manifest["compiled_sources"] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in src.glob("*.kt")}
(out / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
raise SystemExit(result.returncode)
