"""Run focused tool-protocol fixtures using the existing source-bound fixture host."""

from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import sys


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, required=True)
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--negative", action="store_true")
args = parser.parse_args()
repo, tools, output = args.repo.resolve(), args.tools.resolve(), args.output.resolve()
output.mkdir(parents=True, exist_ok=True)
base = repo / "docs/repairs/evidence/benchmark-intelligence-35-2026-12-05/fixture-runner/build.py"
code = base.read_text()


def replace_once(old, new):
    global code
    if code.count(old) != 1:
        raise RuntimeError("The inherited fixture host changed; review its source selection before adapting it.")
    code = code.replace(old, new)


replace_once(
    "files += [source('localruntime/LocalMemoryBudget.kt')]",
    "files += [source('localruntime/LocalMemoryBudget.kt'),source('context/ExecutionRequestDetails.kt')]",
)
start = code.index("tests=[TEST/")
end = code.index("\nfor p in tests:", start)
code = code[:start] + "tests=[TEST/'benchmark'/'BenchmarkToolProtocolObservationTest.kt', TEST/'benchmark'/'BenchmarkAdapterSettingsTest.kt']" + code[end:]
replace_once("files += [SOURCE/'HostJUnit.kt']", "files += [HERE/'FocusedJUnit.kt']")
replace_once("if not p.name.startswith('ktlint')", "if not p.name.startswith(('ktlint', 'kotlin-build-tools-api', 'kotlin-daemon'))")
replace_once("'-Xmx1g'", "'-Xmx768m'")
replace_once("'-Xmx512m'", "'-Xmx256m'")
replace_once("'HostJUnitKt'", "'FocusedJUnitKt'")
driver = output / "FocusedJUnit.kt"
driver.write_text(
    """import org.junit.runner.JUnitCore
fun main() {
    val result = JUnitCore().run(
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkToolProtocolObservationTest::class.java,
        dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkAdapterSettingsTest::class.java
    )
    result.failures.forEach { println(it.trace) }
    println("JUnit: ${result.runCount} tests, ${result.failureCount} failures")
    check(result.wasSuccessful())
}
"""
)
sys.path.insert(0, str(base.parent))
sys.argv = [str(base), "--repo", str(repo), "--tools", str(tools), "--output", str(output)]
status = 0
try:
    exec(compile(code, str(base), "exec"), {"__file__": str(base), "__name__": "__main__"})
except SystemExit as ended:
    status = ended.code or 0
if status:
    raise SystemExit(status)

dependencies = sorted(path for path in tools.glob("*.jar") if not path.name.startswith(("ktlint", "kotlin-build-tools-api", "kotlin-daemon")))
receipt_path = output / "receipt.json"
receipt = json.loads(receipt_path.read_text())
receipt.update(
    policy="diagnostic-d83-tool-protocol-host-v1",
    actualProductionOwners=["BenchmarkRunner", "BenchmarkCaseExecution", "benchmarkAdapterSettings", "benchmarkMergeAdapterSettings"],
    excludedTests=[],
    testSelection="Two entire focused test classes; no methods excluded. Other fixture suites are outside this selection.",
    inheritedRecipe={"path": str(base.relative_to(repo)), "sha256": digest(base)},
    adaptedRecipeSha256=hashlib.sha256(code.encode()).hexdigest(),
    dependencies=[{"artifact": path.name, "sha256": digest(path)} for path in dependencies],
)
sources = json.loads((output / "source-manifest.json").read_text()) + json.loads((output / "runtime-source-manifest.json").read_text())
receipt["sourcesUnchangedAfterCompile"] = all(digest(repo / row["path"]) == row["sha256"] for row in sources)
if not receipt["sourcesUnchangedAfterCompile"]:
    raise RuntimeError("Tested source changed during compilation; the receipt is invalid.")
receipt_path.write_text(json.dumps(receipt, indent=2) + "\n")

if args.negative:
    # Remove the exact production projection whose absence caused the evidence loss.
    # The unchanged compiled Runner and CaseExecution consume this overridden owner.
    negative = output / "negative"
    negative.mkdir(exist_ok=True)
    production = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkExecutionPolicy.kt"
    original = production.read_text()
    line = '    request.toolExecutionMode?.let { put("toolExecutionMode", it.name) }\n'
    if original.count(line) != 1:
        raise RuntimeError("The protocol projection changed; inspect the negative control.")
    mutation = negative / production.name
    mutation.write_text(original.replace(line, ""))
    classpath = ":".join(str(path) for path in dependencies)
    baseline = output / "classes"
    command = [
        "java", "-Xmx384m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", str(baseline) + ":" + classpath,
        "-Xfriend-paths=" + str(baseline), "-d", str(negative / "classes"), str(mutation),
    ]
    compiled = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (negative / "compile.log").write_text(compiled.stdout)
    if compiled.returncode:
        print(compiled.stdout)
        raise SystemExit(compiled.returncode)
    result = subprocess.run(
        ["java", "-Xmx256m", "-ea", "-cp", str(negative / "classes") + ":" + str(baseline) + ":" + classpath, "FocusedJUnitKt"],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
    )
    match = re.search(r"JUnit: (\d+) tests, (\d+) failures", result.stdout)
    observed = {
        "control": "remove-toolExecutionMode-from-existing-adapter-settings-projection",
        "productionSource": str(production.relative_to(repo)),
        "productionSha256": digest(production),
        "mutatedSha256": digest(mutation),
        "compileExit": compiled.returncode,
        "testExit": result.returncode,
        "tests": int(match.group(1)) if match else None,
        "failures": int(match.group(2)) if match else None,
        "stdout_stderr": result.stdout,
    }
    (negative / "receipt.json").write_text(json.dumps(observed, indent=2) + "\n")
    print(result.stdout)
    if result.returncode == 0 or observed["failures"] != 3:
        raise RuntimeError("The deliberate projection-loss control did not fail the three protocol regressions.")
