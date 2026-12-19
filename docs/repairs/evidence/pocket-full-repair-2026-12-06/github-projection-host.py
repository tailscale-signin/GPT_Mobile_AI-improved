#!/usr/bin/env python3
"""Exact REST projection excerpts joined to the independently built actual PR planner.

This is a host source test, not a Ktor/HTTP test. The request port returns a fixture
and records its route; the REST pagination metadata port returns no Link metadata.
The planner classpath must come from acceptance_binding_host.py's positive build.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess


def digest(value):
    return hashlib.sha256(value).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--jars", type=Path, required=True)
parser.add_argument("--planner-classes", type=Path, required=True)
parser.add_argument("--planner-receipt", type=Path, required=True)
parser.add_argument("--baseline", action="store_true")
parser.add_argument("--revision", help="Exact source revision for the projection control; planner remains the positive build")
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
source_path = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt"
revision = args.revision or ("HEAD" if args.baseline else None)
head = subprocess.check_output(["git", "rev-parse", revision or "HEAD"], cwd=args.repo, text=True).strip()
source = (
    subprocess.check_output(["git", "show", f"{revision}:{source_path}"], cwd=args.repo, text=True)
    if revision
    else (args.repo / source_path).read_text()
)
branch = next(line for line in source.splitlines() if line.lstrip().startswith('"list_open_pull_requests" -> pageResult'))
# Both complete contiguous functions, preserving their source text exactly.
helpers = source[source.index("    private fun project(value: JsonObject,") : source.index("    private suspend fun graphQlInspection(")]
fixture = r'''[{"number":11,"state":"open","created_at":"2026-12-01T10:00:00Z","updated_at":"2026-12-06T10:00:00Z"},{"number":12,"state":"open","created_at":"2026-12-05T10:00:00Z","updated_at":"2026-12-05T10:00:00Z"}]'''
body = '''package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

private class ExactOpenPullProjection {
    // Explicit host port: completed REST response; no real HTTP or credentials.
    var requested = ""
    private fun request(route: String): JsonElement {
        requested = route
        return Json.parseToJsonElement(FIXTURE)
    }
    // Explicit host port: the fixture has no Link metadata.
    private object restPagination {
        fun fields(value: JsonElement, page: Int, perPage: Int): JsonObject? = null
    }
    fun execute(): JsonObject {
        val root = "/repos/o/r"
        val pagination = "per_page=100&page=1"
        val page = 1
        val perPage = 100
        val action = "list_open_pull_requests"
        return when (action) {
BRANCH
            else -> error("Unexercised action")
        }
    }
HELPERS
    companion object { private const val FIXTURE = """FIXTURE_TEXT""" }
}

class GitHubOpenPullProjectionHostTest {
    @Test fun preservesCreationIdentityAndUpdatedOrder() {
        val projection = ExactOpenPullProjection()
        val result = projection.execute()
        val items = result.getValue("items").jsonArray
        assertEquals("/repos/o/r/pulls?state=open&sort=updated&direction=desc&per_page=100&page=1", projection.requested)
        assertEquals(JsonPrimitive("2026-12-01T10:00:00Z"), items[0].jsonObject["created_at"])
        assertEquals(JsonPrimitive("2026-12-05T10:00:00Z"), items[1].jsonObject["created_at"])
        assertEquals(JsonPrimitive("2026-12-06T10:00:00Z"), items[0].jsonObject["updated_at"])
        assertEquals(JsonPrimitive(false), result["has_more"])
    }

    @Test fun actualPlannerSelectsNewestCreatedDespiteUpdatedSort() {
        val tool = GitHubOperationTool.definition("github_pr").copy(
            name = "github_pr__connection", githubSelectedRepository = "o/r", githubSelectedRef = "main"
        )
        val receipt = buildJsonObject {
            put("tool", tool.name)
            put("repository", "o/r")
            put("binding", "accepted-task")
            put("trusted", true)
            put("success", true)
            put("verification_eligible", true)
            put("arguments", buildJsonObject { put("action", "list"); put("state", "open"); put("per_page", 100); put("page", 1); put("verify_live", true) })
            put("result", ExactOpenPullProjection().execute())
        }
        val plan = requireNotNull(GitHubReviewComparison.plan("Review the latest PR", listOf(tool), mapOf("inventory" to receipt)))
        assertEquals(plan.checkpoint.toString(), JsonPrimitive(12), plan.nextCall?.arguments?.get("pull_number"))
    }
}
'''.replace("BRANCH", branch).replace("HELPERS", helpers).replace("FIXTURE_TEXT", fixture)
test_path = args.out / "GitHubOpenPullProjectionHostTest.kt"
test_path.write_text(body)
classes = args.out / "classes"
classes.mkdir(exist_ok=True)
jars = sorted(args.jars.glob("*.jar"))
jar_cp = os.pathsep.join(str(p) for p in jars)
compile_cp = os.pathsep.join([str(args.planner_classes), jar_cp])
command = ["java", "-Xmx512m", "-cp", jar_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", f"-Xfriend-paths={args.planner_classes}", "-classpath", compile_cp, "-d", str(classes), str(test_path)]
compiled = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
(args.out / "compile.log").write_text(compiled.stdout)
test = None
if compiled.returncode == 0:
    test = subprocess.run(["java", "-cp", os.pathsep.join([str(classes), compile_cp]), "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.github.GitHubOpenPullProjectionHostTest"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (args.out / "tests.log").write_text(test.stdout)
receipt = {
    "scope": "Exact list_open_pull_requests branch and complete project/pageResult source excerpts; actual GitHubReviewComparison planner from positive host classpath.",
    "baseline_projection": revision is not None,
    "projection_revision": revision,
    "head": head,
    "source": source_path,
    "source_sha256": digest(source.encode()),
    "branch_sha256": digest(branch.encode()),
    "helpers_sha256": digest(helpers.encode()),
    "harness_sha256": digest(Path(__file__).read_bytes()),
    "compiled_test_sha256": digest(body.encode()),
    "planner_receipt_sha256": digest(args.planner_receipt.read_bytes()),
    "ports": ["request returns static REST array and records URL; no HTTP", "restPagination.fields returns null for no-Link metadata"],
    "limitations": "No Ktor, real GitHub responses, Link pagination, Android, credentials or write dispatch. The separately built planner host has its own explicit port limitations.",
    "compile_exit": compiled.returncode,
    "test_exit": None if test is None else test.returncode,
    "jars": {p.name: digest(p.read_bytes()) for p in jars},
}
(args.out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
print(json.dumps({"compile_exit": compiled.returncode, "test_exit": receipt["test_exit"], "baseline_projection": revision is not None,
    "projection_revision": revision, "receipt": str(args.out / "receipt.json")}))
print(compiled.stdout if compiled.returncode else test.stdout)
raise SystemExit(compiled.returncode if compiled.returncode else test.returncode)
