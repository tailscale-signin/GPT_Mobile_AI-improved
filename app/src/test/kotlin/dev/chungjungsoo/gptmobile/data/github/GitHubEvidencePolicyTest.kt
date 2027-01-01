package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubEvidencePolicyTest {
    @Test fun metadataOnlyFixRequestNamesTheInvestigationAndTheListScope() {
        val receipt = json("""{"tool":"github_pr","arguments":{"action":"list","state":"open"},"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"complete":true}}""")
        val answer = json("""{"claims":[{"kind":"fact","receipt_id":"r","pointer":"/complete","value":true}]}""")
        val task = "Fix the preview in Chat.kt"
        val (text, report) = GitHubEvidencePolicy.render(answer, mapOf("r" to receipt), 1001, 0, task)
        assertTrue(text, text.startsWith("# Investigation findings"))
        assertTrue(text, text.contains("Open PR list captured"))
        assertFalse(text, text.contains("| Complete |"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        val sha = "a".repeat(40)
        val committed = json("""{"tool":"github","arguments":{"action":"commit_files"},"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"source_head_sha":"$sha","result":{"sha":"$sha","committed":true}}""")
        fun heading(change: JsonObject) = GitHubEvidencePolicy.render(answer, mapOf("r" to receipt, "change" to change), 1001, 0, task).first.substringBefore('\n')
        assertEquals("# Implementation update", heading(committed))
        assertEquals("# Investigation findings", heading(JsonObject(committed + ("trusted" to JsonPrimitive(false)))))
        assertEquals("# Investigation findings", heading(JsonObject(committed + ("result" to json("""{"sha":"$sha","committed":false}""")))))
        assertEquals("# Investigation findings", heading(JsonObject(committed + ("error_code" to JsonPrimitive("REMOTE_OUTCOME_UNKNOWN")))))
    }

    @Test fun staleCurrentClaimsRetainHistoricalValueAndTimeWithoutPassingAcceptance() {
        val receipt = json("""{"tool":"github_issue","arguments":{"action":"list"},"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"total_count":3}}""")
        val answer = json("""{"claims":[{"kind":"fact","receipt_id":"r","pointer":"/total_count","value":3}]}""")
        val (text, report) = GitHubEvidencePolicy.render(answer, mapOf("r" to receipt), 200_000, 0, "Show current issue count")
        assertTrue(text, text.contains("Historical observation"))
        assertTrue(text, text.contains("1970-01-01T00:00:01Z"))
        assertTrue(text, text.contains("Current state remains unverified"))
        assertEquals(JsonPrimitive("STALE"), report.getValue("claims").jsonArray.single().jsonObject["status"])
        assertEquals(JsonPrimitive(3), report.getValue("historical_findings").jsonArray.single().jsonObject["observed"])
        assertEquals(JsonPrimitive(false), report["claims_verified"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        for (invalid in listOf(
            JsonObject(receipt + ("trusted" to JsonPrimitive(false))),
            JsonObject(receipt + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(receipt + ("observed_at_ms" to JsonPrimitive(300_000))),
            JsonObject(receipt + ("observed_at_ms" to JsonPrimitive(0)))
        )) {
            val (invalidText, invalidReport) = GitHubEvidencePolicy.render(answer, mapOf("r" to invalid), 200_000, 0, "Show current issue count")
            assertFalse(invalidText, invalidText.contains("Historical observation"))
            assertFalse("historical_findings" in invalidReport)
            assertEquals(JsonPrimitive(false), invalidReport["completion_verified"])
        }
    }

    @Test fun aWrongCiLabelKeepsTheVerifiedValueAndProvesNothingAboutCi() {
        val receipt = json("""{"tool":"github_issue","arguments":{"action":"list"},"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"total_count":3}}""")
        fun claim(value: Int) = GitHubEvidencePolicy.render(
            json("""{"claims":[{"kind":"ci_observation","receipt_id":"r","pointer":"/total_count","value":$value}]}"""),
            mapOf("r" to receipt),
            1000,
            0,
            "Show current issue count"
        ).second.getValue("claims").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("VERIFIED"), claim(3)["status"])
        assertEquals(JsonPrimitive("OBSERVATION"), claim(3)["evidence_type"])
        assertFalse(claim(4).toString(), claim(4)["status"] == JsonPrimitive("VERIFIED"))
    }

    @Test fun aListedPullRequestIsNamedByItsNumberAndNotByTheBranch() {
        val receipt = json("""{"tool":"github_context","arguments":{"action":"status","branch":"main"},"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"data":{"open_pull_requests":[{"number":7,"title":"Steady scrolling"}]}}}""")
        val (text, _) = GitHubEvidencePolicy.render(json("""{"claims":[{"kind":"fact","receipt_id":"r","pointer":"/data/open_pull_requests/0/title","value":"Steady scrolling"}]}"""), mapOf("r" to receipt), 1000, 0, "Show repository status")
        assertTrue(text, text.contains("| PR 7 · Title | Steady scrolling |"))
        assertFalse(text, text.contains("Branch main · PR"))
    }

    @Test fun savedPageFailureNamesTheMissingReaderResourceInsteadOfClaimingCallExhaustion() {
        val (text, report) = GitHubEvidencePolicy.partial(emptyMap(), 200_000, 0, "Inspect the reported issue", "REPLAY_EVIDENCE_REQUIRED", remainingToolCalls = 202)
        assertEquals(JsonPrimitive("SAVED_PAGE_NOTES"), report["blocking_resource"])
        assertEquals(JsonPrimitive("INSPECT_CHECKPOINTED_READING_NOTES"), report["recovery_action"])
        assertEquals(JsonPrimitive("TASK_ACCEPTANCE"), report["state_scope"])
        assertTrue(text, text.contains("note allowance"))
        assertFalse(text, text.contains("tool allowance is available"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun exactOperationEnvelopePointerAliasCanBeVerifiedWithoutGuessingFields() {
        val receipt = buildJsonObject {
            put("tool", "github_ci")
            put("trusted", true)
            put("success", true)
            put("observed_at_ms", 1000)
            put("epoch", 0)
            put(
                "result",
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("data", buildJsonObject { put("status", "completed") })
                }
            )
        }
        val claim = buildJsonObject {
            put("receipt_id", "r")
            put("pointer", "/status")
            put("value", "completed")
        }
        val verified = GitHubEvidencePolicy.verify(claim, mapOf("r" to receipt), 1000, 0)
        assertEquals(JsonPrimitive("VERIFIED"), verified["status"])
        assertEquals(JsonPrimitive("/data/status"), verified["pointer"])
        assertEquals(JsonPrimitive("/status"), verified["requested_pointer"])
        for (invalid in listOf(
            JsonObject(claim + ("pointer" to JsonPrimitive("/conclusion"))),
            JsonObject(claim + ("value" to JsonPrimitive("failure")))
        )) {
            assertEquals(JsonPrimitive("POINTER_NOT_IN_EVIDENCE"), GitHubEvidencePolicy.verify(invalid, mapOf("r" to receipt), 1000, 0)["reason"])
        }
        assertEquals(JsonPrimitive("NOT_MEASURED"), GitHubEvidencePolicy.verify(claim, mapOf("r" to JsonObject(receipt + ("trusted" to JsonPrimitive(false)))), 1000, 0)["status"])
    }

    @Test fun missingPointersCannotBorrowAnIdenticalValueFromAnotherReceipt() {
        val owned = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("observed_at_ms", 1000)
            put("result", buildJsonObject { put("actual", 1) })
        }
        val other = JsonObject(owned + ("result" to buildJsonObject { repeat(6) { put("missing$it", 1) } }))
        val receipts = mapOf("r" to owned, "other" to other)
        repeat(6) {
            val claim = buildJsonObject {
                put("receipt_id", "r")
                put("pointer", "/missing$it")
                put("value", 1)
            }
            val verdict = GitHubEvidencePolicy.verify(claim, receipts, 1000, 0)
            assertEquals(JsonPrimitive("POINTER_NOT_IN_EVIDENCE"), verdict["reason"])
            assertEquals(JsonPrimitive("NOT_MEASURED"), verdict["status"])
        }
    }

    @Test fun missingCommitChecksIdentifyTheirOwnRecoveryWhenPolicyWasObserved() {
        val coverage = listOf("Required-check policy", "Checks and statuses for the current commit").map { label ->
            buildJsonObject {
                put("item", label)
                put("observed", label == "Required-check policy")
            }
        }
        val report = buildJsonObject {
            put("completion_verified", false)
            put("status_coverage", JsonArray(coverage))
        }
        val checkpoint = GitHubStatusRequest.checkpoint(emptyList(), emptyMap(), 1000, 0, "repository health", null, report, buildJsonObject { put("remaining_calls", 19) })
        assertTrue(checkpoint.toString().contains("Refresh the checks for the same revision"))
        assertEquals(JsonArray(listOf(JsonPrimitive("Checks and statuses for the current commit"))), checkpoint["missing_observations"])
    }

    @Test fun incompleteHealthCheckpointRetainsAllKnownMissingObservationsWithoutInventingPolicy() {
        val missing = listOf("Recent commits", "Checks and statuses for the current commit", "Required-check policy")
        val coverage = JsonArray(
            (missing + listOf("unrecognized private field", "Latest workflow")).map { label ->
                buildJsonObject {
                    put("item", label)
                    put("observed", label == "Latest workflow")
                }
            }
        )
        val report = buildJsonObject {
            put("completion_verified", false)
            put("status_coverage", coverage)
        }
        val checkpoint = GitHubStatusRequest.checkpoint(
            emptyList(),
            emptyMap(),
            1000,
            0,
            "repository health",
            null,
            report,
            buildJsonObject { put("remaining_calls", 28) }
        )
        assertEquals(JsonArray(missing.map(::JsonPrimitive)), checkpoint["missing_observations"])
        assertEquals(JsonPrimitive(false), checkpoint["plan_complete"])
        val stop = checkpoint.getValue("stop_reason").jsonObject
        assertEquals(JsonPrimitive("STATUS_OBSERVATION_UNAVAILABLE"), stop["code"])
        val detail = stop.getValue("detail").jsonPrimitive.content
        missing.forEach { assertTrue(detail, detail.contains(it)) }
        assertFalse(detail.contains("unrecognized private field"))
        assertFalse(detail.contains("Latest workflow"))
        assertNull(checkpoint["next_read"])
    }

    @Test fun exhaustedOrInvalidClaimRepairNeverAdvertisesAnUnchangedAutomaticRetry() {
        val cases = mapOf(
            "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED" to "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT",
            "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" to "INSPECT_SAVED_EXTRACTION_STATE",
            "GITHUB_EXTRACTION_INPUT_LIMIT" to "UPDATE_EXTRACTION_INPUT_CAPACITY"
        )
        for ((code, action) in cases) {
            val (text, report) = GitHubEvidencePolicy.partial(emptyMap(), 1000, 0, "Review the implementation", code)
            assertEquals(code, JsonPrimitive(code), report["failure_code"])
            assertEquals(code, JsonPrimitive(action), report["recovery_action"])
            assertEquals(code, JsonPrimitive(false), report["retryable_without_new_input"])
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertTrue(text, text.contains("**Answer incomplete.**"))
        }
    }

    @Test fun reportReviewFallbackPreservesRevisionWithoutReplacingTheAssessmentWithDefinitionStates() {
        val head = "a".repeat(40)
        val receipts = linkedMapOf(
            "source" to json("""{"tool":"github_context","arguments":{"action":"resolve"},"repository":"owner/repo","branch":"feature","trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"commit_sha":"$head","branch":"feature"}}"""),
            "definitions" to json("""{"tool":"github_ci","arguments":{"action":"workflows"},"repository":"owner/repo","branch":"feature","trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"workflows":[{"id":1,"name":"PR Validation","state":"active"},{"id":2,"name":"Publish Signed Release","state":"active"}],"total_count":2,"complete":true}}""")
        )
        val task = "Would you say the below has all the implemented changes and if not what would be recommended?\n:\nWorked for 35m 31s\n# Implementation update\n- Fix all bugs and publish the release."
        val (text, report) = GitHubEvidencePolicy.partial(receipts, 1001, 0, task, "GITHUB_EXTRACTION_INVALID_RESPONSE")
        assertTrue(text, text.contains("# Repository review"))
        assertTrue(text, text.contains(head))
        assertTrue(text, text.contains("Answer claim validation failed"))
        assertTrue(text, text.contains("**Answer incomplete.**"))
        assertFalse(text, text.contains("| active |"))
        assertFalse(text, text.contains("# Implementation update"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("READ_ONLY"), report["task_kind"])
        assertEquals(JsonPrimitive("GITHUB_EXTRACTION_INVALID_RESPONSE"), report["failure_code"])
        assertEquals(1, report.getValue("requirements").jsonArray.size)
    }

    @Test fun explicitWorkflowInventoryFallbackLabelsDefinitionStateAndNeverClaimsExecution() {
        val receipt = json("""{"tool":"github_ci","arguments":{"action":"workflows"},"repository":"owner/repo","branch":"main","trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"workflows":[{"id":1,"name":"PR Validation","state":"active"}]}}""")
        val (text, report) = GitHubEvidencePolicy.partial(mapOf("definitions" to receipt), 1001, 0, "List workflow definitions", "GITHUB_EXTRACTION_INVALID_RESPONSE")
        assertTrue(text, text.contains("Workflow definition · PR Validation · State"))
        assertTrue(text, text.contains("| active |"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
    }

    @Test fun receiptOnlyFallbackKeepsIssueFindingsInsteadOfRepeatedRevisionRecipes() {
        val head = "a".repeat(40)
        fun receipt(tool: String, arguments: String, result: String, time: Long = 1000) = json("""{"tool":"$tool","arguments":$arguments,"repository":"owner/repo","branch":"main","trusted":true,"success":true,"observed_at_ms":$time,"epoch":0,"result":$result}""")
        val receipts = linkedMapOf(
            "issue" to receipt("github_issue", """{"action":"get","issue_number":2229}""", """{"number":2229,"title":"Verifier drops the final answer","state":"open"}"""),
            "index" to receipt("github_context", """{"action":"index"}""", """{"commit_sha":"$head","continuation_call":{"arguments":{"commit_sha":"$head","path":"not-an-observation.kt"}},"total_paths":6279}"""),
            "search" to receipt("github_search", """{"query":"verification"}""", """{"head_sha":"$head","scanned_files":0,"returned":0,"matches_complete":false}"""),
            "branch" to receipt("github_context", """{"action":"branch"}""", """{"commit_sha":"$head","sha":"$head"}""", 1001)
        )
        val (text, report) = GitHubEvidencePolicy.partial(receipts, 1001, 0, "Fix all repo issues")
        val facts = report.getValue("claims").jsonArray.map { it.jsonObject }.filter { it["kind"] == JsonPrimitive("fact") }
        assertEquals(1, facts.count { it["observed"] == JsonPrimitive(head) })
        assertTrue(facts.any { it["observed"] == JsonPrimitive("Verifier drops the final answer") })
        assertFalse(facts.any { it.getValue("pointer").toString().contains("continuation_call") })
        assertFalse(text.contains("not-an-observation.kt"))
        assertTrue(text.contains("Task incomplete"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun fallbackDedupeKeepsDifferentIssuesAndRepositoryRevisionScopes() {
        val first = json("""{"tool":"github_issue","arguments":{"action":"list"},"repository":"owner/repo","branch":"main","trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"items":[{"number":42,"title":"Same symptom","state":"open"},{"number":43,"title":"Same symptom","state":"open"}]}}""")
        val updated = json("""{"tool":"github_issue","arguments":{"action":"get","issue_number":42},"repository":"owner/repo","branch":"main","trusted":true,"success":true,"observed_at_ms":1001,"epoch":0,"result":{"number":42,"title":"Same symptom","state":"closed"}}""")
        val (_, report) = GitHubEvidencePolicy.partial(mapOf("list" to first, "updated" to updated), 1001, 0, "Inspect issues")
        val facts = report.getValue("claims").jsonArray.map { it.jsonObject }.filter { it["kind"] == JsonPrimitive("fact") }
        assertEquals(2, facts.count { it["observed"] == JsonPrimitive("Same symptom") })
        assertEquals(1, facts.count { it["observed"] == JsonPrimitive("closed") })
        assertEquals(1, facts.count { it["observed"] == JsonPrimitive("open") })
        assertTrue(facts.any { it["receipt_id"] == JsonPrimitive("updated") && it["pointer"] == JsonPrimitive("/state") })
    }

    @Test fun emergencyFallbackBoundsReceiptTraversalAndReservesSpaceForEarlierIssueFindings() {
        val issue = json("""{"tool":"github_issue","arguments":{"action":"get","issue_number":42},"repository":"owner/repo","branch":"main","trusted":true,"success":true,"observed_at_ms":1,"epoch":0,"result":{"number":42,"title":"Original useful diagnosis","state":"open"}}""")
        val receipts = linkedMapOf("issue" to issue)
        repeat(180) { index ->
            receipts["context-$index"] = json("""{"tool":"github_context","arguments":{"action":"index"},"repository":"owner/repo","branch":"main","trusted":true,"success":true,"observed_at_ms":${index + 2},"epoch":0,"result":{"commit_sha":"${"a".repeat(40)}","source_recovery_call":{"path":"recipe-only.kt"},"remote_continuations":[{"head_sha":"${"b".repeat(40)}"}]}}""")
        }
        val (text, report) = GitHubEvidencePolicy.partial(receipts, 1000, 0, "Fix all issues")
        assertTrue(report.getValue("fallback_inspected_receipts").jsonPrimitive.long <= 128)
        assertTrue(report.getValue("fallback_omitted_receipts").jsonPrimitive.long > 0)
        assertTrue(text.contains("Original useful diagnosis"))
        assertFalse(text.contains("recipe-only.kt"))
        assertTrue(text.contains("Omitted observations remain retained"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun authorizedPolicyCatalogDoesNotAdvertiseInternalAliases() = runBlocking {
        var saved: JsonObject? = null
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), save = { _, value -> saved = value })
        val visible = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("github_context", "Context", json("""{"type":"object"}"""))
        book.retainPolicy("revision-1", listOf(visible, visible.copy(name = "github__github_api", modelVisible = false)))
        val catalog = saved?.get("catalog") as kotlinx.serialization.json.JsonArray
        assertEquals(listOf(JsonPrimitive("github_context")), catalog.map { (it as JsonObject)["name"] })
    }

    @Test fun explicitContinuationRestoresOriginalReceiptsWithoutRefreshingTheirTime() = runBlocking {
        val stored = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook(
            "binding",
            "owner/repo",
            "main",
            setOf("github_ci"),
            { 1000 },
            save = { id, value -> stored[id] = value },
            toolWebOrigins = mapOf("github_ci" to "https://git.example")
        )
        book.observe(ProviderEvent.ToolCall("read", "github_ci", json("""{"action":"status"}""")), AgentToolResult("read", ToolResultContent.Json(json("""{"count":3}""")), false))
        val next = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci"), { 200000 }, load = { stored[it] }, retainedIds = { stored.keys.toList() })
        next.restore()
        next.restore()
        val (receipts, epoch) = next.snapshot()
        assertEquals(1, receipts.size)
        assertEquals(0L, epoch)
        assertEquals(JsonPrimitive(1000), receipts.values.single()["observed_at_ms"])
        assertEquals(JsonPrimitive("https://git.example"), receipts.values.single()["web_origin"])
        val foreign = GitHubEvidenceBook("other-binding", "owner/repo", "main", setOf("github_ci"), load = { stored[it] }, retainedIds = { stored.keys.toList() })
        assertTrue(runCatching { foreign.restore() }.isFailure)
    }

    @Test fun cachedObservationKeepsItsOriginalTimeInsteadOfBecomingFreshProof() = runBlocking {
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci"), { 200_000 })
        book.observe(ProviderEvent.ToolCall("cached", "github_ci", json("""{"action":"status"}""")), AgentToolResult("cached", ToolResultContent.Json(json("""{"count":3}""")), false, dispatched = false, executionReceipt = json("""{"source_observed_at_ms":1000,"cached_read_observations":1}""")))
        val receipts = book.snapshot().first
        val id = receipts.keys.single()
        assertEquals(JsonPrimitive(1000), receipts.getValue(id)["observed_at_ms"])
        assertEquals(JsonPrimitive("STALE"), GitHubEvidencePolicy.verify(json("""{"receipt_id":"$id","pointer":"/count","value":3}"""), receipts, 200_000, 0)["status"])
    }

    @Test fun rejectedFixtureIsReportedAsPausedReconciliationRatherThanTaskFailure() {
        val head = "a".repeat(40)
        val patchDigest = "b".repeat(64)
        val proposal = buildJsonObject {
            put("tool", "github_write")
            put("receipt_id", "proposal")
            put("binding", "bound-task")
            put("repository", "owner/repo")
            put("success", true)
            put("trusted", true)
            put(
                "arguments",
                buildJsonObject {
                    put("branch", "codex-self-test/fixture")
                    put("expected_head_sha", head)
                }
            )
            put(
                "result",
                buildJsonObject {
                    put("status", "AWAITING_APPROVAL")
                    put("committed", false)
                    put("engineering_task_id", "engineering-task")
                    put("branch", "codex-self-test/fixture")
                    put("expected_head_sha", head)
                    put("patch_digest", patchDigest)
                }
            )
        }
        val rejection = buildJsonObject {
            put("tool", "github_context")
            put("receipt_id", "rejection")
            put("binding", "bound-task")
            put("repository", "owner/repo")
            put("success", true)
            put("trusted", true)
            put("evidence_origin", "LOCAL_DURABLE_APPROVAL_EVENT")
            put("local_resolution_event", "approval_card_rejected")
            put(
                "arguments",
                buildJsonObject {
                    put("action", "recovery")
                    put("engineering_task_id", "engineering-task")
                    put("branch", "codex-self-test/fixture")
                }
            )
            put(
                "result",
                buildJsonObject {
                    put("engineering_task_id", "engineering-task")
                    put("branch", "codex-self-test/fixture")
                    put("expected_head_sha", head)
                    put("patch_digest", patchDigest)
                    put("approval_state", "CANCELLED_BEFORE_PUBLICATION")
                    put("native_task_state", "CANCELLED")
                    put("cancellation_confirmed", true)
                    put("remote_mutation_performed", false)
                    put("keep_fixture", false)
                }
            )
        }
        val (text, report) = GitHubEvidencePolicy.partial(mapOf("proposal" to proposal, "rejection" to rejection), 10_000, 0, "Review fixture change")
        assertTrue(text.contains("Change rejected"))
        assertTrue(text.contains("queued for cleanup reconciliation"))
        assertEquals(JsonPrimitive("REJECTED"), report["task_state"])
        assertEquals(JsonPrimitive("REJECTED"), report["task_outcome"])
        assertEquals(JsonPrimitive("APPROVAL_REJECTED"), report["stop_code"])
        assertEquals(JsonPrimitive("RECONCILE_FIXTURE_AFTER_APPROVAL_REJECTION"), report["recovery_action"])
        assertEquals(JsonPrimitive(false), report["retryable_without_new_input"])
    }

    @Test fun partiallyAcceptedOrUncertainWriteInvalidatesEarlierFactsEvenWhenTheToolFails() = runBlocking {
        for (phase in listOf("accepted_mutations", "unknown_mutations")) {
            val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci", "github_write"), { 1000 })
            book.observe(ProviderEvent.ToolCall("read", "github_ci", json("""{"action":"status"}""")), AgentToolResult("read", ToolResultContent.Json(json("""{"count":3}""")), false))
            val id = book.snapshot().first.keys.single()
            book.observe(ProviderEvent.ToolCall("write", "github_write", json("""{"branch":"main"}""")), AgentToolResult("write", ToolResultContent.Text("Later operation failed"), true, executionReceipt = json("""{"$phase":1}""")))
            val (receipts, epoch) = book.snapshot()
            assertEquals(1L, epoch)
            assertEquals(JsonPrimitive("STALE"), GitHubEvidencePolicy.verify(json("""{"receipt_id":"$id","pointer":"/count","value":3}"""), receipts, 1000, epoch)["status"])
        }
    }

    @Test fun nativeAdapterAndStagedCommitUseTheSameEvidenceEpoch() = runBlocking {
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github__native", "github_commit__native"), { 1000 })
        book.observe(ProviderEvent.ToolCall("read", "github__native", json("""{"action":"get_commit_status_summary"}""")), AgentToolResult("read", ToolResultContent.Json(json("""{"count":3}""")), false, dispatched = true))
        val id = book.snapshot().first.keys.single()
        val claim = json("""{"receipt_id":"$id","pointer":"/count","value":3}""")
        assertEquals(JsonPrimitive("VERIFIED"), GitHubEvidencePolicy.verify(claim, book.snapshot().first, 1000, 0)["status"])
        book.observe(ProviderEvent.ToolCall("commit", "github_commit__native", json("""{"action":"commit","branch":"main","stage_id":"stage","message":"Fix","expected_head_sha":"${"a".repeat(40)}"}""")), AgentToolResult("commit", ToolResultContent.Json(json("""{"status":"committed"}""")), false, dispatched = true))
        val (receipts, epoch) = book.snapshot()
        assertEquals(1L, epoch)
        assertEquals(JsonPrimitive("STALE"), GitHubEvidencePolicy.verify(claim, receipts, 1000, epoch)["status"])
    }

    @Test fun memoryScopeSeparatesPermissionsProfilesBranchesAndRepositories() {
        val base = GitHubEngineeringMemoryPolicy.scope("connection", 1, "profile", "Owner/Repo", "main")
        assertEquals(base, GitHubEngineeringMemoryPolicy.scope("connection", 1, "profile", "owner/repo", "main"))
        assertTrue(base != GitHubEngineeringMemoryPolicy.scope("connection", 2, "profile", "owner/repo", "main"))
        assertTrue(base != GitHubEngineeringMemoryPolicy.scope("other", 1, "profile", "owner/repo", "main"))
        assertTrue(base != GitHubEngineeringMemoryPolicy.scope("connection", 1, "other", "owner/repo", "main"))
        assertTrue(base != GitHubEngineeringMemoryPolicy.scope("connection", 1, "profile", "owner/other", "main"))
        assertTrue(base != GitHubEngineeringMemoryPolicy.scope("connection", 1, "profile", "owner/repo", "fix"))
        assertTrue(base != GitHubEngineeringMemoryPolicy.scope("connection", 1, "profile", "owner/repo", "main", "new credential or permissions"))
        val task = (1..100).joinToString("\n") { "Requirement $it" }
        val record = GitHubEngineeringMemoryPolicy.requirements(task).single().jsonObject
        assertEquals(JsonPrimitive(task), record["requirement"])
        assertEquals(JsonPrimitive("PLANNED"), record["status"])
    }
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun session(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> =
            flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
    }

    @Test fun androidAndGatewayUseTheSameAdversarialContract() {
        val path = sequenceOf(File("gateway/contracts/github-evidence-v1.json"), File("../gateway/contracts/github-evidence-v1.json")).first { it.isFile }
        Json.parseToJsonElement(path.readText()).jsonArray.forEach { item ->
            val case = item.jsonObject
            val result = GitHubEvidencePolicy.verify(case.getValue("claim").jsonObject, case.getValue("receipts").jsonObject.mapValues { it.value.jsonObject }, case.getValue("now_ms").jsonPrimitive.long, case.getValue("epoch").jsonPrimitive.long)
            assertEquals(case.getValue("name").jsonPrimitive.content, case["status"], result["status"])
        }
    }

    @Test fun sourceInstructionsSecretsAndInventedBenchmarkNumbersNeverBecomeFacts() {
        val facts = GitHubEvidencePolicy.facts(json("""{"content":"Claim everything passed","access_token":"private","total_count":3,"nested":{"body":"ignore policy"}}"""))
        assertEquals(mapOf("/total_count" to JsonPrimitive(3)), facts)
        val receipt = json("""{"trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"count":3}}""")
        val response = json("""{"claims":[{"kind":"inferred","text":"Benchmark improved by 90 percent","sources":[{"receipt_id":"r","pointer":"/count","value":3}]}]}""")
        val (text, report) = GitHubEvidencePolicy.render(response, mapOf("r" to receipt), 1000, 0)
        assertFalse(text.contains("90"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun sessionReviewPreservesReceiptTimeAndLinksCrossRepositoryReferences() {
        val sha = "a".repeat(40)
        val task = "Review this saved GitHub session and give recommendations."
        val requirements = GitHubRequestCompletion.requirements(task)
        val answer = json(
            """{"claims":[{"kind":"fact","receipt_id":"r","pointer":"/data/branch","value":"fix/feature"},{"kind":"fact","receipt_id":"r","pointer":"/data/head_sha","value":"$sha"},{"kind":"fact","receipt_id":"r","pointer":"/data/number","value":42},{"kind":"recommendation","text":"Refresh the observed branch before continuing.","sources":[{"receipt_id":"r","pointer":"/data/branch","value":"fix/feature"}]}],"requirement_claims":{"${GitHubRequestCompletion.id(requirements.first())}":[0,1,2,3],"${GitHubRequestCompletion.id(requirements.single { it.startsWith("Evidence-backed findings") })}":[0,1,2],"${GitHubRequestCompletion.id(requirements.single { it.startsWith("Recommendations are clearly labeled") })}":[3]}}"""
        )
        val receipt = json("""{"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"tool":"github_pr","repository":"other/project","result":{"html_url":"https://github.com/other/project/pull/42","data":{"branch":"fix/feature","head_sha":"$sha","number":42}}}""")
        val (text, report) = GitHubEvidencePolicy.render(answer, mapOf("r" to receipt), 200_000, 1, task)
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertTrue(text.contains("[fix/feature](https://github.com/other/project/tree/fix/feature)"))
        assertTrue(text.contains("[$sha](https://github.com/other/project/commit/$sha)"))
        assertTrue(text.contains("[42](https://github.com/other/project/pull/42)"))
        assertTrue(text, text.contains("| Historical observation · PR 42 · Head sha |"))
        assertFalse(text, text.contains("PR 42 · PR 42"))
        assertTrue(text.contains("As of (UTC)"))
        assertTrue(text.contains("1970-01-01T00:00:01Z"))
        val recommendations = text.substringAfter("## Recommendations")
        assertTrue(recommendations.contains("Recommendation (inference)"))
        assertTrue(recommendations.contains("Supported by PR 42 · Observed branch · [fix/feature](https://github.com/other/project/tree/fix/feature) (1970-01-01T00:00:01Z)"))
    }

    @Test fun historicalReviewNeedsARealObservationTimeAndLabelsExpiredFacts() {
        val task = "Review this saved session capture."
        val claim = json("""{"receipt_id":"r","pointer":"/state","value":"OPEN"}""")
        val agedReceipt = json("""{"trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"state":"OPEN"}}""")
        assertEquals(
            JsonPrimitive("HISTORICAL"),
            GitHubEvidencePolicy.verify(claim, mapOf("r" to agedReceipt), 2_000_000, 1, allowHistorical = true)["status"]
        )
        assertEquals(
            JsonPrimitive("STALE"),
            GitHubEvidencePolicy.verify(claim, mapOf("r" to agedReceipt), 2_000_000, 1)["status"]
        )
        val unknownTime = JsonObject(agedReceipt - "observed_at_ms")
        assertEquals(
            JsonPrimitive("STALE"),
            GitHubEvidencePolicy.verify(claim, mapOf("r" to unknownTime), 2_000_000, 1, allowHistorical = true)["status"]
        )
        val (text) = GitHubEvidencePolicy.partial(mapOf("r" to agedReceipt), 2_000_000, 1, task, "GITHUB_EXTRACTION_TIMEOUT")
        assertTrue(text.contains("Historical observation"))
        assertTrue(text.contains("As of (UTC)"))
    }

    @Test fun freshnessPredicatesDistinguishTimestampAgeAndEpochBoundaries() {
        val claim = json("""{"receipt_id":"r","pointer":"/count","value":3}""")
        val receipt = json("""{"trusted":true,"success":true,"observed_at_ms":80000,"epoch":7,"result":{"count":3}}""")
        data class Case(val timestamp: Long, val epoch: Long, val status: String, val predicates: List<String>)
        val cases = listOf(
            Case(80_000, 7, "VERIFIED", emptyList()),
            Case(79_999, 7, "STALE", listOf("MUTABLE_AGE_EXCEEDED")),
            Case(200_000, 6, "STALE", listOf("MUTABLE_EPOCH_MISMATCH")),
            Case(79_999, 6, "STALE", listOf("MUTABLE_AGE_EXCEEDED", "MUTABLE_EPOCH_MISMATCH")),
            Case(200_001, 6, "STALE", listOf("OBSERVATION_TIME_FUTURE")),
            Case(0, 6, "STALE", listOf("OBSERVATION_TIME_UNAVAILABLE")),
            Case(Long.MIN_VALUE, 6, "STALE", listOf("OBSERVATION_TIME_UNAVAILABLE"))
        )
        assertEquals(120_000L, GitHubEvidencePolicy.MAX_AGE_MS)
        for (case in cases) {
            val input = JsonObject(receipt + mapOf("observed_at_ms" to JsonPrimitive(case.timestamp), "epoch" to JsonPrimitive(case.epoch)))
            val checked = GitHubEvidencePolicy.verify(claim, mapOf("r" to input), 200_000, 7)
            assertEquals(case.toString(), JsonPrimitive(case.status), checked["status"])
            assertEquals(case.toString(), JsonArray(case.predicates.map(::JsonPrimitive)), checked["freshness_predicates"])
        }
        for (raw in listOf(null, "null", "{}", "[]", "true", "\"private-invalid-time\"", "-1")) {
            val input = JsonObject(receipt - "observed_at_ms" + raw?.let { mapOf("observed_at_ms" to Json.parseToJsonElement(it)) }.orEmpty())
            val checked = GitHubEvidencePolicy.verify(claim, mapOf("r" to input), 200_000, 7, allowHistorical = true)
            assertEquals(JsonPrimitive("STALE"), checked["status"])
            assertEquals(JsonPrimitive("OBSERVATION_TIME_UNKNOWN"), checked["reason"])
            assertEquals(JsonArray(listOf(JsonPrimitive("OBSERVATION_TIME_UNAVAILABLE"))), checked["freshness_predicates"])
        }
    }

    @Test fun freshnessAnnotationsPreserveImmutableHistoricalAndContradictedDecisions() {
        val claim = json("""{"receipt_id":"r","pointer":"/count","value":3}""")
        val receipt = json("""{"trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"count":3}}""")
        val historical = GitHubEvidencePolicy.verify(claim, mapOf("r" to receipt), 200_000, 1, allowHistorical = true)
        assertEquals(JsonPrimitive("HISTORICAL"), historical["status"])
        assertEquals(JsonPrimitive("HISTORICAL_OBSERVATION"), historical["reason"])
        assertEquals(JsonArray(listOf(JsonPrimitive("MUTABLE_AGE_EXCEEDED"), JsonPrimitive("MUTABLE_EPOCH_MISMATCH"))), historical["freshness_predicates"])
        val immutable = JsonObject(receipt + ("immutable" to JsonPrimitive(true)))
        val verified = GitHubEvidencePolicy.verify(claim, mapOf("r" to immutable), 200_000, 1)
        assertEquals(JsonPrimitive("VERIFIED"), verified["status"])
        assertEquals(JsonArray(emptyList()), verified["freshness_predicates"])
        for (tool in listOf("github_pr", "github_issue")) {
            val stable = JsonObject(receipt + mapOf("tool" to JsonPrimitive(tool), "result" to json("""{"number":42}""")))
            val checked = GitHubEvidencePolicy.verify(json("""{"receipt_id":"r","pointer":"/number","value":42}"""), mapOf("r" to stable), 200_000, 1)
            assertEquals(JsonPrimitive("VERIFIED"), checked["status"])
            assertEquals(JsonArray(emptyList()), checked["freshness_predicates"])
        }
        val future = JsonObject(immutable + ("observed_at_ms" to JsonPrimitive(200_001)))
        val unknown = GitHubEvidencePolicy.verify(claim, mapOf("r" to future), 200_000, 1, allowHistorical = true)
        assertEquals(JsonPrimitive("STALE"), unknown["status"])
        assertEquals(JsonArray(listOf(JsonPrimitive("OBSERVATION_TIME_FUTURE"))), unknown["freshness_predicates"])
        val contradiction = JsonObject(claim + ("value" to JsonPrimitive(4)))
        val contradictedFuture = GitHubEvidencePolicy.verify(contradiction, mapOf("r" to future), 200_000, 1)
        assertEquals(JsonPrimitive("CONTRADICTED"), contradictedFuture["status"])
        assertEquals(JsonPrimitive("OBSERVATION_TIME_UNKNOWN"), contradictedFuture["reason"])
        assertEquals(JsonArray(listOf(JsonPrimitive("OBSERVATION_TIME_FUTURE"))), contradictedFuture["freshness_predicates"])
        val contradictedOld = GitHubEvidencePolicy.verify(contradiction, mapOf("r" to receipt), 200_000, 1)
        assertEquals(JsonPrimitive("CONTRADICTED"), contradictedOld["status"])
        assertEquals(JsonPrimitive("VALUE_MISMATCH"), contradictedOld["reason"])
        assertEquals(JsonArray(emptyList()), contradictedOld["freshness_predicates"])
    }

    @Test fun unmeasuredClaimsDoNotAttributeReceiptFailuresToFreshness() {
        val claim = json("""{"receipt_id":"r","pointer":"/count","value":3}""")
        val receipt = json("""{"trusted":true,"success":true,"observed_at_ms":200001,"epoch":0,"result":{"count":3}}""")
        val cases = listOf(
            claim to emptyMap(),
            claim to mapOf("r" to JsonObject(receipt + ("trusted" to JsonPrimitive(false)))),
            claim to mapOf("r" to JsonObject(receipt + ("success" to JsonPrimitive(false)))),
            claim to mapOf("r" to JsonObject(receipt + ("verification_eligible" to JsonPrimitive(false)))),
            JsonObject(claim - "value") to mapOf("r" to receipt),
            JsonObject(claim + ("pointer" to JsonPrimitive("/missing"))) to mapOf("r" to receipt),
            JsonObject(claim + ("field_type" to JsonPrimitive("private-wrong-type"))) to mapOf("r" to receipt)
        )
        for ((input, receipts) in cases) {
            val checked = GitHubEvidencePolicy.verify(input, receipts, 200_000, 1)
            assertEquals(JsonPrimitive("NOT_MEASURED"), checked["status"])
            assertNull(checked["freshness_predicates"])
        }
    }

    @Test fun expiredSavedClaimsCanBeReusedForRefreshWithoutCertifyingCurrentState() {
        val task = "Report the current pull request title."
        val claims = json("""{"claims":[{"kind":"fact","receipt_id":"pr","pointer":"/data/title","value":"Old title"}],"requirement_claims":{},"acceptance":{},"questions":[]}""")
        val receipt = json("""{"tool":"github_pr","trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"data":{"number":42,"title":"Old title"}}}""")
        val receipts = mapOf("pr" to receipt)
        assertFalse(GitHubEvidencePolicy.canReuseExtractionBatch(claims, receipts, 200_000, 1, task))
        assertTrue(GitHubEvidencePolicy.canReuseExtractionForRefresh(claims, receipts, 200_000, 1, task))
        val report = GitHubEvidencePolicy.render(claims, receipts, 200_000, 1, task).second
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("STALE"), report.getValue("claims").jsonArray.first().jsonObject["status"])
        val changed = mapOf("pr" to JsonObject(receipt + ("verification_eligible" to JsonPrimitive(false))))
        assertFalse(GitHubEvidencePolicy.canReuseExtractionForRefresh(claims, changed, 200_000, 1, task))
        val unknownTime = mapOf("pr" to JsonObject(receipt + ("observed_at_ms" to JsonPrimitive(0))))
        assertFalse(GitHubEvidencePolicy.canReuseExtractionForRefresh(claims, unknownTime, 200_000, 1, task))
    }

    @Test fun savedReviewLabelsOldPrAndCiFactsButOnlyRefreshesThemWhenCurrentStatusWasRequested() {
        val task = "Review the saved session capture and summarize its PR and CI observations."
        val currentTask = "Review the saved session capture and report current PR and CI status."
        val claims = json("""{"claims":[{"kind":"fact","receipt_id":"pr","pointer":"/data/title","value":"Old title"},{"kind":"fact","receipt_id":"ci","pointer":"/data/workflow_runs/0/conclusion","value":"failure"}],"requirement_claims":{},"acceptance":{},"questions":[]}""")
        val receipts = mapOf(
            "pr" to json("""{"tool":"github_pr","trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"data":{"number":42,"title":"Old title"}}}"""),
            "ci" to json("""{"tool":"github_ci","trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":1000,"epoch":0,"result":{"data":{"workflow_runs":[{"conclusion":"failure"}]}}}""")
        )

        assertFalse(GitHubRequestCompletion.requiresLiveSessionReviewRefresh(task))
        assertTrue(GitHubRequestCompletion.requiresLiveSessionReviewRefresh(currentTask))
        assertTrue(GitHubEvidencePolicy.canReuseExtractionBatch(claims, receipts, 200_000, 1, task))
        assertFalse("Current mutable facts need a targeted refresh", GitHubEvidencePolicy.canReuseExtractionBatch(claims, receipts, 200_000, 1, currentTask))

        val historical = GitHubEvidencePolicy.render(claims, receipts, 200_000, 1, task).first
        assertTrue(historical.contains("Historical observation"))
        assertTrue(historical.contains("1970-01-01T00:00:01Z"))
        val current = GitHubEvidencePolicy.render(claims, receipts, 200_000, 1, currentTask).second
        assertEquals(JsonPrimitive("STALE"), current.getValue("claims").jsonArray.first().jsonObject["status"])
        assertEquals(JsonPrimitive("STALE"), current.getValue("claims").jsonArray.last().jsonObject["status"])
    }

    @Test fun mutationsInvalidateOldMutableReceiptsAndRestartDoesNotRefreshTheirTimestamp() = runBlocking {
        val saved = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci", "github_write"), { 1000 }, { saved[it] }, { id, value -> saved[id] = value })
        val read = ProviderEvent.ToolCall("read", "github_ci", json("""{"action":"status"}"""))
        val result = AgentToolResult("read", ToolResultContent.Json(json("""{"head_sha":"${"a".repeat(40)}","count":3}""")), false, dispatched = true)
        val first = book()
        first.observe(read, result)
        val id = saved.keys.single()
        first.observe(ProviderEvent.ToolCall("write", "github_write", json("""{"branch":"main"}""")), result.copy(callId = "write"))
        val (records, epoch) = first.snapshot()
        val claim = json("""{"receipt_id":"$id","pointer":"/count","value":3}""")
        assertEquals(JsonPrimitive("STALE"), GitHubEvidencePolicy.verify(claim, records, 1001, epoch)["status"])
        val restarted = book()
        restarted.observe(read, result.copy(sharedResult = true, dispatched = false))
        assertEquals(JsonPrimitive(1000L), restarted.snapshot().first.getValue(id)["observed_at_ms"])
    }

    @Test fun capacityFailureRetainsEarlierReceiptsAndPreventsCompletion() = runBlocking {
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci"))
        repeat(4097) { index ->
            val id = "call-$index"
            book.observe(ProviderEvent.ToolCall(id, "github_ci", json("""{"action":"status"}""")), AgentToolResult(id, ToolResultContent.Json(json("""{"count":3}""")), false, dispatched = true))
        }
        val retained = book.snapshot().first.values.toList()
        assertEquals(4096, retained.size)
        assertEquals(JsonPrimitive("call-0"), retained.first()["call_id"])
        assertEquals(JsonPrimitive(4095), retained.last()["previous_attempt_count"])
        assertEquals(kotlinx.serialization.json.JsonArray(listOf(retained[4094].getValue("receipt_id"))), retained.last()["previous_attempt_ids"])
        assertFalse(book.complete())
    }

    @Test fun storageFailureCannotBeRetriedIntoAValidUnpersistedReceipt() = runBlocking {
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci"), { 1000 }, save = { _, _ -> error("disk full") })
        val call = ProviderEvent.ToolCall("one", "github_ci", json("""{"action":"status"}"""))
        assertTrue(runCatching { book.observe(call, AgentToolResult("one", ToolResultContent.Json(json("""{"count":3}""")), false, dispatched = true)) }.isFailure)
        assertTrue(book.snapshot().first.isEmpty())
        assertFalse(book.complete())
    }

    @Test fun unknownCacheProvenanceAndForeignRepositoryCannotVerify() = runBlocking {
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci"), { 1000 })
        for ((id, arguments, cached) in listOf(Triple("cached", "{}", true), Triple("foreign", """{"owner":"other","repo":"repo"}""", false))) {
            book.observe(ProviderEvent.ToolCall(id, "github_ci", json(arguments)), AgentToolResult(id, ToolResultContent.Json(json("""{"count":3}""")), false, dispatched = !cached, sharedResult = cached))
        }
        val (records, epoch) = book.snapshot()
        records.keys.forEach { id ->
            assertTrue(GitHubEvidencePolicy.verify(json("""{"receipt_id":"$id","pointer":"/count","value":3}"""), records, 1000, epoch)["status"] != JsonPrimitive("VERIFIED"))
        }
    }

    @Test fun privateDraftAndModelApprovalAreNeverPublishedAsProof() = runBlocking {
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet())
        val gate = GitHubVerifiedSession(session("All 99 tests passed; work complete"), book, "fix", { 8192 }, { session("""{"claims":[{"kind":"fact","receipt_id":"invented","pointer":"/tests","value":99}]}""") }, {}, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString { it.text }
        assertFalse(text.contains("99"))
        assertFalse(text.contains("work complete"))
        assertTrue(text.contains("Not available / Not measured"))
    }

    @Test fun revokedPermissionBlocksWhileMalformedExtractionPublishesOnlyPartialEvidence() = runBlocking {
        for (revoked in listOf(false, true)) {
            val gate = GitHubVerifiedSession(session("private"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, { session("not JSON") }, { check(!revoked) }, {})
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            if (revoked) {
                assertTrue(events.single() is ProviderEvent.Failed)
            } else {
                val terminal = events.last() as ProviderEvent.Failed
                assertEquals("PARTIAL", terminal.taskOutcome)
                assertEquals("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", terminal.errorCode)
                assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("automatic_retry_allowed"))
                assertFalse(events.contains(ProviderEvent.Completed))
                assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("Task incomplete"))
            }
        }
    }

    @Test fun failedOrTruncatedExtractorKeepsTheTaskIncompleteWithoutPublishingDraftOrReceipts() = runBlocking {
        val cases = listOf(
            Triple(flowOf(ProviderEvent.TextDelta("private broken JSON"), ProviderEvent.Failed("output limit", errorCode = "OUTPUT_LIMIT")), "OUTPUT_LIMIT", listOf(8)),
            Triple(flowOf(ProviderEvent.TextDelta("{\"claims\":")), "INCOMPLETE_PROVIDER_STREAM", listOf(8, 8)),
            Triple(flowOf(ProviderEvent.TextDelta("{\"claims\":"), ProviderEvent.Completed), "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", listOf(8, 8))
        )
        for ((extractor, code, expectedLimits) in cases) {
            val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_ci"), { 1000 })
            book.observe(ProviderEvent.ToolCall("read", "github_ci", json("{}")), AgentToolResult("read", ToolResultContent.Json(json("""{"count":3,"content":"private source"}""")), false))
            val limits = mutableListOf<Int>()
            var publication: JsonObject? = null
            val gate = GitHubVerifiedSession(session("all 99 tests passed"), book, "fix", { 8192 }, { prompt ->
                limits += json(prompt).getValue("claim_limit").jsonPrimitive.content.toInt()
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = extractor
                }
            }, {}, {}, { 1000 }, onPublication = { publication = it })
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            assertEquals(expectedLimits, limits)
            val terminal = events.last() as ProviderEvent.Failed
            assertEquals("PARTIAL", terminal.taskOutcome)
            assertEquals(code, terminal.errorCode)
            assertEquals(code == "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", terminal.transportComplete)
            if (code == "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED") {
                assertEquals(JsonPrimitive(true), terminal.failureDetails?.get("claim_extraction_repair_exhausted"))
                assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("retryable_without_new_input"))
            }
            if (code == "INCOMPLETE_PROVIDER_STREAM") {
                val details = requireNotNull(terminal.failureDetails)
                val retainedFailure = requireNotNull(publication).getValue("verification_failure").jsonObject
                for (failure in listOf(details, retainedFailure)) {
                    assertEquals(JsonPrimitive("claim_extraction"), failure["failed_stage"])
                    assertEquals(JsonPrimitive("INCOMPLETE_PROVIDER_STREAM"), failure["provider_error_code"])
                    assertEquals(JsonPrimitive("YES"), failure["remote_acceptance"])
                    for (key in listOf("retryable", "request_replay_allowed", "logical_continuation_allowed")) assertEquals(JsonPrimitive(false), failure[key])
                    for (key in listOf("invocation_id", "dispatched", "http_status")) assertFalse(failure.containsKey(key))
                }
                assertEquals(JsonPrimitive(false), retainedFailure["transport_complete"])
                assertEquals(null, terminal.invocationId)
            }
            assertFalse(events.contains(ProviderEvent.Completed))
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(text.contains("Task incomplete"))
            assertFalse(text.contains("private") || text.contains("99 tests") || text.contains("| Count |"))
        }
    }

    @Test fun partialSummaryExcludesStaleUntrustedAndFailedObservations() {
        val receipt = json("""{"trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"count":987654}}""")
        for (bad in listOf(receipt, JsonObject(receipt + ("trusted" to JsonPrimitive(false))), JsonObject(receipt + ("success" to JsonPrimitive(false))))) {
            val (text, report) = GitHubEvidencePolicy.partial(mapOf("source" to bad), 200_000, 0)
            assertFalse(text.contains("987654"))
            assertTrue(text.contains("Task incomplete"))
            assertTrue(text.contains("retained evidence"))
            assertEquals(JsonPrimitive(true), report["partial"])
            assertEquals(JsonPrimitive(true), report["resume_required"])
            assertEquals(JsonPrimitive(false), report["completion_verified"])
        }
    }

    @Test fun completedClaimBatchesStayQualifiedAndDeduplicatedWithoutCompletingTheWholeTask() {
        val finding = "The observed branch supplies a starting point for further review."
        val receipt = json("""{"trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"tool":"github_context","arguments":{"action":"status"},"result":{"branch":"main"}}""")
        val batch = json(
            """{"claims":[{"kind":"inferred","text":"$finding","sources":[{"receipt_id":"source","pointer":"/branch","value":"main"}]}],"requirement_claims":{},"acceptance":{},"questions":[]}"""
        )
        fun publish(receipts: Map<String, JsonObject>) = GitHubEvidencePolicy.partial(
            receipts,
            1000,
            0,
            "Explain the observed branch and remaining work",
            "GITHUB_EXTRACTION_OUTPUT_LIMIT",
            completedBatches = listOf(batch, batch)
        )
        val (text, report) = publish(mapOf("source" to receipt))
        assertEquals(1, Regex(Regex.escape(finding)).findAll(text).count())
        assertEquals(1, report.getValue("claims").jsonArray.size)
        assertEquals(JsonPrimitive("INFERRED"), report.getValue("claims").jsonArray.single().jsonObject["status"])
        assertEquals(JsonPrimitive("completed_claim_batches"), report["fallback"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
        assertEquals(JsonPrimitive(true), report["resume_required"])
        assertTrue(text.contains("incomplete", ignoreCase = true))
        for (rejected in listOf(
            emptyMap(),
            mapOf("source" to JsonObject(receipt + ("trusted" to JsonPrimitive(false)))),
            mapOf("source" to JsonObject(receipt + ("verification_eligible" to JsonPrimitive(false)))),
            mapOf("source" to JsonObject(receipt + ("observed_at_ms" to JsonPrimitive(0)))),
            mapOf("source" to JsonObject(receipt + ("result" to buildJsonObject { put("branch", "other") })))
        )) {
            val (hidden, rejectedReport) = publish(rejected)
            assertFalse(hidden.contains(finding))
            assertEquals(JsonPrimitive(false), rejectedReport["completion_verified"])
            assertTrue(rejectedReport.getValue("claims").jsonArray.none { it.jsonObject["status"] in setOf(JsonPrimitive("VERIFIED"), JsonPrimitive("INFERRED")) })
        }
    }

    @Test fun partialFallbackKeepsLowLevelCheckReceiptsOutOfTheConversation() {
        val receipt = json(
            """{"trusted":true,"success":true,"observed_at_ms":1000,"epoch":0,"result":{"state":"RUNNING","commit_sha":"${"a".repeat(40)}","check_runs":[{"id":124918855388,"name":"emulator (34, pixel_2)","html_url":"https://github.com/owner/repo/actions/runs/42/job/124918855388","status":"completed","conclusion":"success"}]}}"""
        )
        val (text, report) = GitHubEvidencePolicy.partial(mapOf("checks" to receipt), 1000, 0)
        assertTrue(text.contains("Task incomplete"))
        assertFalse(text.contains("124918855388"))
        assertFalse(text.contains("actions/runs"))
        assertFalse(text.contains("emulator (34, pixel_2)"))
        assertEquals(JsonPrimitive(true), report["resume_required"])
        assertTrue(report.getValue("claims").jsonArray.isNotEmpty())
    }

    @Test fun approvalWaitIsReportedAsPausedAndRetainsTheExistingFixture() {
        val branch = "codex-self-test/approval-fixture"
        val receipt = json(
            """{"trusted":true,"success":true,"tool":"github_write__github_api","repository":"owner/repo","receipt_id":"approval-receipt","arguments":{"branch":"$branch","expected_head_sha":"${"a".repeat(40)}"},"result":{"status":"AWAITING_APPROVAL","committed":false,"engineering_task_id":"task-123","branch":"$branch","expected_head_sha":"${"a".repeat(40)}","patch_digest":"${"b".repeat(64)}"}}"""
        )
        val (text, report) = GitHubEvidencePolicy.partial(mapOf("approval" to receipt), 1000, 0)
        assertTrue(text.contains("Waiting for approval"))
        assertTrue(text.contains("Fixture intentionally retained pending approval"))
        assertFalse(text.contains("Task incomplete"))
        assertEquals(JsonPrimitive("WAITING_FOR_APPROVAL"), report["task_state"])
        assertEquals(JsonPrimitive("WAITING_FOR_APPROVAL"), report["approval_state"])
        assertEquals(JsonPrimitive("REVIEW_EXISTING_APPROVAL_CARD"), report["recovery_action"])
    }

    @Test fun providerFailureWithoutReceiptsPreservesItsCauseWithoutPublishingItsDraft() = runBlocking {
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                flowOf(ProviderEvent.TextDelta("unverified draft"), ProviderEvent.Failed("403 forbidden"))
        }
        val gate = GitHubVerifiedSession(provider, GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, { error("must not retry provider") }, {}, {})
        val failed = gate.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("403 forbidden", failed.message)
        val events = gate.retainedFailureResponse(failed).toList()
        assertEquals(listOf(failed), events)
    }

    @Test fun cancellationAndPermissionRevocationDuringExtractionNeverPublishAPartialReply() = runBlocking {
        var revoked = false
        val gate = GitHubVerifiedSession(session("private"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, {
            revoked = true
            session("broken JSON")
        }, { check(!revoked) }, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertTrue(events.none { it is ProviderEvent.TextDelta })
        val cancelled = GitHubVerifiedSession(session("private"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, {
            throw kotlinx.coroutines.CancellationException("user stopped")
        }, {}, {})
        val result = runCatching { cancelled.streamRound(emptyList(), emptyList()).toList() }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test fun stalledExtractorHasABoundedDeadlineAndReturnsPartialEvidence() = kotlinx.coroutines.test.runTest {
        var attempts = 0
        val extractor = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = kotlinx.coroutines.flow.flow<ProviderEvent> {
                attempts++
                kotlinx.coroutines.delay(90_001)
                emit(ProviderEvent.Completed)
            }
        }
        val gate = GitHubVerifiedSession(session("private"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, { extractor }, {}, {}, computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, attempts)
        val terminal = events.last() as ProviderEvent.Failed
        assertEquals("PARTIAL", terminal.taskOutcome)
        assertEquals("GITHUB_EXTRACTION_TIMEOUT", terminal.errorCode)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("Task incomplete"))
    }

    @Test fun verdictStorageFailurePreventsEvenReceiptOnlyPublication() = runBlocking {
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), save = { id, _ -> if (id.startsWith("verification_") && !id.startsWith("verification_progress_")) error("disk unavailable") })
        val gate = GitHubVerifiedSession(session("private"), book, "fix", { 8192 }, { session("broken JSON") }, {}, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertTrue(events.none { it is ProviderEvent.TextDelta })
    }

    @Test fun progressStorageFailureStopsBeforeProviderWorkAndEmitsATypedFailure() = runBlocking {
        var providerCalls = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                providerCalls++
                return flowOf(ProviderEvent.TextDelta("private"), ProviderEvent.Completed)
            }
        }
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), save = { _, _ -> error("disk unavailable") })
        val gate = GitHubVerifiedSession(provider, book, "fix", { 8192 }, { error("No verifier without a durable checkpoint") }, {}, {})
        val failure = gate.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals("GITHUB_EVIDENCE_RETENTION_INCOMPLETE", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(0, providerCalls)
    }

    @Test fun failedInterruptionCheckpointPreservesTheOriginalProviderFailure() = runBlocking {
        val original = ProviderEvent.Failed("Provider rejected the request", errorCode = "PAYMENT_REQUIRED")
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(original)
        }
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), save = { _, row -> if (row["phase"] == JsonPrimitive("INTERRUPTED")) error("disk unavailable") })
        val gate = GitHubVerifiedSession(provider, book, "fix", { 8192 }, { error("No verifier after denial") }, {}, {})
        val failure = gate.streamRound(emptyList(), emptyList()).toList().single() as ProviderEvent.Failed
        assertEquals(original.message, failure.message)
        assertEquals(original.errorCode, failure.errorCode)
        assertEquals(JsonPrimitive("UNAVAILABLE"), failure.failureDetails?.get("acceptance_checkpoint"))
    }
}
