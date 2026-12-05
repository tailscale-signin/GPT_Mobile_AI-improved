package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphRevisionAssertionTest {
    private val sha = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun bundleAssertionsCannotSilentlyOverrideSelectedBranchOrCommit() {
        assertNull(RepositoryGraphRevisionAssertion.options("task_context_bundle", json("""{"source":"${"b".repeat(40)}","target":"feature/latest"}"""), sha, "main"))
        assertNull(RepositoryGraphRevisionAssertion.options("task_context_bundle", json("""{"source":"$sha","target":"feature/latest"}"""), sha, "main"))
        assertNull(RepositoryGraphRevisionAssertion.options("task_context_bundle", json("""{"source":"$sha"}"""), null, null))
        assertNull(RepositoryGraphRevisionAssertion.options("task_context_bundle", json("""{"target":12}"""), sha, "main"))
    }

    @Test fun matchingAssertionsAreRemovedWithoutChangingGraphNodeSelectors() {
        val options = json("""{"source":"$sha","commit_sha":"$sha","target":"main","variant":"TASK"}""")
        assertEquals(json("""{"variant":"TASK"}"""), RepositoryGraphRevisionAssertion.options("task_context_bundle", options, sha, "main"))
        val nodes = json("""{"source":"node-a","target":"node-b"}""")
        assertEquals(nodes, RepositoryGraphRevisionAssertion.options("path", nodes, sha, "main"))
    }

    @Test fun wrongOrMissingReturnedRevisionCannotBecomeSourceEvidence() {
        assertFalse(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", json("""{"source_sha":"${"b".repeat(40)}","branch":"main"}"""), sha, "main"))
        assertFalse(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", JsonObject(emptyMap()), sha, "main"))
        assertFalse(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", json("""{"source_sha":"$sha","branch":"main"}"""), sha, "feature/latest"))
        assertTrue(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", json("""{"source_sha":"$sha","branch":"feature/latest"}"""), sha, "feature/latest"))
    }

    @Test fun conflictingReturnedRevisionFieldsAreRejected() {
        assertFalse(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", json("""{"source_sha":"$sha","commit_sha":"${"b".repeat(40)}","branch":"main"}"""), sha, "main"))
        assertFalse(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", json("""{"source_sha":"$sha","commit_sha":12,"branch":"main"}"""), sha, "main"))
        assertTrue(RepositoryGraphRevisionAssertion.responseMatches("task_context_bundle", json("""{"source_sha":"$sha","commit_sha":"$sha","branch":"main"}"""), sha, "main"))
    }
}
