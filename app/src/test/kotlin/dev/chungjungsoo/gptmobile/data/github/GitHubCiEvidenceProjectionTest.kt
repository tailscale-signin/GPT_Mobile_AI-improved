package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiEvidenceProjectionTest {
    @Test fun largeWorkflowPagesKeepEverySchedulingIdentityAndContinuationBeforeModelBudget() {
        val rows = JsonArray(
            (1..100).map { id ->
                buildJsonObject {
                    put("id", id)
                    put("head_sha", "a".repeat(40))
                    put("status", "completed")
                    put("conclusion", if (id == 4) "failure" else "skipped")
                    put("workflow_id", 7)
                    put("repository", buildJsonObject { put("description", "repeated metadata ".repeat(1000)) })
                }
            }
        )
        val continuation = buildJsonObject {
            put("action", "runs")
            put("page", 2)
            put("per_page", 100)
        }
        val source = buildJsonObject {
            put(
                "data",
                buildJsonObject {
                    put("workflow_runs", rows)
                    put("has_more", true)
                    put("continuation", continuation)
                }
            )
        }
        val projected = GitHubEvidenceProjection.retainedCiPage(source)
        val page = projected["data"] as JsonObject
        assertTrue(projected.toString().encodeToByteArray().size <= 64 * 1024)
        assertEquals(continuation, page["continuation"])
        assertEquals(JsonPrimitive(true), page["has_more"])
        assertEquals((1..100).toList(), (page["workflow_runs"] as JsonArray).map { ((it as JsonObject)["id"] as JsonPrimitive).int })
        assertEquals(JsonPrimitive("failure"), ((page["workflow_runs"] as JsonArray)[3] as JsonObject)["conclusion"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(source.toString())), projected["source_result_sha256"])
        assertEquals(rows, ((source["data"] as JsonObject)["workflow_runs"]))
    }

    @Test fun malformedOrAlreadyTruncatedInventoryCannotBecomeCompleteProof() {
        val source = buildJsonObject {
            put("workflow_runs", JsonArray((0..100).map { JsonObject(mapOf("id" to JsonPrimitive(it))) }))
            put("metadata", "x".repeat(70_000))
        }
        assertSame(source, GitHubEvidenceProjection.retainedCiPage(source))
        val truncated = JsonObject(source + ("observationTruncated" to JsonPrimitive(true)))
        assertSame(truncated, GitHubEvidenceProjection.retainedCiPage(truncated))
    }
}
