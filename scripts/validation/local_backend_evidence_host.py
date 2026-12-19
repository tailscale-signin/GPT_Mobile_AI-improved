#!/usr/bin/env python3
"""Verify QNN diagnostic text cannot promote execution and retain runtime release gates.

The complete QnnExecutionEvidence and RuntimeReleaseGates owners and their original
JUnit tests execute. QNN stage/mode and detail-sanitizer declarations are source exact.
BuildConfig and Android logging/privacy output are explicit boundary ports. This
does not execute QNN, infer actual backend placement, qualify redaction or measure
physical-device performance. The optional negative control reinstates only the old
diagnostic-text promotion in generated sources and must fail the new regression.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from gateway_remaining_jvm import PINS


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--negative-text-promotion", action="store_true")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    if out.exists():
        parser.error("Select a new output directory")
    source = out / "source"
    source.mkdir(parents=True)
    jars = [(args.dependencies / name).resolve() for name in PINS]
    for jar in jars:
        if sha(jar.read_bytes()) != PINS[jar.name]:
            raise ValueError("Pinned dependency mismatch: " + jar.name)
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
    test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/"
    receipt = {"scope": __doc__, "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
               "runner_sha256": sha(Path(__file__).read_bytes()), "dependencies": PINS, "sources": {}, "compiled": {},
               "declarations": [], "ports": {}, "negative_text_promotion": args.negative_text_promotion}

    def read(path):
        raw = (root / path).read_bytes()
        receipt["sources"][path] = sha(raw)
        return raw.decode()

    for path in [base + "localruntime/QnnExecutionEvidence.kt", base + "benchmark/RuntimeReleaseGates.kt",
                 test + "localruntime/QnnExecutionEvidenceTest.kt", test + "benchmark/RuntimeReleaseGatesTest.kt"]:
        value = read(path)
        if args.negative_text_promotion and path.endswith("/QnnExecutionEvidence.kt"):
            marker = "        lastStatus ="
            assert value.count(marker) == 1
            value = value.replace(marker, '        if ("status=QUALIFIED" in detail) executionQualified = true\n' + marker)
        (source / Path(path).name).write_text(value)

    def declaration(path, start, end):
        body = read(base + path)
        selected = body[body.index(start):body.index(end, body.index(start))]
        receipt["declarations"].append({"path": base + path, "start": start, "end": end, "sha256": sha(selected.encode())})
        return selected

    stages = declaration("localruntime/QnnRuntimeFailure.kt", "enum class QnnRuntimeStage", "\n\nenum class QnnFailureCode")
    safe_detail = declaration("localruntime/QnnRuntimeFailure.kt", "internal fun safeQnnDetail", "\n/**")
    mode = declaration("localruntime/LocalExecutionPlan.kt", "enum class LocalExecutionMode", "\n")
    (source / "RuntimeDeclarations.kt").write_text("package dev.chungjungsoo.gptmobile.data.localruntime\n" + stages + "\n" + safe_detail + "\n" + mode + "\n")
    ports = {
        "BuildConfig.kt": 'package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val APP_COMMIT="fixture"; const val LITERT_LM_VERSION="fixture"; const val QAIRT_VERSION="fixture" }\n',
        "LoggingPort.kt": 'package dev.chungjungsoo.gptmobile.data.diagnostics\nobject AppLogRecorder { fun checkpoint(tag:String,message:String) {} }\nfun redactLogMessage(value:String):String = "[omitted-by-host-port]"\n',
    }
    for name, value in ports.items():
        (source / name).write_text(value)
        receipt["ports"][name] = {"sha256": sha(value.encode()), "scope": "Android build identity, capture and redaction are not executed"}
    receipt["compiled"] = {path.name: sha(path.read_bytes()) for path in source.glob("*.kt")}
    cp = os.pathsep.join(map(str, jars))
    compile_command = ["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                       "-jvm-target", "17", "-classpath", cp, "-d", str(out / "tests.jar")] + list(map(str, sorted(source.glob("*.kt"))))
    compiled = subprocess.run(compile_command, capture_output=True, text=True, timeout=180)
    (out / "compile.log").write_text(compiled.stdout + compiled.stderr)
    receipt["compile_exit"] = compiled.returncode
    result = compiled
    if compiled.returncode == 0:
        command = ["java", "-Xmx256m", "-cp", str(out / "tests.jar") + os.pathsep + cp, "org.junit.runner.JUnitCore",
                   "dev.chungjungsoo.gptmobile.data.localruntime.QnnExecutionEvidenceTest", "dev.chungjungsoo.gptmobile.data.benchmark.RuntimeReleaseGatesTest"]
        result = subprocess.run(command, capture_output=True, text=True, timeout=60)
        (out / "tests.log").write_text(result.stdout + result.stderr)
        receipt["test_exit"] = result.returncode
    stable = all(sha((root / path).read_bytes()) == digest for path, digest in receipt["sources"].items())
    expected_failure = args.negative_text_promotion and compiled.returncode == 0 and result.returncode != 0 and "libraryHashesAndDiagnosticTextCannotQualifyNativeExecution" in result.stdout
    passed = compiled.returncode == 0 and stable and (expected_failure if args.negative_text_promotion else result.returncode == 0)
    receipt["source_stable"] = stable
    receipt["status"] = ("EXPECTED_REGRESSION_DETECTED" if args.negative_text_promotion else "PASS") if passed else "FAILED"
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(result.stdout + result.stderr)
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
