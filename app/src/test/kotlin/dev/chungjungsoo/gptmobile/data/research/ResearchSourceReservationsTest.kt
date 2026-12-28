package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchSourceReservationsTest {
    private val first = ResearchSource(
        "S1",
        "https://example.org/a",
        "Weather survey",
        status = "Read",
        doi = "10.1234/survey",
        passage = "The field survey covered twelve stations on the plateau. Sites recorded daily temperatures across the season. Investigators repeated each observation and checked calibration before collecting samples.",
        retrievalQuality = "FULL_TEXT"
    )

    @Test
    fun simultaneousAgentsCannotEachUseTheFullSourceAllowance() {
        val slots = ResearchSourceReservations(5, false)
        val workers = Executors.newFixedThreadPool(8)
        try {
            val attempts = (1..100).map { id -> workers.submit<Boolean> { slots.claim("worker$id", "page$id") } }
            assertEquals(5, attempts.count { it.get() })
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun sameWorkCannotBeClaimedTwiceAndFailedReadsReleaseCapacityOnlyForTheirOwner() {
        val slots = ResearchSourceReservations(2, false)
        assertTrue(slots.claim("web", "one"))
        assertFalse(slots.claim("paper", "one"))
        assertTrue(slots.claim("paper", "two"))
        slots.release("paper", "one")
        assertFalse(slots.claim("other", "three"))
        slots.release("web", "one")
        assertTrue(slots.claim("other", "three"))
    }

    @Test
    fun recoveredPrivateCapturesAndAliasesConsumeOneSlotWhileAbstractsAndFailedReadsConsumeNone() {
        assertTrue(first.readable)
        val slots = ResearchSourceReservations(2, false)
        slots.checkpoint("web", listOf(first))
        slots.checkpoint(
            "paper",
            listOf(
                first.copy(id = "P1", url = "https://journal.example.org/entry", canonicalUrl = "https://journal.example.org/entry", equivalenceGroup = "paper"),
                first.copy(id = "P2", status = "Metadata only", retrievalQuality = "ABSTRACT_ONLY"),
                first.copy(id = "P3", status = "Failed")
            )
        )
        assertTrue(slots.claim("other", "second"))
        assertFalse(slots.claim("web", "third"))
        val next = ResearchSource("S2", "https://example.org/b", "Weather analysis", "Read", first.passage + " Additional observations were also recorded.", retrievalQuality = "FULL_TEXT")
        assertTrue(next.readable)
        slots.checkpoint("other", listOf(next))
        slots.release("other", "second")
        assertFalse(slots.claim("web", "third"))
    }

    @Test
    fun retractedWorkCannotFillTheOnlyOrdinarySourceSlot() {
        val slots = ResearchSourceReservations(1, false)
        assertEquals(0, slots.checkpoint("worker", listOf(first.copy(isRetracted = true))))
        assertTrue(slots.claim("worker", "other"))
    }

    @Test
    fun peerReviewRequirementExcludesUnconfirmedAndRetractedSources() {
        val slots = ResearchSourceReservations(1, true)
        slots.checkpoint("worker", listOf(first, first.copy(reviewStatus = "peer_reviewed", isRetracted = true)))
        assertTrue(slots.claim("worker", "peer"))
        slots.checkpoint("worker", listOf(first.copy(reviewStatus = "peer_reviewed")))
        slots.release("worker", "peer")
        assertFalse(slots.claim("worker", "extra"))
    }
}
