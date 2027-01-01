#!/usr/bin/env python3
"""Reproduce the 13 retained GitHubCriterionIncrementalTest cases on real Kotlin owners.

Native source-window and issue-write/readback acceptance, continuity, receipt fingerprints,
immutable-read classification and receipt-state logic are executed from production sources.
Whole acceptance/request/intent owners compile unchanged. Exact source slices isolate these
paths from full EvidenceBook, Android and GitHub transport. No device/process-death, remote
transport, comparison traversal, semantic implementation proof, repository lifecycle,
native alias translation, approval UI/agent envelopes or reconciliation recovery is qualified.
Unused ports fail on unexpected calls; the two invoked absence ports are domain-guarded.
"""

import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys


PINS = {
    "kotlin-compiler-embeddable-2.4.20.jar": "cf97161430683fb9af96dc6a7017ffae1fe8737b80d12eee11f2fe3e76f8ded8",
    "kotlin-stdlib-2.4.20.jar": "2226de463d309d4a5500a481320b3dea515a6981dcae1def531fbc158884e25f",
    "kotlin-reflect-1.6.10.jar": "3277ac102ae17aad10a55abec75ff5696c8d109790396434b496e75087854203",
    "kotlin-script-runtime-2.4.20.jar": "fc5a19df78be445d84e8352e0d01098a6a8181324aa50c6f7bf850338e81e1b4",
    "kotlinx-coroutines-core-jvm-1.11.0.jar": "d1d75aa01dffbb4d1c520e67e4c4e7f5f6174718e7cb4632412503f2f0e604fa",
    "kotlinx-serialization-core-jvm-1.11.0.jar": "f4a801c647d4351327cd9e1ac4113e2be9ea37a64ab0abae269c25a52e28f35d",
    "kotlinx-serialization-json-jvm-1.11.0.jar": "563a25b4eb5c9128ae9c2479f3d1a5c44dcd176112b91cf03682e906eba5c935",
    "annotations-23.0.0.jar": "7b0f19724082cbfcbc66e5abea2b9bc92cf08a1ea11e191933ed43801eb3cd05",
    "junit-4.13.2.jar": "8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3",
    "hamcrest-core-1.3.jar": "66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9",
}
BASE = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
TEST = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionIncrementalTest.kt"
WHOLE = [
    "github/GitHubCriterionIncremental.kt",
    "github/GitHubCollectionWindow.kt",
    "github/GitHubSettledAttempt.kt",
    "github/GitHubDesignRequest.kt",
    "model/UiDemoIntent.kt",
    "github/GitHubCriterionContinuity.kt",
    "github/GitHubCriterionAcceptance.kt",
    "github/GitHubOperationAcceptance.kt",
    "github/GitHubAcceptanceContract.kt",
    "github/GitHubAcceptanceKind.kt",
    "github/GitHubRequestMaterial.kt",
    "github/GitHubTaskIntent.kt",
    "github/GitHubReceiptLedger.kt",
    "github/GitHubRepositoryInput.kt",
    "github/GitHubEvidenceOrigin.kt",
    "github/GitHubOperationOutcome.kt",
    "github/GitHubPendingApproval.kt",
    "github/GitHubCapabilityRequest.kt",
    "agent/ReplayUtf8.kt",
]


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--fixtures", type=Path, default=Path(__file__).resolve().parent / "fixtures" / "criterion_incremental")
    parser.add_argument("--negative-control", choices=["mutable-is-immutable"], help="Mutate only the copied compiler input; a passing suite then fails this runner")
    parser.add_argument("--remaining-work", action="store_true", help="Also execute the complete remaining-work inventory owner and its portable regressions")
    args = parser.parse_args()
    root = args.repo.resolve()
    out = args.out.resolve()
    fixtures = args.fixtures.resolve()
    if root == out or root in out.parents:
        parser.error("--out must be outside the read-only source checkout")
    if out.exists() and any(out.iterdir()):
        parser.error("--out must be new or empty so no previous test receipt can survive this run")
    source = out / "source"
    source.mkdir(parents=True)
    started = datetime.datetime.now(datetime.timezone.utc).isoformat()
    source_revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    receipt = {
        "schema": "github.remaining-work-host.v1" if args.remaining_work else "github.criterion-incremental-host.v1",
        "scope": __doc__,
        "started_at": started,
        "source_revision": source_revision,
        "source_state": "Exact source-file and declaration hashes identify the executed checkout; production sources are never edited.",
        "runner_sha256": digest(Path(__file__).read_bytes()),
        "fixture_sha256": {},
        "boundary_ports": {},
        "source_sha256": {},
        "slice_sha256": {},
        "whole_files": [],
        "declaration_slices": [],
        "compiler_input_sha256": {},
        "dependencies": PINS,
        "commands": [],
        "logs": {},
        "test_cases": {},
        "negative_control": args.negative_control,
        "qualification_limits": [
            "The original 13 cases are run; no test is added to, removed from, or rewritten in that suite.",
            "GitHubTaskIntent is compiled as the real acceptance-contract dependency; the retained suite does not separately qualify all intent branches.",
            "Only source-window and native issue write/readback fixture domains execute.",
            "Repository-lifecycle absence uses the actual intent classifier, then a guarded no-operation boundary.",
            "Reconciliation absence is a declared port restricted to native source/issue fixture shapes without reconciliation evidence.",
            "Unexpected alias/traversal/semantic/approval/status/checklist/envelope port calls abort instead of returning a successful observation.",
            "Full EvidenceBook orchestration, Android persistence/UI, actual GitHub transport and live runtime qualification are not executed.",
        ],
    }
    observed_sources = {}
    remaining_test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRemainingWorkTest.kt"

    def observe(path, raw):
        identity = digest(raw)
        if path in observed_sources and observed_sources[path] != identity:
            raise ValueError("Source changed while constructing compiler input: " + path)
        observed_sources[path] = identity
        return identity

    def whole(path):
        raw = (root / path).read_bytes()
        observe(path, raw)
        (source / Path(path).name).write_bytes(raw)
        receipt["source_sha256"][path] = digest(raw)
        receipt["whole_files"].append({"path": path, "source_sha256": digest(raw), "compiled_sha256": digest(raw)})
        if path == TEST:
            names = re.findall(r"@Test\s+fun ([A-Za-z0-9_]+)\(", raw.decode())
            if len(names) != 13 or len(set(names)) != 13:
                raise ValueError("The retained criterion suite must contain exactly its existing 13 tests")
            receipt["test_cases"]["GitHubCriterionIncrementalTest"] = names
        elif path == remaining_test:
            names = re.findall(r"@Test\s+fun ([A-Za-z0-9_]+)\(", raw.decode())
            if not names or len(names) != len(set(names)):
                raise ValueError("Remaining-work regression identities must be nonempty and unique")
            receipt["test_cases"]["GitHubRemainingWorkTest"] = names

    def declaration(label, path, start, end=None):
        path = BASE + path
        raw = (root / path).read_bytes()
        observe(path, raw)
        text = raw.decode()
        if text.count(start) != 1:
            raise ValueError("Source declaration anchor is not unique: " + label)
        begin = text.index(start)
        finish = text.index(end, begin + len(start)) if end is not None else len(text)
        selected = text[begin:finish]
        receipt["slice_sha256"][label] = digest(selected.encode())
        receipt["declaration_slices"].append({
            "label": label, "path": path, "source_sha256": digest(raw),
            "start": start, "end_exclusive": end,
            "start_byte": len(text[:begin].encode()), "end_byte_exclusive": len(text[:finish].encode()),
            "compiled_sha256": digest(selected.encode()),
        })
        return selected

    def header(package="github"):
        return "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.json.*\n"

    def owner(name, declarations, package="github", imports="", extra=""):
        body = header(package) + imports + "internal object " + name + " {\n" + "\n".join(declarations) + extra + "\n}\n"
        (source / (name + ".kt")).write_text(body)

    for path in WHOLE:
        whole(BASE + path)
    whole(TEST)
    if args.remaining_work:
        whole(BASE + "github/GitHubRemainingWork.kt")
        whole(remaining_test)
        receipt["qualification_limits"].extend([
            "The whole remaining-work inventory/projection owner and all portable regressions execute against real criterion continuity and acceptance contracts.",
            "Exact normalizer and fixRemaining declarations execute; full TaskRecovery, EvidenceBook and ChatRepository wiring do not execute.",
            "Execution-ledger projections are declared inputs to the new owner; the Android persistence/restart and permission-owner regressions require the regular Android test lane.",
        ])

    owner("GitHubDesignVerification", [
        declaration("design_criterion_matcher", "github/GitHubDesignVerification.kt", "    private val marker", "    fun criteria("),
    ])
    owner("HtmlArtifactIntent", [
        declaration("artifact_patterns", "agent/HtmlArtifactIntent.kt", "    private val create =", "    private fun designGuidance("),
        declaration("artifact_requested", "agent/HtmlArtifactIntent.kt", "    fun requested(request:", "\n    fun instruction("),
    ], package="agent", imports="import dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial\n")
    owner("GitHubStatusEvidence", [
        declaration("settled_attempt_data", "github/GitHubStatusEvidence.kt", "    fun data(receipt:", "\n"),
    ])
    owner("GitHubRequestCompletion", [
        declaration("completion_intent", "github/GitHubRequestCompletion.kt", "    private val question", "    /** Only explicit work"),
        declaration("criterion_id", "github/GitHubRequestCompletion.kt", "    fun id(requirement", "\n\n"),
        declaration("criterion_assessment", "github/GitHubRequestCompletion.kt", "    internal data class Assessment", "\n\n"),
        declaration("section_title", "github/GitHubRequestCompletion.kt", "    private val sectionHeading", "\n\n"),
    ], extra="""
    fun requirements(task: String): List<String> = CriterionHostPorts.unavailable("request requirement projection")
    fun engineeringAcceptance(acceptance: JsonObject, receipts: Map<String, JsonObject>, expectedRepository: String? = null, requireLatestHead: Boolean = true, expectedHeadSha: String? = null): Assessment = CriterionHostPorts.unavailable("semantic engineering acceptance")
""")
    owner("GitHubEvidencePolicy", [
        declaration("evidence_max_age", "github/GitHubEvidencePolicy.kt", "    const val MAX_AGE_MS", "\n"),
        declaration("immutable_policy", "github/GitHubEvidencePolicy.kt", "    fun immutable(", "    private fun historicalReview"),
        declaration("evidence_string", "github/GitHubEvidencePolicy.kt", "    internal fun JsonObject.string", "\n"),
    ], imports="import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n")
    owner("GitHubExecutionLedger", [
        declaration("receipt_state_enum", "github/GitHubExecutionLedger.kt", "    enum class ReceiptState", "\n"),
        declaration("receipt_state", "github/GitHubExecutionLedger.kt", "    fun receiptState(", "    fun observationKind("),
        declaration("rejected_approval", "github/GitHubExecutionLedger.kt", "    private fun isRejectedApprovalReceipt", "\n\n"),
        declaration("execution_text", "github/GitHubExecutionLedger.kt", "    private fun JsonObject.text(key:", "\n"),
    ], imports="import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope\n", extra="\n    fun reconciledReceiptIds(receipts: Map<String, JsonObject>): Set<String> = CriterionHostPorts.absentReconciliations(receipts)\n")
    owner("GitHubReviewComparison", [
        declaration("comparison_only", "github/GitHubReviewComparison.kt", "    fun comparisonOnly(", "\n\n"),
    ])
    owner("ToolResultEnvelope", [
        declaration("unknown_codes", "agent/ToolResultEnvelope.kt", "    val unknownOutcomeCodes", "\n"),
    ], package="agent")
    owner("GitHubAcceptanceLedger", [
        declaration("acceptance_state", "github/GitHubAcceptanceLedger.kt", "    enum class State", "\n"),
    ])
    owner("GitHubTaskContinuity", [
        declaration("workspace_header", "github/GitHubTaskContinuity.kt", "    private val workspaceHeader", "\n"),
        declaration("original_request", "github/GitHubTaskContinuity.kt", "    fun request(text:", "\n"),
    ] + ([
        declaration("whole_turn_normalizer", "github/GitHubTaskContinuity.kt", "    private fun normalized(text:", "\n\n"),
        declaration("fix_remaining_control", "github/GitHubTaskContinuity.kt", "    fun fixRemaining(text:", "\n\n"),
    ] if args.remaining_work else []))
    owner("GitHubSemanticSummary", [
        declaration("result_unwrap", "github/GitHubSemanticSummary.kt", "    internal fun data(", "\n\n"),
    ])
    owner("GitHubEvidenceBook", [
        declaration("request_digest", "github/GitHubEvidenceBook.kt", "        fun digest(value:", "\n"),
    ], imports="import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\n")
    owner("GitHubPolicyReadRecovery", [
        declaration("authority_field", "github/GitHubPolicyReadRecovery.kt", "    const val AUTHORITY", "\n"),
    ])
    owner("GitHubRepresentativeScope", [
        declaration("integration_sample", "github/GitHubRepresentativeScope.kt", "    private val selection =", "\n\n"),
    ])
    modes = declaration("execution_mode_markers", "github/GitHubIntegrationExecutionMode.kt", "internal enum class GitHubIntegrationExecutionMode(", "\n    /** The native")
    (source / "GitHubIntegrationExecutionMode.kt").write_text(header() + modes + "}\n")
    owner("GitHubIntegrationTestMode", [
        declaration("integration_marker", "github/GitHubIntegrationTestMode.kt", "        private val marker =", "\n"),
        declaration("integration_metadata", "github/GitHubIntegrationTestMode.kt", "        fun metadataLine(", "\n\n"),
    ])
    owner("GitHubChecklistScope", [
        declaration("pagination_marker", "github/GitHubChecklistScope.kt", "    private val paginationSelection", "\n"),
        declaration("pagination_metadata", "github/GitHubChecklistScope.kt", "    fun paginationMetadataLine(", "\n"),
    ])
    owner("GitHubRepositoryLifecycle", [
        declaration("repository_lifecycle_intent", "github/GitHubRepositoryLifecycle.kt", "        fun intent(request:", "\n        fun capabilities("),
    ], imports="import java.util.Locale\n")
    owner("GitHubFixturePatchConsent", [
        declaration("fixture_consent_constants", "github/GitHubFixturePatchConsent.kt", "    const val POLICY", "\n    data class Authority"),
    ])
    owner("GitHubInspection", [
        declaration("issue_search_qualifier", "github/GitHubInspection.kt", "        val issueSearchQualifier", "\n"),
    ])
    owner("GitHubOperationTool", [
        declaration("immutable_read_classifier", "agent/tool/GitHubOperationTool.kt", "        val names =", "        fun nativeArguments("),
    ], package="agent.tool", imports="import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\nimport dev.chungjungsoo.gptmobile.data.github.CriterionHostPorts\n", extra="\n    fun nativeArguments(name: String, arguments: JsonObject): JsonObject? = CriterionHostPorts.unavailable(\"native alias translation\")\n")
    (source / "GitHubOperationFamily.kt").write_text(header() + declaration("operation_family", "github/GitHubOperationFamily.kt", "internal fun String.githubOperationFamily()", "\ninternal fun String.isGatewayRepositoryTool"))

    for file in sorted(fixtures.glob("*.kt")):
        raw = file.read_bytes()
        receipt["fixture_sha256"][file.name] = digest(raw)
        if file.is_relative_to(root):
            path = str(file.relative_to(root))
            receipt["boundary_ports"][path] = digest(raw)
            observed_sources[path] = digest(raw)
        if (source / file.name).exists():
            raise ValueError("Fixture cannot replace production compiler input: " + file.name)
        (source / file.name).write_bytes(raw)
    if set(receipt["fixture_sha256"]) != {"AgentPorts.kt", "GitHubPorts.kt", "CriterionHostMain.kt"}:
        raise ValueError("Unexpected host fixture set")

    if args.negative_control:
        target = source / "GitHubEvidencePolicy.kt"
        before = target.read_text()
        original = "        var source = receipt"
        if before.count(original) != 1:
            raise ValueError("Negative-control mutation anchor changed")
        target.write_text(before.replace(original, "        return true\n" + original, 1))
        receipt["negative_control_mutation"] = {
            "compiler_input": target.name,
            "before_sha256": digest(before.encode()),
            "after_sha256": digest(target.read_bytes()),
            "description": "Copied immutable classifier treats all receipts as immutable, bypassing freshness/epoch eligibility; production remains unchanged.",
        }
    receipt["compiler_input_sha256"] = {p.name: digest(p.read_bytes()) for p in sorted(source.glob("*.kt"))}
    jars = []
    for name, pin in PINS.items():
        jar = args.dependencies.resolve() / name
        if digest(jar.read_bytes()) != pin:
            raise ValueError("Pinned dependency mismatch: " + name)
        jars.append(jar)
    classpath = os.pathsep.join(str(jar) for jar in jars)

    def run(label, command, timeout=180):
        receipt["commands"].append({"label": label, "argv": command, "cwd": str(out)})
        with (out / (label + ".log")).open("wb") as log:
            result = subprocess.run(command, cwd=out, stdout=log, stderr=subprocess.STDOUT, timeout=timeout, check=False)
        raw = (out / (label + ".log")).read_bytes()
        receipt["logs"][label + ".log"] = {"sha256": digest(raw), "exit": result.returncode}
        return result.returncode, raw.decode(errors="replace")

    run("java-version", ["java", "-version"], 30)
    compile_command = ["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-nowarn", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(out / "criterion-tests.jar"), *[str(p) for p in sorted(source.glob("*.kt"))]]
    compile_exit, compile_log = run("compile", compile_command)
    receipt["compile_exit"] = compile_exit
    test_exit = None
    test_log = ""
    if compile_exit == 0:
        receipt["compiled_artifact_sha256"] = digest((out / "criterion-tests.jar").read_bytes())
        test_exit, test_log = run("junit", ["java", "-Xmx256m", "-cp", str(out / "criterion-tests.jar") + os.pathsep + classpath, "dev.chungjungsoo.gptmobile.data.github.CriterionHostMain", *(["remaining-work"] if args.remaining_work else [])], 90)
    receipt["test_exit"] = test_exit
    receipt["test_output"] = test_log
    receipt["source_stable"] = all(digest((root / path).read_bytes()) == sha for path, sha in observed_sources.items())
    receipt["compiler_inputs_stable"] = all(digest((source / path).read_bytes()) == sha for path, sha in receipt["compiler_input_sha256"].items())
    receipt["source_inputs_sha256"] = observed_sources
    names = [name for tests in receipt["test_cases"].values() for name in tests]
    started_tests = re.findall(r"^TEST_STARTED (\S+)$", test_log, re.MULTILINE)
    finished_tests = re.findall(r"^TEST_FINISHED (\S+)$", test_log, re.MULTILINE)
    failed_tests = re.findall(r"^TEST_FAILED (\S+)$", test_log, re.MULTILINE)
    complete = sorted(started_tests) == sorted(names) and sorted(finished_tests) == sorted(names) and "TEST_IGNORED" not in test_log
    receipt["executed_tests"] = {"started": started_tests, "finished": finished_tests, "failed": failed_tests, "all_declared_executed_without_skips": complete}
    receipt["completed_at"] = datetime.datetime.now(datetime.timezone.utc).isoformat()
    success = compile_exit == 0 and complete and receipt["source_stable"] and receipt["compiler_inputs_stable"] and ((test_exit != 0 and bool(failed_tests)) if args.negative_control else test_exit == 0)
    receipt["result"] = "EXPECTED_NEGATIVE_CONTROL_FAILURE" if success and args.negative_control else "PASS" if success else "FAIL"
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(json.dumps({"result": receipt["result"], "compile_exit": compile_exit, "test_exit": test_exit, "executed": len(finished_tests), "failed": failed_tests, "receipt": str(out / "receipt.json")}, indent=2))
    if not success:
        print(compile_log if compile_exit else test_log, file=sys.stderr)
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
