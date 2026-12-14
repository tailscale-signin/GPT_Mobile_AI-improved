package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExecutionStatusTest {
    private val head = "a".repeat(40)
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun page(number: Int, size: Int, id: Int, more: Boolean) = json(
        """{"trusted":true,"success":true,"observed_at_ms":1000,"tool":"github_context","arguments":{"action":"checks","commit_sha":"$head","page":$number,"per_page":$size},"result":{"commit_sha":"$head","page":$number,"per_page":$size,"checks":2,"statuses":0,"has_more":$more,"check_details":{"total_count":2,"check_runs":[{"id":$id,"status":"queued","conclusion":null,"head_sha":"$head"}]},"status_details":{"state":"pending","total_count":0,"statuses":[]}}}"""
    )

    @Test fun dispatchPageSizesAndSelectorsHaveDistinctTraversalIdentities() {
        fun args(size: Int, page: Int = 1, filter: String = "latest") = json("""{"action":"checks","commit_sha":"$head","page":$page,"per_page":$size,"filter":"$filter"}""")
        val small = GitHubInventoryQuery.arguments("github_context", args(30))
        val large = GitHubInventoryQuery.arguments("github_context", args(100))
        assertNotEquals(small, large)
        assertEquals(small, GitHubInventoryQuery.arguments("github_context", args(30, 2)))
        assertNotEquals(large, GitHubInventoryQuery.arguments("github_context", args(100, filter = "all")))
        assertEquals(JsonPrimitive(100), GitHubInventoryQuery.arguments("github_context", json("""{"action":"checks","commit_sha":"$head"}"""))["per_page"])
    }

    @Test fun aDifferentPageSizeCannotCompleteAnEarlierTraversal() {
        val mixed = linkedMapOf("first" to page(1, 30, 1, true), "foreign" to page(2, 100, 2, false))
        val pending = GitHubStatusEvidence.checks(mixed, head, 1000, null)
        assertFalse(pending.complete)
        assertEquals(1, pending.observedChecks)
        assertEquals(30, pending.perPage)
        assertEquals(2, pending.nextPage)
        mixed["matching"] = page(2, 30, 2, false)
        assertTrue(GitHubStatusEvidence.checks(mixed, head, 1000, null).complete)
    }

    @Test fun anEmptyLegacyFeedIsObservedSeparatelyFromQueuedCheckRuns() {
        val rows = linkedMapOf("first" to page(1, 100, 1, true), "last" to page(2, 100, 2, false))
        val inventory = GitHubStatusEvidence.checks(rows, head, 1000, null)
        assertEquals(mapOf("running" to 2), inventory.outcomes)
        assertEquals(JsonPrimitive("EMPTY"), inventory.row()["legacy_status_feed_state"])
        assertEquals(JsonPrimitive("COMPLETE"), inventory.row()["check_feed_state"])
        assertEquals(JsonPrimitive("NOT_REQUESTED"), inventory.row()["historical_attempt_coverage"])
    }

    @Test fun aLatePageFromAnOlderGenerationCannotCompleteTheRefreshedSnapshot() {
        fun generation(row: JsonObject, ordinal: Int) = JsonObject(row + ("execution" to json("""{"pagination_generation":{"namespace":"session","ordinal":$ordinal}}""")))
        val rows = linkedMapOf("fresh-first" to generation(page(1, 100, 1, true), 2), "old-last" to generation(page(2, 100, 2, false), 1))
        assertFalse(GitHubStatusEvidence.checks(rows, head, 1000, null).complete)
        rows["fresh-last"] = generation(page(2, 100, 2, false), 2)
        assertTrue(GitHubStatusEvidence.checks(rows, head, 1000, null).complete)
    }

    @Test fun duplicateMembershipDriftReportsTraversalRecoveryWithoutPermissionAdvice() {
        val drift = json("""{"trusted":true,"success":false,"observed_at_ms":1000,"tool":"github_context","error_code":"GITHUB_PAGINATION_INCOMPLETE","arguments":{"action":"checks","commit_sha":"$head","page":5,"per_page":100},"result":{"commit_sha":"$head","pagination_progress":{"remote_page":5,"duplicate_records_on_page":1,"contiguous_from_first_page":true,"upstream_changed_during_traversal":true}}}""")
        val rows = linkedMapOf("first" to page(1, 100, 1, true), "drift" to drift)
        val inventory = GitHubStatusEvidence.checks(rows, head, 1000, null)
        assertFalse(inventory.complete)
        assertEquals("UPSTREAM_CHANGED", inventory.traversalState)
        assertEquals("CHECK_MEMBERSHIP_CHANGED", GitHubStatusEvidence.checkBlocker(rows, head, 1000, null, inventory))
        val result = drift.getValue("result").jsonObject
        val totalChanged = JsonObject(drift + ("result" to JsonObject(result + ("pagination_progress" to JsonObject(result.getValue("pagination_progress").jsonObject + ("duplicate_records_on_page" to JsonPrimitive(0)))))))
        assertEquals("UPSTREAM_CHANGED", GitHubStatusEvidence.checks(mapOf("first" to page(1, 100, 1, true), "total-drift" to totalChanged), head, 1000, null).traversalState)
        val denied = JsonObject(drift + ("error_code" to JsonPrimitive("HTTP_403")))
        assertEquals("CHECK_ACCESS_DENIED", GitHubStatusEvidence.checkBlocker(mapOf("denied" to denied), head, 1000, null, GitHubStatusEvidence.CheckInventory()))
    }
}
