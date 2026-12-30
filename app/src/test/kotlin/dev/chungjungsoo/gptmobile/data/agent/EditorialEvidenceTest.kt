package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorialEvidenceTest {
    @Test fun specialistSlotsRetainAllRequestedDuties() {
        val tasks = linkedMapOf("investigation" to "Check outcome.", "history" to "Date events.", "visual" to "Check photo context.")
        val assigned = EditorialEvidence.allocate(tasks, 2)
        assertEquals(2, assigned.size)
        assertTrue(tasks.values.all { duty -> assigned.values.any { duty in it } })
        assertTrue(EditorialEvidence.allocate(tasks, 0).isEmpty())
    }

    @Test fun separateFindingsPrecedeDuplicateReporting() {
        val articles = listOf(
            "Orion Example passed away.",
            "Orion Example passed away.",
            "Orion Example was a singer.",
            "The medical examiner reported a heart attack.",
            "Police concluded the investigation."
        )
        val pages = articles.mapIndexed { index, text ->
            EditorialEvidence.Page(index, "publisher$index", EditorialEvidence.topics(text), text)
        }
        assertEquals(listOf(0, 3, 4, 2), EditorialEvidence.priority(pages))
    }

    @Test fun conflictingLimitationsAreRecheckedForTheCorrectSubject() {
        val reports = listOf("Orion Example died of a heart attack.", "Orion Example died of natural causes.")
        val answer = "The evidence does not include an official medical cause or investigation records."
        assertEquals(setOf("RECHECK_CAUSE_LIMITATION", "RECHECK_INVESTIGATION_LIMITATION"), EditorialEvidence.reviewSignals("Orion Example", answer, reports))
        assertTrue(EditorialEvidence.reviewSignals("Vega Example", answer, reports).isEmpty())
        assertTrue(EditorialEvidence.reviewSignals("Orion Example", "The investigation is closed.", reports).isEmpty())
    }

    @Test fun keepOfficialPublishersAvailableForLaterDevelopments() {
        assertTrue(EditorialEvidence.preserveOrigins("later investigation findings corrections"))
        assertTrue(EditorialEvidence.preserveOrigins("official report cause findings"))
        assertEquals(false, EditorialEvidence.preserveOrigins("community discussion fan reactions"))
    }
}
