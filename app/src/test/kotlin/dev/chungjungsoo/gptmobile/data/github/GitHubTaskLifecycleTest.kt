package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunTerminalDiagnostics
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubNoOutputProgress
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskLifecycleTest {
    @Test fun savedChoiceCannotHideRequiredReceiptReconciliation() {
        val failure = ProviderEvent.Failed(
            "Reconcile the saved receipt before answering the choice",
            errorCode = "GITHUB_CHOICE_PENDING",
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                put("task_state", "WAITING_FOR_USER")
                put("requires_reconciliation", true)
                put("recovery_action", "RECONCILE_TOOL_RECEIPTS")
            }
        )
        assertEquals(GitHubTaskLifecycle.State.BLOCKED, GitHubTaskLifecycle.progress(failure, receiptCount = 1))
        val metadata = GitHubTaskLifecycle.failureMetadata(failure)
        assertFalse(metadata.containsKey("task_state"))
        assertEquals(JsonPrimitive("RECONCILE_TOOL_RECEIPTS"), metadata["recovery_action"])
        val verdict = buildJsonObject {
            put("task_outcome", "BLOCKED")
            put("original_failure", JsonObject(metadata + ("task_state" to JsonPrimitive("WAITING_FOR_USER"))))
        }
        assertEquals(GitHubTaskLifecycle.State.BLOCKED, GitHubTaskLifecycle.terminal(verdict))
        assertEquals(
            GitHubTaskLifecycle.State.BLOCKED,
            GitHubTaskLifecycle.terminal(JsonObject(verdict + ("task_state" to JsonPrimitive("WAITING_FOR_USER"))))
        )
    }

    @Test fun dispatchedChoiceCodeDoesNotSuspendTheWorkerAsALocalQuestion() {
        val failure = ProviderEvent.Failed(
            "A remote operation returned the pending code",
            errorCode = "GITHUB_CHOICE_PENDING",
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                put("task_state", "WAITING_FOR_USER")
                put("dispatched", true)
            }
        )
        assertEquals(GitHubTaskLifecycle.State.BLOCKED, GitHubTaskLifecycle.progress(failure, receiptCount = 1))
        val original = GitHubTaskLifecycle.failureMetadata(failure)
        assertEquals(null, original["task_state"])
        val restored = buildJsonObject {
            put("task_outcome", "BLOCKED")
            put("original_failure", original)
        }
        assertEquals(GitHubTaskLifecycle.State.BLOCKED, GitHubTaskLifecycle.terminal(restored))
    }

    @Test fun savedChoiceAndMemoryWaitRemainWaitingAcrossRetainedVerdictProjection() {
        for ((code, state) in listOf("GITHUB_CHOICE_PENDING" to GitHubTaskLifecycle.State.WAITING_FOR_USER, "JAVA_HEAP_WORK_DEFERRED" to GitHubTaskLifecycle.State.WAITING_FOR_MEMORY)) {
            val failure = ProviderEvent.Failed(
                "Saved work is waiting",
                errorCode = code,
                taskOutcome = "BLOCKED",
                failureDetails = buildJsonObject {
                    put("task_state", state.name)
                    put("recovery_state", state.name)
                    put("request_replay_allowed", false)
                    put("dispatched", false)
                }
            )
            assertEquals(state, GitHubTaskLifecycle.progress(failure, receiptCount = 114))
            val original = GitHubTaskLifecycle.failureMetadata(failure)
            assertEquals(JsonPrimitive(state.name), original["task_state"])
            val verdict = buildJsonObject {
                put("task_outcome", "BLOCKED")
                put("original_failure", original)
                put("completion_verified", false)
            }
            assertEquals(state, GitHubTaskLifecycle.terminal(verdict))
            val completed = JsonObject(
                verdict + buildJsonObject {
                    put("task_outcome", "COMPLETED")
                    put("completion_verified", true)
                    put("response_delivered", true)
                    put("acceptance_ledger", buildJsonObject { put("completion_verified", true) })
                }
            )
            assertEquals(GitHubTaskLifecycle.State.COMPLETED, GitHubTaskLifecycle.terminal(completed))
            assertEquals(GitHubTaskLifecycle.State.FAILED, GitHubTaskLifecycle.terminal(JsonObject(verdict + ("task_outcome" to JsonPrimitive("FAILED")))))
            assertEquals(JsonPrimitive(false), original["retryable_without_new_input"])
        }
    }

    @Test fun comparisonSelectionRecoverySurvivesAcceptancePublicationAndTerminalProjection() {
        for ((state, action) in listOf("BASELINE_REQUIRED" to "SELECT_REVIEW_BASELINE", "PR_SELECTION_REQUIRED" to "SELECT_REVIEW_PULL_REQUEST")) {
            val plan = GitHubReviewComparison.Plan(
                buildJsonObject {
                    put("state", state)
                    put("user_input_required", true)
                    put("detail", "The review requires a concrete selection.")
                },
                nextCall = null
            )
            val failure = GitHubReviewComparison.blockedFailure(plan)
            val verdict = buildJsonObject {
                put("failure_code", "GITHUB_REVIEW_COMPARISON_REQUIRED")
                put("original_failure", GitHubTaskLifecycle.failureMetadata(failure))
                put("completion_verified", false)
                put("task_outcome", "BLOCKED")
                put("retryable_without_new_input", false)
                put("evidence_retention_complete", true)
                put(
                    "stop_reason",
                    buildJsonObject {
                        put("code", "GITHUB_REVIEW_COMPARISON_REQUIRED")
                        put("recovery_action", "RESTORE_REVIEW_COMPARISON_EVIDENCE")
                    }
                )
            }
            val details = GitHubTaskLifecycle.publicationFailureDetails(verdict, failure)
            val profile = ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, details)
            val terminal = AgentRunTerminalDiagnostics.from("BLOCKED", profile)
            val context = IssueReportContext.fromFields("CHAT_FAILURE", details)
            assertEquals(JsonPrimitive(action), details["recovery_action"])
            assertEquals("REVIEW_INPUT_REQUIRED", terminal.reason)
            assertEquals("review_comparison", terminal.stage)
            assertEquals(action, terminal.recoveryAction)
            assertEquals(action, context.recoveryAction)
            assertEquals(false, terminal.dispatched)
            assertFalse(profile.retryAllowed)
            assertEquals(false, profile.requestReplayAllowed)
        }
    }

    @Test fun publicationPreservesHistoricalCauseWithoutTreatingItAsCurrentDispatch() {
        val verdict = buildJsonObject {
            put("acceptance_ledger", buildJsonObject { put("requirements", JsonArray(emptyList())) })
            put(
                "original_failure",
                buildJsonObject {
                    put("code", "GITHUB_TRANSIENT_NETWORK")
                    put("http_status", 503)
                    put("dispatched", true)
                    put("invocation_id", "historical-invocation")
                }
            )
        }
        val current = ProviderEvent.Failed(
            "Current local failure",
            errorCode = "GITHUB_TASK_INCOMPLETE",
            failureDetails = buildJsonObject { put("dispatched", false) }
        )
        val details = GitHubTaskLifecycle.publicationFailureDetails(verdict, current)
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_NETWORK"), details["original_failure_code"])
        assertEquals(JsonPrimitive(503), details["original_http_status"])
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(null, details["http_status"])
        assertEquals(null, details["invocation_id"])
        assertEquals(JsonPrimitive("ACCEPTANCE"), details["diagnostic_area"])
        val unknown = JsonObject(verdict + ("original_failure" to buildJsonObject { put("code", "CHAT_FAILED") }))
        assertEquals(null, GitHubTaskLifecycle.publicationFailureDetails(unknown, current)["original_failure_code"])
    }

    @Test fun blockedExtractionRepairPreservesItsReasonAndConcreteActionAcrossReportProjections() {
        val actions = mapOf(
            "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" to "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT",
            "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" to "INSPECT_SAVED_EXTRACTION_STATE",
            "GITHUB_EXTRACTION_INPUT_LIMIT" to "UPDATE_EXTRACTION_INPUT_CAPACITY"
        )
        for ((code, action) in actions) {
            val verdict = buildJsonObject {
                put("failure_code", code)
                put("retryable_without_new_input", false)
                put("evidence_retention_complete", true)
                put(
                    "verification_failure",
                    buildJsonObject {
                        put("code", code)
                        put("failed_stage", "claim_extraction")
                        put("recovery_action", action)
                        put("batch", 2)
                    }
                )
            }
            for (retained in listOf(true, false)) {
                val details = GitHubTaskLifecycle.acceptanceFailureDetails(verdict, retainedReport = retained)
                assertEquals(JsonPrimitive(code), details["reason_code"])
                assertEquals(JsonPrimitive(action), details["recovery_action"])
                assertEquals(JsonPrimitive(false), details["retryable_without_new_input"])
                assertEquals(JsonPrimitive(false), details["resume_allowed"])
                assertEquals(JsonPrimitive(false), details["user_verification_retry_allowed"])
                val metadata = GitHubTaskLifecycle.failureMetadata(ProviderEvent.Failed("Saved extraction requires inspection", errorCode = code, failureDetails = details))
                assertEquals(JsonPrimitive(false), metadata["retryable_without_new_input"])
                assertEquals(JsonPrimitive(action), metadata["recovery_action"])
            }
        }
    }

    @Test fun reasoningOnlyBlockKeepsExecutionAndPartialDeliveryDistinctAcrossRetainedReports() = runBlocking {
        val rows = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "o/r", "main", emptySet(), save = { key, value -> rows[key] = value })
        val progress = GitHubNoOutputProgress(null, revised = false, maximumRepairs = 0)
        assertFalse(progress.observe("", "Earlier useful answer", 19128, "stop", "last-invocation", "a".repeat(64), limited = false))
        val failure = progress.failure("Earlier useful answer")
        assertEquals(GitHubTaskLifecycle.State.BLOCKED, GitHubTaskLifecycle.progress(failure, receiptCount = 5))
        val metadata = GitHubTaskLifecycle.failureMetadata(failure)
        val verdict = book.retainVerdict(
            JsonObject(
                metadata + buildJsonObject {
                    put("task_outcome", failure.taskOutcome)
                    put("partial", true)
                    put("completion_verified", false)
                    put("response_delivered", true)
                    put("original_failure", requireNotNull(failure.failureDetails))
                }
            )
        )
        assertEquals(JsonPrimitive("BLOCKED"), verdict["task_state"])
        assertEquals(JsonPrimitive("BLOCKED"), verdict["task_outcome"])
        for (projection in listOf(metadata, metadata.getValue("failure_outcome") as JsonObject, verdict, GitHubTaskLifecycle.acceptanceFailureDetails(verdict, retainedReport = true))) {
            assertEquals(JsonPrimitive("PARTIAL_DRAFT"), projection["delivery_state"])
            assertEquals(JsonPrimitive("REASONING_ONLY"), (projection["output_progress"] as JsonObject)["no_output_kind"])
            assertEquals(JsonPrimitive(19128), (projection["output_progress"] as JsonObject)["reasoning_bytes"])
            assertFalse(projection.toString().contains("Earlier useful answer"))
        }
        assertEquals(GitHubTaskLifecycle.State.BLOCKED, GitHubTaskLifecycle.terminal(verdict))
    }

    @Test fun retainedExtractionReportDoesNotPresentHistoricalAttemptFactsAsFreshDispatch() {
        val verdict = buildJsonObject {
            put("failure_code", "GITHUB_EXTRACTION_FAILED")
            put(
                "verification_failure",
                buildJsonObject {
                    put("code", "GITHUB_EXTRACTION_FAILED")
                    put("failed_stage", "claim_extraction")
                    put("invocation_id", "historical-extraction")
                    put("dispatched", true)
                    put("remote_acceptance", "UNKNOWN")
                    put("http_status", 503)
                    put("batch", 2)
                }
            )
            put("extraction_batches_completed", 1)
            put("extraction_batches_total", 3)
        }
        val retained = GitHubTaskLifecycle.acceptanceFailureDetails(verdict, retainedReport = true)
        assertEquals(JsonPrimitive("claim_extraction"), retained["failed_stage"])
        assertEquals(JsonPrimitive("GITHUB_EXTRACTION_FAILED"), retained["failure_code"])
        assertEquals(JsonPrimitive(2), retained["extraction_batch"])
        assertEquals(JsonPrimitive(1), retained["extraction_batches_completed"])
        assertEquals(JsonPrimitive(3), retained["extraction_batches_total"])
        for (key in listOf("invocation_id", "dispatched", "remote_acceptance", "http_status")) assertFalse(retained.containsKey(key))

        val primary = JsonObject(verdict + ("original_failure" to buildJsonObject { put("failed_stage", "answer_review") }))
        val primaryDetails = GitHubTaskLifecycle.acceptanceFailureDetails(primary)
        assertEquals(JsonPrimitive("answer_review"), primaryDetails["failed_stage"])
        for (key in listOf("invocation_id", "dispatched", "remote_acceptance", "http_status")) assertFalse(primaryDetails.containsKey(key))

        val unresolved = JsonObject(verdict + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        val reconciliation = GitHubTaskLifecycle.acceptanceFailureDetails(unresolved)
        assertEquals(JsonPrimitive("tool_reconciliation"), reconciliation["failed_stage"])
        assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), reconciliation["recovery_action"])
        for (key in listOf("failure_code", "reason_code", "invocation_id", "dispatched", "remote_acceptance", "http_status")) assertFalse(reconciliation.containsKey(key))
    }

    private fun answer(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
    }

    @Test fun everyStageKeepsItsConfirmedReceiptWhenItsProcessRestarts() = runBlocking {
        for (stage in listOf("reading", "editing", "testing", "pushing", "ci_monitoring")) {
            val rows = linkedMapOf<String, JsonObject>()
            fun book() = GitHubEvidenceBook(
                "task-$stage",
                "owner/repo",
                "main",
                setOf("github_context"),
                save = { key, value -> rows[key] = value },
                load = { rows[it] },
                retainedIds = { rows.keys.filter { it.startsWith("ev_") } },
                latestVerdict = { rows.currentGitHubVerificationOrNull() }
            )
            val original = book()
            original.retainProgress("Implement the task", emptyList())
            val plan = rows.values.single { it["task_state"] == JsonPrimitive("PLANNED") }
            assertEquals(JsonPrimitive(false), plan["completion_verified"])
            assertEquals(JsonPrimitive(false), plan["response_prepared"])
            assertEquals(JsonPrimitive(false), plan["response_delivered"])
            assertEquals(JsonPrimitive("RUNNING"), rows.currentGitHubVerification()["task_state"])
            val call = ProviderEvent.ToolCall("confirmed-$stage", "github_context", JsonObject(emptyMap()))
            original.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(JsonObject(mapOf("confirmed" to JsonPrimitive(stage)))), false))
            original.retainProgress("Implement the task", emptyList(), "NETWORK_ERROR", ProviderEvent.Failed("Connection reset", errorCode = "NETWORK_ERROR", failureDetails = buildJsonObject { put("failed_stage", stage) }))
            val restored = book()
            restored.restore()
            assertEquals(1, restored.snapshot().first.size)
            assertEquals(JsonPrimitive("PARTIAL"), restored.diagnostic()?.get("task_state"))
            assertEquals(JsonPrimitive(stage), restored.diagnostic()?.get("failed_stage"))
            assertFalse(restored.diagnostic()!!.containsKey("failed_stage_dispatched"))
            restored.observe(call, AgentToolResult(call.callId, ToolResultContent.Text("Duplicate response"), false))
            assertEquals(1, restored.snapshot().first.size)
        }
    }

    @Test fun reviewPrerequisitesBlockBeforeDispatchAndRetainDraft() = runBlocking {
        val rows = mutableMapOf<String, JsonObject>()
        val checkpoint = GitHubReviewCheckpoint("", { rows[it] }, { key, value -> rows[key] = value })
        val output = GitHubReviewedSession(answer("Saved draft"), GitHubReviewEvidence(), "", 8192, { _, _ -> error("Missing task must block before reviewer dispatch") }, {}, checkpoint = checkpoint)
            .streamRound(emptyList(), emptyList()).toList()
        val failure = output.last() as ProviderEvent.Failed
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonArray(listOf(JsonPrimitive("ORIGINAL_TASK"))), failure.failureDetails?.get("missing_requirements"))
        assertEquals("Saved draft", checkpoint.load()?.draft)
        assertEquals(JsonPrimitive("answer_review"), rows["active"]?.get("failed_stage"))
        assertTrue(output.none { it is ProviderEvent.TextDelta })
    }

    @Test fun reviewerProviderFailurePreservesOriginalPhaseAndExplicitResumePolicy() {
        val metadata = GitHubTaskLifecycle.failureMetadata(
            ProviderEvent.Failed(
                "Reviewer exhausted its repair budget",
                errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED",
                taskOutcome = "BLOCKED",
                failureDetails = buildJsonObject {
                    put("failed_stage", "provider_generation")
                    put("review_stage", "answer_review")
                    put("automatic_retry_allowed", false)
                    put("user_resumable", true)
                    put("resume_requires_changed_input_or_configuration", true)
                }
            )
        )
        for (projection in listOf(metadata, metadata.getValue("failure_outcome") as JsonObject)) {
            assertEquals(JsonPrimitive("COMPLETION_REPAIR_BUDGET_EXHAUSTED"), projection["failure_code"])
            assertEquals(JsonPrimitive("provider_generation"), projection["failed_stage"])
            assertEquals(JsonPrimitive("answer_review"), projection["review_stage"])
            assertEquals(JsonPrimitive(false), projection["automatic_retry_allowed"])
            assertEquals(JsonPrimitive(true), projection["user_resumable"])
            assertEquals(JsonPrimitive(true), projection["resume_requires_changed_input_or_configuration"])
            assertEquals(JsonPrimitive(false), projection["retryable_without_new_input"])
            assertFalse(projection.containsKey("failed_stage_dispatched"))
        }
    }

    @Test fun explicitReviewStageIdentifiesReviewEvenWithoutReviewPrefixedFailureCode() {
        val metadata = GitHubTaskLifecycle.failureMetadata(
            ProviderEvent.Failed(
                "Reviewer failed before a detailed receipt was retained",
                errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED",
                failureDetails = buildJsonObject { put("review_stage", "answer_review") }
            )
        )
        assertEquals(JsonPrimitive("answer_review"), metadata["failed_stage"])
        assertEquals(JsonPrimitive("answer_review"), metadata["review_stage"])
    }

    @Test fun changedReviewerResumesSameDraftButUnchangedReviewStaysBlocked() = runBlocking {
        val rows = mutableMapOf<String, JsonObject>()
        fun checkpoint() = GitHubReviewCheckpoint("task", { rows[it] }, { key, value -> rows[key] = value })
        checkpoint().save("Retained candidate", emptyList(), 8192, "old-config")
        checkpoint().failed("GITHUB_REVIEW_REQUIRED")
        val noGeneration = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Saved work must not regenerate")
        }
        var reviews = 0
        fun gate(revision: String) = GitHubReviewedSession(noGeneration, GitHubReviewEvidence(), "task", 8192, { _, _ ->
            reviews++
            answer("""{"schema_version":1,"verdict":"PASS","reason":"Retained evidence checked.","reviewed_ids":[],"issues":[],"verified_claims":[]}""")
        }, {}, checkpoint = checkpoint(), reviewerRevision = revision)
        val blocked = gate("old-config").streamRound(emptyList(), emptyList()).toList()
        assertEquals("BLOCKED", (blocked.last() as ProviderEvent.Failed).taskOutcome)
        assertEquals(0, reviews)
        val resumed = gate("new-config").streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.Completed, resumed.last())
        assertEquals("Retained candidate", resumed.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(1, reviews)
    }

    @Test fun modelCompletionCannotBecomeTaskCompletionBeforeAcceptanceAndDelivery() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "o/r", "main", emptySet(), save = { key, value -> saved[key] = value })
        val complete = buildJsonObject {
            put("task_outcome", "COMPLETED")
            put("completion_verified", true)
            put("model_round_finished", true)
            put("requirements", JsonArray(listOf(requirement("PASSED"))))
        }
        book.retainVerdict(complete)
        assertEquals(JsonPrimitive("PARTIAL"), saved.currentGitHubVerification()["task_state"])
        book.retainVerdict(JsonObject(complete + ("response_delivered" to JsonPrimitive(true))))
        assertEquals(JsonPrimitive("COMPLETED"), saved.currentGitHubVerification()["task_state"])
        book.retainVerdict(JsonObject(complete + mapOf("response_delivered" to JsonPrimitive(true), "completion_verified" to JsonPrimitive(false))))
        assertEquals(JsonPrimitive("PARTIAL"), saved.currentGitHubVerification()["task_state"])
    }

    @Test fun missingEmptyFailedOrExcludedChecklistCannotEstablishCompletion() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "o/r", "main", emptySet(), save = { key, value -> saved[key] = value })
        for (rows in listOf(null, emptyList(), listOf(requirement("FAILED")), listOf(requirement("BLOCKED")), listOf(requirement("UNTESTED")), listOf(requirement("PASSED", required = false)), listOf(requirement("PASSED"), requirement("FAILED")))) {
            book.retainVerdict(
                buildJsonObject {
                    put("task_outcome", "COMPLETED")
                    put("completion_verified", true)
                    put("response_delivered", true)
                    rows?.let { put("requirements", JsonArray(it)) }
                    // A saved stale projection cannot override the current checklist.
                    put("acceptance_ledger", buildJsonObject { put("completion_verified", true) })
                }
            )
            val retained = saved.currentGitHubVerification()
            assertEquals(JsonPrimitive("PARTIAL"), retained["task_state"])
            assertEquals(JsonPrimitive("PARTIAL"), retained["task_outcome"])
            assertEquals(JsonPrimitive(false), retained["completion_verified"])
            assertEquals(JsonPrimitive(false), (retained["acceptance_ledger"] as JsonObject)["completion_verified"])
        }
    }

    @Test fun verifiedInformationalChecklistCanCompleteWithoutImplementationReceipts() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "o/r", "main", emptySet(), save = { key, value -> saved[key] = value })
        val assessment = GitHubRequestCompletion.evaluate("Explain how branches work", listOf(buildJsonObject { put("status", "VERIFIED") }), JsonObject(emptyMap()), emptyMap())
        book.retainVerdict(JsonObject(assessment + ("response_delivered" to JsonPrimitive(true))))
        assertEquals(JsonPrimitive("COMPLETED"), saved.currentGitHubVerification()["task_state"])
        assertEquals(JsonPrimitive(true), (saved.currentGitHubVerification()["acceptance_ledger"] as JsonObject)["completion_verified"])
    }

    private fun requirement(status: String, required: Boolean = true) = buildJsonObject {
        put("id", status)
        put("requirement", "Requested acceptance criterion")
        put("required", required)
        put("status", status)
    }

    @Test fun evidenceRetentionLimitDoesNotMakeBlockedReviewAutomaticallyResumable() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "o/r", "main", setOf("github_context"), save = { key, value -> saved[key] = value }, retentionLimitRecords = 1)
        for (id in listOf("one", "two")) {
            book.observe(ProviderEvent.ToolCall(id, "github_context", JsonObject(emptyMap())), AgentToolResult(id, ToolResultContent.Text("Confirmed evidence"), false))
        }
        book.retainVerdict(
            buildJsonObject {
                put("task_outcome", "BLOCKED")
                put("completion_verified", false)
                put("failure_code", "GITHUB_REVIEW_BLOCKED")
            }
        )
        val verdict = saved.currentGitHubVerification()
        assertEquals(JsonPrimitive(false), verdict["evidence_retention_complete"])
        assertEquals(JsonPrimitive("BLOCKED"), verdict["task_outcome"])
        assertEquals(JsonPrimitive("BLOCKED"), verdict["task_state"])
    }
}
