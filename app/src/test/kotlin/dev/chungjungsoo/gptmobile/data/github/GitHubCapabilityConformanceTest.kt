package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolSchemaProjection
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCapabilityConformanceTest {
    private val sha = "a".repeat(40)
    private val nextSha = "b".repeat(40)
    private val task = "Test all GitHub integration tools."
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun source(id: String = "source", revision: String = sha, branch: String = "main") = buildJsonObject {
        put("receipt_id", id)
        put("binding", "bound-account-task")
        put("repository", "owner/fixtures")
        put("branch", branch)
        put("workspace_branch", "main")
        put("tool", "github_context")
        put("trusted", true)
        put("success", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", 1000)
        put("api_version", "2026-03-10")
        put("tool_schema_sha256", "d".repeat(64))
        put(GitHubPolicyReadRecovery.AUTHORITY, "e".repeat(64))
        put("arguments", json("""{"action":"status"}"""))
        put("result", json("""{"branch":"$branch","commit_sha":"$revision","repository":{"full_name":"owner/fixtures","default_branch":"main","private":true,"topics":["gpt-mobile-integration-fixtures"]}}"""))
    }

    private fun row(id: String, state: String = "PASSED", receiptId: String = "source", required: Boolean = true, read: Boolean = true) = buildJsonObject {
        put("id", id)
        put("required", required)
        put("status", state)
        put("acceptance_state", if (state == "PASSED") "PASS" else "BLOCKED")
        put("fixture_state", if (read) "NOT_APPLICABLE" else "REQUIRES_SEPARATE_VERIFICATION")
        put("receipt_ids", JsonArray(listOfNotNull(receiptId.takeIf(String::isNotBlank)?.let(::JsonPrimitive))))
        put("successful_receipt_ids", if (state == "PASSED") JsonArray(listOf(JsonPrimitive(receiptId))) else JsonArray(emptyList()))
        put("next_action", "Read the exact missing prerequisite before retrying.")
    }

    private fun report(records: Map<String, JsonObject>, rows: List<JsonObject>, fixtures: JsonArray = JsonArray(emptyList()), finalCatalog: Boolean = true) =
        GitHubCapabilityConformance.snapshot(task, JsonArray(rows), records, fixtures, buildJsonObject { put("denominator_final", finalCatalog) })

    private fun branchPage() = JsonObject(
        source("branches") + mapOf(
            "arguments" to json("""{"action":"branches","page":1}"""),
            "result" to json("""{"items":[{"name":"main"}],"has_more":true}""")
        )
    )
    private fun remotePage() = json("""{"tool":"github_context","arguments":{"action":"branches","page":2}}""")
    private fun scopedReport(
        request: String,
        records: Map<String, JsonObject> = linkedMapOf("source" to source(), "branches" to branchPage()),
        capability: JsonObject = row("github_context:branches", receiptId = "branches"),
        pending: JsonArray = JsonArray(listOf(remotePage())),
        fixtures: JsonArray = JsonArray(emptyList()),
        finalCatalog: Boolean = true
    ) = GitHubCapabilityConformance.snapshot(request, JsonArray(listOf(capability)), records, fixtures, buildJsonObject { put("denominator_final", finalCatalog) }, pending)

    @Test fun boundedPhoneQualificationKeepsPartialInventoryWithoutLosingCompletedSampleProof() {
        val sample = """"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_paths":["src/Foo.kt"],"qualification_complete":true"""
        val result = json("""{"status":"PARTIALLY_INDEXED","has_more":false,"complete":false,$sample,"graph":{"repository":"owner/fixtures","branch":"main","commit_sha":"$sha","source":"phone","processing_complete":true,"graph_truncated":false,"complete":false,$sample}}""")
        val execution = json("""{"schema":"gptmobile.repository-graph.v1","call_id":"index-call","action":"index","phase":"COMPLETED","map_source":"phone","repository_scope":"owner/fixtures","source_head_sha":"$sha"}""")
        val index = JsonObject(
            source("index") + mapOf(
                "call_id" to JsonPrimitive("index-call"),
                "tool" to JsonPrimitive("repository_graph"),
                "arguments" to json("""{"action":"index","options":{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt"]}}"""),
                "execution" to execution,
                "result" to result
            )
        )
        val capability = JsonObject(
            row("repository_graph:index", receiptId = "index") + mapOf(
                "inventory_status" to JsonPrimitive("PARTIAL"),
                "qualification_scope" to JsonPrimitive("BOUNDED_SOURCE_SAMPLE")
            )
        )
        fun inspect(observation: JsonObject, request: String = "$task\n${GitHubChecklistScope.BOUNDED_SCOPE}") = scopedReport(
            request,
            linkedMapOf("source" to source(), "index" to observation),
            capability,
            JsonArray(emptyList())
        ).getValue("per_operation_results").jsonArray.single().jsonObject
        val operation = inspect(index)
        assertEquals(JsonPrimitive("PASSED"), operation["status"])
        assertEquals(JsonPrimitive("PARTIAL"), operation["inventory_status"])
        assertEquals(JsonPrimitive("BOUNDED_SOURCE_SAMPLE"), operation["qualification_scope"])
        assertEquals(JsonPrimitive("PARTIAL"), inspect(index, task)["status"])
        for (changed in listOf(
            JsonObject(result + ("has_more" to JsonPrimitive(true))),
            JsonObject(result + ("qualification_complete" to JsonPrimitive(false))),
            JsonObject(result + ("qualification_paths" to json("""{"paths":["src/Other.kt"]}""").getValue("paths"))),
            json(result.toString().replace(sha, nextSha)),
            JsonObject(result + ("status" to JsonPrimitive("IMPACT_SEARCH_LIMIT_REACHED")))
        )) {
            assertEquals(JsonPrimitive("PARTIAL"), inspect(JsonObject(index + ("result" to changed)))["status"])
        }
        assertFalse(inspect(JsonObject(index + ("evidence_origin" to JsonPrimitive("CACHED"))))["status"] == JsonPrimitive("PASSED"))
        assertFalse(inspect(JsonObject(index + ("call_id" to JsonPrimitive("foreign"))))["status"] == JsonPrimitive("PASSED"))
    }

    @Test fun exhaustedRequiredContinuationRemainsPartialAndDoesNotAdvertiseARetry() {
        val failed = JsonObject(
            branchPage() + mapOf(
                "receipt_id" to JsonPrimitive("branches-2"),
                "success" to JsonPrimitive(false),
                "dispatched" to JsonPrimitive(false),
                "error_code" to JsonPrimitive("RETRY_ALLOWANCE_EXHAUSTED"),
                "arguments" to requireNotNull(remotePage()["arguments"])
            )
        )
        val records = linkedMapOf("source" to source(), "branches" to branchPage(), "branches-2" to failed)
        val capability = JsonObject(row("github_context:branches", receiptId = "branches") + ("next_call" to remotePage()))
        val report = scopedReport("Test all tools as a smoke test; complete pending pagination", records, capability)
        val operation = report.getValue("per_operation_results").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("PARTIAL"), operation["status"])
        assertEquals(JsonPrimitive("RETRY_ALLOWANCE_EXHAUSTED"), operation["blocker_code"])
        assertEquals(JsonPrimitive(1), operation["retry_exhausted_required_continuation_count"])
        assertEquals(JsonPrimitive("EXPLICIT_RECOVERY_SESSION_REQUIRED"), operation["next_transition"])
        assertEquals(JsonNull, operation["next_request"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun verificationSummarySeparatesObservedFailuresFromUnverifiedAndExcludedOperations() {
        fun observation(status: String, executed: Boolean, required: Boolean = true) = buildJsonObject {
            put("status", status)
            put("required", required)
            put("execution_observed", executed)
        }
        val blocked = JsonObject(observation("BLOCKED_PREREQUISITE", false) + ("configuration_blocker" to JsonPrimitive(GatewayGraphSharing.BLOCKER_CODE)))
        val summary = GitHubConformanceSummary.verificationSummary(
            listOf(observation("PASSED", true), observation("FAILED", true), observation("FAILED", false), observation("PARTIAL", true), observation("INCONCLUSIVE", true), observation("CLEANUP_FAILED", true), blocked, observation("OUT_OF_SCOPE", false, required = false)),
            denominatorFinal = false
        )
        assertEquals(JsonPrimitive(1), summary["verified"])
        assertEquals(JsonPrimitive(1), summary["failed"])
        assertEquals(JsonPrimitive(5), summary["not_verified"])
        assertEquals(JsonPrimitive(7), summary["requested"])
        assertEquals(JsonPrimitive(1), summary["excluded"])
        assertEquals(JsonPrimitive(1), summary["configuration_blocked_count"])
        assertEquals(JsonPrimitive(1), summary["cleanup_unverified_count"])
        assertEquals(JsonPrimitive(false), summary["denominator_final"])
    }

    @Test fun paginationExhaustionRequiresLiveFirstPageAndConsistentCanonicalCoverage() {
        val first = JsonObject(branchPage() + ("result" to json("""{"items":[{"name":"main"}],"has_more":false}""")))
        fun status(receipt: JsonObject) = GitHubPaginationConformance.snapshot("github_context", "branches", listOf(receipt))["status"]
        assertEquals(JsonPrimitive("NO_CONTINUATION_AVAILABLE"), status(first))
        val alternatives = listOf(
            JsonObject(first + ("evidence_origin" to JsonPrimitive("CACHED"))),
            JsonObject(first + ("dispatched" to JsonPrimitive(false))),
            JsonObject(first + ("arguments" to json("""{"action":"branches","page":2}"""))),
            JsonObject(first + ("arguments" to json("""{"action":"branches","after":"cursor"}"""))),
            JsonObject(first + ("arguments" to json("""{"action":"branches","view_cursor":"local"}"""))),
            JsonObject(first + ("result" to json("""{"items":[],"has_more":false,"pagination_inconsistent":true}"""))),
            JsonObject(first + ("result" to json("""{"items":[],"has_more":false,"complete":false}"""))),
            JsonObject(first + ("result" to json("""{"observationTruncated":true,"excerpt":{"items":[],"has_more":false}}"""))),
            JsonObject(first + ("inventory_observation" to json("""{"schema":"github.inventory-observation.v1","has_more":true}""")))
        )
        alternatives.forEach { assertEquals(JsonPrimitive("NOT_OBSERVED"), status(it)) }
    }

    @Test fun retainedDispatchProgressQualifiesOnlyTheExactSuccessfulAdvancingPage() {
        fun execution(page: Int, count: Int, rejected: Boolean = false, repeated: Boolean = false) = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("parent_result_successful", !rejected)
            put(
                "pagination_progress",
                buildJsonObject {
                    put("schema", "github.pagination-progress.v1")
                    put("remote_page", page)
                    put("remote_pages_observed", JsonArray((1..page).map(::JsonPrimitive)))
                    put("unique_records_observed", count)
                    put("upstream_rows_returned", 1)
                    put("cursor_repeated", repeated)
                    put("complete", false)
                }
            )
        }
        val first = JsonObject(
            branchPage() + mapOf(
                "result" to json("""{"observationTruncated":true,"excerpt":{}}"""),
                "view" to buildJsonObject { put("continuation_call", remotePage()) },
                "execution" to execution(1, 1)
            )
        )
        val next = JsonObject(
            first + mapOf(
                "receipt_id" to JsonPrimitive("branches-2"),
                "arguments" to json("""{"action":"branches","page":2}"""),
                "view" to JsonObject(emptyMap()),
                "execution" to execution(2, 2)
            )
        )
        assertTrue(GitHubPaginationConformance.advanced(remotePage(), listOf(first, next)))
        assertEquals(JsonPrimitive("ADVANCEMENT_VERIFIED"), GitHubPaginationConformance.snapshot("github_context", "branches", listOf(first, next))["status"])
        val invalid = listOf(
            JsonObject(next + ("execution" to execution(1, 2))),
            JsonObject(next + ("execution" to execution(2, 2, rejected = true))),
            JsonObject(next + ("execution" to execution(2, 2, repeated = true))),
            JsonObject(next + ("execution" to execution(2, 1))),
            JsonObject(next + ("evidence_origin" to JsonPrimitive("CACHED")))
        )
        invalid.forEach { assertFalse(GitHubPaginationConformance.advanced(remotePage(), listOf(first, it))) }
        assertFalse(GitHubPaginationConformance.advanced(remotePage(), listOf(next, first)))
    }

    @Test fun contradictoryDispatchCannotBeMaskedByCanonicalBodyOrLegacyRows() {
        val first = JsonObject(branchPage() + ("view" to buildJsonObject { put("continuation_call", remotePage()) }))
        val next = JsonObject(
            first + mapOf(
                "receipt_id" to JsonPrimitive("branches-2"),
                "arguments" to json("""{"action":"branches","page":2}"""),
                "view" to JsonObject(emptyMap()),
                "result" to json("""{"items":[{"name":"feature"}],"has_more":false}""")
            )
        )
        val progress = json("""{"schema":"github.pagination-progress.v1","remote_page":2,"remote_pages_observed":[1,2],"unique_records_observed":2,"complete":true}""")
        fun dispatch(value: JsonObject, successful: Boolean = true) = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("parent_result_successful", successful)
            put("pagination_progress", value)
        }
        val body = JsonObject((next["result"] as JsonObject) + ("pagination_progress" to progress))
        val canonical = JsonObject(next + ("result" to body))
        assertTrue(GitHubPaginationConformance.advanced(remotePage(), listOf(first, next)))
        assertTrue(GitHubPaginationConformance.advanced(remotePage(), listOf(first, JsonObject(canonical + ("execution" to dispatch(progress))))))
        val rejected = listOf(
            JsonObject(next + ("execution" to dispatch(progress, successful = false))),
            JsonObject(canonical + ("execution" to dispatch(progress, successful = false))),
            JsonObject(canonical + ("execution" to dispatch(JsonObject(progress + ("remote_page" to JsonPrimitive(1)))))),
            JsonObject(canonical + ("execution" to dispatch(JsonObject(progress + ("unique_records_observed" to JsonPrimitive(1)))))),
            JsonObject(canonical + ("execution" to dispatch(JsonObject(progress + ("complete" to JsonPrimitive(false)))))),
            JsonObject(canonical + ("execution" to dispatch(JsonObject(progress + ("cursor_repeated" to JsonPrimitive(true)))))),
            JsonObject(canonical + ("execution" to dispatch(JsonObject(progress + ("remote_pages_observed" to JsonArray(listOf(JsonPrimitive(2)))))))),
            JsonObject(next + ("result" to JsonObject(body + ("pagination_progress" to JsonPrimitive("malformed")))))
        )
        rejected.forEach { assertFalse(GitHubPaginationConformance.advanced(remotePage(), listOf(first, it))) }
        val revisionBound = JsonObject(progress + ("source_revision" to JsonPrimitive(sha)))
        val revisionBody = JsonObject(body + ("pagination_progress" to revisionBound))
        val wrongRevision = dispatch(JsonObject(revisionBound + ("source_revision" to JsonPrimitive(nextSha))))
        assertFalse(GitHubPaginationConformance.advanced(remotePage(), listOf(first, JsonObject(next + mapOf("result" to revisionBody, "execution" to wrongRevision)))))
    }

    @Test fun firstPageExhaustionRejectsConflictingDispatchEvidence() {
        val body = json("""{"items":[{"name":"main"}],"has_more":false,"pagination_progress":{"schema":"github.pagination-progress.v1","remote_page":1,"unique_records_observed":1,"complete":true}}""")
        val first = JsonObject(branchPage() + ("result" to body))
        val progress = body["pagination_progress"] as JsonObject
        fun status(value: JsonObject, successful: Boolean = true): JsonPrimitive? {
            val execution = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("parent_result_successful", successful)
                put("pagination_progress", value)
            }
            val receipt = JsonObject(first + ("execution" to execution))
            return GitHubPaginationConformance.snapshot("github_context", "branches", listOf(receipt))["status"] as? JsonPrimitive
        }
        assertEquals(JsonPrimitive("NO_CONTINUATION_AVAILABLE"), status(progress))
        assertEquals(JsonPrimitive("NOT_OBSERVED"), status(progress, successful = false))
        assertEquals(JsonPrimitive("NOT_OBSERVED"), status(JsonObject(progress + ("complete" to JsonPrimitive(false)))))
        assertEquals(JsonPrimitive("NOT_OBSERVED"), status(JsonObject(progress + ("remote_page" to JsonPrimitive(2)))))
        assertEquals(JsonPrimitive("NOT_OBSERVED"), status(JsonObject(progress + ("cursor_repeated" to JsonPrimitive(true)))))
        val malformedBodyProgress = listOf(
            JsonPrimitive("malformed"),
            JsonObject(progress + ("schema" to JsonPrimitive("unknown"))),
            JsonObject(progress + ("remote_page" to JsonPrimitive(2))),
            JsonObject(progress - "remote_page")
        )
        for (invalid in malformedBodyProgress) {
            val receipt = JsonObject(first + ("result" to JsonObject(body + ("pagination_progress" to invalid))))
            assertEquals(JsonPrimitive("NOT_OBSERVED"), GitHubPaginationConformance.snapshot("github_context", "branches", listOf(receipt))["status"])
        }
        assertEquals(JsonPrimitive("NO_CONTINUATION_AVAILABLE"), GitHubPaginationConformance.snapshot("github_context", "branches", listOf(first))["status"])
    }

    @Test fun firstLiveStatusLocksRepositoryRevisionAndIdentity() {
        val record = source()
        val original = record.toString()
        val context = GitHubIntegrationRunContext.capture(record, "2026-03-10")!!
        assertTrue(GitHubIntegrationRunContext.valid(context))
        assertEquals(JsonPrimitive(sha), context["commit_sha"])
        assertEquals(JsonPrimitive("owner"), context["owner"])
        assertEquals(JsonPrimitive("fixtures"), context["repository_name"])
        assertEquals(JsonPrimitive("LOCKED"), GitHubIntegrationRunContext.snapshot(mapOf("source" to record))["state"])
        assertEquals(original, record.toString())
    }

    @Test fun actionProjectionsKeepTheExecutorContractButRealChangesInvalidate() {
        val contract = json("""{"type":"object","properties":{"action":{"enum":["status","branches"]}}}""")
        fun definition(action: String): AgentToolDefinition {
            val wire = json("""{"type":"object","properties":{"action":{"enum":["$action"]}}}""")
            return AgentToolDefinition("github_context", "", wire, schemaProjection = AgentToolSchemaProjection(contract, wire))
        }
        val first = GitHubIntegrationRunContext.toolContracts(mapOf("github_context" to definition("status"))).getValue("github_context")
        val second = GitHubIntegrationRunContext.toolContracts(mapOf("github_context" to definition("branches"))).getValue("github_context")
        assertEquals(contract, first)
        assertEquals(first, second)
        val changed = GitHubIntegrationRunContext.toolContracts(
            mapOf("github_context" to definition("branches").copy(inputSchema = json("""{"type":"object","required":["new"]}""")))
        ).getValue("github_context")
        assertFalse(changed == contract)
        val initial = JsonObject(source() + ("tool_schema_sha256" to JsonPrimitive(GitHubEvidenceBook.digest(first.toString()))))
        val compatible = JsonObject(source("next") + ("tool_schema_sha256" to JsonPrimitive(GitHubEvidenceBook.digest(second.toString()))))
        val incompatible = JsonObject(source("changed") + ("tool_schema_sha256" to JsonPrimitive(GitHubEvidenceBook.digest(changed.toString()))))
        assertEquals(JsonPrimitive("LOCKED"), GitHubIntegrationRunContext.snapshot(linkedMapOf("first" to initial, "next" to compatible))["state"])
        assertEquals(JsonPrimitive("INVALIDATED"), GitHubIntegrationRunContext.snapshot(linkedMapOf("first" to initial, "changed" to incompatible))["state"])
    }

    @Test fun changedHeadInvalidatesInsteadOfRebindingEvenIfItLaterReturns() {
        val records = linkedMapOf("source" to source(), "moved" to source("moved", nextSha), "returned" to source("returned"))
        val state = GitHubIntegrationRunContext.snapshot(records)
        assertEquals(JsonPrimitive("INVALIDATED"), state["state"])
        assertEquals(JsonPrimitive(sha), state.getValue("context").jsonObject["commit_sha"])
        assertEquals(JsonPrimitive(false), state["acquisition_allowed"])
        assertEquals(JsonArray(listOf(JsonPrimitive("BRANCH_REVISION_CHANGED"))), state["conflict_reason_codes"])
        assertTrue(state.getValue("reason").jsonPrimitive.content.startsWith("Revision context invalidated: BRANCH_REVISION_CHANGED."))
        assertEquals(state, GitHubIntegrationRunContext.snapshot(Json.parseToJsonElement(JsonObject(records).toString()).jsonObject.mapValues { it.value.jsonObject }))
    }

    @Test fun ownedFixtureAndExplicitReadSourceDoNotRebaseSelectedHead() {
        val fixture = JsonObject(source("fixture", nextSha, "codex-self-test/run") + ("arguments" to json("""{"action":"status","branch":"codex-self-test/run"}""")))
        val foreign = JsonObject(source("foreign", nextSha) + mapOf("repository" to JsonPrimitive("other/source"), "repository_role" to JsonPrimitive("READ_SOURCE")))
        val state = GitHubIntegrationRunContext.snapshot(linkedMapOf("source" to source(), "fixture" to fixture, "foreign" to foreign))
        assertEquals(JsonPrimitive("LOCKED"), state["state"])
        assertEquals(JsonPrimitive(sha), state.getValue("context").jsonObject["commit_sha"])
    }

    @Test fun authorizationChangeInvalidatesTheOriginalRun() {
        val changed = JsonObject(source("changed") + (GitHubPolicyReadRecovery.AUTHORITY to JsonPrimitive("f".repeat(64))))
        val state = GitHubIntegrationRunContext.snapshot(linkedMapOf("source" to source(), "changed" to changed))
        assertEquals(JsonPrimitive("INVALIDATED"), state["state"])
        assertEquals(JsonArray(listOf(JsonPrimitive("AUTHORIZATION_IDENTITY_CHANGED"))), state["conflict_reason_codes"])
    }

    @Test fun initialStatusFromAnotherBranchCannotLockTheRequestedTarget() {
        val mismatched = JsonObject(source() + ("workspace_branch" to JsonPrimitive("feature/requested")))
        assertEquals(null, GitHubIntegrationRunContext.capture(mismatched, "2026-03-10"))
        val state = GitHubIntegrationRunContext.snapshot(mapOf("source" to mismatched))
        assertEquals(JsonPrimitive("INCOMPLETE"), state["state"])
        assertTrue(state.toString().contains("SELECTED_BRANCH_STATUS_MISMATCH"))
    }

    @Test fun missingMetadataRemainsUnknownAndCannotQualifyLegacySuccess() {
        val legacy = JsonObject(source() - setOf("observed_at_ms", "tool_schema_sha256", GitHubPolicyReadRecovery.AUTHORITY, "api_version"))
        val report = report(mapOf("source" to legacy), listOf(row("github_context:status")))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["INCONCLUSIVE"])
        assertEquals(JsonNull, report["started_at_ms"])
        assertTrue(report.toString().contains("AUTHENTICATION_IDENTITY"))
    }

    @Test fun cachedStatusCannotCreateLiveExecutionContext() {
        val cached = JsonObject(source() + ("evidence_origin" to JsonPrimitive("CACHED")))
        assertEquals(null, GitHubIntegrationRunContext.capture(cached, "2026-03-10"))
        assertEquals(JsonPrimitive("INCOMPLETE"), GitHubIntegrationRunContext.snapshot(mapOf("cached" to cached))["state"])
    }

    @Test fun nestedGraphRequestAtDifferentRevisionCannotQualifyReferenceOnlyResult() {
        val graph = JsonObject(
            source("graph") + mapOf(
                "tool" to JsonPrimitive("repository_graph"),
                "arguments" to json("""{"action":"task_context_bundle","options":{"source":"$nextSha","target":"feature/work"}}"""),
                "result" to json("""{"source_sha":"$sha","branch":"main","coverage":"REFERENCES_ONLY"}""")
            )
        )
        assertEquals(listOf("REQUESTED_GRAPH_REVISION_NOT_OBSERVED", "REQUESTED_GRAPH_BRANCH_NOT_OBSERVED"), GitHubIntegrationRunContext.resourceConflicts(graph))
        val state = GitHubIntegrationRunContext.snapshot(linkedMapOf("source" to source(), "graph" to graph))
        assertEquals(JsonPrimitive("INVALIDATED"), state["state"])
        val conflicting = JsonObject(graph + ("result" to json("""{"source_sha":"$nextSha","commit_sha":"$sha","branch":"feature/work"}""")))
        assertEquals(listOf("REQUESTED_GRAPH_REVISION_NOT_OBSERVED", "GRAPH_REVISION_FIELDS_DISAGREE"), GitHubIntegrationRunContext.resourceConflicts(conflicting))
        val unasserted = JsonObject(graph + mapOf("arguments" to json("""{"action":"task_context_bundle"}"""), "result" to json("""{"source_sha":"$nextSha","commit_sha":"$nextSha","branch":"main"}""")))
        assertEquals(JsonPrimitive("INVALIDATED"), GitHubIntegrationRunContext.snapshot(linkedMapOf("source" to source(), "graph" to unasserted))["state"])
    }

    @Test fun schemaUnknownFieldsDoNotChangeCapturedContextIntegrity() {
        val context = GitHubIntegrationRunContext.capture(source(), "2026-03-10")!!
        val tampered = JsonObject(context + ("commit_sha" to JsonPrimitive(nextSha)))
        assertFalse(GitHubIntegrationRunContext.valid(tampered))
        val receipt = JsonObject(source("changed") + ("execution_context" to tampered))
        assertEquals(JsonPrimitive("INVALIDATED"), GitHubIntegrationRunContext.snapshot(linkedMapOf("source" to source(), "changed" to receipt))["state"])
    }

    @Test fun everyRequestedCapabilityGetsItsOwnTerminalResultAndTraceableReceipt() {
        val records = mapOf("source" to source())
        val rows = listOf(row("github_context:status"), row("github_issue:get", "UNTESTED", ""), row("github_release:publish", "NOT_REQUESTED", "", required = false, read = false))
        val report = report(records, rows)
        assertEquals(JsonPrimitive(2), report["requested_count"])
        assertEquals(JsonPrimitive(1), report["excluded_count"])
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["PASSED"])
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["BLOCKED_PREREQUISITE"])
        assertEquals(JsonPrimitive(true), report["all_requested_capabilities_have_terminal_result"])
        assertEquals(JsonPrimitive(false), report["all_requested_capabilities_tested"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        val operations = report.getValue("per_operation_results").jsonArray.map { it.jsonObject }
        assertEquals(JsonArray(listOf(JsonPrimitive("source"))), operations.first()["evidence_receipt_ids"])
        assertEquals(JsonPrimitive("SKIPPED_UNSAFE"), operations.last()["status"])
        assertTrue(operations.all { it["terminal"] == JsonPrimitive(true) && it["prerequisite"] != null && it["next_transition"] != null })
    }

    @Test fun repeatedCallsDoNotInflateTheCapabilityDenominator() {
        val records = linkedMapOf("source" to source(), "again" to source("again"))
        val capability = JsonObject(row("github_context:status") + ("receipt_ids" to JsonArray(listOf(JsonPrimitive("source"), JsonPrimitive("again")))))
        val report = report(records, listOf(capability))
        assertEquals(JsonPrimitive(1), report["requested_count"])
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["PASSED"])
        assertEquals(2, report.getValue("per_operation_results").jsonArray.single().jsonObject.getValue("request_receipts").jsonArray.size)
    }

    @Test fun boundedPreviewsRetainEveryReceiptIdAndNeverChangeTheOperationCount() {
        val records = (0 until 40).associate { index -> "read$index" to source("read$index") }
        val ids = JsonArray(records.keys.map(::JsonPrimitive))
        val capability = JsonObject(row("github_context:status", receiptId = "read0") + ("receipt_ids" to ids))
        val report = report(records, listOf(capability))
        val operation = report.getValue("per_operation_results").jsonArray.single().jsonObject
        assertEquals(ids, operation["evidence_receipt_ids"])
        assertEquals(4, operation.getValue("request_receipts").jsonArray.size)
        assertEquals(JsonPrimitive(36), operation["omitted_request_receipt_preview_count"])
        assertEquals(JsonPrimitive(1), report["requested_count"])
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["PASSED"])
    }

    @Test fun partialTraversalAndCatalogOmissionsNeverReportAllTested() {
        val capability = JsonObject(row("github_context:status") + ("inventory_status" to JsonPrimitive("PARTIAL")))
        val report = report(mapOf("source" to source()), listOf(capability), finalCatalog = false)
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["PARTIAL"])
        assertEquals(JsonPrimitive(false), report["all_requested_capabilities_have_terminal_result"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun successfulPageWithRetainedNextPageHasPartialTerminalStatus() {
        val pending = JsonArray(listOf(json("""{"tool":"github_context","arguments":{"action":"status","page":2}}""")))
        val report = GitHubCapabilityConformance.snapshot(task, JsonArray(listOf(row("github_context:status"))), mapOf("source" to source()), JsonArray(emptyList()), json("""{"denominator_final":true}"""), pending)
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["PARTIAL"])
        assertEquals(JsonPrimitive(false), report["all_requested_capabilities_tested"])
        assertTrue(report.toString().contains("retained continuation recipes"))
    }

    @Test fun qualifiedOperationSampleKeepsOptionalRemotePagesWithoutClaimingFullTraversal() {
        val records = linkedMapOf("source" to source(), "branches" to branchPage())
        val before = records.toString()
        assertEquals(JsonPrimitive(true), GitHubIntegrationRunContext.snapshot(records)["qualification_eligible"])
        for ((request, full) in listOf(
            "Test all GitHub integration tools as a smoke test" to false,
            "Test all GitHub integration tools with sampled pagination" to false,
            "Test all tools [github-integration-scope:v2 catalog=full pagination=sample]" to false,
            "Test all tools; do not complete pending pagination" to false,
            "Test all GitHub integration tools" to true,
            "Test GitHub integration ${GitHubChecklistScope.PRESET_SCOPE}" to true,
            "Test all tools as a smoke test; complete pending pagination" to true
        )) {
            val report = scopedReport(request, records)
            val operation = report.getValue("per_operation_results").jsonArray.single().jsonObject
            assertEquals(request, JsonPrimitive(!full), report["completion_verified"])
            assertEquals(request, JsonPrimitive(if (full) "PARTIAL" else "PASSED"), operation["status"])
            assertEquals(JsonPrimitive(1), operation["pending_continuation_count"])
            assertEquals(JsonPrimitive(if (full) 1 else 0), operation["required_pending_continuation_count"])
            assertEquals(JsonPrimitive(if (full) 0 else 1), operation["optional_pending_continuation_count"])
            assertEquals(JsonPrimitive("PARTIAL"), operation["inventory_status"])
            assertEquals(JsonPrimitive(if (full) "COMPLETE_INVENTORY_REQUESTED" else "BOUNDED_SMOKE_SAMPLE"), report["pagination_mode"])
            if (!full) assertTrue(operation.getValue("prerequisite").toString().contains("not complete"))
        }
        assertEquals(before, records.toString())
    }

    @Test fun sampledScopeStillRequiresLocalFragmentsAndExplicitPartialWork() {
        val request = "Test all tools as a smoke test"
        val local = json("""{"tool":"github_context","arguments":{"view_cursor":"saved:1"}}""")
        val malformed = json("""{"tool":"github_context","arguments":null}""")
        for (continuation in listOf(local, malformed)) {
            val report = scopedReport(request, pending = JsonArray(listOf(continuation)))
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertEquals(JsonPrimitive("PARTIAL"), report.getValue("per_operation_results").jsonArray.single().jsonObject["status"])
        }
        val graph = JsonObject(source("graph") + mapOf("tool" to JsonPrimitive("repository_graph"), "arguments" to json("""{"action":"index"}""")))
        for (capability in listOf(
            JsonObject(row("repository_graph:index", "BLOCKED", "graph") + ("blocker_code" to JsonPrimitive("CONTINUATION_REQUIRED"))),
            JsonObject(row("repository_graph:index", receiptId = "graph") + ("inventory_status" to JsonPrimitive("PARTIAL")))
        )) {
            val report = scopedReport(request, linkedMapOf("source" to source(), "graph" to graph), capability, JsonArray(emptyList()))
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertEquals(JsonPrimitive("PARTIAL"), report.getValue("per_operation_results").jsonArray.single().jsonObject["status"])
        }
    }

    @Test fun optionalRemoteRecipesCannotBypassIdentityOrAuthorizationProof() {
        val request = "Test all tools with sampled pagination"
        val capability = row("github_context:branches", receiptId = "branches")
        val normal = linkedMapOf("source" to source(), "branches" to branchPage())
        val cases = listOf(
            Triple(normal + ("source" to JsonObject(source() + ("evidence_origin" to JsonPrimitive("CACHED")))), capability, "INCONCLUSIVE"),
            Triple(normal + ("source" to JsonObject(source() - GitHubPolicyReadRecovery.AUTHORITY)), capability, "INCONCLUSIVE"),
            Triple(normal + ("branches" to JsonObject(branchPage() - "tool_schema_sha256")), capability, "INCONCLUSIVE"),
            Triple(normal + ("moved" to source("moved", nextSha)), capability, "INCONCLUSIVE"),
            Triple(normal, JsonObject(capability + ("readiness" to json("""{"authorization_state":"DENIED"}"""))), "NOT_AUTHORIZED"),
            Triple(normal, JsonObject(capability + ("successful_receipt_ids" to JsonArray(listOf(JsonPrimitive("missing"))))), "INCONCLUSIVE")
        )
        for ((records, candidate, expected) in cases) {
            val report = scopedReport(request, records, candidate)
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertEquals(JsonPrimitive(expected), report.getValue("per_operation_results").jsonArray.single().jsonObject["status"])
        }
    }

    @Test fun sampledTraversalCannotBypassCleanupOrFinalCatalogProof() {
        val request = "Test all tools as a smoke test"
        assertEquals(JsonPrimitive(false), scopedReport(request, finalCatalog = false)["completion_verified"])
        val write = JsonObject(source("write") + mapOf("tool" to JsonPrimitive("github_commit"), "arguments" to json("""{"action":"commit"}""")))
        val fixture = json("""{"branch":"codex-self-test/owned","creation_receipt":"write","ownership_verified":true,"final_state_verified":false}""")
        val report = scopedReport(
            request,
            linkedMapOf("source" to source(), "write" to write),
            row("github_commit:commit", receiptId = "write", read = false),
            JsonArray(listOf(json("""{"tool":"github_commit","arguments":{"action":"commit","page":2}}"""))),
            JsonArray(listOf(fixture))
        )
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("CLEANUP_FAILED"), report.getValue("per_operation_results").jsonArray.single().jsonObject["status"])
    }

    @Test fun unknownMutationAndUnverifiedCleanupRemainSeparateFromSuccess() {
        val write = JsonObject(source("write") + mapOf("tool" to JsonPrimitive("github_commit"), "arguments" to json("""{"action":"commit"}"""), "remote_mutation" to JsonPrimitive(true), "execution" to json("""{"unknown_mutations":1}""")))
        val fixture = json("""{"branch":"codex-self-test/owned","creation_receipt":"write","ownership_verified":true,"final_state_verified":false}""")
        val report = report(linkedMapOf("source" to source(), "write" to write), listOf(row("github_commit:branch", receiptId = "write", read = false)), JsonArray(listOf(fixture)))
        assertEquals(JsonPrimitive("POSSIBLY_APPLIED"), report["source_changes_made"])
        assertEquals(JsonPrimitive("CLEANUP_FAILED"), report["cleanup_status"])
        assertEquals(JsonPrimitive(1), report.getValue("counts").jsonObject["CLEANUP_FAILED"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun privateSourceAndCredentialsNeverAppearInSanitizedRequests() {
        val args = json("""{"action":"comment","issue_number":12,"body":"private source","authorization":"Bearer leaked","query":"token contents","branch":"ghp_secretValue"}""")
        val sanitized = GitHubCapabilityConformance.redactArguments(args)
        assertEquals(JsonPrimitive(12), sanitized["issue_number"])
        assertEquals(JsonPrimitive("comment"), sanitized["action"])
        assertFalse(sanitized.toString().contains("private source"))
        assertFalse(sanitized.toString().contains("Bearer leaked"))
        assertFalse(sanitized.toString().contains("token contents"))
        assertFalse(sanitized.toString().contains("ghp_secretValue"))
    }

    @Test fun productionRepositoryCannotProduceNewFixturePasses() {
        val prod = JsonObject(source() + ("result" to json("""{"branch":"main","commit_sha":"$sha","repository":{"full_name":"owner/fixtures","private":true,"topics":[]}}""")))
        val report = report(mapOf("source" to prod), listOf(row("github_issue:create", "UNTESTED", "", read = false)))
        val operation = report.getValue("per_operation_results").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("BLOCKED_PREREQUISITE"), operation["status"])
        assertTrue(operation.getValue("prerequisite").toString().contains("dedicated private test repository"))
        val rejected = JsonObject(source("rejected") + mapOf("tool" to JsonPrimitive("github_commit"), "success" to JsonPrimitive(false), "error_code" to JsonPrimitive("ISOLATED_FIXTURE_REPOSITORY_REQUIRED")))
        val fresh = report(linkedMapOf("source" to source(), "rejected" to rejected), listOf(row("github_commit:branch", "PREFLIGHT_REJECTED", "rejected", read = false)))
        assertEquals(JsonPrimitive(1), fresh.getValue("counts").jsonObject["BLOCKED_PREREQUISITE"])
        assertEquals(JsonPrimitive(0), fresh.getValue("counts").jsonObject["FAILED"])
    }

    @Test fun preflightRejectionIsBlockedAndDoesNotCountAsExecution() {
        val rejected = JsonObject(
            source("rejected") + mapOf(
                "success" to JsonPrimitive(false),
                "dispatched" to JsonPrimitive(false),
                "error_code" to JsonPrimitive("PULL_REQUEST_ID_REQUIRED"),
                "execution" to json("""{"phase":"PREFLIGHT_REJECTED","read_requests":0,"mutation_requests":0}""")
            )
        )
        val result = report(linkedMapOf("source" to source(), "rejected" to rejected), listOf(row("github_pr:get", "PREFLIGHT_REJECTED", "rejected")))
        val operation = result.getValue("per_operation_results").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("BLOCKED_PREREQUISITE"), operation["status"])
        assertEquals(JsonPrimitive(false), operation["execution_observed"])
        assertEquals(JsonPrimitive(0), result.getValue("counts").jsonObject["FAILED"])
        assertEquals(JsonArray(listOf(JsonPrimitive("github_pr:get"))), result["untested_capabilities"])
    }

    @Test fun revalidationAndMissingAuthenticationAreNotExplicitDenials() {
        for (code in listOf("GITHUB_AUTHORIZATION_UNVERIFIED", "AUTH_REQUIRED", "DISPATCH_POLICY_CHANGED")) {
            val rejected = JsonObject(source("rejected") + mapOf("success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(false), "error_code" to JsonPrimitive(code)))
            val candidate = JsonObject(row("github_pr:get", "PREFLIGHT_REJECTED", "rejected") + ("readiness" to json("""{"authorization_state":"REVALIDATION_REQUIRED"}""")))
            val result = report(linkedMapOf("source" to source(), "rejected" to rejected), listOf(candidate))
            assertEquals(code, JsonPrimitive(0), result.getValue("counts").jsonObject["NOT_AUTHORIZED"])
            assertEquals(code, JsonPrimitive(1), result.getValue("counts").jsonObject["BLOCKED_PREREQUISITE"])
            assertEquals(JsonPrimitive("REVALIDATION_REQUIRED"), result.getValue("status_summary").jsonObject["repository_authorization"])
        }
    }

    @Test fun actualAuthenticationDenialRemainsDistinctFromPrerequisites() {
        val rejected = JsonObject(source("rejected") + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("AUTH_REQUIRED"), "execution" to json("""{"http_status":401,"read_requests":1,"mutation_requests":0}""")))
        val result = report(linkedMapOf("source" to source(), "rejected" to rejected), listOf(row("github_pr:get", "FAILED", "rejected")))
        assertEquals(JsonPrimitive(1), result.getValue("counts").jsonObject["NOT_AUTHORIZED"])
        assertEquals(JsonPrimitive("DENIAL_OBSERVED"), result.getValue("status_summary").jsonObject["repository_authorization"])
    }

    @Test fun restoredPaginationAuthorityFailureRequiresRevalidationDespiteEarlierReadAccess() {
        val rejected = JsonObject(source("rejected") + mapOf("success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(false), "error_code" to JsonPrimitive("SAVED_VIEW_AUTHORIZATION_CHANGED")))
        val candidate = JsonObject(row("github_context:branches", "PREFLIGHT_REJECTED", "rejected") + ("readiness" to json("""{"authorization_state":"AUTHORIZED"}""")))
        val result = report(linkedMapOf("source" to source(), "rejected" to rejected), listOf(candidate))
        assertEquals(JsonPrimitive(0), result.getValue("counts").jsonObject["NOT_AUTHORIZED"])
        assertEquals(JsonPrimitive(1), result.getValue("counts").jsonObject["BLOCKED_PREREQUISITE"])
        assertEquals(JsonPrimitive("REVALIDATION_REQUIRED"), result.getValue("status_summary").jsonObject["repository_authorization"])
    }

    @Test fun rerunAllCountsAsObservedCiExecutionWithoutClaimingCompletedWorkflow() {
        val rerun = JsonObject(source("rerun") + mapOf("tool" to JsonPrimitive("github_ci"), "arguments" to json("""{"action":"rerun_all","run_id":12}"""), "execution" to json("""{"read_requests":0,"mutation_requests":1}""")))
        val result = report(linkedMapOf("source" to source(), "rerun" to rerun), listOf(row("github_ci:rerun_all", "FAILED", "rerun", read = false)))
        val ci = result.getValue("health_dimensions").jsonArray.map { it.jsonObject }.single { it["dimension"] == JsonPrimitive("CI_EXECUTION") }
        assertEquals(JsonPrimitive(1), ci["executed_count"])
        assertEquals(JsonPrimitive("FAILED"), result.getValue("status_summary").jsonObject["ci_execution"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), result.getValue("status_summary").jsonObject["overall_health"])
    }

    @Test fun cachedSuccessCannotQualifyAnExecutedCapability() {
        val cached = JsonObject(source("cached") + mapOf("shared_result" to JsonPrimitive(true), "evidence_origin" to JsonPrimitive("CACHED")))
        val result = report(linkedMapOf("source" to source(), "cached" to cached), listOf(row("github_pr:get", receiptId = "cached")))
        assertEquals(JsonPrimitive(1), result.getValue("counts").jsonObject["INCONCLUSIVE"])
        assertEquals(JsonPrimitive(false), result["all_requested_capabilities_tested"])
    }

    @Test fun reportSeparatesReadAndMutationDenominatorsAndUnmeasuredDomains() {
        val records = mapOf("source" to JsonObject(source() + ("execution" to json("""{"read_requests":1,"mutation_requests":0}"""))))
        val rows = listOf(
            JsonObject(row("github_context:status") + ("test_lane" to JsonPrimitive("READ_ONLY"))),
            JsonObject(row("github_commit:branch", "UNTESTED", "", required = false, read = false) + ("test_lane" to JsonPrimitive("FIXTURE"))),
            JsonObject(row("github_ci:dispatch", "UNTESTED", "", required = false, read = false) + ("test_lane" to JsonPrimitive("MUTATION"))),
            JsonObject(row("github_pr:merge", "UNTESTED", "", required = false, read = false) + ("test_lane" to JsonPrimitive("PROTECTED_RESOURCE")))
        )
        val result = report(records, rows)
        val modes = result.getValue("mode_counts").jsonArray.map { it.jsonObject }.associateBy { it.getValue("group") }
        assertEquals(JsonPrimitive(1), modes.getValue(JsonPrimitive("READ_ONLY"))["requested_count"])
        assertEquals(JsonPrimitive(1), modes.getValue(JsonPrimitive("READ_ONLY"))["executed_count"])
        assertEquals(JsonPrimitive(0), modes.getValue(JsonPrimitive("MUTATION"))["requested_count"])
        assertEquals(JsonPrimitive(1), modes.getValue(JsonPrimitive("MUTATION"))["excluded_count"])
        assertEquals(JsonPrimitive("NOT_ATTEMPTED"), result.getValue("status_summary").jsonObject["writes"])
        assertEquals(JsonPrimitive("READ_ACCESS_OBSERVED"), result.getValue("status_summary").jsonObject["repository_authorization"])
        val domains = result.getValue("health_dimensions").jsonArray.map { it.jsonObject }.associateBy { it.getValue("dimension") }
        assertEquals(JsonPrimitive("EXCLUDED"), domains.getValue(JsonPrimitive("CI_EXECUTION"))["status"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), domains.getValue(JsonPrimitive("GATEWAY_SOURCE_MAP"))["status"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), domains.getValue(JsonPrimitive("CLEANUP"))["status"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), result.getValue("status_summary").jsonObject["overall_health"])
    }

    @Test fun evidenceJournalKeepsTheOriginalContextAcrossRestartAndBranchAdvance() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        fun journal() = GitHubIntegrationContextJournal(
            "bound-account-task",
            "owner/fixtures",
            load = { saved[it]?.let { value -> json(value.toString()) } },
            save = { id, value -> saved[id] = value },
            exists = { it in saved }
        )
        val first = journal().contextualize(source("first"), "2026-03-10", null)
        val original = saved.entries.single { it.key.startsWith("integration_context_") }.value
        assertNotNull(original)
        val resumed = journal()
        resumed.restore()
        val second = resumed.contextualize(source("second", nextSha), "2026-03-10", null)
        val receipts = linkedMapOf("first" to first, "second" to second)
        assertTrue(receipts.values.all { it["execution_context"] == original })
        assertEquals(JsonPrimitive(sha), original["commit_sha"])
        assertEquals(JsonPrimitive("INVALIDATED"), GitHubIntegrationRunContext.snapshot(receipts)["state"])
        assertEquals(original, saved.entries.single { it.key.startsWith("integration_context_") }.value)
    }

    @Test fun corruptOrUnreadableJournalCannotBeReplacedByNewContext() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val first = GitHubIntegrationContextJournal("bound-account-task", "owner/fixtures", { saved[it] }, { id, value -> saved[id] = value })
        first.contextualize(source(), "2026-03-10", null)
        val key = saved.keys.single()
        saved[key] = JsonObject(saved.getValue(key) + ("commit_sha" to JsonPrimitive(nextSha)))
        var writes = 0
        val corrupt = GitHubIntegrationContextJournal("bound-account-task", "owner/fixtures", { saved[it] }, { _, _ -> writes++ }, { true })
        assertTrue(runCatching { corrupt.contextualize(source("new"), "2026-03-10", null) }.isFailure)
        val unreadable = GitHubIntegrationContextJournal("bound-account-task", "owner/fixtures", { null }, { _, _ -> writes++ }, { true })
        assertTrue(runCatching { unreadable.contextualize(source("new"), "2026-03-10", null) }.isFailure)
        assertEquals(0, writes)
    }

    @Test fun uncertainContextSaveIsReconciledBeforeAnyReplacement() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        var writes = 0
        val journal = GitHubIntegrationContextJournal("bound-account-task", "owner/fixtures", { saved[it] }, { id, value ->
            writes++
            saved[id] = value
            error("Lost local acknowledgement")
        })
        assertTrue(runCatching { journal.contextualize(source(), "2026-03-10", null) }.isFailure)
        val later = journal.contextualize(source("moved", nextSha), "2026-03-10", null)
        assertEquals(1, writes)
        assertEquals(JsonPrimitive(sha), later.getValue("execution_context").jsonObject["commit_sha"])
    }
}
