package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubAcceptanceLedgerTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private val tools = listOf(AgentToolDefinition("github_context", "Context", json("""{"properties":{"action":{"const":"status"}}}""")))
    private val task = "Implement the feature"
    private val sha = "a".repeat(40)

    @Test fun receiptLinkedRevisionsAreRetainedWithoutInventingTestSuccess() {
        val receipts = mapOf(
            "read" to json("""{"receipt_id":"read","trusted":true,"source_head_sha":"$sha","success":true,"epoch":2}"""),
            "unbound" to json("""{"receipt_id":"unbound","trusted":true,"source_head_sha":"main"}"""),
            "foreign" to json("""{"receipt_id":"foreign","trusted":false,"source_head_sha":"$sha"}""")
        )
        val evidence = GitHubAcceptanceLedger.revisionEvidence(receipts)
        assertEquals(JsonPrimitive("RECEIPT_LINKED"), evidence["revision_state"])
        assertEquals(JsonPrimitive(1), evidence["total"])
        assertEquals(JsonPrimitive(sha), evidence["receipts"]!!.jsonArray.single().jsonObject["source_head_sha"])
        assertFalse(evidence.containsKey("tests_passed"))
        assertEquals(JsonPrimitive("NOT_RECORDED"), GitHubAcceptanceLedger.revisionEvidence(emptyMap())["revision_state"])
    }

    @Test fun exactReceiptRevisionsRemainAvailableWithoutInventingMissingShaOrTestPass() {
        val receipt = json("""{"receipt_id":"read","trusted":true,"source_head_sha":"$sha","success":true,"epoch":3}""")
        val projection = GitHubAcceptanceLedger.revisionEvidence(mapOf("read" to receipt))
        assertEquals(JsonPrimitive("RECEIPT_LINKED"), projection["revision_state"])
        assertEquals(JsonPrimitive(sha), projection["receipts"]!!.jsonArray.single().jsonObject["source_head_sha"])
        assertFalse(projection.containsKey("tests_passed"))
        assertEquals(JsonPrimitive("NOT_RECORDED"), GitHubAcceptanceLedger.revisionEvidence(mapOf("bad" to json("""{"trusted":true,"source_head_sha":"main"}""")))["revision_state"])
    }

    @Test fun diagnosticEvidenceDoesNotPromotePendingAcceptance() {
        val source = json("""{"head_sha":"$sha","run_id":7,"run_attempt":2,"job_id":9,"total_lines":100,"diagnostic_excerpts":[{"line":42,"start_offset":0,"text":"HTTP/2 503 private-example"},{"line":43,"start_offset":0,"text":"##[error] generic exit"},{"line":201,"start_offset":0,"text":"Unresolved reference"}]}""")
        val args = json("""{"action":"logs","expected_head_sha":"$sha","run_id":7,"run_attempt":2,"job_id":9}""")
        val receipt = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("repository", "owner/repo")
            put("binding", "selected")
            put("tool", "github_ci")
            put("arguments", args)
            put("result", source)
            put("source_result_sha256", GitHubEvidenceBook.digest(source.toString()))
        }
        val verdict = json("""{"requirements":[{"id":"test","requirement":"Run CI tests","status":"PENDING"}]}""")
        val attached = GitHubAcceptanceLedger.attach(verdict, mapOf("observed-log" to receipt))
        val ledger = attached.getValue("acceptance_ledger").jsonObject
        val evidence = ledger.getValue("ci_diagnostic_evidence").jsonObject
        val row = evidence.getValue("observations").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(1), evidence["total"])
        assertEquals(JsonPrimitive("observed-log"), row["receipt_id"])
        assertEquals(JsonPrimitive("HTTP_503"), row.getValue("signatures").jsonArray.single().jsonObject["signature"])
        assertEquals(JsonPrimitive(false), row["test_execution_verified"])
        assertEquals(JsonPrimitive(false), ledger["completion_verified"])
        assertEquals(JsonPrimitive("NOT_TESTED"), ledger.getValue("requirements").jsonArray.single().jsonObject["state"])
        assertFalse(evidence.toString().contains("private-example"))

        val wrongAttempt = JsonObject(receipt + ("arguments" to JsonObject(args + ("run_attempt" to JsonPrimitive(3)))))
        val wrongDigest = JsonObject(receipt + ("source_result_sha256" to JsonPrimitive("b".repeat(64))))
        assertEquals(JsonPrimitive(0), GitHubCiDiagnosticEvidence.ledger(mapOf("wrong" to wrongAttempt, "digest" to wrongDigest))["total"])
        val compact = JsonObject(receipt - "result" + ("semantic_summary" to GitHubSemanticSummary.from("github_ci", args, source)))
        // A valid compact receipt can preserve the same historical signature after eviction.
        assertEquals(JsonPrimitive(1), GitHubCiDiagnosticEvidence.ledger(mapOf("compact" to compact))["total"])
    }

    @Test fun catalogDiscoveryAndAuthorizationNeverClaimSuccessfulExecution() {
        val row = GitHubTestChecklist.rows(emptyMap(), tools, "test all tools").single().jsonObject
        val readiness = row.getValue("readiness").jsonObject
        assertEquals(JsonPrimitive(true), readiness["discovered"])
        assertEquals(JsonPrimitive("AUTHORIZED"), readiness["authorization"])
        assertEquals(JsonPrimitive("UNKNOWN"), readiness["availability"])
        assertEquals(JsonPrimitive(false), readiness["tested"])
        assertEquals(JsonPrimitive(false), readiness["successfully_tested"])
        assertEquals(JsonPrimitive("NOT_TESTED"), row["acceptance_state"])
        assertEquals(JsonPrimitive(false), GitHubAcceptanceLedger.snapshot(capabilities = JsonArray(listOf(row)))["completion_verified"])
    }

    @Test fun historicalReadinessUsesExactCurrentDefinitionAndPermissiveSchemas() {
        val receipt = json("""{"receipt_id":"source","trusted":true,"success":true,"dispatched":true,"tool":"github_context__active","arguments":{"action":"status"},"result":{}}""")
        val definitions = listOf(AgentToolDefinition("github_context__active", "Context", json("""{"type":"object"}""")))
        val rows = GitHubTestChecklist.rows(mapOf("source" to receipt), definitions, "test all tools")
        val current = rows.map { it.jsonObject }.single { it["id"] == JsonPrimitive("github_context:status") }
        assertEquals(JsonPrimitive("PASS"), current["acceptance_state"])
        assertEquals(JsonPrimitive("AUTHORIZED"), current.getValue("readiness").jsonObject["authorization"])
        val foreign = JsonObject(receipt + ("tool" to JsonPrimitive("github_context__other")))
        val excluded = GitHubTestChecklist.rows(mapOf("foreign" to foreign), definitions, "test all tools").map { it.jsonObject }.single { it["id"] == JsonPrimitive("github_context:status") }
        assertEquals(JsonPrimitive("BLOCKED"), excluded["acceptance_state"])
        assertEquals(JsonPrimitive("NOT_ADVERTISED"), excluded.getValue("readiness").jsonObject["authorization"])
        assertEquals(JsonPrimitive(false), excluded.getValue("readiness").jsonObject["tested"])
    }

    @Test fun excludedCriteriaRemainVisibleButCannotBlockOrEstablishCompletion() {
        val excluded = json("""{"id":"optional","requirement":"Other repository","status":"OUT_OF_SCOPE"}""")
        val passed = json("""{"id":"required","requirement":"Selected repository","status":"PASSED"}""")
        assertEquals(JsonPrimitive(false), GitHubAcceptanceLedger.snapshot(requirements = JsonArray(listOf(excluded)))["completion_verified"])
        val optionalFailure = json("""{"id":"optional-failure","requirement":"Optional check","required":false,"status":"FAILED"}""")
        val ledger = GitHubAcceptanceLedger.snapshot(requirements = JsonArray(listOf(passed, excluded, optionalFailure)))
        assertEquals(JsonPrimitive(true), ledger["completion_verified"])
        assertEquals(3, ledger.getValue("requirements").jsonArray.size)
        assertEquals(JsonPrimitive(false), GitHubAcceptanceLedger.snapshot(requirements = JsonArray(listOf(optionalFailure)))["completion_verified"])
    }

    @Test fun aggregateRequirementsAndExcludedInventoryNeverInflateTheCapabilityDenominator() {
        val requirement = json("""{"id":"aggregate","requirement":"Test all tools","status":"UNTESTED"}""")
        val capabilities = (0 until 102).map { index ->
            json(
                """{"id":"capability-$index","required":true,"status":"${if (index < 28) {
                    "PASSED"
                } else if (index < 99) {
                    "BLOCKED"
                } else {
                    "UNTESTED"
                }}"}"""
            )
        } + json("""{"id":"github_context:repositories","required":false,"status":"OUT_OF_SCOPE"}""")
        val ledger = GitHubAcceptanceLedger.snapshot(JsonArray(listOf(requirement)), JsonArray(capabilities))
        val requirements = ledger.getValue("requirement_counts").jsonObject
        val coverage = ledger.getValue("capability_counts").jsonObject
        assertEquals(JsonPrimitive(1), requirements["required"])
        assertEquals(JsonPrimitive(0), requirements["required_passed"])
        assertEquals(JsonPrimitive(103), coverage["total"])
        assertEquals(JsonPrimitive(102), coverage["required"])
        assertEquals(JsonPrimitive(1), coverage["excluded"])
        assertEquals(JsonPrimitive(28), coverage["required_passed"])
        assertEquals(json("""{"PASS":28,"FAIL":0,"BLOCKED":71,"NOT_TESTED":3}"""), coverage["required_state_counts"])
        assertEquals(JsonPrimitive(false), ledger["completion_verified"])
        assertEquals(JsonPrimitive(5), ledger.getValue("state_counts").jsonObject["NOT_TESTED"])
    }

    @Test fun deniedDispatchIsBlockedAndNeverCountedAsTestExecution() {
        val receipt = json("""{"receipt_id":"denied","trusted":true,"success":false,"dispatched":false,"tool":"github_context","arguments":{"action":"status"},"error_code":"PERMISSION_DENIED","result":{}}""")
        val row = GitHubTestChecklist.rows(mapOf("denied" to receipt), tools, "test all tools").single().jsonObject
        assertEquals(JsonPrimitive("BLOCKED"), row["acceptance_state"])
        val readiness = row.getValue("readiness").jsonObject
        assertEquals(JsonPrimitive("DENIED"), readiness["authorization"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), readiness["availability"])
        assertEquals(JsonPrimitive(false), readiness["tested"])
    }

    @Test fun interruptionSurvivesRestorationWithoutInventingACriterionBlocker() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task-binding", "owner/repo", "main", setOf("github_context"), save = { id, value -> saved[id] = value })
        book.retainProgress(task, tools)
        val progress = saved.currentGitHubVerification()
        assertEquals(JsonPrimitive("IN_PROGRESS"), progress["phase"])
        assertEquals(JsonPrimitive("NOT_TESTED"), progress.getValue("acceptance_ledger").jsonObject.getValue("requirements").jsonArray.single().jsonObject["state"])
        book.retainProgress(task, tools, "LOCAL_SERVICE_UNREACHABLE")
        val restored = GitHubEvidenceBook("task-binding", "owner/repo", "main", emptySet(), latestVerdict = { saved.currentGitHubVerification() })
        val diagnostic = requireNotNull(restored.diagnostic())
        assertEquals(JsonPrimitive("INTERRUPTED"), diagnostic["phase"])
        assertEquals(JsonPrimitive(false), diagnostic["response_delivered"])
        assertEquals(JsonPrimitive("LOCAL_SERVICE_UNREACHABLE"), diagnostic["failure_code"])
        assertEquals(JsonPrimitive(false), diagnostic["completion_verified"])
        assertEquals(JsonPrimitive("NOT_TESTED"), diagnostic.getValue("acceptance_ledger").jsonObject.getValue("requirements").jsonArray.single().jsonObject["state"])
    }

    @Test fun progressKeepsTheLastPublishedChecklistReferenceAcrossRestoration() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("task", "owner/repo", "main", emptySet(), save = { id, row -> saved[id] = row }, latestVerdict = { saved.currentGitHubVerificationOrNull() })
        val original = book()
        val digest = GitHubTestChecklist.progressDigest(task, emptyMap(), tools)
        original.retainVerdict(
            buildJsonObject {
                put("checklist_progress_digest", digest)
                put("response_delivered", true)
            }
        )
        original.retainProgress(task, tools)
        assertEquals(JsonPrimitive(digest), saved.currentGitHubVerification()["last_published_checklist_progress_digest"])
        book().retainProgress(task, tools, "MODEL_GENERATION_FAILED")
        assertEquals(JsonPrimitive(digest), saved.currentGitHubVerification()["last_published_checklist_progress_digest"])
        assertEquals(JsonPrimitive(false), saved.currentGitHubVerification()["completion_verified"])
        assertEquals(JsonPrimitive("INTERRUPTED"), saved.currentGitHubVerification()["phase"])
    }

    @Test fun acceptedMutationReceiptIsDurableEvenWhenReviewProjectionIsFull() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "owner/repo", "main", setOf("github_context", "github_commit"), save = { id, value -> saved[id] = value }, retentionLimitRecords = 1)
        book.observe(ProviderEvent.ToolCall("status", "github_context", json("""{"action":"status"}""")), AgentToolResult("status", ToolResultContent.Json(json("""{"ok":true}""")), false))
        book.observe(ProviderEvent.ToolCall("commit", "github_commit", json("""{"action":"commit","branch":"main"}""")), AgentToolResult("commit", ToolResultContent.Json(json("""{"commit_sha":"$sha"}""")), false))
        assertFalse(book.complete())
        assertEquals(1, book.snapshot().first.size)
        assertEquals(2, saved.size)
        assertEquals(JsonPrimitive("commit"), saved.values.last()["call_id"])
        assertEquals(JsonPrimitive(true), saved.values.last()["success"])
    }

    @Test fun anotherSavedViewOrOlderCursorSetCannotClearAPersistenceLimitation() = runBlocking {
        val book = GitHubEvidenceBook("task", "owner/repo", "work", setOf("github_commit"))
        suspend fun observe(id: String, view: String, status: String, cursors: Int, first: Int = 1) {
            val execution = buildJsonObject {
                put("saved_view_id", view)
                put("saved_view_persistence", status)
                put("saved_view_issued_cursors", cursors)
                put("saved_view_cursor_ids", JsonArray((first until first + cursors).map { JsonPrimitive("$view:$it:1536") }))
            }
            book.observe(
                ProviderEvent.ToolCall(id, "github_commit", json("""{"view_cursor":"$view:0:1536"}""")),
                AgentToolResult(id, ToolResultContent.Json(json("""{"retained":true}""")), false, dispatched = false, sharedResult = true, executionReceipt = execution)
            )
        }
        observe("missing", "original-view", "UNAVAILABLE", 3)
        observe("other", "another-view", "RETAINED", 3)
        observe("older", "original-view", "RETAINED", 2)
        observe("same-count-different-handles", "original-view", "RETAINED", 3, first = 4)
        assertEquals(JsonPrimitive(false), book.retentionStatus()["evidence_retention_complete"])
        observe("repaired", "original-view", "RETAINED", 3)
        assertEquals(JsonPrimitive(true), book.retentionStatus()["evidence_retention_complete"])
    }

    @Test fun pendingApiSuccessDoesNotCompleteRequirementsAndFailedTestsAreExplicit() {
        val incomplete = GitHubRequestCompletion.evaluate(task, listOf(json("""{"status":"VERIFIED"}""")), JsonObject(emptyMap()), mapOf("api" to json("""{"trusted":true,"success":true}""")))
        assertEquals(JsonPrimitive(false), incomplete["completion_verified"])
        assertEquals(JsonPrimitive("NOT_TESTED"), incomplete.getValue("requirements").jsonArray.single().jsonObject["acceptance_state"])
        val failed = evaluate("failure")
        assertEquals(JsonPrimitive(false), failed["completion_verified"])
        assertEquals(JsonPrimitive("FAIL"), failed.getValue("requirements").jsonArray.single().jsonObject["acceptance_state"])
        assertEquals(JsonPrimitive(true), evaluate("success")["completion_verified"])
    }

    @Test fun passingTestSubsetCannotHideAnotherFailedJobOrLaterObservation() {
        assertEquals(JsonPrimitive(false), evaluate("success", otherConclusion = "failure")["completion_verified"])
        assertEquals(JsonPrimitive(false), evaluate("success", latestConclusion = "failure")["completion_verified"])
        assertEquals(JsonPrimitive(true), evaluate("success", otherConclusion = "skipped")["completion_verified"])
    }

    @Test fun ledgerProjectionIsRefreshedAfterRequirementCoverageChanges() {
        val successful = GitHubAcceptanceLedger.attach(evaluate("success"))
        val blocked = JsonObject(successful + ("requirements" to JsonArray(listOf(json("""{"id":"remaining","requirement":"Device testing","status":"UNTESTED"}""")))))
        val refreshed = GitHubAcceptanceLedger.attach(blocked).getValue("acceptance_ledger").jsonObject
        assertEquals(JsonPrimitive(false), refreshed["completion_verified"])
        assertEquals(JsonPrimitive("NOT_TESTED"), refreshed.getValue("requirements").jsonArray.single().jsonObject["state"])
    }

    private fun evaluate(conclusion: String, otherConclusion: String? = null, latestConclusion: String? = null): JsonObject {
        fun receipt(action: String, result: JsonObject) = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("tool", if (action == "commit") "github_write" else "github_ci")
            put("source_head_sha", sha)
            put("arguments", buildJsonObject { put("action", action) })
            put("result", result)
        }
        fun jobs(outcome: String) = json("""{"run_id":7,"run_attempt":1,"head_sha":"$sha","page":1,"has_more":false,"total_count":${if (otherConclusion == null) 1 else 2},"jobs":[{"id":9,"name":"Unit tests","status":"completed","conclusion":"$outcome"}${if (otherConclusion == null) "" else ",{\"id\":10,\"name\":\"Build\",\"status\":\"completed\",\"conclusion\":\"$otherConclusion\"}"}]}""")
        val records = linkedMapOf("implementation" to receipt("commit", json("""{"sha":"$sha","committed":true}""")), "tests" to receipt("jobs", jobs(conclusion)))
        latestConclusion?.let { records["latest"] = receipt("jobs", jobs(it)) }
        val answer = json("""{"acceptance":{"${GitHubRequestCompletion.id(task)}":{"implementation_receipts":["implementation"],"test_receipts":["tests"]}}}""")
        return GitHubRequestCompletion.evaluate(task, listOf(json("""{"status":"VERIFIED"}""")), answer, records)
    }
}
