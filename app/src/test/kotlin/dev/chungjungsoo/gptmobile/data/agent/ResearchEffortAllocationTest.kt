package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchUserLimits
import dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan
import dev.chungjungsoo.gptmobile.data.research.completionPool
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchEffortAllocationTest {
    @Test fun optionalAllocationKeepsAcceptedCollectionIdentityCoverageAndHardLimits() {
        val settings = DeepResearchSettings(
            schemaVersion = 3,
            effort = 75,
            customSourceTarget = 83,
            concurrency = 3,
            reviewEvidence = true,
            userLimits = ResearchUserLimits(maxRequests = 260, maxDownloadedBytes = 8_000_000, maxActiveMillis = 300_000)
        )
        val plan = effectiveResearchPlan(settings)
        val original = plan.fingerprint
        val accepted = plan.settings
        for (effort in IntelligenceEffort.entries) {
            assertTrue(plan.allocation(effort).readerConcurrency in 1..3)
            assertEquals(83, plan.sourceGoal)
            assertEquals(accepted, plan.settings)
            assertEquals(settings.userLimits, plan.limits)
            assertEquals(original, plan.fingerprint)
            assertTrue(plan.settings.reviewEvidence)
        }
    }

    @Test fun everyEffortDrainsRequiredReadersWithoutExceedingItsAdmittedParallelism() = runBlocking {
        val expectedReaders = listOf(1, 2, 4, 6, 6, 6, 4)
        for ((index, effort) in IntelligenceEffort.entries.withIndex()) {
            val allocation = ResearchEffortAllocation.forEffort(effort, 6)
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val completed = ConcurrentLinkedQueue<Int>()
            completionPool((1..17).toList(), allocation.readerConcurrency) { source ->
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                try {
                    delay(1)
                    completed.add(source)
                } finally {
                    active.decrementAndGet()
                }
            }
            assertEquals((1..17).toList(), completed.sorted())
            assertEquals(expectedReaders[index], peak.get())
            assertEquals(0, active.get())
        }
    }

    @Test fun guidanceScalesWithoutPromisingHardwareOrSourceQuotas() {
        val guidance = IntelligenceEffort.entries.map(ResearchIntelligenceGuidance::forEffort)
        assertEquals(listOf(1, 2, 4, 6, 6, 8, 4), guidance.map { it.readers })
        assertEquals(listOf(3, 6, 10, 15, 20, 20, 10), guidance.map { it.firstOutputTargetSeconds })
        assertEquals(20..40, ResearchIntelligenceGuidance.forEffort(IntelligenceEffort.PRO).suggestedSources)
        assertEquals(40..100, ResearchIntelligenceGuidance.forEffort(IntelligenceEffort.ULTRA).suggestedSources)
        assertEquals(6, ResearchEffortAllocation.forEffort(IntelligenceEffort.PRO, 6).readerConcurrency)
        val ordered = IntelligenceEffort.orderedLevels.map(ResearchIntelligenceGuidance::forEffort)
        assertEquals(listOf(1..2, 2..4, 4..8, 6..12, 10..20, 20..40, 40..100), ordered.map { it.suggestedSources })
        assertTrue(
            ordered.zipWithNext().all { (lower, higher) ->
                lower.suggestedSources.first <= higher.suggestedSources.first && lower.suggestedSources.last <= higher.suggestedSources.last
            }
        )
    }

    @Test fun instantSkipsOptionalPlanningWithoutReplacingPendingWork() {
        assertTrue(ResearchEffortAllocation.useDeterministicPlan(IntelligenceEffort.INSTANT, false))
        for (effort in IntelligenceEffort.entries) {
            assertTrue(!ResearchEffortAllocation.useDeterministicPlan(effort, true))
            if (effort != IntelligenceEffort.INSTANT) assertTrue(!ResearchEffortAllocation.useDeterministicPlan(effort, false))
        }
        assertTrue(!ResearchEffortAllocation.useDeterministicPlan(null, false))
    }

    @Test fun explicitConcurrencyCeilingsAndLegacyUnsetBehaviorRemainAuthoritative() {
        for (configured in 1..6) {
            for (effort in IntelligenceEffort.entries) {
                assertTrue(ResearchEffortAllocation.forEffort(effort, configured).readerConcurrency in 1..configured)
            }
            val legacy = ResearchEffortAllocation.forEffort(null, configured)
            assertEquals(configured, legacy.readerConcurrency)
            assertNull(legacy.gapAnalysisCalls)
        }
        assertEquals(listOf(0, 1, 2, 4, 4, 8, 2), IntelligenceEffort.entries.map { ResearchEffortAllocation.forEffort(it, 6).gapAnalysisCalls })
    }
}
