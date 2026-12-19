package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDiagnosticSemanticPageTest {
    @Test fun all147CriteriaArePagedAsTypedValuesWithStableSourceAndNoExecutionGrant() {
        val value = JsonArray(
            (0 until 147).map { index ->
                buildJsonObject {
                    put("id", "criterion_$index")
                    put("state", if (index % 3 == 0) "PASS" else "NOT_TESTED")
                    put("receipt_ids", JsonArray(listOf(JsonPrimitive("receipt_$index"))))
                }
            }
        )
        val observed = mutableListOf<JsonObject>()
        var offset = 0
        var expected: String? = null
        while (true) {
            val page = requireNotNull(WorkspaceDiagnosticSemanticPage.resolve(value, "a".repeat(64), "/acceptance_ledger/requirements", offset, expected))
            assertTrue(page.toString().encodeToByteArray().size <= 16 * 1024)
            assertEquals(JsonPrimitive(false), page["execution_authority"])
            (page["rows"] as JsonArray).filterIsInstance<JsonObject>().filter { it["state"] == JsonPrimitive("EXACT_VALUE") }.mapTo(observed) { it["value"] as JsonObject }
            if (page["complete"] == JsonPrimitive(true)) break
            expected = (page["value_sha256"] as JsonPrimitive).content
            offset = (page["next_offset"] as JsonPrimitive).int
        }
        assertEquals(value, JsonArray(observed))
        assertNull(WorkspaceDiagnosticSemanticPage.resolve(value, "a".repeat(64), "", offset, "b".repeat(64)))
    }

    @Test fun oversizedSourceKeysCannotCauseAnEmptyRepeatingPage() {
        val value = buildJsonObject { put("private key".repeat(2000), "value") }
        val page = requireNotNull(WorkspaceDiagnosticSemanticPage.resolve(value, "a".repeat(64), "/test_checklist", 0, null))
        assertTrue(page.toString().encodeToByteArray().size < 16 * 1024)
        assertEquals(JsonPrimitive(true), page["complete"])
        assertTrue((page["next_offset"] as JsonPrimitive).int > 0)
        assertFalse(page.toString().contains("private key"))
    }

    @Test fun sourceReplacementAndChangedCredentialPolicyRejectContinuationPages() {
        val source = buildJsonObject {
            put(
                "test_checklist",
                JsonArray(
                    (0..70).map {
                        buildJsonObject {
                            put("secret", "credential")
                            put("id", it)
                        }
                    }
                )
            )
        }
        val hash = requireNotNull(DiagnosticRecordChunks.largePayloadDigest(source, 0))
        val reference = buildJsonObject {
            put("parent_source_sha256", hash)
            put(
                "fields",
                buildJsonObject {
                    put("source_pointer", "/test_checklist")
                    put("page_format", WorkspaceDiagnosticSemanticPage.FORMAT)
                }
            )
        }
        val first = requireNotNull(WorkspaceDiagnosticReferences.resolvePage(source, hash, reference))
        assertEquals(JsonPrimitive("gptmobile.protected-semantic-page.v1"), first["schema"])
        val expected = (first["value_sha256"] as JsonPrimitive).content
        val offset = (first["next_offset"] as JsonPrimitive).int
        assertNull(WorkspaceDiagnosticReferences.resolvePage(JsonObject(source + ("changed" to JsonPrimitive(true))), hash, reference))
        assertNull(WorkspaceDiagnosticReferences.resolvePage(source, hash, reference, offset, expected) { JsonPrimitive("redacted-after-policy-change") })
        val large = requireNotNull(WorkspaceDiagnosticSemanticPage.resolve(JsonPrimitive("x".repeat(30_000)), hash, "/test_checklist", 0, null))
        assertEquals(JsonPrimitive("EXACT_VALUE_REQUIRES_TEXT_CONTINUATION"), ((large["rows"] as JsonArray).single() as JsonObject)["state"])
    }
}
