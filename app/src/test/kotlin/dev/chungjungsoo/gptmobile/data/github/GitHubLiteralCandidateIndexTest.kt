package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLiteralCandidateIndexTest {
    private val sha = "a".repeat(40)
    private val options = GitHubSearchOptions()

    @Test fun punctuationCommentsAndUnicodeNeverLoseAnExactMatch() {
        val text = "// Try()::value -> item?._error [a.b]\nİSTANBUL ſymbol Σίσυφος café 中文注释\n𐐀𐐁𐐂"
        val index = GitHubLiteralCandidateIndex.build(sha, text, GitHubLocalIndex.build(text))
        for (query in listOf("Try()", "::value", "->_", "item?._error", "[a.b]", "istanbul", "symbol", "σίσυφος", "CAFÉ", "中文注释", "𐐨𐐩𐐪")) {
            for (sensitive in listOf(false, true)) {
                if (text.contains(query, ignoreCase = !sensitive)) {
                    assertNotEquals(query, false, GitHubLiteralCandidateIndex.mayMatch(index, sha, query, "literal", options.copy(caseSensitive = sensitive)))
                }
            }
        }
        assertEquals(false, GitHubLiteralCandidateIndex.mayMatch(index, sha, "entirelyAbsentToken12345", "literal", options))
    }

    @Test fun shortSupplementaryFuzzyAndPatternQueriesFallBackToSource() {
        val index = GitHubLiteralCandidateIndex.build(sha, "hello world", null)
        for (query in listOf("h", "he", "𐐨𐐩𐐪")) assertNull(GitHubLiteralCandidateIndex.mayMatch(index, sha, query, "literal", options))
        assertNull(GitHubLiteralCandidateIndex.mayMatch(index, sha, "hello", "literal", options.copy(fuzzy = true)))
        assertNull(GitHubLiteralCandidateIndex.mayMatch(index, sha, "he*ld", "patterns", options.copy(pattern = true)))
    }

    @Test fun corruptedOrForeignFiltersCannotExcludeSource() {
        val index = GitHubLiteralCandidateIndex.build(sha, "hello world", null)
        assertNull(GitHubLiteralCandidateIndex.mayMatch(index, "b".repeat(40), "hello", "literal", options))
        for ((key, value) in listOf("filter" to JsonPrimitive("invalid"), "filter_sha256" to JsonPrimitive("0".repeat(64)), "version" to JsonPrimitive(0), "folding" to JsonPrimitive("other"))) {
            assertNull(GitHubLiteralCandidateIndex.mayMatch(JsonObject(index + (key to value)), sha, "hello", "literal", options))
        }
    }

    @Test fun completeLexicalNamesExcludeOnlyExactNonmatchesAndPartialNamesFallBack() {
        val source = "fun target() = other()"
        val lexical = GitHubLocalIndex.build(source)
        val index = GitHubLiteralCandidateIndex.build(sha, source, lexical)
        assertEquals(true, GitHubLiteralCandidateIndex.mayMatch(index, sha, "target", "definitions", options))
        assertEquals(false, GitHubLiteralCandidateIndex.mayMatch(index, sha, "unrelated", "definitions", options))
        assertEquals(false, GitHubLiteralCandidateIndex.mayMatch(index, sha, "Target", "definitions", options.copy(caseSensitive = true)))
        val partial = GitHubLiteralCandidateIndex.build(sha, source, JsonObject(lexical + ("definitions_complete" to JsonPrimitive(false))))
        assertNull(GitHubLiteralCandidateIndex.mayMatch(partial, sha, "unrelated", "definitions", options))
        val corrupted = JsonObject(index + ("definitions" to JsonArray(emptyList())))
        assertNull(GitHubLiteralCandidateIndex.mayMatch(corrupted, sha, "target", "definitions", options))
    }

    @Test fun largeSourceFiltersStayBoundedAndCancellationIsObservedDuringConstruction() {
        var checks = 0
        val source = "fun target() = 1\n".repeat(100_000)
        val index = GitHubLiteralCandidateIndex.build(sha, source, null) { checks++ }
        assertTrue(checks > 100)
        assertTrue(index.toString().length < 24_000)
        assertFalse(GitHubLiteralCandidateIndex.mayMatch(index, sha, "target", "literal", options) == false)
        val cancelled = runCatching { GitHubLiteralCandidateIndex.build(sha, source, null) { throw IllegalStateException("stop") } }.exceptionOrNull()
        assertEquals("stop", cancelled?.message)
    }
}
