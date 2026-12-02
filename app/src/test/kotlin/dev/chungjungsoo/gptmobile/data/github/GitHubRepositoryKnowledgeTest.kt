package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRepositoryKnowledgeTest {
    private val revision = "a".repeat(40)
    private val otherRevision = "b".repeat(40)
    private val id = "ev_" + "1".repeat(24)
    private val other = "ev_" + "2".repeat(24)

    private fun receipt(id: String, revision: String = this.revision, binding: String = "private-task") = buildJsonObject {
        put("receipt_id", id)
        put("binding", binding)
        put("repository", "private/repository")
        put("source_head_sha", revision)
        put("source_result_sha256", "c".repeat(64))
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("tool", "github_context")
        put("result", buildJsonObject { put("message", "private source content") })
    }

    private fun rows(graph: JsonObject, field: String) = (graph.getValue(field) as JsonArray).filterIsInstance<JsonObject>()

    @Test fun sameRepositoryDifferentCommitsAndTasksNeverShareGraphEdges() {
        val third = "ev_" + "3".repeat(24)
        val receipts = mapOf(id to receipt(id), other to receipt(other, otherRevision), third to receipt(third, binding = "another-task"))
        val graph = GitHubRepositoryKnowledge.snapshot(JsonObject(emptyMap()), receipts)
        val nodes = rows(graph, "nodes").associateBy { it.getValue("id") }
        assertEquals(3, nodes.values.map { it["scope"] }.distinct().size)
        for (edge in rows(graph, "edges")) {
            val from = nodes.getValue(edge.getValue("source"))
            val to = nodes.getValue(edge.getValue("target"))
            assertEquals(from["scope"], to["scope"])
            assertEquals(from["revision"], edge["revision"])
            assertEquals(JsonPrimitive(false), edge["mutation_authority"])
        }
        assertFalse(graph.toString().contains("private/repository"))
        assertFalse(graph.toString().contains("private-task"))
        assertFalse(graph.toString().contains("private source content"))
        assertEquals(JsonPrimitive(false), graph["acceptance_authority"])
    }

    @Test fun excludedReceiptCannotBecomeSourceEvidenceAndCriterionLinksNeverAssertVerification() {
        val excluded = JsonObject(receipt(id) + ("verification_eligible" to JsonPrimitive(false)))
        val ledger = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "private criterion")
                            put("kind", "REQUIREMENT")
                            put("receipt_ids", JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(other))))
                        }
                    )
                )
            )
        }
        val graph = GitHubRepositoryKnowledge.snapshot(ledger, mapOf(id to excluded, other to receipt(id)))
        assertEquals(JsonPrimitive(1), graph["retained_receipts"])
        assertEquals(JsonPrimitive(1), graph["scope_unavailable_receipts"])
        assertTrue(rows(graph, "nodes").any { it["eligibility"] == JsonPrimitive("EXCLUDED") })
        assertTrue(rows(graph, "edges").any { it["relation"] == JsonPrimitive("LINKED_CRITERION") })
        assertFalse(rows(graph, "edges").any { it["evidence"] == JsonPrimitive("PINNED_SOURCE") })
        assertFalse(graph.toString().contains("private criterion"))
    }

    @Test fun exactSourceRangeRequiresPinnedDigestAndRetainsNoPlaintext() {
        val content = "fun privateFunction() = 1"
        val result = buildJsonObject {
            put("commit_sha", revision)
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Private.kt")
                            put("sha", "d".repeat(40))
                            put("start_line", 1)
                            put("content", content)
                        }
                    )
                )
            )
        }
        val hash = GitHubRepositoryStateStore.digest(result.toString())
        val observed = JsonObject(
            receipt(id) + mapOf(
                "tool" to JsonPrimitive("github_read"),
                "immutable" to JsonPrimitive(true),
                "result" to result,
                "result_sha256" to JsonPrimitive(hash),
                "source_result_sha256" to JsonPrimitive(hash)
            )
        )
        val graph = GitHubRepositoryKnowledge.snapshot(JsonObject(emptyMap()), mapOf(id to observed))
        assertTrue(rows(graph, "nodes").any { it["kind"] == JsonPrimitive("SOURCE_RANGE") })
        assertFalse(graph.toString().contains(content))
        assertFalse(graph.toString().contains("src/Private.kt"))
        val corrupted = JsonObject(observed + ("result_sha256" to JsonPrimitive("e".repeat(64))))
        val rejected = GitHubRepositoryKnowledge.snapshot(JsonObject(emptyMap()), mapOf(id to corrupted))
        assertFalse(rows(rejected, "nodes").any { it["kind"] == JsonPrimitive("SOURCE_RANGE") })
    }

    @Test fun olderRequiredCriterionEvidenceSurvivesUnrelatedRecentReceipts() {
        val receipts = (1..20).associate { index ->
            val key = "ev_" + index.toString(16).padStart(24, '0')
            key to receipt(key)
        }
        val older = receipts.keys.first()
        val ledger = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "required criterion")
                            put("kind", "REQUIREMENT")
                            put("required", true)
                            put("receipt_ids", JsonArray(listOf(JsonPrimitive(older))))
                        }
                    )
                )
            )
        }
        val graph = GitHubRepositoryKnowledge.snapshot(ledger, receipts)
        val retained = rows(graph, "nodes").mapNotNull { it["receipt_id"] }
        assertEquals(12, retained.size)
        assertTrue(JsonPrimitive(older) in retained)
        assertTrue(JsonPrimitive(receipts.keys.last()) in retained)
        assertFalse(JsonPrimitive(receipts.keys.elementAt(8)) in retained)
        assertTrue(rows(graph, "edges").any { it["relation"] == JsonPrimitive("LINKED_CRITERION") })
        assertEquals(JsonPrimitive(false), graph["acceptance_authority"])
        assertEquals(JsonPrimitive(true), graph["truncated"])
    }

    @Test fun noisyRequiredCriterionCannotDisplaceOtherRequiredCriterionEvidence() {
        val receipts = (1..20).associate { index ->
            val key = "ev_" + index.toString(16).padStart(24, '0')
            key to receipt(key)
        }
        val keys = receipts.keys.toList()
        fun criterion(id: String, references: List<String>) = buildJsonObject {
            put("id", id)
            put("kind", "REQUIREMENT")
            put("required", true)
            put("receipt_ids", JsonArray(references.map(::JsonPrimitive)))
        }
        val ledger = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    listOf(
                        criterion("noisy", keys.drop(2)),
                        criterion("quiet-a", listOf(keys[0])),
                        criterion("quiet-b", listOf(keys[1]))
                    )
                )
            )
        }
        val graph = GitHubRepositoryKnowledge.snapshot(ledger, receipts)
        val retained = rows(graph, "nodes").mapNotNull { it["receipt_id"] }
        assertEquals(12, retained.size)
        assertTrue(JsonPrimitive(keys[0]) in retained)
        assertTrue(JsonPrimitive(keys[1]) in retained)
        assertTrue(JsonPrimitive(keys.last()) in retained)
        assertEquals(3, rows(graph, "nodes").count { it["kind"] == JsonPrimitive("CRITERION") })
        assertEquals(JsonPrimitive(false), graph["acceptance_authority"])
    }

    @Test fun receiptSelectionIsBoundedAndExposesOmittedCoverage() {
        val receipts = (1..20).associate { index ->
            val key = "ev_" + index.toString(16).padStart(24, '0')
            key to receipt(key)
        }
        val graph = GitHubRepositoryKnowledge.snapshot(JsonObject(emptyMap()), receipts)
        assertEquals(JsonPrimitive(20), graph["scope_bound_receipts"])
        assertEquals(JsonPrimitive(12), graph["retained_receipts"])
        assertEquals(JsonPrimitive(true), graph["truncated"])
        assertEquals(JsonPrimitive(false), graph["current_revision_verified"])
    }
}
