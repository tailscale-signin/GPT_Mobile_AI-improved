package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPatchEvidenceTest {
    @Test fun presentPatchCannotAlsoCarryAnUnavailableReason() {
        val patch = "@@ -1 +1 @@\n-old\n+new"
        val result = GitHubPatchEvidence.present(JsonPrimitive(patch), 2000)
        assertEquals(JsonPrimitive("COMPLETE"), result["patch_state"])
        assertEquals(JsonPrimitive(patch), result["patch"])
        assertEquals(patch, GitHubPatchEvidence.display(result))
        assertEquals(JsonPrimitive(true), result["patch_available"])
        assertEquals(JsonPrimitive(false), result["patch_unavailable"])
        assertEquals(JsonPrimitive(false), result["patch_truncated"])
        assertEquals(JsonPrimitive(patch.encodeToByteArray().size), result["patch_returned_bytes"])
        assertFalse("patch_unavailable_reason" in result)
    }

    @Test fun omittedAndNonStringPatchesAreUnavailableInsteadOfTruncated() {
        for (raw in listOf(null, JsonNull, JsonPrimitive(false), JsonPrimitive(42), JsonArray(emptyList()))) {
            val result = GitHubPatchEvidence.present(raw, 2000, "Read pinned blobs")
            assertEquals(JsonPrimitive("UNAVAILABLE"), result["patch_state"])
            assertEquals(JsonPrimitive(false), result["patch_available"])
            assertEquals(JsonPrimitive(true), result["patch_unavailable"])
            assertEquals(JsonPrimitive(false), result["patch_truncated"])
            assertEquals(JsonPrimitive(0), result["patch_returned_bytes"])
            assertEquals(JsonPrimitive("Read pinned blobs"), result["patch_unavailable_reason"])
            assertEquals("Read pinned blobs", GitHubPatchEvidence.display(result))
            assertFalse("patch" in result)
        }
    }

    @Test fun everyUtf8BudgetPreservesAnExactPrefixAndCanonicalState() {
        val patch = "a🍁é\n+changed"
        for (budget in 0..patch.encodeToByteArray().size + 2) {
            val result = GitHubPatchEvidence.present(JsonPrimitive(patch), budget)
            val excerpt = result.getValue("patch").jsonPrimitive.content
            assertTrue(patch.startsWith(excerpt))
            assertTrue(excerpt.isEmpty() || !Character.isHighSurrogate(excerpt.last()))
            assertTrue(excerpt.encodeToByteArray().size <= budget)
            assertEquals(excerpt.encodeToByteArray().size, result.getValue("patch_returned_bytes").jsonPrimitive.int)
            assertEquals(JsonPrimitive(if (excerpt == patch) "COMPLETE" else "TRUNCATED"), result["patch_state"])
            assertEquals(JsonPrimitive(true), result["patch_available"])
            assertEquals(JsonPrimitive(false), result["patch_unavailable"])
            assertEquals(JsonPrimitive(excerpt != patch), result["patch_truncated"])
            assertFalse("patch_unavailable_reason" in result)
        }
    }

    @Test fun emptyPatchIsCompleteEvenWhenNoBytesRemain() {
        val result = GitHubPatchEvidence.present(JsonPrimitive(""), 0)
        assertEquals(JsonPrimitive("COMPLETE"), result["patch_state"])
        assertEquals(JsonPrimitive(""), result["patch"])
        assertEquals("Empty patch.", GitHubPatchEvidence.display(result))
        assertEquals(JsonPrimitive(false), result["patch_truncated"])
    }
}
