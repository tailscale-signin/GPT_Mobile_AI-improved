package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiObservationReportTest {
    private val head = "a".repeat(40)
    private val task = GitHubWorkflowPreset.selected("diagnose_ci").prompt()
    private val now = 10_000L

    private fun run(id: Int, conclusion: String = "success", status: String = "completed", attempt: Int = 1, sha: String = head) = buildJsonObject {
        put("id", id)
        put("run_attempt", attempt)
        put("head_sha", sha)
        put("status", status)
        put("conclusion", conclusion)
    }

    private fun receipt(id: String, action: String, data: JsonObject, sourceHead: String? = null, headObservation: Boolean = false) = buildJsonObject {
        put("receipt_id", id)
        put("tool", if (headObservation) "github_context" else "github_ci")
        put(
            "arguments",
            buildJsonObject {
                put("action", action)
                if (action == "runs") put("commit_sha", head)
            }
        )
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("observed_at_ms", now - 10)
        put("epoch", 2L)
        put("source_head_sha", sourceHead?.let(::JsonPrimitive) ?: JsonNull)
        put("head_observation", headObservation)
        put("result", buildJsonObject { put("data", data) })
    }

    private fun evidence(runs: List<JsonObject>, returned: Int = runs.size, more: Boolean = false) = linkedMapOf(
        "head" to receipt("head", "status", buildJsonObject { put("commit_sha", head) }, head, true),
        "runs" to receipt(
            "runs",
            "runs",
            buildJsonObject {
                put("workflow_runs", JsonArray(runs))
                put("returned", returned)
                put("has_more", more)
            }
        )
    )

    @Test fun signedApkSizeFailureSurvivesLogPagingAndLowContextWithoutCreditingANewerBuild() {
        val failedRun = run(17, "failure")
        val rows = listOf(
            "\"budget_class\": \"universal\",",
            "\"bytes\": 253719782,",
            "\"budget_bytes\": 241172480,",
            "\"passed\": false,"
        ).mapIndexed { index, value ->
            buildJsonObject {
                put("line", 3843 + index)
                put("start_offset", 0)
                put("text", "2026-11-24T14:11:06.2352673Z       $value")
            }
        }
        val identity = buildJsonObject {
            put("head_sha", head)
            put("run_id", 17)
            put("run_attempt", 1)
            put("job_id", 29)
        }
        val logs = JsonObject(identity + ("excerpts" to JsonArray(rows)))
        fun args(action: String) = buildJsonObject {
            put("action", action)
            put("run_id", 17)
            put("run_attempt", 1)
            put("expected_head_sha", head)
            if (action == "logs") put("job_id", 29)
        }
        val gate = requireNotNull(GitHubCiSizeGate.observation(args("logs"), logs))
        assertEquals(JsonPrimitive(12547302), gate["over_budget_bytes"])
        val summary = GitHubSemanticSummary.from("github_ci", args("logs"), logs)
        assertEquals(gate, GitHubSemanticSummary.bounded(summary, 850)["apk_size_failure"])
        val job = buildJsonObject {
            put("id", 29)
            put("status", "completed")
            put("conclusion", "failure")
            put("run_attempt", 1)
        }
        val jobs = JsonObject(
            identity + buildJsonObject {
                put("jobs", JsonArray(listOf(job)))
                put("has_more", false)
                put("total_count", 1)
                put("page", 1)
            }
        )
        val receipts = evidence(listOf(failedRun))
        receipts["jobs"] = JsonObject(receipt("jobs", "jobs", jobs, head) + ("arguments" to args("jobs")))
        receipts["logs"] = JsonObject(receipt("logs", "logs", buildJsonObject {}, head) + mapOf("arguments" to args("logs"), "semantic_summary" to summary))
        val (answer, report) = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2))
        assertTrue(answer.contains("3843–3846") && answer.contains("12547302") && answer.contains("253719782") && answer.contains("241172480"))
        assertEquals(JsonPrimitive(false), report["new_test_execution_verified"])
        assertEquals(JsonPrimitive("OBSERVED_PACKAGING_FAILURE"), report["observation_state"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(true), report["partial"])
        assertEquals(JsonPrimitive(true), report["resume_required"])
        val remaining = requireNotNull(report["remaining_requirements"] as? JsonArray)
        assertEquals(1, remaining.size)
        val repair = remaining.single() as JsonObject
        assertEquals(JsonPrimitive(GitHubWorkflowPreset.selected("diagnose_ci").acceptance.last()), repair["requirement"])
        assertEquals(JsonPrimitive("PENDING"), repair["status"])
        assertEquals(JsonPrimitive("NOT_TESTED"), repair["acceptance_state"])
        val requirements = (report.getValue("requirements") as JsonArray).filterIsInstance<JsonObject>()
        assertTrue(requirements.filter { it["id"] != repair["id"] }.all { it["status"] == JsonPrimitive("PASSED") })
        val checkpoint = GitHubExecutionLedger.attach(GitHubAcceptanceLedger.attach(report, receipts), receipts)
        val execution = checkpoint.getValue("execution_ledger") as JsonObject
        assertEquals(JsonPrimitive("INCOMPLETE"), execution["requested_task"])
        assertEquals(JsonPrimitive(1), execution["remaining_criteria"])
        assertTrue(answer.contains("A specific repair recommendation remains pending"))
        assertTrue(GitHubPartialReport.fromReceipts(receipts).contains("12547302"))
        assertNull(GitHubCiSizeGate.observation(JsonObject(args("logs") + ("run_attempt" to JsonPrimitive(2))), logs))
        assertNull(GitHubCiSizeGate.fromExcerpts(JsonArray(rows.drop(1))))
        assertNull(GitHubCiSizeGate.fromExcerpts(JsonArray(rows.mapIndexed { index, row -> if (index == 2) JsonObject(row + ("start_offset" to JsonPrimitive(2))) else row })))
        receipts["rerun"] = JsonObject(
            receipt("rerun", "run", run(17, status = "in_progress", attempt = 2), head) + (
                "arguments" to buildJsonObject {
                    put("action", "run")
                    put("run_id", 17)
                }
                )
        )
        assertNull(GitHubCiObservationReport.render(task, receipts, now, 2))
    }

    @Test fun capturedCheckSnapshotAndPendingJobSurviveIncompleteHistoryAndNoModelClaims() {
        val receipts = evidence(listOf(run(1)), returned = 12)
        val active = run(17, "", "in_progress")
        receipts["attempt"] = JsonObject(
            receipt("attempt", "run", active, head) +
                (
                    "arguments" to buildJsonObject {
                        put("action", "run")
                        put("run_id", 17)
                    }
                    )
        )
        receipts["logs"] = JsonObject(
            receipt(
                "logs",
                "logs",
                buildJsonObject {
                    put("status", "PENDING_LOG_AVAILABILITY")
                    put("job_id", 26)
                    put("run_id", 17)
                    put("head_sha", head)
                    put("job_status", "in_progress")
                    put("logs_available", false)
                },
                head
            ) + (
                "arguments" to buildJsonObject {
                    put("action", "logs")
                    put("job_id", 26)
                    put("run_attempt", 1)
                }
                )
        )
        val rows = (1..43).map { id ->
            run(
                id,
                if (id <= 24) {
                    "success"
                } else if (id <= 42) {
                    "skipped"
                } else {
                    ""
                },
                if (id == 43) "in_progress" else "completed"
            )
        }
        val raw = buildJsonObject {
            put("commit_sha", head)
            put("state", "RUNNING")
            put(
                "check_details",
                buildJsonObject {
                    put("total_count", 43)
                    put("check_runs", JsonArray(rows))
                }
            )
            put(
                "status_details",
                buildJsonObject {
                    put("total_count", 0)
                    put("statuses", JsonArray(emptyList()))
                }
            )
        }
        val args = buildJsonObject {
            put("action", "status")
            put("commit_sha", head)
        }
        val check = receipt("snapshot", "status", buildJsonObject { put("observationTruncated", true) }, head)
        receipts["snapshot"] = JsonObject(check + ("semantic_summary" to GitHubSemanticSummary.from("github_ci", args, raw)))
        val (text, report) = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2))
        assertTrue(text.contains("24 succeeded, 18 were skipped and 1 was still running"))
        assertTrue(text.contains("Logs for job `26` are pending"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("WAITING_FOR_CI"), report["observation_state"])
        assertEquals(JsonPrimitive(1), report["run_attempt"])
        val ids = report["evidence_receipt_ids"] as JsonArray
        assertTrue(listOf("attempt", "snapshot", "logs").all { JsonPrimitive(it) in ids })
        receipts["logs"] = JsonObject(receipts.getValue("logs") + ("trusted" to JsonPrimitive(false)))
        val withoutLogs = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2))
        assertEquals(JsonPrimitive("WAITING_FOR_CI"), withoutLogs.second["observation_state"])
        assertFalse(withoutLogs.first.contains("Logs for job"))
        assertFalse(withoutLogs.second.containsKey("logs_available"))
        val (partialText, partial) = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2, checkSnapshotOnly = true))
        assertTrue(partialText.contains("24"))
        assertEquals(JsonPrimitive("CHECK_SNAPSHOT_ONLY"), partial["observation_state"])
        assertEquals(JsonPrimitive(false), partial["completion_verified"])
        assertEquals(JsonArray(listOf(JsonPrimitive("snapshot"))), partial["evidence_receipt_ids"])
    }

    private fun runningSnapshot(operation: String = "github_context_inspect", sha: String = head): JsonObject {
        val args = buildJsonObject {
            put("action", if (operation == "github_ci") "status" else "checks")
            put("commit_sha", sha)
        }
        val raw = buildJsonObject {
            put("commit_sha", sha)
            put("state", "RUNNING")
            put(
                "check_details",
                buildJsonObject {
                    put("total_count", 3)
                    put("check_runs", JsonArray(listOf(run(1, "skipped", sha = sha), run(2, "", "in_progress", sha = sha), run(3, sha = sha))))
                }
            )
            put(
                "status_details",
                buildJsonObject {
                    put("total_count", 0)
                    put("statuses", JsonArray(emptyList()))
                }
            )
        }
        return JsonObject(
            receipt("snapshot", "checks", buildJsonObject { put("observationTruncated", true) }, sha) + mapOf(
                "tool" to JsonPrimitive(operation),
                "arguments" to args,
                "semantic_summary" to GitHubSemanticSummary.from(operation, args, raw)
            )
        )
    }

    @Test fun exactRevisionRunningChecksDoNotRequireAnAbsentLogProbe() {
        val receipts = evidence(listOf(run(17, "skipped"), run(18, "", "queued", attempt = 2), run(19)))
        receipts["snapshot"] = runningSnapshot()
        receipts["failure"] = receipt(
            "failure",
            "failure",
            buildJsonObject {
                put("status", "no_failed_run")
                put("head_sha", head)
                put("commit_checks_state", "RUNNING")
            },
            head
        )
        val (text, report) = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2))
        assertEquals(JsonPrimitive("WAITING_FOR_CI"), report["observation_state"])
        assertEquals(JsonPrimitive(18), report["run_id"])
        assertEquals(JsonPrimitive(2), report["run_attempt"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(false), report["build_health_verified"])
        assertEquals(JsonPrimitive(false), report["new_test_execution_verified"])
        assertFalse(report.containsKey("pending_job_id"))
        assertFalse(report.containsKey("logs_available"))
        assertTrue(text.contains("workflow outcome remains open"))
        assertFalse(text.contains("Logs for job"))
        assertEquals(3, (report["remaining_requirements"] as JsonArray).size)
    }

    @Test fun runningSnapshotCanRemainPendingWithoutInventingAWorkflowIdentifier() {
        val receipts = evidence(emptyList()).apply { put("snapshot", runningSnapshot()) }
        val report = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2)).second
        assertEquals(JsonPrimitive("WAITING_FOR_CI"), report["observation_state"])
        assertFalse(report.containsKey("run_id"))
        assertFalse(report.containsKey("watch_tool"))
        assertEquals(JsonPrimitive("github_ci"), report["run_lookup_tool"])
        assertEquals(4, (report["remaining_requirements"] as JsonArray).size)
        val simple = requireNotNull(GitHubCiObservationReport.render("Diagnose CI failures", receipts, now, 2)).second
        assertEquals(1, (simple["remaining_requirements"] as JsonArray).size)
        receipts["snapshot"] = runningSnapshot("github_context_inspect__native")
        val scoped = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2)).second
        assertEquals(JsonPrimitive("github_ci__native"), scoped["run_lookup_tool"])
        assertFalse(scoped.containsKey("run_id"))
    }

    @Test fun pendingRunLookupPreservesTheReadFacadeConnection() {
        for ((operation, expectedLookup) in listOf(
            "github_ci" to "github_ci",
            "github_context" to "github_ci",
            "github_context_inspect" to "github_ci",
            "github_context__selected" to "github_ci__selected",
            "github_context_inspect__selected" to "github_ci__selected"
        )) {
            val receipts = evidence(emptyList()).apply { put("snapshot", runningSnapshot(operation)) }
            val report = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2)).second
            assertEquals(operation, JsonPrimitive(expectedLookup), report["run_lookup_tool"])
            assertEquals(JsonPrimitive("WAITING_FOR_CI"), report["observation_state"])
            assertEquals(JsonPrimitive(head), report["head_sha"])
            assertFalse(report.containsKey("run_id"))
            assertFalse(report.containsKey("run_attempt"))
            assertFalse(report.containsKey("pending_job_id"))
            assertFalse(report.containsKey("watch_tool"))
            assertEquals(JsonPrimitive(false), report["background_monitoring_registered"])
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertEquals(JsonPrimitive(false), report["build_health_verified"])
            assertEquals(JsonPrimitive(false), report["new_test_execution_verified"])
            assertEquals(4, (report["remaining_requirements"] as JsonArray).size)
        }
        for (operation in listOf("github_context_unlisted", "untrusted_github_context_inspect__selected")) {
            val receipts = evidence(emptyList()).apply { put("snapshot", runningSnapshot(operation)) }
            assertNull(operation, GitHubCiObservationReport.render(task, receipts, now, 2))
        }
    }

    @Test fun wrongRevisionStaleIncompleteAndFailedObservationsNeverBecomePendingSuccess() {
        val base = evidence(listOf(run(17, "", "in_progress")))
        for (snapshot in listOf(
            runningSnapshot(sha = "b".repeat(40)),
            JsonObject(runningSnapshot() + ("trusted" to JsonPrimitive(false))),
            JsonObject(runningSnapshot() + ("epoch" to JsonPrimitive(1))),
            JsonObject(runningSnapshot() + ("semantic_summary" to JsonObject((runningSnapshot().getValue("semantic_summary") as JsonObject) + ("check_inventory_complete" to JsonPrimitive(false)))))
        )) {
            assertNull(GitHubCiObservationReport.render(task, base + ("snapshot" to snapshot), now, 2))
        }
        assertNull(GitHubCiObservationReport.render(task, evidence(listOf(run(17, "failure"))) + ("snapshot" to runningSnapshot()), now, 2))
    }

    @Test fun sevenSuccessfulAndElevenSkippedRunsFinishOnlyTheBoundedDiagnosis() {
        val receipts = evidence((1..18).map { run(it, if (it <= 7) "success" else "skipped") })
        val (text, report) = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2))
        assertTrue(text.contains("No failed runs were observed in the returned set"))
        assertEquals(JsonPrimitive(18), report["returned_run_count"])
        assertEquals(JsonPrimitive(7), report["successful_run_count"])
        assertEquals(JsonPrimitive(11), report["skipped_run_count"])
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertEquals(JsonPrimitive(false), report["new_test_execution_verified"])
        assertEquals(JsonPrimitive(false), report["build_health_verified"])
        assertEquals(JsonPrimitive(false), report["full_history_verified"])
        val requirements = report["requirements"] as JsonArray
        assertEquals(4, requirements.size)
        assertEquals(3, requirements.filterIsInstance<JsonObject>().count { it["status"] == JsonPrimitive("NOT_APPLICABLE") && it["required"] == JsonPrimitive(false) })
        val ledger = GitHubAcceptanceLedger.snapshot(requirements)
        assertEquals(JsonPrimitive(true), ledger["completion_verified"])
    }

    @Test fun pendingFailedAndUnsuccessfulRunsRequireInvestigation() {
        for (outcome in listOf("failure", "cancelled", "timed_out", "action_required", "unknown")) {
            assertNull(GitHubCiObservationReport.render(task, evidence(listOf(run(1, outcome))), now, 2))
        }
        assertNull(GitHubCiObservationReport.render(task, evidence(listOf(run(1, "success", "in_progress"))), now, 2))
    }

    @Test fun emptyTruncatedUntrustedAndWrongRevisionResultsCannotProveAbsence() {
        assertNull(GitHubCiObservationReport.render(task, evidence(emptyList()), now, 2))
        assertNull(GitHubCiObservationReport.render(task, evidence(listOf(run(1)), returned = 18), now, 2))
        assertNull(GitHubCiObservationReport.render(task, evidence(listOf(run(1, sha = "b".repeat(40)))), now, 2))
        val untrusted = evidence(listOf(run(1))).apply { this["runs"] = JsonObject(getValue("runs") + ("verification_eligible" to JsonPrimitive(false))) }
        assertNull(GitHubCiObservationReport.render(task, untrusted, now, 2))
        assertNull(GitHubCiObservationReport.render(task, evidence(listOf(run(1))), now, 3))
    }

    @Test fun anExactCompleteEmptyFailureQueryFinishesTheBoundedDiagnosisWithoutInventingPassingTests() {
        val receipts = evidence(emptyList())
        receipts["runs"] = JsonObject(
            receipt(
                "runs",
                "runs",
                buildJsonObject {
                    put("workflow_runs", JsonArray(emptyList()))
                    put("returned", 0)
                    put("total_count", 0)
                    put("page", 1)
                    put("has_more", false)
                    put("traversal_complete", true)
                },
                head
            ) + (
                "arguments" to buildJsonObject {
                    put("action", "runs")
                    put("head_sha", head)
                    put("status", "failure")
                }
                )
        )
        val (text, report) = requireNotNull(GitHubCiObservationReport.render(task, receipts, now, 2))
        assertTrue(text, text.contains("complete failure query returned no failed workflow runs"))
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertEquals(JsonPrimitive(true), report["failure_query_complete"])
        assertEquals(JsonPrimitive(false), report["build_health_verified"])
        assertEquals(JsonPrimitive(false), report["new_test_execution_verified"])
        assertFalse(report.containsKey("successful_run_count"))
        assertFalse(report.containsKey("skipped_run_count"))
        assertNull(GitHubCiObservationReport.render(task, receipts, now, 3))
    }

    @Test fun completeFailureQuerySurvivesSkippedFirstCheckPageButCannotHideContradictoryChecks() {
        val receipts = evidence(emptyList())
        val failureArgs = buildJsonObject {
            put("action", "runs")
            put("head_sha", head)
            put("status", "failure")
        }
        val empty = buildJsonObject {
            put("workflow_runs", JsonArray(emptyList()))
            put("total_count", 0)
            put("returned", 0)
            put("page", 1)
            put("has_more", false)
            put("complete", true)
        }
        receipts["runs"] = JsonObject(receipt("runs", "runs", empty) + ("arguments" to failureArgs))
        fun report(status: String, conclusion: String, hasMore: Boolean = true, page: Int = 1): Pair<String, JsonObject>? {
            val data = buildJsonObject {
                put("state", "UNKNOWN")
                put("commit_sha", head)
                put("page", page)
                put("has_more", hasMore)
                put("checks", 1000)
                put("statuses", 0)
                put(
                    "check_details",
                    buildJsonObject {
                        put("total_count", 1000)
                        put("check_runs", JsonArray((1..100).map { run((page - 1) * 100 + it, conclusion, status) }))
                    }
                )
                put(
                    "status_details",
                    buildJsonObject {
                        put("total_count", 0)
                        put("state", "pending")
                        put("statuses", JsonArray(emptyList()))
                    }
                )
            }
            receipts["checks-$page"] = JsonObject(receipt("checks", "checks", data, head) + ("tool" to JsonPrimitive("github_context_inspect__selected")))
            return GitHubCiObservationReport.render(task, receipts, now, 2)
        }
        val (text, result) = requireNotNull(report("completed", "skipped"))
        assertTrue(text.contains("check-run inventory is partial"))
        assertEquals(JsonPrimitive(true), result["failure_query_complete"])
        assertEquals(JsonPrimitive(false), result["build_health_verified"])
        assertEquals(JsonPrimitive(false), result["new_test_execution_verified"])
        assertNull(report("completed", "failure"))
        assertNull(report("in_progress", ""))
        assertNull(report("completed", "skipped", hasMore = false))
        assertNotNull(report("completed", "skipped"))
        for (page in 2..10) {
            val next = requireNotNull(report("completed", "skipped", hasMore = page < 10, page = page))
            assertEquals(JsonPrimitive(page == 10), (next.second["check_inventory"] as JsonObject)["complete"])
        }
        receipts.remove("runs")
        assertNull(report("completed", "skipped"))
    }

    @Test fun aReturnedPageCanBeReportedWithoutClaimingUnreturnedHistory() {
        val (text, report) = requireNotNull(GitHubCiObservationReport.render(task, evidence(listOf(run(1)), more = true), now, 2))
        assertEquals(JsonPrimitive(false), report["full_history_verified"])
        assertTrue(text.contains("Investigation incomplete"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
    }

    @Test fun staleWholeScopeDoesNotDisappearBehindANewerSingleWorkflowResult() {
        val receipts = evidence((1..27).map { run(it, if (it <= 12) "success" else "skipped") })
        val later = now + 180_000
        receipts["narrow"] = JsonObject(
            receipt(
                "narrow",
                "runs",
                buildJsonObject {
                    put("workflow_runs", JsonArray(listOf(run(1))))
                    put("returned", 1)
                    put("has_more", false)
                }
            ) + mapOf(
                "observed_at_ms" to JsonPrimitive(later - 10),
                "arguments" to buildJsonObject {
                    put("action", "runs")
                    put("commit_sha", head)
                    put("workflow_id", "release-build.yml")
                }
            )
        )
        val (text, report) = requireNotNull(GitHubCiObservationReport.render(task, receipts, later, 2))
        assertEquals(JsonPrimitive(27), report["returned_run_count"])
        assertEquals(JsonPrimitive(12), report["successful_run_count"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertTrue(text.contains("Snapshot needs refresh"))
        val tool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci")
        val refresh = requireNotNull(GitHubCiRunInventory.nextCall(listOf(tool), receipts, head, later))
        assertEquals(JsonPrimitive(head), refresh.arguments["commit_sha"])
        assertEquals(JsonPrimitive(1), refresh.arguments["page"])
        assertFalse("workflow_id" in refresh.arguments)
    }

    @Test fun aNewerAttemptOrSeparateFailedCheckPreventsTheNoFailureTerminal() {
        val newer = evidence(listOf(run(1), run(1, "failure", attempt = 2)))
        assertNull(GitHubCiObservationReport.render(task, newer, now, 2))
        val checks = evidence(listOf(run(1))).apply {
            put("checks", receipt("checks", "status", buildJsonObject { put("check_runs", JsonArray(listOf(run(2, "failure")))) }, head))
        }
        assertNull(GitHubCiObservationReport.render(task, checks, now, 2))
    }

    @Test fun aDiagnosisCannotSilentlySatisfyExtraChangesOrAnExhaustiveHistoryRequest() {
        val receipts = evidence(listOf(run(1)))
        assertNotNull(GitHubCiObservationReport.render("Diagnose CI failures", receipts, now, 2))
        assertFalse(GitHubCiObservationReport.matches(task + "\nFix the build and run new tests."))
        assertFalse(GitHubCiObservationReport.matches("Inspect all CI history for failures"))
        assertFalse(GitHubCiObservationReport.matches("Diagnose CI failures for run 20 attempt 2"))
    }

    @Test fun pendingLegacyStatusOrUnknownAggregatePreventsCompletionEvenWithNoCheckRuns() {
        for ((aggregate, legacyState) in listOf("RUNNING" to "pending", "PASSED" to "pending", "FAILED" to "error", "UNKNOWN" to "success")) {
            val receipts = evidence(listOf(run(1))).apply {
                put(
                    "status",
                    receipt(
                        "status",
                        "status",
                        buildJsonObject {
                            put("state", aggregate)
                            put(
                                "check_details",
                                buildJsonObject {
                                    put("check_runs", JsonArray(emptyList()))
                                    put("total_count", 0)
                                }
                            )
                            put(
                                "status_details",
                                buildJsonObject {
                                    put("state", legacyState)
                                    put("total_count", 1)
                                }
                            )
                        },
                        head
                    )
                )
            }
            assertNull("$aggregate / $legacyState", GitHubCiObservationReport.render(task, receipts, now, 2))
        }
    }
}
