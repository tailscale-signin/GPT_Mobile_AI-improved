#!/usr/bin/env python3
"""Exercise complete quota classification owners with verified Kotlin/JUnit jars.

No Android, HTTP adapter, provider request, stream assembler or billing mutation
runs here. The observed HTTP status is supplied to the same classification owner
used by production. The fixture does not qualify the separate replay gate.
"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repository", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
root = args.repository.resolve()
out = args.output.resolve()
out.mkdir(parents=True, exist_ok=True)
paths = [
    "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt",
    "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderBudgetEvidence.kt",
    "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderQuotaClassificationTest.kt",
]
started = datetime.now(timezone.utc).isoformat()
source_hashes = {path: hashlib.sha256((root / path).read_bytes()).hexdigest() for path in paths}
harness_hash = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
metadata = root / "gradle/verification-metadata.xml"
metadata_hash = hashlib.sha256(metadata.read_bytes()).hexdigest()
allowed = {}
for artifact in ET.parse(metadata).getroot().iter():
    if artifact.tag.split("}")[-1] == "artifact":
        allowed.setdefault(artifact.attrib["name"], set()).update(
            node.attrib["value"] for node in artifact if node.tag.split("}")[-1] == "sha256"
        )
names = [
    "kotlin-compiler-embeddable-2.4.20.jar", "kotlin-script-runtime-2.4.20.jar",
    "kotlin-stdlib-2.4.20.jar", "kotlin-reflect-1.6.10.jar",
    "kotlinx-coroutines-core-jvm-1.11.0.jar", "kotlinx-serialization-core-jvm-1.11.0.jar",
    "kotlinx-serialization-json-jvm-1.11.0.jar", "annotations-23.0.0.jar",
    "junit-4.13.2.jar", "hamcrest-core-1.3.jar",
]
jars = [args.tools.resolve() / name for name in names]
jar_hashes = {}
for jar in jars:
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    if digest not in allowed.get(jar.name, set()):
        raise SystemExit("Unverified dependency: " + jar.name)
    jar_hashes[jar.name] = digest
classpath = ":".join(map(str, jars))
target = out / "tests.jar"
target.unlink(missing_ok=True)
compile_command = [
    "java", "-Xmx384m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
    "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
    "-d", str(target), *[str(root / path) for path in paths],
]
compiled = subprocess.run(compile_command, text=True, capture_output=True)
(out / "compile.log").write_text(compiled.stdout + compiled.stderr)
test_command = [
    "java", "-ea", "-Xmx128m", "-cp", str(target) + ":" + classpath,
    "org.junit.runner.JUnitCore",
    "dev.chungjungsoo.gptmobile.data.network.error.ProviderQuotaClassificationTest",
]
result = subprocess.run(test_command, text=True, capture_output=True) if compiled.returncode == 0 else None
output = result.stdout + result.stderr if result else "Tests not run: compilation failed.\n"
(out / "junit.log").write_text(output)
mismatches = [path for path, digest in source_hashes.items() if hashlib.sha256((root / path).read_bytes()).hexdigest() != digest]
if hashlib.sha256(metadata.read_bytes()).hexdigest() != metadata_hash:
    mismatches.append("gradle/verification-metadata.xml")
if hashlib.sha256(Path(__file__).read_bytes()).hexdigest() != harness_hash:
    mismatches.append(str(Path(__file__)))
passed = re.search(r"OK \((\d+) tests?\)", output)
(out / "receipt.json").write_text(json.dumps({
    "started_at_utc": started,
    "finished_at_utc": datetime.now(timezone.utc).isoformat(),
    "repository_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
    "whole_source_sha256": source_hashes,
    "source_mismatches": mismatches,
    "harness_sha256": harness_hash,
    "verification_metadata_sha256": metadata_hash,
    "dependency_sha256": jar_hashes,
    "compile_command": compile_command,
    "test_command": test_command,
    "compile_exit": compiled.returncode,
    "test_exit": result.returncode if result else None,
    "passed_test_count": int(passed.group(1)) if passed else None,
    "scope": "Complete ProviderFailure and ProviderBudgetEvidence owners and complete two-test quota fixture. No slices or substituted production ports. HTTP200/429 quota code/type classification, nonretryability, redacted guidance and unknown-metadata preservation execute. Android, provider transport, stream assembly, ProfileFailureRecord replay policy, live account state and actual billing are not exercised.",
}, indent=2) + "\n")
print(compiled.stdout + compiled.stderr if compiled.returncode else output)
print("Receipt:", out / "receipt.json")
sys.exit(compiled.returncode or (result.returncode if result else 1) or bool(mismatches))
