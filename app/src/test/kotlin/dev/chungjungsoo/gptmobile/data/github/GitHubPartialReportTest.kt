package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPartialReportTest {
    private fun call(id: String, page: Int) = ProviderEvent.ToolCall(
        id,
        "github_ci",
        buildJsonObject {
            put("action", "workflows")
            put("page", page)
        }
    )

    private fun result(id: String, page: Int) = AgentToolResult(
        id,
        ToolResultContent.Json(
            buildJsonObject {
                put("page", page)
                put("total_count", 57)
                put("workflows", JsonArray(((page - 1) * 30 + 1..minOf(page * 30, 57)).map { buildJsonObject { put("id", it) } }))
                put(
                    "pagination_progress",
                    buildJsonObject {
                        put("unique_records_observed", if (page == 1) 30 else 57)
                        put("complete", page == 2)
                    }
                )
            }
        ),
        false
    )

    @Test fun compactLogEvidenceRemainsCitableAfterSourcePayloadEviction() {
        val head = "a".repeat(40)
        val args = buildJsonObject {
            put("action", "logs")
            put("run_id", 7)
            put("run_attempt", 2)
            put("job_id", 9)
            put("expected_head_sha", head)
        }
        val source = buildJsonObject {
            put("run_id", 7)
            put("run_attempt", 2)
            put("job_id", 9)
            put("head_sha", head)
            put("total_lines", 900)
            put("failure_signal_scope", "CAPTURED_LOG_ONLY")
            put(
                "failure_signal_locations",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("category", "CODE")
                            put("line", 450)
                        }
                    )
                )
            )
        }
        val summary = GitHubSemanticSummary.from("github_ci", args, source)
        val receipt = buildJsonObject {
            put("receipt_id", "compact-log")
            put("trusted", true)
            put("success", true)
            put("tool", "github_ci")
            put("arguments", args)
            put("semantic_summary", summary)
            put("source_result_sha256", summary.getValue("source_result_sha256"))
        }
        val rendered = GitHubPartialReport.fromReceipts(mapOf("compact-log" to receipt))
        assertTrue(rendered, rendered.contains("run 7, attempt 2, job 9"))
        assertTrue(rendered.contains("CODE at line 450"))
        assertTrue(rendered.contains(head))
        assertTrue(rendered.contains("not a proven cause"))
        assertFalse(GitHubPartialReport.fromReceipts(mapOf("bad-digest" to JsonObject(receipt + ("source_result_sha256" to JsonPrimitive("b".repeat(64)))))).contains("line 450"))
        assertFalse(GitHubPartialReport.fromReceipts(mapOf("bad-attempt" to JsonObject(receipt + ("arguments" to JsonObject(args + ("run_attempt" to JsonPrimitive(3))))))).contains("line 450"))
    }

    @Test fun revisionComparisonRequiresCurrentExactWorkflowEventJobAndStepEvidence() {
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val now = 20_000L
        val review = buildJsonObject {
            put("base_sha", base)
            put("head_sha", head)
            put("repository", "owner/repo")
            put("binding", "selected")
        }
        fun run(revision: String, id: Long, attempt: Int = 1, event: String = "pull_request", conclusion: String = "failure") = buildJsonObject {
            put("id", id)
            put("head_sha", revision)
            put("run_attempt", attempt)
            put("workflow_id", 42)
            put("event", event)
            put("name", "CI")
            put("status", "completed")
            put("conclusion", conclusion)
        }
        fun receipt(args: JsonObject, data: JsonObject, binding: String = "selected") = buildJsonObject {
            put("tool", "github_ci")
            put("repository", "owner/repo")
            put("binding", binding)
            put("trusted", true)
            put("success", true)
            put("epoch", 1)
            put("observed_at_ms", now)
            put("arguments", args)
            put("result", data)
        }
        fun runs(revision: String, row: JsonObject) = receipt(
            buildJsonObject {
                put("action", "runs")
                put("commit_sha", revision)
            },
            buildJsonObject { put("workflow_runs", JsonArray(listOf(row))) }
        )
        fun jobs(revision: String, runId: Long, jobId: Long, binding: String = "selected") = receipt(
            buildJsonObject {
                put("action", "jobs")
                put("expected_head_sha", revision)
                put("run_id", runId)
                put("run_attempt", 1)
            },
            buildJsonObject {
                put("head_sha", revision)
                put("run_id", runId)
                put("run_attempt", 1)
                put(
                    "jobs",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", jobId)
                                put("run_id", runId)
                                put("run_attempt", 1)
                                put("head_sha", revision)
                                put("name", "android")
                                put("status", "completed")
                                put("conclusion", "failure")
                                put(
                                    "steps",
                                    JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put("name", "Compile")
                                                put("status", "completed")
                                                put("conclusion", "failure")
                                            }
                                        )
                                    )
                                )
                            }
                        )
                    )
                )
            },
            binding
        )
        val receipts = linkedMapOf(
            "base-run" to runs(base, run(base, 7)),
            "base-job" to jobs(base, 7, 70),
            "head-run" to runs(head, run(head, 8)),
            "head-job" to jobs(head, 8, 80)
        )
        fun report(rows: Map<String, JsonObject>) = GitHubPartialReport.compareCiFailures(review, rows, now, 1).orEmpty()
        val matched = report(receipts)
        assertTrue(matched.contains("1 matching failed"))
        assertTrue(matched.contains("base run 7 attempt 1 job 70"))
        assertTrue(matched.contains("head run 8 attempt 1 job 80"))
        assertTrue(matched.contains("do not establish a common cause"))
        assertTrue(matched.contains("Diagnostic signature comparison unavailable"))
        fun logs(revision: String, runId: Long, jobId: Long, message: String) = receipt(
            buildJsonObject {
                put("action", "logs")
                put("expected_head_sha", revision)
                put("run_id", runId)
                put("run_attempt", 1)
                put("job_id", jobId)
            },
            buildJsonObject {
                put("head_sha", revision)
                put("run_id", runId)
                put("run_attempt", 1)
                put("job_id", jobId)
                put("total_lines", 100)
                put(
                    "diagnostic_excerpts",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("line", 42)
                                put("start_offset", 0)
                                put("text", message)
                            }
                        )
                    )
                )
            }
        )
        val withLogs = receipts + mapOf(
            "base-log" to logs(base, 7, 70, "HTTP/2 503 private-example"),
            "head-log" to logs(head, 8, 80, "HTTP/1.1 503 different-private-example")
        )
        val signatures = report(withLogs)
        assertTrue(signatures.contains("HTTP_503"))
        assertTrue(signatures.contains("base line 42, receipt `base-log`"))
        assertTrue(signatures.contains("head line 42, receipt `head-log`"))
        assertFalse(signatures.contains("private-example"))
        val differentLogs = withLogs + ("head-log" to logs(head, 8, 80, "HTTP/2 429"))
        assertTrue(report(differentLogs).contains("No matching diagnostic signatures"))
        val wrongJob = withLogs + ("head-log" to logs(head, 8, 81, "HTTP/2 503"))
        assertTrue(report(wrongJob).contains("Diagnostic signature comparison unavailable"))
        val differentEvent = receipts + ("head-run" to runs(head, run(head, 8, event = "push")))
        assertTrue(report(differentEvent).contains("0 matching failed"))
        val rerun = receipts + ("head-rerun" to runs(head, run(head, 8, attempt = 2, conclusion = "success")))
        assertTrue(report(rerun).contains("0 matching failed"))
        val foreign = receipts + ("head-job" to jobs(head, 8, 80, binding = "other"))
        assertTrue(report(foreign).contains("0 matching failed"))
        assertTrue(report(foreign).contains("do not establish absence"))
        assertTrue(report(receipts - "base-run").contains("0 matching failed"))
    }

    @Test fun cachedFirstPageCannotReplaceTheCompleteWorkflowObservation() {
        val first = result("page-one", 1)
        val final = result("page-two", 2)
        val replay = first.copy(callId = "cached-one", sharedResult = true, dispatched = false)
        val observations = listOf(
            requireNotNull(GitHubPartialReport.observe(call("page-one", 1), first)),
            requireNotNull(GitHubPartialReport.observe(call("page-two", 2), final)),
            requireNotNull(GitHubPartialReport.observe(call("cached-one", 1), replay))
        )
        val report = GitHubPartialReport.render(observations)
        assertTrue(report, report.contains("57 (complete captured inventory)"))
        assertTrue(report.contains("receipt `page-two`"))
        assertFalse(report.contains("receipt `cached-one`"))

        val receipts = linkedMapOf<String, JsonObject>()
        for ((id, value) in listOf("page-one" to first, "page-two" to final, "cached-one" to replay)) {
            receipts[id] = buildJsonObject {
                put("receipt_id", id)
                put("tool", "github_ci")
                put("trusted", true)
                put("success", true)
                put("shared_result", value.sharedResult)
                put("dispatched", value.dispatched)
                put("arguments", call(id, if (id == "page-two") 2 else 1).arguments)
                put("result", (value.content as ToolResultContent.Json).value)
            }
        }
        assertTrue(GitHubPartialReport.fromReceipts(receipts).contains("57 (complete captured inventory)"))
    }

    @Test fun aNewLiveTraversalCanReplaceEarlierCompleteCoverage() {
        val observations = listOf(
            requireNotNull(GitHubPartialReport.observe(call("page-one", 1), result("page-one", 1))),
            requireNotNull(GitHubPartialReport.observe(call("page-two", 2), result("page-two", 2))),
            requireNotNull(GitHubPartialReport.observe(call("new-live-page-one", 1), result("new-live-page-one", 1)))
        )
        val report = GitHubPartialReport.render(observations)
        assertTrue(report, report.contains("30 (incomplete captured inventory)"))
        assertTrue(report.contains("receipt `new-live-page-one`"))
        assertFalse(report.contains("57 (complete captured inventory)"))
    }
}
