#!/usr/bin/env python3
"""Execute current URL receipt and pinned GitHub source recovery behavior tests.

Compiles the whole reader receipt, pinned path and source correction owners with
their exact shared receipt, path-validation and candidate-selection declarations.
Android HTTP transport, coroutine timeouts and dispatch integration remain outside
this scope. --baseline uses the original ReadUrlTool receipt expression from
--baseline-ref (HEAD by default) with the new regressions as a negative control.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def digest(value):
    return hashlib.sha256(value).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--baseline", action="store_true")
parser.add_argument("--baseline-ref", default="HEAD")
args = parser.parse_args()
root, out = args.repo.resolve(), args.out.resolve()
if root == out or root in out.parents or out.exists() and any(out.iterdir()):
    parser.error("Use a new output directory outside the source checkout")
source = out / "source"
source.mkdir(parents=True)
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10",
         "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0",
         "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0",
         "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies.resolve() / (name + ".jar") for name in names]
verification = ET.parse(root / "gradle/verification-metadata.xml").getroot()
ns = {"v": verification.tag.split("}")[0].lstrip("{")}
checksums = {
    artifact.attrib["name"]: {entry.attrib["value"] for entry in artifact.findall("v:sha256", ns)}
    for artifact in verification.findall(".//v:artifact", ns)
}
for jar in jars:
    if digest(jar.read_bytes()) not in checksums.get(jar.name, set()):
        raise SystemExit("Unverified pinned dependency: " + jar.name)
manifest = {"scope": __doc__, "baseline": args.baseline, "sources": {}, "compiled_sources": {},
            "dependencies": {jar.name: digest(jar.read_bytes()) for jar in jars},
            "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()}
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/"


def read(path):
    raw = (root / path).read_bytes()
    manifest["sources"][path] = digest(raw)
    return raw.decode()


def block(value, marker):
    if value.count(marker) != 1:
        raise SystemExit("Source marker must occur exactly once: " + marker)
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*',
                    lambda match: "".join("\n" if char == "\n" else " " for char in match[0]), value)
    start = value.index(marker)
    index, parens, brackets = start, 0, 0
    while index < len(value):
        char = masked[index]
        parens += (char == "(") - (char == ")")
        brackets += (char == "[") - (char == "]")
        if char == "{" and parens == 0 and brackets == 0:
            break
        index += 1
    end, depth = index + 1, 1
    while depth:
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return value[start:end]


header = "package dev.chungjungsoo.gptmobile.data.agent.tool\nimport kotlinx.serialization.json.*\n"
shared = read(base + "SearchFailureReceipt.kt")
effects = read("app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolOperationEffect.kt")
(source / "ToolOperationEffect.kt").write_text("package dev.chungjungsoo.gptmobile.data.agent\n" + block(effects, "enum class ToolOperationEffect"))
effect_import = "import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect\n"
(source / "SearchFailureReceipt.kt").write_text(header + effect_import + shared[shared.index("internal fun searchFailureRetryable("):])
receipt = read(base + "ReadUrlFailureReceipt.kt")
reader = read(base + "ReadUrlTool.kt")
expected = 'executionReceipt = readUrlFailureReceipt(callId, dispatched, requestSent, code, status),'
if reader.count(expected) != 1:
    raise SystemExit("Reader failure call no longer matches the reviewed helper binding")
if args.baseline:
    original = subprocess.check_output(["git", "show", args.baseline_ref + ":" + base + "ReadUrlTool.kt"], cwd=root, text=True)
    lines = [line.strip().removeprefix("executionReceipt = ").removesuffix(",") for line in original.splitlines()
             if 'executionReceipt = searchOperationReceipt(callId, "read_url", if (dispatched)' in line]
    if len(lines) != 1:
        raise SystemExit("Baseline must contain the original reader receipt call")
    manifest["baseline_reader_sha256"] = digest(original.encode())
    manifest["baseline_revision"] = subprocess.check_output(["git", "rev-parse", "--verify", args.baseline_ref + "^{commit}"], cwd=root, text=True).strip()
    receipt = receipt[:receipt.index("internal fun readUrlFailureReceipt(")] + "internal fun readUrlFailureReceipt(callId: String, dispatched: Boolean, requestSent: Boolean?, code: String, status: Int? = null): JsonObject = " + lines[0] + "\n" + receipt[receipt.index("internal fun readUrlPrecheckRetryable("):]
(source / "ReadUrlFailureReceipt.kt").write_text(receipt)
test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlFailureReceiptTest.kt"
(source / "ReadUrlFailureReceiptTest.kt").write_text(read(test))
github = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/"
for name in ["GitHubSourceReadRecovery", "GitHubPinnedPathResolver", "GitHubReadValidation", "GitHubIssueSourceOrder"]:
    (source / (name + ".kt")).write_text(read(github + name + ".kt"))
gh_header = "package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\n"
workspace = read(github + "GitHubWorkspaceClient.kt")
segment = [line for line in workspace.splitlines() if "fun segment(value: String)" in line]
if len(segment) != 1:
    raise SystemExit("Path encoding declaration changed")
(source / "GitHubWorkspaceClient.kt").write_text(gh_header + "import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\ninternal object GitHubWorkspaceClient {\n" + segment[0] + "\n" + block(workspace, "fun filePath(value:") + "\n}\n")
search = read(github + "GitHubSearchContext.kt")
(source / "GitHubSearchContext.kt").write_text(gh_header + "internal object GitHubSearchContext {\n" + block(search, "fun missingPathCandidates(") + "\n}\n")
for name in ["GitHubSourceReadRecoveryTest", "GitHubPinnedPathResolverTest", "GitHubIssueSourceOrderTest"]:
    path = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/" + name + ".kt"
    (source / (name + ".kt")).write_text(read(path))
manifest["compiled_sources"] = {path.name: digest(path.read_bytes()) for path in source.glob("*.kt")}
cp = ":".join(map(str, jars))
result = subprocess.run(["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                         "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp,
                         "-d", str(out / "tests.jar")] + list(map(str, sorted(source.glob("*.kt")))), capture_output=True, text=True)
(out / "compile.log").write_text(result.stdout + result.stderr)
manifest["compile_exit"] = result.returncode
if result.returncode == 0:
    result = subprocess.run(["java", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp,
                             "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlFailureReceiptTest",
                             "dev.chungjungsoo.gptmobile.data.github.GitHubSourceReadRecoveryTest",
                             "dev.chungjungsoo.gptmobile.data.github.GitHubPinnedPathResolverTest",
                             "dev.chungjungsoo.gptmobile.data.github.GitHubIssueSourceOrderTest"], capture_output=True, text=True)
    (out / "junit.log").write_text(result.stdout + result.stderr)
    manifest["test_exit"] = result.returncode
manifest["source_mismatches"] = [path for path, expected in manifest["sources"].items() if digest((root / path).read_bytes()) != expected]
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
(out / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
print(result.stdout + result.stderr)
raise SystemExit(result.returncode or bool(manifest["source_mismatches"]))
