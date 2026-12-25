package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery
import dev.chungjungsoo.gptmobile.data.github.GitHubRestPagination
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOrganizationPaginationBoundaryTest {
    private fun arguments() = buildJsonObject {
        put("action", GitHubOrganizationDiscovery.ACTION)
        put("organization", "example")
        put("per_page", 2)
        put("page", 1)
    }

    private suspend fun inventory(
        arguments: JsonObject,
        ids: List<Int>,
        more: Boolean,
        accountId: Long = 10,
        organizationId: Long = 20,
        binding: String = "a".repeat(64)
    ): JsonObject {
        val organization = (arguments.getValue("organization") as JsonPrimitive).content
        val page = (arguments["page"] as? JsonPrimitive)?.intOrNull ?: 1
        val size = (arguments["per_page"] as? JsonPrimitive)?.intOrNull ?: 30
        val path = "/orgs/$organization/repos?type=all&sort=full_name&direction=asc&per_page=$size&page=$page"
        val next = "/orgs/$organization/repos?type=all&sort=full_name&direction=asc&per_page=$size&page=${page + 1}"
        val rest = GitHubRestPagination()
        return GitHubOrganizationDiscovery.inspect(
            arguments,
            accountBinding = binding,
            read = { request ->
                when (request) {
                    "/user" -> buildJsonObject { put("id", accountId) }
                    "/orgs/$organization" -> buildJsonObject {
                        put("id", organizationId)
                        put("login", organization)
                        put("type", "Organization")
                    }
                    path -> JsonArray(
                        ids.map { id ->
                            buildJsonObject {
                                put("id", id)
                                put("name", "repo$id")
                                put("full_name", "$organization/repo$id")
                                put("private", true)
                                put(
                                    "owner",
                                    buildJsonObject {
                                        put("id", organizationId)
                                        put("login", organization)
                                    }
                                )
                            }
                        }
                    ).also { body ->
                        rest.observe(body, "https://api.github.com", path, if (more) "<https://api.github.com$next>; rel=\"next\"" else "", "observed-account")
                    }
                    else -> error("Unexpected organization discovery request")
                }
            },
            pagination = rest::fields,
            requireCurrent = {}
        )
    }

    private suspend fun observe(
        boundary: GitHubPaginationBoundary,
        arguments: JsonObject,
        ids: List<Int>,
        more: Boolean,
        accountId: Long = 10,
        organizationId: Long = 20,
        binding: String = "a".repeat(64)
    ): GitHubPaginationBoundary.Assessment {
        val dispatch = boundary.preparePage("github_context", arguments)
        assertNull(dispatch.errorCode)
        assertNull(dispatch.completedPage)
        val result = inventory(arguments, ids, more, accountId, organizationId, binding)
        return boundary.assessPage("github_context", arguments, result, requireNotNull(dispatch.observation))
    }

    @Test
    fun resolvedFirstPageAndIssuedContinuationShareOneCoverageTraversal() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val initial = arguments()
        val first = observe(boundary, initial, listOf(1, 2), more = true)
        val continuation = first.data.getValue("continuation").jsonObject
        assertNull(first.errorCode)
        assertEquals(JsonPrimitive(false), first.data["complete"])
        assertEquals(boundary.checkpointKey("github_context", initial, first.data), boundary.checkpointKey("github_context", continuation))
        val last = observe(boundary, continuation, listOf(3), more = false)
        assertNull(last.errorCode)
        assertEquals(JsonPrimitive(true), last.data["complete"])
        assertEquals(JsonPrimitive(false), last.data["atomic_snapshot"])
        assertEquals(JsonPrimitive(false), last.data["grants_write_authority"])
        val progress = last.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), progress["remote_pages_observed"])
        assertEquals(JsonPrimitive(3), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["contiguous_from_first_page"])
        assertFalse("continuation" in last.data)
        assertFalse("next_page" in last.data)
    }

    @Test
    fun partialOverlapAcrossOrganizationPagesInvalidatesCompleteCoverage() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val first = observe(boundary, arguments(), listOf(1, 2), more = true)
        val continuation = first.data.getValue("continuation").jsonObject
        val last = observe(boundary, continuation, listOf(2, 3), more = false)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", last.errorCode)
        assertEquals(JsonPrimitive("REMOTE_SOURCE_CHANGED"), last.data["reason"])
        assertEquals(JsonPrimitive(false), last.data["complete"])
        assertEquals(JsonPrimitive("SOURCE_CHANGED"), last.data["traversal_state"])
        val progress = last.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(true), progress["upstream_changed_during_traversal"])
        assertEquals(JsonPrimitive(1), progress["duplicate_records_on_page"])
        assertEquals(JsonPrimitive(3), progress["unique_records_observed"])
        assertEquals(listOf(JsonPrimitive(3)), last.data.getValue("items").jsonArray.map { it.jsonObject.getValue("id") })
    }

    @Test
    fun changedBindingAccountOrganizationOrPageSizeCannotBorrowEarlierCoverage() = runBlocking {
        val changes = listOf(
            "expected_account_binding" to JsonPrimitive("b".repeat(64)),
            "expected_account_id" to JsonPrimitive(11),
            "expected_organization_id" to JsonPrimitive(21),
            "organization" to JsonPrimitive("another"),
            "per_page" to JsonPrimitive(3)
        )
        for ((field, value) in changes) {
            val boundary = GitHubPaginationBoundary()
            val first = observe(boundary, arguments(), listOf(1, 2), more = true)
            val original = first.data.getValue("continuation").jsonObject
            val changed = JsonObject(original + (field to value))
            val last = observe(
                boundary,
                changed,
                listOf(3),
                more = false,
                accountId = if (field == "expected_account_id") 11 else 10,
                organizationId = if (field == "expected_organization_id") 21 else 20,
                binding = if (field == "expected_account_binding") "b".repeat(64) else "a".repeat(64)
            )
            assertEquals(field, "GITHUB_PAGINATION_INCOMPLETE", last.errorCode)
            assertEquals(field, JsonPrimitive("PAGINATION_CONTINUATION_OMITTED"), last.data["reason"])
            assertNotEquals(field, boundary.checkpointKey("github_context", original), boundary.checkpointKey("github_context", changed))
            val progress = last.data.getValue("pagination_progress").jsonObject
            assertEquals(field, JsonArray(listOf(JsonPrimitive(2))), progress["remote_pages_observed"])
            assertEquals(field, JsonPrimitive(1), progress["first_unobserved_page"])
            assertEquals(field, JsonPrimitive(false), progress["complete"])
        }
    }

    @Test
    fun restoredCoverageRequiresTheSameAccountBindingAndOrganizationIdentity() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val initial = arguments()
        val first = observe(boundary, initial, listOf(1, 2), more = true)
        val continuation = first.data.getValue("continuation").jsonObject
        val checkpoint = requireNotNull(boundary.checkpoint("github_context", initial, first.data))
        assertEquals(boundary.checkpointKey("github_context", continuation), checkpoint.first)
        for ((field, value) in listOf(
            "expected_account_binding" to JsonPrimitive("b".repeat(64)),
            "expected_account_id" to JsonPrimitive(11),
            "expected_organization_id" to JsonPrimitive(21)
        )) {
            val changed = JsonObject(continuation + (field to value))
            assertEquals(field, "CONTEXT_MISMATCH", GitHubPaginationBoundary().restore("github_context", changed, checkpoint.second))
        }
        val restored = GitHubPaginationBoundary()
        assertTrue(restored.needsRestore("github_context", continuation))
        assertEquals("RESTORED", restored.restore("github_context", continuation, checkpoint.second))
        val last = observe(restored, continuation, listOf(3), more = false)
        assertNull(last.errorCode)
        assertEquals(JsonPrimitive(true), last.data["complete"])
        assertEquals(JsonPrimitive(3), last.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test
    fun liveFirstPageRefreshSupersedesAnInFlightContinuationUnderTheResolvedAlias() = runBlocking {
        val boundary = GitHubPaginationBoundary()
        val initial = arguments()
        val first = observe(boundary, initial, listOf(1, 2), more = true)
        val oldContinuation = first.data.getValue("continuation").jsonObject
        val oldDispatch = boundary.preparePage("github_context", oldContinuation)
        val refresh = JsonObject(initial + ("verify_live" to JsonPrimitive(true)))
        val newFirst = observe(boundary, refresh, listOf(10, 11), more = true)
        val delayed = boundary.assessPage("github_context", oldContinuation, inventory(oldContinuation, listOf(3), more = false), requireNotNull(oldDispatch.observation))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", delayed.errorCode)
        assertEquals(JsonPrimitive("SUPERSEDED_PAGINATION_GENERATION"), delayed.data["reason"])
        assertFalse("items" in delayed.data)
        val last = observe(boundary, newFirst.data.getValue("continuation").jsonObject, listOf(12), more = false)
        assertNull(last.errorCode)
        assertEquals(JsonPrimitive(true), last.data["complete"])
        assertEquals(JsonPrimitive(3), last.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(newFirst.generation, last.generation)
        assertNotEquals(first.generation, last.generation)
    }
}
