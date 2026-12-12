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
