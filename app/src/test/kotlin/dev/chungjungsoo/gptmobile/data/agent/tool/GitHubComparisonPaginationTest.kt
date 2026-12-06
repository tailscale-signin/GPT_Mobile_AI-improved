package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubComparisonCoverage
import dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubComparisonPaginationTest {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)

    private fun arguments(page: Int, size: Int = 100, refresh: Boolean = false) = buildJsonObject {
        put("action", "changed_since")
        put("owner", "owner")
        put("repo", "repository")
        put("base_sha", base)
        put("commit_sha", head)
        put("page", page)
        put("per_page", size)
        if (refresh) put("verify_live", true)
    }

    private fun result(page: Int, size: Int = 100, total: Int = 327): JsonObject {
        val window = GitHubComparisonPage.window(arguments(page, size), total)
        return buildJsonObject {
            put("owner", "owner")
            put("repo", "repository")
            put("base_sha", base)
            put("head_sha", head)
            put("page", page)
            put("effective_per_page", window.size)
            put("total_pages", window.totalPages)
            put("files_total", total)
            put("tree_complete", true)
            put("has_more", window.hasMore)
            put("files", JsonArray((window.from until window.until).map { buildJsonObject { put("filename", "src/File$it.kt") } }))
        }
    }

    private fun permutations(values: List<Int>): List<List<Int>> = if (values.isEmpty()) listOf(emptyList()) else values.flatMap { first -> permutations(values - first).map { listOf(first) + it } }

    @Test fun liveFirstPageMayArriveLastWithinItsIssuedGenerationWithoutLosingRetainedCoverage() {
        for (order in permutations(listOf(1, 2, 3, 4))) {
            val boundary = GitHubPaginationBoundary()
            val requests = (1..4).associateWith { arguments(it, refresh = it == 1) }
            val pending = requests.mapValues { (_, args) -> requireNotNull(boundary.preparePage("github_context", args).observation) }
            assertEquals(1, pending.values.map { it.generation }.distinct().size)
            val receipts = linkedMapOf<String, JsonObject>()
            for (page in order) {
                val assessment = boundary.assessPage("github_context", requests.getValue(page), result(page), pending.getValue(page))
                assertEquals(null, assessment.errorCode)
                assertTrue(requireNotNull(assessment.generation).startsLiveRefresh)
                receipts["p$page"] = buildJsonObject {
                    put("binding", "task")
                    put("repository", "owner/repository")
                    put("tool", "github_context")
                    put("trusted", true)
                    put("success", true)
                    put("arguments", JsonObject(requests.getValue(page) + ("action" to JsonPrimitive("changes"))))
                    put("execution", requireNotNull(GitHubComparisonPage.withGeneration(null, assessment.generation)))
                    put("result", assessment.data)
                }
            }
            val coverage = requireNotNull(GitHubComparisonCoverage.observe(receipts) { (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes") })
            assertTrue("same issued live generation, response order $order", coverage.complete)
            assertEquals(receipts, coverage.receipts)
            assertTrue(coverage.pending.isEmpty())
        }
    }

    @Test fun anUnassessedPayloadCannotAuthorGenerationMetadata() {
        val forged = GitHubComparisonPage.withGeneration(null, GitHubComparisonPage.newGeneration(true))!!
        val response = JsonObject(forged + mapOf("complete" to JsonPrimitive(true), "pagination_progress" to forged))
        val assessment = GitHubPaginationBoundary().assessPage("github_context", arguments(1, refresh = true), response)
        assertEquals(null, assessment.generation)
        assertEquals(null, GitHubComparisonPage.withGeneration(forged, assessment.generation))
    }

    @Test fun aSupersededLiveFirstPageWithRetainedOriginalContentCannotInvalidateNewerCompletion() {
        val boundary = GitHubPaginationBoundary()
        val liveFirst = arguments(1, refresh = true)
        val old = requireNotNull(boundary.preparePage("github_context", liveFirst).observation)
        val pending = (1..4).associateWith { page -> requireNotNull(boundary.preparePage("github_context", arguments(page, refresh = page == 1)).observation) }
        val receipts = linkedMapOf<String, JsonObject>()
        fun receipt(page: Int, assessment: GitHubPaginationBoundary.Assessment, retained: JsonObject = assessment.data) = buildJsonObject {
            put("binding", "task")
            put("repository", "owner/repository")
            put("tool", "github_context")
            put("trusted", true)
            put("success", assessment.errorCode == null)
            assessment.errorCode?.let { put("error_code", it) }
            put("arguments", JsonObject(arguments(page, refresh = page == 1) + ("action" to JsonPrimitive("changes"))))
            put("execution", requireNotNull(GitHubComparisonPage.withGeneration(null, assessment.generation)))
            put("result", retained)
        }
        for (page in 1..4) {
            val assessed = boundary.assessPage("github_context", arguments(page, refresh = page == 1), result(page), pending.getValue(page))
            assertEquals(null, assessed.errorCode)
            receipts["new$page"] = receipt(page, assessed)
        }
        val stale = boundary.assessPage("github_context", liveFirst, result(1), old)
        assertEquals(JsonPrimitive("SUPERSEDED_PAGINATION_GENERATION"), stale.data["reason"])
        assertEquals(old.receiptGeneration, stale.generation)
        // EvidenceBook retains the original payload while execution records the local rejection.
        receipts["old-arrived-last"] = receipt(1, stale, retained = result(1))
        val coverage = requireNotNull(GitHubComparisonCoverage.observe(receipts) { (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes") })
        assertTrue(coverage.complete)
        assertEquals(setOf("new1", "new2", "new3", "new4"), coverage.receipts.keys)
    }

    @Test fun overLimitComparisonsRetainExactSamplesWithoutUnusableContinuations() {
        for ((total, page) in listOf(513 to 1, 1001 to 1000)) {
            val request = arguments(page, 1)
            val upstream = JsonObject(result(page, 1, total) + ("continuation" to arguments(page + 1, 1)))
            val native = requireNotNull(GitHubComparisonPage.limitResult(request, upstream))
            val boundary = GitHubPaginationBoundary()
            val observed = boundary.assessPage("github_context", request, native, boundary.preparePage("github_context", request).observation)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", observed.errorCode)
            assertEquals(upstream["files"], observed.data["files"])
            assertEquals(JsonPrimitive(1), observed.data["effective_per_page"])
            assertEquals(JsonPrimitive(false), observed.data["has_more"])
            assertEquals(JsonPrimitive(true), observed.data["upstream_has_more"])
            assertTrue(setOf("continuation", "continuation_call", "remote_continuations", "next_page").none { it in observed.data })
            val progress = observed.data.getValue("pagination_progress").jsonObject
            assertEquals(JsonPrimitive(false), progress["complete"])
            assertEquals(JsonPrimitive(true), progress["coverage_limit_reached"])
            assertEquals(JsonPrimitive(512), progress["coverage_page_limit"])
            assertEquals(JsonPrimitive(2), progress["minimum_per_page"])
            assertEquals(JsonPrimitive(false), progress["upstream_changed_during_traversal"])
            assertFalse("first_unobserved_page" in progress)
            val publicRequest = JsonObject(request + ("action" to JsonPrimitive("changes")))
            val envelope = GitHubComparisonPage.failureEnvelope(publicRequest, observed.data, "github_context__selected")
            val proposal = envelope.getValue("correction_call").jsonObject
            assertEquals(JsonPrimitive("github_context__selected"), proposal["tool"])
            assertEquals(JsonObject(publicRequest + mapOf("page" to JsonPrimitive(1), "per_page" to JsonPrimitive(2))), proposal["arguments"])
        }
    }

    @Test fun anExplicitLargerPageRestartCompletesTheSamePinnedComparison() {
        for (total in listOf(513, 1001)) {
            val boundary = GitHubPaginationBoundary()
            val first = arguments(1, 1)
            val rejected = boundary.assessPage("github_context", first, result(1, 1, total), boundary.preparePage("github_context", first).observation)
            val proposal = requireNotNull(GitHubComparisonPage.restartArguments(first, rejected.data))
            assertEquals(JsonPrimitive(base), proposal["base_sha"])
            assertEquals(JsonPrimitive(head), proposal["commit_sha"])
            var rows = 0
            var last: GitHubPaginationBoundary.Assessment? = null
            for (page in 1..((total + 1) / 2)) {
                val request = arguments(page, 2)
                last = boundary.assessPage("github_context", request, result(page, 2, total), boundary.preparePage("github_context", request).observation)
                assertEquals(null, last.errorCode)
                rows += (last.data.getValue("files") as JsonArray).size
            }
            assertEquals(total, rows)
            val progress = requireNotNull(last).data.getValue("pagination_progress").jsonObject
            assertEquals(JsonPrimitive(true), progress["complete"])
            assertEquals(JsonPrimitive(total), progress["unique_records_observed"])
            assertEquals(JsonPrimitive(false), progress["upstream_changed_during_traversal"])
        }
    }

    @Test fun comparisonsBeyondTheMaximumPageSizeOfferNoFabricatedRestart() {
        val request = arguments(1, 100)
        val source = result(1, 100, 51201)
        val boundary = GitHubPaginationBoundary()
        val observed = boundary.assessPage("github_context", request, source, boundary.preparePage("github_context", request).observation)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", observed.errorCode)
        assertEquals(source["files"], observed.data["files"])
        assertEquals(JsonPrimitive(false), observed.data["has_more"])
        assertFalse("minimum_per_page" in observed.data.getValue("pagination_progress").jsonObject)
        assertEquals(null, GitHubComparisonPage.restartArguments(request, observed.data))
        val envelope = GitHubComparisonPage.failureEnvelope(request, observed.data, "github_context__selected")
        assertFalse("correction_call" in envelope)
        assertTrue(setOf("continuation", "continuation_call", "remote_continuations", "next_page").none { it in envelope })
    }

    @Test fun aUsablePageSizeDoesNotQualifyAnIncompleteOrChangedTree() {
        for (changed in listOf(false, true)) {
            val boundary = GitHubPaginationBoundary()
            var last: GitHubPaginationBoundary.Assessment? = null
            for (page in 1..257) {
                val request = arguments(page, 2)
                val source = JsonObject(
                    result(page, 2, 513) + if (page != 1) {
                        emptyMap()
                    } else if (changed) {
                        mapOf("pagination_progress" to buildJsonObject { put("upstream_changed_during_traversal", true) })
                    } else {
                        mapOf("tree_complete" to JsonPrimitive(false))
                    }
                )
                last = boundary.assessPage("github_context", request, source, boundary.preparePage("github_context", request).observation)
            }
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", requireNotNull(last).errorCode)
            assertEquals(JsonPrimitive(false), last.data.getValue("pagination_progress").jsonObject["complete"])
            assertEquals(JsonPrimitive(changed), last.data.getValue("pagination_progress").jsonObject["upstream_changed_during_traversal"])
        }
    }

    @Test fun capEvictionDoesNotClaimTheImmutableSourceChanged() {
        val boundary = GitHubPaginationBoundary()
        var last: GitHubPaginationBoundary.Assessment? = null
        for (page in 1..513) {
            val request = arguments(page, 1)
            last = boundary.assessPage("github_context", request, result(page, 1, 513), boundary.preparePage("github_context", request).observation)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", last.errorCode)
        }
        val progress = requireNotNull(last).data.getValue("pagination_progress").jsonObject
        assertEquals(512, (progress.getValue("remote_pages_observed") as JsonArray).size)
        assertEquals(JsonPrimitive(false), progress["upstream_changed_during_traversal"])
        assertEquals(JsonPrimitive(false), progress["complete"])
        val changed = JsonObject(result(513, 1, 513) + ("files" to JsonArray(listOf(buildJsonObject { put("filename", "changed.kt") }))))
        val request = arguments(513, 1)
        val observed = boundary.assessPage("github_context", request, changed, boundary.preparePage("github_context", request).observation)
        assertEquals(JsonPrimitive(true), observed.data.getValue("pagination_progress").jsonObject["upstream_changed_during_traversal"])
        assertEquals(JsonPrimitive(false), observed.data["complete"])
    }

    @Test fun allResponseOrdersCompleteWithoutTransientFailuresOrTerminalRereads() {
        for (order in permutations(listOf(1, 2, 3, 4))) {
            val boundary = GitHubPaginationBoundary()
            val pending = (1..4).associateWith { page ->
                val dispatch = boundary.preparePage("github_context", arguments(page))
                assertEquals(null, dispatch.completedPage)
                dispatch.observation
            }
            for ((index, page) in order.withIndex()) {
                val observed = boundary.assessPage("github_context", arguments(page), result(page), pending[page])
                assertEquals("arrival order $order", null, observed.errorCode)
                val progress = observed.data.getValue("pagination_progress").jsonObject
                assertEquals("arrival order $order", JsonPrimitive(index == order.lastIndex), progress["complete"])
                if (index == order.lastIndex) {
                    assertEquals(JsonPrimitive(327), progress["unique_records_observed"])
                    assertEquals(JsonPrimitive(4), progress["terminal_page"])
                    assertEquals(JsonPrimitive(true), progress["contiguous_from_first_page"])
                    assertEquals(JsonPrimitive(false), observed.data["has_more"])
                    assertFalse("continuation" in observed.data)
                }
            }
            assertEquals(null, boundary.completionError("github_context", arguments(5)))
            assertEquals(4, boundary.completedPage("github_context", arguments(5)))
        }
    }

    @Test fun extraEmptyPageCannotMoveTheTerminalBoundaryOrLoseCompletedCoverage() {
        for (order in permutations(listOf(1, 2, 3, 4, 5))) {
            val boundary = GitHubPaginationBoundary()
            val pending = (1..5).associateWith { page -> boundary.preparePage("github_context", arguments(page)).observation }
            var last: GitHubPaginationBoundary.Assessment? = null
            for (page in order) {
                last = boundary.assessPage("github_context", arguments(page), result(page), pending[page])
                assertEquals("arrival order $order", null, last.errorCode)
            }
            val progress = requireNotNull(last).data.getValue("pagination_progress").jsonObject
            assertEquals(JsonPrimitive(true), progress["complete"])
            assertEquals(JsonPrimitive(4), progress["terminal_page"])
            assertEquals(JsonPrimitive(327), progress["unique_records_observed"])
            assertEquals(null, boundary.completionError("github_context", arguments(6)))
        }
    }

    @Test fun terminalComparisonGapRecoveryRetainsBothRevisionsAndExactPageSize() {
        val boundary = GitHubPaginationBoundary()
        for (page in listOf(1, 2, 5)) boundary.assessPage("github_context", arguments(page), result(page, total = 2227))
        val missing = boundary.assessPage("github_context", arguments(23), result(23, total = 2227))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missing.errorCode)
        val publicArgs = JsonObject(arguments(23) + ("action" to JsonPrimitive("changes")))
        val correction = requireNotNull(GitHubComparisonPage.gapArguments(publicArgs, missing.data, JsonPrimitive(3)))
        assertEquals(JsonPrimitive(base), correction["base_sha"])
        assertEquals(JsonPrimitive(head), correction["commit_sha"])
        assertEquals(JsonPrimitive(100), correction["per_page"])
        assertEquals(JsonPrimitive(3), correction["page"])
        assertEquals(null, GitHubComparisonPage.gapArguments(publicArgs, missing.data, JsonPrimitive(4)))
        assertEquals(null, GitHubComparisonPage.gapArguments(JsonObject(publicArgs + ("commit_sha" to JsonPrimitive("c".repeat(40)))), missing.data, JsonPrimitive(3)))
        val receipt = buildJsonObject {
            put("binding", "task")
            put("repository", "owner/repository")
            put("tool", "github_context")
            put("trusted", true)
            put("success", false)
            put("error_code", "GITHUB_PAGINATION_INCOMPLETE")
            put("arguments", publicArgs)
            put(
                "result",
                JsonObject(
                    missing.data + (
                        "correction_call" to buildJsonObject {
                            put("tool", "github_context")
                            put("arguments", correction)
                        }
                        )
                )
            )
        }
        assertEquals(listOf(correction), dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist.issuedPages(receipt).map { it["arguments"] })

        // A resumed task may have lost every earlier successful receipt but
        // retained this exact incomplete page and its authorized repair.
        val retained = mapOf("terminal-gap" to receipt)
        fun coverage(rows: Map<String, JsonObject>) = GitHubComparisonCoverage.observe(rows) {
            (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes")
        }
        val recovery = requireNotNull(coverage(retained))
        assertFalse(recovery.complete)
        assertEquals(retained.keys, recovery.receipts.keys)
        assertEquals(listOf(correction), recovery.pending.map { it["arguments"] })
        val body = receipt.getValue("result").jsonObject
        val altered = JsonObject(
            body + (
                "correction_call" to buildJsonObject {
                    put("tool", "github_context")
                    put("arguments", JsonObject(correction + ("commit_sha" to JsonPrimitive("c".repeat(40)))))
                }
                )
        )
        assertEquals(null, coverage(mapOf("foreign-gap" to JsonObject(receipt + ("result" to altered)))))
        assertEquals(null, coverage(mapOf("shared-gap" to JsonObject(receipt + ("shared_result" to JsonPrimitive(true))))))
        assertEquals(null, coverage(mapOf("untrusted-gap" to JsonObject(receipt + ("trusted" to JsonPrimitive(false))))))
    }

    @Test fun lostComparisonRecipeReconstructsOnlyFromDirectMatchingNativeGeneration() {
        val boundary = GitHubPaginationBoundary()
        for (page in listOf(1, 2, 5)) boundary.assessPage("github_context", arguments(page), result(page, total = 2227))
        val missing = boundary.assessPage("github_context", arguments(23), result(23, total = 2227))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missing.errorCode)
        val publicArgs = JsonObject(arguments(23) + ("action" to JsonPrimitive("changes")))
        val expected = requireNotNull(GitHubComparisonPage.gapArguments(publicArgs, missing.data, JsonPrimitive(3)))
        val body = JsonObject(missing.data - "correction_call")
        val receipt = buildJsonObject {
            put("binding", "task")
            put("repository", "owner/repository")
            put("tool", "github_context")
            put("trusted", true)
            put("success", false)
            put("error_code", "GITHUB_PAGINATION_INCOMPLETE")
            put("arguments", publicArgs)
            put("execution", requireNotNull(GitHubComparisonPage.withGeneration(null, missing.generation)))
            put("result", body)
        }
        fun pages(row: JsonObject) = dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist.issuedPages(row)
        assertEquals(listOf(expected), pages(receipt).map { it["arguments"] })
        val coverage = requireNotNull(
            GitHubComparisonCoverage.observe(mapOf("gap" to receipt)) {
                (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes")
            }
        )
        assertFalse(coverage.complete)
        assertEquals(listOf(expected), coverage.pending.map { it["arguments"] })
        val wrongGeneration = requireNotNull(GitHubComparisonPage.withGeneration(null, GitHubComparisonPage.newGeneration(false)))
        val alteredRecipe = buildJsonObject {
            put("tool", "github_context")
            put("arguments", JsonObject(expected + ("commit_sha" to JsonPrimitive("c".repeat(40)))))
        }
        val controls = listOf(
            JsonObject(receipt - "execution"),
            JsonObject(receipt + ("execution" to wrongGeneration)),
            JsonObject(receipt + ("repository" to JsonPrimitive("foreign/repository"))),
            JsonObject(receipt + ("shared_result" to JsonPrimitive(true))),
            JsonObject(receipt + ("source_observation_receipt_id" to JsonPrimitive("foreign"))),
            JsonObject(receipt + ("trusted" to JsonPrimitive(false))),
            JsonObject(receipt + ("result" to JsonObject(body + ("correction_call" to alteredRecipe)))),
            JsonObject(receipt + ("result" to JsonObject(body + ("files" to JsonArray(emptyList())))))
        )
        controls.forEach { assertTrue(pages(it).isEmpty()) }
        val malformedSelectors = listOf(
            "page" to JsonPrimitive("23"),
            "per_page" to JsonPrimitive("100"),
            "per_page" to JsonPrimitive(0),
            "per_page" to JsonPrimitive(101),
            "base_sha" to JsonPrimitive(123),
            "commit_sha" to JsonPrimitive(""),
            "ref" to JsonPrimitive(false),
            "branch" to JsonObject(emptyMap())
        )
        for ((key, value) in malformedSelectors) {
            val invalid = JsonObject(publicArgs + (key to value))
            assertEquals(null, GitHubComparisonPage.gapArguments(invalid, missing.data, JsonPrimitive(3)))
            assertTrue(pages(JsonObject(receipt + ("arguments" to invalid))).isEmpty())
        }
        // Legitimate symbolic aliases can resolve to the observed immutable pair.
        val symbolic = JsonObject(publicArgs - setOf("base_sha", "commit_sha") + mapOf("base" to JsonPrimitive("main"), "ref" to JsonPrimitive("feature")))
        assertEquals(expected, GitHubComparisonPage.gapArguments(symbolic, missing.data, JsonPrimitive(3)))
        val legacySize = JsonObject(publicArgs + ("per_page" to JsonPrimitive(50)))
        assertEquals(expected, GitHubComparisonPage.gapArguments(legacySize, missing.data, JsonPrimitive(3)))
    }

    @Test fun aLateUnscheduledGapClearsThePriorIncompleteTerminalState() {
        val boundary = GitHubPaginationBoundary()
        boundary.assessPage("github_context", arguments(1), result(1))
        boundary.assessPage("github_context", arguments(2), result(2))
        val missing = boundary.assessPage("github_context", arguments(4), result(4))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missing.errorCode)
        assertEquals(JsonPrimitive(3), missing.data.getValue("pagination_progress").jsonObject["first_unobserved_page"])
        val repaired = boundary.assessPage("github_context", arguments(3), result(3))
        assertEquals(null, repaired.errorCode)
        assertEquals(JsonPrimitive(true), repaired.data.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(null, boundary.completionError("github_context", arguments(5)))
    }

    @Test fun duplicatePinnedFirstPagePreservesCompletionAndExplicitRefreshRevokesOldRequests() {
        val boundary = GitHubPaginationBoundary()
        for (page in 1..4) boundary.assessPage("github_context", arguments(page), result(page))
        assertEquals(null, boundary.completedPage("github_context", arguments(1)))
        val repeated = boundary.assessPage("github_context", arguments(1), result(1), boundary.beginPage("github_context", arguments(1)))
        assertEquals(JsonPrimitive(true), repeated.data.getValue("pagination_progress").jsonObject["complete"])
        val old = boundary.beginPage("github_context", arguments(2))
        val fresh = arguments(1, refresh = true)
        boundary.completedPage("github_context", fresh)
        val refreshed = boundary.assessPage("github_context", fresh, result(1), boundary.beginPage("github_context", fresh))
        assertEquals(JsonPrimitive(false), refreshed.data.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(JsonPrimitive(100), refreshed.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        val stale = boundary.assessPage("github_context", arguments(2), result(2), old)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", stale.errorCode)
        assertEquals(JsonPrimitive("SUPERSEDED_PAGINATION_GENERATION"), stale.data["reason"])
        assertFalse("files" in stale.data)
        for (page in 2..4) {
            val observed = boundary.assessPage("github_context", arguments(page), result(page), boundary.beginPage("github_context", arguments(page)))
            assertEquals(JsonPrimitive(page == 4), observed.data.getValue("pagination_progress").jsonObject["complete"])
        }
    }

    @Test fun cancelledGapDoesNotPretendThatItsResponseIsStillInFlight() {
        val boundary = GitHubPaginationBoundary()
        val pending = (1..4).associateWith { boundary.beginPage("github_context", arguments(it)) }
        boundary.assessPage("github_context", arguments(1), result(1), pending[1])
        boundary.assessPage("github_context", arguments(2), result(2), pending[2])
        boundary.cancelPage(pending[3])
        val observed = boundary.assessPage("github_context", arguments(4), result(4), pending[4])
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", observed.errorCode)
        assertEquals(JsonPrimitive(3), observed.data.getValue("pagination_progress").jsonObject["first_unobserved_page"])
    }

    @Test fun pageSizesAndImmutablePairsCannotBorrowAnotherTraversal() {
        val boundary = GitHubPaginationBoundary()
        for (page in 1..4) boundary.assessPage("github_context", arguments(page), result(page))
        val small = boundary.assessPage("github_context", arguments(1, 50), result(1, 50))
        assertEquals(JsonPrimitive(50), small.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(JsonPrimitive(false), small.data.getValue("pagination_progress").jsonObject["complete"])
        for (page in 2..7) {
            val observed = boundary.assessPage("github_context", arguments(page, 50), result(page, 50))
            assertEquals(JsonPrimitive(page == 7), observed.data.getValue("pagination_progress").jsonObject["complete"])
        }
        val foreign = JsonObject(arguments(4) + ("commit_sha" to JsonPrimitive("c".repeat(40))))
        val foreignResult = JsonObject(result(4) + ("head_sha" to JsonPrimitive("c".repeat(40))))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", boundary.assessPage("github_context", foreign, foreignResult).errorCode)
    }

    @Test fun freshDispatchInvalidatesOlderRefreshAndResolvedAliases() {
        val boundary = GitHubPaginationBoundary()
        val symbolic = JsonObject(arguments(1) + ("base_sha" to JsonPrimitive("main")))
        val first = boundary.preparePage("github_context", symbolic).observation
        boundary.assessPage("github_context", symbolic, result(1), first)
        val oldContinuation = boundary.preparePage("github_context", arguments(2)).observation
        val refresh = arguments(1, refresh = true)
        val olderRefresh = boundary.preparePage("github_context", refresh).observation
        val fresh = boundary.preparePage("github_context", refresh).observation
        for ((args, token) in listOf(arguments(2) to oldContinuation, refresh to olderRefresh)) {
            val stale = boundary.assessPage("github_context", args, result(if (args == refresh) 1 else 2), token)
            assertEquals(JsonPrimitive("SUPERSEDED_PAGINATION_GENERATION"), stale.data["reason"])
            assertFalse("files" in stale.data)
        }
        val observed = boundary.assessPage("github_context", refresh, result(1), fresh)
        assertEquals(null, observed.errorCode)
        assertEquals(JsonPrimitive(100), observed.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        val alias = boundary.preparePage("github_context", symbolic).observation
        assertEquals(JsonPrimitive("SUPERSEDED_PAGINATION_GENERATION"), boundary.assessPage("github_context", refresh, result(1), fresh).data["reason"])
        assertEquals(null, boundary.assessPage("github_context", symbolic, result(1), alias).errorCode)
    }

    @Test fun expiredPendingResponsesCannotJoinFreshCoverage() {
        var time = 0L
        val boundary = GitHubPaginationBoundary { time }
        val old = boundary.preparePage("github_context", arguments(2)).observation
        time = 300_000_000_001L
        val fresh = boundary.preparePage("github_context", arguments(1)).observation
        assertEquals(JsonPrimitive("SUPERSEDED_PAGINATION_GENERATION"), boundary.assessPage("github_context", arguments(2), result(2), old).data["reason"])
        val observed = boundary.assessPage("github_context", arguments(1), result(1), fresh)
        assertEquals(null, observed.errorCode)
        assertEquals(JsonPrimitive(100), observed.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun recoveredExplicitHeadAndOriginalImplicitHeadShareOnlyTheObservedPinnedComparison() {
        val boundary = GitHubPaginationBoundary()
        val receipts = linkedMapOf<String, JsonObject>()
        for (page in 1..4) {
            val args = arguments(page)
            val observed = boundary.assessPage("github_context", args, result(page))
            val publicArgs = JsonObject(args + ("action" to JsonPrimitive("changes")))
            val request = if (page < 3) JsonObject(publicArgs - "commit_sha") else publicArgs
            receipts["p$page"] = buildJsonObject {
                put("binding", "task")
                put("repository", "owner/repository")
                put("tool", "github_context")
                put("trusted", true)
                put("success", true)
                put("arguments", request)
                put("result", observed.data)
            }
        }
        val coverage = requireNotNull(GitHubComparisonCoverage.observe(receipts) { (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes") })
        assertTrue(coverage.complete)
        assertEquals(receipts.keys, coverage.receipts.keys)
        val terminal = receipts.getValue("p4")
        val changed = JsonObject(terminal + ("result" to JsonObject((terminal["result"] as JsonObject) + ("head_sha" to JsonPrimitive("c".repeat(40))))))
        val foreign = requireNotNull(GitHubComparisonCoverage.observe(receipts + ("p4" to changed)) { (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes") })
        assertFalse(foreign.complete)
    }

    @Test fun retainedCoverageAcceptsLateAggregateCompletionWithoutRelabelingFailedPages() {
        for (order in permutations(listOf(1, 2, 3, 4))) {
            val boundary = GitHubPaginationBoundary()
            val receipts = linkedMapOf<String, JsonObject>()
            for (page in order) {
                val args = arguments(page)
                val publicArgs = JsonObject(args + ("action" to JsonPrimitive("changes")))
                val withContinuation = JsonObject(
                    result(page) + if (page < 4) {
                        mapOf(
                            "continuation_call" to buildJsonObject {
                                put("tool", "github_context")
                                put("arguments", JsonObject(arguments(page + 1) + ("action" to JsonPrimitive("changes"))))
                            }
                        )
                    } else {
                        emptyMap()
                    }
                )
                val assessment = boundary.assessPage("github_context", args, withContinuation)
                receipts["p$page"] = buildJsonObject {
                    put("binding", "task")
                    put("repository", "owner/repository")
                    put("tool", "github_context")
                    put("trusted", true)
                    put("success", assessment.errorCode == null)
                    assessment.errorCode?.let { put("error_code", it) }
                    put("arguments", publicArgs)
                    put("result", assessment.data)
                }
            }
            val coverage = requireNotNull(GitHubComparisonCoverage.observe(receipts) { (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes") })
            assertTrue("arrival order $order", coverage.complete)
            assertTrue("arrival order $order", coverage.pending.isEmpty())
            assertEquals(receipts, coverage.receipts)
        }
    }

    @Test fun malformedRetainedGapPageCannotQualifyAnOtherwiseCompleteComparison() {
        val boundary = GitHubPaginationBoundary()
        val receipts = linkedMapOf<String, JsonObject>()
        for (page in listOf(4, 1, 2, 3)) {
            val args = arguments(page)
            val assessed = boundary.assessPage("github_context", args, result(page))
            receipts["p$page"] = buildJsonObject {
                put("binding", "task")
                put("repository", "owner/repository")
                put("tool", "github_context")
                put("trusted", true)
                put("success", assessed.errorCode == null)
                assessed.errorCode?.let { put("error_code", it) }
                put("arguments", JsonObject(args + ("action" to JsonPrimitive("changes"))))
                put("result", assessed.data)
            }
        }
        fun complete(rows: Map<String, JsonObject>) = GitHubComparisonCoverage.observe(rows) {
            (it["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("changes")
        }?.complete == true
        assertTrue(complete(receipts))
        val terminal = receipts.getValue("p4")
        val body = terminal.getValue("result").jsonObject
        assertEquals(JsonPrimitive("PAGINATION_CONTINUATION_OMITTED"), body["reason"])
        val progress = body.getValue("pagination_progress").jsonObject
        for (invalid in listOf(
            JsonObject(body + ("tree_complete" to JsonPrimitive(false))),
            JsonObject(body + ("upstream_has_more" to JsonPrimitive(true))),
            JsonObject(body + ("files" to JsonArray(emptyList()))),
            JsonObject(body + ("pagination_progress" to JsonObject(progress + ("first_unobserved_page" to JsonPrimitive(4)))))
        )) {
            assertFalse(complete(receipts + ("p4" to JsonObject(terminal + ("result" to invalid)))))
        }
    }

    @Test fun aTruncatedEarlierTreeAndRowsBeyondAnObservedEndRemainUnqualified() {
        val boundary = GitHubPaginationBoundary()
        boundary.assessPage("github_context", arguments(1), JsonObject(result(1) + ("tree_complete" to JsonPrimitive(false))))
        for (page in 2..3) boundary.assessPage("github_context", arguments(page), result(page))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", boundary.assessPage("github_context", arguments(4), result(4)).errorCode)
        val extra = JsonObject(result(5) + ("files" to JsonArray(listOf(buildJsonObject { put("filename", "unexpected.kt") }))))
        val changed = boundary.assessPage("github_context", arguments(5), extra)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", changed.errorCode)
        assertEquals(JsonPrimitive(true), changed.data.getValue("pagination_progress").jsonObject["upstream_changed_during_traversal"])
        assertTrue(changed.data["complete"] == JsonPrimitive(false))
    }
}
