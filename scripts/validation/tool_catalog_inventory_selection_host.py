#!/usr/bin/env python3
"""Execute the complete catalog-selection and issue-page restart policies and their refusal controls.

The complete ProgressiveToolCatalog integration test is retained in Android's unit
suite; this small host runner does not replace Android/catalog integration.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
args = parser.parse_args()
root, output = args.repo.resolve(), args.out.resolve()
output.mkdir(parents=True, exist_ok=True)
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/"
testbase = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/"
owner = root / (base + "ToolCatalogInventorySelection.kt")
test = root / (testbase + "ToolCatalogInventorySelectionTest.kt")
issue_owner = root / (base + "GitHubIssuePageRestart.kt")
issue_test = root / (testbase + "GitHubIssuePageRestartTest.kt")
pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10",
         "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0",
         "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0",
         "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies / (name + ".jar") for name in names]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


for jar in jars:
    if digest(jar) != pins.get(jar.name):
        raise SystemExit("Pinned dependency mismatch: " + jar.name)
classpath = ":".join(map(str, jars))


def execute(source, label):
    target = output / (label + ".jar")
    result = subprocess.run(["java", "-Xmx512m", "-cp", classpath,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
        "-classpath", classpath, "-d", str(target), str(source), str(test), str(issue_owner), str(issue_test)],
        capture_output=True, text=True, timeout=120)
    (output / (label + "-compile.log")).write_text(result.stdout + result.stderr)
    if result.returncode:
        raise SystemExit("Compilation failed: " + label)
    result = subprocess.run(["java", "-Xmx256m", "-cp", str(target) + ":" + classpath,
        "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.agent.ToolCatalogInventorySelectionTest",
        "dev.chungjungsoo.gptmobile.data.agent.GitHubIssuePageRestartTest"],
        capture_output=True, text=True, timeout=30)
    (output / (label + "-junit.log")).write_text(result.stdout + result.stderr)
    return result


positive = execute(owner, "production")
if positive.returncode or "OK (9 tests)" not in positive.stdout:
    raise SystemExit("Production inventory-selection cases did not pass")
before = "version != listedVersion || version != currentVersion"
if owner.read_text().count(before) != 1:
    raise SystemExit("Current-version invalidation guard must be unique")
unsafe = output / "UnsafeInventorySelection.kt"
unsafe.write_text(owner.read_text().replace(before, "version != listedVersion"))
negative = execute(unsafe, "stale-version-control")
if (negative.returncode == 0 or "Tests run: 9,  Failures: 1" not in negative.stdout or
        "staleUnissuedOrWrongTypedVersionsDoNotRecover" not in negative.stdout):
    raise SystemExit("Expected stale-version control failure was not observed")
receipt = {
    "scope": __doc__,
    "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
    "source_state": "Exact working-tree hashes identify compiled owners; revision is the starting commit.",
    "whole_files": {str(path.relative_to(root)): digest(path) for path in (owner, test, issue_owner, issue_test)},
    "integration_sources_not_compiled": {str(path.relative_to(root)): digest(path) for path in (
        root / (base + "ProgressiveToolCatalog.kt"), root / (testbase + "CatalogReadinessRegressionTest.kt"),
        root / (base + "ToolArgumentValidator.kt"), root / (testbase + "ToolArgumentDiagnosticsTest.kt"))},
    "tests": re.findall(r"@Test\s+fun (\w+)\(", (test.read_text() + issue_test.read_text())),
    "passed": 9, "skipped": 0,
    "negative_control": {"removed_guard": "current inventory version must still equal issued version", "expected_failures": 1},
    "dependencies": {path.name: digest(path) for path in jars},
    "runner_sha256": digest(Path(__file__)),
    "limitations": ["Full catalog/Android integration and live provider reproduction remain separately required."]
}
(output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
print("9 inventory-recovery tests passed; stale-version negative control failed exactly once as expected.")
