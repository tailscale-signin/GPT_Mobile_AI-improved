package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAuditEvidenceTest {
    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val task = "Review the selected branch against its base."
    private val tools = listOf("github_context", "github_pr", "github_commit", "github_issue").map { GitHubOperationTool.definition(it) }
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun receipt(id: String, tool: String, arguments: JsonObject, result: JsonObject) = buildJsonObject {
        put("receipt_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("dispatched", true)
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
    }
    private fun status(branch: String = "work") = receipt("status", "github_context", json("""{"action":"status"}"""), json("""{"branch":"$branch","commit_sha":"$head","repository":{"default_branch":"main"}}"""))
    private fun noPulls() = receipt("prs", "github_pr", json("""{"action":"list","state":"open","per_page":100}"""), json("""{"items":[],"page":1,"has_more":false}"""))

    private data class PendingReviewPage(
        val request: String,
        val tool: AgentToolDefinition,
        val arguments: JsonObject,
        val receipts: LinkedHashMap<String, JsonObject>,
        val pendingState: String,
        val completedResult: JsonObject
    )

    private fun pendingReviewPage(operation: String): PendingReviewPage {
        val definition = GitHubOperationTool.definition(operation, "${operation}__selected")
        val pulls = operation.githubOperationFamily() == "github_pr"
        val arguments = if (pulls) {
            json("""{"action":"list","state":"open","per_page":100,"page":2}""")
        } else {
            json("""{"action":"changes","base_sha":"$base","commit_sha":"$head","include_patches":true,"page":2}""")
        }
        val completed = if (pulls) {
            json("""{"items":[],"page":2,"has_more":false}""")
        } else {
            json("""{"base_sha":"$base","head_sha":"$head","files":[{"filename":"A.kt"}],"page":2,"has_more":false}""")
        }
        val result = JsonObject(
            completed + buildJsonObject {
                put("page", 1)
                put("has_more", true)
                put(
                    "continuation_call",
                    buildJsonObject {
                        put("tool", definition.name)
                        put("arguments", arguments)
                    }
                )
            }
        )
        val first = receipt("page-1", definition.name, JsonObject(arguments + ("page" to JsonPrimitive(1))), result)
        return PendingReviewPage(
            if (pulls) task else "$task\nBaseline: $base",
            definition,
            arguments,
            linkedMapOf("status" to JsonObject(status() + ("tool" to JsonPrimitive("github_context__selected"))), "page-1" to first),
            if (pulls) "PR_BASE_LOOKUP" else "COMPARISON_PAGES_PENDING",
            completed
        )
    }

    private fun checkSource(): JsonObject = buildJsonObject {
        put("commit_sha", head)
        put("state", "RUNNING")
        put("has_more", false)
        put(
            "check_details",
            buildJsonObject {
                put("total_count", 18)
                put(
                    "check_runs",
                    JsonArray(
                        (1..18).map { index ->
                            buildJsonObject {
                                put("id", index)
                                put("name", if (index == 18) "Validate exact release commit" else "Check $index")
                                put("status", if (index == 18) "in_progress" else "completed")
                                put("conclusion", if (index == 18) JsonPrimitive(null as String?) else JsonPrimitive(if (index == 17) "skipped" else "success"))
                                put("html_url", "https://github.com/owner/repo/actions/runs/$index")
                                put("started_at", "2026-11-09T18:35:00Z")
                                put("completed_at", if (index == 18) JsonPrimitive(null as String?) else JsonPrimitive("2026-11-09T18:36:00Z"))
                                put(
                                    "app",
                                    buildJsonObject {
                                        put("id", 7)
                                        put("owner", buildJsonObject { put("avatar_url", "a".repeat(2000)) })
                                        put(
                                            "permissions",
                                            buildJsonObject {
                                                put("contents", "write")
                                                put("metadata", "x".repeat(2000))
                                            }
                                        )
                                    }
                                )
                                put(
                                    "output",
                                    buildJsonObject {
                                        put("title", "Check $index")
                                        put("summary", "log details ".repeat(1000))
                                    }
                                )
                                put("required", true) // Unqualified upstream metadata must not become policy evidence.
                            }
                        }
                    )
                )
            }
        )
        put("status_details", json("""{"total_count":0,"state":"pending","statuses":[]}"""))
    }

    @Test fun eighteenHeavyChecksFitOneFacadeResponseAndRetainFullOriginal() = runBlocking {
        val source = checkSource()
        var dispatches = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", json("{}"))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Json(source), false)
            }
        }
        val args = json("""{"action":"checks","commit_sha":"$head","response_detail":"compact"}""")
        val result = GitHubOperationTool("github_context", backend, "audit-checks").execute("checks", args)
        val envelope = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(true), envelope["local_page_complete"])
        assertTrue(envelope.toString().encodeToByteArray().size.toString(), envelope.toString().encodeToByteArray().size <= 8192)
        val data = envelope.getValue("data").jsonObject
        val counts = json("""{"successful":16,"skipped":1,"in_progress":1,"failed":0,"other_completed":0}""")
        assertEquals(JsonPrimitive(18), data["observed_checks"])
        assertEquals(JsonPrimitive(0), data["observed_statuses"])
        assertEquals(counts, data["captured_check_counts"])
        assertEquals(JsonPrimitive(true), data["check_inventory_complete"])
        // Every captured row keeps its identity and outcome, without repeated producer metadata.
        val rows = (data.getValue("check_details").jsonObject.getValue("check_runs") as JsonArray).map { it.jsonObject }
        assertEquals((1..18).map(::JsonPrimitive), rows.map { it["id"] })
        assertEquals(setOf("id", "name", "status", "conclusion", "html_url", "app"), rows.flatMap { it.keys }.toSet())
        assertEquals(json("""{"total_count":0,"statuses":[]}"""), data["status_details"])
        val projection = data.getValue("projection").jsonObject
        assertEquals(JsonPrimitive("CAPTURED_STATUS_COUNTS"), projection["kind"])
        val retained = (result.retainedContent as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(retained.toString())), projection["source_result_sha256"])
        val traversal = json("""{"has_more":false,"upstream_has_more":false,"complete":true,"traversal_state":"COMPLETE"}""")
        assertEquals(JsonObject(source + traversal), JsonObject(retained - "pagination_progress"))
        assertEquals(JsonPrimitive(true), retained.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(retained["pagination_progress"], data["pagination_progress"])
        assertEquals(18, (retained.getValue("check_details").jsonObject["check_runs"] as JsonArray).size)
        assertFalse(envelope.toString().contains("avatar_url"))
        assertFalse(envelope.toString().contains("\"required\":true"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("retained_original_complete"))
        assertEquals(1, dispatches)
        val summary = envelope["semantic_summary"] as JsonObject
        assertEquals(counts, summary["check_counts"])
        val report = GitHubPartialReport.render(listOf(requireNotNull(GitHubPartialReport.observe(ProviderEvent.ToolCall("checks", "github_context", args), result))))
        assertTrue(report.contains("16 successful, 1 skipped, 1 in progress, 0 failed"))
        assertTrue(report.contains(head))
    }

    @Test fun normalReviewHasOnlyRequestedAcceptanceCriteriaAndCountsUnobservedCatalog() {
        val checkpoint = GitHubTestChecklist.checkpoint(task, emptyMap(), tools, 21)
        val capabilities = checkpoint["capabilities"] as JsonArray
        val catalogSize = GitHubTestChecklist.rows(emptyMap(), tools, task).size
        assertTrue(catalogSize > 0)
        assertTrue(capabilities.isEmpty())
        assertEquals(JsonPrimitive("OBSERVED_CAPABILITIES"), checkpoint["coverage_scope"])
        assertEquals(JsonPrimitive(catalogSize), checkpoint["catalog_capability_count"])
        assertEquals(JsonPrimitive(0), checkpoint["retained_capability_count"])
        assertEquals(JsonPrimitive(catalogSize), checkpoint["omitted_unobserved_capability_count"])
        val ledger = checkpoint["acceptance_ledger"] as JsonObject
        assertTrue((ledger["capabilities"] as JsonArray).isEmpty())
        assertTrue((ledger["capability_inventory"] as JsonArray).isEmpty())
        assertTrue((ledger["requirements"] as JsonArray).isNotEmpty())
        assertEquals(JsonPrimitive(false), ledger["completion_verified"])
        assertTrue(((checkpoint["resume_plan"] as JsonObject)["pending_capabilities"] as JsonArray).isEmpty())
        val integrationTask = "Test all authorized GitHub integration tools"
        val integration = GitHubTestChecklist.checkpoint(integrationTask, emptyMap(), tools)
        assertEquals(GitHubTestChecklist.rows(emptyMap(), tools, integrationTask), integration["capabilities"])
        assertTrue((integration["capabilities"] as JsonArray).any { (it as JsonObject)["required"] == JsonPrimitive(true) })
        assertEquals(JsonPrimitive("FULL_CATALOG"), integration["coverage_scope"])
        assertEquals(JsonPrimitive(catalogSize), integration["retained_capability_count"])
        assertEquals(JsonPrimitive(0), integration["omitted_unobserved_capability_count"])
    }

    @Test fun normalReviewRetainsObservedSuccessesRejectionsAndIneligibleHistory() {
        val rejected = JsonObject(
            receipt("rejected", "github_issue", json("""{"action":"headers","state":"open"}"""), json("{}")) +
                mapOf("trusted" to JsonPrimitive(false), "success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(false), "error_code" to JsonPrimitive("INVALID_ARGUMENTS"))
        )
        val ineligible = JsonObject(receipt("ineligible", "github_pr", json("""{"action":"get","number":1}"""), json("{}")) + ("verification_eligible" to JsonPrimitive(false)))
        val obsolete = JsonObject(receipt("obsolete", "github_retired", json("""{"action":"retired"}"""), json("{}")) + ("verification_eligible" to JsonPrimitive(false)))
        val view = receipt("view", "github_ci", json("""{"view_cursor":"source:0:4096"}"""), json("{}"))
        val untrusted = JsonObject(noPulls() + ("trusted" to JsonPrimitive(false)))
        val receipts = linkedMapOf("status" to status(), "rejected" to rejected, "ineligible" to ineligible, "obsolete" to obsolete, "view" to view, "untrusted" to untrusted)
        val full = GitHubTestChecklist.rows(receipts, tools, task)
        val checkpoint = GitHubTestChecklist.checkpoint(task, receipts, tools)
        val capabilities = (checkpoint["capabilities"] as JsonArray).filterIsInstance<JsonObject>()
        assertEquals(full.filter { ((it as JsonObject)["receipt_ids"] as JsonArray).isNotEmpty() }, capabilities)
        assertEquals(setOf("github_context:status", "github_issue:headers", "github_pr:get", "github_retired:retired"), capabilities.map { (it["id"] as JsonPrimitive).content }.toSet())
        assertEquals(setOf("status", "rejected", "ineligible", "obsolete"), capabilities.flatMap { (it["receipt_ids"] as JsonArray).map { id -> (id as JsonPrimitive).content } }.toSet())
        assertTrue(capabilities.all { it["required"] == JsonPrimitive(false) && it["acceptance_role"] == JsonPrimitive("DIAGNOSTIC_ONLY") })
        assertEquals(JsonPrimitive(1), capabilities.single { it["id"] == JsonPrimitive("github_issue:headers") }["rejected_before_dispatch"])
        assertEquals(setOf(JsonPrimitive("ineligible"), JsonPrimitive("obsolete")), capabilities.flatMap { (it["excluded_receipt_ids"] as JsonArray).toList() }.toSet())
        assertEquals(JsonPrimitive(full.size), checkpoint["catalog_capability_count"])
        assertEquals(JsonPrimitive(4), checkpoint["retained_capability_count"])
        assertEquals(JsonPrimitive(full.size - 4), checkpoint["omitted_unobserved_capability_count"])
        assertEquals(GitHubTestChecklist.checkpoint(task, emptyMap(), tools)["requirements"], checkpoint["requirements"])
        assertEquals(JsonPrimitive(false), (checkpoint["acceptance_ledger"] as JsonObject)["completion_verified"])
        assertTrue(((checkpoint["resume_plan"] as JsonObject)["pending_capabilities"] as JsonArray).isEmpty())
        val integrationTask = "Test all authorized GitHub integration tools"
        assertEquals(GitHubTestChecklist.rows(receipts, tools, integrationTask), GitHubTestChecklist.checkpoint(integrationTask, receipts, tools)["capabilities"])
    }

    @Test fun invalidIssueHeadersOffersValidatedListRecoveryWithoutDispatch() = runBlocking {
        var dispatches = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", json("{}"))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Json(json("{}")), false)
            }
        }
        val result = GitHubOperationTool("github_issue", backend, "issue-recovery", modelName = "github_issue__selected").execute("headers", json("""{"action":"headers","state":"open"}"""))
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertFalse(result.dispatched)
        assertEquals(0, dispatches)
        val correction = ((result.content as ToolResultContent.Json).value as JsonObject)["correction_call"] as JsonObject
        assertEquals(JsonPrimitive("github_issue__selected"), correction["tool"])
        assertEquals(json("""{"action":"list","state":"open"}"""), correction["arguments"])
        val precheck = ToolArgumentValidator.rejection("precheck", "github_issue__selected", json("""{"action":"headers","state":"open"}"""), GitHubOperationTool.definition("github_issue").inputSchema)
        assertEquals(correction, ((precheck.content as ToolResultContent.Json).value as JsonObject)["correction_call"])
    }

    @Test fun outOfOrderReceiptCountersCannotRestoreSpentCallsAndLiveLedgerWins() {
        val records = linkedMapOf("new" to json("""{"receipt_id":"new","tool_budget":{"used":43,"limit":64}}"""), "old" to json("""{"receipt_id":"old","tool_budget":{"used":11,"limit":64}}"""))
        assertEquals(21, GitHubChecklistBudget.remaining(records))
        assertEquals(9, GitHubChecklistBudget.remaining(records, 9))
        val checkpoint = GitHubChecklistBudget.checkpoint(records, 9)
        assertEquals(JsonPrimitive("LIVE_EXECUTION_LEDGER"), checkpoint["remaining_source"])
        assertEquals(JsonPrimitive(43), checkpoint["observed_used_calls"])
    }

    @Test fun missingProtectionDoesNotBecomeNoRequiredChecks() = runBlocking {
        val observed = GitHubInspection { path ->
            when {
                path.endsWith("/protection") -> error("Access denied")
                path.contains("/rules/branches/") -> JsonArray(emptyList())
                else -> json("""{"name":"main","protected":false,"commit":{"sha":"${"a".repeat(40)}"}}""")
            }
        }.execute("branch_context", "/repos/owner/repo", json("""{"branch":"main"}"""), 1)
        val policy = observed["policy"] as JsonObject
        assertEquals(JsonPrimitive("UNKNOWN"), policy["required_checks_state"])
        assertEquals(JsonPrimitive(false), policy["required_checks_complete"])
        assertEquals(JsonPrimitive(true), (observed["rules"] as JsonObject)["available"])
    }

    @Test fun nestedProtection404RetainsUnknownPolicyEvenWhenRulesReturnRequiredChecks() = runBlocking {
        val observed = GitHubInspection { path ->
            when {
                path.endsWith("/protection") -> throw GitHubRequestRejected(404, "Not found")
                path.contains("/rules/branches/") -> JsonArray(listOf(json("""{"type":"required_status_checks","parameters":{"required_status_checks":[{"context":"Required verification"}]}}""")))
                else -> json("""{"name":"main","protected":false,"commit":{"sha":"${"a".repeat(40)}"}}""")
            }
        }.execute("branch_context", "/repos/owner/repo", json("""{"branch":"main"}"""), 1)
        val policy = observed["policy"] as JsonObject
        assertEquals(JsonPrimitive(404), (observed["protection"] as JsonObject)["http_status"])
        assertEquals(JsonPrimitive("UNKNOWN"), policy["required_checks_state"])
        assertEquals(JsonPrimitive(false), policy["required_checks_complete"])
        assertEquals(JsonArray(listOf(JsonPrimitive("Required verification"))), policy["observed_required_checks"])
    }

    @Test fun policyRequiresTwoValidResponsesBeforeReportingPresentOrAbsentChecks() = runBlocking {
        val required = json("""{"type":"required_status_checks","parameters":{"required_status_checks":[{"context":"Required verification"}]}}""")
        for ((rules, expected) in listOf(
            JsonArray(listOf(required)) to "VERIFIED_PRESENT",
            JsonArray(emptyList()) to "VERIFIED_NONE",
            JsonArray(listOf(JsonPrimitive("unexpected"))) to "UNKNOWN"
        )) {
            val observed = GitHubInspection { path ->
                when {
                    path.endsWith("/protection") -> json("""{"required_status_checks":null}""")
                    path.contains("/rules/branches/") -> rules
                    else -> json("""{"name":"main","commit":{"sha":"${"a".repeat(40)}"}}""")
                }
            }.execute("branch_context", "/repos/owner/repo", json("""{"branch":"main"}"""), 1)
            assertEquals(JsonPrimitive(expected), (observed["policy"] as JsonObject)["required_checks_state"])
        }
    }

    @Test fun runtimeQualificationIdentifiesExcludedCachedReceiptDespiteMatchingSha() {
        val runtime = json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","application_id":"app","version_name":"1","version_code":1,"app_source_sha":"$head"}""")
        val cached = JsonObject(status() + mapOf("runtime_identity" to runtime, "evidence_origin" to JsonPrimitive("CACHED")))
        val binding = GitHubIntegrationAcceptance.binding(listOf(cached), runtime)
        assertEquals(JsonPrimitive(false), binding["verified"])
        assertEquals(JsonPrimitive("STATUS_RECEIPTS_EXCLUDED"), binding["reason_code"])
        assertTrue(binding.toString().contains("CURRENT_LIVE_READ_NOT_OBSERVED"))
        assertEquals(JsonPrimitive("NOT_TESTED"), binding["device_execution"])
    }

    @Test fun defaultBranchReviewRequiresBaselineAndDoesNotInventEmptyDiff() {
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, linkedMapOf("status" to status("main"), "prs" to noPulls())))
        assertEquals(JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
        assertEquals(JsonPrimitive(true), plan.checkpoint["user_input_required"])
        assertNull(plan.nextCall)
        assertFalse(plan.checkpoint.containsKey("base_sha"))
    }

    @Test fun missingBaselineStopsTheProviderAndReviewProbeAfterIdentityReads() = runBlocking {
        val book = GitHubEvidenceBook("task", "owner/repo", "main", tools.map { it.name }.toSet(), now = { 1000L })
        suspend fun observe(id: String, tool: String, source: JsonObject, arguments: JsonObject) {
            book.observe(ProviderEvent.ToolCall(id, tool, arguments), AgentToolResult(id, ToolResultContent.Json(source), false))
        }
        observe("status", "github_context", status("main")["result"] as JsonObject, json("""{"action":"status"}"""))
        observe("prs", "github_pr", noPulls()["result"] as JsonObject, json("""{"action":"list","state":"open","per_page":100}"""))
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("An unresolved baseline must not reach generation or its review probe")
        }
        for (remaining in listOf(62, 0)) {
            var published: JsonObject? = null
            val session = GitHubVerifiedSession(
                provider, book, task, { 8192 }, { error("No claim extraction for a missing baseline") }, {}, {},
                now = { 1000L }, remainingToolCalls = { remaining }, onPublication = { published = it }
            )
            val events = session.streamRound(tools, emptyList()).toList()
            assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("REVIEW_INPUT_REQUIRED", failure.errorCode)
            assertEquals("PARTIAL", failure.taskOutcome)
            assertEquals(JsonPrimitive("NOT_DISPATCHED"), failure.failureDetails?.get("dispatch_state"))
            assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
            assertEquals(JsonPrimitive("SELECT_REVIEW_BASELINE"), failure.failureDetails?.get("recovery_action"))
            assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("Baseline: <commit, tag or branch>"))
            assertEquals(JsonPrimitive(true), published?.get("user_input_required"))
            assertEquals(JsonPrimitive("SELECT_REVIEW_BASELINE"), published?.get("next_action"))
            assertEquals(JsonPrimitive("SELECT_REVIEW_BASELINE"), published?.get("recovery_action"))
        }
        assertEquals(2, book.snapshot().first.size)
    }

    @Test fun quotedBranchCommandsDoNotTriggerComparisonAcquisition() {
        assertFalse(GitHubReviewComparison.matches("Review this log: \"then deploy the branch\""))
        assertFalse(GitHubReviewComparison.matches("Explain this command:\n```text\nReview the selected branch against its base.\n```"))
        assertFalse(GitHubReviewComparison.matches("Review this excerpt:\n> Review the selected branch against its base."))
        assertTrue(GitHubReviewComparison.matches(task))
    }

    @Test fun quotedHistoricalBaselinesCannotSelectTheReviewComparison() {
        val records = linkedMapOf("status" to status("main"), "prs" to noPulls())
        val excerpts = listOf(
            "\"Baseline: $base\"",
            "```text\nBaseline: $base\n```",
            "> Baseline: `$base`",
            "`Baseline: $base`"
        )
        excerpts.forEach { excerpt ->
            val plan = requireNotNull(GitHubReviewComparison.plan("$task\nHistorical excerpt:\n$excerpt", tools, records))
            assertEquals(excerpt, JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertFalse(excerpt, plan.checkpoint.containsKey("base_sha"))
            assertNull(excerpt, plan.nextCall)
        }
    }

    @Test fun explicitInlineShaBaselineSurvivesQuotedHistoricalInstructions() {
        val historicalBase = "c".repeat(40)
        val plan = requireNotNull(
            GitHubReviewComparison.plan(
                "$task\nHistorical excerpt: \"Baseline: $historicalBase\"\nBaseline: `$base`",
                tools,
                linkedMapOf("status" to status("main"))
            )
        )
        assertEquals(JsonPrimitive("EXPLICIT_BASE_SHA"), plan.checkpoint["comparison_policy"])
        assertEquals(JsonPrimitive(base), requireNotNull(plan.nextCall).arguments["base_sha"])
        assertEquals(JsonPrimitive(head), requireNotNull(plan.nextCall).arguments["commit_sha"])
    }

    @Test fun matchingPrPinsBothRevisionsAndCompletedComparisonIsReused() {
        val prs = receipt("prs", "github_pr", json("""{"action":"list"}"""), json("""{"items":[{"number":2,"head":{"sha":"$head"},"base":{"sha":"$base"}}],"has_more":false}"""))
        val records = linkedMapOf("status" to status(), "prs" to prs)
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, records))
        val call = requireNotNull(plan.nextCall)
        assertEquals(JsonPrimitive(base), call.arguments["base_sha"])
        assertEquals(JsonPrimitive(head), call.arguments["commit_sha"])
        assertEquals(JsonPrimitive("OBSERVED_PR_BASE"), plan.checkpoint["comparison_policy"])
        records["changes"] = receipt("changes", "github_context", call.arguments, json("""{"base_sha":"$base","head_sha":"$head","files":[{"filename":"A.kt"}],"has_more":false}"""))
        val done = requireNotNull(GitHubReviewComparison.plan(task, tools, records))
        assertNull(done.nextCall)
        assertEquals(JsonPrimitive("READ_CHANGED_SOURCE"), done.checkpoint["state"])
        assertEquals(JsonPrimitive(false), done.checkpoint["source_review_verified"])
    }

    /** The runner may send a page through the other facade. A phone run read one page four times because it did not count. */
    @Test fun pendingPrPagesKeepTheIssuedToolAndAcceptEitherFacadeOfTheSameConnection() {
        for (operation in listOf("github_pr", "github_pr_inspect")) {
            val page = pendingReviewPage(operation)
            val sibling = if (operation == "github_pr") "github_pr_inspect" else "github_pr"
            val alternative = GitHubOperationTool.definition(sibling, "${sibling}__selected")
            val available = listOf(alternative, page.tool) + tools.filter { it.name != "github_pr" }.map { it.copy(name = "${it.name}__selected") }
            val capturedStatus = JsonObject(status() + ("tool" to JsonPrimitive("github_context__selected")))
            page.receipts["status"] = capturedStatus
            val firstReceipt = page.receipts.getValue("page-1")
            val otherConnection = requireNotNull(GitHubReviewComparison.plan(task, available, mapOf("status" to status())))
            assertNull("A status receipt cannot select another connection's PR tool", otherConnection.nextCall)
            val fresh = requireNotNull(GitHubReviewComparison.plan(task, available, mapOf("status" to capturedStatus)))
            assertEquals(alternative.name, requireNotNull(fresh.nextCall).name)

            val pending = requireNotNull(GitHubReviewComparison.plan(page.request, available, page.receipts))
            val next = requireNotNull(pending.nextCall)
            assertEquals(JsonPrimitive(page.pendingState), pending.checkpoint["state"])
            assertEquals(page.tool.name, next.name)
            assertEquals(page.arguments, next.arguments)

            // Another connection, other arguments or a failed read leave the page pending.
            for (foreign in listOf(
                receipt("foreign-page", "${sibling}__other", page.arguments, page.completedResult),
                receipt("foreign-page", alternative.name, JsonObject(page.arguments + ("page" to JsonPrimitive(3))), page.completedResult),
                JsonObject(receipt("foreign-page", alternative.name, page.arguments, page.completedResult) + ("success" to JsonPrimitive(false)))
            )) {
                page.receipts["foreign-page"] = foreign
                assertEquals(1, GitHubTestChecklist.pendingPages(page.receipts).size)
            }
            page.receipts.remove("foreign-page")

            for (name in listOf(alternative.name, page.tool.name)) {
                val receipts = page.receipts + ("read-page" to receipt("read-page", name, page.arguments, page.completedResult))
                assertTrue(GitHubTestChecklist.pendingPages(receipts).isEmpty())
                val consumed = requireNotNull(GitHubReviewComparison.plan(page.request, available, receipts))
                assertEquals(JsonPrimitive("BASE_SHA_REQUIRED"), consumed.checkpoint["state"])
                assertEquals(json("""{"action":"commit","ref":"main"}"""), requireNotNull(consumed.nextCall).arguments)
            }
            assertEquals(firstReceipt, page.receipts.getValue("page-1"))
        }
    }

    @Test fun pendingChangedFilePagesKeepIssuedConnectionAndPinnedRevisions() {
        val page = pendingReviewPage("github_context")
        val otherConnection = GitHubOperationTool.definition("github_context", "github_context__other")
        val available = listOf(otherConnection, page.tool)
        val pending = requireNotNull(GitHubReviewComparison.plan(page.request, available, page.receipts))
        val next = requireNotNull(pending.nextCall)
        assertEquals(JsonPrimitive(page.pendingState), pending.checkpoint["state"])
        assertEquals(page.tool.name, next.name)
        assertEquals(page.arguments, next.arguments)
        assertEquals(JsonPrimitive(base), next.arguments["base_sha"])
        assertEquals(JsonPrimitive(head), next.arguments["commit_sha"])

        page.receipts["other-page"] = receipt("other-page", otherConnection.name, page.arguments, page.completedResult)
        assertEquals(1, GitHubTestChecklist.pendingPages(page.receipts).size)
        val stillPending = requireNotNull(GitHubReviewComparison.plan(page.request, available, page.receipts))
        assertEquals(page.tool.name, requireNotNull(stillPending.nextCall).name)

        page.receipts["exact-page"] = receipt("exact-page", page.tool.name, page.arguments, page.completedResult)
        assertTrue(GitHubTestChecklist.pendingPages(page.receipts).isEmpty())
        val consumed = requireNotNull(GitHubReviewComparison.plan(page.request, available, page.receipts))
        assertEquals(JsonPrimitive("READ_CHANGED_SOURCE"), consumed.checkpoint["state"])
        assertNull(consumed.nextCall)
        assertEquals(JsonPrimitive(false), consumed.checkpoint["source_review_verified"])
    }

    @Test fun completedFourPageComparisonRemainsCompleteAfterRepeatedFirstPageAndRestart() {
        val records = comparisonPages()
        val before = requireNotNull(GitHubReviewComparison.plan("$task\nBaseline: $base", tools, records))
        records["repeated-first"] = records.getValue("page-1")
        val restored = requireNotNull(GitHubReviewComparison.plan("$task\nBaseline: $base", tools, records.toMap()))
        assertEquals(JsonPrimitive("READ_CHANGED_SOURCE"), before.checkpoint["state"])
        assertEquals(before.checkpoint["comparison_coverage"], restored.checkpoint["comparison_coverage"])
        assertNull(restored.nextCall)
        assertEquals(JsonPrimitive(false), restored.checkpoint["source_review_verified"])
    }

    @Test fun comparisonCoverageRejectsMissingPagesForeignAuthorityAndChangedRevisions() {
        val original = comparisonPages()
        for (replacement in listOf(
            null,
            JsonObject(original.getValue("page-2") + ("binding" to JsonPrimitive("another-account"))),
            JsonObject(original.getValue("page-2") + ("tool" to JsonPrimitive("github_context__other"))),
            JsonObject(original.getValue("page-2") + ("arguments" to JsonObject((original.getValue("page-2")["arguments"] as JsonObject) + ("commit_sha" to JsonPrimitive("c".repeat(40))))))
        )) {
            val records = original.toMutableMap().apply {
                remove("page-2")
                if (replacement != null) put("page-2", replacement)
            }
            val plan = requireNotNull(GitHubReviewComparison.plan("$task\nBaseline: $base", tools, records))
            assertEquals(JsonPrimitive("COMPARISON_PAGES_PENDING"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        }
    }

    @Test fun explicitLiveRefreshStartsANewComparisonGenerationWithoutDiscardingOldReceipts() {
        val records = comparisonPages()
        val original = requireNotNull(GitHubReviewComparison.plan("$task\nBaseline: $base", tools, records))
        val first = records.getValue("page-1")
        records["live-refresh"] = JsonObject(first + ("arguments" to JsonObject((first["arguments"] as JsonObject) + ("verify_live" to JsonPrimitive(true)))))
        val refresh = requireNotNull(GitHubReviewComparison.plan("$task\nBaseline: $base", tools, records))
        assertEquals(JsonPrimitive("COMPARISON_PAGES_PENDING"), refresh.checkpoint["state"])
        assertNotEquals(original.checkpoint["comparison_coverage"]?.jsonObject?.get("generation"), refresh.checkpoint["comparison_coverage"]?.jsonObject?.get("generation"))
        assertTrue(records.containsKey("page-4"))
    }

    private fun comparisonPages(): LinkedHashMap<String, JsonObject> {
        fun arguments(page: Int, explicitDefaults: Boolean) = buildJsonObject {
            put("action", "changes")
            put("base_sha", base)
            put("commit_sha", head)
            put("page", page)
            if (explicitDefaults) {
                put("include_patches", false)
                put("per_page", 100)
            }
        }
        return linkedMapOf("status" to status()).apply {
            for (page in 1..4) {
                val result = buildJsonObject {
                    put("base_sha", base)
                    put("head_sha", head)
                    put("files_total", 327)
                    put("files", JsonArray((1..if (page == 4) 27 else 100).map { index -> buildJsonObject { put("filename", "File${(page - 1) * 100 + index}.kt") } }))
                    put("page", page)
                    put("has_more", page < 4)
                    if (page < 4) {
                        put(
                            "continuation_call",
                            buildJsonObject {
                                put("tool", "github_context")
                                put("arguments", arguments(page + 1, true))
                            }
                        )
                    }
                }
                put("page-$page", receipt("page-$page", "github_context", arguments(page, false), result))
            }
        }
    }

    @Test fun pendingReviewPagesRejectUnavailableOrInvalidExactDefinitions() {
        for (operation in listOf("github_pr", "github_pr_inspect", "github_context")) {
            val page = pendingReviewPage(operation)
            val siblingOperation = when (operation) {
                "github_pr" -> "github_pr_inspect"
                "github_pr_inspect" -> "github_pr"
                else -> "github_context"
            }
            val sibling = GitHubOperationTool.definition(siblingOperation, "${siblingOperation}__other")
            val properties = page.tool.inputSchema.getValue("properties") as JsonObject
            val incompatible = page.tool.copy(
                inputSchema = JsonObject(page.tool.inputSchema + ("properties" to JsonObject(properties + ("page" to json("""{"type":"integer","maximum":1}""")))))
            )
            val variants = linkedMapOf(
                "missing" to listOf(sibling),
                "hidden" to listOf(sibling, page.tool.copy(modelVisible = false)),
                "incompatible" to listOf(sibling, incompatible),
                "other-connection" to listOf(sibling, page.tool.copy(name = "${operation}__different"))
            )
            assertTrue(ToolArgumentValidator.errors(page.arguments, sibling.inputSchema).isEmpty())
            assertFalse(ToolArgumentValidator.errors(page.arguments, incompatible.inputSchema).isEmpty())
            for ((reason, available) in variants) {
                val pending = requireNotNull(GitHubReviewComparison.plan(page.request, available, page.receipts))
                assertEquals("$operation: $reason", JsonPrimitive(page.pendingState), pending.checkpoint["state"])
                assertNull("$operation: $reason", pending.nextCall)
                assertEquals(page.arguments, GitHubTestChecklist.pendingPages(page.receipts).single()["arguments"])
            }
        }
    }

    @Test fun verifiedSessionRequestsExactComparisonBeforeModelAndResumesAfterReceipt() = runBlocking {
        var modelRounds = 0
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                modelRounds++
                emit(ProviderEvent.Failed("Source inspection remains pending", errorCode = "FIXTURE_MODEL_STOP"))
            }
        }
        val book = GitHubEvidenceBook("task", "owner/repo", "work", tools.map { it.name }.toSet())
        suspend fun observe(id: String, tool: String, arguments: JsonObject, source: JsonObject) = book.observe(ProviderEvent.ToolCall(id, tool, arguments), AgentToolResult(id, ToolResultContent.Json(source), false))
        observe("status", "github_context", json("""{"action":"status"}"""), status()["result"] as JsonObject)
        observe("prs", "github_pr", json("""{"action":"list"}"""), json("""{"items":[{"head":{"sha":"$head"},"base":{"sha":"$base"}}],"has_more":false}"""))
        val session = GitHubVerifiedSession(delegate, book, task, { 8192 }, { error("No answer extraction expected") }, {}, {}, remainingToolCalls = { 21 })
        val before = session.streamRound(tools, emptyList()).toList()
        val compare = before.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(JsonPrimitive("changes"), compare.arguments["action"])
        assertEquals(JsonPrimitive(base), compare.arguments["base_sha"])
        assertEquals(JsonPrimitive(head), compare.arguments["commit_sha"])
        assertEquals(0, modelRounds)
        observe(compare.callId, compare.name, compare.arguments, json("""{"base_sha":"$base","head_sha":"$head","files":[],"has_more":false}"""))
        val after = session.streamRound(tools, emptyList()).toList()
        assertEquals(1, modelRounds)
        assertTrue(after.none { it is ProviderEvent.ToolCall })
        assertEquals("FIXTURE_MODEL_STOP", after.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun branchReviewCannotPassFromStatusFactsOrComparisonWithoutSource() {
        val request = "$task Baseline: $base"
        val claims = listOf(
            json("""{"status":"VERIFIED","kind":"fact","receipt_id":"source"}"""),
            json("""{"status":"INFERRED","kind":"recommendation","receipt_id":"source"}""")
        )
        val records = linkedMapOf("status" to status())
        fun complete() = GitHubRequestCompletion.evaluate(request, claims, json("{}"), records)["completion_verified"] == JsonPrimitive(true)
        assertFalse(complete())
        records["changes"] = receipt("changes", "github_context", json("""{"action":"changes","base_sha":"$base","commit_sha":"$head"}"""), json("""{"base_sha":"$base","head_sha":"$head","files_total":1,"files":[{"filename":"A.kt"}],"has_more":false}"""))
        assertFalse(complete())
        records["source"] = receipt("source", "github_read", json("""{"commit_sha":"$head","ranges":[{"path":"A.kt","start_line":1,"end_line":10}]}"""), json("""{"commit_sha":"$head","files":[{"path":"A.kt","content":"fun changed() = true"}]}"""))
        assertFalse("A legacy content fragment without native range identity cannot verify a source review", complete())
        val sourceItem = json("""{"path":"A.kt","commit_sha":"$head","sha":"${"c".repeat(40)}","expected_blob_sha":"${"c".repeat(40)}","content":"fun changed() = true","start_line":1,"end_line":1,"total_lines":1,"range_complete":true}""")
        fun source(item: JsonObject, observedHead: String = head) = JsonObject(
            receipt(
                "source",
                "github_read",
                json("""{"commit_sha":"$head","ranges":[{"path":"A.kt","start_line":1,"end_line":1}]}"""),
                buildJsonObject {
                    put("commit_sha", head)
                    put("items", JsonArray(listOf(item)))
                }
            ) + ("source_head_sha" to JsonPrimitive(observedHead))
        )
        val valid = source(sourceItem)
        records["source"] = valid
        assertTrue(complete())
        for ((field, value) in listOf(
            "path" to JsonPrimitive("Unrelated.kt"),
            "commit_sha" to JsonPrimitive(base),
            "expected_blob_sha" to JsonPrimitive("d".repeat(40)),
            "range_complete" to JsonPrimitive(false),
            "content" to JsonPrimitive("")
        )) {
            records["source"] = source(JsonObject(sourceItem + (field to value)))
            assertFalse("Changed-source acceptance must retain $field", complete())
        }
        records["source"] = source(sourceItem, observedHead = base)
        assertFalse("The source receipt must bind the observed revision", complete())
        records["source"] = valid
        assertTrue(complete())
    }

    @Test fun proposalPreparationIsNeitherRemoteMutationNorCommitAcceptance() {
        val proposal = JsonObject(receipt("proposal", "github_commit", json("""{"stage_id":"stage","branch":"work","message":"fix","expected_head_sha":"$head"}"""), json("""{"status":"PROPOSAL_PREPARED","committed":false,"stage_id":"stage"}""")) + mapOf("dispatched" to JsonPrimitive(false), "execution" to json("""{"read_requests":0,"mutation_requests":0,"accepted_mutations":0,"phase":"LOCAL_OR_REPLAYED"}""")))
        val outcome = GitHubOperationOutcome.snapshot(proposal)
        assertEquals(JsonPrimitive(true), outcome["proposal_prepared"])
        assertEquals(JsonPrimitive(false), outcome["remote_dispatched"])
        assertEquals(JsonPrimitive(false), outcome["remote_outcome_verified"])
        assertEquals(GitHubExecutionLedger.ReceiptState.PROPOSAL_PREPARED, GitHubExecutionLedger.receiptState(proposal))
        assertEquals(GitHubExecutionLedger.ObservationKind.PROPOSAL_PREPARED, GitHubExecutionLedger.observationKind(proposal))
        val rows = GitHubTestChecklist.rows(mapOf("proposal" to proposal), tools, "Test all GitHub tools")
        val commit = rows.filterIsInstance<JsonObject>().first { it["id"] == JsonPrimitive("github_commit:") }
        assertNotEquals(JsonPrimitive("PASS"), commit["acceptance_state"])
    }

    @Test fun receiptHashesIdentifyOriginalAndProjectionSeparately() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("task", "owner/repo", "main", setOf("github_context"), save = { id, value -> saved[id] = value })
        val source = json("""{"commit_sha":"$head","metadata":"original"}""")
        val view = json("""{"semantic_summary":{"commit_sha":"$head"}}""")
        val call = ProviderEvent.ToolCall("hash", "github_context", json("""{"action":"status"}"""), "original-fingerprint")
        book.observe(call, AgentToolResult("hash", ToolResultContent.Json(view), false, retainedContent = ToolResultContent.Json(source)))
        val receipt = book.snapshot().first.values.single()
        assertEquals(JsonPrimitive("original-fingerprint"), receipt["original_invocation_fingerprint"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(source.toString())), receipt["source_result_sha256"])
        assertNotEquals(receipt["source_result_sha256"], receipt["projection_sha256"])
        assertEquals(JsonPrimitive("IMMUTABLE_SOURCE_RESULT"), receipt["hash_scope"])
        assertNotNull(saved.values.singleOrNull { it["call_id"] == JsonPrimitive("hash") })
    }
}
