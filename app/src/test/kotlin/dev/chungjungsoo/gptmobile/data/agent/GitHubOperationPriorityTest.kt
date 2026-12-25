package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOperationPriorityTest {
    @Test fun higherInformationGainAndLowerMeasuredCostImprovePriority() {
        val fast = GitHubNextActionPolicy.RouteMeasurement(10, 9, 500)
        val slow = GitHubNextActionPolicy.RouteMeasurement(10, 9, 10_000)
        assertTrue(GitHubOperationPriority.estimate(4, fast, true) > GitHubOperationPriority.estimate(4, slow, true))
        assertTrue(GitHubOperationPriority.estimate(4, fast, true) > GitHubOperationPriority.estimate(1, fast, true))
        assertTrue(GitHubOperationPriority.estimate(1, fast, true) > GitHubOperationPriority.estimate(4, slow, true))
    }

    @Test fun sparseOrUnknownTelemetryUsesANeutralPrior() {
        val sparse = GitHubNextActionPolicy.RouteMeasurement(2, 2, 1)
        assertEquals(GitHubOperationPriority.estimate(2, null, true), GitHubOperationPriority.estimate(2, sparse, true))
    }

    @Test fun failureRateAndMutationRiskReduceSchedulingUtility() {
        val healthy = GitHubNextActionPolicy.RouteMeasurement(10, 10, 1000)
        val unreliable = GitHubNextActionPolicy.RouteMeasurement(10, 1, 1000)
        assertTrue(GitHubOperationPriority.estimate(2, healthy, true) > GitHubOperationPriority.estimate(2, unreliable, true))
        assertEquals(GitHubOperationPriority.estimate(2, healthy, true) / 2, GitHubOperationPriority.estimate(2, healthy, false))
    }

    @Test fun invalidTelemetryCannotCreateUnboundedOrNegativePriority() {
        val invalid = GitHubNextActionPolicy.RouteMeasurement(3, Int.MAX_VALUE, 0)
        val failed = GitHubNextActionPolicy.RouteMeasurement(3, -1, -1)
        assertEquals(1000, invalid.successPermille)
        assertEquals(0L, GitHubOperationPriority.estimate(Int.MAX_VALUE, failed, true))
        assertTrue(GitHubOperationPriority.estimate(Int.MAX_VALUE, invalid, true) <= 2_052_000L)
    }

    @Test fun urgencyAndRiskAffectOnlyTheEstimatedValue() {
        val action = GitHubOperationPriority.ActionValue(800, 4, 1, 1000, 0)
        val baseline = GitHubOperationPriority.score(action)
        assertEquals(baseline * 2, GitHubOperationPriority.score(action.copy(urgency = 2)))
        assertEquals(baseline / 2, GitHubOperationPriority.score(action.copy(riskCostMillis = 1000)))
        assertEquals(0L, GitHubOperationPriority.score(action.copy(usefulProgressPermille = -1)))
        assertTrue(GitHubOperationPriority.score(action.copy(urgency = Int.MAX_VALUE)) <= baseline * 8)
    }
}
