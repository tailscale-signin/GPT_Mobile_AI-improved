#!/usr/bin/env python3
"""Run complete issue-management, issue-update, journal, store and cursor owners on the JVM.

The controlled HTTP callbacks exercise actual management orchestration and the
production mutation journal/store. Android transport, scheduler, permission UI,
Keystore, Room, and device integration are NOT_RUN. Ports are limited to unused
Android/transport/diagnostic boundaries; no mutation or persistence implementation
is replaced. JSON bounding and journal receipt projection use exact hash-bound
production declarations; unrelated evidence-book orchestration is excluded.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--mutation", choices=["issue-number-as-id", "skip-inventory-guard"])
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / "source"
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob("*.kt"):
        stale.unlink()
    pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit("Pinned dependency mismatch: " + jar.name)
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
    owners = [
        "github/GitHubIssueManagement", "github/GitHubIssueMutation", "github/GitHubExecutionJournal",
        "github/GitHubRepositoryStateStore", "github/GitHubRestPagination",
        "github/WeakIdentityObservations", "github/GitHubOrganizationDiscovery",
        "github/GitHubComparisonPage", "github/GitHubInventoryQuery",
        "github/GitHubPullRequestQuery", "github/GitHubPullFileInventory",
        "agent/tool/GitHubPaginationBoundary",
        "agent/ReplayUtf8", "agent/ReplayJsonBytes", "network/LocalPrivacyPolicyRejection"
    ]
    paths = [base + name + ".kt" for name in owners]
    paths += ["app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIssueManagementTest.kt"]
    paths += ["app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIssueMutationTest.kt"]
    paths += ["app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubIssueManagementPaginationTest.kt"]
    receipt = {
        "scope": __doc__,
        "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "source_state": "Whole-file and slice hashes identify the tested working tree.",
        "runner_sha256": digest(Path(__file__).read_bytes()),
        "whole_files": [], "declaration_slices": [], "ports": {},
        "dependencies": pins, "mutation": args.mutation, "commands": [], "test_cases": {}
    }
    callers = [base + "github/GitHubWorkspaceClient.kt",
               "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClientTest.kt"]
    receipt["integration_not_compiled"] = {path: digest((root / path).read_bytes()) for path in callers}
    for path in paths:
        raw = (root / path).read_bytes()
        body = raw.decode()
        if args.mutation == "issue-number-as-id" and path.endswith("/GitHubIssueManagement.kt"):
            needle = 'put("issue_id", args.positive("expected_blocking_issue_id"))'
            assert body.count(needle) == 1
            body = body.replace(needle, 'put("issue_id", args.positive("blocking_issue_number"))')
        if args.mutation == "skip-inventory-guard" and path.endswith("/GitHubIssueManagement.kt"):
            needle = 'inventory.complete && inventory.guard == args.text("expected_dependencies_sha256")'
            assert body.count(needle) == 1
            body = body.replace(needle, "true")
        (source / Path(path).name).write_text(body)
        receipt["whole_files"].append({"path": path, "source_sha256": digest(raw), "compiled_sha256": digest(body.encode())})
        if path.endswith("Test.kt"):
            receipt["test_cases"][Path(path).stem] = re.findall(r"@Test\s+fun ([A-Za-z0-9_]+)\(", body)

    def declaration(path, start, end):
        raw = (root / base / path).read_bytes()
        body = raw.decode()
        selected = body[body.index(start):body.index(end, body.index(start))]
        receipt["declaration_slices"].append({
            "path": base + path, "source_sha256": digest(raw),
            "start_marker": start, "end_marker": end, "declaration_sha256": digest(selected.encode())
        })
        return selected

    ports = {
        "Context.kt": "package android.content\nopen class Context { val noBackupFilesDir: java.io.File get() = error(\"Unused Android storage\") }\n",
        "Injection.kt": "package javax.inject\nannotation class Inject\nannotation class Singleton\n",
        "ApplicationContext.kt": "package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n",
        "SecretVault.kt": """package dev.chungjungsoo.gptmobile.data.security
class SecretVault {
    suspend fun read(key: String): ByteArray? = error("Unused Android Keystore boundary")
    suspend fun put(key: String, value: ByteArray): Unit = error("Unused Android Keystore boundary")
}
""",
        "AppLogRecorder.kt": """package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(tag: String, message: String) {} }
