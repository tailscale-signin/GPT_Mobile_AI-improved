package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveAnswerLayoutTest {
    @Test
    fun choosesUsefulLayoutsWithoutOverridingExplicitFormats() {
        assertEquals(AdaptiveAnswerLayout.Layout.TIMELINE, AdaptiveAnswerLayout.plan("Give a timeline of the mission"))
        assertEquals(AdaptiveAnswerLayout.Layout.DIAGNOSIS, AdaptiveAnswerLayout.plan("Debug why the app failed"))
        assertEquals(AdaptiveAnswerLayout.Layout.COMPARISON, AdaptiveAnswerLayout.plan("Compare the two approaches"))
        assertNull(AdaptiveAnswerLayout.plan("Compare the values in JSON only"))
        assertNull(AdaptiveAnswerLayout.plan("Did it happen?"))
        assertTrue(AdaptiveAnswerLayout.instruction("History of the mission").contains("timeline"))
    }

    @Test
    fun timelinesPreserveLabelsOrderAndNotesAndRejectMalformedRows() {
        val timeline = AnswerDataset(
            1,
            "timeline",
            "Mission events",
            listOf("Date", "Event"),
            listOf(listOf("June 2024", "Launch"), listOf("July 2024", "Arrival")),
            notes = listOf("Approximate date", "")
        )
        assertEquals(timeline, AnswerDataset.parse(Json.encodeToString(timeline)))
        assertNull(AnswerDataset.parse(Json.encodeToString(timeline.copy(rows = listOf(listOf("", "Launch"), listOf("July", "Arrival"))))))
        assertNull(AnswerDataset.parse(Json.encodeToString(timeline.copy(rows = listOf(listOf("June", "Launch")), notes = emptyList()))))
    }
}
