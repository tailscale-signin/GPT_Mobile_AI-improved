#!/usr/bin/env python3
"""Compile complete, platform-independent production/test files without substitutes.

Requires the named Kotlin 2.4.20, serialization 1.11.0 and JUnit 4.13.2 jars
in --tools. This is a focused host receipt, not Android/Gradle qualification.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[4])
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
classes = args.out / "classes"
classes.mkdir(exist_ok=True)
main = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/"
test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/"
sources = [main + name + ".kt" for name in (
    "GitHubReceiptLedger", "GitHubConformanceAdmissionDiagnostics", "RepositoryMapReadiness",
)] + [test + name + ".kt" for name in (
    "GitHubConformanceAdmissionDiagnosticsTest", "RepositoryMapReadinessTest",
)]
jars = sorted(path for path in args.tools.glob("*.jar") if path.name != "ktlint.jar")
classpath = ":".join(str(path.resolve()) for path in jars)
compile_command = [
    "java", "-Xmx768m", "-cp", classpath,
    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
    "-jvm-target", "17", "-classpath", classpath, "-d", str(classes),
] + [str(args.repo / source) for source in sources]
test_command = [
    "java", "-Xmx256m", "-cp", str(classes) + ":" + classpath,
    "org.junit.runner.JUnitCore",
    "dev.chungjungsoo.gptmobile.data.github.GitHubConformanceAdmissionDiagnosticsTest",
    "dev.chungjungsoo.gptmobile.data.github.RepositoryMapReadinessTest",
]
compiled = subprocess.run(compile_command, capture_output=True, text=True)
(args.out / "compile.log").write_text(compiled.stdout + compiled.stderr)
tested = subprocess.run(test_command, capture_output=True, text=True) if compiled.returncode == 0 else None
output = tested.stdout + tested.stderr if tested else "NOT RUN: compilation failed\n"
(args.out / "junit.log").write_text(output)
receipt = {
    "scope": "Three whole current production files and two complete JUnit classes; no Android, network, provider or physical device execution claimed.",
    "compiler": "Kotlin 2.4.20", "runtime": "JDK 21", "maxHeap": "256 MiB", "stubs": [],
    "sources": {source: hashlib.sha256((args.repo / source).read_bytes()).hexdigest() for source in sources},
    "dependencies": {jar.name: hashlib.sha256(jar.read_bytes()).hexdigest() for jar in jars},
    "compile_command": compile_command, "test_command": test_command,
    "compile_exit": compiled.returncode, "test_exit": tested.returncode if tested else None,
    "output": output,
}
evidence = Path(__file__).resolve().parent
(evidence / "host-root.json").write_text(json.dumps(receipt, indent=2) + "\n")
(evidence / "root-host-tests.txt").write_text(compiled.stdout + compiled.stderr + output)
print(output, end="")
raise SystemExit(compiled.returncode or (tested.returncode if tested else 1))
