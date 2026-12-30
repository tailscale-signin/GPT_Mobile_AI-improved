package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedFragmentPagingTest {
    @Test fun sourceReadsDoNotSpendDozensOfModelRoundsOnTinyStringFragments() {
        val source = "val name = \"retained source\";\n".repeat(1600)
        val original = buildJsonObject { put("content", source) }
        for ((pageBytes, maximumPages) in listOf(8192 to 9, 4096 to 23)) {
            val views = GitHubResultViews(pageBytes = pageBytes)
            var result = views.present("scope", "github_read", "github_read", AgentToolResult("source", ToolResultContent.Json(original), false))
            val recovered = StringBuilder()
            var expectedOffset = 0
            var pages = 0
            while (true) {
                val page = data(result)
                assertFalse(result.isError)
                assertTrue(page.toString().encodeToByteArray().size <= pageBytes)
                assertEquals(expectedOffset, page.getValue("fragment_offset").jsonPrimitive.int)
                assertEquals(GitHubRepositoryStateStore.digest(original.toString()), page.getValue("source_sha256").jsonPrimitive.content)
                appendContent(page, recovered)
                expectedOffset = page.getValue("fragment_end").jsonPrimitive.int
                assertTrue("Saved source must fit in $maximumPages pages at $pageBytes bytes", ++pages <= maximumPages)
                if (page.getValue("local_page_complete").jsonPrimitive.boolean) {
                    assertEquals(page.getValue("total_fragments").jsonPrimitive.int, expectedOffset)
                    break
                }
                result = views.read("scope", "github_read", "github_read", cursor(page, "continuation_call"), "page-$pages")
                assertFalse(result.dispatched)
            }
            assertEquals(source, recovered.toString())
        }
    }

    @Test fun smallerIssuedRecoveryAfterRestoreKeepsEveryUnicodeCharacterAndExactCursorBoundary() {
        val source = "quoted \"line\"\n🍁漢字\t".repeat(1200)
        val views = GitHubResultViews()
        val first = views.present(
            "scope",
            "github_read",
            "github_read",
            AgentToolResult("source", ToolResultContent.Json(buildJsonObject { put("content", source) }), false)
        )
        val firstPage = data(first)
        val recovery = cursor(firstPage, "recovery_call")
        val restored = GitHubResultViews()
        val snapshot = requireNotNull(views.checkpoint("scope", first)).second
        assertTrue(restored.restore("scope", "github_read", "github_read", recovery, snapshot))
        val recovered = StringBuilder()
        var result = restored.read("scope", "github_read", "github_read", recovery, "restore")
        var pages = 0
        while (true) {
            val page = data(result)
            assertFalse(result.isError)
            assertFalse(result.dispatched)
            assertTrue(page.toString().encodeToByteArray().size <= 1536)
            appendContent(page, recovered)
            assertTrue(++pages < 150)
            if (page.getValue("local_page_complete").jsonPrimitive.boolean) break
            result = restored.read("scope", "github_read", "github_read", cursor(page, "continuation_call"), "page-$pages")
        }
        assertEquals(source, recovered.toString())
    }

    private fun logLine(index: Int, start: Int, text: String) = buildJsonObject {
        for (key in listOf("line", "start_line", "end_line")) put(key, index + 1)
        put("start_offset", 0)
        put("source_start_character", start)
        put("source_end_character", start + text.length)
        put("text", text)
    }

    @Test fun consecutiveLogLinesShareOneRecordAndKeepTheirExactOriginals() {
        var start = 0
        val rows = (0 until 246).map { index ->
            val text = "2026-12-29T17:34:58.3323877Z Step output line $index"
            logLine(index, start, text).also { start += text.length + 1 }
        }
        val original = buildJsonObject { put("excerpts", JsonArray(rows)) }
        val views = GitHubResultViews(pageBytes = 8192)
        var result = views.present("scope", "github_ci", "github_ci", AgentToolResult("log", ToolResultContent.Json(original), false))
        val restored = mutableListOf<JsonObject>()
        var pages = 0
        while (true) {
            val page = data(result)
            assertTrue(page.toString().encodeToByteArray().size <= 8192)
            restored += (page.getValue("fragments") as JsonArray).map { it.jsonObject }.filter { "value" in it }.flatMap(GitHubSavedFragments::records)
            assertTrue("A 246-line log took eleven pages before", ++pages <= 3)
            if (page.getValue("local_page_complete").jsonPrimitive.boolean) break
            result = views.read("scope", "github_ci", "github_ci", cursor(page, "continuation_call"), "page-$pages")
        }
        assertEquals(rows.indices.map { "/excerpts/$it" }, restored.map { it.getValue("pointer").jsonPrimitive.content })
        assertEquals(rows, restored.map { it.getValue("value").jsonObject })
    }

    @Test fun logLinesStaySeparateAcrossGapsPartialLinesAndOtherLists() {
        fun fragment(pointer: String, value: JsonObject) = buildJsonObject {
            put("pointer", pointer)
            put("value", value)
        }
        val first = fragment("/excerpts/0", logLine(0, 0, "abc"))
        val joined = requireNotNull(GitHubSavedFragments.combine(first, fragment("/excerpts/1", logLine(1, 4, "def"))))
        assertEquals(JsonPrimitive("abc\ndef"), joined.getValue("value").jsonObject["text"])
        assertEquals(JsonPrimitive("/excerpts/1"), joined[GitHubSavedFragments.LAST_POINTER])
        assertEquals(listOf(first, fragment("/excerpts/1", logLine(1, 4, "def"))), GitHubSavedFragments.records(joined))
        for (other in listOf(
            fragment("/excerpts/2", logLine(1, 4, "def")),
            fragment("/excerpts/1", logLine(2, 4, "def")),
            fragment("/excerpts/1", logLine(1, 9, "def")),
            fragment("/diagnostic_excerpts/1", logLine(1, 4, "def")),
            fragment("/excerpts/1", logLine(1, 4, "d\nf")),
            fragment("/excerpts/1", JsonObject(logLine(1, 4, "def") + ("start_offset" to JsonPrimitive(2)))),
            fragment("/excerpts/1", JsonObject(logLine(1, 4, "def") + ("note" to JsonPrimitive("extra"))))
        )) {
            assertNull(other.toString(), GitHubSavedFragments.combine(first, other))
        }
        assertEquals(emptyList<JsonObject>(), GitHubSavedFragments.records(JsonObject(joined + (GitHubSavedFragments.LAST_POINTER to JsonPrimitive("/excerpts/7")))))
    }

    @Test fun packingNeverJoinsDifferentPointersOverlapsOrTypedScalars() {
        fun fragment(pointer: String, offset: Int, value: JsonPrimitive, total: Int = 6) = buildJsonObject {
            put("pointer", pointer)
            put("offset", offset)
            put("total_characters", total)
            put("value", value)
        }
        val first = fragment("/content", 0, JsonPrimitive("abc"))
        assertNull(GitHubSavedFragments.combine(first, fragment("/other", 3, JsonPrimitive("def"))))
        assertNull(GitHubSavedFragments.combine(first, fragment("/content", 2, JsonPrimitive("def"))))
        assertNull(GitHubSavedFragments.combine(first, fragment("/content", 3, JsonPrimitive(123))))
        assertNull(GitHubSavedFragments.combine(first, fragment("/content", 3, JsonPrimitive("def"), 7)))
        assertNull(GitHubSavedFragments.combine(first, fragment("/content", 3, JsonPrimitive("defg"))))
    }

    /** The reviews of PR #2651 have 924,227 characters. One digest per 48 characters made that 550 pages. */
    @Test fun aLargeSavedResultSharesOneDigestPerPage() {
        val review = buildJsonObject {
            put("state", "COMMENTED")
            put("body", "Newline expected before operand in multiline condition \"x\"\n".repeat(550))
        }
        val original = JsonArray(List(26) { review })
        val serialized = original.toString()
        assertTrue(serialized.length > 800_000)
        val views = GitHubResultViews()
        var result = views.present("scope", "github_pr", "github_pr", AgentToolResult("source", ToolResultContent.Json(original), false))
        assertEquals(JsonPrimitive("GZIP_JSON_UTF8"), result.executionReceipt?.get("saved_result_encoding"))
        val recovered = StringBuilder()
        var pages = 0
        while (true) {
            val page = data(result)
            assertFalse(result.isError)
            assertTrue(page.toString().encodeToByteArray().size <= 8192)
            val row = page.getValue("fragments").let { it as JsonArray }.single().jsonObject
            val text = row.getValue("value").jsonPrimitive.content
            assertEquals(recovered.length, row.getValue("offset").jsonPrimitive.int)
            assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(text)), row["sha256"])
            recovered.append(text)
            assertTrue("$pages", ++pages <= 200)
            if (page.getValue("local_page_complete").jsonPrimitive.boolean) break
            result = views.read("scope", "github_pr", "github_pr", cursor(page, "continuation_call"), "page-$pages")
        }
        assertEquals(serialized, recovered.toString())
    }

    private fun appendContent(page: JsonObject, target: StringBuilder) {
        for (value in page.getValue("fragments") as JsonArray) {
            val fragment = value.jsonObject
            assertEquals("/content", fragment.getValue("pointer").jsonPrimitive.content)
            assertEquals(target.length, fragment.getValue("offset").jsonPrimitive.int)
            target.append(fragment.getValue("value").jsonPrimitive.content)
        }
    }

    private fun data(result: AgentToolResult) = (result.content as ToolResultContent.Json).value.jsonObject
    private fun cursor(page: JsonObject, name: String) = page.getValue(name).jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
}
