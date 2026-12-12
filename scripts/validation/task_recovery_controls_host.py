#!/usr/bin/env python3
"""Run four exact persisted-turn recovery regressions against whole policy owners.

First run issue_planning_host.py at the same source revision. Its source-bound
compiler inputs supply the actual request, lookup and repository classifiers;
this runner rejects stale or changed inputs and recompiles the needed declarations.
Whole TaskRecoveryAction/GitHubTaskContinuity and current-request classification
execute. Room messages are explicit value ports, answer formatting is an opaque
unused value, and selected-workspace/accepted-queue/UI ports throw if reached.
This does not qualify Room, the full EvidenceBook, native dispatch or Android.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


CASES = [
    "completionWordingResumesTheSavedContractWithoutDroppingAdditionalInstructions",
    "remainingWorkReportsAndAppendedConstraintsRemainSubstantiveTurns",
    "fixEverythingPreservesTheAcceptedRootRestrictionsAndBudget",
    "quotedPastedNegatedAndExtendedFixEverythingCannotBecomeAControl",
]
BASE = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
TEST = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskRecoveryActionTest.kt"


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*',
                    lambda match: ''.join('\n' if char == '\n' else ' ' for char in match[0]), value)
    if value.count(marker) != 1:
        raise ValueError("Ambiguous declaration: " + marker)
    begin = value.index(marker)
    index, parens, brackets = begin, 0, 0
    while index < len(value):
        char = masked[index]
        parens += (char == '(') - (char == ')')
        brackets += (char == '[') - (char == ']')
        if char == '{' and parens == 0 and brackets == 0:
            break
        index += 1
    end, depth = index + 1, 1
    while depth:
        depth += (masked[end] == '{') - (masked[end] == '}')
        end += 1
    return value[begin:end]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--planning-host", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    root, output = args.repo.resolve(), args.out.resolve()
    if root == output or root in output.parents or output.exists() and any(output.iterdir()):
        parser.error("Use a new output directory outside the source checkout")
    source = output / "source"
    source.mkdir(parents=True)
    recipe = Path(__file__).resolve()
    manifest = {
        "schema": "github.task-recovery-controls-host.v1", "scope": __doc__,
        "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "runner_sha256": sha(recipe.read_bytes()), "source_sha256": {},
        "whole_files": [], "declaration_slices": [], "test_slices": [],
        "boundary_ports": [], "test_cases": CASES, "commands": [],
        "not_run": ["Other TaskRecoveryActionTest methods", "Room messages and restored database state",
                    "Full GitHubEvidenceBook/ChatRepository composition", "Selected-workspace lookup and accepted queue binding",
                    "Answer formatting", "Native GitHub authorization/dispatch", "Physical Android process recovery"],
    }

    def read(path):
        raw = (root / path).read_bytes()
        old = manifest["source_sha256"].setdefault(path, sha(raw))
        if old != sha(raw):
            raise ValueError("Source changed while copying: " + path)
        return raw.decode()

    def whole(path):
        content = read(path)
        (source / Path(path).name).write_text(content)
        manifest["whole_files"].append({"path": path, "source_sha256": sha(content.encode())})

    def selected(path, label, select):
        value = select(read(path))
        manifest["declaration_slices"].append({"path": path, "declaration": label,
                                              "source_sha256": manifest["source_sha256"][path],
                                              "declaration_sha256": sha(value.encode())})
        return value

    def between(path, begin, end):
        def select(value):
            if value.count(begin) != 1 or value.count(end) != 1:
                raise ValueError("Ambiguous declaration range: " + path)
            return value[value.index(begin):value.index(end, value.index(begin))]
        return selected(BASE + path, begin, select)

    def single(path, marker):
        def select(value):
            rows = [row for row in value.splitlines() if marker in row]
            if len(rows) != 1:
                raise ValueError("Ambiguous declaration line: " + path)
            return rows[0]
        return selected(BASE + path, marker, select)

    def function(path, marker):
        return selected(BASE + path, marker, lambda value: block(value, marker))

    def header(package):
        return "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.json.*\n"

    def owner(name, content, package="github", imports=""):
        (source / (name + ".kt")).write_text(header(package) + imports + "internal object " + name + " {\n" + content + "\n}\n")

    # Reuse the existing reproducible declaration recipe, with both source and
    # generated compiler-input hashes checked before accepting its inputs.
    planning_path = args.planning_host / "receipt.json"
    planning = json.loads(planning_path.read_text())
    if planning.get("compile_exit") != 0 or planning.get("junit_exit") != 0:
        raise ValueError("The prerequisite planning scope did not pass")
    planning_runner = "scripts/validation/issue_planning_host.py"
    if sha((root / planning_runner).read_bytes()) != planning["runner_sha256"]:
        raise ValueError("The prerequisite planning recipe changed")
    read(planning_runner)
    for kind in ("whole_files", "declaration_slices"):
        for path, binding in planning[kind].items():
            expected = binding if isinstance(binding, str) else binding["source_sha256"]
            if sha(read(path).encode()) != expected:
                raise ValueError("The prerequisite planning source changed: " + path)
            if path.endswith("Test.kt") or path.endswith("GitHubTaskContinuity.kt"):
                continue
            generated = (args.planning_host / "source" / Path(path).name).read_bytes()
            if sha(generated) != (binding if isinstance(binding, str) else binding["compiled_sha256"]):
                raise ValueError("The prerequisite compiler input changed: " + path)
            (source / Path(path).name).write_bytes(generated)
    manifest["planning_scope"] = {"receipt_sha256": sha(planning_path.read_bytes()),
                                   "runner": planning_runner, "runner_sha256": planning["runner_sha256"],
                                   "whole_files": planning["whole_files"], "declaration_slices": planning["declaration_slices"]}

    for path in ("github/GitHubTaskContinuity.kt", "agent/TaskRecoveryAction.kt", "agent/CurrentRequestContract.kt",
                 "queue/ConversationSteering.kt", "research/ResearchIntent.kt", "github/GatewayIntegrationIntent.kt"):
        whole(BASE + path)

    completion = source / "GitHubRequestCompletion.kt"
    body = completion.read_text()
    completion.write_text(body.rstrip()[:-1] + function("github/GitHubRequestCompletion.kt", "    fun requiresRepositoryEvidence(") + "\n}\n")
    owner("GitHubTestChecklist", function("github/GitHubTestChecklist.kt", "    fun integration("))
    owner("GitHubTaskCoverage", between("github/GitHubTaskCoverage.kt", "    private val testing =", "    /** A diagnostic turn"))
    owner("GitHubExecutionLimits", between("github/GitHubExecutionLimits.kt", "    private val renewal =", "    fun isExpiredFailure("))
    native = between("github/GitHubNativeContinuation.kt", "internal object GitHubNativeContinuation {", "    /** Select the card's saved source")
    (source / "GitHubNativeContinuation.kt").write_text(header("github") + native + "\n}\n")
    classifiers = between("agent/IntelligenceIntent.kt", "        private val researchRequest =", "        fun from(request:")
    (source / "IntelligenceIntent.kt").write_text(header("agent") + "import dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity\ninternal class IntelligenceIntent private constructor() { companion object {\n" + classifiers + "\n} }\n")
    acceptance = function("agent/GitHubTaskAcceptanceScope.kt", "internal fun requiresNativeGitHubAcceptance(")
    (source / "GitHubTaskAcceptanceScope.kt").write_text(header("agent") + "import dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity\n" + acceptance + "\n")
    repository = function("github/GitHubWorkspaceClient.kt", "data class GitHubRepositoryContext(")
    (source / "GitHubRepositoryContext.kt").write_text(header("github") + repository + "\n")
    research_hash = single("research/ResearchEvidence.kt", "fun researchHash(text:")
    (source / "ResearchHash.kt").write_text(header("research") + "import java.security.MessageDigest\n" + research_hash + "\n")

    test_body = read(TEST)
    methods = []
    for case in CASES:
        method = block(test_body, "    @Test fun " + case + "(")
        methods.append(method)
        manifest["test_slices"].append({"path": TEST, "case": case, "source_sha256": manifest["source_sha256"][TEST], "declaration_sha256": sha(method.encode())})
    helper = selected(TEST, "user", lambda value: next(line for line in value.splitlines() if "private fun user(id:" in line))
    wrapper = test_body[:test_body.index("class TaskRecoveryActionTest {")] + "class TaskRecoveryActionTest {\n" + helper + "\n" + "\n".join(methods) + "\n}\n"
    (source / "TaskRecoveryActionTest.kt").write_text(wrapper)
    manifest["test_wrapper_sha256"] = sha(wrapper.encode())

    fixtures = recipe.parent / "fixtures" / "task_recovery_controls"
    for path in sorted(fixtures.glob("*.kt")):
        raw = path.read_bytes()
        (source / path.name).write_bytes(raw)
        manifest["boundary_ports"].append({"path": str(path.relative_to(recipe.parents[2])), "sha256": sha(raw)})

    pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
    names = ["kotlin-compiler-embeddable-2.4.20.jar", "kotlin-stdlib-2.4.20.jar", "kotlin-reflect-1.6.10.jar",
             "kotlin-script-runtime-2.4.20.jar", "kotlinx-coroutines-core-jvm-1.11.0.jar",
             "kotlinx-serialization-core-jvm-1.11.0.jar", "kotlinx-serialization-json-jvm-1.11.0.jar",
             "annotations-23.0.0.jar", "junit-4.13.2.jar", "hamcrest-core-1.3.jar"]
    jars = [args.dependencies / name for name in names]
    for path in jars:
        if sha(path.read_bytes()) != pins[path.name]:
            raise ValueError("Pinned dependency mismatch: " + path.name)
    manifest["dependencies"] = {path.name: pins[path.name] for path in jars}
    manifest["compiler_input_sha256"] = {path.name: sha(path.read_bytes()) for path in source.glob("*.kt")}
    classpath = ":".join(map(str, jars))
    command = ["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
               "-jvm-target", "17", "-classpath", classpath, "-d", str(output / "tests.jar")] + list(map(str, sorted(source.glob("*.kt"))))
    manifest["commands"].append(command)
    result = subprocess.run(command, capture_output=True, text=True, timeout=180)
    (output / "compile.log").write_text(result.stdout + result.stderr)
    manifest["compile_exit"] = result.returncode
    if result.returncode == 0:
        command = ["java", "-Xmx256m", "-cp", str(output / "tests.jar") + ":" + classpath,
                   "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryActionTest"]
        manifest["commands"].append(command)
        result = subprocess.run(command, capture_output=True, text=True, timeout=60)
        (output / "junit.log").write_text(result.stdout + result.stderr)
        manifest["test_exit"] = result.returncode
        manifest["test_count_verified"] = "OK (4 tests)" in result.stdout
    print(result.stdout + result.stderr)
    unchanged = all(sha((root / path).read_bytes()) == pin for path, pin in manifest["source_sha256"].items())
    unchanged = unchanged and sha(recipe.read_bytes()) == manifest["runner_sha256"]
    unchanged = unchanged and all(sha((recipe.parents[2] / row["path"]).read_bytes()) == row["sha256"] for row in manifest["boundary_ports"])
    unchanged = unchanged and sha(planning_path.read_bytes()) == manifest["planning_scope"]["receipt_sha256"]
    unchanged = unchanged and all(sha((source / name).read_bytes()) == pin for name, pin in manifest["compiler_input_sha256"].items())
    manifest["inputs_unchanged"] = unchanged
    manifest["status"] = "PASSED" if manifest["compile_exit"] == 0 and manifest.get("test_exit") == 0 and manifest.get("test_count_verified") and unchanged else "FAILED"
    manifest["log_sha256"] = {path.name: sha(path.read_bytes()) for path in output.glob("*.log")}
    (output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
    return 0 if manifest["status"] == "PASSED" else 1


if __name__ == "__main__":
    raise SystemExit(main())
