package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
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
        // The durable checkpoint still owns the original, unfitted context.
        SavedPageReading.requireAppend(previous, appended, setOf("page-2"))
        val knownCalls = mapOf("page-1" to "a".repeat(64), "page-2" to "a".repeat(64))
        assertTrue(SavedPageReading.canRefresh(previous, appended, knownCalls))
        SavedPageReading.validate(
            appended,
            knownCalls,
            mapOf("page-1" to "b".repeat(64), "page-2" to "b".repeat(64))
        )

        val rewritten = SavedPageReading.append(
            SavedPageReading.append(null, oldSources, "Invented finding."),
            nextSources,
            "New page finding."
        )
        assertTrue(runCatching { SavedPageReading.requireAppend(previous, rewritten, setOf("page-2")) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(!SavedPageReading.canRefresh(previous, rewritten, knownCalls))
    }

    @Test(timeout = 5000)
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

    @Test(timeout = 5000)
    fun fittingReturnsFirstUsableUnicodePrefixWhenOnlyASmallAllowanceCanFit() {
        val originalNote = "😀🧠𝄞🙂…"
        val oldSources = source("page-1")
        val nextSources = source("page-2")
        val previous = SavedPageReading.append(null, oldSources, originalNote)
        assertEquals(0, SavedPageReading.noteAllowance(previous, nextSources, replayTokens = 313))

        val fitted = requireNotNull(SavedPageReading.fitPreviousForAppend(previous, nextSources, replayTokens = 313))
        val row = (fitted.getValue("reads") as JsonArray).single() as JsonObject
        val shortened = (row.getValue("notes") as JsonPrimitive).content
        assertEquals("😀🧠…", shortened)
        assertTrue(originalNote.startsWith(shortened.dropLast(1)))
        assertEquals(shortened, shortened.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
        assertEquals(oldSources, row.getValue("sources"))
        assertTrue(SavedPageReading.noteAllowance(fitted, nextSources, replayTokens = 313) in 1..63)

        val appended = SavedPageReading.append(fitted, nextSources, "x")
        SavedPageReading.requireAppend(previous, appended, setOf("page-2"))
        SavedPageReading.validate(
            appended,
            mapOf("page-1" to "a".repeat(64), "page-2" to "a".repeat(64)),
            mapOf("page-1" to "b".repeat(64), "page-2" to "b".repeat(64))
        )
    }

    @Test(timeout = 5000)
    fun fittingExhaustsAShortUnicodeNoteBeforeShorteningTheNextRow() {
        val firstSources = source("page-1")
        val secondSources = source("page-2")
        val nextSources = source("page-3")
        val laterNote = "Retained later page finding. ".repeat(36)
        val previous = SavedPageReading.append(
            SavedPageReading.append(null, firstSources, "😀A"),
            secondSources,
            laterNote
        )
        assertEquals(0, SavedPageReading.noteAllowance(previous, nextSources, replayTokens = 800))

        val fitted = requireNotNull(SavedPageReading.fitPreviousForAppend(previous, nextSources, replayTokens = 800))
        val rows = (fitted.getValue("reads") as JsonArray).map { it as JsonObject }
        assertEquals(JsonPrimitive("…"), rows[0].getValue("notes"))
        assertEquals(firstSources, rows[0].getValue("sources"))
        assertEquals(secondSources, rows[1].getValue("sources"))
        val shortened = (rows[1].getValue("notes") as JsonPrimitive).content
        assertTrue(shortened != laterNote && shortened.endsWith("…"))
        assertTrue(laterNote.startsWith(shortened.dropLast(1)))
        assertTrue(SavedPageReading.noteAllowance(fitted, nextSources, replayTokens = 800) >= 64)

        val appended = SavedPageReading.append(fitted, nextSources, "Next page finding.")
        SavedPageReading.requireAppend(previous, appended, setOf("page-3"))
        SavedPageReading.validate(
            appended,
            mapOf("page-1" to "a".repeat(64), "page-2" to "a".repeat(64), "page-3" to "a".repeat(64)),
            mapOf("page-1" to "b".repeat(64), "page-2" to "b".repeat(64), "page-3" to "b".repeat(64))
        )
    }

    @Test
    fun boundedNoteAllowanceMatchesCompactUtf8AcrossEscapesAndUnicode() {
        val previous = SavedPageReading.append(null, source("page-1"), "😀\\n\t\u0001\\\"é界".repeat(20))
        val next = source("page-2")
        val occupied = SavedPageReading.append(previous, next, "").toString().toByteArray(Charsets.UTF_8).size
        for (budget in listOf(0, 1, 313, 640, 1024, 2048, Int.MAX_VALUE)) {
            val capacity = minOf(64 * 1024L, budget.toLong() * 3 / 2)
            val expected = minOf(1536L, ((capacity - occupied) / 6).coerceAtLeast(0)).toInt()
            assertEquals(expected, SavedPageReading.noteAllowance(previous, next, budget))
        }
    }

    @Test(timeout = 5000)
    fun oversizedOrExcessivelyNestedReadingStateFailsBeforeSerialization() {
        val previous = SavedPageReading.append(null, source("page-1"), "Retained finding.")
        val row = (previous.getValue("reads") as JsonArray).single() as JsonObject
        fun withUnexpected(value: kotlinx.serialization.json.JsonElement) =
            JsonObject(previous + ("reads" to JsonArray(listOf(JsonObject(row + ("unexpected" to value))))))
        val oversized = withUnexpected(JsonPrimitive("界".repeat(1_000_000)))
        var nested: kotlinx.serialization.json.JsonElement = JsonPrimitive("leaf")
        repeat(1000) { nested = JsonArray(listOf(nested)) }
        val deep = withUnexpected(nested)
        for (candidate in listOf(oversized, deep)) {
            val failure = runCatching { SavedPageReading.validate(candidate, emptyMap(), emptyMap()) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertTrue(failure?.message.orEmpty().contains("exceeds capacity"))
            assertEquals(0, SavedPageReading.noteAllowance(candidate, source("page-2"), 1024))
        }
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
