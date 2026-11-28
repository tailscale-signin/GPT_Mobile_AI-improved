package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubRestPaginationTest {
    private val origin = "https://api.github.com"
    private val path = "/repos/o/r/tags?per_page=30&page=1"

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

    @Test fun aPartiallyParsedHeaderCannotAssertThatTraversalCompleted() {
        val reader = GitHubRestPagination()
        val body = JsonArray(emptyList())
        reader.observe(body, origin, path, "<$origin/repos/o/r/tags?per_page=30&page=1>; rel=\"prev\", malformed-next")
        assertEquals(JsonPrimitive(false), reader.fields(body, 1, 30)?.get("complete"))
        assertEquals(JsonPrimitive(true), reader.fields(body, 1, 30)?.get("pagination_inconsistent"))
    }
}
