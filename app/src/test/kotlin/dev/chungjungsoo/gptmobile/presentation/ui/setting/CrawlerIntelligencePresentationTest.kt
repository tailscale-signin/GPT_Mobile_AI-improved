package dev.chungjungsoo.gptmobile.presentation.ui.setting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerIntelligencePresentationTest {
    @Test fun duplicateProfileChoicesHaveOneDisabledRowPerIdentity() {
        val profiles = listOf(
            RetrievalProfileItem("duplicate", "First Gateway", "local", true),
            RetrievalProfileItem("duplicate", "Another saved entry", "local", true),
            RetrievalProfileItem("available", "Available Gateway", "local", true)
        )
        val choices = crawlerSavedProfileChoices(profiles)
        val identities = choices.map { it.selection?.profileUid }
        assertEquals(2, choices.size)
        assertEquals(identities.size, identities.distinct().size)
        val ambiguous = choices.single { it.selection?.profileUid == "duplicate" }
        assertFalse(ambiguous.selectable)
        assertTrue(ambiguous.label.contains("Ambiguous profile"))
        assertTrue(choices.single { it.selection?.profileUid == "available" }.selectable)
    }

    @Test fun moneyInputCannotRoundPastTheAuthorizedBudget() {
        assertEquals(500_000L, crawlerBudgetMicros("0.50"))
        assertEquals(125_001L, crawlerBudgetMicros(".125001"))
        assertEquals(0L, crawlerBudgetMicros("0"))
        listOf("0.500001", "0.5000001", "-0.1", "NaN", "1e20", "", "1").forEach { assertNull(crawlerBudgetMicros(it)) }
    }

    @Test fun smallNonzeroChargesRemainVisible() {
        assertEquals("$0.000001", crawlerUsd(1))
        assertEquals("$0.50", crawlerUsd(500_000))
        assertEquals("$0.00", crawlerUsd(0))
        assertEquals("Pending", crawlerUsageLabel(0, known = false))
        assertEquals("Pending", crawlerUsageLabel(500_000, known = false))
        assertEquals("$0.50", crawlerUsageLabel(500_000, known = true))
    }

    @Test fun interruptedJobsOfferResumeAndLiveJobsOfferPause() {
        assertTrue(crawlerCanResume("RUNNING", running = false))
        assertTrue(crawlerCanResume("PAUSED", running = false))
        assertFalse(crawlerCanResume("RUNNING", running = true))
        assertTrue(crawlerCanPause("RUNNING", running = true))
        assertFalse(crawlerCanPause("RUNNING", running = false))
        listOf("COMPLETED", "CANCELLED", "PARTIAL").forEach { state -> assertFalse(crawlerCanResume(state, running = false)) }
    }

    @Test fun comparisonsPreserveBothSourcesWithinBoundedPreview() {
        val left = CrawlerComparisonSourcePreview("source-left", "https://one.example/source", "a".repeat(64), "First retained passage")
        val right = CrawlerComparisonSourcePreview("source-right", "https://two.example/source", "b".repeat(64), "Second retained passage")
        val comparison = CrawlerComparisonPreview("contradicts", "MODEL_COMPARISON", left, right, "The numbers differ.")
        assertEquals(listOf(comparison), crawlerComparisonPreviews(sequenceOf(comparison)))
        var visited = 0
        val previews = crawlerComparisonPreviews(
            generateSequence {
                visited++
                comparison.copy(right = right.copy(passage = "r".repeat(4001)), rationale = "r".repeat(1001))
            }
        )
        assertEquals(CRAWLER_COMPARISON_PREVIEW_LIMIT, visited)
        assertEquals(CRAWLER_COMPARISON_PREVIEW_LIMIT, previews.size)
        previews.forEach { preview ->
            assertEquals(left, preview.left)
            assertEquals(right.sourceId, preview.right.sourceId)
            assertEquals(right.url, preview.right.url)
            assertEquals(right.contentHash, preview.right.contentHash)
            assertEquals(4000, preview.right.passage.length)
            assertTrue(preview.right.shortened)
            assertEquals(1000, preview.rationale.length)
            assertTrue(preview.shortened)
        }
    }

    @Test fun modelComparisonsNeverImplyVerifiedTruth() {
        assertEquals("Model reports support", crawlerComparisonLabel("supports"))
        assertEquals("Model reports disagreement", crawlerComparisonLabel("contradicts"))
        assertEquals("Model comparison", crawlerComparisonLabel("VERIFIED_TRUTH"))
        val retained = crawlerComparisonStatus("MODEL_COMPARISON")
        assertTrue(retained.startsWith("MODEL_COMPARISON"))
        assertTrue(retained.contains("claim truth unverified"))
        val remote = crawlerComparisonStatus("MODEL_COMPARISON_REMOTE_EVIDENCE")
        assertTrue(remote.contains("unavailable locally"))
        assertTrue(remote.contains("Claim truth unverified"))
        assertEquals("Unrecognized model comparison status · Claim truth unverified.", crawlerComparisonStatus("TRUTH_VERIFIED"))
    }
}
