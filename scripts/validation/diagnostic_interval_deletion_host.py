#!/usr/bin/env python3
"""Execute whole diagnostic interval/capture and deletion-receipt owners and tests.

This host scope has no Android or persistence ports. It does not exercise the
Android capture pipeline, deletion executor, Room, UI, device or live providers.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    root, dependencies, out = args.repo.resolve(), args.dependencies.resolve(), args.out.resolve()
    if root == out or root in out.parents:
        parser.error("Output must be outside the source checkout")
    if out.exists() and any(out.iterdir()):
        parser.error("Use a new or empty output directory")
    out.mkdir(parents=True, exist_ok=True)
    pins = json.loads((dependencies / "pinned-sha256.json").read_text())
    jars = [dependencies / name for name in sorted(pins)]
    for jar in jars:
        if sha(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit("Pinned dependency mismatch: " + jar.name)
    names = {
        "privacy": ["ConversationDeletionReceipt"],
        "diagnostics": ["DiagnosticIntervalCoverage", "DiagnosticCaptureTimings"],
    }
    paths = []
    tests = []
    for package, owners in names.items():
        for owner in owners:
            paths.append(f"app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/{package}/{owner}.kt")
            paths.append(f"app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/{package}/{owner}Test.kt")
            tests.append(f"dev.chungjungsoo.gptmobile.data.{package}.{owner}Test")
    binding = {p: sha((root / p).read_bytes()) for p in paths}
    cp = ":".join(map(str, jars))
    compile_command = [
        "java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp,
        "-d", str(out / "tests.jar"), *[str(root / p) for p in paths],
    ]
    compiled = subprocess.run(compile_command, capture_output=True, text=True)
    (out / "compile.log").write_text(compiled.stdout + compiled.stderr)
    test_command = ["java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp,
                    "org.junit.runner.JUnitCore", *tests]
    tested = subprocess.run(test_command, capture_output=True, text=True) if compiled.returncode == 0 else None
    output = tested.stdout + tested.stderr if tested else "Tests not run: compilation failed.\n"
    (out / "junit.log").write_text(output)
    count = re.search(r"OK \((\d+) tests\)", output)
    for path, expected in binding.items():
        if sha((root / path).read_bytes()) != expected:
            raise SystemExit("Source changed during qualification: " + path)
    receipt = {
        "scope": __doc__,
        "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "source_binding": binding,
        "whole_sources": paths,
        "boundary_ports": [],
        "runner_sha256": sha(Path(__file__).read_bytes()),
        "dependencies_sha256": pins,
        "commands": [compile_command, test_command],
        "compile_exit": compiled.returncode,
        "test_exit": tested.returncode if tested else None,
        "tests_run": int(count[1]) if count else None,
        "result": "PASS" if compiled.returncode == 0 and tested and tested.returncode == 0 and count else "FAIL",
    }
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(output)
    return 0 if receipt["result"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
