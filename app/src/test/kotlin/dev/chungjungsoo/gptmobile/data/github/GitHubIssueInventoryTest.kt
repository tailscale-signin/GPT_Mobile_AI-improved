package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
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

class GitHubIssueInventoryTest {
    private val repository = "owner/repo"
    private val updated = "2026-12-12T15:00:00Z"
    private fun issue(number: Int, body: String? = null, priority: String = "P2") = buildJsonObject {
        put("id", number + 100)
        put("number", number)
        put("title", "Issue $number")
        put("state", "open")
        put("updated_at", updated)
        put("labels", JsonArray(listOf(JsonPrimitive(priority))))
        body?.let { put("body", it) }
    }
    private fun args(page: Int = 1, after: String? = null, state: String = "open", perPage: Int = 30) = buildJsonObject {
        put("action", "list_issues")
        put("page", page)
        put("state", state)
        put("per_page", perPage)
        put("sort", "created")
        put("direction", "asc")
        after?.let { put("after", it) }
    }
    private fun page(items: List<JsonObject>, page: Int = 1, more: Boolean = false, total: Int? = null, next: String? = null, perPage: Int = 30) = buildJsonObject {
        put("items", JsonArray(items))
        put("page", page)
        put("per_page", perPage)
        put("returned", items.size)
        put("resource_type", "issue")
        put("has_more", more)
        put("traversal_state", if (more) "MORE" else "COMPLETE")
        total?.let { put("total_count", it) }
        if (more) put("continuation", args(page + 1, next, perPage = perPage))
    }

