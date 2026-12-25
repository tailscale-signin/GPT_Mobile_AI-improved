package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement
import dev.chungjungsoo.gptmobile.data.github.GitHubRestPagination
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubIssueManagementPaginationTest {
    @Test fun omittedMilestoneFiltersAndReturnedContinuationShareCoverage() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val initial = arguments()
        val first = observe(boundary, initial, listOf(1, 2), more = true)
        assertNull(first.errorCode)
        assertFalse(first.data.containsKey("continuation_call"))
        val next = first.data.getValue("continuation").jsonObject
        assertEquals(JsonPrimitive("list_milestones"), next["action"])
        assertEquals(JsonPrimitive(100), next["expected_repository_id"])
        assertFalse(next.containsKey("state"))
        assertFalse(next.containsKey("per_page"))
        assertEquals(boundary.checkpointKey("github_issue", initial, first.data), boundary.checkpointKey("github_issue", next))
        val last = observe(boundary, next, listOf(3), more = false)
        assertNull(last.errorCode)
        assertEquals(JsonPrimitive(true), last.data["complete"])
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), last.data["pagination_progress"]?.jsonObject?.get("remote_pages_observed"))
    }

    @Test fun explicitMilestoneFiltersSurviveContinuation() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val initial = JsonObject(arguments() + mapOf("state" to JsonPrimitive("closed"), "per_page" to JsonPrimitive(2)))
        val first = observe(boundary, initial, listOf(1, 2), more = true)
        val next = first.data.getValue("continuation").jsonObject
        assertEquals(JsonPrimitive("closed"), next["state"])
        assertEquals(JsonPrimitive(2), next["per_page"])
        assertEquals(JsonPrimitive(true), observe(boundary, next, emptyList(), more = false).data["complete"])
    }

    @Test fun emptyAndSingleMilestonePagesHaveExplicitCompleteInventories() = runBlocking {
        for (ids in listOf(emptyList(), listOf(1))) {
            val result = observe(GitHubPaginationBoundary(), arguments(), ids, more = false)
            assertNull(result.errorCode)
            assertEquals(JsonPrimitive(true), result.data["complete"])
            assertEquals(JsonPrimitive(false), result.data["has_more"])
        }
    }

    @Test fun overlappingMilestonePagesNeverEstablishCompleteCoverage() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val first = observe(boundary, arguments(), listOf(1, 2), more = true)
        val next = first.data.getValue("continuation").jsonObject
        val last = observe(boundary, next, listOf(2, 3), more = false)
        assertEquals(JsonPrimitive(false), last.data["complete"])
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", last.errorCode)
    }

    @Test fun replacedRepositoryCannotBorrowEarlierMilestonePages() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val first = observe(boundary, arguments(), listOf(1, 2), more = true)
        val next = first.data.getValue("continuation").jsonObject
        assertNotNull(runCatching { observe(boundary, next, listOf(3), more = false, repositoryId = 101) }.exceptionOrNull())
        assertNotNull(runCatching { observe(boundary, JsonObject(next - "expected_repository_id"), listOf(3), more = false, repositoryId = 101) }.exceptionOrNull())
        val newPage = JsonObject(next + ("expected_repository_id" to JsonPrimitive(101)))
        val last = observe(boundary, newPage, listOf(3), more = false, repositoryId = 101)
        assertEquals(JsonPrimitive(false), last.data["complete"])
        assertEquals(JsonPrimitive(1), last.data["pagination_progress"]?.jsonObject?.get("first_unobserved_page"))
    }

    private fun arguments() = buildJsonObject {
        put("action", "list_milestones")
        put("owner", "o")
        put("repo", "r")
    }

    private suspend fun observe(boundary: GitHubPaginationBoundary, args: JsonObject, ids: List<Int>, more: Boolean, repositoryId: Int = 100): GitHubPaginationBoundary.Assessment {
        val dispatch = boundary.preparePage("github_issue", args)
        assertNull(dispatch.errorCode)
        val page = (args["page"] as? JsonPrimitive)?.intOrNull ?: 1
        val size = (args["per_page"] as? JsonPrimitive)?.intOrNull ?: 30
        val state = (args["state"] as? JsonPrimitive)?.content ?: "all"
        val path = "/repos/o/r/milestones?state=$state&per_page=$size&page=$page"
        val tracker = GitHubRestPagination()
        val result = GitHubIssueManagement.execute(
            "/repos/o/r", "list_milestones", args, "https://api.github.com",
            read = { request ->
                when (request) {
                    "/repos/o/r" -> buildJsonObject {
                        put("id", repositoryId)
                        put("full_name", "o/r")
                    }
                    path -> JsonArray(
                        ids.map { id ->
                            buildJsonObject {
                                put("id", id)
                                put("number", id)
                                put("url", "https://api.github.com/repos/o/r/milestones/$id")
                                put("title", "Milestone $id")
                                put("state", "open")
                                put("updated_at", "2026-12-12T12:00:00Z")
                            }
                        }
                    ).also {
                        tracker.observe(it, "https://api.github.com", path, if (more) "<https://api.github.com/repos/o/r/milestones?state=$state&per_page=$size&page=${page + 1}>; rel=\"next\"" else "")
                    }
                    else -> error("Unexpected route")
                }
            },
            write = { _, _, _, _ -> error("A milestone inventory cannot mutate") },
            retained = { _, _, _ -> error("A milestone inventory cannot inspect a mutation claim") },
            pagination = tracker::fields,
            requireCurrent = {}
        )
        return boundary.assessPage("github_issue", args, result, dispatch.observation)
    }
}
