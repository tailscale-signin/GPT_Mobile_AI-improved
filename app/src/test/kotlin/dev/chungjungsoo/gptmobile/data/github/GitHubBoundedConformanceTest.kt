package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubBoundedConformanceTest {
    private val task = "Test all GitHub tools ${GitHubChecklistScope.BOUNDED_SCOPE}\n${GitHubIntegrationTestMode.READ_ONLY.marker}"
    private val sha = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun recipe(action: String, page: Int) = json("""{"tool":"github_context","arguments":{"action":"$action","page":$page,"per_page":10}}""")
    private fun source() = JsonObject(json("""{"receipt_id":"source","binding":"task","repository":"owner/repo","workspace_branch":"main","tool":"github_context","arguments":{"action":"status"},"trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","observed_at_ms":1000,"authorization_identity_sha256":"eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee","api_version":"2026-03-10","tool_schema_sha256":"${"d".repeat(64)}","result":{"branch":"main","commit_sha":"$sha","repository":{"full_name":"owner/repo","default_branch":"main"}}}""") + (GitHubPolicyReadRecovery.AUTHORITY to JsonPrimitive("e".repeat(64))))
    private fun page(action: String, number: Int, count: Int = number, next: Boolean = true): JsonObject {
        val result = buildJsonObject {
            put("items", JsonArray(listOf(json("""{"name":"row-$count"}"""))))
            put("has_more", next)
            put("complete", !next)
            put("pagination_progress", json("""{"schema":"github.pagination-progress.v1","remote_page":$number,"remote_pages_observed":[${(1..number).joinToString()}],"unique_records_observed":$count,"complete":${!next}}"""))
            if (next) put("continuation_call", recipe(action, number + 1))
        }
        return JsonObject(source() + mapOf("receipt_id" to JsonPrimitive("$action-$number"), "arguments" to recipe(action, number).getValue("arguments"), "result" to result))
    }

    @Test fun newContractDefaultsToBoundedWhileSavedInventoryRemainsExhaustive() {
        val original = "Test all GitHub tools"
        val accepted = buildJsonObject {
            put("integration_test_mode", requireNotNull(GitHubIntegrationTestMode.newlyAccepted(original)).name)
            put("integration_pagination_mode", requireNotNull(GitHubChecklistScope.newlyAcceptedPagination(original)))
        }
        val effective = GitHubIntegrationTestMode.effectiveTask(original, json(accepted.toString()))
        assertTrue(GitHubChecklistScope.boundedConformance(effective))
        assertFalse(GitHubChecklistScope.exhaustive(effective))
        assertTrue(GitHubChecklistScope.exhaustive(GitHubIntegrationTestMode.effectiveTask(original, json("{}"))))
        assertEquals(GitHubRequestCompletion.requirements(original), GitHubRequestCompletion.requirements(effective))
        assertEquals(GitHubChecklistScope.COMPLETE_INVENTORY, GitHubChecklistScope.newlyAcceptedPagination("Test all GitHub tools and complete inventory"))
        assertTrue(GitHubChecklistScope.exhaustive(GitHubFixtureTestMode.COMPLETE_READ_ONLY_INVENTORY.prompt(original)))
        assertTrue(GitHubChecklistScope.boundedConformance(GitHubFixtureTestMode.EXISTING_READ_ONLY.prompt(original)))
    }

    @Test fun eachOperationProvesItsOwnIssuedHopAndRetainsInventory() {
        val observations = listOf(source(), page("branches", 1), page("branches", 2), page("commits", 1))
        assertTrue(GitHubPaginationConformance.advanced(recipe("branches", 3), observations))
        assertFalse(GitHubPaginationConformance.advanced(recipe("commits", 2), observations))
        assertFalse(GitHubPaginationConformance.required(task, recipe("branches", 3), observations))
        assertTrue(GitHubPaginationConformance.required(task, recipe("commits", 2), observations))
        assertTrue(GitHubPaginationConformance.required("Test all GitHub tools and complete inventory", recipe("branches", 3), observations))
        assertEquals(1, GitHubPaginationConformance.attempts(recipe("branches", 3), observations))
        assertEquals(2, GitHubTestChecklist.pendingPages(observations.associateBy { it.getValue("receipt_id").toString() }).size)
    }

    @Test fun quotedAndConflictingScopeMarkersCannotExpandTheRetainedContract() {
        val complete = "[github-integration-pagination:COMPLETE_INVENTORY]"
        val bounded = "[github-integration-pagination:BOUNDED_CONFORMANCE]"
        val contract = json("""{"integration_pagination_mode":"BOUNDED_CONFORMANCE"}""")
        for (example in listOf("```text\n$complete\n```", "> $complete", "\"$complete\"", "$complete\n$bounded", complete)) {
            val request = "Test all GitHub tools\n$example"
            val effective = GitHubChecklistScope.effectivePagination(request, contract)
            assertFalse(effective, GitHubChecklistScope.exhaustive(effective))
            assertTrue(GitHubChecklistScope.boundedConformance(effective))
            assertEquals(effective, GitHubChecklistScope.effectivePagination(effective, contract))
        }
        assertEquals(GitHubChecklistScope.BOUNDED_CONFORMANCE, GitHubChecklistScope.newlyAcceptedPagination("Test all GitHub tools\n```text\n$complete\n```"))
        assertFalse(GitHubChecklistScope.exhaustive("Test all GitHub tools\n$complete\n$bounded"))
    }

    @Test fun plannerUsesSmallFirstPagesAndIndependentContinuationAllowances() {
        fun tool(name: String, action: String) = AgentToolDefinition(name, action, json("""{"properties":{"action":{"const":"$action"},"per_page":{"type":"integer"},"page":{"type":"integer"},"verify_live":{"type":"boolean"}}}"""))
        val tools = listOf(tool("github_context", "branches"), tool("github_release", "tags"))
        val records = linkedMapOf("source" to source())
        assertEquals(JsonPrimitive(10), GitHubTestChecklist.nextCall(task, tools, records, 20)?.arguments?.get("per_page"))
        records["branches-1"] = page("branches", 1)
        records["branches-2"] = page("branches", 2)
        records["tags-1"] = json(page("tags", 1).toString().replace("github_context", "github_release"))
        val next = requireNotNull(GitHubTestChecklist.nextCall(task, tools, records, 10))
        assertEquals("github_release", next.name)
        assertEquals(JsonPrimitive(2), next.arguments["page"])
        assertEquals(next.arguments, GitHubTestChecklist.nextCall(task, tools, records.mapValues { json(it.value.toString()) }, 10)?.arguments)
    }

    @Test fun changedPullUsesOnlyTheNewlyIssuedFilePageAndProvesOneHopAfterRestore() {
        val old = "b".repeat(40)
        val current = "c".repeat(40)
        val tool = "github_pr_inspect__selected"
        fun args(head: String, number: Int) = json("""{"action":"context","pull_number":2651,"owner":"owner","repo":"repo","page":$number,"per_page":1,"expected_base_sha":"$sha","expected_head_sha":"$head","include_files":true,"include_checks":false,"include_patches":false,"verify_live":true}""")
        fun next(head: String) = json("""{"tool":"$tool","arguments":${args(head, 2)}}""")
        fun read(head: String, number: Int, file: String): JsonObject {
            val result = json("""{"head_sha":"$head","base_sha":"$sha","page":$number,"effective_per_page":1,"files":[{"filename":"$file","sha":"$sha"}],"has_more":true,"changed_file_coverage":{"source":"GITHUB_PR_FILES","head_sha":"$head","base_sha":"$sha","expected":8480,"has_more":true,"complete":false}}""")
            val inventory = requireNotNull(GitHubInventoryObservation.capture(result))
            assertFalse(inventory.toString().contains(file))
            return JsonObject(
                source() + mapOf(
                    "receipt_id" to JsonPrimitive("$head-$number"),
                    "tool" to JsonPrimitive(tool),
                    "source_head_sha" to JsonPrimitive(head),
                    "arguments" to args(head, number),
                    "inventory_observation" to inventory,
                    "result" to json("""{"observationTruncated":true,"excerpt":{"head_sha":"$head","number":2651}}"""),
                    "view" to if (number == 1) json("""{"remote_continuations":[{"call":${next(head)}}]}""") else json("{}")
                )
            )
        }
        val historical = read(old, 1, "private/first.kt")
        val refreshed = read(current, 1, "private/first.kt")
        val second = read(current, 2, "private/second.kt")
        val listed = JsonObject(
            source() + mapOf(
                "receipt_id" to JsonPrimitive("pr-list"),
                "tool" to JsonPrimitive(tool),
                "arguments" to json("""{"action":"list","state":"all","per_page":10,"verify_live":true}"""),
                "result" to json("""{"pull_requests":[{"number":2651,"state":"open","head":{"sha":"$old"}}]}""")
            )
        )
        val before = listOf(source(), listed, historical, refreshed).map { json(it.toString()) }
        val receipts = before.associateBy { it.getValue("receipt_id").toString() }
        val tools = listOf(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_pr_inspect").copy(name = tool))
        assertEquals(next(current), GitHubPaginationConformance.replacementPullPage(next(old), before))
        assertEquals(args(current, 2), GitHubTestChecklist.nextCall(task, tools, receipts, 20)?.arguments)
        assertTrue(GitHubPaginationConformance.required(task, next(old), before))
        assertFalse(GitHubPaginationConformance.advanced(next(old), before + second))
        assertTrue(GitHubPaginationConformance.advanced(next(current), before + second))
        assertFalse(GitHubPaginationConformance.required(task, next(old), before + second))
        assertTrue(GitHubPaginationConformance.required("Test all GitHub tools and complete inventory", next(old), before + second))
        assertFalse(GitHubPaginationConformance.advanced(next(current), before + read(current, 2, "private/first.kt")))
        for (invalid in listOf(
            JsonObject(refreshed + ("binding" to JsonPrimitive("other"))),
            JsonObject(refreshed + ("repository" to JsonPrimitive("owner/other"))),
            JsonObject(refreshed + ("tool" to JsonPrimitive("github_pr_inspect__other"))),
            JsonObject(refreshed + ("evidence_origin" to JsonPrimitive("CACHED"))),
            JsonObject(refreshed + ("trusted" to JsonPrimitive(false)))
        )) {
            val observations = listOf(source(), historical, invalid, second)
            assertEquals(null, GitHubPaginationConformance.replacementPullPage(next(old), observations))
            assertTrue(GitHubPaginationConformance.required(task, next(old), observations))
        }
    }

    private fun JsonObject.progress(vararg values: Pair<String, JsonElement>): JsonObject {
        val result = getValue("result").jsonObject
        return JsonObject(this + ("result" to JsonObject(result + ("pagination_progress" to JsonObject(result.getValue("pagination_progress").jsonObject + values)))))
    }

    /** The last page came from GitHub with new records, but the list moved in between. */
    @Test fun aMovingListThatEndsHereProvesItsNextPageAndNoInventory() {
        val next = recipe("branches", 2)
        val last = endsMoved(page("branches", 2))
        val observations = listOf(source(), page("branches", 1), last)
        assertFalse(GitHubPaginationConformance.advanced(next, observations))
        assertFalse(GitHubPaginationConformance.required(task, next, observations))
        assertTrue(GitHubPaginationConformance.required("Test all GitHub tools and complete inventory", next, observations))
        val summary = GitHubPaginationConformance.snapshot("github_context", "branches", observations)
        assertEquals(JsonPrimitive("NEXT_PAGE_OBSERVED"), summary["status"])
        assertEquals(JsonPrimitive(false), summary["inventory_completeness_inferred"])
        for (invalid in listOf(
            endsMoved(page("branches", 2, count = 1)),
            last.progress("cursor_repeated" to JsonPrimitive(true)),
            JsonObject(last + ("source_head_sha" to JsonPrimitive("b".repeat(40)))),
            JsonObject(last + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(last + ("error_code" to JsonPrimitive("GITHUB_PAGINATION_STALLED"))),
            JsonObject(last + ("evidence_origin" to JsonPrimitive("CACHED")))
        )) {
            assertTrue(invalid.toString(), GitHubPaginationConformance.required(task, next, listOf(source(), page("branches", 1), invalid)))
        }
    }

    private fun endsMoved(page: JsonObject): JsonObject {
        val moved = page.progress("upstream_changed_during_traversal" to JsonPrimitive(true))
        val body = moved.getValue("result").jsonObject + mapOf("traversal_state" to JsonPrimitive("SOURCE_CHANGED"), "reason" to JsonPrimitive("REMOTE_SOURCE_CHANGED"))
        return JsonObject(moved + mapOf("success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(true), "error_code" to JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE"), "result" to JsonObject(body)))
    }

    /** After five minutes the app drops the first page. The next page then stands alone. */
    @Test fun aPageThatOutlivedItsFirstPageIsReadAgainOnceAfterAFreshOne() {
        val first = page("branches", 1)
        val fresh = JsonObject(first + ("receipt_id" to JsonPrimitive("branches-1-fresh")))
        // Without saved identities nothing shows that both pages differ.
        val alone = page("branches", 2, count = 1).progress("remote_pages_observed" to JsonArray(listOf(JsonPrimitive(2))))
        val restart = requireNotNull(GitHubPaginationConformance.freshFirstPage(task, alone, listOf(first, alone)))
        assertEquals(json("""{"action":"branches","page":1,"per_page":10,"verify_live":true}"""), restart["arguments"])
        assertEquals(emptyList<JsonObject>(), GitHubPaginationConformance.reissued(task, listOf(first, alone)))
        assertEquals(listOf(recipe("branches", 2)), GitHubPaginationConformance.reissued(task, listOf(first, alone, fresh)))
        // One more attempt, whatever it brings.
        assertEquals(emptyList<JsonObject>(), GitHubPaginationConformance.reissued(task, listOf(first, alone, fresh, alone, fresh)))
        // A page that belongs to its first page needs neither.
        assertEquals(null, GitHubPaginationConformance.freshFirstPage(task, page("branches", 2), listOf(first, page("branches", 2))))
        assertEquals(null, GitHubPaginationConformance.freshFirstPage("Test all GitHub tools and complete inventory", alone, listOf(first, alone)))
    }

    /** The saved identities of both pages are proof enough. No further request is needed. */
    @Test fun differentRecordsProveAnExpiredPageWithoutANewRequest() {
        val alone = page("branches", 2).progress("remote_pages_observed" to JsonArray(listOf(JsonPrimitive(2))), "operation_id" to JsonPrimitive("later"))
        val observations = listOf(source(), page("branches", 1), alone)
        assertFalse(GitHubPaginationConformance.advanced(recipe("branches", 2), observations))
        assertFalse(GitHubPaginationConformance.required(task, recipe("branches", 2), observations))
        assertEquals(null, GitHubPaginationConformance.freshFirstPage(task, alone, observations))
    }

    @Test fun repeatedRowsForeignBindingsAndUnissuedPageNumbersCannotPass() {
        val first = page("branches", 1)
        val second = page("branches", 2)
        for (invalid in listOf(
            page("branches", 2, count = 1),
            JsonObject(second + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(second + ("success" to JsonPrimitive(false))),
            JsonObject(second + ("dispatched" to JsonPrimitive(false))),
            JsonObject(second + ("arguments" to recipe("branches", 3).getValue("arguments"))),
            JsonObject(second + ("evidence_origin" to JsonPrimitive("CACHED")))
        )) {
            assertFalse(invalid.toString(), GitHubPaginationConformance.advanced(recipe("branches", 3), listOf(first, invalid)))
        }
        assertFalse(GitHubPaginationConformance.advanced(recipe("branches", 3), listOf(first, JsonObject(first + ("observed_at_ms" to JsonPrimitive(9999))))))
    }

    /** In the recorded run two issues were filed and one check started between page one and page two. */
    @Test fun aListThatGrowsWhileItIsReadStillProvesItsNextPage() {
        fun with(receipt: JsonObject, vararg flags: Pair<String, JsonPrimitive>): JsonObject {
            val result = receipt.getValue("result").jsonObject
            return JsonObject(receipt + ("result" to JsonObject(result + ("pagination_progress" to JsonObject(result.getValue("pagination_progress").jsonObject + flags)))))
        }
        val moved = "upstream_changed_during_traversal" to JsonPrimitive(true)
        val first = page("branches", 1)
        val grown = listOf(source(), first, with(page("branches", 2), moved))
        assertTrue(GitHubPaginationConformance.advanced(recipe("branches", 3), grown))
        assertFalse(GitHubPaginationConformance.required(task, recipe("branches", 3), grown))
        assertEquals(JsonPrimitive(false), GitHubPaginationConformance.snapshot("github_context", "branches", grown)["inventory_completeness_inferred"])
        for ((issuer, child) in listOf(
            // No new record, a repeated cursor, contradictory pages, and a first page that already moved.
            first to with(page("branches", 2, count = 1), moved),
            first to with(page("branches", 2, count = 1, next = false), moved),
            first to with(page("branches", 2), moved, "cursor_repeated" to JsonPrimitive(true)),
            first to with(page("branches", 2), moved, "pagination_inconsistent" to JsonPrimitive(true)),
            with(first, moved) to page("branches", 2)
        )) {
            assertFalse(child.toString(), GitHubPaginationConformance.advanced(recipe("branches", 3), listOf(source(), issuer, child)))
        }
    }

    @Test fun anEarlierPageCannotRetroactivelyExerciseALaterIssuedContinuation() {
        val first = page("branches", 1)
        val second = page("branches", 2)
        val reordered = listOf(source(), second, first)
        assertFalse(GitHubPaginationConformance.advanced(recipe("branches", 3), reordered))
        assertEquals(0, GitHubPaginationConformance.attempts(recipe("branches", 3), reordered))
        assertTrue(GitHubPaginationConformance.required(task, recipe("branches", 3), reordered))
        val followed = reordered + JsonObject(second + ("receipt_id" to JsonPrimitive("branches-2-after-issuer")))
        assertTrue(GitHubPaginationConformance.advanced(recipe("branches", 3), followed))
        assertEquals(1, GitHubPaginationConformance.attempts(recipe("branches", 3), followed))
    }

    @Test fun repeatedFirstPagesDoNotChargeTheSameContinuationAttemptTwice() {
        val first = page("branches", 1)
        val refreshed = JsonObject(first + ("receipt_id" to JsonPrimitive("branches-1-refreshed")))
        val followed = listOf(source(), first, refreshed, page("branches", 2))
        assertTrue(GitHubPaginationConformance.advanced(recipe("branches", 3), followed))
        assertEquals(1, GitHubPaginationConformance.attempts(recipe("branches", 3), followed))
    }

    @Test fun conformancePassesAfterOneHopWithoutClaimingTheInventoryComplete() {
        val first = page("branches", 1)
        val second = page("branches", 2)
        fun report(receipts: List<JsonObject>): JsonObject {
            val records = (listOf(source()) + receipts).associateBy { it.getValue("receipt_id").toString() }
            val ids = JsonArray(receipts.map { it.getValue("receipt_id") })
            val row = json("""{"id":"github_context:branches","required":true,"status":"PASSED","fixture_state":"NOT_APPLICABLE","receipt_ids":$ids,"successful_receipt_ids":$ids,"inventory_status":"PARTIAL"}""")
            return GitHubCapabilityConformance.snapshot(task, JsonArray(listOf(row)), records, JsonArray(emptyList()), json("""{"denominator_final":true}"""), JsonArray(GitHubTestChecklist.pendingPages(records)))
                .getValue("per_operation_results").jsonArray.single().jsonObject
        }
        assertEquals(JsonPrimitive("PARTIAL"), report(listOf(first))["status"])
        val passed = report(listOf(first, second))
        assertEquals(JsonPrimitive("PASSED"), passed["status"])
        assertEquals(JsonPrimitive("PARTIAL"), passed["inventory_status"])
        assertEquals(JsonPrimitive(0), passed["required_pending_continuation_count"])
        assertEquals(JsonPrimitive(true), passed.getValue("pagination_conformance").jsonObject["continuation_exercised"])
        assertEquals(passed, report(listOf(first, second).map { json(it.toString()) }))
    }

    @Test fun onePageCollectionDoesNotInventAContinuationTest() {
        val snapshot = GitHubPaginationConformance.snapshot("github_context", "branches", listOf(page("branches", 1, next = false)))
        assertEquals(JsonPrimitive("NO_CONTINUATION_AVAILABLE"), snapshot["status"])
        assertEquals(JsonPrimitive(false), snapshot["continuation_exercised"])
        assertEquals(JsonPrimitive(false), snapshot["inventory_completeness_inferred"])
    }
}
