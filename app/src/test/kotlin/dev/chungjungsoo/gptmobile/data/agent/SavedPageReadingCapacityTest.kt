package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPageReadingCapacityTest {
    @Test
    fun fittingPriorNotesPreservesExactSourceReceiptsAndAllowsAppend() {
        val originalNote = "Important retained finding. ".repeat(36)
        val oldSources = source("page-1")
        val nextSources = source("page-2")
        val previous = SavedPageReading.append(null, oldSources, originalNote)

        assertEquals(0, SavedPageReading.noteAllowance(previous, nextSources, replayTokens = 640))
        val fitted = requireNotNull(
            SavedPageReading.fitPreviousForAppend(previous, nextSources, replayTokens = 640)
        )

        val oldRow = (previous.getValue("reads") as JsonArray).single() as JsonObject
        val fittedRow = (fitted.getValue("reads") as JsonArray).single() as JsonObject
        val shortened = fittedRow.getValue("notes").let { (it as JsonPrimitive).content }

        assertEquals(oldSources, fittedRow.getValue("sources"))
        assertTrue(shortened.endsWith("…"))
        assertTrue(originalNote.startsWith(shortened.dropLast(1)))
        assertTrue(SavedPageReading.noteAllowance(fitted, nextSources, replayTokens = 640) > 0)
        assertEquals(oldRow.getValue("sources"), fittedRow.getValue("sources"))

        val appended = SavedPageReading.append(fitted, nextSources, "New page finding.")
        SavedPageReading.requireAppend(fitted, appended, setOf("page-2"))
    }

    @Test
    fun fittingDoesNotRewriteReceiptsWhenSourceIdentitiesCannotFit() {
        val previous = SavedPageReading.append(null, source("page-1"), "A retained finding.")
        val oversizedSources = JsonObject(
            mapOf("page-2" to JsonPrimitive("x".repeat(70_000)))
        )

        val fitted = SavedPageReading.fitPreviousForAppend(
            previous,
            oversizedSources,
            replayTokens = 1024
        )

        assertEquals(previous, fitted)
        assertEquals(source("page-1"), ((fitted!!.getValue("reads") as JsonArray).single() as JsonObject).getValue("sources"))
    }

    private fun source(id: String) = JsonObject(
        mapOf(
            id to buildJsonObject {
                put("invocation_sha256", "a".repeat(64))
                put("body_sha256", "b".repeat(64))
            }
        )
    )
}
