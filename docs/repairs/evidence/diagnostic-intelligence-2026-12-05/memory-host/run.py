#!/usr/bin/env python3
"""Compile complete selected source/test files; explicitly port only boundary types."""
import argparse
import datetime
import hashlib
import json
import pathlib
import subprocess
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parents[4]
MAIN = REPO / "app/src/main/kotlin/dev/chungjungsoo/gptmobile"
TEST = REPO / "app/src/test/kotlin/dev/chungjungsoo/gptmobile"
SOURCES = [MAIN / path for path in [
    "data/diagnostics/JavaHeapWorkGate.kt",
    "data/diagnostics/IntelligenceMemoryPressure.kt",
    "data/diagnostics/IntelligencePreparationMemory.kt",
    "data/diagnostics/DiagnosticExportMemory.kt",
    "data/agent/LocalMemoryWait.kt",
]]
TESTS = [TEST / path for path in [
    "data/diagnostics/JavaHeapWorkGateTest.kt",
    "data/diagnostics/IntelligenceMemoryPressureTest.kt",
    "data/agent/LocalMemoryWaitTest.kt",
]]
PORTS = [HERE / path for path in ["AuthorityPorts.kt", "ToolBatchCheckpoint.kt", "MessageV2.kt"]]
CLASSES = [
    "dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGateTest",
    "dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressureTest",
    "dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitTest",
]

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--tools", type=pathlib.Path, required=True)
    parser.add_argument("--output", type=pathlib.Path)
    args = parser.parse_args()
    output = args.output or pathlib.Path(tempfile.mkdtemp(prefix="memory-host-"))
    output.mkdir(parents=True, exist_ok=True)
    jars = sorted(p for p in args.tools.glob("*.jar") if p.name != "ktlint.jar")
    classpath = ":".join(str(p.resolve()) for p in jars)
    compiler = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
    version = subprocess.run(["java", "-cp", classpath, compiler, "-version"], text=True, capture_output=True)
    assert "2.4.20" in version.stdout + version.stderr, "Unexpected Kotlin compiler; exclude ktlint from its classpath"
    compiled = output / "tests.jar"
    command = ["java", "-Xmx768m", "-cp", classpath, compiler, "-no-stdlib", "-no-reflect", "-classpath", classpath,
               "-Xplugin=" + str((args.tools / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar").resolve()),
               "-d", str(compiled), *map(str, PORTS + SOURCES + TESTS)]
    build = subprocess.run(command, capture_output=True, text=True, cwd=REPO)
    (output / "compile.log").write_text(build.stdout + build.stderr)
    test = None
    if build.returncode == 0:
        test = subprocess.run(["java", "-Xmx768m", "-cp", str(compiled) + ":" + classpath, "org.junit.runner.JUnitCore", *CLASSES], capture_output=True, text=True, cwd=REPO)
        (output / "tests.log").write_text(test.stdout + test.stderr)
    owned = [REPO / line for line in (HERE / "owned-files.txt").read_text().splitlines() if line]
    receipt = {
        "schema": "gptmobile.host-source-slice.v1",
        "executed_at_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "repository_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=REPO, text=True).strip(),
        "compiler_version": (version.stdout + version.stderr).strip(),
        "compile_exit": build.returncode,
        "test_exit": None if test is None else test.returncode,
        "test_classes": CLASSES,
        "complete_compiled_sources": {str(p.relative_to(REPO)): digest(p) for p in SOURCES + TESTS},
        "boundary_ports": {p.name: digest(p) for p in PORTS},
        "scope_files_hash_only_not_all_compiled": {str(p.relative_to(REPO)): digest(p) for p in owned},
        "tools_sha256": {p.name: digest(p) for p in jars},
        "limitations": [
            "Authority, MessageV2 and ToolBatchCheckpoint dependency types are minimal host ports; their Android/database/authorization behavior is not qualified here.",
            "Room/Coordinator/journal execution/continuation/backup/UI regressions require full Android CI; they are not included in the compiled source subset.",
            "No tests or implementations are truncated or rewritten. This run cannot replace Required verification or device memory qualification.",
        ],
    }
    (output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(build.stdout + build.stderr)
    if test is not None:
        print(test.stdout + test.stderr)
    print("Receipt:", output / "receipt.json")
    return build.returncode if build.returncode else (test.returncode if test else 1)

if __name__ == "__main__":
    raise SystemExit(main())
