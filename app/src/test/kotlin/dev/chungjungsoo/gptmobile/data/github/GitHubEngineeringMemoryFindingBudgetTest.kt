package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubEngineeringMemoryFindingBudgetTest {
    @Test fun acceptanceLinkedMemorySurvivesRelevanceRankingAndContextReduction() {
        val summary = buildJsonObject {
            put("schema", "github.semantic-summary.v1")
            put("operation", "github_read")
            put("source_result_sha256", "b".repeat(64))
        }
        val observation = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("verification_eligible", true)
            put("binding", "accepted")
            put("repository", "owner/repo")
            put("epoch", 1)
            put("source_head_sha", "a".repeat(40))
            put("semantic_summary", summary)
        }
        val records = linkedMapOf("linked" to observation, "replay" to observation)
        for (index in 1..40) {
            records["recent-$index"] = JsonObject(
                observation + (
                    "arguments" to buildJsonObject {
                        put("path", "parser/Parser$index.kt")
                    }
                    )
            )
        }
        val brief = GitHubEngineeringMemoryPolicy.workingBrief("Inspect parser", null, records, setOf("linked"))
        val data = kotlinx.serialization.json.Json.parseToJsonElement(brief) as JsonObject
        val findings = data["findings"] as JsonArray
        assertEquals(JsonPrimitive("linked"), (findings.first() as JsonObject)["receipt_id"])
        assertFalse(findings.any { (it as JsonObject)["receipt_id"] == JsonPrimitive("replay") })
        val minimum = kotlinx.serialization.json.Json.parseToJsonElement(GitHubEngineeringMemoryPolicy.minimumWorkingBrief(brief)) as JsonObject
        assertEquals(JsonPrimitive("linked"), ((minimum["findings"] as JsonArray).single() as JsonObject)["receipt_id"])
        val changed = linkedMapOf("old" to observation, "new" to JsonObject(observation + ("epoch" to JsonPrimitive(2))))
        val distinct = kotlinx.serialization.json.Json.parseToJsonElement(
            GitHubEngineeringMemoryPolicy.workingBrief("Inspect parser", null, changed)
        ) as JsonObject
        assertEquals(2, (distinct["findings"] as JsonArray).size)
    }

    @Test fun oversizedNestedFindingDoesNotDisplaceLaterReceipt() {
        val oversized = buildJsonObject { put("body", "x".repeat(8 * 1024 * 1024)) }
        val small = claim("small", JsonPrimitive("verified value"))
        val findings = findings(claim("large", oversized), small, small)

        assertEquals(1, findings.size)
        assertEquals(JsonPrimitive("small"), (findings.single() as JsonObject)["receipt_id"])
        assertEquals(JsonPrimitive("verified value"), (findings.single() as JsonObject)["observed"])
    }

    @Test fun unicodeFindingsRespectTheEncodedByteBudgetAndKeepWholeReceipts() {
        val claims = (1..12).map { claim("receipt-$it", JsonPrimitive("漢".repeat(480))) }
        val findings = findings(*claims.toTypedArray())

        assertTrue(findings.isNotEmpty())
        assertTrue(findings.size < claims.size)
        assertTrue(findings.toString().toByteArray(Charsets.UTF_8).size <= 6000)
        findings.forEachIndexed { index, element ->
            val finding = element as JsonObject
            assertEquals(JsonPrimitive("receipt-${index + 1}"), finding["receipt_id"])
            assertEquals(JsonPrimitive("漢".repeat(480)), finding["observed"])
            assertFalse("observed_excerpt" in finding)
        }
    }

    private fun claim(id: String, observed: JsonElement) = buildJsonObject {
        put("kind", "fact")
        put("status", "VERIFIED")
        put("receipt_id", id)
        put("observed", observed)
    }

    private fun findings(vararg claims: JsonObject): JsonArray {
        val checkpoint = requireNotNull(
            GitHubEngineeringMemoryPolicy.checkpoint(
                buildJsonObject {
                    put("schema", "github.verification.v1")
                    put("task", "Retain verified evidence")
                    put("claims", JsonArray(claims.toList()))
                }
            )
        )
        assertEquals(JsonPrimitive(false), checkpoint["completion_verified"])
        return checkpoint["retained_findings"] as JsonArray
    }
}
