#!/usr/bin/env python3
"""Exercise the whole checklist scheduler with native validators and graph candidates.

Uses hash-bound native schema/authorization declarations from the read-planner
host preparation. The scheduler, transport recovery, receipt ledger and incident
projection compile whole. Fixtures provide already planned graph calls; upstream
graph checkpoint admission, Android dispatch, pagination and fixture cleanup are
not exercised. Guarded ports reject paging/cleanup evidence outside this scope.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--baseline-revision", help="Compile only the scheduler owner from this immutable SHA against the current regression tests")
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
output = args.out.resolve()
output.mkdir(parents=True, exist_ok=True)
source = output / "sources"
source.mkdir(exist_ok=True)
for old in source.glob("*.kt"):
    old.unlink()
if args.baseline_revision and not re.fullmatch(r"[a-f0-9]{40}", args.baseline_revision):
    parser.error("--baseline-revision requires an immutable 40-character SHA")
generated = output / "native-declarations"
subprocess.run([
    sys.executable, str(root / "scripts/validation/github_self_test_dependencies_host.py"),
    "--repo", str(root), "--dependencies", str(args.dependencies.resolve()),
    "--out", str(generated), "--sources-only"
], check=True)
for path in (generated / "sources").glob("*.kt"):
    if not path.name.endswith(("Test.kt", "Runner.kt")):
        shutil.copyfile(path, source / path.name)


def digest(value):
    return hashlib.sha256(value).hexdigest()


base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/"
owners = [base + name + ".kt" for name in (
    "GitHubChecklistSchedule", "GitHubTransportRecovery", "GitHubReceiptLedger",
    "GitHubConformanceAdmissionDiagnostics", "GitHubEvidencePhase"
)] + ["app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/" + name + ".kt" for name in (
    "GitHubChecklistGraphScheduleTest", "GitHubChecklistScheduleTest"
)]
manifest = {
    "scope": __doc__,
    "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
    "baseline_scheduler_revision": args.baseline_revision,
    "whole_files": {},
    "declaration_slices": {},
    "native_source_generation": json.loads((generated / "receipt.json").read_text()),
    "not_run": ["Graph planner checkpoint gate", "Android dispatch", "Pagination", "Fixture cleanup", "Full Android build"]
}
for path in owners:
    value = subprocess.check_output(["git", "show", args.baseline_revision + ":" + path], cwd=root) if args.baseline_revision and path == base + "GitHubChecklistSchedule.kt" else (root / path).read_bytes()
    (source / Path(path).name).write_bytes(value)
    manifest["whole_files"][path] = digest(value)

catalog_path = base + "GitHubAuthorizedCatalog.kt"
catalog = (root / catalog_path).read_text()
constant = next(line for line in catalog.splitlines() if "const val TOOL =" in line)
catalog_slice = "package dev.chungjungsoo.gptmobile.data.github\ninternal object GitHubAuthorizedCatalog {\n" + constant + "\n}\n"
(source / "GitHubAuthorizedCatalog.kt").write_text(catalog_slice)
manifest["declaration_slices"][catalog_path] = {"source_sha256": digest(catalog.encode()), "compiled_sha256": digest(catalog_slice.encode())}

checklist = source / "GitHubTestChecklist.kt"
retained = checklist.read_text()
ports = """
fun pendingPages(receipts: Map<String, JsonObject>): List<JsonObject> {
    check(receipts.values.none { it.toString().contains("continuation_call") || it.toString().contains("pagination_progress") }) { "Pagination is outside this graph scheduling scope" }
    return emptyList()
}
fun issuedPages(receipt: JsonObject): List<JsonObject> {
    check(!receipt.toString().contains("continuation_call") && !receipt.toString().contains("pagination_progress")) { "Pagination is outside this graph scheduling scope" }
    return emptyList()
}
"""
checklist.write_text(retained[:retained.rfind("}")] + ports + "}\n")
budget_port = """package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.JsonObject
internal object GitHubChecklistBudget {
    fun cleanupReserve(receipts: Map<String, JsonObject>): Int {
        check(receipts.values.none { it.toString().contains("fixture_plan") }) { "Fixture cleanup is outside this graph scheduling scope" }
        return 0
    }
}
"""
(source / "GitHubChecklistBudget.kt").write_text(budget_port)
manifest["boundary_ports"] = {
    "GitHubTestChecklist.kt": {"sha256": digest(checklist.read_bytes()), "scope": "Exact retained transport requirement declarations plus guarded no-pagination port"},
    "GitHubChecklistBudget.kt": {"sha256": digest(budget_port.encode()), "scope": "Guarded no-fixture cleanup reserve port"}
}
log_port = """package dev.chungjungsoo.gptmobile.data.diagnostics
internal object AppLogRecorder {
    fun record(tag: String, message: String) {
        check(tag == "GitHubEvidencePhase" && message.contains("github.evidence-phase.v1"))
    }
}
"""
(source / "AppLogRecorder.kt").write_text(log_port)
manifest["boundary_ports"]["AppLogRecorder.kt"] = {"sha256": digest(log_port.encode()), "scope": "Validates phase schema/tag; Android diagnostic persistence is not exercised"}
existing_cases = [
    "anotherSelectorCanReacquireAnEvictedActionOnlyAfterAnObservedRead",
    "completedDifferentReadCanReopenAPreviouslyDisplacedPullRequestAction",
    "successfulSingleNameDiscoveryDoesNotRepeatWithAnActionUnlessTheReceiptExplainsAnExclusion"
]
runner = """import org.junit.runner.JUnitCore
import org.junit.runner.Request
import dev.chungjungsoo.gptmobile.data.github.GitHubChecklistGraphScheduleTest
import dev.chungjungsoo.gptmobile.data.github.GitHubChecklistScheduleTest
fun main() {
    val requests = listOf(Request.aClass(GitHubChecklistGraphScheduleTest::class.java)) +
        METHODS.map { Request.method(GitHubChecklistScheduleTest::class.java, it) }
    var executed = 0
    var failures = 0
    for (request in requests) {
        val result = JUnitCore().run(request)
        executed += result.runCount
        failures += result.failureCount
        result.failures.forEach { println(it.trace) }
    }
    println("Executed $executed cases; failures=$failures")
    if (executed != 10 || failures != 0) kotlin.system.exitProcess(1)
}
""".replace("METHODS", "listOf(" + ",".join(json.dumps(name) for name in existing_cases) + ")")
(source / "GraphScheduleHostRunner.kt").write_text(runner)
manifest["test_scope"] = {"new_graph_cases": "All methods of GitHubChecklistGraphScheduleTest", "existing_read_regressions": existing_cases}

pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies.resolve() / (name + ".jar") for name in names]
for jar in jars:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit("Dependency hash mismatch: " + jar.name)
manifest["dependencies"] = {jar.name: pins[jar.name] for jar in jars}
manifest["compiled_sources"] = {path.name: digest(path.read_bytes()) for path in sorted(source.glob("*.kt"))}
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
classpath = ":".join(map(str, jars))
compiled = subprocess.run([
    "java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
    "-jvm-target", "17", "-classpath", classpath, "-d", str(output / "tests.jar"), *map(str, sorted(source.glob("*.kt")))
], capture_output=True, text=True, timeout=120)
(output / "compile.log").write_text(compiled.stdout + compiled.stderr)
manifest["compile_exit"] = compiled.returncode
if compiled.returncode == 0:
    tested = subprocess.run([
        "java", "-Xmx256m", "-cp", str(output / "tests.jar") + ":" + classpath,
        "GraphScheduleHostRunnerKt"
    ], capture_output=True, text=True, timeout=60)
    (output / "junit.log").write_text(tested.stdout + tested.stderr)
    manifest["test_exit"] = tested.returncode
    print(tested.stdout + tested.stderr)
else:
    print(compiled.stdout + compiled.stderr)
(output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
raise SystemExit(compiled.returncode or manifest.get("test_exit", 1))
