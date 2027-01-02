package dev.chungjungsoo.gptmobile.data.github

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

class GitHubPinnedPathResolverTest {
    private val commit = "a".repeat(40)
    private val blob = "b".repeat(40)

    private fun entry(path: String, type: String = "blob", mode: String = "100644") = buildJsonObject {
        put("path", path)
        put("sha", blob)
        put("type", type)
        put("mode", mode)
    }

    private fun rejected(path: String, entries: Map<String, JsonObject>, complete: Boolean = true): GitHubReadValidation {
        val failure = runCatching { GitHubPinnedPathResolver.resolve(path, entries, commit, complete) }.exceptionOrNull()
        assertTrue(failure is GitHubReadValidation)
        return failure as GitHubReadValidation
    }

    @Test fun missingPathCandidatesComeOnlyFromObservedRegularFilesAtThePinnedCommit() {
        val files = listOf(
            entry("src/current/Config.kt"),
            entry("links/Config.kt", mode = "120000"),
            entry("folders/Config.kt", type = "tree", mode = "040000")
        ).associateBy { (it.getValue("path") as JsonPrimitive).content }
        val failure = rejected("src/old/Config.kt", files)
        assertEquals("GITHUB_PATH_NOT_FOUND", failure.code)
        val details = failure.details
        assertEquals(JsonPrimitive(commit), details["commit_sha"])
        assertEquals(JsonPrimitive(false), details["read_dispatched"])
        assertEquals(JsonPrimitive(false), details["retry_unchanged"])
        val candidate = (details.getValue("candidates") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("src/current/Config.kt"), candidate["path"])
        assertEquals(JsonPrimitive(blob), candidate["sha"])
    }

    @Test fun movedSourceIsNotObscuredByUnrelatedSiblingsAndAmbiguousNamesStayAmbiguous() {
        val entries = listOf(entry("new/Config.kt"), entry("old/Other.kt")).associateBy { (it.getValue("path") as JsonPrimitive).content }
        val moved = rejected("old/Config.kt", entries).details
        assertEquals(JsonPrimitive("new/Config.kt"), (moved.getValue("candidates") as JsonArray).single().jsonObject["path"])
        val ambiguous = rejected("old/Config.kt", entries + ("test/Config.kt" to entry("test/Config.kt"))).details
        assertEquals(2, (ambiguous.getValue("candidates") as JsonArray).size)
        val absent = rejected("old/Absent.kt", entries).details
        assertEquals(JsonPrimitive("old/Other.kt"), (absent.getValue("candidates") as JsonArray).single().jsonObject["path"])
    }

    @Test fun directorySuggestionsStayWithinTheRequestedPrefixAndOnlyListRegularFiles() {
        val entries = listOf(
            entry("src", "tree", "040000"),
            entry("src/a.kt"),
            entry("src/lib/b.kt"),
            entry("src/link", mode = "120000"),
            entry("src2/outside.kt")
        ).associateBy { (it.getValue("path") as JsonPrimitive).content }
        val result = rejected("src", entries).details
        assertEquals(JsonPrimitive(false), result["read_dispatched"])
        val candidates = result.getValue("candidates") as JsonArray
        assertEquals(listOf("src/a.kt", "src/lib/b.kt"), candidates.map { (it.jsonObject.getValue("path") as JsonPrimitive).content })
        assertTrue(candidates.all { it.jsonObject["sha"] == JsonPrimitive(blob) })
    }

    @Test fun incompleteTreeDoesNotClaimTheRequestedPathIsAbsent() {
        val failure = rejected("src/Unknown.kt", emptyMap(), complete = false)
        assertEquals("GITHUB_TREE_INCOMPLETE", failure.code)
        assertEquals(JsonPrimitive(false), failure.details["tree_complete"])
        assertEquals(JsonPrimitive(false), failure.details["read_dispatched"])
        assertTrue((failure.details.getValue("candidates") as JsonArray).isEmpty())
    }

    @Test fun directoryReadOffersPinnedPathDiscoveryWithoutFollowingItAsAFile() {
        val path = "src/main"
        val failure = rejected(path, mapOf(path to entry(path, "tree", "040000")))
        assertEquals("GITHUB_PATH_IS_DIRECTORY", failure.code)
        assertEquals(JsonPrimitive(false), failure.details["read_dispatched"])
        val recipe = (failure.details.getValue("corrective_actions") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("github_search"), recipe["tool"])
        val arguments = recipe.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive("src/main/"), arguments["path_prefix"])
        assertEquals(JsonPrimitive(commit), arguments["commit_sha"])
        assertEquals(JsonPrimitive("paths"), arguments["mode"])
        assertEquals(JsonPrimitive(0), arguments["index_cursor"])
    }

    @Test fun symlinksAndSubmodulesNeverBecomeSourceReads() {
        for ((type, mode) in listOf("blob" to "120000", "commit" to "160000")) {
            val failure = rejected("src/link", mapOf("src/link" to entry("src/link", type, mode)))
            assertEquals("GITHUB_PATH_NOT_REGULAR_FILE", failure.code)
            assertEquals(JsonPrimitive(false), failure.details["read_dispatched"])
            assertTrue((failure.details.getValue("candidates") as JsonArray).isEmpty())
        }
    }

    @Test fun exactRegularFileKeepsItsIdentityAndTraversalInputIsRejected() {
        val file = entry("src/Config.kt")
        assertEquals(file, GitHubPinnedPathResolver.resolve("src/Config.kt", mapOf("src/Config.kt" to file), commit, true))
        for (path in listOf("../Config.kt", "/src/Config.kt", "src//Config.kt", "src/./Config.kt", "src\\Config.kt")) {
            val failure = runCatching { GitHubPinnedPathResolver.resolve(path, emptyMap(), commit, true) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertFalse(failure is GitHubReadValidation)
        }
    }
}