    @Test fun pagesAccumulateAcrossRestartAndOnlyCompleteScanPublishesMembership() = runBlocking {
        val directory = Files.createTempDirectory("issue-inventory").toFile()
        try {
            val first = GitHubIssueInventory(GitHubRepositoryStateStore(directory), "account-connection-task") { 1000L }
            val pending = first.observe(repository, args(), page(listOf(issue(1)), more = true, total = 2, next = "cursor"))
            assertEquals(JsonPrimitive(false), pending["inventory_complete"])
            assertEquals(JsonPrimitive(1), pending["refresh_observed_issue_count"])
            val restored = GitHubIssueInventory(GitHubRepositoryStateStore(directory), "account-connection-task") { 2000L }
            val completed = restored.observe(repository, args(2, "cursor"), page(listOf(issue(2)), 2, total = 2))
            assertEquals(JsonPrimitive("REFRESH_COMPLETE"), completed["outcome"])
            assertEquals(JsonPrimitive(2), completed["retained_issue_count"])
            assertEquals(JsonPrimitive(2000L), completed["last_complete_scan_received_at_ms"])
            val queue = completed.getValue("triage_queue").jsonObject
            assertEquals(JsonPrimitive("COMPLETE_RETAINED_SCAN"), queue["scope"])
            assertTrue(queue.getValue("reported_priority_order").jsonArray.all { it.jsonObject["readiness"] == JsonPrimitive("DETAIL_READ_REQUIRED") })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun partialRefreshCannotErasePriorCohortAndCompleteRefreshReportsAbsenceWithoutClosure() = runBlocking {
        val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
        inventory.observe(repository, args(), page(listOf(issue(1), issue(2))))
        val pending = inventory.observe(repository, args(), page(listOf(issue(2)), more = true, next = "next"))
        assertEquals(JsonPrimitive(2), pending["retained_issue_count"])
        val complete = inventory.observe(repository, args(2, "next"), page(listOf(issue(3)), 2))
        assertEquals(JsonArray(listOf(JsonPrimitive(1))), complete["absent_from_refreshed_query"])
        assertEquals(JsonArray(listOf(JsonPrimitive(3))), complete["added_issue_numbers"])
        assertEquals(JsonPrimitive(false), complete["absence_proves_closed_or_deleted"])
        assertEquals(JsonPrimitive(true), complete["fresh_read_required_before_mutation"])
    }

    @Test fun cursorFilterAndAccountChangesCannotBorrowAPreviousPage() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val inventory = GitHubIssueInventory(store, "account-one")
        inventory.observe(repository, args(), page(listOf(issue(1)), more = true, next = "cursor"))
        val wrongCursor = inventory.observe(repository, args(2, "foreign"), page(listOf(issue(2)), 2))
        assertEquals(JsonPrimitive("PAGE_REJECTED"), wrongCursor["outcome"])
        val foreign = GitHubIssueInventory(store, "account-two").observe(repository, args(2, "cursor"), page(listOf(issue(2)), 2))
        assertEquals(JsonPrimitive(false), foreign["inventory_complete"])
        val completed = inventory.observe(repository, args(2, "cursor"), page(listOf(issue(2)), 2))
        assertEquals(JsonPrimitive(2), completed["retained_issue_count"])
        val filtered = inventory.observe(repository, args(2, "cursor", state = "all"), page(listOf(issue(2)), 2))
        assertEquals(JsonPrimitive(false), filtered["inventory_complete"])
    }

    @Test fun changedTotalsDuplicatesAndTruncatedPagesPreserveKnownInventory() = runBlocking {
        for (bad in listOf(
            page(listOf(issue(2)), 2, total = 3),
            page(listOf(issue(1)), 2, total = 2),
            page(listOf(JsonObject(issue(2) + ("state" to JsonPrimitive("closed")))), 2, total = 2),
            JsonObject(page(listOf(issue(2)), 2, total = 2) + ("truncated" to JsonPrimitive(true)))
        )) {
            val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
            inventory.observe(repository, args(), page(listOf(issue(9))))
            inventory.observe(repository, args(), page(listOf(issue(1)), more = true, total = 2, next = "cursor"))
            val result = inventory.observe(repository, args(2, "cursor"), bad)
            assertEquals(JsonPrimitive(1), result["retained_issue_count"])
            assertEquals(JsonPrimitive(true), result["refresh_in_progress"])
        }
    }

    @Test fun repeatedPagesAreIdempotentAndCannotDuplicateMembership() = runBlocking {
        val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
        inventory.observe(repository, args(), page(listOf(issue(1)), more = true, next = "c2"))
        val second = page(listOf(issue(2)), 2, more = true, next = "c3")
        inventory.observe(repository, args(2, "c2"), second)
        val replayedFirst = inventory.observe(repository, args(), page(listOf(issue(1)), more = true, next = "c2"))
        assertEquals(JsonPrimitive("PAGE_ALREADY_RETAINED"), replayedFirst["outcome"])
        assertEquals(JsonPrimitive(2), replayedFirst["refresh_observed_issue_count"])
        val repeated = inventory.observe(repository, args(2, "c2"), second)
        assertEquals(JsonPrimitive("PAGE_ALREADY_RETAINED"), repeated["outcome"])
        assertEquals(JsonPrimitive(2), repeated["refresh_observed_issue_count"])
        val complete = inventory.observe(repository, args(3, "c3"), page(listOf(issue(3)), 3))
        assertEquals(JsonPrimitive(3), complete["retained_issue_count"])
    }

    @Test fun exactRevisionDetailsJoinFailureAndDependencySignalsAcrossPages() = runBlocking {
        val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
        inventory.observe(repository, args(), page(listOf(issue(1, priority = "P0")), more = true, next = "next"))
        inventory.observe(repository, args(2, "next"), page(listOf(issue(2)), 2))
        inventory.detail(repository, issue(1, "Error code: SOURCE_MISSING\nDepends on #2", "P0"))
        val result = requireNotNull(inventory.detail(repository, issue(2, "Error code: SOURCE_MISSING")))
        val queue = result.getValue("triage_queue").jsonObject
        val candidates = queue.getValue("shared_failure_candidates").jsonArray.single().jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), candidates["issue_numbers"])
        assertEquals(JsonPrimitive(false), candidates["same_root_cause_verified"])
        val priority = queue.getValue("reported_priority_order").jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive(2), priority.first()["issue_number"])
        assertEquals(JsonPrimitive("DEPENDENCY_REVIEW_REQUIRED"), priority.last()["readiness"])
    }

    private fun bodyObserved(result: JsonObject): Boolean =
        result.getValue("triage_queue").jsonObject.getValue("reported_priority_order").jsonArray.single().jsonObject["body_observed"] == JsonPrimitive(true)

    @Test fun unchangedHeaderRetainsEnrichedSignalsAfterRestartWithoutPublishingTheBody() = runBlocking {
        val directory = Files.createTempDirectory("issue-refresh").toFile()
        try {
            val before = GitHubIssueInventory(GitHubRepositoryStateStore(directory), "same-account")
            val listed = issue(1)
            before.observe(repository, args(), page(listOf(listed)))
            val detailed = JsonObject(
                issue(1, "Private reproduction steps") +
                    ("labels" to JsonArray(listOf(buildJsonObject { put("name", "P2") })))
            )
            assertTrue(bodyObserved(requireNotNull(before.detail(repository, detailed))))
            val after = GitHubIssueInventory(GitHubRepositoryStateStore(directory), "same-account")
            val refreshed = after.observe(repository, args(), page(listOf(listed)))
            assertTrue(bodyObserved(refreshed))
            assertEquals(JsonArray(emptyList()), refreshed["changed_issue_numbers"])
            assertFalse(refreshed.toString().contains("Private reproduction steps"))
            assertFalse(refreshed.toString().contains("body_sha256"))
            assertEquals(JsonPrimitive(true), refreshed["fresh_read_required_before_mutation"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun editedOrIncompleteHeadersDoNotInheritOldDetailSignals() = runBlocking {
        val listed = issue(1)
        val variants = listOf(
            issue(1, priority = "P1"),
            JsonObject(listed - "labels"),
            JsonObject(listed + ("labels_truncated" to JsonPrimitive(true))),
            JsonObject(listed + ("id" to JsonPrimitive(99))),
            JsonObject(listed + ("title" to JsonPrimitive("Revised title"))),
            JsonObject(listed + ("updated_at" to JsonPrimitive("2026-12-13T16:00:00Z")))
        )
        for (changed in variants) {
            val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
            inventory.observe(repository, args(), page(listOf(listed)))
            inventory.detail(repository, issue(1, "Retained report"))
            val refreshed = inventory.observe(repository, args(), page(listOf(changed)))
            assertFalse(bodyObserved(refreshed))
            assertEquals(JsonArray(listOf(JsonPrimitive(1))), refreshed["changed_issue_numbers"])
        }
    }

    @Test fun bodyEditsWithTheSameTimestampAndTriageStillInvalidateTheSnapshot() = runBlocking {
        val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
        inventory.observe(repository, args(), page(listOf(issue(1, "First report"))))
        val revised = inventory.observe(repository, args(), page(listOf(issue(1, "Second report"))))
        assertEquals(JsonArray(listOf(JsonPrimitive(1))), revised["changed_issue_numbers"])
        val same = inventory.observe(repository, args(), page(listOf(issue(1, "Second report"))))
        assertEquals(JsonArray(emptyList()), same["changed_issue_numbers"])
    }

    @Test fun changedIssueRevisionOrIdentityCannotEnrichOlderSnapshot() = runBlocking {
        val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
        inventory.observe(repository, args(), page(listOf(issue(1))))
        for (replacement in listOf("updated_at" to JsonPrimitive("2026-12-12T16:00:00Z"), "id" to JsonPrimitive(9999), "state" to JsonPrimitive("closed"))) {
            val result = requireNotNull(inventory.detail(repository, JsonObject(issue(1, "Error code: PRIVATE_DETAIL") + replacement)))
            assertEquals(JsonPrimitive("DETAIL_REVISION_NOT_IN_SCAN"), result["outcome"])
            assertFalse(result.toString().contains("PRIVATE_DETAIL"))
        }
    }

    @Test fun excessiveInventoryCannotPromoteOrEraseCompleteScan() = runBlocking {
        val inventory = GitHubIssueInventory(GitHubRepositoryStateStore(), "task")
        inventory.observe(repository, args(perPage = 100), page(listOf(issue(900)), perPage = 100))
        for (pageNumber in 1..5) {
            val items = ((pageNumber - 1) * 100 + 1..pageNumber * 100).map { issue(it) }
            inventory.observe(repository, args(pageNumber, if (pageNumber == 1) null else "c$pageNumber", perPage = 100), page(items, pageNumber, more = true, next = "c${pageNumber + 1}", perPage = 100))
        }
        val rejected = inventory.observe(repository, args(6, "c6", perPage = 100), page((501..520).map { issue(it) }, 6, perPage = 100))
        assertEquals(JsonPrimitive("CAPACITY_REACHED"), rejected["outcome"])
        assertEquals(JsonPrimitive(1), rejected["retained_issue_count"])
    }

    @Test fun parallelDuplicatePagesCannotLoseRetainedRows() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val one = GitHubIssueInventory(store, "task")
        val two = GitHubIssueInventory(store, "task")
        one.observe(repository, args(), page(listOf(issue(1)), more = true, next = "c2"))
        val next = page(listOf(issue(2)), 2, more = true, next = "c3")
        val first = async { one.observe(repository, args(2, "c2"), next) }
        val second = async { two.observe(repository, args(2, "c2"), next) }
        assertTrue(listOf(first.await(), second.await()).all { it["refresh_observed_issue_count"] == JsonPrimitive(2) })
        val result = one.observe(repository, args(3, "c3"), page(listOf(issue(3)), 3))
        assertEquals(JsonPrimitive(3), result["retained_issue_count"])
    }
}
