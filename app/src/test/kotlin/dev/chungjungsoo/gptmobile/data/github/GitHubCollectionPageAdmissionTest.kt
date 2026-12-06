package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Regression for the page-one tags/releases/branches/commits incidents in reports 2889–2920. */
class GitHubCollectionPageAdmissionTest {
    private val origin = "https://api.github.com"
    private val head = "a".repeat(40)
    private val authentication = "selected-credential-digest"
    private val collections = listOf(
        Triple("github_release", "list_tags", "tags"),
        Triple("github_release", "list_releases", "releases"),
        Triple("github_context", "list_branches", "branches"),
        Triple("github_context", "list_commits", "commits")
    )

    private fun arguments(action: String, page: Int, size: Int) = buildJsonObject {
        put("action", action)
        put("owner", "owner")
        put("repo", "project")
        put("page", page)
        put("per_page", size)
        if (action == "list_commits") {
            put("ref", head)
            put("commit_sha", head)
        }
    }

    private fun query(endpoint: String, page: Int, size: Int) =
        (if (endpoint == "commits") "sha=$head&" else "") + "per_page=$size&page=$page"

    private fun response(reader: GitHubRestPagination, endpoint: String, page: Int, size: Int, next: Int?): JsonObject {
        val body = JsonArray(
            List(size) { offset ->
                val identity = (page - 1) * size + offset + 1
                buildJsonObject {
                    when (endpoint) {
                        "tags", "branches" -> put("name", "record-$identity")
                        "commits" -> put("sha", identity.toString(16).padStart(40, '0'))
                        else -> put("id", identity)
                    }
                }
            }
        )
        val target = next ?: (page - 1).coerceAtLeast(1)
        val link = "<$origin/repositories/123/$endpoint?${query(endpoint, target, size)}>; rel=\"${if (next == null) "prev" else "next"}\""
        reader.observe(body, origin, "/repos/owner/project/$endpoint?${query(endpoint, page, size)}", link, authentication)
        return buildJsonObject {
            put("items", body)
            put("returned", body.size)
            put("page", page)
            put("per_page", size)
            put("has_more", body.size == size)
            if (endpoint == "commits") put("commit_sha", head)
            requireNotNull(reader.fields(body, page, size)).forEach { (key, value) -> put(key, value) }
        }
    }

    private fun verifiedReader() = GitHubRestPagination().apply {
        observeRepository(
            buildJsonObject {
                put("id", 123)
                put("full_name", "owner/project")
            },
            origin,
            "/repos/owner/project",
            authentication
        )
    }

    @Test fun verifiedNumericLinksKeepEveryReportedFirstPageUsableAndRequireItsTerminalPage() {
        for ((operation, action, endpoint) in collections) {
            for (size in listOf(10, 15, 20, 100)) {
                val reader = verifiedReader()
                val boundary = GitHubPaginationBoundary()
                val firstArgs = arguments(action, 1, size)
                val first = boundary.assessPage(operation, firstArgs, response(reader, endpoint, 1, size, 2), boundary.preparePage(operation, firstArgs).observation)
                val label = "$operation:$action/$size"
                assertNull(label, first.errorCode)
                assertEquals(label, JsonPrimitive(true), first.data["has_more"])
                assertEquals(label, JsonPrimitive(false), first.data.getValue("pagination_progress").jsonObject["complete"])
                val finalArgs = arguments(action, 2, size)
                val terminal = boundary.assessPage(operation, finalArgs, response(reader, endpoint, 2, size, null), boundary.preparePage(operation, finalArgs).observation)
                assertNull(label, terminal.errorCode)
                assertEquals(label, JsonPrimitive(true), terminal.data["complete"])
                assertEquals(label, JsonPrimitive(false), terminal.data["has_more"])
                assertEquals(label, JsonPrimitive(size * 2), terminal.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
                assertEquals(label, 2, boundary.preparePage(operation, arguments(action, 3, size)).completedPage)
            }
        }
    }

    @Test fun numericLinkWithoutMatchingRepositoryProofRemainsIncomplete() {
        for ((operation, action, endpoint) in collections) {
            val reader = GitHubRestPagination()
            val native = arguments(action, 1, 100)
            val observed = GitHubPaginationBoundary().assessPage(operation, native, response(reader, endpoint, 1, 100, 2))
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", observed.errorCode)
            assertEquals(JsonPrimitive(false), observed.data["complete"])
            assertEquals(JsonPrimitive("INVALID_NEXT_LINK"), observed.data["pagination_link_status"])
        }
    }

    @Test fun aTerminalAliasPageCannotEraseTheMissingMiddlePage() {
        for ((operation, action, endpoint) in collections) {
            val reader = verifiedReader()
            val boundary = GitHubPaginationBoundary()
            boundary.assessPage(operation, arguments(action, 1, 20), response(reader, endpoint, 1, 20, 2))
            val terminal = boundary.assessPage(operation, arguments(action, 3, 20), response(reader, endpoint, 3, 20, null))
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", terminal.errorCode)
            assertEquals(JsonPrimitive(2), terminal.data.getValue("pagination_progress").jsonObject["first_unobserved_page"])
            val repaired = boundary.assessPage(operation, arguments(action, 2, 20), response(reader, endpoint, 2, 20, 3))
            assertNull(repaired.errorCode)
            assertEquals(JsonPrimitive(true), repaired.data["complete"])
            assertEquals(JsonPrimitive(60), repaired.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        }
    }

    @Test fun restoredAliasTraversalKeepsItsFirstPageAcrossProcessRecovery() {
        for ((operation, action, endpoint) in collections) {
            val reader = verifiedReader()
            val original = GitHubPaginationBoundary()
            val firstArgs = arguments(action, 1, 15)
            val first = original.assessPage(operation, firstArgs, response(reader, endpoint, 1, 15, 2))
            val saved = requireNotNull(original.checkpoint(operation, firstArgs, first.data))
            val restored = GitHubPaginationBoundary()
            val secondArgs = arguments(action, 2, 15)
            assertEquals("RESTORED", restored.restore(operation, secondArgs, saved.second))
            val terminal = restored.assessPage(operation, secondArgs, response(reader, endpoint, 2, 15, null))
            assertNull(terminal.errorCode)
            assertEquals(JsonPrimitive(true), terminal.data["complete"])
            assertEquals(JsonPrimitive(30), terminal.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        }
    }
}
