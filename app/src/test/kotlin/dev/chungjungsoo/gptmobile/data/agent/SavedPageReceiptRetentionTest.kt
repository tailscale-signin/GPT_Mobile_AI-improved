package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPageReceiptRetentionTest {
    @Test
    fun laterInventoryBeyondTheDeliveryLimitDoesNotInterruptTheNextSavedPage() {
        val first = SavedPageReading.append(null, source("first"), "An earlier verified source excerpt.")
        var delivered: Map<String, String> = linkedMapOf("first" to "b".repeat(64))
        repeat(ToolResultDeliveryProof.MAX_RESULTS + 32) { index ->
            delivered = SavedPageReading.retainDeliveryDigests(delivered + ("inventory-$index" to "c".repeat(64)), first)
        }
        assertEquals(ToolResultDeliveryProof.MAX_RESULTS, delivered.size)
        assertTrue("first" in delivered)
        assertFalse("inventory-0" in delivered)

        val next = SavedPageReading.append(first, source("second"), "The next source excerpt.")
        val retained = SavedPageReading.retainDeliveryDigests(delivered + ("second" to "b".repeat(64)), next)
        SavedPageReading.requireAppend(first, next, setOf("second"))
        SavedPageReading.validate(next, mapOf("first" to "a".repeat(64), "second" to "a".repeat(64)), retained)
        assertEquals(ToolResultDeliveryProof.MAX_RESULTS, retained.size)
        assertEquals("b".repeat(64), retained["first"])
        assertEquals("b".repeat(64), retained["second"])
    }

    @Test
    fun retainingNotesCannotFabricateMissingOrChangedDeliveryProof() {
        val reading = SavedPageReading.append(null, source("first"), "A retained source excerpt.")
        for (delivered in listOf(emptyMap(), mapOf("first" to "c".repeat(64)))) {
            val retained = SavedPageReading.retainDeliveryDigests(delivered, reading)
            assertEquals(delivered, retained)
            val failure = runCatching { SavedPageReading.validate(reading, mapOf("first" to "a".repeat(64)), retained) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }

    @Test
    fun withoutSavedNotesTheCacheStillRetainsOnlyTheNewestDeliveries() {
        val delivered = linkedMapOf("old" to "a".repeat(64), "recent" to "b".repeat(64), "new" to "c".repeat(64))
        assertEquals(mapOf("recent" to "b".repeat(64), "new" to "c".repeat(64)), SavedPageReading.retainDeliveryDigests(delivered, null, maxResults = 2))
    }

    private fun source(id: String): JsonObject = buildJsonObject {
        put(
            id,
            buildJsonObject {
                put("invocation_sha256", "a".repeat(64))
                put("body_sha256", "b".repeat(64))
            }
        )
    }
}
