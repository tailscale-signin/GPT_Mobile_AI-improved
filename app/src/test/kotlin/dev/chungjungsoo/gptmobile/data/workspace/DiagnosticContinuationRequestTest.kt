package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticContinuationRequestTest {
    private val reference = buildJsonObject {
        put("kind", "protected_continuation_reference")
        put("parent_table", "workspace_records")
        put("parent_row_id", 14)
        put("parent_record_id_sha256", "a".repeat(64))
        put("parent_source_sha256", "b".repeat(64))
        put("fields", buildJsonObject { put("source_pointer", "/task_recovery_checkpoint") })
    }

    @Test fun reviewEntryPointPassesTheChosenConversationReferenceAndPageToTheAuthorizedReader() = runBlocking {
        val page = buildJsonObject {
            put("content", "retained cursor page")
            put("next_offset", 4096)
        }
        var calls = 0
        val result = readDiagnosticContinuationRequest(7, reference.toString(), 4096, "c".repeat(64)) { chat, request, offset ->
            calls++
            assertEquals(7, chat)
            assertEquals(reference, JsonObject(request - "expected_value_sha256"))
            assertEquals(JsonPrimitive("c".repeat(64)), request["expected_value_sha256"])
            assertEquals(4096, offset)
            page
        }
        assertEquals(page, result)
        assertEquals(1, calls)
        assertNull(readDiagnosticContinuationRequest(7, reference.toString(), 4096, "c".repeat(64)) { _, _, _ -> null })
    }

    @Test fun invalidOversizedOrUnscopedReferencesCannotReachProtectedStorage() = runBlocking {
        var calls = 0
        val inputs = listOf("{", "x".repeat(16_385), JsonObject(reference + ("kind" to JsonPrimitive("tool_call"))).toString(), JsonObject(reference + ("parent_source_sha256" to JsonPrimitive("invalid"))).toString())
        for (input in inputs) {
            assertNull(
                readDiagnosticContinuationRequest(7, input, 0) { _, _, _ ->
                    calls++
                    null
                }
            )
        }
        assertNull(
            readDiagnosticContinuationRequest(null, reference.toString(), 0) { _, _, _ ->
                calls++
                null
            }
        )
        assertNull(
            readDiagnosticContinuationRequest(7, reference.toString(), -1) { _, _, _ ->
                calls++
                null
            }
        )
        assertEquals(0, calls)
    }
}
