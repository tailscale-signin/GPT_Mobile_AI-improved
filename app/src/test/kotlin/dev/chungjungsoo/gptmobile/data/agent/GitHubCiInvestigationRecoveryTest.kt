package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness
import kotlinx.serialization.json.JsonArray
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

class GitHubCiInvestigationRecoveryTest {
    private val head = "a".repeat(40)
    private val ci = "github_ci__selected"
    private val context = "github_context__selected"
    private val compactContext = "github_context_inspect__selected"
    private val tools = listOf("github_context", "github_ci").map { GitHubOperationTool.definition(it, it + "__selected") }

    // Provider fixtures isolate alias identity from the independently exercised native catalog.
    private val compactTools = tools.map { if (it.name == context) it.copy(name = compactContext) else it }
    private val scope = buildJsonObject {
        put("owner", "owner")
        put("repo", "repo")
        put("selected_ref", "main")
    }

    private fun observe(
        plan: GitHubCiInvestigationRecovery,
        call: ProviderEvent.ToolCall,
        data: JsonObject,
        error: Boolean = false,
        observedScope: JsonObject = scope,
        liveRead: Boolean = true,
        nativeProof: Boolean = false
    ) {
        plan.observe(
            AgentToolExchange(
                listOf(call),
                listOf(
                    AgentToolResult(
                        call.callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("schema", "github.operation.v1")
                                put("data", JsonObject(emptyMap()))
                            }
                        ),
                        error,
                        retainedContent = ToolResultContent.Json(data),
                        executionReceipt = buildJsonObject {
                            put("resource_context", observedScope)
                            if (nativeProof) {
                                put("schema", "github.dispatch.v1")
                                put("parent_result_successful", !error)
                                put("mutation_requests", 0)
                                put("requires_reconciliation", false)
                            }
                            if (liveRead) {
                                put("live_read_status", "PERFORMED")
                                put("live_read_performed", true)
                            }
                        }
                    )
                )
            )
        )
    }

    private fun seeded(task: String = "Diagnose CI failures"): GitHubCiInvestigationRecovery = GitHubCiInvestigationRecovery(task).also { plan ->
        observe(plan, ProviderEvent.ToolCall("workflows", ci, buildJsonObject { put("action", "workflows") }), buildJsonObject { put("total_count", 57) })
    }

    private fun pinned(): GitHubCiInvestigationRecovery = seeded().also { plan ->
        assertTrue(plan.activate(tools))
        val status = requireNotNull(plan.nextCall(tools))
        assertEquals(context, status.name)
        assertEquals(JsonPrimitive("main"), status.arguments["ref"])
        observe(plan, status, buildJsonObject { put("commit_sha", head) })
    }

    private fun run(id: Long = 4_000_000_001L, attempt: Int = 2, sha: String = head, conclusion: String = "failure") = buildJsonObject {
        put("id", id)
        put("run_attempt", attempt)
        put("head_sha", sha)
        put("status", "completed")
        put("conclusion", conclusion)
    }

    private val selectedTools = tools.map {
        it.copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
    }

    @Test fun freshDiagnosisBootstrapsExactStatusWithoutPriorModelCall() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        val status = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(context, status.name)
        assertEquals(JsonPrimitive("owner"), status.arguments["owner"])
        assertEquals(JsonPrimitive("repo"), status.arguments["repo"])
        assertEquals(JsonPrimitive("main"), status.arguments["ref"])
        assertEquals(JsonPrimitive(true), status.arguments["verify_live"])
        observe(plan, status, buildJsonObject { put("commit_sha", head) })
        val runs = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(ci, runs.name)
        assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
        assertEquals(JsonPrimitive(head), runs.arguments["commit_sha"])
    }

    @Test fun bootstrapRequiresLiveJobAndExactLiveLogEvidence() {
        for (liveJob in listOf(false, true)) {
            for (logMode in listOf("nonlive", "wrong-attempt", "exact")) {
                val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
                assertTrue(plan.bootstrap(selectedTools))
                observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
                observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
                val jobs = requireNotNull(plan.nextCall(selectedTools))
                assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
                val jobId = 5_000_000_002L
                observe(
                    plan,
                    jobs,
                    buildJsonObject {
                        put("run_id", 4_000_000_001L)
                        put("run_attempt", 2)
                        put("head_sha", head)
                        put("jobs", JsonArray(listOf(run(id = jobId))))
                    },
                    liveRead = liveJob
                )
                if (!liveJob) {
                    assertNull(plan.nextCall(selectedTools))
                    continue
                }
                val log = requireNotNull(plan.nextCall(selectedTools))
                assertEquals(JsonPrimitive("logs"), log.arguments["action"])
                assertEquals(JsonPrimitive(jobId), log.arguments["job_id"])
                observe(
                    plan,
                    log,
                    buildJsonObject {
                        put("run_id", 4_000_000_001L)
                        put("run_attempt", if (logMode == "wrong-attempt") 1 else 2)
                        put("head_sha", head)
                        put("job_id", jobId)
                        put("total_lines", 600)
                    },
                    liveRead = logMode != "nonlive"
                )
                val next = plan.nextCall(selectedTools)
                if (logMode == "exact") {
                    assertEquals(JsonPrimitive(401), next?.arguments?.get("start_line"))
                    assertEquals(JsonPrimitive(600), next?.arguments?.get("end_line"))
                } else {
                    assertNull(next)
                }
            }
        }
    }

    @Test fun onlyACompleteCurrentNativeSourceLetsGeneratedLaterWindowsReuseTheCapture() {
        for (mode in listOf("complete", "partial", "missing-digest", "unknown-job", "no-native-proof", "wrong-attempt")) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
            observe(
                plan,
                requireNotNull(plan.nextCall(selectedTools)),
                buildJsonObject {
                    put("run_id", 4_000_000_001L)
                    put("run_attempt", 2)
                    put("head_sha", head)
                    put("jobs", JsonArray(listOf(run(id = 5_000_000_002L))))
                }
            )
            val first = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive(true), first.arguments["verify_live"])
            observe(
                plan,
                first,
                buildJsonObject {
                    put("run_id", 4_000_000_001L)
                    put("run_attempt", if (mode == "wrong-attempt") 3 else 2)
                    put("head_sha", head)
                    put("job_id", 5_000_000_002L)
                    put("job_status", if (mode == "unknown-job") "unknown" else "completed")
                    put("total_lines", 600)
                    put("source_capture_complete", mode != "partial")
                    put("transport_complete", true)
                    put("log_complete", true)
                    if (mode != "missing-digest") put("source_sha256", "d".repeat(64))
                },
                nativeProof = mode != "no-native-proof"
            )
            val next = plan.nextCall(selectedTools)
            if (mode == "wrong-attempt") {
                assertNull(next)
            } else {
                assertEquals(JsonPrimitive(401), next?.arguments?.get("start_line"))
                assertEquals(mode, if (mode == "complete") null else JsonPrimitive(true), next?.arguments?.get("verify_live"))
            }
        }
    }

    @Test fun bootstrapRejectsLiveRunRowsFromAnotherRequestedRevision() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
        val runs = requireNotNull(plan.nextCall(selectedTools))
        observe(plan, runs, buildJsonObject { put("workflow_runs", JsonArray(emptyList())) })
        observe(
            plan,
            runs.copy(
                callId = "different-requested-revision",
                arguments = JsonObject(runs.arguments + ("commit_sha" to JsonPrimitive("b".repeat(40))))
            ),
            buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) }
        )
        val checks = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(context, checks.name)
        assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
        assertEquals(JsonPrimitive(head), checks.arguments["commit_sha"])
    }

    @Test fun bootstrapRejectsLiveJobRowsFromAnotherRequestedAttempt() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
        observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        val jobs = requireNotNull(plan.nextCall(selectedTools))
        observe(
            plan,
            jobs,
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("jobs", JsonArray(emptyList()))
            }
        )
        observe(
            plan,
            jobs.copy(
                callId = "different-requested-attempt",
                arguments = JsonObject(jobs.arguments + ("run_attempt" to JsonPrimitive(1)))
            ),
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("jobs", JsonArray(listOf(run(id = 5_000_000_002L))))
            }
        )
        assertNull(plan.nextCall(selectedTools))
    }

    @Test fun bootstrapDoesNotUseNonLiveSignalLocationsFromAnotherLogWindow() {
        for (liveSignal in listOf(false, true)) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
            val jobId = 5_000_000_002L
            observe(
                plan,
                requireNotNull(plan.nextCall(selectedTools)),
                buildJsonObject {
                    put("run_id", 4_000_000_001L)
                    put("run_attempt", 2)
                    put("head_sha", head)
                    put("jobs", JsonArray(listOf(run(id = jobId))))
                }
            )
            val log = requireNotNull(plan.nextCall(selectedTools))
            val identity = buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("job_id", jobId)
                put("total_lines", 900)
            }
            observe(plan, log, identity)
            val other = log.copy(
                callId = "additional-window",
                arguments = JsonObject(log.arguments + ("start_line" to JsonPrimitive(300)) + ("end_line" to JsonPrimitive(500)))
            )
            observe(
                plan,
                other,
                JsonObject(
                    identity + buildJsonObject {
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
                ),
                liveRead = liveSignal
            )
            val next = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive(if (liveSignal) 435 else 701), next.arguments["start_line"])
            assertEquals(JsonPrimitive(if (liveSignal) 465 else 900), next.arguments["end_line"])
        }
    }

    @Test fun shorthandDiagnosisStartsSelectedTargetBootstrap() {
        for (task in listOf("Diagnose CI", "Please investigate CI on the current branch.")) {
            val plan = GitHubCiInvestigationRecovery(task)
            assertTrue(plan.bootstrap(selectedTools))
            val status = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(context, status.name)
            assertEquals(JsonPrimitive("status"), status.arguments["action"])
            assertEquals(JsonPrimitive(true), status.arguments["verify_live"])
        }
        assertFalse(GitHubCiInvestigationRecovery("Explain CI").bootstrap(selectedTools))
    }

    @Test fun ciBootstrapAccessDenialUsesTheSamePreflightBlockerWithoutInventingDispatch() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        val call = requireNotNull(plan.nextCall(selectedTools))
        val failure = AgentToolResult(call.callId, ToolResultContent.Text("Denied"), true, errorCode = "PERMISSION_DENIED", dispatched = false)
        val exchange = AgentToolExchange(listOf(call), listOf(failure))
        val blocked = requireNotNull(GitHubCapabilityReadiness.probeFailure(exchange, call))
        assertEquals("BLOCKED", blocked.taskOutcome)
        assertEquals("PERMISSION_DENIED", blocked.errorCode)
        assertEquals(JsonPrimitive(false), blocked.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(true), blocked.failureDetails?.get("resume_from_checkpoint"))
        assertEquals(JsonPrimitive(false), blocked.failureDetails?.get("permission_bypass_allowed"))
        assertNull(GitHubCapabilityReadiness.probeFailure(exchange))
        assertNull(GitHubCapabilityReadiness.probeFailure(exchange, call.copy(callId = "different")))
        assertNull(GitHubCapabilityReadiness.probeFailure(exchange, call.copy(arguments = JsonObject(emptyMap()))))
        assertNull(GitHubCapabilityReadiness.probeFailure(exchange.copy(results = listOf(failure.copy(errorCode = "GITHUB_PRIMARY_RATE_LIMITED"))), call))
        assertNull(GitHubCapabilityReadiness.probeFailure(exchange.copy(results = listOf(failure.copy(sharedResult = true))), call))
    }

    @Test fun bootstrapRequiresExactSelectionAdmissionAndDiagnosisIntent() {
        assertFalse(GitHubCiInvestigationRecovery("Diagnose CI failures").bootstrap(tools))
        assertFalse(GitHubCiInvestigationRecovery("Diagnose CI failures").bootstrap(selectedTools) { false })
        assertFalse(GitHubCiInvestigationRecovery("Write a poem about CI failures").bootstrap(selectedTools))
        val mismatchedRef = selectedTools.map {
            if (it.name == ci) it.copy(githubSelectedRef = "other") else it
        }
        assertFalse(GitHubCiInvestigationRecovery("Diagnose CI failures").bootstrap(mismatchedRef))
        val otherConnection = selectedTools.map { it.copy(name = it.name.replace("__selected", "__other")) }
        assertFalse(GitHubCiInvestigationRecovery("Diagnose CI failures").bootstrap(selectedTools + otherConnection))
    }

    @Test fun bootstrapFailureOrForeignStatusDoesNotInventHeadOrReplayStatus() {
        for (error in listOf(true, false)) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            val status = requireNotNull(plan.nextCall(selectedTools))
            observe(
                plan,
                status,
                buildJsonObject { put("commit_sha", head) },
                error = error,
                observedScope = if (error) scope else JsonObject(scope + ("repo" to JsonPrimitive("other")))
            )
            assertNull(plan.nextCall(selectedTools))
            assertFalse(plan.bootstrap(selectedTools))
        }
    }

    @Test fun restoredExactTaskStatusAndRunResumeAtJobsWithoutRepeatingReads() {
        val original = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(original.bootstrap(selectedTools))
        val status = requireNotNull(original.nextCall(selectedTools))
        val revision = buildJsonObject {
            put("commit_sha", head)
            put("branch", "main")
        }
        observe(original, status, revision)
        val runs = requireNotNull(original.nextCall(selectedTools))
        val restored = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(restored, status, revision)
        observe(restored, runs, buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        assertTrue(restored.bootstrap(selectedTools))
        val jobs = requireNotNull(restored.nextCall(selectedTools))
        assertEquals(ci, jobs.name)
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(4_000_000_001L), jobs.arguments["run_id"])
    }

    @Test fun restoredForeignOrNonLiveStatusCannotPinTheSelectedBranch() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        val cached = ProviderEvent.ToolCall(
            "cached-status",
            context,
            buildJsonObject {
                put("action", "status")
                put("ref", "main")
            }
        )
        observe(plan, cached, buildJsonObject { put("commit_sha", head) })
        assertTrue(plan.bootstrap(selectedTools))
        assertEquals(JsonPrimitive(true), requireNotNull(plan.nextCall(selectedTools)).arguments["verify_live"])
    }

    @Test fun newerFailedOrUnverifiedStatusCannotFallBackToAnOlderHead() {
        for (failure in listOf("denied", "foreign", "no_response", "unverified")) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            val status = requireNotNull(plan.nextCall(selectedTools))
            observe(plan, status, buildJsonObject { put("commit_sha", head) })
            assertEquals(JsonPrimitive("runs"), plan.nextCall(selectedTools)?.arguments?.get("action"))
            observe(
                plan,
                status.copy(callId = "newer-status-$failure"),
                buildJsonObject { put("commit_sha", head) },
                error = failure == "denied" || failure == "no_response",
                observedScope = if (failure == "foreign") JsonObject(scope + ("repo" to JsonPrimitive("other"))) else scope,
                liveRead = failure != "no_response" && failure != "unverified"
            )
            assertNull(failure, plan.nextCall(selectedTools))
        }
    }

    @Test fun bootstrapDoesNotTreatMissingTransportProofAsLiveStatus() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        val status = requireNotNull(plan.nextCall(selectedTools))
        observe(plan, status, buildJsonObject { put("commit_sha", head) }, liveRead = false)
        assertNull(plan.nextCall(selectedTools))
    }

    @Test fun earlierTurnRecoveryRevalidatesHeadAndAttemptBeforeResumingMissingLogWindow() {
        fun historical(call: ProviderEvent.ToolCall, body: JsonObject, observedScope: JsonObject = scope) = AgentToolExchange(
            listOf(call),
            listOf(
                AgentToolResult(
                    call.callId,
                    ToolResultContent.Json(body),
                    false,
                    executionReceipt = buildJsonObject {
                        put("schema", "github.dispatch.v1")
                        put(
                            "resource_context",
                            JsonObject(observedScope + call.arguments.filterKeys { it in setOf("run_id", "run_attempt", "expected_head_sha", "job_id") })
                        )
                        put("checkpoint_call_id", call.callId)
                        put("checkpoint_tool", call.name)
                        put("live_read_status", "PERFORMED")
                        put("live_read_performed", true)
                        put("read_source", "LIVE")
                        put("read_requests", 2)
                        put("mutation_requests", 0)
                        put("requires_reconciliation", false)
                        put("checkpoint_dispatched", true)
                        put("checkpoint_shared_result", false)
                    }
                )
            )
        )
        val identity = buildJsonObject {
            put("owner", "owner")
            put("repo", "repo")
            put("run_id", 4_000_000_001L)
            put("run_attempt", 2)
            put("expected_head_sha", head)
        }
        val jobId = 4_000_000_002L
        val jobs = historical(
            ProviderEvent.ToolCall(
                "saved-jobs",
                ci,
                JsonObject(
                    identity + buildJsonObject {
                        put("action", "jobs")
                        put("page", 1)
                        put("per_page", 100)
                    }
                )
            ),
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("page", 1)
                put("total_count", 1)
                put("has_more", false)
                put("complete", true)
                val job = buildJsonObject {
                    put("id", jobId)
                    put("status", "completed")
                    put("conclusion", "failure")
                }
                put("jobs", JsonArray(listOf(job)))
            }
        )
        val log = historical(
            ProviderEvent.ToolCall(
                "saved-log",
                ci,
                JsonObject(
                    identity + buildJsonObject {
                        put("action", "logs")
                        put("job_id", jobId)
                        put("start_line", 1)
                        put("end_line", 200)
                    }
                )
            ),
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("job_id", jobId)
                put("total_lines", 600)
                put("log_complete", true)
                put("truncated", false)
                put("has_more", false)
                val excerpts = (1..200).map { line ->
                    buildJsonObject {
                        put("line", line)
                        put("start_offset", 0)
                        put("text", "retained line")
                    }
                }
                put("excerpts", JsonArray(excerpts))
            }
        )
        fun resume(history: List<AgentToolExchange>, sha: String = head, attempt: Int = 2): ProviderEvent.ToolCall {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            plan.restoreAuthorizedHistory(history)
            assertTrue(plan.bootstrap(selectedTools))
            val status = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("status"), status.arguments["action"])
            assertEquals(JsonPrimitive(true), status.arguments["verify_live"])
            observe(plan, status, buildJsonObject { put("commit_sha", sha) })
            val runs = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
            assertEquals(JsonPrimitive(true), runs.arguments["verify_live"])
            observe(plan, runs, buildJsonObject { put("workflow_runs", JsonArray(listOf(run(attempt = attempt, sha = sha)))) })
            return requireNotNull(plan.nextCall(selectedTools))
        }
        val tail = resume(listOf(jobs, log))
        assertEquals(JsonPrimitive("logs"), tail.arguments["action"])
        assertEquals(JsonPrimitive(jobId), tail.arguments["job_id"])
        assertEquals(JsonPrimitive(401), tail.arguments["start_line"])
        assertEquals(JsonPrimitive(600), tail.arguments["end_line"])
        assertEquals(JsonPrimitive(true), tail.arguments["verify_live"])
        assertEquals(JsonPrimitive("jobs"), resume(listOf(jobs, log), attempt = 3).arguments["action"])
        assertEquals(JsonPrimitive("jobs"), resume(listOf(jobs, log), sha = "b".repeat(40)).arguments["action"])
        val partial = jobs.copy(
            results = jobs.results.map { result ->
                val body = (result.content as ToolResultContent.Json).value as JsonObject
                result.copy(content = ToolResultContent.Json(JsonObject(body + ("has_more" to JsonPrimitive(true)))))
            }
        )
        assertEquals(JsonPrimitive("jobs"), resume(listOf(partial, log)).arguments["action"])
        val shared = jobs.copy(results = jobs.results.map { it.copy(sharedResult = true) })
        assertEquals(JsonPrimitive("jobs"), resume(listOf(shared, log)).arguments["action"])
        val old = jobs.copy(
            results = jobs.results.map { result ->
                result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() - "checkpoint_shared_result"))
            }
        )
        assertEquals(JsonPrimitive("jobs"), resume(listOf(old, log)).arguments["action"])
        val foreign = jobs.copy(
            results = jobs.results.map { result ->
                result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("checkpoint_call_id" to JsonPrimitive("other-call"))))
            }
        )
        assertEquals(JsonPrimitive("jobs"), resume(listOf(foreign, log)).arguments["action"])
        val wrongAttempt = jobs.copy(
            results = jobs.results.map { result ->
                val receipt = requireNotNull(result.executionReceipt)
                val resource = receipt["resource_context"] as JsonObject
                val changed = JsonObject(resource + ("run_attempt" to JsonPrimitive(3)))
                result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to changed)))
            }
        )
        assertEquals(JsonPrimitive("jobs"), resume(listOf(wrongAttempt, log)).arguments["action"])
    }

    @Test fun exactRevisionInventoryContinuesAtTheNextObservedPage() {
        val plan = pinned()
        val first = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive(1), first.arguments["page"])
        observe(
            plan,
            first,
            buildJsonObject {
                put("page", 1)
                put("per_page", 100)
                put("has_more", true)
                put("workflow_runs", JsonArray(listOf(run(conclusion = "success"))))
            }
        )
        val second = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("runs"), second.arguments["action"])
        assertEquals(JsonPrimitive(head), second.arguments["commit_sha"])
        assertEquals(JsonPrimitive(2), second.arguments["page"])
        observe(
            plan,
            second,
            buildJsonObject {
                put("page", 2)
                put("per_page", 100)
                put("has_more", false)
                put("workflow_runs", JsonArray(listOf(run(id = 4_000_000_002L))))
            }
        )
        val jobs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(4_000_000_002L), jobs.arguments["run_id"])
    }

    @Test fun inconsistentOrRejectedInventoryDoesNotInventAnotherPage() {
        for (error in listOf(false, true)) {
            val plan = pinned()
            val first = requireNotNull(plan.nextCall(tools))
            observe(
                plan,
                first,
                buildJsonObject {
                    put("page", 1)
                    put("per_page", 100)
                    put("has_more", true)
                    put("pagination_inconsistent", !error)
                    put("workflow_runs", JsonArray(emptyList()))
                },
                error = error
            )
            assertNull(plan.nextCall(tools))
        }
    }

    @Test fun emptyRunInventoryStillChecksThePinnedRevision() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
        val runs = requireNotNull(plan.nextCall(selectedTools))
        observe(plan, runs, buildJsonObject { put("workflow_runs", JsonArray(emptyList())) })
        val checks = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(context, checks.name)
        assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
        assertEquals(JsonPrimitive(head), checks.arguments["commit_sha"])
    }

    @Test fun emptyLiveRunInventoryUsesChecksThenOneExactFailureProbe() {
        for (foundFailure in listOf(false, true)) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
            observe(
                plan,
                requireNotNull(plan.nextCall(selectedTools)),
                buildJsonObject {
                    put("workflow_runs", JsonArray(emptyList()))
                    put("has_more", false)
                }
            )
            val checks = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(context, checks.name)
            assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
            assertEquals(JsonPrimitive(head), checks.arguments["commit_sha"])
            observe(plan, checks, buildJsonObject { put("commit_sha", head) })
            val probe = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(ci, probe.name)
            assertEquals(JsonPrimitive("runs"), probe.arguments["action"])
            assertEquals(JsonPrimitive("failure"), probe.arguments["status"])
            assertEquals(JsonPrimitive(head), probe.arguments["commit_sha"])
            assertEquals(JsonPrimitive(true), probe.arguments["verify_live"])
            observe(
                plan,
                probe,
                buildJsonObject {
                    put("workflow_runs", JsonArray(if (foundFailure) listOf(run()) else emptyList()))
                    put("has_more", false)
                }
            )
            if (foundFailure) {
                val jobs = requireNotNull(plan.nextCall(selectedTools))
                assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
                assertEquals(JsonPrimitive(4_000_000_001L), jobs.arguments["run_id"])
                assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
                assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
            } else {
                assertNull(plan.nextCall(selectedTools))
            }
        }
    }

    private fun checkRunLocator(
        sha: String = head,
        slug: String = "github-actions",
        url: String = "https://github.com/owner/repo/actions/runs/4000000001/job/5000000002"
    ) = buildJsonObject {
        put("commit_sha", head)
        put(
            "check_details",
            buildJsonObject {
                put(
                    "check_runs",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", 5_000_000_002L)
                                put("head_sha", sha)
                                put("status", "completed")
                                put("conclusion", "failure")
                                put("details_url", url)
                                put("app", buildJsonObject { put("slug", slug) })
                            }
                        )
                    )
                )
            }
        )
    }

    private fun emptyInventoryPlan(): GitHubCiInvestigationRecovery =
        GitHubCiInvestigationRecovery("Diagnose CI failures").also { plan ->
            assertTrue(plan.bootstrap(selectedTools))
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
            observe(
                plan,
                requireNotNull(plan.nextCall(selectedTools)),
                buildJsonObject {
                    put("workflow_runs", JsonArray(emptyList()))
                    put("has_more", false)
                }
            )
        }

    @Test fun failedActionsCheckLocatesRunButJobsRequireIndependentExactAttempt() {
        for (inProgress in listOf(false, true)) {
            val plan = emptyInventoryPlan()
            val checks = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
            observe(plan, checks, checkRunLocator())
            val detail = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("run"), detail.arguments["action"])
            assertEquals(JsonPrimitive(4_000_000_001L), detail.arguments["run_id"])
            assertEquals(JsonPrimitive(head), detail.arguments["expected_head_sha"])
            assertEquals(JsonPrimitive(true), detail.arguments["verify_live"])
            assertNull(detail.arguments["run_attempt"])
            assertNull(detail.arguments["job_id"])
            val observed = if (inProgress) JsonObject(run() + ("status" to JsonPrimitive("in_progress"))) else run()
            observe(plan, detail, observed)
            val jobs = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
            assertEquals(JsonPrimitive(4_000_000_001L), jobs.arguments["run_id"])
            assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
            assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
        }
    }

    @Test fun skippedNotificationsWithAnEmptyFailureQueryFollowTheCheckLocatorBeforeMoreHistory() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        assertTrue(plan.bootstrap(selectedTools))
        observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
        val notification = JsonObject(run(id = 700) + mapOf("name" to JsonPrimitive("CI status notification"), "conclusion" to JsonPrimitive("skipped")))
        observe(
            plan,
            requireNotNull(plan.nextCall(selectedTools)),
            buildJsonObject {
                put("page", 1)
                put("per_page", 100)
                put("has_more", true)
                put("workflow_runs", JsonArray(listOf(notification)))
            }
        )
        val failures = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(JsonPrimitive("failure"), failures.arguments["status"])
        observe(plan, failures, buildJsonObject { put("workflow_runs", JsonArray(emptyList())) })
        val checks = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
        observe(plan, checks, checkRunLocator())
        val detail = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(JsonPrimitive("run"), detail.arguments["action"])
        assertEquals(JsonPrimitive(head), detail.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(4_000_000_001L), detail.arguments["run_id"])
        assertNull(detail.arguments["run_attempt"])
        observe(plan, detail, run())
        val jobs = requireNotNull(plan.nextCall(selectedTools))
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
    }

    @Test fun aSkippedNotificationOnTheSelectedHeadRoutesDirectlyToFailedRuns() {
        for (case in listOf("matching", "different-head", "real-build", "running", "success")) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            observe(
                plan,
                requireNotNull(plan.nextCall(selectedTools)),
                buildJsonObject {
                    put("commit_sha", head)
                    put(
                        "latest_workflow",
                        buildJsonObject {
                            put("name", if (case == "real-build") "Android build" else "CI status notification")
                            put("head_sha", if (case == "different-head") "b".repeat(40) else head)
                            put("status", if (case == "running") "in_progress" else "completed")
                            put("conclusion", if (case == "success") "success" else "skipped")
                        }
                    )
                }
            )
            val query = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("runs"), query.arguments["action"])
            assertEquals(JsonPrimitive(head), query.arguments["commit_sha"])
            assertEquals(JsonPrimitive(true), query.arguments["verify_live"])
            if (case == "matching") {
                assertEquals(JsonPrimitive("failure"), query.arguments["status"])
                observe(plan, query, buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
                val jobs = requireNotNull(plan.nextCall(selectedTools))
                assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
                assertEquals(JsonPrimitive(4_000_000_001L), jobs.arguments["run_id"])
                assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
            } else {
                assertNull(case, query.arguments["status"])
            }
        }
    }

    @Test fun checkLocatorCannotAuthorizeForeignMalformedOrNonliveRunDiscovery() {
        for (case in listOf("foreign", "job-mismatch", "foreign-host", "non-actions", "wrong-head", "nonlive", "denied")) {
            val plan = emptyInventoryPlan()
            val checks = requireNotNull(plan.nextCall(selectedTools))
            val data = when (case) {
                "foreign" -> checkRunLocator(url = "https://github.com/other/repo/actions/runs/4000000001/job/5000000002")
                "job-mismatch" -> checkRunLocator(url = "https://github.com/owner/repo/actions/runs/4000000001/job/5000000003")
                "foreign-host" -> checkRunLocator(url = "https://example.com/owner/repo/actions/runs/4000000001/job/5000000002")
                "non-actions" -> checkRunLocator(slug = "external-ci")
                "wrong-head" -> checkRunLocator(sha = "b".repeat(40))
                else -> checkRunLocator()
            }
            observe(plan, checks, data, error = case == "denied", liveRead = case != "nonlive")
            val next = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(case, JsonPrimitive("runs"), next.arguments["action"])
            assertEquals(case, JsonPrimitive("failure"), next.arguments["status"])
        }
    }

    @Test fun checkLocatedRunWithWrongIdentityOrNoLiveEvidenceCannotAuthorizeJobs() {
        for (case in listOf("wrong-run", "wrong-head", "missing-attempt", "nonlive", "foreign")) {
            val plan = emptyInventoryPlan()
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), checkRunLocator())
            val detail = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("run"), detail.arguments["action"])
            val data = when (case) {
                "wrong-run" -> run(id = 4_000_000_002L)
                "wrong-head" -> run(sha = "b".repeat(40))
                "missing-attempt" -> JsonObject(run().filterKeys { it != "run_attempt" })
                else -> run()
            }
            observe(
                plan,
                detail,
                data,
                observedScope = if (case == "foreign") JsonObject(scope + ("repo" to JsonPrimitive("other"))) else scope,
                liveRead = case != "nonlive"
            )
            val next = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(case, JsonPrimitive("runs"), next.arguments["action"])
            assertEquals(case, JsonPrimitive("failure"), next.arguments["status"])
        }
    }

    @Test fun rejectedOrUnverifiedEmptyInventoryDoesNotAuthorizeFailureProbe() {
        for (case in listOf("denied", "nonlive", "foreign", "missing", "inconsistent")) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            assertTrue(plan.bootstrap(selectedTools))
            observe(plan, requireNotNull(plan.nextCall(selectedTools)), buildJsonObject { put("commit_sha", head) })
            val runs = requireNotNull(plan.nextCall(selectedTools))
            observe(
                plan,
                runs,
                buildJsonObject {
                    if (case != "missing") put("workflow_runs", JsonArray(emptyList()))
                    if (case == "inconsistent") put("pagination_inconsistent", true)
                },
                error = case == "denied",
                observedScope = if (case == "foreign") JsonObject(scope + ("repo" to JsonPrimitive("foreign"))) else scope,
                liveRead = case != "nonlive"
            )
            val checks = requireNotNull(plan.nextCall(selectedTools))
            assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
            observe(plan, checks, buildJsonObject { put("commit_sha", head) })
            assertNull(case, plan.nextCall(selectedTools))
        }
    }

    @Test fun observedFailedAttemptTakesPriorityOverUnfinishedRunInventory() {
        val plan = pinned()
        val initial = requireNotNull(plan.nextCall(tools))
        observe(
            plan,
            initial,
            buildJsonObject {
                put("page", 1)
                put("per_page", 100)
                put("has_more", true)
                put("workflow_runs", JsonArray(listOf(run())))
            }
        )
        val jobs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(4_000_000_001L), jobs.arguments["run_id"])
        assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
        assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
    }

    @Test fun utilityHeavyHistoryYieldsToPinnedFailureAndValidationReads() {
        val plan = pinned()
        val initial = requireNotNull(plan.nextCall(tools))
        observe(
            plan,
            initial,
            buildJsonObject {
                put("page", 1)
                put("per_page", 100)
                put("has_more", true)
                put("workflow_runs", JsonArray((1L..100L).map { id -> JsonObject(run(id) + ("name" to JsonPrimitive("CI status notification"))) }))
            }
        )
        val failures = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("failure"), failures.arguments["status"])
        assertEquals(JsonPrimitive(head), failures.arguments["commit_sha"])
        observe(
            plan,
            failures,
            buildJsonObject {
                put("workflow_runs", JsonArray(listOf(JsonObject(run(700) + ("name" to JsonPrimitive("Required verification"))))))
            }
        )
        val jobs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(700L), jobs.arguments["run_id"])
        assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
    }

    @Test fun recoveryActivatesOnlyAfterItsChosenContractIsAdmitted() {
        val plan = seeded()
        assertFalse(plan.activate(tools) { false })
        assertFalse(plan.isActive)
        assertNull(plan.nextCall(tools))
        var admitted: ProviderEvent.ToolCall? = null
        assertTrue(
            plan.activate(tools) {
                admitted = it
                true
            }
        )
        val selected = requireNotNull(admitted)
        val exact = requireNotNull(GitHubActionSchema.project(tools.single { it.name == selected.name }, "status"))
        assertEquals(selected, plan.nextCall(listOf(exact)))
    }

    @Test fun failedUnobservedLogSelectorStartsPinnedDiscoveryWithoutReusingTheFailedIds() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(
            plan,
            ProviderEvent.ToolCall(
                "unobserved-log",
                ci,
                buildJsonObject {
                    put("action", "logs")
                    put("run_id", 111)
                    put("job_id", 222)
                    put("commit_sha", head)
                }
            ),
            buildJsonObject { put("error", "not found") },
            error = true
        )
        assertTrue(plan.activate(tools))
        val status = requireNotNull(plan.nextCall(tools))
        assertEquals(context, status.name)
        assertEquals(JsonPrimitive(head), status.arguments["ref"])
        observe(plan, status, buildJsonObject { put("commit_sha", head) })
        val runs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
        assertEquals(JsonPrimitive(head), runs.arguments["commit_sha"])
        assertFalse("run_id" in runs.arguments || "job_id" in runs.arguments)
        observe(plan, runs, buildJsonObject { put("workflow_runs", JsonArray(listOf(run(id = 333)))) })
        val jobs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(333L), jobs.arguments["run_id"])
        assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
        assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
    }

    @Test fun pinnedRunsAlreadyObservedCanStartInvestigationWithoutListingWorkflowsAgain() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(
            plan,
            ProviderEvent.ToolCall(
                "observed-runs",
                ci,
                buildJsonObject {
                    put("action", "runs")
                    put("commit_sha", head)
                    put("page", 1)
                    put("per_page", 100)
                }
            ),
            buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) }
        )
        assertTrue(plan.activate(tools))
        val status = requireNotNull(plan.nextCall(tools))
        observe(plan, status, buildJsonObject { put("commit_sha", head) })
        assertEquals(JsonPrimitive("jobs"), requireNotNull(plan.nextCall(tools)).arguments["action"])
    }

    @Test fun failedSelectorWithConflictingRepositoryObservationCannotSeedRecovery() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(
            plan,
            ProviderEvent.ToolCall(
                "foreign-log",
                ci,
                buildJsonObject {
                    put("action", "logs")
                    put("owner", "owner")
                    put("repo", "another-repo")
                    put("job_id", 222)
                }
            ),
            buildJsonObject {},
            error = true
        )
        assertFalse(plan.activate(tools))
        assertNull(plan.nextCall(tools))
    }

    @Test fun workflowSeedUsesOnlyAdmittedContextFacadesFromTheNativeCatalog() {
        val catalog = GitHubTool(modelToolName = "github__selected", persistentState = false).operations().map { it.definition }
        val contexts = catalog.filter { it.name in setOf(context, compactContext) }
        assertEquals(
            GitHubOperationTool.names.filter { it in setOf("github_context", "github_context_inspect") }.map { it + "__selected" }.toSet(),
            contexts.map { it.name }.toSet()
        )
        assertTrue(contexts.isNotEmpty())
        for (definition in contexts) {
            val admitted = listOf(definition, catalog.single { it.name == ci })
            val plan = seeded()
            assertTrue(plan.activate(admitted))
            val status = requireNotNull(plan.nextCall(admitted))
            assertEquals(definition.name, status.name)
            assertEquals(JsonPrimitive("main"), status.arguments["ref"])
            assertEquals(JsonPrimitive("repo_status"), GitHubOperationTool.nativeArguments(status.name, status.arguments)?.get("action"))
            observe(plan, status, buildJsonObject { put("commit_sha", head) })
            val runs = requireNotNull(plan.nextCall(admitted))
            assertEquals(ci, runs.name)
            assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
            assertEquals(JsonPrimitive(head), runs.arguments["commit_sha"])
        }
    }

    @Test fun successfulCompactStatusAdvancesToRunsAfterTheAdmittedFacadeChanges() {
        val plan = seeded()
        assertTrue(plan.activate(compactTools))
        val status = requireNotNull(plan.nextCall(compactTools))
        assertEquals(compactContext, status.name)
        observe(
            plan,
            status,
            buildJsonObject {
                put("commit_sha", head)
                put("branch", "main")
            }
        )
        val runs = requireNotNull(plan.nextCall(tools))
        assertEquals(ci, runs.name)
        assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
        assertEquals(JsonPrimitive(head), runs.arguments["commit_sha"])
    }

    @Test fun failedOrMismatchedContextReadsRemainConsumedAcrossFacadeChanges() {
        for ((observedName, admitted) in listOf(context to compactTools, compactContext to tools)) {
            for ((error, mismatchedReceipt) in listOf(true to false, true to true, false to true)) {
                val plan = seeded()
                observe(
                    plan,
                    ProviderEvent.ToolCall(
                        "consumed-status",
                        observedName,
                        buildJsonObject {
                            put("action", "status")
                            put("repo", "OWNER/Repo.git")
                            put("ref", "main")
                        }
                    ),
                    buildJsonObject { put("commit_sha", head) },
                    error = error,
                    observedScope = if (mismatchedReceipt) JsonObject(scope + ("repo" to JsonPrimitive("different"))) else scope
                )
                assertFalse(plan.activate(admitted))
                assertNull(plan.nextCall(admitted))
            }
        }
    }

    @Test fun compactContextPreservesConnectionRepositoryAndRevisionGuards() {
        assertFalse(seeded().activate(compactTools.map { if (it.name == compactContext) it.copy(name = "github_context_inspect__different") else it }))
        assertFalse(seeded().activate(compactTools.map { if (it.name == compactContext) it.copy(modelVisible = false) else it }))
        for (different in listOf("connection", "repository", "branch")) {
            val plan = seeded()
            val repository = if (different == "repository") "different" else "repo"
            val ref = if (different == "branch") "release" else "main"
            observe(
                plan,
                ProviderEvent.ToolCall(
                    "foreign-status",
                    if (different == "connection") "github_context_inspect__different" else compactContext,
                    buildJsonObject {
                        put("action", "status")
                        put("owner", "owner")
                        put("repo", repository)
                        put("ref", ref)
                    }
                ),
                buildJsonObject {
                    put("commit_sha", "b".repeat(40))
                    put("branch", ref)
                },
                observedScope = JsonObject(scope + mapOf("repo" to JsonPrimitive(repository), "selected_ref" to JsonPrimitive(ref)))
            )
            assertTrue(plan.activate(compactTools))
            val status = requireNotNull(plan.nextCall(compactTools))
            assertEquals(compactContext, status.name)
            assertEquals(JsonPrimitive("repo"), status.arguments["repo"])
            assertEquals(JsonPrimitive("main"), status.arguments["ref"])
        }
        val selected = JsonObject(scope + ("selected_ref" to JsonPrimitive(head)))
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(plan, ProviderEvent.ToolCall("workflows", ci, buildJsonObject { put("action", "workflows") }), JsonObject(emptyMap()), observedScope = selected)
        assertTrue(plan.activate(compactTools))
        val status = requireNotNull(plan.nextCall(compactTools))
        assertEquals(JsonPrimitive(head), status.arguments["ref"])
        observe(plan, status, buildJsonObject { put("commit_sha", "b".repeat(40)) }, observedScope = selected)
        assertNull(plan.nextCall(compactTools))
    }

    @Test fun stalledWorkflowDiscoveryAdvancesThroughPinnedRunsJobsAndRelevantLogRanges() {
        val plan = pinned()
        val runs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
        assertEquals(JsonPrimitive(head), runs.arguments["commit_sha"])
        observe(plan, runs, buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        val jobs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(4_000_000_001L), jobs.arguments["run_id"])
        assertEquals(JsonPrimitive(2), jobs.arguments["run_attempt"])
        assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
        observe(
            plan,
            jobs,
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("jobs", JsonArray(listOf(run(id = 5_000_000_002L))))
            }
        )
        val logs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("logs"), logs.arguments["action"])
        assertEquals(JsonPrimitive(5_000_000_002L), logs.arguments["job_id"])
        assertEquals(JsonPrimitive(4_000_000_001L), logs.arguments["run_id"])
        assertEquals(JsonPrimitive(2), logs.arguments["run_attempt"])
        assertEquals(JsonPrimitive(head), logs.arguments["expected_head_sha"])
        observe(plan, logs, buildJsonObject { put("total_lines", 900) })
        val tail = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive(701), tail.arguments["start_line"])
        assertEquals(JsonPrimitive(900), tail.arguments["end_line"])
        observe(plan, tail, buildJsonObject { put("total_lines", 900) })
        assertNull(plan.nextCall(tools))
    }

    @Test fun onlyExactJobSignalLocationsAuthorizeMiddleLogWindows() {
        for (matching in listOf(true, false)) {
            val plan = pinned()
            observe(plan, requireNotNull(plan.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
            observe(
                plan,
                requireNotNull(plan.nextCall(tools)),
                buildJsonObject {
                    put("run_id", 4_000_000_001L)
                    put("run_attempt", 2)
                    put("head_sha", head)
                    put("jobs", JsonArray(listOf(run(id = 5_000_000_002L))))
                }
            )
            val first = requireNotNull(plan.nextCall(tools))
            observe(
                plan,
                first,
                buildJsonObject {
                    put("total_lines", 900)
                    put("run_id", 4_000_000_001L)
                    put("run_attempt", if (matching) 2 else 1)
                    put("job_id", 5_000_000_002L)
                    put("head_sha", head)
                    put("failure_signal_scope", "CAPTURED_LOG_ONLY")
                    val signal = buildJsonObject {
                        put("category", "CODE")
                        put("line", 450)
                    }
                    put("failure_signal_locations", JsonArray(listOf(signal)))
                }
            )
            val next = requireNotNull(plan.nextCall(tools))
            assertEquals(JsonPrimitive(if (matching) 435 else 701), next.arguments["start_line"])
            assertEquals(JsonPrimitive(if (matching) 465 else 900), next.arguments["end_line"])
        }
    }

    // GitHub logs name one workflow both ways. The recorded run read gateway-stability.yml twice.
    @Test fun aWorkflowNamedWithItsRepositoryIsTheSameFile() {
        val reader = tools + GitHubOperationTool.definition("github_read", "github_read__selected")
        val plan = pinned()
        observe(plan, requireNotNull(plan.nextCall(reader)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        fun location(path: String) = buildJsonObject {
            put("path", path)
            put("start_line", 1)
            put("end_line", 80)
        }
        observe(
            plan,
            requireNotNull(plan.nextCall(reader)),
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("jobs", JsonArray(listOf(run(id = 5_000_000_002L))))
                put("exact_source_locations", JsonArray(listOf(location("Owner/repo/.github/workflows/check.yml"), location(".github/workflows/check.yml"))))
            }
        )
        val reads = mutableListOf<ProviderEvent.ToolCall>()
        repeat(8) {
            val call = plan.nextCall(reader) ?: return@repeat
            if (call.name == "github_read__selected") reads += call
            observe(plan, call, buildJsonObject { put("total_lines", 100) })
        }
        val range = (reads.single().arguments["ranges"] as JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive(".github/workflows/check.yml"), range["path"])
    }

    @Test fun diagnosisReadsKnownFailedJobBeforeContinuingJobInventory() {
        val plan = pinned()
        observe(plan, requireNotNull(plan.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        val first = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), first.arguments["action"])
        observe(
            plan,
            first,
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("head_sha", head)
                put("page", 1)
                put("per_page", 100)
                put("has_more", true)
                put("jobs", JsonArray(listOf(run(id = 5_000_000_001L))))
            }
        )
        val log = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("logs"), log.arguments["action"])
        assertEquals(JsonPrimitive(5_000_000_001L), log.arguments["job_id"])
        assertEquals(first.arguments["run_id"], log.arguments["run_id"])
        assertEquals(first.arguments["run_attempt"], log.arguments["run_attempt"])
        assertEquals(first.arguments["expected_head_sha"], log.arguments["expected_head_sha"])
        observe(
            plan,
            log,
            buildJsonObject {
                put("run_id", 4_000_000_001L)
                put("run_attempt", 2)
                put("job_id", 5_000_000_001L)
                put("head_sha", head)
                put("total_lines", 100)
            }
        )
        val second = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), second.arguments["action"])
        assertEquals(JsonPrimitive(2), second.arguments["page"])
        assertEquals(first.arguments["run_id"], second.arguments["run_id"])
        assertEquals(first.arguments["run_attempt"], second.arguments["run_attempt"])
        assertEquals(first.arguments["expected_head_sha"], second.arguments["expected_head_sha"])
    }

    @Test fun jobInventoryContinuesToASecondPageAtTheSameRunAttempt() {
        val plan = pinned()
        observe(plan, requireNotNull(plan.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        val first = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), first.arguments["action"])
        assertEquals(JsonPrimitive(1), first.arguments["page"])
        fun page(number: Int, more: Boolean, attempt: Int = 2) = buildJsonObject {
            put("run_id", 4_000_000_001L)
            put("run_attempt", attempt)
            put("head_sha", head)
            put("page", number)
            put("per_page", 100)
            put("has_more", more)
            put("jobs", JsonArray(listOf(run(id = 5_000_000_000L + number, conclusion = if (more) "success" else "failure"))))
        }
        observe(plan, first, page(1, true))
        val second = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), second.arguments["action"])
        assertEquals(JsonPrimitive(2), second.arguments["page"])
        assertEquals(first.arguments["run_id"], second.arguments["run_id"])
        assertEquals(first.arguments["run_attempt"], second.arguments["run_attempt"])
        assertEquals(first.arguments["expected_head_sha"], second.arguments["expected_head_sha"])
        observe(plan, second, page(2, false))
        val logs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("logs"), logs.arguments["action"])
        assertEquals(JsonPrimitive(5_000_000_002L), logs.arguments["job_id"])

        val stale = pinned()
        observe(stale, requireNotNull(stale.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        observe(stale, requireNotNull(stale.nextCall(tools)), page(1, true, attempt = 1))
        assertNull(stale.nextCall(tools))
    }

    @Test fun filteredWorkflowInventoryDoesNotConsumeUnfilteredExactRevisionRead() {
        val plan = pinned()
        val full = requireNotNull(plan.nextCall(tools))
        val filtered = full.copy(callId = "filtered-inventory", arguments = JsonObject(full.arguments + ("status" to JsonPrimitive("failure"))))
        observe(plan, filtered, buildJsonObject { put("workflow_runs", JsonArray(emptyList())) })
        val next = requireNotNull(plan.nextCall(tools))
        assertEquals(full.arguments, next.arguments)
    }

    @Test fun aNewerSuccessfulAttemptAndDifferentRevisionDoNotProduceInventedFailedJobs() {
        val plan = pinned()
        observe(plan, requireNotNull(plan.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run(attempt = 1), run(attempt = 2, conclusion = "success"), run(id = 9, sha = "b".repeat(40))))) })
        assertNull(plan.nextCall(tools))
    }

    @Test fun failedReadsAreNotRetriedAndMissingAttemptsCannotAuthorizeJobInspection() {
        val failed = pinned()
        observe(failed, requireNotNull(failed.nextCall(tools)), JsonObject(emptyMap()), error = true)
        assertNull(failed.nextCall(tools))
        val missingAttempt = pinned()
        observe(missingAttempt, requireNotNull(missingAttempt.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(JsonObject(run() - "run_attempt")))) })
        assertNull(missingAttempt.nextCall(tools))
    }

    @Test fun changedJobRevisionOrAttemptDoesNotAuthorizeLogDownload() {
        for (wrong in listOf("head_sha" to JsonPrimitive("b".repeat(40)), "run_attempt" to JsonPrimitive(3), "run_id" to JsonPrimitive(77))) {
            val plan = pinned()
            observe(plan, requireNotNull(plan.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
            observe(
                plan,
                requireNotNull(plan.nextCall(tools)),
                JsonObject(
                    buildJsonObject {
                        put("run_id", 4_000_000_001L)
                        put("run_attempt", 2)
                        put("head_sha", head)
                        put("jobs", JsonArray(listOf(run(id = 5_000_000_002L))))
                    } + wrong
                )
            )
            assertNull(plan.nextCall(tools))
        }
    }

    @Test fun onlyTheAdmittedConnectionAndTrustedDiagnosisIntentCanStartRecovery() {
        assertFalse(seeded("List every workflow definition").activate(tools))
        assertFalse(seeded().activate(tools.filterNot { it.name == ci }))
        assertFalse(seeded().activate(tools.map { it.copy(name = it.name.replace("selected", "different")) }))
        assertNull(seeded().nextCall(tools))
        val plan = pinned()
        val runs = requireNotNull(plan.nextCall(tools))
        observe(plan, runs, buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) }, observedScope = JsonObject(scope + ("repo" to JsonPrimitive("different"))))
        // No jobs may be derived from the other repository's observation.
        assertNull(plan.nextCall(tools))
    }

    @Test fun retainedSourceIdentitiesSurviveAnEmptyDisplayProjection() {
        val plan = pinned()
        observe(plan, requireNotNull(plan.nextCall(tools)), buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) })
        assertNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("jobs"), plan.nextCall(tools)?.arguments?.get("action"))
    }

    @Test fun sameRepositoryStatusForAnotherBranchCannotSetTheDiagnosisHead() {
        for (explicitRef in listOf(true, false)) {
            val plan = seeded()
            val arguments = buildJsonObject {
                put("action", "status")
                if (explicitRef) put("ref", "release")
            }
            observe(
                plan,
                ProviderEvent.ToolCall("other-branch", context, arguments),
                buildJsonObject {
                    put("commit_sha", "b".repeat(40))
                    put("branch", "release")
                }
            )
            assertTrue(plan.activate(tools))
            val next = requireNotNull(plan.nextCall(tools))
            assertEquals(context, next.name)
            assertEquals(JsonPrimitive("main"), next.arguments["ref"])
        }
    }

    @Test fun workflowShaArgumentsCannotOverrideTheObservedSelectedHead() {
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(
            plan,
            ProviderEvent.ToolCall(
                "workflows",
                ci,
                buildJsonObject {
                    put("action", "workflows")
                    put("commit_sha", head)
                    put("ref", "main")
                }
            ),
            buildJsonObject {
                put("resource_type", "workflow_definitions")
                put("branch_head_verified", false)
            }
        )
        observe(
            plan,
            ProviderEvent.ToolCall(
                "newer-head",
                context,
                buildJsonObject {
                    put("action", "status")
                    put("ref", "main")
                }
            ),
            buildJsonObject {
                put("commit_sha", "b".repeat(40))
                put("branch", "main")
            }
        )
        assertTrue(plan.activate(tools))
        assertEquals(JsonPrimitive("b".repeat(40)), plan.nextCall(tools)?.arguments?.get("commit_sha"))
    }

    @Test fun distinctExplicitRefsCannotBeCombinedWhenNoSelectedDefaultWasReturned() {
        val explicitScope = buildJsonObject {
            put("owner", "owner")
            put("repo", "repo")
        }
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(
            plan,
            ProviderEvent.ToolCall(
                "workflows",
                ci,
                buildJsonObject {
                    put("action", "workflows")
                    put("ref", "main")
                }
            ),
            JsonObject(emptyMap()),
            observedScope = explicitScope
        )
        observe(
            plan,
            ProviderEvent.ToolCall(
                "status",
                context,
                buildJsonObject {
                    put("action", "status")
                    put("ref", "release")
                }
            ),
            buildJsonObject { put("commit_sha", "b".repeat(40)) },
            observedScope = explicitScope
        )
        assertTrue(plan.activate(tools))
        assertEquals(context, plan.nextCall(tools)?.name)
        assertEquals(JsonPrimitive("main"), plan.nextCall(tools)?.arguments?.get("ref"))
    }

    @Test fun aForeignRepositoryReadCannotSuppressSelectedStatusOrRuns() {
        val foreign = buildJsonObject {
            put("owner", "other")
            put("repo", "other-repo")
            put("selected_ref", "main")
        }
        val plan = seeded()
        observe(
            plan,
            ProviderEvent.ToolCall(
                "foreign-status",
                context,
                buildJsonObject {
                    put("action", "status")
                    put("owner", "other")
                    put("repo", "other-repo")
                    put("ref", "main")
                }
            ),
            buildJsonObject {
                put("commit_sha", head)
                put("branch", "main")
            },
            observedScope = foreign
        )
        assertTrue(plan.activate(tools))
        val status = requireNotNull(plan.nextCall(tools))
        assertEquals(context, status.name)
        assertEquals(JsonPrimitive("owner"), status.arguments["owner"])
        assertEquals(JsonPrimitive("repo"), status.arguments["repo"])
        observe(
            plan,
            status,
            buildJsonObject {
                put("commit_sha", head)
                put("branch", "main")
            }
        )
        observe(
            plan,
            ProviderEvent.ToolCall(
                "foreign-runs",
                ci,
                buildJsonObject {
                    put("action", "runs")
                    put("repo", "OTHER/Other-Repo.git")
                    put("commit_sha", head)
                }
            ),
            buildJsonObject { put("workflow_runs", JsonArray(listOf(run()))) },
            observedScope = foreign
        )
        val runs = requireNotNull(plan.nextCall(tools))
        assertEquals(JsonPrimitive("runs"), runs.arguments["action"])
        assertEquals(JsonPrimitive("owner"), runs.arguments["owner"])
        assertEquals(JsonPrimitive("repo"), runs.arguments["repo"])
    }

    @Test fun canonicalSameRepositoryFailuresRemainConsumedDespiteMismatchedReceipts() {
        for (mismatchedReceipt in listOf(false, true)) {
            val plan = seeded()
            observe(
                plan,
                ProviderEvent.ToolCall(
                    "failed-status",
                    context,
                    buildJsonObject {
                        put("action", "status")
                        put("repo", "OWNER/Repo.git")
                        put("ref", "main")
                    }
                ),
                JsonObject(emptyMap()),
                error = true,
                observedScope = if (mismatchedReceipt) JsonObject(scope + ("repo" to JsonPrimitive("different"))) else scope
            )
            assertFalse(plan.activate(tools))
            val pinned = pinned()
            observe(
                pinned,
                ProviderEvent.ToolCall(
                    "failed-runs",
                    ci,
                    buildJsonObject {
                        put("action", "runs")
                        put("owner", "OWNER")
                        put("repo", "Repo")
                        put("head_sha", head)
                    }
                ),
                JsonObject(emptyMap()),
                error = true,
                observedScope = if (mismatchedReceipt) JsonObject(scope + ("repo" to JsonPrimitive("different"))) else scope
            )
            assertNull(pinned.nextCall(tools))
        }
    }

    @Test fun ignoredWorkflowShaArgumentsStillRequireAStatusObservation() {
        for (key in listOf("commit_sha", "head_sha", "expected_head_sha")) {
            val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
            observe(
                plan,
                ProviderEvent.ToolCall(
                    "workflows",
                    ci,
                    buildJsonObject {
                        put("action", "workflows")
                        put(key, head)
                    }
                ),
                buildJsonObject { put("branch_head_verified", false) },
                observedScope = JsonObject(scope + (key to JsonPrimitive(head)))
            )
            assertTrue(plan.activate(tools))
            val next = requireNotNull(plan.nextCall(tools))
            assertEquals(context, next.name)
            assertEquals(JsonPrimitive("main"), next.arguments["ref"])
            assertFalse(next.arguments.containsKey(key))
        }
    }

    @Test fun aLiteralSelectedShaConstrainsStatusBeforeItCanPinRuns() {
        val selected = JsonObject(scope + ("selected_ref" to JsonPrimitive(head)))
        val plan = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(plan, ProviderEvent.ToolCall("workflows", ci, buildJsonObject { put("action", "workflows") }), JsonObject(emptyMap()), observedScope = selected)
        assertTrue(plan.activate(tools))
        val status = requireNotNull(plan.nextCall(tools))
        assertEquals(context, status.name)
        assertEquals(JsonPrimitive(head), status.arguments["ref"])
        observe(plan, status, buildJsonObject { put("commit_sha", head) }, observedScope = selected)
        assertEquals(JsonPrimitive(head), plan.nextCall(tools)?.arguments?.get("commit_sha"))

        val wrongHead = GitHubCiInvestigationRecovery("Diagnose CI failures")
        observe(wrongHead, ProviderEvent.ToolCall("workflows", ci, buildJsonObject { put("action", "workflows") }), JsonObject(emptyMap()), observedScope = selected)
        assertTrue(wrongHead.activate(tools))
        observe(wrongHead, requireNotNull(wrongHead.nextCall(tools)), buildJsonObject { put("commit_sha", "b".repeat(40)) }, observedScope = selected)
        assertNull(wrongHead.nextCall(tools))
    }
}
