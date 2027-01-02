package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubStatusCorrectnessTest {
    private val head = "a".repeat(40)
    private val other = "b".repeat(40)
    private val now = 1_000_000L
    private val health = GitHubQuickWorkflow.defaults.single { it.id == "status" }.prompt
    private val tools: List<AgentToolDefinition> = listOf("github_context", "github_pr", "github_ci").map { GitHubOperationTool.definition(it) }

    @Test fun aSatisfiedRetainedStatusSubsetCanFinishWithOtherObservationsUnavailable() {
        val onlyStatus = mapOf("status" to base().getValue("status"))
        val criteria = GitHubStatusRequest.requirements("status")
        val report = requireNotNull(GitHubEvidencePolicy.status(onlyStatus, now, 0, acceptedCriteria = listOf(criteria[0], criteria[3]))).second
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertEquals(JsonArray(emptyList()), report["remaining_requirements"])
        assertNull(GitHubStatusRequest.nextCall(tools, onlyStatus, now, 0, acceptedCriteria = listOf(criteria[0], criteria[3])))
        val fullReport = requireNotNull(GitHubEvidencePolicy.status(onlyStatus, now, 0)).second
        assertEquals(JsonPrimitive(false), fullReport["completion_verified"])
    }

    @Test fun sameRepositoryAndCommitFromAnotherConnectionCannotCompleteSelectedStatus() {
        val rows = base()
        rows["checks"] = receipt("github_context__foreign", args("checks"), checks(1, 1, 1))
        val report = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0)).second
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(0), report.getValue("check_inventory").jsonObject["observed_checks"])
        val next = requireNotNull(GitHubStatusRequest.nextCall(tools, rows, now, 0))
        assertEquals("github_context", next.name)
        assertEquals(JsonPrimitive("checks"), next.arguments["action"])
    }

    @Test fun truncatedRefreshCannotBorrowTheEarlierCompleteTraversal() {
        val arguments = JsonObject(args("checks") + mapOf("commit_sha" to JsonPrimitive(head), "page" to JsonPrimitive(1)))
        val original = receipt("github_context", arguments, checks(1, 1, 1))
        val clipped = receipt("github_context", arguments, buildJsonObject { put("observationTruncated", true) })
        val success = mapOf("page" to original)
        assertTrue(GitHubStatusEvidence.checks(success, head, now, 0).complete)
        assertFalse(GitHubStatusEvidence.checks(success + ("refresh" to clipped), head, now, 0).complete)
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(base() + success + ("refresh" to clipped), now, 0))
        assertFalse(text.contains("PASSED"))
        assertEquals(JsonPrimitive(false), report.getValue("check_inventory").jsonObject["complete"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        val otherHead = JsonObject(clipped + ("arguments" to JsonObject(arguments + ("commit_sha" to JsonPrimitive(other)))))
        assertTrue(GitHubStatusEvidence.checks(success + ("other" to otherHead), head, now, 0).complete)
    }

    @Test fun aCheckRunFromAnotherCommitCannotCountAsSuccessOnTheSelectedHead() {
        val mismatched = JsonObject(checks(1, 1, 1, sha = other) + ("commit_sha" to JsonPrimitive(head)))
        val row = receipt("github_context", args("checks"), mismatched)
        val snapshot = GitHubStatusEvidence.checks(mapOf("checks" to row), head, now, 0)
        assertFalse(snapshot.complete)
        assertEquals(0, snapshot.observedChecks)
        assertTrue(snapshot.outcomes.isEmpty())
    }

    @Test fun aClippedMiddlePageReacquiresItsSuffixOnceAtTheSelectedSha() {
        fun page(number: Int, count: Int): JsonObject {
            val arguments = JsonObject(args("checks") + ("page" to JsonPrimitive(number)))
            return receipt("github_context", arguments, checks(number, count, 201))
        }
        val saved = base().toMutableMap()
        saved["first"] = page(1, 100)
        saved["middle"] = page(2, 100)
        saved["last"] = page(3, 1)
        assertTrue(GitHubStatusEvidence.checks(saved, head, now, 0).complete)
        val middle = saved.getValue("middle")
        saved["refresh"] = JsonObject(middle + ("result" to buildJsonObject { put("observationTruncated", true) }))
        assertEquals(2, GitHubStatusEvidence.checks(saved, head, now, 0).nextPage)
        assertEquals(JsonPrimitive(2), GitHubStatusRequest.nextCall(tools, saved, now, 0)?.arguments?.get("page"))
        val clippedAgain = saved + ("second-refresh" to saved.getValue("refresh"))
        assertNull(GitHubStatusRequest.nextCall(tools, clippedAgain, now, 0))
        saved["replacement"] = page(2, 100)
        assertFalse(GitHubStatusEvidence.checks(saved, head, now, 0).complete)
        assertEquals(JsonPrimitive(3), GitHubStatusRequest.nextCall(tools, saved, now, 0)?.arguments?.get("page"))
        saved["new-last"] = page(3, 1)
        assertTrue(GitHubStatusEvidence.checks(saved, head, now, 0).complete)
    }

    @Test fun validIndependentStatusObservationsSurviveWithoutAHeadlineOrModelDraft() {
        val records = base().filterKeys { it == "prs" }
        val report = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second
        val coverage = report.getValue("status_coverage").jsonArray.map { it.jsonObject }
        val pulls = coverage.single { it["item"] == JsonPrimitive("Open pull requests (draft/ready)") }
        assertEquals(JsonPrimitive(true), pulls["observed"])
        assertEquals(JsonArray(listOf(JsonPrimitive("prs"))), pulls["receipt_ids"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
        assertEquals(JsonPrimitive(0), report["displayed_status_claims"])
        assertEquals(JsonPrimitive(0), report["verified_claim_count"])
        assertEquals(JsonPrimitive(false), report["claims_verified"])
        assertNull(GitHubEvidencePolicy.status(records, now + GitHubEvidencePolicy.MAX_AGE_MS + 1, 0, health))
        assertNull(GitHubEvidencePolicy.status(emptyMap(), now, 0, health))
    }

    @Test fun sixteenVerifiedPullFactsCannotCompleteEightUnwitnessedRequirements() {
        val records = base(listOf(pull(91), pull(92))).filterKeys { it == "prs" }
        val accepted = (1..8).map { "Inspect changed implementation and test source for accepted criterion $it" }
        val (_, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, "status", accepted))
        assertEquals(JsonPrimitive(16), report["displayed_status_claims"])
        assertEquals(JsonPrimitive(16), report["verified_claim_count"])
        val remaining = report.getValue("remaining_requirements").jsonArray
        assertEquals(8, remaining.size)
        assertTrue(remaining.all { row -> row.jsonObject.getValue("receipt_ids").jsonArray.isEmpty() })
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        val checkpoint = GitHubStatusRequest.checkpoint(tools, records, now, 0, "status", null, report, buildJsonObject { put("remaining_calls", 0) })
        assertEquals(8, checkpoint.getValue("remaining_requirement_ids").jsonArray.size)
        assertEquals(JsonPrimitive(false), checkpoint["plan_complete"])
    }

    @Test fun denseCheckPagesRetainExactRowIdentitiesAndAttemptNumbers() {
        val source = checks(1, 100, 100)
        val details = source.getValue("check_details").jsonObject
        val rows = details.getValue("check_runs").jsonArray.map { row ->
            JsonObject(row.jsonObject + mapOf("name" to JsonPrimitive("long check name ".repeat(36)), "run_attempt" to JsonPrimitive(2)))
        }
        val full = JsonObject(source + ("check_details" to JsonObject(details + ("check_runs" to JsonArray(rows)))))
        val projected = GitHubEvidenceProjection.receipt(receipt("github_context", args("checks"), full))
        val inventory = GitHubStatusEvidence.checks(mapOf("page" to projected), head, now, 0)
        assertTrue(inventory.complete)
        assertEquals(100, inventory.observedChecks)
        val kept = requireNotNull(GitHubStatusEvidence.data(projected))["check_details"]!!.jsonObject.getValue("check_runs").jsonArray
        assertEquals(JsonPrimitive(2), kept.last().jsonObject["run_attempt"])
    }

    @Test fun reserveTheLastAffordableCheckPagesOnlyForAnAcceptedRequirement() {
        val status = base().getValue("status")
        val records = mapOf("status" to status, "first" to receipt("github_context", args("checks"), checks(1, 100, 1001)))
        val criterion = GitHubStatusRequest.requirements("status")[2]
        val budgeted = GitHubStatusRequest.nextCall(tools, records, now, 0, remainingCalls = 10, acceptedCriteria = listOf(criterion))
        assertEquals(JsonPrimitive(2), budgeted?.arguments?.get("page"))
        assertEquals(JsonPrimitive(head), budgeted?.arguments?.get("commit_sha"))
        val shadow = mutableListOf<ProviderEvent.ToolCall>()
        val selected = GitHubStatusRequest.nextCall(tools, records, now, 0, remainingCalls = 10, acceptedCriteria = listOf(criterion), protectLastPages = false, observeCandidate = shadow::add)
        assertEquals(budgeted?.arguments, selected?.arguments)
        assertEquals(budgeted?.arguments, shadow.single().arguments)
        val unreserved = GitHubStatusRequest.nextCall(tools, records, now, 0, remainingCalls = 9)
        assertEquals(JsonPrimitive("list"), unreserved?.arguments?.get("action"))
        assertEquals(null, GitHubStatusRequest.nextCall(tools, records, now, 0, remainingCalls = 10, acceptedCriteria = listOf("another criterion")))
    }

    @Test fun oversizedProducerMetadataRetainsEveryCheckAcrossElevenPages() {
        val pages = linkedMapOf<String, JsonObject>()
        for (number in 1..11) {
            val source = checks(number, if (number == 11) 1 else 100, 1001)
            val details = source.getValue("check_details").jsonObject
            val rows = details.getValue("check_runs").jsonArray.map { raw ->
                JsonObject(
                    raw.jsonObject + (
                        "app" to buildJsonObject {
                            put("id", 42)
                            put("slug", "github-actions")
                            put("description", "large metadata ".repeat(160))
                        }
                        )
                )
            }
            val full = JsonObject(source + ("check_details" to JsonObject(details + ("check_runs" to JsonArray(rows)))))
            val compact = GitHubEvidenceProjection.retainedCheckPage(full)
            if (number < 11) assertEquals(JsonPrimitive("EXACT_INVENTORY_FIELDS"), compact["check_row_projection"])
            pages["page-$number"] = receipt("github_context", JsonObject(args("checks") + ("page" to JsonPrimitive(number))), compact)
            val observed = GitHubStatusEvidence.checks(pages, head, now, 0)
            assertEquals(minOf(1001, number * 100), observed.observedChecks)
            assertEquals(number == 11, observed.complete)
        }
    }

    @Test fun compactCatalogStatusReadsReachRetainedAcceptanceWithExactToolNames() = runBlocking {
        val suffix = "__selected_connection"
        val nativeCalls = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github$suffix", "Authorized fixture backend", buildJsonObject {}, modelVisible = false)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                nativeCalls += arguments
                val (family, action) = when (arguments["action"]) {
                    JsonPrimitive("repo_status") -> "github_context" to "status"
                    JsonPrimitive("get_commit_status_summary") -> "github_context" to "checks"
                    JsonPrimitive("list_commits") -> "github_context" to "commits"
                    JsonPrimitive("branch_context") -> "github_context" to "branch"
                    JsonPrimitive("list_pull_requests") -> "github_pr" to "list"
                    JsonPrimitive("pr_context") -> "github_pr" to "context"
                    JsonPrimitive("list_workflow_runs") -> "github_ci" to "runs"
                    else -> error("Unexpected native read: $arguments")
                }
                return AgentToolResult(callId, ToolResultContent.Json(healthSource(family, JsonObject(arguments + ("action" to JsonPrimitive(action))))), false)
            }
        }
        val facades = listOf("github_context_inspect", "github_pr_inspect", "github_context", "github_pr", "github_ci").map { name ->
            GitHubOperationTool(requireNotNull(GitHubOperationTool.operationName(name)), backend, "compact-status", name + suffix)
        }
        val definitions = facades.map { it.definition }
        val catalog = requireNotNull(ProgressiveToolCatalog.create(definitions, health, githubMode = true))
        val selected = catalog.selected(definitions + catalog.definition).filter { GitHubOperationTool.operationName(it.name) != null }
        assertEquals(setOf("github_context_inspect$suffix", "github_pr_inspect$suffix", "github_ci$suffix"), selected.map { it.name }.toSet())
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook(
            "compact-status",
            "owner/repo",
            "main",
            definitions.map { it.name }.toSet(),
            now = { now },
            save = { id, row -> saved[id] = row },
            runtimeIdentity = { buildJsonObject {} }
        )
        for (index in 0 until 12) {
            val (records, epoch) = book.snapshot()
            val next = GitHubStatusRequest.nextCall(selected, records, now, epoch, health, "owner/repo")
            if (index == 0) assertNotNull("The actual compact catalog must issue its initial status read", next)
            if (next == null) break
            val tool = facades.single { it.definition.name == next.name }
            assertEquals(emptyList<String>(), ToolArgumentValidator.errors(next.arguments, tool.definition.inputSchema))
            val result = tool.execute(next.callId, next.arguments)
            assertFalse(result.isError)
            book.observe(next, result)
        }
        val (records, epoch) = book.snapshot()
        assertEquals(9, nativeCalls.size)
        assertEquals(9, records.size)
        assertEquals(null, GitHubStatusRequest.nextCall(selected, records, now, epoch, health, "owner/repo"))
        assertTrue(records.values.all { it["tool"] in selected.map { tool -> JsonPrimitive(tool.name) } })
        assertTrue(records.values.any { it["tool"] == JsonPrimitive("github_context_inspect$suffix") })
        assertTrue(records.values.any { it["tool"] == JsonPrimitive("github_pr_inspect$suffix") })
        val original = records.toString()
        val report = requireNotNull(GitHubEvidencePolicy.status(records, now, epoch, health, acceptedRepository = "owner/repo")).second
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertEquals(7, report.getValue("requirements").jsonArray.size)
        assertEquals(JsonPrimitive(150), report.getValue("check_inventory").jsonObject["observed_checks"])
        for ((id, row) in records) {
            assertEquals(saved.getValue(id)["tool"], row["tool"])
            assertEquals(saved.getValue(id)["result_sha256"], row["result_sha256"])
            assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(saved.getValue(id).getValue("result").toString())), row["result_sha256"])
        }
        for (invalid in listOf(
            "observed_at_ms" to JsonPrimitive(now - GitHubEvidencePolicy.MAX_AGE_MS - 1),
            "trusted" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false),
            "repository_role" to JsonPrimitive("READ_SOURCE"),
            "repository" to JsonPrimitive("other/repo")
        )) {
            val excluded = records.mapValues { (_, row) -> JsonObject(row + invalid) }
            assertTrue(GitHubEvidencePolicy.status(excluded, now, epoch, health, acceptedRepository = "owner/repo")?.second?.get("completion_verified") != JsonPrimitive(true))
        }
        assertEquals(original, records.toString())
    }

    @Test fun compactStatusAliasesConsumeOnlyAttemptsFromTheirExactConnection() = runBlocking {
        val selected = GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__selected")
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "Rejected read fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("Access unavailable"), true, errorCode = "HTTP_403", dispatched = true)
        }
        suspend fun observed(name: String): Map<String, JsonObject> {
            val facade = GitHubOperationTool("github_context", backend, "status-attempt", name)
            val book = GitHubEvidenceBook("status-attempt", "owner/repo", "main", setOf(name), now = { now }, runtimeIdentity = { buildJsonObject {} })
            val call = ProviderEvent.ToolCall("observed-$name", name, args("status"))
            book.observe(call, facade.execute(call.callId, call.arguments))
            return book.snapshot().first
        }
        val same = observed("github_context__selected")
        assertEquals(null, GitHubStatusRequest.nextCall(listOf(selected), same, now, 0, acceptedRepository = "owner/repo"))
        val foreign = observed("github_context__other")
        val next = GitHubStatusRequest.nextCall(listOf(selected), foreign, now, 0, acceptedRepository = "owner/repo")
        assertNotNull("Another connection's failed read cannot suppress the selected alias", next)
        assertEquals(selected.name, next!!.name)
        assertEquals(JsonPrimitive("status"), next.arguments["action"])
        val foreignHead = scoped(receipt("github_context_inspect__other", args("status"), base().getValue("status").getValue("result").jsonObject))
        assertEquals(JsonPrimitive("status"), requireNotNull(GitHubStatusRequest.nextCall(listOf(selected), mapOf("foreign" to foreignHead), now, 0, acceptedRepository = "owner/repo")).arguments["action"])
    }

    @Test fun factLimitCannotHideScopeAfterALargeCheckCollection() {
        val source = checks(1, 100, 132)
        val facts = GitHubEvidencePolicy.facts(source)
        assertTrue(facts.size <= 256)
        assertEquals(JsonPrimitive(head), facts["/commit_sha"])
        assertEquals(JsonPrimitive(132), facts["/checks"])
        assertEquals(JsonPrimitive(true), facts["/has_more"])
        assertEquals(JsonPrimitive(2), facts["/continuation/page"])
    }

    @Test fun statusPreservesAcceptedRequirementIdsAndImmutableSourceProvenance() {
        val receipts = base() + ("checks" to receipt("github_context", args("checks"), checks(1, 3, 3)))
        val original = receipts.toString()
        val accepted = GitHubRequestCompletion.requirements("status")
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(receipts, now, 0, "status", accepted))
        assertFalse(text.contains("## Answer coverage"))
        assertFalse(text.contains("## Remaining work"))
        val requirements = report.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(accepted, requirements.map { it.getValue("requirement").jsonPrimitive.content })
        assertEquals(accepted.map(GitHubRequestCompletion::id), requirements.map { it.getValue("id").jsonPrimitive.content })
        assertEquals(4, requirements.size)
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        for (requirement in requirements) {
            assertTrue(requirement.getValue("receipt_ids").jsonArray.isNotEmpty())
            for (source in requirement.getValue("source_receipts").jsonArray.map { it.jsonObject }) {
                val id = source.getValue("receipt_id").jsonPrimitive.content
                assertEquals(receipts.getValue(id)["result_sha256"], source["source_result_sha256"])
                assertEquals(JsonPrimitive(now), source["observed_at_ms"])
            }
        }
        assertEquals(original, receipts.toString())
        val retained = accepted + "Inspect an additional separately accepted requirement"
        val (partialText, unresolved) = requireNotNull(GitHubEvidencePolicy.status(receipts, now, 0, "status", retained))
        assertTrue(partialText.contains("4 of 5 requested answer items verified."))
        assertTrue(partialText.contains(retained.last()))
        val contract = unresolved.getValue("acceptance_contract").jsonObject.getValue("criteria").jsonArray
        assertEquals(retained, contract.map { it.jsonObject.getValue("text").jsonPrimitive.content })
        assertEquals(retained.last(), unresolved.getValue("requirements").jsonArray.last().jsonObject.getValue("requirement").jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), unresolved["completion_verified"])
    }

    @Test fun aHundredOfOneHundredThirtyTwoChecksStayPartialUntilThePinnedSecondPage() {
        val first = base() + ("checks1" to receipt("github_context", args("checks"), checks(1, 100, 132)))
        val initial = requireNotNull(GitHubEvidencePolicy.status(first, now, 0))
        assertEquals(JsonPrimitive(false), initial.second["completion_verified"])
        assertEquals(JsonPrimitive(100), initial.second.getValue("check_inventory").jsonObject["observed_checks"])
        assertTrue(initial.first.contains("100 of 132 check runs"))
        val next = requireNotNull(GitHubStatusRequest.nextCall(tools, first, now, 0))
        assertEquals(JsonPrimitive("checks"), next.arguments["action"])
        assertEquals(JsonPrimitive(head), next.arguments["commit_sha"])
        assertEquals(JsonPrimitive(2), next.arguments["page"])
        assertEquals(JsonPrimitive("compact"), next.arguments["response_detail"])
        val both = first + ("checks2" to receipt("github_context", next.arguments, checks(2, 32, 132)))
        val completed = requireNotNull(GitHubEvidencePolicy.status(both, now, 0))
        assertEquals(JsonPrimitive(true), completed.second["completion_verified"])
        assertEquals(JsonPrimitive(132), completed.second.getValue("check_inventory").jsonObject["observed_checks"])
        assertTrue(completed.first.contains("132 success"))
        assertEquals(null, GitHubStatusRequest.nextCall(tools, both, now, 0))
    }

    @Test fun overlappingCommitChecksRestartOnceOnTheSameHeadAndNeedFreshTrailingPages() {
        val first = receipt("github_context", args("checks"), checks(1, 100, 101))
        val pageTwo = JsonObject(args("checks") + ("page" to JsonPrimitive(2)))
        val changed = JsonObject(
            checks(2, 2, 101, firstId = 100) + (
                "pagination_progress" to buildJsonObject {
                    put("remote_page", 2)
                    put("duplicate_records_on_page", 1)
                    put("unique_records_observed", 101)
                    put("reported_total", 101)
                    put("contiguous_from_first_page", true)
                    put("upstream_changed_during_traversal", true)
                }
                )
        )
        val failure = JsonObject(receipt("github_context", pageTwo, changed) + mapOf("error_code" to JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE"), "success" to JsonPrimitive(false)))
        val original = base() + ("first" to first)
        val drift = original + ("drift" to failure)
        val refresh = requireNotNull(GitHubStatusRequest.nextCall(tools, drift, now, 0))
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        assertEquals(JsonPrimitive(head), refresh.arguments["commit_sha"])
        assertEquals(JsonPrimitive(1), refresh.arguments["page"])
        for (invalid in listOf(
            JsonObject(failure + ("trusted" to JsonPrimitive(false))),
            JsonObject(failure + ("epoch" to JsonPrimitive(1))),
            JsonObject(failure + ("result" to JsonObject(changed + ("commit_sha" to JsonPrimitive(other))))),
            JsonObject(failure + ("tool" to JsonPrimitive("github_context__different")))
        )) {
            assertFalse(GitHubStatusRequest.nextCall(tools, original + ("other" to invalid), now, 0)?.arguments?.get("verify_live") == JsonPrimitive(true))
        }
        val reset = drift + ("reset" to receipt("github_context", refresh.arguments, checks(1, 100, 101)))
        assertFalse(GitHubStatusEvidence.checks(reset, head, now, 0).complete)
        val next = requireNotNull(GitHubStatusRequest.nextCall(tools, reset, now, 0))
        assertEquals(JsonPrimitive(2), next.arguments["page"])
        assertFalse(GitHubStatusRequest.nextCall(tools, reset + ("again" to failure), now, 0)?.arguments?.get("verify_live") == JsonPrimitive(true))
        assertTrue(GitHubStatusEvidence.checks(reset + ("clean" to receipt("github_context", next.arguments, checks(2, 1, 101))), head, now, 0).complete)
    }

    @Test fun repeatedWrongRevisionStaleAndMissingPagesCannotCompleteCheckCoverage() {
        val first = base() + ("checks1" to receipt("github_context", args("checks"), checks(1, 100, 132)))
        val secondArgs = JsonObject(args("checks") + ("page" to JsonPrimitive(2)))
        val good = receipt("github_context", secondArgs, checks(2, 32, 132))
        val variants = listOf(
            JsonObject(good + ("result" to checks(2, 32, 132, sha = other))),
            JsonObject(good + ("observed_at_ms" to JsonPrimitive(now - GitHubEvidencePolicy.MAX_AGE_MS - 1))),
            JsonObject(good + ("trusted" to JsonPrimitive(false))),
            JsonObject(good + ("verification_eligible" to JsonPrimitive(false))),
            receipt("github_context", secondArgs, checks(2, 32, 132, firstId = 1)),
            receipt("github_context", secondArgs, checks(2, 32, 133))
        )
        for (invalid in variants) {
            assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(first + ("checks2" to invalid), now, 0)).second["completion_verified"])
        }
        assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(base() + ("checks2" to good), now, 0)).second["completion_verified"])
        val refreshed = first + ("checks2" to good) + ("refresh" to receipt("github_context", args("checks"), checks(1, 100, 132)))
        assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(refreshed, now, 0)).second["completion_verified"])
        assertEquals(JsonPrimitive(2), requireNotNull(GitHubStatusRequest.nextCall(tools, refreshed, now, 0)).arguments["page"])
    }

    @Test fun healthPresetKeepsAllRequestedObligationsAndBoundsItsReadOnlyPlan() {
        val records = (base() + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))).toMutableMap()
        assertTrue(GitHubStatusRequest.health(health))
        assertEquals(7, GitHubRequestCompletion.requirements(health).size)
        val incomplete = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second
        assertEquals(JsonPrimitive(false), incomplete["completion_verified"])
        val savedCriteria = GitHubRequestCompletion.requirements("status")
        val resumed = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health, savedCriteria)).second
        assertEquals(savedCriteria, resumed.getValue("requirements").jsonArray.map { it.jsonObject.getValue("requirement").jsonPrimitive.content })
        assertEquals(JsonPrimitive(false), resumed["completion_verified"])
        val branch = requireNotNull(GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        assertEquals(JsonPrimitive("branch"), branch.arguments["action"])
        assertEquals(JsonPrimitive("main"), branch.arguments["branch"])
        records["policy"] = receipt("github_context", branch.arguments, policy())
        val failures = requireNotNull(GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        assertEquals("github_ci", failures.name)
        assertEquals(JsonPrimitive("failure"), failures.arguments["status"])
        assertEquals(JsonPrimitive("main"), failures.arguments["branch"])
        assertFalse("commit_sha" in failures.arguments)
        records["failures"] = receipt(
            "github_ci",
            failures.arguments,
            buildJsonObject {
                put("workflow_runs", JsonArray(emptyList()))
                put("returned", 0)
                put("has_more", false)
            }
        )
        val complete = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second
        assertEquals(JsonPrimitive(true), complete["completion_verified"])
        val unknown = JsonObject(
            policy() + (
                "policy" to buildJsonObject {
                    put("required_checks_state", "UNKNOWN")
                    put("required_checks_complete", false)
                }
                )
        )
        records["policy"] = receipt("github_context", branch.arguments, unknown)
        assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second["completion_verified"])
        assertEquals(32, GitHubExecutionLimits.toolCalls("status", 100, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID)))
        assertEquals(8, GitHubExecutionLimits.toolCalls("$health Budget: 8 tool calls.", 100, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID)))
        assertEquals(4, GitHubExecutionLimits.toolCalls("$health Budget: 4 tool calls.", 100, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID)))
    }

    @Test fun observedRulesSurviveHiddenClassicProtectionWithoutClosingThePolicyGap() {
        val partialPolicy = JsonObject(
            policy() + buildJsonObject {
                put(
                    "protection",
                    buildJsonObject {
                        put("available", false)
                        put("http_status", 404)
                    }
                )
                put(
                    "rules",
                    buildJsonObject {
                        put("available", true)
                        put(
                            "data",
                            kotlinx.serialization.json.Json.parseToJsonElement(
                                """
                                [
                                  {
                                    "type": "required_status_checks",
                                    "parameters": {
                                      "required_status_checks": [{"context": "Required verification"}]
                                    }
                                  }
                                ]
                                """.trimIndent()
                            )
                        )
                    }
                )
                put(
                    "policy",
                    buildJsonObject {
                        put("required_checks_state", "UNKNOWN")
                        put("required_checks_complete", false)
                        put("observed_required_checks", JsonArray(listOf(JsonPrimitive("Required verification"))))
                    }
                )
            }
        )
        val records = base() + mapOf(
            "checks" to receipt("github_context", args("checks"), checks(1, 0, 0)),
            "policy" to receipt(
                "github_context",
                buildJsonObject {
                    put("action", "branch")
                    put("branch", "main")
                },
                partialPolicy
            ),
            "failures" to receipt(
                "github_ci",
                buildJsonObject {
                    put("action", "runs")
                    put("branch", "main")
                    put("status", "failure")
                },
                buildJsonObject {
                    put("workflow_runs", JsonArray(emptyList()))
                    put("has_more", false)
                }
            )
        )
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertTrue(text.contains("Required verification"))
        val coverage = report.getValue("status_coverage").jsonArray.map { it.jsonObject }.single { it["item"] == JsonPrimitive("Required-check policy") }
        assertEquals(JsonPrimitive(false), coverage["observed"])
        assertEquals(JsonPrimitive("OBSERVED"), coverage["branch_rules_observation"])
        assertEquals(JsonPrimitive("NOT_FOUND_OR_INACCESSIBLE"), coverage["branch_protection_observation"])
        assertTrue(coverage.getValue("summary").toString().contains("Partial required-check policy"))
        assertEquals(null, GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        val checkpoint = GitHubStatusRequest.checkpoint(tools, records, now, 0, health, null, report, buildJsonObject { put("remaining_calls", 25) })
        val stop = checkpoint.getValue("stop_reason").jsonObject
        assertEquals(JsonPrimitive("STATUS_OBSERVATION_UNAVAILABLE"), stop["code"])
        assertEquals(JsonPrimitive("REFRESH_REPOSITORY_ACCESS"), stop["recovery_action"])
        assertEquals(JsonPrimitive(false), stop["automatic_retry_allowed"])
        assertEquals(JsonPrimitive(25), stop["remaining_tool_calls"])
        assertEquals(JsonPrimitive("REFRESH_REPOSITORY_ACCESS"), GitHubTaskLifecycle.acceptanceFailureDetails(JsonObject(report + ("stop_reason" to stop)))["recovery_action"])
    }

    @Test fun routineRepositoryStatusCanVerifyOneThousandChecksWithoutExhaustingDefaultScope() {
        val request = "Show me the status of the gptmobile repo."
        val records = linkedMapOf<String, JsonObject>()
        val pages = mutableListOf<Int>()
        val limit = GitHubExecutionLimits.toolCalls(request, 100, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID))
        assertEquals(32, limit)
        while (records.size < limit) {
            val next = GitHubStatusRequest.nextCall(tools, records, now, 0, request, remainingCalls = limit - records.size) ?: break
            val source = if (next.name == "github_context" && next.arguments["action"] == JsonPrimitive("checks")) {
                assertEquals(JsonPrimitive(head), next.arguments["commit_sha"])
                val page = next.arguments.getValue("page").jsonPrimitive.content.toInt()
                pages += page
                checks(page, 100, 1000)
            } else {
                healthSource(next.name, next.arguments)
            }
            records[next.callId] = receipt(next.name, next.arguments, source)
        }
        assertEquals((1..10).toList(), pages)
        assertTrue(records.size < limit)
        val inventory = GitHubStatusEvidence.checks(records, head, now, 0)
        assertTrue(inventory.complete)
        assertEquals(1000, inventory.observedChecks)
        val report = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, request)).second
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertNull(GitHubStatusRequest.nextCall(tools, records, now, 0, request))
    }

    @Test fun completeHealthPresetCollectsTwoCheckPagesAndTwoPrReviewsWithinItsAllowance() {
        val records = linkedMapOf<String, JsonObject>()
        val limit = GitHubExecutionLimits.toolCalls(health, 100, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID))
        val actions = mutableListOf<String>()
        while (records.size < limit) {
            val next = GitHubStatusRequest.nextCall(tools, records, now, 0, health) ?: break
            actions += "${next.name}:${next.arguments.getValue("action").jsonPrimitive.content}"
            records[next.callId] = receipt(next.name, next.arguments, healthSource(next.name, next.arguments))
        }
        assertEquals(listOf("github_context:status", "github_context:checks", "github_pr:list", "github_context:commits", "github_context:branch", "github_ci:runs", "github_context:checks", "github_pr:context", "github_pr:context"), actions)
        assertEquals(32, limit)
        val report = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertEquals(JsonPrimitive(150), report.getValue("check_inventory").jsonObject["observed_checks"])
        assertEquals(7, report.getValue("requirements").jsonArray.size)
        assertEquals(null, GitHubStatusRequest.nextCall(tools, records, now, 0, health))
    }

    @Test fun anExplicitSixCallHealthCeilingRetainsThePendingReadAndDoesNotFailUncertaintyReporting() {
        val request = "$health\nBudget: 6 tool calls."
        val records = linkedMapOf<String, JsonObject>()
        val limit = GitHubExecutionLimits.toolCalls(request, 100, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID))
        val actions = mutableListOf<String>()
        repeat(limit) {
            val next = requireNotNull(GitHubStatusRequest.nextCall(tools, records, now, 0, request))
            actions += "${next.name}:${next.arguments.getValue("action").jsonPrimitive.content}"
            records[next.callId] = receipt(next.name, next.arguments, healthSource(next.name, next.arguments))
        }
        assertEquals(6, limit)
        assertEquals(listOf("github_context:status", "github_context:checks", "github_pr:list", "github_context:commits", "github_context:branch", "github_ci:runs"), actions)
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, request))
        val requirements = report.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive("BLOCKED"), requirements[2]["acceptance_state"])
        assertEquals(JsonPrimitive("PASS"), requirements[3]["acceptance_state"])
        assertEquals(JsonPrimitive("PASS"), requirements[4]["acceptance_state"])
        assertEquals(JsonPrimitive("PASS"), requirements[5]["acceptance_state"])
        assertEquals(JsonPrimitive("BLOCKED"), requirements[6]["acceptance_state"])
        val inventory = report.getValue("check_inventory").jsonObject
        assertEquals(JsonPrimitive(false), inventory["complete"])
        assertEquals(JsonPrimitive(100), inventory["observed_checks"])
        assertEquals(JsonPrimitive(150), inventory["reported_total_checks"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertTrue(text.contains("Unavailable observations"))
        val budget = buildJsonObject {
            put("effective_call_limit", limit)
            put("used_calls", limit)
            put("remaining_calls", 0)
        }
        val before = records.toString()
        val checkpoint = GitHubStatusRequest.checkpoint(tools, records, now, 0, request, null, report, budget)
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), checkpoint.getValue("stop_reason").jsonObject["code"])
        val next = checkpoint.getValue("next_read").jsonObject
        assertEquals(JsonPrimitive("github_context"), next["tool"])
        assertEquals(JsonPrimitive("checks"), next.getValue("arguments").jsonObject["action"])
        assertEquals(JsonPrimitive(head), next.getValue("arguments").jsonObject["commit_sha"])
        assertEquals(JsonPrimitive(2), next.getValue("arguments").jsonObject["page"])
        assertEquals(JsonPrimitive(true), next["requires_new_allowance"])
        assertEquals(JsonPrimitive(1), checkpoint["minimum_check_page_reads"])
        assertEquals(JsonPrimitive(1), checkpoint["check_page_allowance_shortfall"])
        assertEquals(2, checkpoint.getValue("remaining_requirement_ids").jsonArray.size)
        assertEquals(before, records.toString())
        assertEquals(4, GitHubExecutionLimits.toolCalls(health, 4, GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID)))
        val allocation = GitHubStatusRequest.budget(JsonObject(budget + mapOf("used_calls" to JsonPrimitive(5), "remaining_calls" to JsonPrimitive(1), "verification_reserve" to JsonPrimitive(1))))
        assertEquals(JsonPrimitive(0), allocation["verification_reserve"])
        assertEquals(JsonPrimitive(true), allocation["acquisition_allowed"])
        assertEquals(budget["effective_call_limit"], allocation["effective_call_limit"])
        assertEquals(JsonPrimitive(false), GitHubStatusRequest.budget(budget)["acquisition_allowed"])
    }

    @Test fun reportingUnknownPolicyDoesNotClaimPolicyOrHealthVerified() {
        val records = base() + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health))
        val requirements = report.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive("PASS"), requirements[3]["acceptance_state"])
        assertEquals(JsonPrimitive("BLOCKED"), requirements[4]["acceptance_state"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertTrue(text.contains("an unavailable policy remains unknown"))
        assertEquals(JsonPrimitive(false), report.getValue("status_coverage").jsonArray.map { it.jsonObject }.single { it["item"] == JsonPrimitive("Required-check policy") }["observed"])
    }

    @Test fun incompletePolicyRetainsSeparateEndpointStatusAndActionableAccessPrerequisite() {
        for (status in listOf(401, 403, 404)) {
            val unresolved = JsonObject(
                policy() + mapOf(
                    "policy" to buildJsonObject {
                        put("required_checks_state", "UNKNOWN")
                        put("required_checks_complete", false)
                    },
                    "protection" to buildJsonObject {
                        put("available", false)
                        put("http_status", status)
                        put("message", "untrusted server detail")
                    },
                    "rules" to buildJsonObject {
                        put("available", true)
                        put("http_status", 200)
                        put("data", JsonArray(emptyList()))
                    }
                )
            )
            val records = base() + mapOf(
                "checks" to receipt("github_context", args("checks"), checks(1, 0, 0)),
                "policy" to receipt(
                    "github_context",
                    buildJsonObject {
                        put("action", "branch")
                        put("branch", "main")
                    },
                    unresolved
                ),
                "failures" to receipt(
                    "github_ci",
                    buildJsonObject {
                        put("action", "runs")
                        put("branch", "main")
                        put("status", "failure")
                    },
                    buildJsonObject { put("workflow_runs", JsonArray(emptyList())) }
                )
            )
            val (text, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health))
            val policy = report.getValue("status_coverage").jsonArray.map { it.jsonObject }.single { it["item"] == JsonPrimitive("Required-check policy") }
            assertEquals(JsonPrimitive(false), policy["observed"])
            assertEquals(JsonPrimitive(if (status == 404) "NOT_FOUND_OR_INACCESSIBLE" else "ACCESS_DENIED"), policy["branch_protection_observation"])
            assertEquals(JsonPrimitive("OBSERVED"), policy["branch_rules_observation"])
            assertEquals(JsonPrimitive(status), policy["branch_protection_http_status"])
            assertEquals(JsonPrimitive(200), policy["branch_rules_http_status"])
            assertTrue(text.contains("HTTP $status"))
            assertFalse(text.contains("untrusted server detail"))
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            val checkpoint = GitHubStatusRequest.checkpoint(tools, records, now, 0, health, null, report, buildJsonObject { put("remaining_calls", 25) })
            assertEquals(JsonPrimitive("STATUS_OBSERVATION_UNAVAILABLE"), checkpoint.getValue("stop_reason").jsonObject["code"])
            assertTrue(checkpoint.getValue("stop_reason").jsonObject.getValue("detail").jsonPrimitive.content.contains("request Repository Health again"))
            assertEquals(JsonPrimitive(status), checkpoint.getValue("policy_observation").jsonObject["branch_protection_http_status"])
            assertFalse(checkpoint.containsKey("next_read"))
            assertFalse(checkpoint.toString().contains("untrusted server detail"))
        }
    }

    /** Build 155 ended this finished report as a failed run and filed #4344, because GitHub refused one of its reads. */
    @Test fun aFinishedStatusReportWithOneRefusedReadCompletesAndNamesTheGap() = runBlocking {
        fun refused(status: Int) = JsonObject(
            policy() + mapOf(
                "policy" to buildJsonObject {
                    put("required_checks_state", "UNKNOWN")
                    put("required_checks_complete", false)
                },
                "protection" to buildJsonObject {
                    put("available", false)
                    put("http_status", status)
                },
                "rules" to buildJsonObject {
                    put("available", true)
                    put("http_status", 200)
                    put("data", JsonArray(emptyList()))
                }
            )
        )
        suspend fun events(status: Int): List<ProviderEvent> {
            val records = base() + mapOf(
                "checks" to receipt("github_context", args("checks"), checks(1, 1, 1)),
                "policy" to receipt(
                    "github_context",
                    buildJsonObject {
                        put("action", "branch")
                        put("branch", "main")
                    },
                    refused(status)
                ),
                "failures" to receipt(
                    "github_ci",
                    buildJsonObject {
                        put("action", "runs")
                        put("branch", "main")
                        put("status", "failure")
                    },
                    buildJsonObject { put("workflow_runs", JsonArray(emptyList())) }
                )
            )
            val saved = mutableMapOf<String, JsonObject>()
            val book = GitHubEvidenceBook("status-$status", "owner/repo", "main", setOf("github_context", "github_pr", "github_ci"), now = { now }, save = { key, value -> saved[key] = value }, load = { saved[it] })
            for ((id, row) in records) {
                book.observe(
                    ProviderEvent.ToolCall(id, row.getValue("tool").jsonPrimitive.content, row.getValue("arguments").jsonObject),
                    AgentToolResult(id, ToolResultContent.Json(row.getValue("result")), false, dispatched = true)
                )
            }
            val silent = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf<ProviderEvent>(ProviderEvent.Completed)
            }
            return GitHubVerifiedSession(silent, book, health, { 8192 }, { silent }, {}, {}, now = { now }).streamRound(emptyList(), emptyList()).toList()
        }
        val finished = events(403)
        val report = finished.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(report, report.contains("HTTP 403"))
        assertEquals(ProviderEvent.Completed, finished.last())
        assertTrue(finished.filterIsInstance<ProviderEvent.Notice>().any { it.message.startsWith("Report ready · ") && it.message.contains("I couldn’t read the required-check policy. Merge readiness remains unknown.") })
        // A server error is not an answer. The task stays unfinished.
        assertTrue(events(500).last() is ProviderEvent.Failed)
    }

    @Test fun reviewDecisionsMustMatchEveryOpenPullRequestHeadAndBase() {
        val records = (base(listOf(pull(881))) + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))).toMutableMap()
        records["policy"] = receipt(
            "github_context",
            buildJsonObject {
                put("action", "branch")
                put("branch", "main")
            },
            policy()
        )
        records["failures"] = receipt(
            "github_ci",
            buildJsonObject {
                put("action", "runs")
                put("branch", "main")
                put("status", "failure")
            },
            buildJsonObject { put("workflow_runs", JsonArray(emptyList())) }
        )
        val next = requireNotNull(GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        assertEquals(JsonPrimitive("context"), next.arguments["action"])
        assertEquals(JsonPrimitive(881), next.arguments["pull_number"])
        assertEquals(JsonPrimitive(head), next.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(other), next.arguments["expected_base_sha"])
        assertEquals(JsonPrimitive(false), next.arguments["include_files"])
        assertEquals(JsonPrimitive(false), next.arguments["include_checks"])
        val emptyReview = receipt("github_pr", next.arguments, JsonObject(emptyMap()))
        records["empty-review"] = emptyReview
        val retry = requireNotNull(GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        // Keep the exact PR, both revisions and exclusions. Only the live-read flag may change.
        assertEquals(JsonObject(next.arguments + ("verify_live" to JsonPrimitive(true))), retry.arguments)
        records["second-empty-review"] = receipt("github_pr", retry.arguments, JsonObject(emptyMap()))
        assertNull(GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        records.remove("empty-review")
        records.remove("second-empty-review")
        val observed = buildJsonObject {
            put(
                "merge_health",
                buildJsonObject {
                    put("headSha", head)
                    put("baseSha", other)
                    put("review", "REVIEW_REQUIRED")
                }
            )
        }
        // A prior combined check/health read can already prove this same revision pair.
        records["legacy-review"] = receipt("github_pr", JsonObject(next.arguments + ("include_checks" to JsonPrimitive(true))), observed)
        assertNull(GitHubStatusRequest.nextCall(tools, records, now, 0, health))
        records.remove("legacy-review")
        records["review"] = receipt("github_pr", next.arguments, observed)
        assertEquals(JsonPrimitive(true), requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second["completion_verified"])
        records["review"] = receipt(
            "github_pr",
            next.arguments,
            buildJsonObject {
                put(
                    "merge_health",
                    buildJsonObject {
                        put("headSha", other)
                        put("baseSha", other)
                        put("review", "APPROVED")
                    }
                )
            }
        )
        assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second["completion_verified"])
    }

    @Test fun healthKeepsCurrentFailingCheckNamesAheadOfTheStatusRowLimit() {
        val rows = base((4296..4300).map(::pull))
        val request = buildJsonObject {
            put("action", "context")
            put("pull_number", 4296)
            put("include_health", true)
            put("expected_head_sha", head)
            put("expected_base_sha", other)
        }
        fun observation(name: String, wrapped: Boolean): JsonObject {
            val result = buildJsonObject {
                // The generic receipt catalog admits at most 256 scalars.
                if (wrapped) put("pull_request", buildJsonObject { repeat(300) { put("metadata_$it", it) } })
                put(
                    "merge_health",
                    buildJsonObject {
                        put("headSha", head)
                        put("baseSha", other)
                        put("review", "REVIEW_REQUIRED")
                        put("state", "DRAFT")
                        put("failingChecks", JsonArray(listOf(JsonPrimitive(name), JsonPrimitive("lint"), JsonPrimitive(7))))
                    }
                )
            }
            return receipt("github_pr", request, if (wrapped) buildJsonObject { put("data", result) } else result)
        }
        for (wrapped in listOf(true, false)) {
            val records = linkedMapOf("superseded" to observation("obsolete", wrapped), "current" to observation("preflight", wrapped)) + rows
            val (text, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health))
            assertTrue(text, text.contains("4296 · Failed or blocked check | preflight |"))
            assertTrue(text, text.contains("4296 · Failed or blocked check | lint |"))
            assertFalse(text.contains("obsolete"))
            assertFalse(text.contains("Failed or blocked check | 7 |"))
            assertEquals(JsonPrimitive(20), report["displayed_status_claims"])
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertFalse(requireNotNull(GitHubEvidencePolicy.status(records, now, 0, "status")).first.contains("preflight"))
        }
    }

    @Test fun everyAffectedPullGetsAFailureBeforeOnePullCanFillTheStatusTable() {
        val numbers = listOf(4296, 4336, 4339)
        val records = base(numbers.map(::pull))
        for (number in numbers) {
            val request = buildJsonObject {
                put("action", "context")
                put("pull_number", number)
                put("include_health", true)
                put("expected_head_sha", head)
                put("expected_base_sha", other)
            }
            val review = buildJsonObject {
                put("headSha", head)
                put("baseSha", other)
                put("review", "NOT_REQUIRED")
                put("failingChecks", JsonArray((1..10).map { JsonPrimitive("job-$number-$it") }))
            }
            records["review-$number"] = receipt("github_pr", request, buildJsonObject { put("merge_health", review) })
        }
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health))
        for (number in numbers) assertTrue(text, text.contains("$number · Failed or blocked check | job-$number-1 |"))
        assertEquals(JsonPrimitive(20), report["displayed_status_claims"])
        assertEquals(JsonPrimitive(10), report["omitted_pr_check_failures"])
        assertTrue(text.contains("Additional failed or blocked PR checks"))
        assertFalse(report["completion_verified"] == JsonPrimitive(true))
    }

    @Test fun aSupersededApprovalCannotBeCitedOrDisplayedAsTheCurrentDecision() {
        val rows = base(listOf(pull(881)))
        fun review(revision: String, decision: String) = receipt(
            "github_pr",
            buildJsonObject {
                put("action", "context")
                put("pull_number", 881)
                put("include_health", true)
                put("expected_head_sha", revision)
                put("expected_base_sha", other)
            },
            buildJsonObject {
                put(
                    "merge_health",
                    buildJsonObject {
                        put("headSha", revision)
                        put("baseSha", other)
                        put("review", decision)
                    }
                )
            }
        )
        rows["old-pair"] = review("c".repeat(40), "APPROVED")
        rows["old-decision"] = review(head, "APPROVED")
        rows["latest"] = review(head, "CHANGES_REQUESTED")
        val inventory = GitHubStatusEvidence.reviews(rows, now, 0)
        assertTrue(inventory.complete)
        assertEquals(setOf("prs", "latest"), inventory.receiptIds)
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, health))
        assertFalse(text.contains("APPROVED"))
        assertFalse(report.toString().contains("old-pair"))
        assertFalse(report.toString().contains("old-decision"))
        val failed = JsonObject(rows.getValue("latest") + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GITHUB_PR_HEAD_CHANGED")))
        val coverage = GitHubStatusEvidence.coverage(rows + ("moved" to failed), now, 0, health, GitHubStatusEvidence.CheckInventory())
        val reviewCoverage = coverage.single { it.item == "Outstanding review decisions" }
        assertFalse(reviewCoverage.available)
        assertEquals(setOf("prs"), reviewCoverage.receiptIds)
        rows["refreshed"] = review(head, "UNKNOWN")
        val pending = GitHubStatusEvidence.reviews(rows, now, 0)
        assertFalse(pending.complete)
        assertEquals(setOf("prs"), pending.receiptIds)
        assertEquals(881, pending.pending.single().number)
    }

    @Test fun finalCallFinishesTheRetainedPageSizeInsteadOfStartingOver() {
        val rows = base()
        val current = JsonObject(args("checks") + ("per_page" to JsonPrimitive(5)))
        rows["small"] = receipt("github_context", current, JsonObject(checks(1, 5, 6) + ("has_more" to JsonPrimitive(true))))
        val next = requireNotNull(GitHubStatusRequest.nextCall(tools, rows, now, 0, remainingCalls = 1))
        assertEquals(JsonPrimitive(2), next.arguments["page"])
        assertEquals(JsonPrimitive(5), next.arguments["per_page"])
        assertEquals(JsonPrimitive(head), next.arguments["commit_sha"])
        rows["last"] = receipt("github_context", next.arguments, checks(2, 1, 6, firstId = 6))
        assertTrue(GitHubStatusEvidence.checks(rows, head, now, 0).complete)
        assertNull(GitHubStatusRequest.nextCall(tools, rows, now, 0))
    }

    @Test fun expiredWindowKeepsTheNextReadButNeverMarksItExecutable() {
        val rows = base()
        val report = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0)).second
        val originalBudget = buildJsonObject {
            put("remaining_calls", 11)
            put("acquisition_allowed", true)
        }
        val budget = GitHubStatusRequest.budget(GitHubChecklistBudget.afterDeadline(originalBudget))
        val saved = GitHubStatusRequest.checkpoint(tools, rows, now, 0, "status", null, report, budget)
        val reason = saved.getValue("stop_reason").jsonObject
        assertEquals(JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED"), reason["code"])
        assertEquals(JsonPrimitive("AUTHORIZE_NEW_TIME_WINDOW"), reason["recovery_action"])
        assertEquals(JsonPrimitive(false), reason["automatic_retry_allowed"])
        assertEquals(JsonPrimitive(11), reason["remaining_tool_calls"])
        assertEquals(JsonPrimitive(false), budget["acquisition_allowed"])
        val next = saved.getValue("next_read").jsonObject
        assertEquals(JsonPrimitive(true), next["requires_new_time_window"])
        assertEquals(JsonPrimitive(false), next["requires_new_allowance"])
        assertEquals(JsonPrimitive(head), next.getValue("arguments").jsonObject["commit_sha"])
    }

    @Test fun unknownCacheTimeCanTriggerOnlyOneLiveStatusReadAndNeverBecomesProof() {
        val row = JsonObject(base().getValue("status") - "observed_at_ms" + ("evidence_origin" to JsonPrimitive("CACHED")))
        val rows = linkedMapOf("cached" to row)
        val selected = tools.filter { it.name == "github_context" }
        val live = requireNotNull(GitHubStatusRequest.nextCall(selected, rows, now, 0))
        assertEquals(JsonPrimitive("status"), live.arguments["action"])
        assertEquals(JsonPrimitive(true), live.arguments["verify_live"])
        assertFalse(GitHubStatusEvidence.fresh(row, now, 0))
        rows["attempt"] = JsonObject(row + ("arguments" to live.arguments))
        assertNull(GitHubStatusRequest.nextCall(selected, rows, now, 0))
        rows["attempt"] = JsonObject(base().getValue("status") + ("arguments" to live.arguments))
        assertEquals(JsonPrimitive("checks"), GitHubStatusRequest.nextCall(selected, rows, now, 0)?.arguments?.get("action"))
    }

    @Test fun compactStatusCountsKeepOriginalHashAndDoNotEnumerateAFullPage() {
        val original = checks(1, 100, 132)
        val before = original.toString()
        val compact = GitHubResultProjection.project("github_context", JsonObject(args("checks") + ("response_detail" to JsonPrimitive("compact"))), original)
        assertTrue(compact.toString().encodeToByteArray().size < 8 * 1024)
        assertFalse("check_details" in compact)
        assertEquals(original["check_details"], GitHubResultProjection.checkDetails(compact))
        val inventory = GitHubStatusEvidence.checks(mapOf("page" to receipt("github_context", args("checks"), compact)), head, now, 0)
        assertEquals(100, inventory.observedChecks)
        assertEquals(2, inventory.nextPage)
        assertFalse(inventory.complete)
        val packed = compact.getValue("captured_check_columns").jsonObject
        val malformed = JsonObject(compact + ("captured_check_columns" to JsonObject(packed + ("row_count" to JsonPrimitive(99)))))
        assertNull(GitHubResultProjection.checkDetails(malformed))
        assertEquals(JsonPrimitive(100), compact["observed_checks"])
        assertEquals(JsonPrimitive(132), compact["checks"])
        assertEquals(JsonPrimitive(false), compact["check_inventory_complete"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(before)), compact.getValue("projection").jsonObject["source_result_sha256"])
        assertEquals(original["continuation"], compact["continuation"])
        assertEquals(before, original.toString())
        assertEquals(original, GitHubResultProjection.project("github_context", JsonObject(args("checks") + ("response_detail" to JsonPrimitive("full"))), original))
    }

    @Test fun receiptProjectionRetainsAllHundredCheckIdentitiesWithoutRewritingItsHash() {
        val source = checks(1, 100, 132)
        val details = source.getValue("check_details").jsonObject
        val rows = details.getValue("check_runs").jsonArray.map { raw ->
            JsonObject(
                raw.jsonObject + (
                    "app" to buildJsonObject {
                        put("id", 1)
                        put("description", "Repeated application metadata. ".repeat(400))
                    }
                    )
            )
        }
        val large = JsonObject(source + ("check_details" to JsonObject(details + ("check_runs" to JsonArray(rows)))))
        val original = receipt("github_context", args("checks"), large)
        val projected = GitHubEvidenceProjection.receipt(original)
        assertTrue(large.toString().encodeToByteArray().size > 64 * 1024)
        assertEquals(original["result_sha256"], projected["result_sha256"])
        assertEquals(original["result_sha256"], projected["original_result_sha256"])
        val inventory = GitHubStatusEvidence.checks(mapOf("checks" to projected), head, now, 0)
        assertEquals(100, inventory.observedChecks)
        assertEquals(132, inventory.totalChecks)
        assertEquals(2, inventory.nextPage)
        assertFalse(inventory.complete)
    }

    @Test fun aRefreshedPartialPullListDoesNotInheritAnEarlierEmptyInventory() {
        val records = (base() + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))).toMutableMap()
        val args = buildJsonObject {
            put("action", "list")
            put("state", "open")
            put("per_page", 100)
            put("page", 1)
        }
        records["new-pulls"] = receipt(
            "github_pr",
            args,
            buildJsonObject {
                put("items", JsonArray(emptyList()))
                put("page", 1)
                put("has_more", true)
            }
        )
        val coverage = GitHubStatusEvidence.coverage(records, now, 0, health, GitHubStatusEvidence.checks(records, head, now, 0))
        assertFalse(coverage.single { it.item == "Outstanding review decisions" }.available)
        assertEquals(setOf("new-pulls"), GitHubStatusEvidence.openPullPages(records, now, 0).keys)
    }

    @Test fun prBranchesAreLabeledByRoleAndOldCommitHistoryIsExcluded() {
        val records = base(listOf(pull(881))) + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))
        val text = requireNotNull(GitHubEvidencePolicy.status(records, now, 0)).first
        assertTrue(text.contains("PR 881 · Head branch"))
        assertTrue(text.contains("PR 881 · Base branch"))
        assertTrue(text.contains("feature/status"))
        val old = receipt(
            "github_context",
            args("commits"),
            buildJsonObject {
                put("commit_sha", other)
                put(
                    "items",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("sha", other)
                                put("commit", buildJsonObject { put("message", "Old hidden commit") })
                            }
                        )
                    )
                )
            }
        )
        val staleHistory = requireNotNull(GitHubEvidencePolicy.status(records + ("commits" to old), now, 0))
        assertFalse(staleHistory.first.contains("Old hidden commit"))
        assertEquals(JsonPrimitive(false), staleHistory.second["completion_verified"])
    }

    @Test fun aVerifiedAbsenceOfWorkflowRunsDiffersFromAnUnavailableRead() {
        val records = base() + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))
        val context = records.getValue("status").getValue("result").jsonObject
        for ((availability, complete) in listOf("No workflow run was returned for the selected ref" to true, "Workflow read was unavailable" to false)) {
            val source = JsonObject(context - "latest_workflow" + ("status_availability" to buildJsonObject { put("latest_workflow", availability) }))
            val updated = records + ("status" to receipt("github_context", args("status"), source))
            assertEquals(JsonPrimitive(complete), requireNotNull(GitHubEvidencePolicy.status(updated, now, 0)).second["completion_verified"])
        }
    }

    @Test fun noHealthCapabilityAndNoKnownPolicyRemainPartial() {
        val records = base() + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))
        val onlyReads = tools.filter { it.name == "github_pr" }
        assertEquals(null, GitHubStatusRequest.nextCall(onlyReads, records, now, 0, health))
        val report = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, health)).second
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertNotNull(report["remaining_requirements"])
    }

    @Test fun readSourceStatusAndSameShaForkChecksCannotSatisfyTheAcceptedRepository() {
        val target = base().filterKeys { it != "prs" }.mapValues { scoped(it.value) }
        val source = base().mapValues { scoped(it.value, "upstream/fork", "READ_SOURCE") }
        val records = target + source.mapKeys { "source-${it.key}" } +
            ("source-checks" to scoped(receipt("github_context", args("checks"), checks(1, 0, 0)), "upstream/fork", "READ_SOURCE"))
        val unchanged = records.toString()
        val next = requireNotNull(GitHubStatusRequest.nextCall(tools, records, now, 0, acceptedRepository = "owner/repo"))
        assertEquals(JsonPrimitive("checks"), next.arguments["action"])
        assertEquals(JsonPrimitive(head), next.arguments["commit_sha"])
        val initial = requireNotNull(GitHubEvidencePolicy.status(records, now, 0, acceptedRepository = "owner/repo")).second
        assertEquals(JsonPrimitive(false), initial["completion_verified"])
        assertEquals(JsonPrimitive(0), initial.getValue("check_inventory").jsonObject["observed_checks"])
        val withChecks = records + ("target-checks" to scoped(receipt("github_context", args("checks"), checks(1, 0, 0))))
        assertEquals(JsonPrimitive("list"), requireNotNull(GitHubStatusRequest.nextCall(tools, withChecks, now, 0, acceptedRepository = "owner/repo")).arguments["action"])
        assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(withChecks, now, 0, acceptedRepository = "owner/repo")).second["completion_verified"])
        assertEquals(unchanged, records.toString())
    }

    @Test fun repositoryIdentityAndDestinationRoleAreBothRequiredForAcceptedStatus() {
        val records = (base() + ("checks" to receipt("github_context", args("checks"), checks(1, 0, 0)))).mapValues { scoped(it.value) }
        assertEquals(JsonPrimitive(true), requireNotNull(GitHubEvidencePolicy.status(records, now, 0, acceptedRepository = "OWNER/REPO")).second["completion_verified"])
        for ((repo, role) in listOf("upstream/fork" to "WRITE_DESTINATION", "owner/repo" to "READ_SOURCE", "owner/repo" to "LIFECYCLE_DESTINATION", "owner/repo" to "")) {
            val wrong = records + ("checks" to scoped(records.getValue("checks"), repo, role))
            assertEquals(JsonPrimitive(false), requireNotNull(GitHubEvidencePolicy.status(wrong, now, 0, acceptedRepository = "owner/repo")).second["completion_verified"])
        }
    }

    @Test fun mixedPullPageSizesCannotProveTheOpenReviewInventoryComplete() {
        val records = base().toMutableMap()
        fun page(number: Int, perPage: Int, rows: List<JsonObject>, more: Boolean) = receipt(
            "github_pr",
            buildJsonObject {
                put("action", "list")
                put("state", "open")
                put("page", number)
                put("per_page", perPage)
            },
            buildJsonObject {
                put("items", JsonArray(rows))
                put("page", number)
                put("per_page", perPage)
                put("has_more", more)
            }
        )
        records["prs"] = page(1, 5, (1..5).map(::pull), true)
        records["prs2"] = page(2, 100, listOf(pull(106)), false)
        for (number in (1..5) + 106) {
            records["review-$number"] = receipt(
                "github_pr",
                buildJsonObject {
                    put("action", "context")
                    put("pull_number", number)
                    put("include_health", true)
                },
                buildJsonObject {
                    put(
                        "merge_health",
                        buildJsonObject {
                            put("headSha", head)
                            put("baseSha", other)
                            put("review", "APPROVED")
                        }
                    )
                }
            )
        }
        fun reviewed() = GitHubStatusEvidence.coverage(records, now, 0, health, GitHubStatusEvidence.CheckInventory()).single { it.item == "Outstanding review decisions" }.available
        assertFalse(reviewed())
        records["prs2"] = page(2, 5, listOf(pull(106)), false)
        assertTrue(reviewed())
        records["prs2"] = JsonObject(records.getValue("prs2") + ("result" to JsonObject(records.getValue("prs2").getValue("result").jsonObject + ("per_page" to JsonPrimitive(100)))))
        assertFalse(reviewed())
    }

    @Test fun mixedCheckPageSizesCannotCompleteEvenWhenCountsCoincidentallyMatch() {
        fun page(number: Int, perPage: Int, returned: Int) = receipt("github_context", JsonObject(args("checks") + mapOf("page" to JsonPrimitive(number), "per_page" to JsonPrimitive(perPage))), JsonObject(checks(number, returned, 6) + mapOf("per_page" to JsonPrimitive(perPage), "has_more" to JsonPrimitive(number == 1))))
        val first = page(1, 5, 5)
        val mixed = mapOf("first" to first, "second" to page(2, 100, 1))
        assertFalse(GitHubStatusEvidence.checks(mixed, head, now, 0).complete)
        assertTrue(GitHubStatusEvidence.checks(mapOf("first" to first, "second" to page(2, 5, 1)), head, now, 0).complete)
    }

    @Test fun refreshedPullListDoesNotRenderOlderDraftAndHeadObservationsAsCurrent() {
        val old = JsonObject(
            pull(881) + mapOf(
                "title" to JsonPrimitive("Old draft title"),
                "head" to buildJsonObject {
                    put("ref", "old-pr-branch")
                    put("sha", head)
                }
            )
        )
        val updated = JsonObject(
            pull(881) + mapOf(
                "title" to JsonPrimitive("Current ready title"),
                "draft" to JsonPrimitive(false),
                "head" to buildJsonObject {
                    put("ref", "new-pr-branch")
                    put("sha", other)
                }
            )
        )
        val records = base(listOf(old)) + (
            "updated-prs" to receipt(
                "github_pr",
                args("list"),
                buildJsonObject {
                    put("items", JsonArray(listOf(updated)))
                    put("has_more", false)
                    put("page", 1)
                }
            )
            )
        val original = records.toString()
        val text = requireNotNull(GitHubEvidencePolicy.status(records, now, 0)).first
        assertTrue(text.contains("Current ready title"))
        assertTrue(text.contains("new-pr-branch"))
        assertFalse(text.contains("Old draft title"))
        assertFalse(text.contains("old-pr-branch"))
        assertEquals(original, records.toString())
    }

    private fun scoped(receipt: JsonObject, repository: String = "owner/repo", role: String = "WRITE_DESTINATION") = JsonObject(receipt + mapOf("repository" to JsonPrimitive(repository), "repository_role" to JsonPrimitive(role)))

    private fun healthSource(tool: String, arguments: JsonObject): JsonObject = when (tool to arguments.getValue("action").jsonPrimitive.content) {
        "github_context" to "status" -> base().getValue("status").getValue("result").jsonObject
        "github_context" to "checks" -> if (arguments["page"] == JsonPrimitive(1)) checks(1, 100, 150) else checks(2, 50, 150)
        "github_context" to "commits" -> base().getValue("commits").getValue("result").jsonObject
        "github_context" to "branch" -> policy()
        "github_pr" to "list" -> base(listOf(pull(838), pull(881))).getValue("prs").getValue("result").jsonObject
        "github_pr" to "context" -> buildJsonObject {
            put(
                "merge_health",
                buildJsonObject {
                    put("headSha", head)
                    put("baseSha", other)
                    put("review", "REVIEW_REQUIRED")
                }
            )
        }
        "github_ci" to "runs" -> buildJsonObject {
            put("workflow_runs", JsonArray(emptyList()))
            put("returned", 0)
            put("has_more", false)
        }
        else -> error("Unexpected health read: $tool $arguments")
    }

    private fun args(action: String) = buildJsonObject {
        put("action", action)
        if (action == "list") put("state", "open")
        if (action in setOf("checks", "commits")) put("commit_sha", head)
    }

    private fun receipt(tool: String, arguments: JsonObject, source: JsonObject) = buildJsonObject {
        put("tool", tool)
        put("arguments", arguments)
        put("success", true)
        put("trusted", true)
        put("verification_eligible", true)
        put("observed_at_ms", now)
        put("epoch", 0)
        put("result", source)
        put("result_sha256", GitHubEvidenceBook.digest(source.toString()))
    }

    private fun base(pulls: List<JsonObject> = emptyList()) = linkedMapOf(
        "status" to receipt(
            "github_context",
            args("status"),
            buildJsonObject {
                put("repository", buildJsonObject { put("full_name", "owner/repo") })
                put("branch", "main")
                put("commit_sha", head)
                put(
                    "latest_workflow",
                    buildJsonObject {
                        put("head_sha", head)
                        put("head_branch", "main")
                        put("status", "completed")
                    }
                )
            }
        ),
        "prs" to receipt(
            "github_pr",
            args("list"),
            buildJsonObject {
                put("items", JsonArray(pulls))
                put("page", 1)
                put("has_more", false)
            }
        ),
        "commits" to receipt(
            "github_context",
            args("commits"),
            buildJsonObject {
                put("commit_sha", head)
                put("items", JsonArray(emptyList()))
            }
        )
    )

    private fun pull(number: Int) = buildJsonObject {
        put("number", number)
        put("title", "Status correctness")
        put("draft", true)
        put("state", "open")
        put(
            "head",
            buildJsonObject {
                put("ref", "feature/status")
                put("sha", head)
            }
        )
        put(
            "base",
            buildJsonObject {
                put("ref", "main")
                put("sha", other)
            }
        )
    }

    private fun policy() = buildJsonObject {
        put(
            "branch",
            buildJsonObject {
                put("name", "main")
                put("commit", buildJsonObject { put("sha", head) })
            }
        )
        put(
            "policy",
            buildJsonObject {
                put("required_checks_state", "VERIFIED_NONE")
                put("required_checks_complete", true)
            }
        )
    }

    private fun checks(page: Int, returned: Int, total: Int, sha: String = head, firstId: Int = (page - 1) * 100 + 1) = buildJsonObject {
        // Deliberately put the large collection before its scope and count fields.
        put(
            "check_details",
            buildJsonObject {
                put("total_count", total)
                put(
                    "check_runs",
                    JsonArray(
                        List(returned) { index ->
                            buildJsonObject {
                                put("id", firstId + index)
                                put("name", "Test ${firstId + index}")
                                put("head_sha", sha)
                                put("status", "completed")
                                put("conclusion", "success")
                            }
                        }
                    )
                )
            }
        )
        put("commit_sha", sha)
        put("checks", total)
        put("statuses", 0)
        put(
            "status_details",
            buildJsonObject {
                put("total_count", 0)
                put("statuses", JsonArray(emptyList()))
            }
        )
        put("state", if (returned == total) "PASSED" else "UNKNOWN")
        put("page", page)
        put("has_more", page * 100 < total)
        if (page * 100 < total) {
            put(
                "continuation",
                buildJsonObject {
                    put("action", "get_commit_status_summary")
                    put("commit_sha", sha)
                    put("page", page + 1)
                }
            )
        }
    }
}
