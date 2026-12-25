#!/usr/bin/env python3
"""Compile exact pagination restart and read-classification declarations with JVM regressions.

This checks native receipt validation, not Android dispatch, remote transport or
the full integration scheduler. No dependency behavior is replaced with a mock.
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
parser.add_argument("--baseline", action="store_true", help="Compile HEAD production with current regression tests.")
args = parser.parse_args()
repo = args.repo.resolve()
out = args.out.resolve()
src = out / "sources"
src.mkdir(parents=True, exist_ok=True)
for old in src.glob("*.kt"):
    old.unlink()
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
manifest = {"source_sha256": {}, "declarations": {}, "baseline": args.baseline, "scope": __doc__}


def read(path):
    data = subprocess.check_output(["git", "show", "HEAD:" + path], cwd=repo) if args.baseline and path.startswith(base) else (repo / path).read_bytes()
    manifest["source_sha256"][path] = hashlib.sha256(data).hexdigest()
    return data.decode()


def line(value, marker):
    lines = [part for part in value.splitlines() if marker in part]
    assert len(lines) == 1, (marker, len(lines))
    return lines[0]


def between(value, start, end):
    offset = value.index(start)
    return value[offset:value.index(end, offset)]


def block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*', lambda match: "".join("\n" if char == "\n" else " " for char in match[0]), value)
    begin = value.index(marker)
    index = begin
    parens = brackets = 0
    while index < len(value):
        char = masked[index]
        parens += (char == "(") - (char == ")")
        brackets += (char == "[") - (char == "]")
        if char == "{" and parens == 0 and brackets == 0:
            break
        index += 1
    end = index + 1
    depth = 1
    while depth:
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return value[begin:end]


def project(name, package, transform, note="Exact complete listed declarations; unrelated methods excluded."):
    path = base + package + "/" + name + ".kt"
    original = read(path)
    value = "package dev.chungjungsoo.gptmobile.data." + package.replace("/", ".") + "\nimport kotlinx.serialization.json.*\nimport java.security.MessageDigest\n"
    value += transform(original) + "\n"
    (src / (name + ".kt")).write_text(value)
    manifest["declarations"][path] = {"compiled_sha256": hashlib.sha256(value.encode()).hexdigest(), "scope": note}


def object_projection(name, parts):
    return "internal object " + name + " {\n" + "\n".join(parts) + "\n}"


project("GitHubTestChecklist", "github", lambda s: object_projection("GitHubTestChecklist", [
    block(s, "fun remotePageRestart(").replace("fun remotePageRestart(", "internal fun remotePageRestart(", 1),
    block(s, "private fun data("), line(s, "private fun JsonObject.text(")
]), "Exact remotePageRestart, data and text bodies. The selected method is exposed as internal only in the isolated host object for the baseline too; no body changes.")
project("GitHubPaginationConformance", "github", lambda s: object_projection("GitHubPaginationConformance", [block(s, "fun collection("), line(s, "private fun JsonObject.text(")]))
project("GitHubOperationFamily", "github", lambda s: between(s, "internal fun String.githubOperationFamily", "internal fun String.isGatewayRepositoryTool"))
project("GitHubRepositoryStateStore", "github", lambda s: object_projection("GitHubRepositoryStateStore", [line(s, "fun digest(value:")]))
project("GitHubActionIdentity", "github", lambda s: object_projection("GitHubActionIdentity", [line(s, "val prListDefaults ="), block(s, "fun canonicalArguments(")]))
project("GitHubAuthorizationBoundary", "permissions", lambda s: object_projection("GitHubAuthorizationBoundary", [between(s, "    fun isReplayableRead(", "    /** A staged draft")]))
project("GitHubOperationTool", "agent/tool", lambda s: "import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\n" + object_projection("GitHubOperationTool", [
    line(s, "val names ="), line(s, "fun operationName("), block(s, "private fun searchAction("), block(s, "fun nativeArguments(")
]))
project("GitHubWorkspaceClient", "github", lambda s: object_projection("GitHubWorkspaceClient", [between(s, "        val readActions =", "        val writeActions =")]))
project("GitHubIssueManagement", "github", lambda s: object_projection("GitHubIssueManagement", [between(s, "    val nativeActions =", "    val requiredFields =")]))
project("GitHubCollaboration", "github", lambda s: object_projection("GitHubCollaboration", [between(s, "    val prActions =", "    suspend fun execute(")]))
for name, markers in {
    "GitHubInspection": ["val actions =", "val issueSearchQualifier ="],
    "GitHubCopilotTasks": ["val reads ="],
    "GitHubRepositoryLifecycle": ["val writes =", "val actions ="],
    "GitHubBoundedCheckWait": ["const val MAX_SECONDS ="]
}.items():
    project(name, "github", lambda s, n=name, m=markers: object_projection(n, [line(s, marker) for marker in m]))
test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPaginationRestartTest.kt"
(src / Path(test).name).write_text(read(test))
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies.resolve() / (name + ".jar") for name in names]
cp = ":".join(map(str, jars))
command = ["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp, "-d", str(out / "tests.jar")] + list(map(str, sorted(src.glob("*.kt"))))
result = subprocess.run(command, text=True, capture_output=True)
(out / "compile.log").write_text(result.stdout + result.stderr)
manifest["compile_exit"] = result.returncode
print(result.stdout + result.stderr, flush=True)
if result.returncode == 0:
    result = subprocess.run(["java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp, "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.github.GitHubPaginationRestartTest"], text=True, capture_output=True)
    (out / "junit.log").write_text(result.stdout + result.stderr)
    manifest["junit_exit"] = result.returncode
    print(result.stdout + result.stderr, flush=True)
manifest["source_revision"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
manifest["runner_sha256"] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
manifest["dependencies"] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in jars}
manifest["compiled_sources"] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in src.glob("*.kt")}
(out / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
raise SystemExit(result.returncode)