""",
        "HttpBoundaries.kt": """package dev.chungjungsoo.gptmobile.data.github
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonObject
internal class GitHubPolicyResponseObservation {
    fun forEndpoint(path: String, status: Int): JsonObject? = error("Unused HTTP policy evidence")
}
internal class GitHubBoundedResponse(val status: HttpStatusCode) {
    fun policyObservationFor(path: String, method: HttpMethod, expectedUrl: String): GitHubPolicyResponseObservation? = error("Unused HTTP policy evidence")
}
internal class GitHubRequestCircuit { class Open : IllegalStateException() }
internal class GitHubRequestScheduler {
    class AdmissionRejected : IllegalStateException()
    class Capacity : IllegalStateException()
}
""",
        "BoundedJson.kt": """package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
""" + declaration("agent/ToolRoundAdmission.kt", "internal fun boundedJsonBytes", "\n/** A provider protocol"),
        "UnverifiedServiceTransport.kt": "package dev.chungjungsoo.gptmobile.data.privacy\n" +
            declaration("privacy/PrivacyModeStore.kt", "internal class UnverifiedServiceTransport", "\n/** Categories"),
        "PrivateMetadataDenied.kt": "package dev.chungjungsoo.gptmobile.data.network\n" +
            declaration("network/PrivateExternalServiceGate.kt", "internal class PrivateMetadataDenied", "\n"),
        "GitHubEvidenceProjection.kt": declaration("github/GitHubEvidenceProjection.kt", "package ", "\n    fun receipt(") + "\n}\n",
        "GitHubOperationFamily.kt": "package dev.chungjungsoo.gptmobile.data.github\n" +
            declaration("github/GitHubOperationFamily.kt", "internal fun String.githubOperationFamily", "\ninternal fun String.isGateway"),
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt["ports"][name] = digest(body.encode())
    cp = ":".join(map(str, jars))
    command = [
        "java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "21",
        "-Xplugin=" + str(args.dependencies / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"),
        "-classpath", cp, "-d", str(out / "tests.jar"),
        *map(str, sorted(source.glob("*.kt")))
    ]
    receipt["commands"].append(command)
    compiled = subprocess.run(command, capture_output=True, text=True)
    logs = compiled.stdout + compiled.stderr
    (out / "compile.log").write_text(logs)
    receipt["compile_exit"] = compiled.returncode
    if compiled.returncode:
        (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(logs)
        return compiled.returncode
    command = [
        "java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp,
        "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagementTest",
        "dev.chungjungsoo.gptmobile.data.agent.tool.GitHubIssueManagementPaginationTest",
        "dev.chungjungsoo.gptmobile.data.github.GitHubIssueMutationTest"
    ]
    receipt["commands"].append(command)
    tested = subprocess.run(command, capture_output=True, text=True)
    logs = tested.stdout + tested.stderr
    (out / "junit.log").write_text(logs)
    success = re.search(r"OK \((\d+) tests\)", logs)
    failure = re.search(r"Tests run: (\d+),  Failures: (\d+)", logs)
    receipt.update(
        test_exit=tested.returncode,
        tests_run=int(success[1]) if success else int(failure[1]) if failure else None,
        failures=0 if success else int(failure[2]) if failure else None
    )
    expected = {
        "issue-number-as-id": ["dependencyAdditionUsesDatabaseIdAndFreshMembershipReadback"],
        "skip-inventory-guard": ["staleRepositoryIssueOrDependencyInventoryNeverDispatches", "exhaustedBudgetHasNoSetGuardAndCannotAuthorizeMutation"]
    }.get(args.mutation, [])
    detected = bool(args.mutation and tested.returncode and all(name + "(" in logs for name in expected))
    receipt.update(negative_control_expected_tests=expected, negative_control_detected=detected)
    for owner in receipt["whole_files"]:
        if digest((root / owner["path"]).read_bytes()) != owner["source_sha256"]:
            raise SystemExit("Source changed during execution: " + owner["path"])
    for path, expected_hash in receipt["integration_not_compiled"].items():
        if digest((root / path).read_bytes()) != expected_hash:
            raise SystemExit("Integration source changed during execution: " + path)
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(logs)
    return (0 if detected else 1) if args.mutation else tested.returncode


if __name__ == "__main__":
    raise SystemExit(main())
