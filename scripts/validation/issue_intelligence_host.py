#!/usr/bin/env python3
"""Execute whole issue-intelligence owners and the real inspection routes against test transports.

The real encrypted repository store also exercises inventory paging, restart,
refresh and concurrent observation updates. Includes the issue card projection,
report-signature parsing, search-frontier admission and repair evidence binding. This scope excludes Android networking,
Keystore integration, authorization and durable task acceptance.
Unused commit and branch-policy boundaries throw if invoked. Cursor hashing and URL
encoding, operation-family classification and JSON shape guards are copied verbatim
from the current production owners and hash-bound.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, action="append", required=True)
    args = parser.parse_args()
    root = args.repo.resolve()
    output = args.out.resolve()
    output.mkdir(parents=True, exist_ok=True)
    sources = output / "sources"
    sources.mkdir(exist_ok=True)
    base = root / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github"
    test = root / "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github"
    names = [
        "kotlin-compiler-embeddable-2.4.20.jar", "kotlin-stdlib-2.4.20.jar",
        "kotlin-reflect-1.6.10.jar", "kotlin-script-runtime-2.4.20.jar",
        "kotlinx-coroutines-core-jvm-1.11.0.jar", "kotlinx-serialization-core-jvm-1.11.0.jar",
        "kotlinx-serialization-json-jvm-1.11.0.jar", "annotations-23.0.0.jar",
        "junit-4.13.2.jar", "hamcrest-core-1.3.jar",
    ]
    jars = []
    for name in names:
        matches = [match for directory in args.dependencies for match in directory.rglob(name)]
        if not matches:
            raise SystemExit(f"Missing pinned dependency: {name}")
        jars.append(matches[0].resolve())
    cp = ":".join(map(str, jars))
    files = [base / f"{name}.kt" for name in ["GitHubInspection", "GitHubIssueRecord", "GitHubIssueTriage", "GitHubIssueIntelligence", "GitHubSearchQuery", "GitHubIssueInventory", "GitHubRepositoryStateStore", "GitHubSearchFrontier", "GitHubSearchArguments", "GitHubSearchOptions"]]
    files += [test / f"{name}.kt" for name in ["GitHubIssueRecordTest", "GitHubIssueTriageTest", "GitHubIssueIntelligenceTest", "GitHubIssueInventoryTest", "GitHubSearchFrontierTest"]]
    files += [base.parent / "agent" / f"{name}.kt" for name in ["ReplayUtf8", "ReplayJsonBytes"]]
    files += [
        base.parents[1] / "presentation/ui/setting/GitHubIssuePreview.kt",
        test.parents[1] / "presentation/ui/setting/GitHubIssuePreviewTest.kt",
    ]
    slices = []

    def declaration_slice(path, start, end, filename, imports=""):
        content = path.read_text()
        if content.count(start) != 1 or content.count(end) != 1:
            raise SystemExit(f"Ambiguous source declaration: {path.name}")
        first, last = content.index(start), content.index(end)
        if first >= last:
            raise SystemExit(f"Invalid source declaration bounds: {path.name}")
        code = content[first:last]
        slices.append((path, code))
        target = sources / filename
        target.write_text(content.splitlines()[0] + "\n" + imports + code)
        return target

    family_file = declaration_slice(
        base / "GitHubOperationFamily.kt",
        "internal fun String.githubOperationFamily()",
        "internal fun String.isGatewayRepositoryTool()",
        "OperationFamily.kt",
    )
    shape_file = declaration_slice(
        base.parent / "diagnostics/DiagnosticStoredValue.kt",
        "internal fun diagnosticJsonShapeFailure(value: String",
        "/** Never emit encoded archives",
        "DiagnosticJsonShape.kt",
        "import java.io.Reader\n",
    )

    def line(filename, marker):
        path = base / filename
        matches = [row for row in path.read_text().splitlines() if marker in row]
        if len(matches) != 1:
            raise SystemExit(f"Ambiguous source declaration: {filename} {marker}")
        slices.append((path, matches[0]))
        return matches[0]

    boundaries = """package dev.chungjungsoo.gptmobile.data.github
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.serialization.json.*
internal object GitHubWorkspaceClient {
""" + line("GitHubWorkspaceClient.kt", "fun segment(value:") + "\n}\n"
    boundaries += """internal class GitHubRequestRejected(val status: Int): Exception() {
    fun policyObservationFor(path: String): JsonObject? = error("Unused HTTP policy failure boundary")
}
internal object GitHubStatusPolicyEvidence {
    fun completeClassicProtection(protection: JsonObject): Boolean = error("Unused branch-policy boundary")
    fun completeRuleRows(value: JsonObject): Boolean = error("Unused branch-policy boundary")
}
internal object GitHubCommitDetail {
    fun present(value: JsonObject, page: Int, perPage: Int, includePatches: Boolean): JsonObject = error("Unused commit boundary")
}
"""
    port = sources / "InspectionBoundaries.kt"
    port.write_text(boundaries)
    storage_ports = {
        "Context.kt": 'package android.content\nopen class Context { val noBackupFilesDir: java.io.File get() = error("Unused Android storage") }\n',
        "Injection.kt": 'package javax.inject\nannotation class Inject\nannotation class Singleton\n',
        "ApplicationContext.kt": 'package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n',
        "SecretVault.kt": '''package dev.chungjungsoo.gptmobile.data.security
class SecretVault {
    suspend fun read(key: String): ByteArray? = error("Unused Android Keystore boundary")
    suspend fun put(key: String, value: ByteArray): Unit = error("Unused Android Keystore boundary")
}
''',
    }
    for name, content in storage_ports.items():
        (sources / name).write_text(content)
    contract = base / "GitHubApiContract.kt"
    failure = "internal class GitHubApiContractFailure" + contract.read_text().split("internal class GitHubApiContractFailure", 1)[1]
    slices.append((contract, failure))
    failure_file = sources / "ContractFailure.kt"
    failure_file.write_text("package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\n" + failure)
    compiled_files = files + [port, failure_file, family_file, shape_file] + [sources / name for name in storage_ports]
    digest = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
    receipt = {
        "scope": __doc__,
        "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "source_sha256": {str(path.relative_to(root)): digest(path) for path in files},
        "declaration_slices": [{"path": str(path.relative_to(root)), "source_sha256": digest(path), "declaration_sha256": hashlib.sha256(code.encode()).hexdigest()} for path, code in slices],
        "ports": {"InspectionBoundaries.kt": boundaries, **storage_ports},
        "dependencies": {path.name: digest(path) for path in jars},
    }
    compiled = subprocess.run([
        "java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp,
        "-d", str(output / "tests.jar"), *map(str, compiled_files),
    ], capture_output=True, text=True)
    (output / "compile.log").write_text(compiled.stdout + compiled.stderr)
    receipt["compile_exit"] = compiled.returncode
    tested = None
    if compiled.returncode == 0:
        tested = subprocess.run([
            "java", "-Xmx256m", "-cp", str(output / "tests.jar") + ":" + cp, "org.junit.runner.JUnitCore",
            "dev.chungjungsoo.gptmobile.data.github.GitHubIssueRecordTest",
            "dev.chungjungsoo.gptmobile.data.github.GitHubIssueTriageTest",
            "dev.chungjungsoo.gptmobile.data.github.GitHubIssueIntelligenceTest",
            "dev.chungjungsoo.gptmobile.data.github.GitHubIssueInventoryTest",
            "dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontierTest",
            "dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubIssuePreviewTest",
        ], capture_output=True, text=True)
    receipt["junit_exit"] = tested.returncode if tested else None
    logs = tested.stdout + tested.stderr if tested else compiled.stdout + compiled.stderr
    (output / "junit.log").write_text(logs)
    (output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(logs)
    return compiled.returncode or (tested.returncode if tested else 1)


if __name__ == "__main__":
    raise SystemExit(main())
