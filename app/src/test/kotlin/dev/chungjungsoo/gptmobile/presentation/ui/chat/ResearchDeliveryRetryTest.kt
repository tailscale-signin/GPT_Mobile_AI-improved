package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ResearchDeliveryRetryTest {
    private val writer = ResearchWriter(2, "run-b", "b")
    private val others = listOf(ResearchWriter(0, "run-a", "a"), writer)

    private fun route(
        synthesis: Boolean = false,
        owner: Boolean = false,
        combined: Boolean = false,
        combinedRoom: Boolean = combined,
        failedRun: String? = writer.runId,
        profile: String? = writer.profileUid,
        candidates: List<ResearchWriter> = others
    ) = researchDeliveryRetry(synthesis, owner, combined, combinedRoom, failedRun, profile, candidates)

    @Test fun directRetriesOnlyTheRecordedWriterAfterResponsesAreReordered() {
        assertEquals(ResearchDeliveryRetry.Direct(writer), route())
        assertEquals(ResearchDeliveryRetry.Direct(writer), route(candidates = others.reversed()))
        assertEquals(ResearchDeliveryRetry.Direct(writer), route(profile = null))
        assertEquals(ResearchDeliveryRetry.Direct(writer), route(failedRun = null))
    }

    @Test fun missingAmbiguousAndSupersededWritersCannotStartAReplacement() {
        assertEquals(ResearchDeliveryRetry.Unavailable, route(candidates = emptyList()))
        assertEquals(ResearchDeliveryRetry.Unavailable, route(failedRun = null, profile = null))
        assertEquals(ResearchDeliveryRetry.Unavailable, route(failedRun = "retired"))
        assertEquals(ResearchDeliveryRetry.Unavailable, route(profile = "a"))
        assertEquals(ResearchDeliveryRetry.Unavailable, route(failedRun = null, candidates = others + writer.copy(index = 1)))
        assertEquals(ResearchDeliveryRetry.Unavailable, route(combinedRoom = true))
    }

    @Test fun combinedTurnsKeepSeparateCollectionAndSynthesisPaths() {
        assertEquals(ResearchDeliveryRetry.Combine, route(combined = true))
        assertEquals(ResearchDeliveryRetry.RetrySynthesis, route(synthesis = true, owner = true, combined = true))
        assertEquals(ResearchDeliveryRetry.Unavailable, route(synthesis = true, combined = true))
    }
}
