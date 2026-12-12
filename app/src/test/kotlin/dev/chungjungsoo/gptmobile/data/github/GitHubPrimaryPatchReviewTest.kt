package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPrimaryPatchReviewTest {
    private val context = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "primary")
    private val before = "fun ready() = false"
    private val after = "fun ready() = true"
    private val receipt = buildJsonObject {
        put("receipt_id", "ev_source")
        put("binding", "task")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("tool", "github_stage_patch__connection")
        put("repository_role", "WRITE_DESTINATION")
        put("repository", "owner/repo")
        put(
            "result",
            buildJsonObject {
                put("stage_id", "b".repeat(64))
                put("expected_head_sha", context.commitSha)
                put("branch", context.ref)
                put("committed", false)
                put("private_field", "never disclose")
                put(
                    "preview",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", "src/Ready.kt")
                                put("expected_blob_sha", "c".repeat(40))
                                put("before", before)
                                put("after", after)
                                put("preview_bounded", true)
                                put("unrelated_body", "never disclose")
                            }
                        )
                    )
                )
            }
        )
    }

    @Test fun sharesOnlyCurrentAuthenticatedPatchExcerpts() {
        val candidate = requireNotNull(GitHubPrimaryPatchReview.candidate(receipt, context, "task", context.commitSha))
        val row = candidate.excerpts.single() as JsonObject
        assertEquals(setOf("schema", "source_receipt_id", "repository", "expected_head_sha", "expected_blob_sha", "stage_id", "path", "before", "after", "coverage", "source_review_verified"), row.keys)
        assertEquals(JsonPrimitive(after), row["after"])
        assertEquals(JsonPrimitive("ev_source"), row["source_receipt_id"])
        assertEquals(JsonPrimitive(context.commitSha), row["expected_head_sha"])
        assertEquals(JsonPrimitive("c".repeat(40)), row["expected_blob_sha"])
        assertEquals(JsonPrimitive("PARTIAL_PATCH_PREVIEW"), row["coverage"])
        assertEquals(JsonPrimitive(false), row["source_review_verified"])
        assertFalse(GitHubPrimaryPatchReview.instruction(candidate.excerpts).contains("never disclose"))
        assertNull(GitHubPrimaryPatchReview.candidate(receipt, context, "other-task", context.commitSha))
        assertNull(GitHubPrimaryPatchReview.candidate(receipt, context, "task", "e".repeat(40)))
        assertNull(GitHubPrimaryPatchReview.candidate(JsonObject(receipt + ("trusted" to JsonPrimitive(false))), context, "task", context.commitSha))
        assertNull(GitHubPrimaryPatchReview.candidate(receipt, context.copy(repo = "other"), "task", context.commitSha))
        assertNull(GitHubPrimaryPatchReview.candidate(JsonObject(receipt - "receipt_id"), context, "task", context.commitSha))
    }

    @Test fun reviewerPacketKeepsOnlyThreeImmutableUtf8BoundedExcerpts() {
        val stage = receipt.getValue("result") as JsonObject
        val original = (stage.getValue("preview") as JsonArray).single() as JsonObject
        val preview = JsonArray(
            (1..8).map { index ->
                JsonObject(original + mapOf("path" to JsonPrimitive("src/File$index.kt"), "before" to JsonPrimitive("🍁".repeat(1000)), "after" to JsonPrimitive("🍁".repeat(999) + "changed")))
            }
        )
        val large = JsonObject(receipt + ("result" to JsonObject(stage + ("preview" to preview))))
        val candidate = requireNotNull(GitHubPrimaryPatchReview.candidate(large, context, "task", context.commitSha))
        assertEquals(3, candidate.excerpts.size)
        candidate.excerpts.forEach { value ->
            val row = value as JsonObject
            for (key in listOf("before", "after")) {
                val excerpt = (row.getValue(key) as JsonPrimitive).content
                assertTrue(excerpt.encodeToByteArray().size <= 1200)
                assertTrue(!Character.isHighSurrogate(excerpt.last()))
            }
            assertEquals(JsonPrimitive("ev_source"), row["source_receipt_id"])
            assertEquals(JsonPrimitive("b".repeat(64)), row["stage_id"])
            assertEquals(JsonPrimitive(false), row["source_review_verified"])
        }
    }

    @Test fun reviewerCanOnlyReturnBoundedAdvisoryFindings() {
        assertEquals("""["Check the null branch"]""", GitHubPrimaryPatchReview.assessment("""{"findings":["Check the null branch"]}"""))
        assertEquals("[]", GitHubPrimaryPatchReview.assessment("""{"findings":[]}"""))
        assertNull(GitHubPrimaryPatchReview.assessment("""{"findings":[],"approve":true}"""))
        assertNull(GitHubPrimaryPatchReview.assessment("""{"findings":[false]}"""))
    }
}
