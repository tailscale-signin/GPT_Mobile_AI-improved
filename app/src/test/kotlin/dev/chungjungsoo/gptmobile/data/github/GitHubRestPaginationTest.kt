package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubRestPaginationTest {
    private val origin = "https://api.github.com"
    private val path = "/repos/o/r/tags?per_page=30&page=1"

    @Test fun numericRepositoryAliasesRequireMatchingAuthenticatedMetadata() {
        for (endpoint in listOf("issues", "tags", "releases", "branches", "commits", "commits/sha/check-runs")) {
            val reader = GitHubRestPagination()
            val request = "/repos/o/r/$endpoint?per_page=30&page=1"
            val link = "<$origin/repositories/123/$endpoint?per_page=30&page=2>; rel=\"next\""
            assertEquals("/repos/o/r", reader.repositoryToVerify(origin, request, link, "credential-a"))
            reader.observeRepository(Json.parseToJsonElement("""{"id":123,"full_name":"O/R"}"""), origin, "/repos/o/r", "credential-a")
            val body = JsonArray(emptyList())
            reader.observe(body, origin, request, link, "credential-a")
            assertEquals(endpoint, JsonPrimitive(2), reader.fields(body, 1, 30)?.get("next_page"))
            assertNull(reader.repositoryToVerify(origin, request, link, "credential-a"))
            for (credential in listOf(null, "credential-b")) {
                reader.observe(body, origin, request, link, credential)
                assertEquals(JsonPrimitive("INVALID_NEXT_LINK"), reader.fields(body, 1, 30)?.get("pagination_link_status"))
            }
            reader.observe(body, origin, request, link.replace("/123/", "/999/"), "credential-a")
            assertEquals(JsonPrimitive("INVALID_NEXT_LINK"), reader.fields(body, 1, 30)?.get("pagination_link_status"))
        }
    }

    @Test fun aliasesCannotEscapeTheEnterpriseApiRootOrBorrowUnrelatedMetadata() {
        val reader = GitHubRestPagination()
        val enterprise = "https://ghe.example/api/v3"
        val canonical = "<$enterprise/repositories/123/tags?per_page=30&page=2>; rel=\"next\""
        val body = JsonArray(emptyList())
        for (metadata in listOf("""{"id":123,"full_name":"o/other"}""", """{"id":"123","full_name":"o/r"}""", """{"id":0,"full_name":"o/r"}""")) {
            reader.observeRepository(Json.parseToJsonElement(metadata), enterprise, "/repos/o/r", "credential")
            reader.observe(body, enterprise, path, canonical, "credential")
            assertNull(reader.fields(body, 1, 30)?.get("next_page"))
        }
        reader.observeRepository(Json.parseToJsonElement("""{"id":123,"full_name":"o/r"}"""), enterprise, "/repos/o/r", "credential")
        reader.observe(body, enterprise, path, canonical, "credential")
        assertEquals(JsonPrimitive(2), reader.fields(body, 1, 30)?.get("next_page"))
        reader.observe(body, enterprise, path, canonical.replace("/api/v3", ""), "credential")
        assertEquals(JsonPrimitive("INVALID_NEXT_LINK"), reader.fields(body, 1, 30)?.get("pagination_link_status"))
        reader.clear()
        reader.observe(body, enterprise, path, canonical, "credential")
        assertNull(reader.fields(body, 1, 30)?.get("next_page"))
    }

    @Test fun explicitNextAndTerminalLinksOverridePageLengthWithoutChangingQuery() {
        val reader = GitHubRestPagination()
        val first = JsonArray(emptyList())
        reader.observe(first, origin, path, "<$origin/repos/o/r/tags?page=2&per_page=30>; rel=\"next\", <$origin/repos/o/r/tags?page=3&per_page=30>; rel=\"last\"")
        assertEquals(JsonPrimitive(2), reader.fields(first, 1, 30)?.get("next_page"))
        assertEquals(JsonPrimitive(true), reader.fields(first, 1, 30)?.get("has_more"))
        val terminal = JsonArray(List(30) { JsonPrimitive(it) })
        reader.observe(terminal, origin, path.replace("page=1", "page=3"), "<$origin/repos/o/r/tags?page=2&per_page=30>; rel=\"prev\"")
        assertEquals(JsonPrimitive(false), reader.fields(terminal, 3, 30)?.get("has_more"))
        assertNull(reader.fields(terminal, 2, 30))
    }

    @Test fun foreignChangedRepeatedAndMalformedNextLinksRemainPartial() {
        for (link in listOf(
            "https://elsewhere.invalid/repos/o/r/tags?per_page=30&page=2",
            "$origin/repos/o/other/tags?per_page=30&page=2",
            "$origin/repos/o/r/tags?per_page=100&page=2",
            "$origin/repos/o/r/tags?per_page=30&page=1",
            "$origin/repos/o/r/tags?per_page=30&page=3"
        )) {
            val reader = GitHubRestPagination()
            val body = JsonArray(emptyList())
            reader.observe(body, origin, path, "<$link>; rel=\"next\"")
            assertEquals(link, JsonPrimitive(false), reader.fields(body, 1, 30)?.get("complete"))
            assertEquals(JsonPrimitive("INVALID_NEXT_LINK"), reader.fields(body, 1, 30)?.get("pagination_link_status"))
            assertNull(reader.fields(body, 1, 30)?.get("next_page"))
        }
    }

    @Test fun equalBodiesCannotBorrowEachOthersHeaderOrInventAnAbsentHeader() {
        val reader = GitHubRestPagination()
        val first = JsonArray(emptyList())
        val other = JsonArray(emptyList())
        reader.observe(first, origin, path, "<$origin/repos/o/r/tags?per_page=30&page=2>; rel=\"next\"")
        assertNull(reader.fields(other, 1, 30))
        reader.observe(other, origin, path, null)
        assertNull(reader.fields(other, 1, 30))
    }

    @Test fun reusedBodyCannotRetainAnOldHeaderAcrossObservations() {
        val reader = GitHubRestPagination()
        val body = JsonArray(emptyList())
        val next = "<$origin/repos/o/r/tags?per_page=30&page=2>; rel=\"next\""
        reader.observe(body, origin, path, next)
        assertEquals(JsonPrimitive(2), reader.fields(body, 1, 30)?.get("next_page"))
        reader.observe(body, origin, path, null)
        assertNull(reader.fields(body, 1, 30))
        for (invalid in listOf("page=1&page=2", "page=invalid", "page=1&per_page=30")) {
            reader.observe(body, origin, path, next)
            reader.observe(body, origin, path.replace("page=1", invalid), next)
            assertNull(invalid, reader.fields(body, 1, 30))
        }
    }

    @Test fun conflictingLastPageCannotProveExhaustionOrAValidContinuation() {
        val reader = GitHubRestPagination()
        val body = JsonArray(emptyList())
        fun link(page: Int, relation: String) = "<$origin/repos/o/r/tags?per_page=30&page=$page>; rel=\"$relation\""
        val next = link(2, "next")
        val invalid = listOf(
            link(3, "last"),
            "$next, ${link(1, "last")}",
            "$next, ${link(2, "last")}, ${link(3, "last")}",
            link(1, "last").replace("/o/r/", "/o/other/")
        )
        invalid.forEach { header ->
            reader.observe(body, origin, path, header)
            assertEquals(header, JsonPrimitive(false), reader.fields(body, 1, 30)?.get("complete"))
            assertEquals(header, JsonPrimitive(true), reader.fields(body, 1, 30)?.get("pagination_inconsistent"))
            assertNull(reader.fields(body, 1, 30)?.get("next_page"))
        }
        reader.observe(body, origin, path, "$next, ${link(3, "last")}")
        assertEquals(JsonPrimitive(2), reader.fields(body, 1, 30)?.get("next_page"))
        reader.observe(body, origin, path, link(1, "last"))
        assertEquals(JsonPrimitive(false), reader.fields(body, 1, 30)?.get("has_more"))
    }

    @Test fun lastPageBehindObservedPageCannotProveCompletion() {
        val reader = GitHubRestPagination()
        val body = JsonArray(emptyList())
        val request = path.replace("page=1", "page=3")
        fun last(page: Int) = "<$origin/repos/o/r/tags?per_page=30&page=$page>; rel=\"last\""

        for (reportedLast in listOf(1, 2, 4)) {
            reader.observe(body, origin, request, last(reportedLast))
            val fields = reader.fields(body, 3, 30)
            assertEquals(JsonPrimitive(false), fields?.get("complete"))
            assertEquals(JsonPrimitive(true), fields?.get("pagination_inconsistent"))
            assertNull(fields?.get("next_page"))
        }
        reader.observe(body, origin, request, last(3))
        assertEquals(JsonPrimitive(false), reader.fields(body, 3, 30)?.get("has_more"))
        assertEquals(JsonPrimitive("VERIFIED_SAME_QUERY"), reader.fields(body, 3, 30)?.get("pagination_link_status"))
    }

    @Test fun contradictoryPreviousPageCannotCertifyTerminalInventory() {
        val reader = GitHubRestPagination()
        val body = JsonArray(emptyList())
        val request = path.replace("page=1", "page=3")
        for (target in listOf(
            "$origin/repos/o/r/tags?per_page=30&page=1",
            "$origin/repos/o/r/tags?per_page=30&page=3",
            "$origin/repos/o/other/tags?per_page=30&page=2",
            "$origin/repos/o/r/tags?per_page=100&page=2"
        )) {
            reader.observe(body, origin, request, "<$target>; rel=\"prev\"")
            assertEquals(target, JsonPrimitive(false), reader.fields(body, 3, 30)?.get("complete"))
            assertEquals(JsonPrimitive(true), reader.fields(body, 3, 30)?.get("pagination_inconsistent"))
        }
    }

    @Test fun aPartiallyParsedHeaderCannotAssertThatTraversalCompleted() {
        val reader = GitHubRestPagination()
        val body = JsonArray(emptyList())
        reader.observe(body, origin, path, "<$origin/repos/o/r/tags?per_page=30&page=1>; rel=\"prev\", malformed-next")
        assertEquals(JsonPrimitive(false), reader.fields(body, 1, 30)?.get("complete"))
        assertEquals(JsonPrimitive(true), reader.fields(body, 1, 30)?.get("pagination_inconsistent"))
    }
}
